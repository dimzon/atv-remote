/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.content.Context;
import android.content.SharedPreferences;

/** Запоминает последний успешно подключённый ТВ (ключ {@link Device#uiKey()}). */
public final class LastDeviceStore {
    private static final String PREFS = "atv-ui";
    private static final String KEY = "last_ui_key";
    private static final String KEY_IR = "last_ir_uid";
    private static final String KEY_KIND = "last_kind";
    public static final String KIND_TV = "tv";
    public static final String KIND_IR = "ir";

    private LastDeviceStore() {
    }

    public static String get(Context context) {
        return context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY, null);
    }

    public static void set(Context context, String uiKey) {
        if (uiKey == null || uiKey.isEmpty()) {
            return;
        }
        context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY, uiKey)
                .putString(KEY_KIND, KIND_TV)
                .apply();
    }

    public static String getIr(Context context) {
        return context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_IR, null);
    }

    public static void setIr(Context context, String uid) {
        if (uid == null || uid.isEmpty()) {
            return;
        }
        context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_IR, uid)
                .putString(KEY_KIND, KIND_IR)
                .apply();
    }

    public static String lastKind(Context context) {
        return context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_KIND, KIND_TV);
    }

    public static void clear(Context context) {
        context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().remove(KEY).remove(KEY_IR).remove(KEY_KIND).apply();
    }
}
