/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.view.HapticFeedbackConstants;
import android.view.View;

/** Единая короткая вибрация для нажатий (гейт по настройке — у вызывающего). */
public final class Haptics {
    private Haptics() {
    }

    public static void tap(View view) {
        if (view != null) {
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        }
    }
}
