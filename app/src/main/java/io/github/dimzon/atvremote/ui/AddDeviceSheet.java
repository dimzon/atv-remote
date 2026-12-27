/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ui;

import android.app.Activity;
import android.app.Dialog;
import android.view.View;
import io.github.dimzon.atvremote.R;

/** Шит «Добавить устройство»: найти в сети / ТВ по IP / ИК-пульт. */
public final class AddDeviceSheet {
    private AddDeviceSheet() {
    }

    public static void show(Activity activity, Runnable onScan, Runnable onIp, Runnable onBt,
                            Runnable onIr, Runnable onImport) {
        View view = activity.getLayoutInflater().inflate(R.layout.sheet_add_device, null);
        final Dialog[] holder = new Dialog[1];
        view.findViewById(R.id.sheet_scan).setOnClickListener(v -> {
            if (holder[0] != null) {
                holder[0].dismiss();
            }
            if (onScan != null) {
                onScan.run();
            }
        });
        view.findViewById(R.id.sheet_ip).setOnClickListener(v -> {
            if (holder[0] != null) {
                holder[0].dismiss();
            }
            if (onIp != null) {
                onIp.run();
            }
        });
        view.findViewById(R.id.sheet_bt).setOnClickListener(v -> {
            if (holder[0] != null) {
                holder[0].dismiss();
            }
            if (onBt != null) {
                onBt.run();
            }
        });
        view.findViewById(R.id.sheet_ir).setOnClickListener(v -> {
            if (holder[0] != null) {
                holder[0].dismiss();
            }
            if (onIr != null) {
                onIr.run();
            }
        });
        view.findViewById(R.id.sheet_import).setOnClickListener(v -> {
            if (holder[0] != null) {
                holder[0].dismiss();
            }
            if (onImport != null) {
                onImport.run();
            }
        });
        holder[0] = BottomSheet.show(activity, view);
    }
}
