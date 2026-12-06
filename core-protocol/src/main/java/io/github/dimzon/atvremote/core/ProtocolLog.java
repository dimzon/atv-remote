/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

/** Трейс протокола: заменяет мок-сервер при отладке на живом ТВ. */
public interface ProtocolLog {
    ProtocolLog NOOP = message -> { };

    void log(String message);
}
