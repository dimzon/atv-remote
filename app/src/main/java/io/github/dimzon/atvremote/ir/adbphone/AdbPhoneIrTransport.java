/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ir.adbphone;

import android.os.Handler;
import android.os.Looper;
import io.github.dimzon.atvremote.IrSignal;
import io.github.dimzon.atvremote.core.ProtocolLog;
import io.github.dimzon.atvremote.core.adbir.AdbIrPhoneSession;
import io.github.dimzon.atvremote.ir.IdentityFiles;
import io.github.dimzon.atvremote.ir.IrEmitterManager;
import io.github.dimzon.atvremote.ir.IrEmitterRecord;
import io.github.dimzon.atvremote.ir.IrTransport;
import io.github.dimzon.atvremote.ir.ProbeCallback;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Сетевой ИК-излучатель на телефоне с ИК-передатчиком по ADB (classic 5555 или TLS
 * wireless debugging). Переиспользует {@link AdbIrPhoneSession} из core-protocol.
 */
public final class AdbPhoneIrTransport implements IrTransport {
    private final IrEmitterRecord record;
    private final AdbPhoneIrConfig config;
    private final ProtocolLog log;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "adb-ir-probe");
        t.setDaemon(true);
        return t;
    });
    private AdbIrPhoneSession session;

    public AdbPhoneIrTransport(IrEmitterRecord record, AdbPhoneIrConfig config, ProtocolLog log) {
        this.record = record;
        this.config = config == null ? AdbPhoneIrConfig.defaultConfig() : config;
        this.log = log == null ? ProtocolLog.NOOP : log;
    }

    private synchronized AdbIrPhoneSession session() {
        if (session == null) {
            session = new AdbIrPhoneSession(config.ip, config.port,
                    IdentityFiles.load(IrEmitterManager.get().context()), log);
        }
        return session;
    }

    @Override
    public String id() {
        return record.transportId();
    }

    @Override
    public String displayName() {
        return record.name;
    }

    @Override
    public boolean isAvailable() {
        return config.isComplete();
    }

    @Override
    public void probe(ProbeCallback callback) {
        if (!config.isComplete()) {
            callback.onResult(false, "invalid config");
            return;
        }
        io.execute(() -> {
            String err = session().probe();
            ui.post(() -> callback.onResult(err == null, err));
        });
    }

    @Override
    public void send(IrSignal signal) {
        send(signal, null);
    }

    @Override
    public void send(IrSignal signal, SendCallback callback) {
        if (signal == null || !config.isComplete()) {
            if (callback != null) {
                callback.onResult(false, "invalid config");
            }
            return;
        }
        int freq = signal.freq;
        int[] pattern;
        try {
            pattern = signal.pattern();
        } catch (RuntimeException e) {
            if (callback != null) {
                callback.onResult(false, "bad pattern");
            }
            return;
        }
        session().send(freq, pattern, (ok, detail) -> {
            if (callback != null) {
                ui.post(() -> callback.onResult(ok, detail));
            }
        });
    }

    @Override
    public boolean transmitBlocking(IrSignal signal) {
        if (signal == null || !config.isComplete()) {
            return false;
        }
        try {
            return session().transmitBlocking(signal.freq, signal.pattern());
        } catch (RuntimeException e) {
            return false;
        }
    }

    @Override
    public void close() {
        AdbIrPhoneSession s;
        synchronized (this) {
            s = session;
            session = null;
        }
        if (s != null) {
            s.close();
        }
        io.shutdownNow();
    }
}
