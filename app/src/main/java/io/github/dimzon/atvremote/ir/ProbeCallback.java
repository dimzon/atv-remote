/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ir;

/** Результат асинхронной проверки связи с излучателем. */
public interface ProbeCallback {
    /** detail — короткая техническая причина при ошибке (без секретов), иначе null. */
    void onResult(boolean ok, String detail);
}
