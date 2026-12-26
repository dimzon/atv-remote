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

    /** UID редактируемой записи, либо -1 для нового излучателя. */
    default long editingUid() {
        return -1L;
    }

    /** Уже сохранённый излучатель узнан и обновлён в БД. */
    default void onExistingEmitterUpdated(IrEmitterRecord record) {
    }

    /** Общая identity приложения (нужна драйверам, которые ставят подпись/сопрягаются по TLS). */
    default io.github.dimzon.atvremote.core.IdentityStore identity() {
        return null;
    }
}
