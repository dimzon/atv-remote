/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ir.tuya;

import android.os.Handler;
import android.os.Looper;
import io.github.dimzon.atvremote.IrSignal;
import io.github.dimzon.atvremote.core.ProtocolLog;
import io.github.dimzon.atvremote.core.tuya.TuyaLanClient;
import io.github.dimzon.atvremote.ir.IrTransport;
import io.github.dimzon.atvremote.ir.ProbeCallback;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Общая последовательная LAN-сессия одного Tuya-излучателя.
 *
 * <p>Транспорт и обучатель живут на одном соединении и одной очереди: пока идёт
 * обучение, отправка ждёт, а второй TCP к хабу не открывается.
 */
final class TuyaLanSession {
    interface LearnCallbacks {
        void onArmed();

        void onLearned(String base64);

        void onError(String detail);
    }

    private final TuyaIrConfig config;
    private final ProtocolLog log;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Object opLock = new Object();
    private final ExecutorService tx = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "tuya-ir-tx");
        t.setDaemon(true);
        return t;
    });
    private TuyaLanClient client;
    private final AtomicLong learnSeq = new AtomicLong();
    private boolean closed;

    TuyaLanSession(TuyaIrConfig config, ProtocolLog log) {
        this.config = config == null ? TuyaIrConfig.defaultConfig() : config;
        this.log = log == null ? ProtocolLog.NOOP : log;
    }

    boolean isComplete() {
        return config.isComplete();
    }

    void probe(ProbeCallback callback) {
        tx.execute(() -> {
            boolean ok = false;
            String detail = null;
            try {
                synchronized (opLock) {
                    client().probe();
                }
                ok = true;
            } catch (IOException e) {
                detail = e.getMessage();
                dropClient();
            }
            final boolean result = ok;
            final String err = detail;
            ui.post(() -> callback.onResult(result, err));
        });
    }

    void send(IrSignal signal) {
        send(signal, null);
    }

    void send(IrSignal signal, IrTransport.SendCallback callback) {
        if (signal == null || !isComplete()) {
            if (callback != null) {
                ui.post(() -> callback.onResult(false, "invalid config"));
            }
            return;
        }
        tx.execute(() -> {
            String detail;
            synchronized (opLock) {
                detail = transmitWithDetail(signal);
            }
            if (callback != null) {
                final boolean ok = detail == null;
                final String err = detail;
                ui.post(() -> callback.onResult(ok, err));
            }
        });
    }

    boolean transmitBlocking(IrSignal signal) {
        if (signal == null || !isComplete()) {
            return false;
        }
        synchronized (opLock) {
            return transmitWithDetail(signal) == null;
        }
    }

    private String transmitWithDetail(IrSignal signal) {
        try {
            client().sendIrRaw(signal.freq, signal.pattern());
            return null;
        } catch (RuntimeException | IOException e) {
            String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            log.log("tuya " + config.ip + " send failed: " + msg);
            dropClient();
            return msg;
        }
    }

    void learn(long timeoutMs, LearnCallbacks callbacks) {
        final long seq = learnSeq.incrementAndGet();
        tx.execute(() -> {
            synchronized (opLock) {
                if (closed || seq != learnSeq.get()) {
                    return;
                }
                try {
                    String b64 = client().learn(timeoutMs,
                            () -> {
                                if (seq == learnSeq.get()) {
                                    ui.post(callbacks::onArmed);
                                }
                            });
                    if (seq != learnSeq.get()) {
                        return;
                    }
                    ui.post(() -> callbacks.onLearned(b64));
                } catch (IOException e) {
                    if (seq == learnSeq.get()) {
                        ui.post(() -> callbacks.onError(e.getMessage()));
                    }
                } catch (RuntimeException e) {
                    if (seq == learnSeq.get()) {
                        ui.post(() -> callbacks.onError(e.getMessage()));
                    }
                }
            }
        });
    }

    void cancelLearn() {
        learnSeq.incrementAndGet();
        TuyaLanClient c;
        synchronized (this) {
            c = client;
        }
        if (c != null) {
            c.cancelLearn();
        }
    }

    private synchronized TuyaLanClient client() throws IOException {
        if (closed) {
            throw new IOException("tuya session closed");
        }
        if (client == null) {
            TuyaLanClient.Version v = "3.3".equals(config.version)
                    ? TuyaLanClient.Version.V3_3 : TuyaLanClient.Version.V3_5;
            client = new TuyaLanClient(config.ip, config.port, config.devId,
                    config.localKey, v, log);
            client.setTimeouts(4000, 4000, 3000);
        }
        return client;
    }

    private void dropClient() {
        TuyaLanClient old;
        synchronized (this) {
            old = client;
            client = null;
        }
        if (old != null) {
            try {
                old.close();
            } catch (Exception ignored) {
            }
        }
    }

    void close() {
        learnSeq.incrementAndGet();
        TuyaLanClient old;
        synchronized (this) {
            closed = true;
            old = client;
            client = null;
        }
        if (old != null) {
            try {
                old.close();
            } catch (Exception ignored) {
            }
        }
        tx.shutdownNow();
    }
}
