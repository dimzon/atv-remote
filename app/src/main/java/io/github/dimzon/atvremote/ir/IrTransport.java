/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ir;

import io.github.dimzon.atvremote.IrSignal;

/**
 * Полиморфный ИК-передатчик: встроенный телефонный и любой сетевой/Bluetooth.
 * Сигнатуры совпадают с прежним IrEmitter, чтобы ИК-экраны не знали протокол.
 */
public interface IrTransport {
    interface SendCallback {
        void onResult(boolean ok, String detail);
    }

    /** "phone" для встроенного, иначе строковый id записи из БД. */
    String id();

    String displayName();

    /** Дёшево, без сетевого I/O — для UI. */
    boolean isAvailable();

    default boolean supportsLearning() {
        return false;
    }

    void probe(ProbeCallback callback);

    void send(IrSignal signal);

    default void send(IrSignal signal, SendCallback callback) {
        send(signal);
        if (callback != null) {
            callback.onResult(isAvailable(), null);
        }
    }

    boolean transmitBlocking(IrSignal signal);

    default void close() {
    }
}
