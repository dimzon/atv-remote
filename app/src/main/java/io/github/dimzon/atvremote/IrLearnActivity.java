/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ProgressBar;
import android.widget.TextView;
import io.github.dimzon.atvremote.ir.IrEmitterManager;
import io.github.dimzon.atvremote.ir.IrLearner;
import io.github.dimzon.atvremote.ir.IrTransport;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Самостоятельный экран обучения ИК-кнопки (одиночной или пошаговой очереди).
 * Получает id излучателя, возвращает IrSignal (или карту ключей при batch) через extras.
 */
public final class IrLearnActivity extends Activity {
    public static final String EXTRA_EMITTER_ID = "emitter_id";
    public static final String EXTRA_BUTTON_LABEL = "button_label";
    public static final String EXTRA_QUEUE_KEYS = "queue_keys";
    public static final String EXTRA_QUEUE_LABELS = "queue_labels";
    public static final String EXTRA_LEARNED_BUNDLE = "learned_bundle";
    public static final String EXTRA_SIGNAL_FREQ = "signal_freq";
    public static final String EXTRA_SIGNAL_WIDE = "signal_wide";
    public static final String EXTRA_SIGNAL_PATTERN = "signal_pattern";

    private final Handler ui = new Handler(Looper.getMainLooper());
    private IrLearner learner;
    private TextView targetView;
    private TextView statusView;
    private TextView hintView;
    private TextView errorView;
    private ProgressBar progress;
    private Button retryButton;
    private Button skipButton;
    private Button switchButton;
    private Button closeButton;
    private int generation;
    private boolean running;
    private boolean destroyed;
    private String emitterId;
    private String emitterName = "";
    private String buttonLabel = "";
    private String[] queueKeys;
    private String[] queueLabels;
    private int queueIndex;
    private final LinkedHashMap<String, IrSignal> learnedBatch = new LinkedHashMap<>();

    public static Intent intent(Context context, String emitterId, String buttonLabel) {
        Intent intent = new Intent(context, IrLearnActivity.class);
        intent.putExtra(EXTRA_EMITTER_ID, emitterId == null ? "" : emitterId);
        intent.putExtra(EXTRA_BUTTON_LABEL, buttonLabel == null ? "" : buttonLabel);
        return intent;
    }

    public static Intent batchIntent(Context context, String emitterId,
                                     String[] keys, String[] labels) {
        Intent intent = new Intent(context, IrLearnActivity.class);
        intent.putExtra(EXTRA_EMITTER_ID, emitterId == null ? "" : emitterId);
        intent.putExtra(EXTRA_QUEUE_KEYS, keys);
        intent.putExtra(EXTRA_QUEUE_LABELS, labels);
        return intent;
    }

    public static IrSignal signalFromResult(Intent data) {
        if (data == null) {
            return null;
        }
        byte[] pattern = data.getByteArrayExtra(EXTRA_SIGNAL_PATTERN);
        if (pattern == null || pattern.length == 0) {
            return null;
        }
        return new IrSignal(data.getIntExtra(EXTRA_SIGNAL_FREQ, 38000),
                data.getIntExtra(EXTRA_SIGNAL_WIDE, 0), pattern);
    }

    public static Map<String, IrSignal> batchSignalsFromResult(Intent data) {
        Map<String, IrSignal> out = new LinkedHashMap<>();
        if (data == null) {
            return out;
        }
        Bundle bundle = data.getBundleExtra(EXTRA_LEARNED_BUNDLE);
        if (bundle == null) {
            return out;
        }
        for (String key : bundle.keySet()) {
            Bundle item = bundle.getBundle(key);
            if (item == null) {
                continue;
            }
            byte[] pattern = item.getByteArray(EXTRA_SIGNAL_PATTERN);
            if (pattern == null || pattern.length == 0) {
                continue;
            }
            out.put(key, new IrSignal(item.getInt(EXTRA_SIGNAL_FREQ, 38000),
                    item.getInt(EXTRA_SIGNAL_WIDE, 0), pattern));
        }
        return out;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_ir_learn);
        Insets.apply(this);
        ((TextView) findViewById(R.id.top_title)).setText(R.string.ir_learn_title);
        findViewById(R.id.top_back).setOnClickListener(v -> cancelAndFinish());
        targetView = findViewById(R.id.ir_learn_target);
        statusView = findViewById(R.id.ir_learn_status);
        hintView = findViewById(R.id.ir_learn_hint);
        errorView = findViewById(R.id.ir_learn_error);
        progress = findViewById(R.id.ir_learn_progress);
        retryButton = findViewById(R.id.ir_learn_retry);
        skipButton = findViewById(R.id.ir_learn_skip);
        switchButton = findViewById(R.id.ir_learn_switch);
        closeButton = findViewById(R.id.ir_learn_close);
        retryButton.setOnClickListener(v -> startLearning());
        skipButton.setOnClickListener(v -> skipCurrent());
        closeButton.setOnClickListener(v -> cancelAndFinish());

