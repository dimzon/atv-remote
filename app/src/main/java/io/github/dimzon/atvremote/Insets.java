/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.app.Activity;
import android.view.View;
import android.view.WindowInsets;

/**
 * Android 15+ включает edge-to-edge: без этого контент уезжает под статус-бар.
 * Инсеты вешаем на content-фрейм активити — framework-only, без AndroidX.
 */
final class Insets {
    private Insets() {
    }

    static void apply(Activity activity) {
        io.github.dimzon.atvremote.ui.FontMode.applyToDecor(activity);
        View content = activity.findViewById(android.R.id.content);
        content.setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(0, insets.getSystemWindowInsetTop(),
                    0, insets.getSystemWindowInsetBottom());
            return insets;
        });
        content.requestApplyInsets();
    }
}
