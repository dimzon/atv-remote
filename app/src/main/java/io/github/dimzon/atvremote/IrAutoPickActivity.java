/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.app.Activity;
import io.github.dimzon.atvremote.ir.IrEmitterManager;
import io.github.dimzon.atvremote.ir.IrTransport;
import io.github.dimzon.atvremote.ui.EmitterPickerSheet;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.ListView;
import android.widget.ProgressBar;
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
import java.util.concurrent.RejectedExecutionException;

/**
 * Auto-pick wizard: groups current filtered TV candidates by their visible test
 * signal, sends one representative signal at a time, asks the user whether the
 * TV reacted, and on success lets the user pick among matching remotes.
 */
public final class IrAutoPickActivity extends Activity {
    private static final long SCAN_GAP_MS = 50L;
    private static final long SCAN_WINDOW_MS = 3000L;
    private static final long SCAN_GRACE_MS = 4000L;

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<IrCatalog.Item> resultItems = new ArrayList<>();
    private final List<StepState> history = new ArrayList<>();
    private IrRemoteStore store;
    private IrTransport emitter;
    private IrCatalog catalog;
    private String query;
    private TextView status;
    private TextView help;
    private TextView hint;
    private ProgressBar progress;
    private Button test;
    private Button yes;
    private Button no;
    private Button undoButton;
    private Button stopButton;
    private Button scanButton;
    private Button scanStopButton;
    private Button manualButton;
    private Button emitterChip;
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
    private volatile boolean scanning;
    private volatile boolean scanStopRequested;
    private volatile long scanStopTime;
    private volatile int scanGeneration;
    private boolean scanAwaiting;
    private List<ScanEntry> scanEntries;
    private long scanEndMs;
    private Runnable graceTask;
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
        final List<Map.Entry<Integer, List<IrCatalog.TestCandidate>>> allGroups;
        final int totalGroups;
        final int totalCandidates;

        StepState(boolean refining, int groupPos, int remaining,
                  List<IrCatalog.TestCandidate> refinePool,
                  List<IrCatalog.TestCandidate> currentGroup,
                  List<IrCatalog.TestCandidate> currentNoSet,
                  String refineKey, int currentSignalId,
                  List<Map.Entry<Integer, List<IrCatalog.TestCandidate>>> allGroups,
                  int totalGroups, int totalCandidates) {
            this.refining = refining;
            this.groupPos = groupPos;
            this.remaining = remaining;
            this.refinePool = copy(refinePool);
            this.currentGroup = copy(currentGroup);
            this.currentNoSet = copy(currentNoSet);
            this.refineKey = refineKey;
            this.currentSignalId = currentSignalId;
            this.allGroups = new ArrayList<>(allGroups);
            this.totalGroups = totalGroups;
            this.totalCandidates = totalCandidates;
        }

