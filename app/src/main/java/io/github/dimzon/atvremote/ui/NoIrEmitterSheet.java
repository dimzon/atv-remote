/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ui;

import android.app.Activity;
import android.app.Dialog;
import android.view.View;
import io.github.dimzon.atvremote.R;

/** Шит «нет ИК-излучателя»: ведёт в экран ИК-излучателей вместо тупика. */
public final class NoIrEmitterSheet {
    private NoIrEmitterSheet() {
    }

    public static void show(Activity activity, Runnable onOpenEmitters) {
        View view = activity.getLayoutInflater().inflate(R.layout.sheet_no_ir_emitter, null);
        final Dialog[] holder = new Dialog[1];
        view.findViewById(R.id.no_ir_open).setOnClickListener(v -> {
            if (holder[0] != null) {
                holder[0].dismiss();
            }
            if (onOpenEmitters != null) {
                onOpenEmitters.run();
            }
        });
        view.findViewById(R.id.no_ir_cancel).setOnClickListener(v -> {
            if (holder[0] != null) {
                holder[0].dismiss();
            }
        });
        holder[0] = BottomSheet.show(activity, view);
    }
}
