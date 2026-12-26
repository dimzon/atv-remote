/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ui;

import android.app.Activity;
import android.content.Context;
import android.graphics.Typeface;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import io.github.dimzon.atvremote.UiSettings;

/**
 * Выбор шрифта UI (Системный / Play / PT Sans Narrow) без AndroidX:
 * применяет Typeface из assets/fonts к дереву View экранов и шитов.
 * Оба бандленых шрифта содержат монохромные глифы кнопок пульта в PUA (U+E001..U+E018).
 */
public final class FontMode {
    public static final int SYSTEM = 0;
    public static final int PLAY = 1;
    public static final int PT_SANS_NARROW = 2;

    private static Typeface playRegular;
    private static Typeface playBold;
    private static Typeface narrowRegular;
    private static Typeface narrowBold;

    private FontMode() {
    }

    public static int sanitize(int mode) {
        return mode == PLAY || mode == PT_SANS_NARROW ? mode : SYSTEM;
    }

    public static int get(Context context) {
        return sanitize(new UiSettings(context).fontMode());
    }

    public static void set(Context context, int mode) {
        new UiSettings(context).setFontMode(sanitize(mode));
    }

    public static void applyTheme(Activity activity) {
        // Тема для framework-only minSdk 24 применяется через applyToDecor()/applyToView() из assets/fonts.
    }

    public static void applyToDecor(Activity activity) {
        if (activity == null || activity.getWindow() == null) {
            return;
        }
        int mode = get(activity);
        if (mode != SYSTEM) {
            applyToTree(activity.getWindow().getDecorView(), mode);
        }
    }

    public static void applyToView(Context context, View view) {
        int mode = get(context);
        if (mode != SYSTEM) {
            applyToTree(view, mode);
        }
    }

    /** Шрифт для кнопок пульта: всегда бандленый (Play или PT Sans Narrow), чтобы PUA-иконки были видны. */
    public static Typeface remoteGlyphFont(Context context, boolean bold) {
        int mode = get(context);
        if (mode == PLAY) {
            return bold ? playBold(context) : playRegular(context);
        }
        return bold ? narrowBold(context) : narrowRegular(context);
    }

    public static void applyToTree(View root, int mode) {
        if (root == null || mode == SYSTEM) {
            return;
        }
        Context ctx = root.getContext();
        Typeface reg = mode == PLAY ? playRegular(ctx) : narrowRegular(ctx);
        Typeface bld = mode == PLAY ? playBold(ctx) : narrowBold(ctx);
        applyTree(root, reg, bld);
    }

    public static void resetToSystem(View root) {
        if (root == null) {
            return;
        }
        if (root instanceof TextView) {
            TextView tv = (TextView) root;
            Typeface cur = tv.getTypeface();
            boolean isBold = cur != null && cur.isBold();
            tv.setTypeface(isBold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }
        if (root instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) root;
            for (int i = 0; i < vg.getChildCount(); i++) {
                resetToSystem(vg.getChildAt(i));
            }
        }
    }

    private static void applyTree(View v, Typeface reg, Typeface bld) {
        if (v instanceof TextView) {
            TextView tv = (TextView) v;
            Typeface cur = tv.getTypeface();
            boolean isBold = cur != null && cur.isBold();
            Typeface target = isBold ? bld : reg;
            if (target != null && cur != target) {
                tv.setTypeface(target);
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                applyTree(vg.getChildAt(i), reg, bld);
            }
        }
    }

    private static synchronized Typeface playRegular(Context ctx) {
        if (playRegular == null) {
            playRegular = Typeface.createFromAsset(ctx.getAssets(), "fonts/play_regular.ttf");
        }
        return playRegular;
    }

    private static synchronized Typeface playBold(Context ctx) {
        if (playBold == null) {
            playBold = Typeface.createFromAsset(ctx.getAssets(), "fonts/play_bold.ttf");
        }
        return playBold;
    }

    private static synchronized Typeface narrowRegular(Context ctx) {
        if (narrowRegular == null) {
            narrowRegular = Typeface.createFromAsset(ctx.getAssets(), "fonts/pt_sans_narrow_regular.ttf");
        }
        return narrowRegular;
    }

    private static synchronized Typeface narrowBold(Context ctx) {
        if (narrowBold == null) {
            narrowBold = Typeface.createFromAsset(ctx.getAssets(), "fonts/pt_sans_narrow_bold.ttf");
        }
        return narrowBold;
    }
}