        queueKeys = getIntent().getStringArrayExtra(EXTRA_QUEUE_KEYS);
        queueLabels = getIntent().getStringArrayExtra(EXTRA_QUEUE_LABELS);
        if (queueKeys != null && queueKeys.length == 0) {
            queueKeys = null;
        }
        emitterId = getIntent().getStringExtra(EXTRA_EMITTER_ID);
        buttonLabel = getIntent().getStringExtra(EXTRA_BUTTON_LABEL);
        if (buttonLabel == null) {
            buttonLabel = "";
        }
        resolveAndStart();
    }

    private boolean isBatchMode() {
        return queueKeys != null && queueKeys.length > 0;
    }

    private void resolveAndStart() {
        IrEmitterManager manager = IrEmitterManager.get();
        manager.init(this);
        IrTransport transport = null;
        if (emitterId != null && !emitterId.isEmpty()) {
            transport = manager.byId(emitterId);
        } else {
            transport = manager.resolve();
            if (transport != null) {
                emitterId = transport.id();
            }
        }
        emitterName = transport != null
                ? manager.displayName(transport) : getString(R.string.ir_learn_unknown_emitter);
        updateTargetHeader();
        learner = manager.learnerFor(emitterId);
        if (learner == null) {
            showUnsupported(manager);
        } else {
            switchButton.setVisibility(View.GONE);
            startLearning();
        }
    }

    private void updateTargetHeader() {
        if (isBatchMode()) {
            String lbl = currentQueueLabel();
            String progressText = getString(R.string.ir_learn_queue_progress,
                    queueIndex + 1, queueKeys.length, lbl);
            targetView.setText(getString(R.string.ir_learn_target, emitterName, progressText));
            return;
        }
        if (buttonLabel.isEmpty()) {
            targetView.setText(getString(R.string.ir_learn_emitter, emitterName));
        } else {
            targetView.setText(getString(R.string.ir_learn_target, emitterName, buttonLabel));
        }
    }

    private String currentQueueLabel() {
        if (!isBatchMode() || queueIndex < 0 || queueIndex >= queueKeys.length) {
            return "";
        }
        if (queueLabels != null && queueIndex < queueLabels.length
                && queueLabels[queueIndex] != null && !queueLabels[queueIndex].isEmpty()) {
            return queueLabels[queueIndex];
        }
        return IrRemoteActivity.labelFor(queueKeys[queueIndex]);
    }

    private void showUnsupported(IrEmitterManager manager) {
        running = false;
        progress.setVisibility(View.GONE);
        statusView.setText(R.string.ir_learn_unsupported);
        hintView.setText(R.string.ir_learn_unsupported_hint);
        hintView.setVisibility(View.VISIBLE);
        errorView.setVisibility(View.GONE);
        retryButton.setVisibility(View.GONE);
        skipButton.setVisibility(View.GONE);
        closeButton.setText(R.string.ir_learn_close);

        final IrTransport candidate = manager.firstLearnerTransport();
        switchButton.setVisibility(View.VISIBLE);
        if (candidate != null) {
            switchButton.setText(getString(R.string.ir_learn_switch_emitter,
                    manager.displayName(candidate)));
            switchButton.setOnClickListener(v -> {
                new UiSettings(this).setIrDefaultEmitter(candidate.id());
                emitterId = candidate.id();
                resolveAndStart();
            });
        } else {
            switchButton.setText(R.string.ir_learn_add_emitter);
            switchButton.setOnClickListener(v ->
                    startActivityForResult(new Intent(this, AddIrEmitterActivity.class), 1));
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == 1 && resultCode == RESULT_OK) {
            emitterId = "";
            resolveAndStart();
        }
    }

    private void startLearning() {
        if (learner == null || destroyed) {
            return;
        }
        if (isBatchMode() && queueIndex >= queueKeys.length) {
            finishBatch();
            return;
        }
        updateTargetHeader();
        final int gen = ++generation;
        running = true;
        setKeepScreenOn(true);
        progress.setVisibility(View.VISIBLE);
        statusView.setText(R.string.ir_learn_preparing);
        hintView.setVisibility(View.GONE);
        errorView.setVisibility(View.GONE);
        retryButton.setVisibility(View.GONE);
        skipButton.setVisibility(isBatchMode() ? View.VISIBLE : View.GONE);
        updateCloseLabel();
        final IrLearner.LearnCallback callback = new IrLearner.LearnCallback() {
            @Override
            public void onArmed() {
                if (destroyed || gen != generation) {
                    return;
                }
                statusView.setText(R.string.ir_learn_armed);
                hintView.setText(R.string.ir_learn_hint);
                hintView.setVisibility(View.VISIBLE);
            }

            @Override
            public void onLearned(IrSignal signal) {
                if (destroyed || gen != generation) {
                    return;
                }
                running = false;
                setKeepScreenOn(false);
                statusView.setText(R.string.ir_learn_success);
                progress.setVisibility(View.GONE);
                generation++;
                if (isBatchMode()) {
                    learnedBatch.put(queueKeys[queueIndex], signal);
                    queueIndex++;
                    if (queueIndex >= queueKeys.length) {
                        finishBatch();
                    } else {
                        ui.postDelayed(() -> {
                            if (!destroyed) {
                                startLearning();
                            }
                        }, 350L);
                    }
                    return;
                }
                Intent data = new Intent();
                data.putExtra(EXTRA_SIGNAL_FREQ, signal.freq);
                data.putExtra(EXTRA_SIGNAL_WIDE, signal.wide);
                data.putExtra(EXTRA_SIGNAL_PATTERN, signal.rawPattern());
                setResult(RESULT_OK, data);
                finish();
            }

            @Override
            public void onError(String detail) {
                if (destroyed || gen != generation) {
                    return;
                }
                running = false;
                setKeepScreenOn(false);
                progress.setVisibility(View.GONE);
                statusView.setText(R.string.ir_learn_failed);
                hintView.setVisibility(View.GONE);
                errorView.setText(localizedError(detail));
                errorView.setVisibility(View.VISIBLE);
                retryButton.setVisibility(View.VISIBLE);
                skipButton.setVisibility(isBatchMode() ? View.VISIBLE : View.GONE);
                updateCloseLabel();
            }
        };
        try {
            learner.start(callback);
        } catch (RuntimeException e) {
            callback.onError(e.getMessage());
        }
    }

    private void skipCurrent() {
        if (!isBatchMode()) {
            return;
        }
        generation++;
        if (running && learner != null) {
            learner.cancel();
        }
        running = false;
        queueIndex++;
        if (queueIndex >= queueKeys.length) {
            finishBatch();
        } else {
            startLearning();
        }
    }

    private void updateCloseLabel() {
        if (isBatchMode() && !learnedBatch.isEmpty()) {
            closeButton.setText(getString(R.string.ir_learn_finish, learnedBatch.size()));
        } else if (running) {
            closeButton.setText(R.string.ir_learn_cancel);
        } else {
            closeButton.setText(R.string.ir_learn_close);
        }
    }

    private void finishBatch() {
        if (learnedBatch.isEmpty()) {
            setResult(RESULT_CANCELED);
            finish();
            return;
        }
        Bundle bundle = new Bundle();
        for (Map.Entry<String, IrSignal> e : new ArrayList<>(learnedBatch.entrySet())) {
            IrSignal sig = e.getValue();
            if (sig == null) {
                continue;
            }
            Bundle item = new Bundle();
            item.putInt(EXTRA_SIGNAL_FREQ, sig.freq);
            item.putInt(EXTRA_SIGNAL_WIDE, sig.wide);
            item.putByteArray(EXTRA_SIGNAL_PATTERN, sig.rawPattern());
            bundle.putBundle(e.getKey(), item);
        }
        Intent data = new Intent();
        data.putExtra(EXTRA_LEARNED_BUNDLE, bundle);
        setResult(RESULT_OK, data);
        finish();
    }

    private String localizedError(String detail) {
        String d = detail == null ? "" : detail.toLowerCase(Locale.US);
        if (d.contains("timeout") || d.contains("no dp 202")) {
            return getString(R.string.ir_learn_error_timeout);
        }
        if (d.contains("connect") || d.contains("closed")
                || d.contains("heartbeat") || d.contains("session")) {
            return getString(R.string.ir_learn_error_connection);
        }
        return getString(R.string.ir_learn_error_generic);
    }

    private void cancelAndFinish() {
        if (destroyed) {
            return;
        }
        generation++;
        if (running && learner != null) {
            learner.cancel();
        }
        running = false;
        setKeepScreenOn(false);
        if (isBatchMode() && !learnedBatch.isEmpty()) {
            finishBatch();
            return;
        }
        setResult(RESULT_CANCELED);
        finish();
    }

    private void setKeepScreenOn(boolean on) {
        if (on) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (running) {
            cancelAndFinish();
        }
    }

    @Override
    public void onBackPressed() {
        cancelAndFinish();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        ui.removeCallbacksAndMessages(null);
        if (running && learner != null) {
            learner.cancel();
        }
        running = false;
        setKeepScreenOn(false);
        super.onDestroy();
    }
}
