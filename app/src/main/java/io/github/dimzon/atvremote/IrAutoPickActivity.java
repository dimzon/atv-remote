/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Auto-pick wizard: groups current filtered TV candidates by their visible test
 * signal, sends one representative signal at a time, asks the user whether the
 * TV reacted, and on success lets the user pick among matching remotes.
 */
public final class IrAutoPickActivity extends Activity {
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<IrCatalog.Item> resultItems = new ArrayList<>();
    private final List<StepState> history = new ArrayList<>();
    private IrRemoteStore store;
    private IrEmitter emitter;
    private IrCatalog catalog;
    private String query;
    private TextView status;
    private TextView help;
    private TextView hint;
    private Button test;
    private Button yes;
    private Button no;
    private Button undoButton;
    private Button stopButton;
    private ListView list;
    private ArrayAdapter<IrCatalog.Item> adapter;

    /** Immutable groups sorted by size at wizard start; index == group ordinal. */
    private List<Map.Entry<Integer, List<IrCatalog.TestCandidate>>> allGroups =
            new ArrayList<>();
    private int totalGroups;
    private int totalCandidates;
    private int groupPos;
    private int remaining;
    private boolean refining;
    private List<IrCatalog.TestCandidate> refinePool;
    private List<IrCatalog.TestCandidate> currentGroup;
    private List<IrCatalog.TestCandidate> currentNoSet;
    private String refineKey;
    private int currentSignalId;
    private IrSignal currentSignal;
    private boolean signalReady;
    private boolean probeTried;
    private int probeGeneration;
    private boolean showingResults;
    private boolean continueAvailable;
    private boolean destroyed;
    private boolean selecting;

    private static final class StepState {
        final boolean refining;
        final int groupPos;
        final int remaining;
        final List<IrCatalog.TestCandidate> refinePool;
        final List<IrCatalog.TestCandidate> currentGroup;
        final List<IrCatalog.TestCandidate> currentNoSet;
        final String refineKey;
        final int currentSignalId;

        StepState(boolean refining, int groupPos, int remaining,
                  List<IrCatalog.TestCandidate> refinePool,
                  List<IrCatalog.TestCandidate> currentGroup,
                  List<IrCatalog.TestCandidate> currentNoSet,
                  String refineKey, int currentSignalId) {
            this.refining = refining;
            this.groupPos = groupPos;
            this.remaining = remaining;
            this.refinePool = copy(refinePool);
            this.currentGroup = copy(currentGroup);
            this.currentNoSet = copy(currentNoSet);
            this.refineKey = refineKey;
            this.currentSignalId = currentSignalId;
        }

