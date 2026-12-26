/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ProgressBar;
import android.widget.TextView;
import io.github.dimzon.atvremote.ir.IrEmitterManager;
import io.github.dimzon.atvremote.ir.IrLearner;
import io.github.dimzon.atvremote.ir.IrTransport;
import java.util.Locale;

/**
 * Самостоятельный экран обучения ИК-кнопки. Не знает, откуда его вызвали:
 * получает id излучателя, возвращает IrSignal через extras.
 */
public final class IrLearnActivity extends Activity {
    public static final String EXTRA_EMITTER_ID = "emitter_id";
    public static final String EXTRA_BUTTON_LABEL = "button_label";
    public static final String EXTRA_SIGNAL_FREQ = "signal_freq";
    public static final String EXTRA_SIGNAL_WIDE = "signal_wide";
    public static final String EXTRA_SIGNAL_PATTERN = "signal_pattern";

    private IrLearner learner;
    private TextView targetView;
    private TextView statusView;
    private TextView hintView;
    private TextView errorView;
    private ProgressBar progress;
    private Button retryButton;
    private Button closeButton;
    private int generation;
    private boolean running;
    private boolean destroyed;
    private String emitterId;
    private String buttonLabel;

    public static Intent intent(Context context, String emitterId, String buttonLabel) {
        Intent intent = new Intent(context, IrLearnActivity.class);
        intent.putExtra(EXTRA_EMITTER_ID, emitterId == null ? "" : emitterId);
        intent.putExtra(EXTRA_BUTTON_LABEL, buttonLabel == null ? "" : buttonLabel);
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
        closeButton = findViewById(R.id.ir_learn_close);
        retryButton.setOnClickListener(v -> startLearning());
        closeButton.setOnClickListener(v -> cancelAndFinish());

        IrEmitterManager manager = IrEmitterManager.get();
        manager.init(this);
        emitterId = getIntent().getStringExtra(EXTRA_EMITTER_ID);
        buttonLabel = getIntent().getStringExtra(EXTRA_BUTTON_LABEL);
        if (buttonLabel == null) {
            buttonLabel = "";
        }
        IrTransport transport = null;
        if (emitterId != null && !emitterId.isEmpty()) {
            transport = manager.byId(emitterId);
        } else {
            transport = manager.resolve();
            if (transport != null) {
                emitterId = transport.id();
            }
        }
        String emitterName = transport != null
                ? manager.displayName(transport) : getString(R.string.ir_learn_unknown_emitter);
        if (buttonLabel.isEmpty()) {
            targetView.setText(getString(R.string.ir_learn_emitter, emitterName));
        } else {
            targetView.setText(getString(R.string.ir_learn_target, emitterName, buttonLabel));
        }
        learner = manager.learnerFor(emitterId);
        if (learner == null) {
            showUnsupported();
        } else {
            startLearning();
        }
    }

    private void showUnsupported() {
        running = false;
        progress.setVisibility(View.GONE);
        statusView.setText(R.string.ir_learn_unsupported);
        hintView.setText(R.string.ir_learn_unsupported_hint);
        hintView.setVisibility(View.VISIBLE);
        errorView.setVisibility(View.GONE);
        retryButton.setVisibility(View.GONE);
        closeButton.setText(R.string.ir_learn_close);
    }

    private void startLearning() {
        if (learner == null || destroyed) {
            return;
        }
        final int gen = ++generation;
        running = true;
        setKeepScreenOn(true);
        progress.setVisibility(View.VISIBLE);
        statusView.setText(R.string.ir_learn_preparing);
        hintView.setVisibility(View.GONE);
        errorView.setVisibility(View.GONE);
        retryButton.setVisibility(View.GONE);
        closeButton.setText(R.string.ir_learn_cancel);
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
                closeButton.setText(R.string.ir_learn_close);
            }
        };
        try {
            learner.start(callback);
        } catch (RuntimeException e) {
            callback.onError(e.getMessage());
        }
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
        if (running && learner != null) {
            learner.cancel();
        }
        running = false;
        setKeepScreenOn(false);
        super.onDestroy();
    }
}
