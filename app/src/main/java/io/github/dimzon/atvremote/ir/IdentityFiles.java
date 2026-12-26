/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ir;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import io.github.dimzon.atvremote.core.IdentityStore;

/** Загрузка/сохранение общей identity приложения (atv-identity) для ИК-драйверов и экранов. */
public final class IdentityFiles {
    private IdentityFiles() {
    }

    public static IdentityStore load(Context context) {
        Context app = context.getApplicationContext();
        SharedPreferences prefs = app.getSharedPreferences("atv-identity", Context.MODE_PRIVATE);
        String saved = prefs.getString("identity", null);
        if (saved != null) {
            try {
                return IdentityStore.restore(Base64.decode(saved, Base64.DEFAULT));
            } catch (Exception ignored) {
                // повреждённая запись — создадим новую
            }
        }
        try {
            IdentityStore created = IdentityStore.generate(app.getString(
                    io.github.dimzon.atvremote.R.string.app_name));
            prefs.edit().putString("identity",
                    Base64.encodeToString(created.serialize(), Base64.DEFAULT)).apply();
            return created;
        } catch (Exception e) {
            throw new IllegalStateException("identity unavailable", e);
        }
    }
}