        private static List<IrCatalog.TestCandidate> copy(
                List<IrCatalog.TestCandidate> src) {
            return src == null ? null : new ArrayList<>(src);
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_ir_wizard);
        Insets.apply(this);
        store = new IrRemoteStore(this);
        emitter = new IrEmitter(this);
        query = getIntent().getStringExtra("query");
        if (query == null) {
            query = "";
        }
        status = findViewById(R.id.ir_wizard_status);
        help = findViewById(R.id.ir_wizard_help);
        hint = findViewById(R.id.ir_wizard_hint);
        test = findViewById(R.id.ir_wizard_test);
        yes = findViewById(R.id.ir_wizard_yes);
        no = findViewById(R.id.ir_wizard_no);
        undoButton = findViewById(R.id.ir_wizard_undo);
        stopButton = findViewById(R.id.ir_wizard_stop);
        list = findViewById(R.id.ir_wizard_list);
        adapter = new ArrayAdapter<IrCatalog.Item>(this, R.layout.item_ir_remote, resultItems) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                View view = convertView != null ? convertView
                        : getLayoutInflater().inflate(R.layout.item_ir_remote, parent, false);
                IrCatalog.Item item = resultItems.get(position);
                ((TextView) view.findViewById(R.id.ir_brand)).setText(item.brand);
                ((TextView) view.findViewById(R.id.ir_model)).setText(item.model);
                return view;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) ->
                select(position));
        test.setOnClickListener(v -> {
            if (signalReady && currentSignal != null && !showingResults) {
                emitter.send(currentSignal);
                probeTried = true;
                yes.setEnabled(true);
                no.setEnabled(true);
            }
        });
        yes.setOnClickListener(v -> onYes());
        no.setOnClickListener(v -> onNo());
        undoButton.setOnClickListener(v -> undoStep());
        stopButton.setOnClickListener(v -> onStopOrContinue());
        io.execute(() -> {
            try {
                File file = IrCatalogUnpacker.ensureCatalog(this);
                final IrCatalog opened = new IrCatalog(file);
                final List<IrCatalog.TestCandidate> candidates =
                        opened.loadTestCandidates(query);
                ui.post(() -> {
                    if (destroyed) {
                        io.execute(opened::close);
                        return;
                    }
                    catalog = opened;
                    setup(candidates);
                });
            } catch (Exception e) {
                ui.post(() -> {
                    if (destroyed) {
                        return;
                    }
                    new AlertDialog.Builder(this)
                            .setTitle(R.string.ir_wizard_title)
                            .setMessage(getString(R.string.ir_catalog_load_failed,
                                    String.valueOf(e.getMessage())))
                            .setPositiveButton(android.R.string.ok, (d, w) -> finish())
                            .show();
                });
            }
        });
    }

    private void setup(List<IrCatalog.TestCandidate> candidates) {
        if (candidates.isEmpty()) {
            showNotFound();
            return;
        }
        Map<Integer, List<IrCatalog.TestCandidate>> bySig = new LinkedHashMap<>();
        for (IrCatalog.TestCandidate c : candidates) {
            List<IrCatalog.TestCandidate> g = bySig.get(c.testSigId);
            if (g == null) {
                g = new ArrayList<>();
                bySig.put(c.testSigId, g);
            }
            g.add(c);
        }
        List<Map.Entry<Integer, List<IrCatalog.TestCandidate>>> groups =
                new ArrayList<>(bySig.entrySet());
        Collections.sort(groups, (a, b) ->
                Integer.compare(b.getValue().size(), a.getValue().size()));
        allGroups = groups;
        totalGroups = groups.size();
        totalCandidates = candidates.size();
        groupPos = 0;
        remaining = candidates.size();
        refining = false;
        refinePool = null;
        currentGroup = null;
        currentNoSet = null;
        refineKey = null;
        history.clear();
        showingResults = false;
        continueAvailable = false;
        startPrimaryGroup();
    }

    private void startPrimaryGroup() {
        if (groupPos < 0 || groupPos >= allGroups.size()) {
            showNotFound();
            return;
        }
        refining = false;
        refinePool = null;
        refineKey = null;
        currentNoSet = null;
        currentGroup = new ArrayList<>(allGroups.get(groupPos).getValue());
        currentSignalId = allGroups.get(groupPos).getKey();
        showingResults = false;
        continueAvailable = false;
        resultItems.clear();
        adapter.notifyDataSetChanged();
        showQuestionUi();
        loadProbeSignal(currentSignalId);
    }

    private void showQuestionUi() {
        showingResults = false;
        list.setVisibility(View.GONE);
        test.setVisibility(View.VISIBLE);
        yes.setVisibility(View.VISIBLE);
        no.setVisibility(View.VISIBLE);
        help.setVisibility(View.VISIBLE);
        hint.setVisibility(!refining && totalCandidates > 500 ? View.VISIBLE : View.GONE);
        undoButton.setVisibility(View.VISIBLE);
        undoButton.setEnabled(!history.isEmpty());
        stopButton.setVisibility(View.VISIBLE);
        stopButton.setText(R.string.ir_wizard_stop);
        probeTried = false;
        test.setEnabled(false);
        yes.setEnabled(false);
        no.setEnabled(false);
        if (refining) {
            help.setText(R.string.ir_wizard_refine_help);
            int n = refinePool != null ? refinePool.size() : 0;
            int yesCount = currentGroup != null ? currentGroup.size() : 0;
            int noCount = currentNoSet != null ? currentNoSet.size() : 0;
            status.setText(getString(R.string.ir_wizard_refine_status,
                    signalLabel(refineKey), n, yesCount, noCount));
        } else {
            help.setText(R.string.ir_wizard_help);
            int groupSize = currentGroup != null ? currentGroup.size() : 0;
            status.setText(getString(R.string.ir_wizard_group_status,
                    Math.max(0, groupPos) + 1, Math.max(1, totalGroups),
                    groupSize, remaining));
        }
    }

    private String signalLabel(String key) {
        if ("vol_up".equals(key)) {
            return getString(R.string.ir_wizard_signal_vol_up);
        }
        if ("vol_down".equals(key)) {
            return getString(R.string.ir_wizard_signal_vol_down);
        }
        if ("mute".equals(key)) {
            return getString(R.string.ir_wizard_signal_mute);
        }
        return key == null ? "" : key;
    }

    private void disableQuestionButtons() {
        test.setEnabled(false);
        yes.setEnabled(false);
        no.setEnabled(false);
    }

    private void loadProbeSignal(int sigId) {
        final int gen = ++probeGeneration;
        signalReady = false;
        probeTried = false;
        currentSignal = null;
        disableQuestionButtons();
        io.execute(() -> {
            IrSignal sig = null;
            try {
                sig = catalog.loadSignal(sigId);
            } catch (RuntimeException ignored) {
            }
            final IrSignal loaded = sig;
            ui.post(() -> {
                if (destroyed || gen != probeGeneration) {
                    return;
                }
                currentSignal = loaded;
                if (loaded == null) {
                    handleProbeLoadFailed();
                    return;
                }
                signalReady = true;
                if (!showingResults) {
                    test.setEnabled(true);
                }
            });
        });
    }

    private void handleProbeLoadFailed() {
        if (refining) {
            List<IrCatalog.TestCandidate> fallback = currentNoSet;
            currentGroup = null;
            currentNoSet = null;
            currentSignalId = 0;
            if (fallback == null || !startRefinePool(fallback)) {
                showResults(fallback == null ? new ArrayList<>() : fallback, true);
            }
        } else {
            remaining -= currentGroup != null ? currentGroup.size() : 0;
            currentGroup = null;
            groupPos++;
            if (groupPos < allGroups.size()) {
                startPrimaryGroup();
            } else {
                showNotFound();
            }
        }
    }

    private StepState snapshot() {
        return new StepState(refining, groupPos, remaining, refinePool,
                currentGroup, currentNoSet, refineKey, currentSignalId);
    }

    private void onNo() {
        if (showingResults || currentGroup == null || !probeTried) {
            return;
        }
        disableQuestionButtons();
        history.add(snapshot());
        currentSignal = null;
        signalReady = false;
        if (!refining) {
            remaining -= currentGroup.size();
            currentGroup = null;
            groupPos++;
            if (groupPos < allGroups.size()) {
                startPrimaryGroup();
            } else {
                showNotFound();
            }
            return;
        }
        List<IrCatalog.TestCandidate> nextPool = currentNoSet;
        currentGroup = null;
        currentNoSet = null;
        if (!startRefinePool(nextPool)) {
            showResults(nextPool == null ? new ArrayList<>() : nextPool, true);
        }
    }

    private void onYes() {
        if (showingResults || currentGroup == null || !probeTried) {
            return;
        }
        disableQuestionButtons();
        history.add(snapshot());
        currentSignal = null;
        signalReady = false;
        if (!refining) {
            List<IrCatalog.TestCandidate> matched = new ArrayList<>(currentGroup);
            currentGroup = null;
            currentNoSet = null;
            if (!startRefinePool(matched)) {
                showResults(matched, true);
            }
            return;
        }
        List<IrCatalog.TestCandidate> nextPool = currentGroup;
        currentGroup = null;
        currentNoSet = null;
        if (!startRefinePool(nextPool)) {
            showResults(nextPool == null ? new ArrayList<>() : nextPool, true);
        }
    }

    /**
     * Starts a refinement probe on the given pool, choosing the vol/mute key
     * whose split is closest to half. Returns false when no split is possible.
     */
    private boolean startRefinePool(List<IrCatalog.TestCandidate> pool) {
        refining = true;
        refinePool = pool == null ? new ArrayList<>() : new ArrayList<>(pool);
        currentGroup = null;
        currentNoSet = null;
        refineKey = null;
        currentSignalId = 0;
        if (refinePool.size() <= 1) {
            return false;
        }
        int n = refinePool.size();
        int bestMin = 0;
        int bestSig = -1;
        String bestKey = null;
        List<IrCatalog.TestCandidate> bestYes = null;
        List<IrCatalog.TestCandidate> bestNo = null;
        for (String key : new String[]{"vol_up", "vol_down", "mute"}) {
            Map<Integer, List<IrCatalog.TestCandidate>> bySig = new LinkedHashMap<>();
            for (IrCatalog.TestCandidate c : refinePool) {
                Integer sig = c.signals.get(key);
                if (sig != null) {
                    List<IrCatalog.TestCandidate> g = bySig.get(sig);
                    if (g == null) {
                        g = new ArrayList<>();
                        bySig.put(sig, g);
                    }
                    g.add(c);
                }
            }
            for (Map.Entry<Integer, List<IrCatalog.TestCandidate>> e : bySig.entrySet()) {
                int yesCount = e.getValue().size();
                int noCount = n - yesCount;
                int mn = Math.min(yesCount, noCount);
                if (mn <= 0 || mn <= bestMin) {
                    continue;
                }
                List<IrCatalog.TestCandidate> yesSet = new ArrayList<>(e.getValue());
                List<IrCatalog.TestCandidate> noSet = new ArrayList<>();
                Integer sig = e.getKey();
                for (IrCatalog.TestCandidate c : refinePool) {
                    if (!sig.equals(c.signals.get(key))) {
                        noSet.add(c);
                    }
                }
                bestMin = mn;
                bestSig = sig;
                bestKey = key;
                bestYes = yesSet;
                bestNo = noSet;
            }
        }
        if (bestYes == null || bestNo == null) {
            return false;
        }
        currentGroup = bestYes;
        currentNoSet = bestNo;
        refineKey = bestKey;
        currentSignalId = bestSig;
        showingResults = false;
        continueAvailable = false;
        resultItems.clear();
        adapter.notifyDataSetChanged();
        showQuestionUi();
        loadProbeSignal(bestSig);
        return true;
    }

    private void undoStep() {
        if (history.isEmpty()) {
            return;
        }
        StepState s = history.remove(history.size() - 1);
        refining = s.refining;
        groupPos = s.groupPos;
        remaining = s.remaining;
        refinePool = StepState.copy(s.refinePool);
        currentGroup = StepState.copy(s.currentGroup);
        currentNoSet = StepState.copy(s.currentNoSet);
        refineKey = s.refineKey;
        currentSignalId = s.currentSignalId;
        showingResults = false;
        continueAvailable = false;
        currentSignal = null;
        signalReady = false;
        resultItems.clear();
        adapter.notifyDataSetChanged();
        showQuestionUi();
        loadProbeSignal(currentSignalId);
    }

    private void onStopOrContinue() {
        if (showingResults) {
            if (continueAvailable) {
                continueWizard();
            }
            return;
        }
        List<IrCatalog.TestCandidate> pool = currentPoolForStop();
        showResults(pool, false);
    }

    private List<IrCatalog.TestCandidate> currentPoolForStop() {
        if (refining) {
            return refinePool == null ? new ArrayList<>() : new ArrayList<>(refinePool);
        }
        List<IrCatalog.TestCandidate> pool = new ArrayList<>();
        for (int i = Math.max(0, groupPos); i < allGroups.size(); i++) {
            pool.addAll(allGroups.get(i).getValue());
        }
        return pool;
    }

    private void continueWizard() {
        if (!continueAvailable) {
            return;
        }
        continueAvailable = false;
        showQuestionUi();
        if (signalReady && currentSignal != null) {
            test.setEnabled(true);
        }
    }

    private void showResults(List<IrCatalog.TestCandidate> pool, boolean terminal) {
        showingResults = true;
        continueAvailable = !terminal;
        List<IrCatalog.Item> matched = new ArrayList<>();
        for (IrCatalog.TestCandidate c : pool) {
            matched.add(c.item);
        }
        Collections.sort(matched, (a, b) -> {
            int c = Integer.compare(b.buttonsCount, a.buttonsCount);
            if (c != 0) {
                return c;
            }
            c = a.brand.compareToIgnoreCase(b.brand);
            return c != 0 ? c : a.model.compareToIgnoreCase(b.model);
        });
        resultItems.clear();
        resultItems.addAll(matched);
        status.setText(getString(R.string.ir_wizard_found, resultItems.size()));
        test.setVisibility(View.GONE);
        yes.setVisibility(View.GONE);
        no.setVisibility(View.GONE);
        help.setVisibility(View.GONE);
        hint.setVisibility(View.GONE);
        list.setVisibility(View.VISIBLE);
        adapter.notifyDataSetChanged();
        undoButton.setVisibility(View.VISIBLE);
        undoButton.setEnabled(!history.isEmpty());
        if (continueAvailable) {
            stopButton.setVisibility(View.VISIBLE);
            stopButton.setText(R.string.ir_wizard_continue);
        } else {
            stopButton.setVisibility(View.GONE);
        }
    }

    private void showNotFound() {
        showingResults = false;
        continueAvailable = false;
        refinePool = null;
        currentGroup = null;
        currentNoSet = null;
        currentSignal = null;
        signalReady = false;
        probeTried = false;
        list.setVisibility(View.GONE);
        hint.setVisibility(View.GONE);
        test.setVisibility(View.VISIBLE);
        yes.setVisibility(View.VISIBLE);
        no.setVisibility(View.VISIBLE);
        disableQuestionButtons();
        undoButton.setVisibility(View.VISIBLE);
        undoButton.setEnabled(!history.isEmpty());
        stopButton.setVisibility(View.GONE);
        status.setText(R.string.ir_wizard_not_found);
    }

    private void select(int position) {
        if (selecting || catalog == null || position < 0 || position >= resultItems.size()) {
            return;
        }
        selecting = true;
        final IrCatalog.Item item = resultItems.get(position);
        final int[] candidateIds = new int[resultItems.size()];
        for (int i = 0; i < candidateIds.length; i++) {
            candidateIds[i] = resultItems.get(i).remoteId;
        }
        final String candidateQuery = query;
        final int candidateIndex = position;
        io.execute(() -> {
            try {
                final IrRemote remote = catalog.loadRemote(item);
                store.savePreview(remote);
                ui.post(() -> {
                    if (destroyed) {
                        return;
                    }
                    Intent intent = new Intent(this, IrRemoteActivity.class);
                    intent.putExtra("uid", remote.uid);
                    intent.putExtra(IrRemoteActivity.EXTRA_CANDIDATE_IDS, candidateIds);
                    intent.putExtra(IrRemoteActivity.EXTRA_CANDIDATE_QUERY, candidateQuery);
                    intent.putExtra(IrRemoteActivity.EXTRA_CANDIDATE_INDEX, candidateIndex);
                    startActivity(intent);
                    // Stay here so Back from the remote returns to the candidate list.
                });
            } catch (RuntimeException e) {
                ui.post(() -> {
                    if (destroyed) {
                        return;
                    }
                    selecting = false;
                    Toast.makeText(this,
                            getString(R.string.ir_catalog_load_failed,
                                    String.valueOf(e.getMessage())),
                            Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        selecting = false;
    }

    @Override
    public void onBackPressed() {
        if (showingResults && continueAvailable) {
            continueWizard();
            return;
        }
        if (!history.isEmpty()) {
            undoStep();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        probeGeneration++;
        if (emitter != null) {
            emitter.shutdown();
        }
        if (catalog != null) {
            io.execute(catalog::close);
        }
        io.shutdown();
        if (store != null) {
            store.close();
        }
        super.onDestroy();
    }
}
