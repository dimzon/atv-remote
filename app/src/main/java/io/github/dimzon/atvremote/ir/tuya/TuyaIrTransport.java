/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ir.tuya;

import io.github.dimzon.atvremote.IrSignal;
import io.github.dimzon.atvremote.core.ProtocolLog;
import io.github.dimzon.atvremote.ir.IrEmitterRecord;
import io.github.dimzon.atvremote.ir.IrTransport;
import io.github.dimzon.atvremote.ir.ProbeCallback;

/** Транспорт Tuya LAN: одна последовательная очередь, ленивый reconnect, без повторов ИК. */
public final class TuyaIrTransport implements IrTransport {
    private final IrEmitterRecord record;
    private final TuyaIrConfig config;
    private final TuyaLanSession session;

    public TuyaIrTransport(IrEmitterRecord record, TuyaIrConfig config, ProtocolLog log) {
        this(record, config, log, new TuyaLanSession(config, log));
    }

    TuyaIrTransport(IrEmitterRecord record, TuyaIrConfig config, ProtocolLog log,
                    TuyaLanSession session) {
        this.record = record;
        this.config = config == null ? TuyaIrConfig.defaultConfig() : config;
        this.session = session == null ? new TuyaLanSession(this.config, log) : session;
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
    public boolean supportsLearning() {
        return true;
    }

    @Override
    public void probe(ProbeCallback callback) {
        session.probe(callback);
    }

    @Override
    public void send(IrSignal signal) {
        send(signal, null);
    }

    @Override
    public void send(IrSignal signal, SendCallback callback) {
        if (signal == null || !isAvailable()) {
            if (callback != null) {
                callback.onResult(false, null);
            }
            return;
        }
        session.send(signal, callback);
    }

    @Override
    public boolean transmitBlocking(IrSignal signal) {
        if (signal == null || !isAvailable()) {
            return false;
        }
        return session.transmitBlocking(signal);
    }

    @Override
    public void close() {
        session.close();
    }
}
