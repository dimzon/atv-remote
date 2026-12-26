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
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import io.github.dimzon.atvremote.ir.IrEmitterManager;
import io.github.dimzon.atvremote.ir.IrTransport;
import io.github.dimzon.atvremote.ui.ActionSheet;
import io.github.dimzon.atvremote.ui.ButtonKeyPickerSheet;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Edit-only pool of extra signals collected from similar remotes. Signal row
 * tap transmits; "To button" assigns a well-known or custom key, then returns
 * to the editor for placement.
 */
public final class IrSignalPoolActivity extends Activity {
    public static final String EXTRA_PLACE_KEY = "place_key";
    private static final int REQUEST_LEARN = 4010;

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<IrPoolSignal> items = new ArrayList<>();
    private IrRemoteStore store;
    private IrTransport emitter;
    private IrRemote target;
    private ListView list;
    private TextView empty;
    private TextView status;
    private Button collectButton;
    private ArrayAdapter<IrPoolSignal> adapter;
    private boolean destroyed;
    private boolean collecting;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_ir_signal_pool);
        Insets.apply(this);
        ((TextView) findViewById(R.id.top_title)).setText(R.string.ir_pool_title);
        findViewById(R.id.top_back).setOnClickListener(v -> finish());
        store = new IrRemoteStore(this);
        IrEmitterManager.get().init(this);
        emitter = IrEmitterManager.get().resolve();
        String uid = getIntent().getStringExtra("uid");
        if (uid == null) {
            finish();
            return;
        }
        target = store.load(uid);
        if (target == null) {
            finish();
            return;
        }
        TextView source = findViewById(R.id.ir_pool_source);
        source.setText(getString(R.string.ir_similar_source, target.name));
        status = findViewById(R.id.ir_pool_status);
        list = findViewById(R.id.ir_pool_list);
        empty = findViewById(R.id.ir_pool_empty);
        collectButton = findViewById(R.id.ir_pool_collect);
        collectButton.setOnClickListener(v -> collect());
        findViewById(R.id.ir_pool_learn).setOnClickListener(v -> requestLearn());
        adapter = new ArrayAdapter<IrPoolSignal>(this, R.layout.item_pool_signal, items) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                View view = convertView != null ? convertView
                        : getLayoutInflater().inflate(R.layout.item_pool_signal, parent, false);
                IrPoolSignal row = items.get(position);
                TextView hintView = view.findViewById(R.id.ir_pool_hint);
                String hint = formatHint(row.hint);
                hintView.setText(hint.isEmpty()
                        ? getString(R.string.ir_pool_unknown) : hint);
                IrSignal s = row.signal;
                byte[] pat = s.rawPattern();
                int width = s.wide != 0 ? 4 : 2;
                int count = pat == null ? 0 : pat.length / width;
                int khz = Math.max(1, Math.round(s.freq / 1000f));
                ((TextView) view.findViewById(R.id.ir_pool_meta)).setText(
                        getString(R.string.ir_pool_meta, khz, count));
                Button toButton = view.findViewById(R.id.ir_pool_to_button);
                toButton.setOnClickListener(v -> showMakeButtonDialog(row));
                return view;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < items.size()) {
                sendSignal(view, items.get(position).signal);
            }
        });
        items.clear();
        items.addAll(store.loadPool(target.uid));
        adapter.notifyDataSetChanged();
        updateListVisibility();
    }

    private void requestLearn() {
        if (target == null) {
            return;
        }
        IrEmitterManager manager = IrEmitterManager.get();
        manager.init(this);
        emitter = manager.resolve();
        String emitterId = emitter != null ? emitter.id() : "";
        startActivityForResult(IrLearnActivity.intent(this, emitterId, ""), REQUEST_LEARN);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_LEARN || resultCode != RESULT_OK || data == null
                || target == null) {
            return;
        }
        IrSignal signal = IrLearnActivity.signalFromResult(data);
        if (signal == null) {
            return;
        }
        int added = store.addPool(target.uid,
                Collections.singletonList(new IrPoolSignal(signal, null)));
        items.clear();
        items.addAll(store.loadPool(target.uid));
        adapter.notifyDataSetChanged();
        updateListVisibility();
        status.setText(added > 0
                ? R.string.ir_pool_learned : R.string.ir_pool_learn_duplicate);
    }

    private String formatHint(String hint) {
        if (hint == null || hint.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (String key : hint.split(",")) {
            if (key.isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(" / ");
            }
            sb.append(IrRemoteActivity.labelFor(key));
        }
        return sb.toString();
    }

    private void updateListVisibility() {
        if (items.isEmpty()) {
            list.setVisibility(View.GONE);
            empty.setVisibility(View.VISIBLE);
        } else {
            empty.setVisibility(View.GONE);
            list.setVisibility(View.VISIBLE);
        }
    }

    private void sendSignal(View anchor, IrSignal signal) {
        if (signal == null) {
            return;
        }
        if (!emitter.isAvailable()) {
            Toast.makeText(this, R.string.ir_no_emitter, Toast.LENGTH_SHORT).show();
            return;
        }
        if (anchor != null) {
            anchor.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        } else {
            list.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        }
        emitter.send(signal, (ok, detail) -> {
            if (!destroyed && !ok) {
                Toast.makeText(this, R.string.ir_emitter_offline_warn,
                        Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void collect() {
        if (collecting || target == null) {
            return;
        }
        collecting = true;
        collectButton.setEnabled(false);
        status.setText(R.string.ir_pool_collecting);
        final String uid = target.uid;
        final java.util.Map<String, IrSignal> localButtons =
                new java.util.LinkedHashMap<>(target.buttons);
        final int excludeId = target.catalogRemoteId;
        io.execute(() -> {
            try {
                File file = IrCatalogUnpacker.ensureCatalog(this);
                List<IrPoolSignal> collected;
                IrCatalog cat = new IrCatalog(file);
                try {
                    collected = cat.collectSimilarSignals(file, localButtons, excludeId);
                } finally {
                    cat.close();
                }
                int added;
                List<IrPoolSignal> updated;
                IrRemoteStore bgStore = new IrRemoteStore(this);
                try {
                    added = bgStore.addPool(uid, collected);
                    updated = bgStore.loadPool(uid);
                } finally {
                    bgStore.close();
                }
                final int addedCount = added;
                final List<IrPoolSignal> updatedList = updated;
                ui.post(() -> {
                    if (destroyed) {
                        return;
                    }
                    collecting = false;
                    collectButton.setEnabled(true);
                    items.clear();
                    items.addAll(updatedList);
                    adapter.notifyDataSetChanged();
                    updateListVisibility();
                    status.setText(addedCount > 0
                            ? getString(R.string.ir_pool_collected, addedCount)
                            : getString(R.string.ir_pool_nothing));
                });
            } catch (Exception e) {
                ui.post(() -> {
                    if (destroyed) {
                        return;
                    }
                    collecting = false;
                    collectButton.setEnabled(true);
                    status.setText(getString(R.string.ir_catalog_load_failed,
                            String.valueOf(e.getMessage())));
                });
            }
        });
    }

    private void showMakeButtonDialog(IrPoolSignal row) {
        ActionSheet.show(this, getString(R.string.ir_pool_make_title), new String[]{
                getString(R.string.ir_pool_wellknown),
                getString(R.string.ir_pool_custom)
        }, which -> {
            if (which == 0) {
                showWellKnownDialog(row);
            } else {
                showCustomDialog(row);
            }
        });
    }

    private void showWellKnownDialog(IrPoolSignal row) {
        Set<String> keySet = new LinkedHashSet<>();
        if (row.hint != null) {
            for (String hintKey : row.hint.split(",")) {
                if (!hintKey.isEmpty()) {
                    keySet.add(hintKey);
                }
            }
        }
        for (String key : IrButtonKeys.KEYS) {
            keySet.add(key);
        }
        final String[] keys = keySet.toArray(new String[0]);
        ButtonKeyPickerSheet.show(this, keys, key -> assignKey(row.signal, key));
    }

    private void showCustomDialog(IrPoolSignal row) {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint(R.string.ir_pool_custom_empty);
        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.ir_pool_custom_title)
                .setView(input)
                .setPositiveButton(R.string.save_name, null)
                .setNegativeButton(R.string.cancel, null)
                .create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String name = input.getText().toString().trim();
            if (name.isEmpty()) {
                Toast.makeText(this, R.string.ir_pool_custom_empty,
                        Toast.LENGTH_SHORT).show();
                return;
            }
            dialog.dismiss();
            assignKey(row.signal, name);
        });
    }

    private void assignKey(IrSignal signal, String requestedKey) {
        if (target == null || requestedKey == null) {
            return;
        }
        String key = requestedKey.trim();
        if (key.isEmpty()) {
            return;
        }
        IrRemote latest = store.load(target.uid);
        if (latest != null) {
            target = latest;
        }
        String resolved = key;
        if (!target.buttons.containsKey(key)) {
            for (String existing : target.buttons.keySet()) {
                if (existing.equalsIgnoreCase(key)) {
                    resolved = existing;
                    break;
                }
            }
        }
        final String finalKey = resolved;
        IrSignal old = target.buttons.get(finalKey);
        if (old != null) {
            if (sameSignal(old, signal)) {
                store.removePoolSignal(target.uid, signal);
                finishWithKey(finalKey);
                return;
            }
            new AlertDialog.Builder(this)
                    .setTitle(R.string.ir_pool_replace_title)
                    .setMessage(getString(R.string.ir_pool_replace_message,
                            IrRemoteActivity.labelFor(finalKey)))
                    .setPositiveButton(R.string.ir_pool_replace_action,
                            (dialog, which) -> doAssign(finalKey, signal))
                    .setNegativeButton(R.string.cancel, null)
                    .show();
        } else {
            doAssign(finalKey, signal);
        }
    }

    private static boolean sameSignal(IrSignal a, IrSignal b) {
        if (a == null || b == null) {
            return false;
        }
        return a.freq == b.freq && a.wide == b.wide
                && java.util.Arrays.equals(a.rawPattern(), b.rawPattern());
    }

    private void doAssign(String key, IrSignal signal) {
        if (target == null) {
            return;
        }
        if (store.assignButton(target.uid, key, signal)) {
            finishWithKey(key);
        }
    }

    private void finishWithKey(String key) {
        Intent data = new Intent();
        data.putExtra(EXTRA_PLACE_KEY, key);
        setResult(RESULT_OK, data);
        finish();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        if (emitter != null) {
            emitter = null;
        }
        io.shutdown();
        if (store != null) {
            store.close();
        }
        super.onDestroy();
    }
}
