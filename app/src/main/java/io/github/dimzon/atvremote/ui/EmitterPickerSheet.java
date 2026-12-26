/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import io.github.dimzon.atvremote.IrEmittersActivity;
import io.github.dimzon.atvremote.R;
import io.github.dimzon.atvremote.UiSettings;
import io.github.dimzon.atvremote.ir.IrEmitterManager;
import io.github.dimzon.atvremote.ir.IrTransport;
import java.util.List;

/**
 * Единый bottom sheet выбора глобального ИК-излучателя с живыми статусами
 * (В сети / Не в сети / Проверка…) и возможностью обучения.
 */
public final class EmitterPickerSheet {
    public interface OnPick {
        void onPick(IrTransport transport);
    }

    private EmitterPickerSheet() {
    }

    public static void show(Activity activity, OnPick listener) {
        IrEmitterManager manager = IrEmitterManager.get();
        manager.init(activity);
        List<IrTransport> transports = manager.transports();
        IrTransport current = manager.resolve();
        String activeId = current == null ? "" : current.id();

        int pad = BottomSheet.dp(activity, 16);
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundResource(R.drawable.bg_sheet);
        root.setPadding(pad, 0, pad, pad);
        root.addView(activity.getLayoutInflater().inflate(R.layout.view_sheet_handle, root, false));

        TextView title = new TextView(activity);
        title.setText(R.string.ir_emitter_select);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(activity.getColor(R.color.color_text_primary));
        title.setPadding(0, BottomSheet.dp(activity, 8), 0, BottomSheet.dp(activity, 8));
        root.addView(title);

        ScrollView scroll = new ScrollView(activity);
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list);
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        root.addView(scroll, scrollLp);

        final Dialog[] holder = new Dialog[1];
        final boolean[] dismissed = {false};

        TypedValue selectable = new TypedValue();
        activity.getTheme().resolveAttribute(
                android.R.attr.selectableItemBackground, selectable, true);

        if (transports.isEmpty()) {
            TextView empty = new TextView(activity);
            empty.setText(R.string.ir_emitters_empty_text);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            empty.setTextColor(activity.getColor(R.color.color_text_secondary));
            empty.setPadding(0, BottomSheet.dp(activity, 8), 0, BottomSheet.dp(activity, 8));
            list.addView(empty);
        } else {
            for (final IrTransport t : transports) {
                boolean isActive = t.id().equals(activeId);
                LinearLayout row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setMinimumHeight(BottomSheet.dp(activity, 56));
                row.setPadding(0, BottomSheet.dp(activity, 6), 0, BottomSheet.dp(activity, 6));
                if (selectable.resourceId != 0) {
                    row.setBackgroundResource(selectable.resourceId);
                }

                LinearLayout texts = new LinearLayout(activity);
                texts.setOrientation(LinearLayout.VERTICAL);
                texts.setLayoutParams(new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                TextView name = new TextView(activity);
                name.setText(manager.displayName(t));
                name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
                name.setTypeface(Typeface.DEFAULT_BOLD);
                name.setTextColor(activity.getColor(
                        isActive ? R.color.color_accent : R.color.color_text_primary));
                texts.addView(name);

                final TextView sub = new TextView(activity);
                final String cap = manager.capabilitySummary(t)
                        + (isActive ? " · " + activity.getString(R.string.ir_emitter_active) : "");
                if ("phone".equals(t.id())) {
                    sub.setText(cap);
                    sub.setTextColor(activity.getColor(
                            isActive ? R.color.color_success : R.color.color_text_secondary));
                } else {
                    sub.setText(activity.getString(R.string.ir_emitter_status_checking)
                            + " · " + cap);
                    sub.setTextColor(activity.getColor(R.color.color_text_secondary));
                    t.probe((ok, detail) -> {
                        if (dismissed[0] || activity.isFinishing() || activity.isDestroyed()) {
                            return;
                        }
                        String state = activity.getString(ok
                                ? R.string.ir_emitter_status_ok : R.string.ir_emitter_status_fail);
                        sub.setText(state + " · " + cap);
                        sub.setTextColor(activity.getColor(ok
                                ? R.color.color_success : R.color.color_danger));
                    });
                }
                sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
                sub.setPadding(0, BottomSheet.dp(activity, 2), 0, 0);
                texts.addView(sub);
                row.addView(texts);

                row.setClickable(true);
                row.setFocusable(true);
                row.setOnClickListener(v -> {
                    new UiSettings(activity).setIrDefaultEmitter(t.id());
                    if (holder[0] != null) {
                        holder[0].dismiss();
                    }
                    if (listener != null) {
                        listener.onPick(t);
                    }
                });
                list.addView(row);
            }
        }

        Button manage = new Button(activity);
        manage.setText(R.string.ir_emitter_settings);
        manage.setAllCaps(false);
        manage.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        manage.setTextColor(activity.getColor(R.color.color_text_primary));
        manage.setBackgroundResource(R.drawable.glass_outline_chip);
        manage.setMinHeight(BottomSheet.dp(activity, 48));
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.topMargin = BottomSheet.dp(activity, 12);
        manage.setLayoutParams(mlp);
        manage.setOnClickListener(v -> {
            if (holder[0] != null) {
                holder[0].dismiss();
            }
            activity.startActivity(new Intent(activity, IrEmittersActivity.class));
        });
        root.addView(manage);

        Dialog dialog = BottomSheet.show(activity, root);
        dialog.setOnDismissListener(d -> dismissed[0] = true);
        holder[0] = dialog;
    }
}