        private static List<IrCatalog.TestCandidate> copy(
                List<IrCatalog.TestCandidate> src) {
            return src == null ? null : new ArrayList<>(src);
        }
    }

    private static final class ScanEntry {
        final List<IrCatalog.TestCandidate> candidates;
        final long startMs;
        final long endMs;
        final boolean ok;

        ScanEntry(List<IrCatalog.TestCandidate> candidates, long startMs,
                  long endMs, boolean ok) {
            this.candidates = candidates;
            this.startMs = startMs;
            this.endMs = endMs;
            this.ok = ok;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_ir_wizard);
        Insets.apply(this);
        store = new IrRemoteStore(this);
        IrEmitterManager.get().init(this);
        emitter = IrEmitterManager.get().resolve();
        query = getIntent().getStringExtra("query");
        if (query == null) {
            query = "";
        }
        status = findViewById(R.id.ir_wizard_status);
        help = findViewById(R.id.ir_wizard_help);
        hint = findViewById(R.id.ir_wizard_hint);
        progress = findViewById(R.id.ir_wizard_progress);
        test = findViewById(R.id.ir_wizard_test);
        yes = findViewById(R.id.ir_wizard_yes);
        no = findViewById(R.id.ir_wizard_no);
        undoButton = findViewById(R.id.ir_wizard_undo);
        stopButton = findViewById(R.id.ir_wizard_stop);
        scanButton = findViewById(R.id.ir_wizard_scan);
        scanStopButton = findViewById(R.id.ir_wizard_scan_stop);
        manualButton = findViewById(R.id.ir_wizard_manual);
        emitterChip = findViewById(R.id.ir_wizard_emitter_chip);
        list = findViewById(R.id.ir_wizard_list);
        setupEmitterChip();
        manualButton.setOnClickListener(v -> closeWizard());
        adapter = new ArrayAdapter<IrCatalog.Item>(this, R.layout.item_ir_remote, resultItems) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                View view = convertView != null ? convertView
                        : getLayoutInflater().inflate(R.layout.item_ir_remote, parent, false);
                IrCatalog.Item item = resultItems.get(position);
                ((TextView) view.findViewById(R.id.ir_brand)).setText(item.brand);
                ((TextView) view.findViewById(R.id.ir_model)).setText(item.model);
                TextView idView = view.findViewById(R.id.ir_id);
                if (item.remoteId > 0) {
                    idView.setVisibility(View.VISIBLE);
                    idView.setText(getString(R.string.ir_remote_id, item.remoteId));
                } else {
                    idView.setVisibility(View.GONE);
                }
                return view;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) ->
                select(position));
        test.setOnClickListener(v -> {
            if (signalReady && currentSignal != null && !showingResults) {
                if (!emitter.isAvailable()) {
                    Toast.makeText(this, R.string.ir_no_emitter, Toast.LENGTH_SHORT).show();
                    return;
                }
                v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
                emitter.send(currentSignal, (ok, detail) -> {
                    if (!destroyed && !ok) {
                        Toast.makeText(this, R.string.ir_emitter_offline_warn,
                                Toast.LENGTH_SHORT).show();
                    }
                });
                probeTried = true;
                setButtonEnabled(yes, true);
                setButtonEnabled(no, true);
            }
        });
        yes.setOnClickListener(v -> onYes());
        no.setOnClickListener(v -> onNo());
        findViewById(R.id.ir_wizard_close).setOnClickListener(v -> closeWizard());
        undoButton.setOnClickListener(v -> undoStep());
        stopButton.setOnClickListener(v -> onStopOrContinue());
        scanButton.setOnClickListener(v -> startAutoScan());
        scanStopButton.setOnClickListener(v -> {
            if (scanning) {
                scanStopTime = SystemClock.uptimeMillis();
                scanStopRequested = true;
                setButtonEnabled(scanStopButton, false);
                if (scanAwaiting) {
                    scanAwaiting = false;
                    finishScanWindow(scanEntries, scanEndMs);
                }
            }
        });
        disableQuestionButtons();
        io.execute(() -> {
            try {
                File file = IrCatalogUnpacker.ensureCatalog(this);
                final IrCatalog opened = new IrCatalog(file);
                final List<IrCatalog.TestCandidate> candidates =
                        opened.loadTestCandidates(query);
                ui.post(() -> {
                    if (destroyed) {
                        try {
                            io.execute(opened::close);
                        } catch (RejectedExecutionException ignored) {
                            opened.close();
                        }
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
        List<Map.Entry<Integer, List<IrCatalog.TestCandidate>>> groups =
                groupCandidates(candidates);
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

    private static List<Map.Entry<Integer, List<IrCatalog.TestCandidate>>> groupCandidates(
            List<IrCatalog.TestCandidate> pool) {
        return groupCandidates(pool, true);
    }

    private static List<Map.Entry<Integer, List<IrCatalog.TestCandidate>>> groupCandidates(
            List<IrCatalog.TestCandidate> pool, boolean ranked) {
        Map<Integer, List<IrCatalog.TestCandidate>> bySig = new LinkedHashMap<>();
        for (IrCatalog.TestCandidate c : pool) {
            List<IrCatalog.TestCandidate> g = bySig.get(c.testSigId);
            if (g == null) {
                g = new ArrayList<>();
                bySig.put(c.testSigId, g);
            }
            g.add(c);
        }
        List<Map.Entry<Integer, List<IrCatalog.TestCandidate>>> groups =
                new ArrayList<>(bySig.entrySet());
        if (ranked) {
            Collections.sort(groups, (a, b) -> {
                boolean pa = isPowerGroup(a.getValue());
                boolean pb = isPowerGroup(b.getValue());
                if (pa != pb) {
                    return pa ? -1 : 1;
                }
                int wa = groupWeight(a.getValue());
                int wb = groupWeight(b.getValue());
                if (wa != wb) {
                    return Integer.compare(wb, wa);
                }
                return Integer.compare(b.getValue().size(), a.getValue().size());
            });
        }
        return groups;
    }

    private static int groupWeight(List<IrCatalog.TestCandidate> group) {
        int sum = 0;
        if (group != null) {
            for (IrCatalog.TestCandidate c : group) {
                sum += c.weight;
            }
        }
        return sum;
    }

    private static boolean isPowerGroup(List<IrCatalog.TestCandidate> group) {
        if (group == null) {
            return false;
        }
        for (IrCatalog.TestCandidate c : group) {
            if ("power".equals(c.testKey) || "power_off".equals(c.testKey)) {
                return true;
            }
        }
        return false;
    }

    private void setupReducedPool(List<IrCatalog.TestCandidate> pool) {
        // Keep reverse chronological scan order: the latest scanned signals are
        // the most likely cause of the reaction (human response delay).
        List<Map.Entry<Integer, List<IrCatalog.TestCandidate>>> groups =
                groupCandidates(pool, false);
        allGroups = groups;
        totalGroups = groups.size();
        totalCandidates = pool.size();
        groupPos = 0;
        remaining = pool.size();
        refining = false;
        refinePool = null;
        currentGroup = null;
        currentNoSet = null;
        refineKey = null;
        showingResults = false;
        continueAvailable = false;
        resultItems.clear();
        adapter.notifyDataSetChanged();
        startPrimaryGroup();
    }

    private void startAutoScan() {
        if (scanning || refining || showingResults || allGroups.isEmpty()) {
            return;
        }
        if (!emitter.isAvailable()) {
            Toast.makeText(this, R.string.ir_no_emitter, Toast.LENGTH_SHORT).show();
            return;
        }
        int startGroup = Math.max(0, groupPos);
        if (startGroup >= allGroups.size()) {
            return;
        }
        final List<Integer> sigIds = new ArrayList<>();
        final List<List<IrCatalog.TestCandidate>> targetGroups = new ArrayList<>();
        for (int i = startGroup; i < allGroups.size(); i++) {
            sigIds.add(allGroups.get(i).getKey());
            targetGroups.add(new ArrayList<>(allGroups.get(i).getValue()));
        }
        final int total = targetGroups.size();
        removeGraceTask();
        scanEntries = null;
        scanEndMs = 0;
        scanAwaiting = false;
        setKeepScreenOn(true);
        scanning = true;
        scanStopRequested = false;
        scanStopTime = 0;
        final int gen = ++scanGeneration;
        probeGeneration++;
        signalReady = false;
        probeTried = false;
        currentSignal = null;
        disableQuestionButtons();
        test.setVisibility(View.GONE);
        yes.setVisibility(View.GONE);
        no.setVisibility(View.GONE);
        help.setVisibility(View.GONE);
        hint.setVisibility(View.GONE);
        undoButton.setVisibility(View.GONE);
        stopButton.setVisibility(View.GONE);
        scanButton.setVisibility(View.GONE);
        list.setVisibility(View.GONE);
        scanStopButton.setVisibility(View.VISIBLE);
        setButtonEnabled(scanStopButton, true);
        progress.setVisibility(View.VISIBLE);
        progress.setIndeterminate(false);
        progress.setMax(Math.max(1, total));
        progress.setProgress(0);
        status.setText(getString(R.string.ir_wizard_scan_status, 1, total));
        io.execute(() -> {
            List<ScanEntry> entries = new ArrayList<>();
            long avgStepMs = "phone".equals(emitter.id()) ? 160L : 450L;
            for (int i = 0; i < targetGroups.size(); i++) {
                if (destroyed || gen != scanGeneration || scanStopRequested) {
                    break;
                }
                final int pos = i + 1;
                final int etaSec = Math.max(1,
                        Math.round((targetGroups.size() - i) * avgStepMs / 1000f));
                ui.post(() -> {
                    if (!destroyed && gen == scanGeneration && scanning) {
                        status.setText(getString(R.string.ir_wizard_scan_eta, pos, total, etaSec));
                        progress.setProgress(Math.min(pos, Math.max(1, total)));
                    }
                });
                IrSignal sig = null;
                try {
                    sig = catalog.loadSignal(sigIds.get(i));
                } catch (RuntimeException ignored) {
                }
                if (sig == null) {
                    entries.add(new ScanEntry(targetGroups.get(i), 0, 0, false));
                    continue;
                }
                long start = SystemClock.uptimeMillis();
                boolean ok = emitter.transmitBlocking(sig);
                long end = SystemClock.uptimeMillis();
                avgStepMs = Math.max(80L, (avgStepMs * 3 + Math.max(80L, (end - start) + SCAN_GAP_MS)) / 4);
                entries.add(new ScanEntry(targetGroups.get(i), start, end, ok));
                if (i + 1 >= targetGroups.size()) {
                    break;
                }
                long until = end + SCAN_GAP_MS;
                while (SystemClock.uptimeMillis() < until) {
                    if (destroyed || gen != scanGeneration || scanStopRequested) {
                        break;
                    }
                    try {
                        Thread.sleep(10L);
                    } catch (InterruptedException e) {
                        break;
                    }
                }
            }
            final List<ScanEntry> result = entries;
            ui.post(() -> {
                if (destroyed || gen != scanGeneration) {
                    return;
                }
                onScanLoopEnded(result);
            });
        });
    }

    private void setKeepScreenOn(boolean on) {
        if (on) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    private void removeGraceTask() {
        if (graceTask != null) {
            ui.removeCallbacks(graceTask);
            graceTask = null;
        }
    }

    private void cancelAutoScan() {
        scanGeneration++;
        scanning = false;
        scanAwaiting = false;
        removeGraceTask();
        scanStopRequested = false;
        scanEntries = null;
        setKeepScreenOn(false);
        showQuestionUi();
        loadProbeSignal(currentSignalId);
    }

    /** Explicit exit from any wizard state (cancel scan, no undo, back to catalog). */
    private void closeWizard() {
        destroyed = true;
        scanGeneration++;
        scanning = false;
        scanAwaiting = false;
        scanStopRequested = false;
        removeGraceTask();
        setKeepScreenOn(false);
        probeGeneration++;
        currentSignal = null;
        signalReady = false;
        if (emitter != null) {
            emitter = null;
        }
        finish();
    }

    private void onScanLoopEnded(List<ScanEntry> entries) {
        if (scanStopRequested) {
            finishScanWindow(entries, scanStopTime);
            return;
        }
        boolean anyOk = false;
        long endMs = 0;
        for (ScanEntry e : entries) {
            if (e.ok) {
                anyOk = true;
                if (e.endMs > endMs) {
                    endMs = e.endMs;
                }
            }
        }
        if (!anyOk) {
            finishScanWindow(entries, SystemClock.uptimeMillis());
            return;
        }
        // Scan exhausted its groups: keep STOP active for a grace period so a
        // late reaction to the last/penultimate signals can still be caught.
        scanEntries = entries;
        scanEndMs = endMs;
        scanAwaiting = true;
        scanning = true;
        status.setText(R.string.ir_wizard_scan_wait);
        setButtonEnabled(scanStopButton, true);
        scanStopButton.setVisibility(View.VISIBLE);
        final int gen = scanGeneration;
        graceTask = () -> {
            if (destroyed || gen != scanGeneration || !scanning || !scanAwaiting) {
                return;
            }
            graceTask = null;
            scanAwaiting = false;
            finishScanWindow(scanEntries, scanEndMs);
        };
        ui.postDelayed(graceTask, SCAN_GRACE_MS);
    }

    private void finishScanWindow(List<ScanEntry> entries, long anchorMs) {
        scanning = false;
        scanAwaiting = false;
        removeGraceTask();
        setKeepScreenOn(false);
        setButtonEnabled(scanStopButton, true);
        scanStopButton.setVisibility(View.GONE);
        scanStopRequested = false;
        scanEntries = null;
        long windowStart = anchorMs - SCAN_WINDOW_MS;
        Map<Integer, IrCatalog.TestCandidate> poolMap = new LinkedHashMap<>();
        int windowGroups = 0;
        // Newest signals first: the TV most likely reacted to one of the last
        // transmitted signals (human reaction delay).
        for (int i = entries.size() - 1; i >= 0; i--) {
            ScanEntry e = entries.get(i);
            if (!e.ok || e.endMs < windowStart) {
                continue;
            }
            windowGroups++;
            for (IrCatalog.TestCandidate c : e.candidates) {
                int rid = c.item.remoteId;
                if (!poolMap.containsKey(rid)) {
                    poolMap.put(rid, c);
                }
            }
        }
        List<IrCatalog.TestCandidate> pool = new ArrayList<>(poolMap.values());
        if (pool.isEmpty()) {
            Toast.makeText(this, R.string.ir_wizard_scan_empty, Toast.LENGTH_SHORT).show();
            showQuestionUi();
            loadProbeSignal(currentSignalId);
            return;
        }
        Toast.makeText(this, getString(R.string.ir_wizard_scan_done, windowGroups, pool.size()),
                Toast.LENGTH_LONG).show();
        history.add(snapshot());
        setupReducedPool(pool);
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
        setButtonEnabled(undoButton, !history.isEmpty());
        stopButton.setVisibility(View.VISIBLE);
        stopButton.setText(R.string.ir_wizard_stop);
        scanStopButton.setVisibility(View.GONE);
        manualButton.setVisibility(View.GONE);
        scanButton.setVisibility(refining ? View.GONE : View.VISIBLE);
        setButtonEnabled(scanButton, true);
        probeTried = false;
        setButtonEnabled(test, false);
        setButtonEnabled(yes, false);
        setButtonEnabled(no, false);
        if (refining) {
            help.setText(R.string.ir_wizard_refine_help);
            int n = refinePool != null ? refinePool.size() : 0;
            int yesCount = currentGroup != null ? currentGroup.size() : 0;
            int noCount = currentNoSet != null ? currentNoSet.size() : 0;
            status.setText(getString(R.string.ir_wizard_refine_status,
                    signalLabel(refineKey), n, yesCount, noCount));
            progress.setVisibility(View.VISIBLE);
            progress.setIndeterminate(false);
            progress.setMax(Math.max(1, n));
            progress.setProgress(Math.max(0, n - yesCount));
        } else {
            help.setText(R.string.ir_wizard_help);
            int groupSize = currentGroup != null ? currentGroup.size() : 0;
            status.setText(getString(R.string.ir_wizard_group_status,
                    Math.max(0, groupPos) + 1, Math.max(1, totalGroups),
                    groupSize, remaining));
            if (totalGroups > 0) {
                progress.setVisibility(View.VISIBLE);
                progress.setIndeterminate(false);
                progress.setMax(totalGroups);
                progress.setProgress(Math.min(totalGroups, Math.max(0, groupPos) + 1));
            } else {
                progress.setVisibility(View.GONE);
            }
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

    private static void setButtonEnabled(Button button, boolean enabled) {
        if (button == null) {
            return;
        }
        button.setEnabled(enabled);
        button.setAlpha(enabled ? 1f : 0.35f);
    }

    private void disableQuestionButtons() {
        setButtonEnabled(test, false);
        setButtonEnabled(yes, false);
        setButtonEnabled(no, false);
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
                    setButtonEnabled(test, true);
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
                currentGroup, currentNoSet, refineKey, currentSignalId,
                allGroups, totalGroups, totalCandidates);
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
        allGroups = new ArrayList<>(s.allGroups);
        totalGroups = s.totalGroups;
        totalCandidates = s.totalCandidates;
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
            setButtonEnabled(test, true);
        }
    }

    private void showResults(List<IrCatalog.TestCandidate> pool, boolean terminal) {
        showingResults = true;
        if (progress != null) {
            progress.setVisibility(View.GONE);
        }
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
        scanButton.setVisibility(View.GONE);
        scanStopButton.setVisibility(View.GONE);
        manualButton.setVisibility(View.GONE);
        undoButton.setVisibility(View.VISIBLE);
        setButtonEnabled(undoButton, !history.isEmpty());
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
        help.setVisibility(View.GONE);
        test.setVisibility(View.GONE);
        yes.setVisibility(View.GONE);
        no.setVisibility(View.GONE);
        if (progress != null) {
            progress.setVisibility(View.GONE);
        }
        undoButton.setVisibility(View.VISIBLE);
        setButtonEnabled(undoButton, !history.isEmpty());
        stopButton.setVisibility(View.GONE);
        scanButton.setVisibility(View.GONE);
        scanStopButton.setVisibility(View.GONE);
        manualButton.setVisibility(View.VISIBLE);
        status.setText(R.string.ir_wizard_not_found);
    }

    private void setupEmitterChip() {
        if (emitterChip == null) {
            return;
        }
        IrEmitterManager manager = IrEmitterManager.get();
        manager.init(this);
        emitter = manager.resolve();
        List<IrTransport> transports = manager.transports();
        emitterChip.setVisibility(transports.size() > 1 ? View.VISIBLE : View.GONE);
        if (transports.size() <= 1) {
            return;
        }
        emitterChip.setText(getString(R.string.ir_emitter_chip_label, manager.displayName(emitter)));
        emitterChip.setOnClickListener(v -> EmitterPickerSheet.show(this, transport -> {
            emitter = transport;
            setupEmitterChip();
        }));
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
    protected void onPause() {
        super.onPause();
        if (scanning) {
            cancelAutoScan();
        }
    }

    @Override
    public void onBackPressed() {
        if (scanning) {
            cancelAutoScan();
            return;
        }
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
        scanGeneration++;
        scanning = false;
        scanAwaiting = false;
        removeGraceTask();
        setKeepScreenOn(false);
        probeGeneration++;
        if (emitter != null) {
            emitter = null;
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

