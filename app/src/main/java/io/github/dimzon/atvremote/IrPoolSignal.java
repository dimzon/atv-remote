/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

/** Extra signal in the edit-only pool: not a button until assigned a key. */
public final class IrPoolSignal {
    public final IrSignal signal;
    /** Comma-separated suggested canonical button keys, or null. */
    public final String hint;

    public IrPoolSignal(IrSignal signal, String hint) {
        this.signal = signal;
        this.hint = hint;
    }
}
