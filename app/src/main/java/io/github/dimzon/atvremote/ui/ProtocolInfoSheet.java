/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ui;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import io.github.dimzon.atvremote.ProtocolNames;
import io.github.dimzon.atvremote.R;
import io.github.dimzon.atvremote.core.RemoteTV;

/** Справка «О подключении»: возможности текущего протокола и как его подготовить. */
public final class ProtocolInfoSheet {
    private ProtocolInfoSheet() {
    }

    public static void show(Activity activity, String protocol, RemoteTV tv) {
        int pad = BottomSheet.dp(activity, 16);
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundResource(R.drawable.bg_sheet);
        root.setPadding(pad, 0, pad, pad);
        root.addView(activity.getLayoutInflater().inflate(R.layout.view_sheet_handle, root, false));

        TextView title = new TextView(activity);
        title.setText(ProtocolNames.label(protocol));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(activity.getColor(R.color.color_text_primary));
        title.setPadding(0, BottomSheet.dp(activity, 8), 0, BottomSheet.dp(activity, 4));
        root.addView(title);

        if (tv != null) {
            StringBuilder caps = new StringBuilder();
            appendCapability(caps, activity.getString(R.string.proto_info_trackpad));
            if (tv.supportsVoice() || tv.supportsVoiceSearch()) {
                appendCapability(caps, activity.getString(R.string.proto_info_voice));
            }
            if (tv.supportsText()) {
                appendCapability(caps, activity.getString(R.string.proto_info_text));
            }
            if (tv.supportsMouse()) {
                appendCapability(caps, activity.getString(R.string.proto_info_mouse));
            }
            TextView capView = new TextView(activity);
            capView.setText(caps.toString().trim());
            capView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            capView.setLineSpacing(0, 1.15f);
            capView.setTextColor(activity.getColor(R.color.color_text_primary));
            capView.setPadding(0, BottomSheet.dp(activity, 4), 0, BottomSheet.dp(activity, 4));
            root.addView(capView);
        }

        TextView body = new TextView(activity);
        if (RemoteTV.isBluetooth(protocol)) {
            body.setText(RemoteTV.BT_ATVV.equals(protocol) ? R.string.bt_atvv_hint
                    : RemoteTV.BLE.equals(protocol) ? R.string.ble_hint : R.string.protocol_help_bt);
        } else {
            body.setText(R.string.protocol_help_generic);
        }
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        body.setLineSpacing(0, 1.15f);
        body.setTextColor(activity.getColor(R.color.color_text_secondary));
        body.setPadding(0, BottomSheet.dp(activity, 8), 0, 0);
        root.addView(body);

        Button close = new Button(activity);
        close.setText(R.string.ir_wizard_close);
        close.setAllCaps(false);
        close.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        close.setTextColor(activity.getColor(R.color.color_text_primary));
        close.setBackgroundResource(R.drawable.glass_outline_chip);
        close.setMinHeight(BottomSheet.dp(activity, 48));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = BottomSheet.dp(activity, 16);
        close.setLayoutParams(lp);
        root.addView(close);

        final Dialog dialog = BottomSheet.show(activity, root);
        close.setOnClickListener(v -> dialog.dismiss());
    }

    private static void appendCapability(StringBuilder sb, String label) {
        sb.append("• ").append(label).append('\n');
    }
}
