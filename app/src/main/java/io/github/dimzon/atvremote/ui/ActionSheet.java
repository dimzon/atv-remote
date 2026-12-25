/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ui;

import android.app.Activity;
import android.app.Dialog;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import io.github.dimzon.atvremote.R;

/** Универсальный список действий в bottom sheet (меню строки, шиты выбора действий). */
public final class ActionSheet {
    public interface OnItemClickListener {
        void onItem(int index);
    }

    private ActionSheet() {
    }

    public static Dialog show(Activity activity, CharSequence title, String[] items,
                              OnItemClickListener listener) {
        int pad = BottomSheet.dp(activity, 16);
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundResource(R.drawable.bg_sheet);
        root.setPadding(pad, BottomSheet.dp(activity, 8), pad, pad);

        View handle = new View(activity);
        LinearLayout.LayoutParams handleLp =
                new LinearLayout.LayoutParams(BottomSheet.dp(activity, 32), BottomSheet.dp(activity, 4));
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        handle.setLayoutParams(handleLp);
        handle.setBackgroundColor(0x33FFFFFF);
        root.addView(handle);

        if (title != null && title.length() > 0) {
            TextView heading = new TextView(activity);
            heading.setText(title);
            heading.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            heading.setTextColor(activity.getColor(R.color.color_text_primary));
            heading.setPadding(0, BottomSheet.dp(activity, 14), 0, BottomSheet.dp(activity, 6));
            root.addView(heading);
        }

        TypedValue selectable = new TypedValue();
        activity.getTheme().resolveAttribute(
                android.R.attr.selectableItemBackground, selectable, true);

        final Dialog[] holder = new Dialog[1];
        for (int i = 0; i < items.length; i++) {
            final int index = i;
            TextView row = new TextView(activity);
            row.setText(items[i]);
            row.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            row.setTextColor(activity.getColor(R.color.color_text_primary));
            row.setPadding(BottomSheet.dp(activity, 4), BottomSheet.dp(activity, 14),
                    BottomSheet.dp(activity, 4), BottomSheet.dp(activity, 14));
            row.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            if (selectable.resourceId != 0) {
                row.setBackgroundResource(selectable.resourceId);
            }
            row.setClickable(true);
            row.setFocusable(true);
            row.setOnClickListener(v -> {
                if (holder[0] != null) {
                    holder[0].dismiss();
                }
                if (listener != null) {
                    listener.onItem(index);
                }
            });
            root.addView(row);
        }
        holder[0] = BottomSheet.show(activity, root);
        return holder[0];
    }
}
