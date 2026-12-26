/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ir;

import io.github.dimzon.atvremote.IrSignal;

/**
 * Дополнительный полиморфный продукт драйвера: обучение ИК-кнопки с излучателя.
 * Реализуется не каждым драйвером (например, Tuya — через study/DP 202).
 */
public interface IrLearner {
    void start(LearnCallback callback);

    void cancel();

    interface LearnCallback {
        /** Излучатель вооружён (study/ACK) и готов принимать кнопку. */
        default void onArmed() {
        }

        void onLearned(IrSignal signal);

        void onError(String detail);
    }
}
