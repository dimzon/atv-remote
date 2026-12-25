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
                .edit().putString(KEY, uiKey).apply();
    }

    public static void clear(Context context) {
        context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().remove(KEY).apply();
    }
}
