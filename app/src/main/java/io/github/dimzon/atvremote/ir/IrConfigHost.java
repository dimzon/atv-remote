/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ir;

/** Мост от панели настроек драйвера к экрану-хосту (аналог Owner/IServiceProvider). */
public interface IrConfigHost {
    void setBusy(boolean busy);

    void showStatus(String text, boolean error);

    void finishWithResult();
}
