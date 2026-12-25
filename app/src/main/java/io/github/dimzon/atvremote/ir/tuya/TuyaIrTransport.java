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
import io.github.dimzon.atvremote.ir.IrEmitterRecord;
import io.github.dimzon.atvremote.ir.ProbeCallback;
import io.github.dimzon.atvremote.ir.IrTransport;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Транспорт Tuya LAN: одна последовательная очередь, ленивый reconnect, без повторов ИК. */
public final class TuyaIrTransport implements IrTransport {
    private final IrEmitterRecord record;
    private final TuyaIrConfig config;
    private final ProtocolLog log;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Object sendLock = new Object();
    private final ExecutorService tx = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "tuya-ir-tx");
        t.setDaemon(true);
        return t;
    });
    private TuyaLanClient client;

    public TuyaIrTransport(IrEmitterRecord record, TuyaIrConfig config, ProtocolLog log) {
        this.record = record;
        this.config = config;
        this.log = log;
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
        tx.execute(() -> {
            boolean ok = false;
            String detail = null;
            try {
                client().probe();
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

    @Override
    public void send(IrSignal signal) {
        if (signal == null || !isAvailable()) {
            return;
        }
        tx.execute(() -> {
            synchronized (sendLock) {
                transmit(signal);
            }
        });
    }

    @Override
    public boolean transmitBlocking(IrSignal signal) {
        if (signal == null || !isAvailable()) {
            return false;
        }
        synchronized (sendLock) {
            return transmit(signal);
        }
    }

    private boolean transmit(IrSignal signal) {
        try {
            client().sendIrRaw(signal.freq, signal.pattern());
            return true;
        } catch (RuntimeException | IOException e) {
            log.log("tuya " + config.ip + " send failed: " + e.getMessage());
            dropClient();
            return false;
        }
    }

    private synchronized TuyaLanClient client() {
        if (client == null) {
            TuyaLanClient.Version v = "3.3".equals(config.version)
                    ? TuyaLanClient.Version.V3_3 : TuyaLanClient.Version.V3_5;
            client = new TuyaLanClient(config.ip, config.port, config.devId,
                    config.localKey, v, log);
            client.setTimeouts(4000, 4000, 3000);
        }
        return client;
    }

    private synchronized void dropClient() {
        if (client != null) {
            try {
                client.close();
            } catch (Exception ignored) {
            }
            client = null;
        }
    }

    @Override
    public void close() {
        dropClient();
        tx.shutdownNow();
    }
}
