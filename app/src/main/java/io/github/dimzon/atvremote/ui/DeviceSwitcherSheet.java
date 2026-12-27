/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import io.github.dimzon.atvremote.Device;
import io.github.dimzon.atvremote.ProtocolIcon;
import io.github.dimzon.atvremote.ProtocolNames;
import io.github.dimzon.atvremote.R;
import java.util.List;

/** Быстрый выбор ТВ из шапки пульта + «Все ТВ…», «Добавить ТВ…», «О подключении…». */
public final class DeviceSwitcherSheet {
    public interface Listener {
        void onPick(Device device);

        void onAll();

        void onAdd();

        void onAddBluetooth();

        void onInfo();
    }

    private DeviceSwitcherSheet() {
    }

    public static void show(Activity activity, List<Device> devices, String currentKey,
                            Listener listener) {
        int pad = BottomSheet.dp(activity, 16);
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundResource(R.drawable.bg_sheet);
        root.setPadding(pad, 0, pad, pad);
        root.addView(activity.getLayoutInflater().inflate(R.layout.view_sheet_handle, root, false));

        TextView title = new TextView(activity);
        title.setText(R.string.switcher_title);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(activity.getColor(R.color.color_text_primary));
        title.setPadding(0, BottomSheet.dp(activity, 8), 0, BottomSheet.dp(activity, 8));
        root.addView(title);

        final Dialog[] holder = new Dialog[1];
        TypedValue selectable = new TypedValue();
        activity.getTheme().resolveAttribute(
                android.R.attr.selectableItemBackground, selectable, true);

        if (devices == null || devices.isEmpty()) {
            TextView empty = new TextView(activity);
            empty.setText(R.string.switcher_empty);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            empty.setTextColor(activity.getColor(R.color.color_text_secondary));
            empty.setPadding(0, BottomSheet.dp(activity, 8), 0, BottomSheet.dp(activity, 8));
            root.addView(empty);
        } else {
            for (Device device : devices) {
                final Device target = device;
                boolean current = currentKey != null && currentKey.equals(device.uiKey());
                LinearLayout row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setMinimumHeight(BottomSheet.dp(activity, 56));
                row.setPadding(0, BottomSheet.dp(activity, 6), 0, BottomSheet.dp(activity, 6));
                if (selectable.resourceId != 0) {
                    row.setBackgroundResource(selectable.resourceId);
                }
                ImageView icon = new ImageView(activity);
                icon.setImageResource(ProtocolIcon.of(device.protocol));
                LinearLayout.LayoutParams iconLp =
                        new LinearLayout.LayoutParams(BottomSheet.dp(activity, 24),
                                BottomSheet.dp(activity, 24));
                iconLp.setMarginEnd(BottomSheet.dp(activity, 12));
                row.addView(icon, iconLp);

                LinearLayout texts = new LinearLayout(activity);
                texts.setOrientation(LinearLayout.VERTICAL);
                texts.setLayoutParams(new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                TextView name = new TextView(activity);
                name.setText(device.name);
                name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
                name.setTypeface(Typeface.DEFAULT_BOLD);
                name.setTextColor(activity.getColor(
                        current ? R.color.color_accent : R.color.color_text_primary));
                texts.addView(name);
                String sub = (device.isBluetooth() ? device.host : device.key()) + " · "
                        + ProtocolNames.label(device.protocol)
                        + (current ? " · " + activity.getString(R.string.current_tv) : "");
                TextView subtitle = new TextView(activity);
                subtitle.setText(sub);
                subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
                subtitle.setTextColor(activity.getColor(R.color.color_text_secondary));
                texts.addView(subtitle);
                row.addView(texts);

                row.setClickable(true);
                row.setFocusable(true);
                row.setOnClickListener(v -> {
                    if (holder[0] != null) {
                        holder[0].dismiss();
                    }
                    if (listener != null) {
                        listener.onPick(target);
                    }
                });
                root.addView(row);
            }
        }

        addFooterAction(activity, root, holder, R.string.switcher_all, selectable,
                listener == null ? null : listener::onAll);
        addFooterAction(activity, root, holder, R.string.switcher_add, selectable,
                listener == null ? null : listener::onAdd);
        addFooterAction(activity, root, holder, R.string.add_bt_remote, selectable,
                listener == null ? null : listener::onAddBluetooth);
        addFooterAction(activity, root, holder, R.string.switcher_info, selectable,
                listener == null ? null : listener::onInfo);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(root);
        holder[0] = BottomSheet.show(activity, scroll);
    }

    private interface Action {
        void run();
    }

    private static void addFooterAction(Activity activity, LinearLayout root,
                                        Dialog[] holder, int titleRes, TypedValue selectable,
                                        Action action) {
        TextView row = new TextView(activity);
        row.setText(titleRes);
        row.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        row.setTextColor(activity.getColor(R.color.color_accent));
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinHeight(BottomSheet.dp(activity, 44));
        row.setPadding(0, BottomSheet.dp(activity, 4), 0, BottomSheet.dp(activity, 4));
        if (selectable.resourceId != 0) {
            row.setBackgroundResource(selectable.resourceId);
        }
        row.setClickable(true);
        row.setFocusable(true);
        row.setOnClickListener(v -> {
            if (holder[0] != null) {
                holder[0].dismiss();
            }
            if (action != null) {
                action.run();
            }
        });
        root.addView(row);
    }
}
