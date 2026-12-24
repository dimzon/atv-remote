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
    private ListView list;
    private ArrayAdapter<IrCatalog.Item> adapter;
    private List<Map.Entry<Integer, List<IrCatalog.TestCandidate>>> groups = new ArrayList<>();
    private List<IrCatalog.TestCandidate> currentGroup;
    private List<IrCatalog.TestCandidate> currentNoSet;
    private List<IrCatalog.TestCandidate> refinePool;
    private boolean refining;
    private IrSignal currentSignal;
    private int remaining;
    private boolean destroyed;
    private boolean selecting;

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
            if (currentSignal != null) {
                emitter.send(currentSignal);
                yes.setEnabled(true);
                no.setEnabled(true);
            }
        });
        yes.setOnClickListener(v -> onYes());
        no.setOnClickListener(v -> onNo());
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
        groups = new ArrayList<>(bySig.entrySet());
        Collections.sort(groups, (a, b) ->
                Integer.compare(b.getValue().size(), a.getValue().size()));
        remaining = candidates.size();
        hint.setVisibility(candidates.size() > 500 ? View.VISIBLE : View.GONE);
        nextGroup();
    }

    private void nextGroup() {
        refining = false;
        refinePool = null;
        currentGroup = null;
        currentNoSet = null;
        currentSignal = null;
        test.setEnabled(false);
        yes.setEnabled(false);
        no.setEnabled(false);
        help.setText(R.string.ir_wizard_help);
        help.setVisibility(View.VISIBLE);
        if (groups.isEmpty()) {
            showNotFound();
            return;
        }
        Map.Entry<Integer, List<IrCatalog.TestCandidate>> entry = groups.remove(0);
        final int sigId = entry.getKey();
        currentGroup = entry.getValue();
        status.setText(getString(R.string.ir_wizard_candidates, remaining));
        io.execute(() -> {
            IrSignal sig = null;
            try {
                sig = catalog.loadSignal(sigId);
            } catch (RuntimeException ignored) {
            }
            final IrSignal loaded = sig;
            ui.post(() -> {
                if (destroyed) {
                    return;
                }
                currentSignal = loaded;
                if (loaded == null) {
                    // Cannot transmit this group's signal; skip it.
                    remaining -= currentGroup.size();
                    currentGroup = null;
                    nextGroup();
                    return;
                }
                test.setEnabled(true);
            });
        });
    }

    private void onNo() {
        if (currentGroup == null) {
            return;
        }
        if (!refining) {
            remaining -= currentGroup.size();
            currentGroup = null;
            currentNoSet = null;
            currentSignal = null;
            nextGroup();
            return;
        }
        refinePool = currentNoSet;
        currentGroup = null;
        currentNoSet = null;
        currentSignal = null;
        test.setEnabled(false);
        yes.setEnabled(false);
        no.setEnabled(false);
        if (!nextRefineProbe()) {
            showResults(refinePool);
        }
    }

    private void onYes() {
        if (currentGroup == null) {
            return;
        }
        if (!refining) {
            List<IrCatalog.TestCandidate> matched = new ArrayList<>(currentGroup);
            currentGroup = null;
            currentNoSet = null;
            currentSignal = null;
            test.setEnabled(false);
            yes.setEnabled(false);
            no.setEnabled(false);
            if (!beginRefine(matched)) {
                showResults(matched);
            }
            return;
        }
        refinePool = new ArrayList<>(currentGroup);
        currentGroup = null;
        currentNoSet = null;
        currentSignal = null;
        test.setEnabled(false);
        yes.setEnabled(false);
        no.setEnabled(false);
        if (!nextRefineProbe()) {
            showResults(refinePool);
        }
    }

    /**
     * Bisection refinement: after the primary test hit, use volume/mute signals
     * to split the candidate set as close to half as possible on each step.
     */
    private boolean beginRefine(List<IrCatalog.TestCandidate> pool) {
        if (pool.size() <= 1) {
            refining = false;
            return false;
        }
        refining = true;
        refinePool = new ArrayList<>(pool);
        help.setText(R.string.ir_wizard_refine_help);
        help.setVisibility(View.VISIBLE);
        hint.setVisibility(View.GONE);
        if (!nextRefineProbe()) {
            refining = false;
            return false;
        }
        return true;
    }

    private boolean nextRefineProbe() {
        currentGroup = null;
        currentNoSet = null;
        currentSignal = null;
        test.setEnabled(false);
        yes.setEnabled(false);
        no.setEnabled(false);
        if (refinePool == null || refinePool.size() <= 1) {
            refining = false;
            return false;
        }
        int n = refinePool.size();
        int bestMin = 0;
        int bestSig = -1;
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
                bestYes = yesSet;
                bestNo = noSet;
            }
        }
        if (bestYes == null || bestNo == null) {
            refining = false;
            return false;
        }
        final int sigId = bestSig;
        currentGroup = bestYes;
        currentNoSet = bestNo;
        status.setText(getString(R.string.ir_wizard_refine_candidates, n));
        io.execute(() -> {
            IrSignal sig = null;
            try {
                sig = catalog.loadSignal(sigId);
            } catch (RuntimeException ignored) {
            }
            final IrSignal loaded = sig;
            ui.post(() -> {
                if (destroyed) {
                    return;
                }
                currentSignal = loaded;
                if (loaded == null) {
                    refinePool = currentNoSet;
                    currentGroup = null;
                    currentNoSet = null;
                    if (!nextRefineProbe()) {
                        showResults(refinePool);
                    }
                    return;
                }
                test.setEnabled(true);
            });
        });
        return true;
    }

    private void showResults(List<IrCatalog.TestCandidate> pool) {
        refining = false;
        refinePool = null;
        currentGroup = null;
        currentNoSet = null;
        currentSignal = null;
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
    }

    private void showNotFound() {
        refining = false;
        refinePool = null;
        currentGroup = null;
        currentNoSet = null;
        currentSignal = null;
        test.setEnabled(false);
        yes.setEnabled(false);
        no.setEnabled(false);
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
    protected void onDestroy() {
        destroyed = true;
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
