/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ui;

import android.app.Activity;
import android.app.Dialog;
import android.view.View;
import android.widget.TextView;
import io.github.dimzon.atvremote.R;

/** Короткая справка по подготовке ТВ/протокола (bottom sheet). */
public final class ProtocolHelpSheet {
    private ProtocolHelpSheet() {
    }

    public static void show(Activity activity, String title) {
        View view = activity.getLayoutInflater().inflate(R.layout.sheet_protocol_help, null);
        ((TextView) view.findViewById(R.id.help_title)).setText(title);
        final Dialog[] holder = new Dialog[1];
        view.findViewById(R.id.help_close).setOnClickListener(v -> {
            if (holder[0] != null) {
                holder[0].dismiss();
            }
        });
        holder[0] = BottomSheet.show(activity, view);
    }
}
