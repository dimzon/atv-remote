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
    /** "phone" для встроенного, иначе строковый id записи из БД. */
    String id();

    String displayName();

    /** Дёшево, без сетевого I/O — для UI. */
    boolean isAvailable();

    void probe(ProbeCallback callback);

    void send(IrSignal signal);

    boolean transmitBlocking(IrSignal signal);

    default void close() {
    }
}
