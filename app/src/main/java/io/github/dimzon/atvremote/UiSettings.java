/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.content.Context;
import android.content.SharedPreferences;

/** Пользовательские настройки UI (SharedPreferences atv-ui-settings). */
public final class UiSettings {
    private static final String PREFS = "atv-ui-settings";

    private final SharedPreferences prefs;

    public UiSettings(Context context) {
        prefs = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public boolean hapticsEnabled() {
        return prefs.getBoolean("haptics", true);
    }

    public void setHapticsEnabled(boolean value) {
        prefs.edit().putBoolean("haptics", value).apply();
    }

    public boolean volumeKeysControlTv() {
        return prefs.getBoolean("volume_keys_tv", true);
    }

    public void setVolumeKeysControlTv(boolean value) {
        prefs.edit().putBoolean("volume_keys_tv", value).apply();
    }

    /** 0 = D-Pad, 1 = Трекпад, 2 = ПУЛЬТ. */
    public int startTab() {
        return prefs.getInt("start_tab", 0);
    }

    public void setStartTab(int value) {
        prefs.edit().putInt("start_tab", value).apply();
    }

    public boolean openLastRemote() {
        return prefs.getBoolean("open_last_remote", true);
    }

    public void setOpenLastRemote(boolean value) {
        prefs.edit().putBoolean("open_last_remote", value).apply();
    }

    public float mouseSensitivity() {
        return prefs.getFloat("mouse_sensitivity", 1.0f);
    }

    public void setMouseSensitivity(float value) {
        prefs.edit().putFloat("mouse_sensitivity", value).apply();
    }

    public float gyroSensitivity() {
        return prefs.getFloat("gyro_sensitivity", 1.0f);
    }

    public void setGyroSensitivity(float value) {
        prefs.edit().putFloat("gyro_sensitivity", value).apply();
    }

    public boolean irVibrate() {
        return prefs.getBoolean("ir_vibrate", true);
    }

    public void setIrVibrate(boolean value) {
        prefs.edit().putBoolean("ir_vibrate", value).apply();
    }

    /** UID сетевого излучателя по умолчанию; пустая строка — авто/телефон. */
    public String irDefaultEmitter() {
        return prefs.getString("ir_default_emitter", "");
    }

    public void setIrDefaultEmitter(String value) {
        prefs.edit().putString("ir_default_emitter", value == null ? "" : value).apply();
    }

    public boolean notificationsAsked() {
        return prefs.getBoolean("notifications_asked", false);
    }

    public void setNotificationsAsked(boolean value) {
        prefs.edit().putBoolean("notifications_asked", value).apply();
    }
}
