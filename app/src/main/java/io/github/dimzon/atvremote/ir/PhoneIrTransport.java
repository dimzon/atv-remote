/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ir;

import android.content.Context;
import io.github.dimzon.atvremote.IrEmitter;
import io.github.dimzon.atvremote.IrSignal;

/** Встроенный ИК-передатчик телефона (обёртка ConsumerIrManager). */
public final class PhoneIrTransport implements IrTransport {
    private final IrEmitter emitter;

    public PhoneIrTransport(Context context) {
        emitter = new IrEmitter(context);
    }

    @Override
    public String id() {
        return "phone";
    }

    @Override
    public String displayName() {
        return "Phone IR";
    }

    @Override
    public boolean isAvailable() {
        return emitter.isAvailable();
    }

    @Override
    public void probe(ProbeCallback callback) {
        callback.onResult(isAvailable(), null);
    }

    @Override
    public void send(IrSignal signal) {
        emitter.send(signal);
    }

    @Override
    public boolean transmitBlocking(IrSignal signal) {
        return emitter.transmitBlocking(signal);
    }

    @Override
    public void close() {
        emitter.shutdown();
    }
}
