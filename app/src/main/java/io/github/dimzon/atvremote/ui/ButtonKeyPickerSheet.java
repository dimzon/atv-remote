/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ui;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import io.github.dimzon.atvremote.IrRemoteActivity;
import io.github.dimzon.atvremote.R;
import java.util.Locale;

/** Поиск и выбор известной ИК-кнопки (bottom sheet вместо длинного AlertDialog). */
public final class ButtonKeyPickerSheet {
    public interface OnPick {
        void onPick(String key);
    }

    private ButtonKeyPickerSheet() {
    }

    public static void show(Activity activity, String[] keys, OnPick listener) {
        int pad = BottomSheet.dp(activity, 16);
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundResource(R.drawable.bg_sheet);
        root.setPadding(pad, 0, pad, pad);
        root.addView(activity.getLayoutInflater().inflate(R.layout.view_sheet_handle, root, false));

        TextView title = new TextView(activity);
        title.setText(R.string.ir_pool_wellknown);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(activity.getColor(R.color.color_text_primary));
        title.setPadding(0, BottomSheet.dp(activity, 8), 0, BottomSheet.dp(activity, 4));
        root.addView(title);

        EditText search = new EditText(activity);
        search.setSingleLine(true);
        search.setHint(R.string.ir_key_search_hint);
        search.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        search.setTextColor(activity.getColor(R.color.color_text_primary));
        search.setHintTextColor(activity.getColor(R.color.color_text_secondary));
        search.setBackgroundResource(R.drawable.glass_outline_rect);
        search.setPadding(BottomSheet.dp(activity, 12), BottomSheet.dp(activity, 10),
                BottomSheet.dp(activity, 12), BottomSheet.dp(activity, 10));
        root.addView(search);

        ScrollView scroll = new ScrollView(activity);
        int height = Math.min(320,
                (int) (activity.getResources().getDisplayMetrics().heightPixels * 0.42f
                        / activity.getResources().getDisplayMetrics().density));
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, BottomSheet.dp(activity, height));
        scrollLp.topMargin = BottomSheet.dp(activity, 8);
        scroll.setLayoutParams(scrollLp);
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list);
        root.addView(scroll);

        final Dialog dialog = BottomSheet.show(activity, root);
        TypedValue selectable = new TypedValue();
        activity.getTheme().resolveAttribute(
                android.R.attr.selectableItemBackground, selectable, true);

        final Runnable[] refresh = new Runnable[1];
        refresh[0] = () -> {
            list.removeAllViews();
            String query = search.getText().toString().trim().toLowerCase(Locale.ROOT);
            for (String key : keys) {
                String label = IrRemoteActivity.labelFor(key) + " · " + key;
                if (!query.isEmpty() && !label.toLowerCase(Locale.ROOT).contains(query)) {
                    continue;
                }
                TextView row = new TextView(activity);
                row.setText(label);
                row.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
                row.setTextColor(activity.getColor(R.color.color_text_primary));
                row.setPadding(0, BottomSheet.dp(activity, 12), 0, BottomSheet.dp(activity, 12));
                row.setMinHeight(BottomSheet.dp(activity, 44));
                if (selectable.resourceId != 0) {
                    row.setBackgroundResource(selectable.resourceId);
                }
                row.setClickable(true);
                row.setFocusable(true);
                final String picked = key;
                row.setOnClickListener(v -> {
                    dialog.dismiss();
                    if (listener != null) {
                        listener.onPick(picked);
                    }
                });
                list.addView(row, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
        };
        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                refresh[0].run();
            }
        });
        refresh[0].run();
    }
}
