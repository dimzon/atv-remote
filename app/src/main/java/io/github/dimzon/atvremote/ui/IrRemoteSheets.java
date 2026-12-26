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
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import io.github.dimzon.atvremote.IrRemote;
import io.github.dimzon.atvremote.IrRemoteActivity;
import io.github.dimzon.atvremote.R;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Шторки «123» и сгруппированная «Ещё» для компактного одноручного режима ИК-пульта.
 */
public final class IrRemoteSheets {
    public interface OnKey {
        void onKey(String key);
    }

    private static final String[] NUMBER_KEYS = {
            "1", "2", "3",
            "4", "5", "6",
            "7", "8", "9",
            "ch_prev", "0", "last"
    };

    private static final Set<String> MEDIA_KEYS = new LinkedHashSet<>(Arrays.asList(
            "rew", "play", "ff", "prev", "play_pause", "next", "pause", "stop", "record", "eject",
            "repeat", "audio", "subtitle"
    ));

    private static final Set<String> INPUT_KEYS = new LinkedHashSet<>(Arrays.asList(
            "input", "info", "guide", "exit", "list", "aspect", "zoom", "setup", "tools",
            "teletext", "favorite", "recall", "page_up", "page_down", "search"
    ));

    private static final Set<String> COLOR_KEYS = new LinkedHashSet<>(Arrays.asList(
            "red", "green", "yellow", "blue"
    ));

    private IrRemoteSheets() {
    }

    public static void showNumbers(Activity activity, IrRemote remote, OnKey onKey) {
        if (activity == null || remote == null) {
            return;
        }
        int pad = BottomSheet.dp(activity, 16);
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundResource(R.drawable.bg_sheet);
        root.setPadding(pad, 0, pad, pad);
        root.addView(activity.getLayoutInflater().inflate(R.layout.view_sheet_handle, root, false));

        TextView title = new TextView(activity);
        title.setText(R.string.ir_sheet_numbers);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(activity.getColor(R.color.color_text_primary));
        title.setPadding(0, BottomSheet.dp(activity, 8), 0, BottomSheet.dp(activity, 12));
        root.addView(title);

        for (int r = 0; r < 4; r++) {
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setBaselineAligned(false);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = BottomSheet.dp(activity, 6);
            for (int c = 0; c < 3; c++) {
                final String key = NUMBER_KEYS[r * 3 + c];
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        0, BottomSheet.dp(activity, 52), 1f);
                if (c > 0) {
                    lp.setMarginStart(BottomSheet.dp(activity, 6));
                }
                if (remote.has(key)) {
                    Button b = keyButton(activity, key, onKey);
                    row.addView(b, lp);
                } else {
                    row.addView(new View(activity), lp);
                }
            }
            root.addView(row, rlp);
        }
        BottomSheet.show(activity, root);
    }

    public static void showMore(Activity activity, IrRemote remote, List<String> keys, OnKey onKey) {
        if (activity == null || remote == null || keys == null || keys.isEmpty()) {
            return;
        }
        int pad = BottomSheet.dp(activity, 16);
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundResource(R.drawable.bg_sheet);
        root.setPadding(pad, 0, pad, pad);
        root.addView(activity.getLayoutInflater().inflate(R.layout.view_sheet_handle, root, false));

        TextView title = new TextView(activity);
        title.setText(R.string.ir_extra_buttons);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(activity.getColor(R.color.color_text_primary));
        title.setPadding(0, BottomSheet.dp(activity, 8), 0, BottomSheet.dp(activity, 8));
        root.addView(title);

        ScrollView scroll = new ScrollView(activity);
        int maxH = Math.min(440,
                (int) (activity.getResources().getDisplayMetrics().heightPixels * 0.56f
                        / activity.getResources().getDisplayMetrics().density));
        scroll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, BottomSheet.dp(activity, maxH)));
        final LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(body);
        root.addView(scroll);

        List<String> media = new ArrayList<>();
        List<String> inputs = new ArrayList<>();
        List<String> colors = new ArrayList<>();
        List<String> other = new ArrayList<>();
        for (String key : keys) {
            if (MEDIA_KEYS.contains(key)) {
                media.add(key);
            } else if (INPUT_KEYS.contains(key)) {
                inputs.add(key);
            } else if (COLOR_KEYS.contains(key)) {
                colors.add(key);
            } else {
                other.add(key);
            }
        }
        addGroup(activity, body, R.string.ir_more_group_media, media, onKey);
        addGroup(activity, body, R.string.ir_more_group_inputs, inputs, onKey);
        addGroup(activity, body, R.string.ir_more_group_colors, colors, onKey);
        addGroup(activity, body, R.string.ir_more_group_other, other, onKey);

        Dialog dialog = BottomSheet.show(activity, root);
        dialog.setCanceledOnTouchOutside(true);
    }

    private static void addGroup(Activity activity, LinearLayout body, int titleRes,
                                 List<String> groupKeys, OnKey onKey) {
        if (groupKeys.isEmpty()) {
            return;
        }
        TextView header = new TextView(activity);
        header.setText(titleRes);
        header.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        header.setTypeface(Typeface.DEFAULT_BOLD);
        header.setTextColor(activity.getColor(R.color.color_text_secondary));
        header.setPadding(0, BottomSheet.dp(activity, 8), 0, BottomSheet.dp(activity, 6));
        body.addView(header);

        for (int i = 0; i < groupKeys.size(); i += 3) {
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setBaselineAligned(false);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = BottomSheet.dp(activity, 6);
            for (int c = 0; c < 3; c++) {
                int idx = i + c;
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        0, BottomSheet.dp(activity, 48), 1f);
                if (c > 0) {
                    lp.setMarginStart(BottomSheet.dp(activity, 6));
                }
                if (idx < groupKeys.size()) {
                    row.addView(keyButton(activity, groupKeys.get(idx), onKey), lp);
                } else {
                    row.addView(new View(activity), lp);
                }
            }
            body.addView(row, rlp);
        }
    }

    private static Button keyButton(Activity activity, String key, OnKey onKey) {
        Button b = new Button(activity);
        IrRemoteActivity.styleKeyButton(b, key);
        b.setBackgroundResource(R.drawable.glass_outline_chip);
        b.setPadding(BottomSheet.dp(activity, 4), 0, BottomSheet.dp(activity, 4), 0);
        b.setGravity(Gravity.CENTER);
        b.setOnClickListener(v -> {
            if (onKey != null) {
                onKey.onKey(key);
            }
        });
        return b;
    }
}
