/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ir.adbphone;

import androidx.annotation.Keep;
import com.google.gson.Gson;
import com.google.gson.annotations.SerializedName;

/** Конфиг ИК-излучателя «телефон с ИК по ADB» (JSON в колонке emitters.json). */
@Keep
public final class AdbPhoneIrConfig {
    private static final Gson GSON = new Gson();
    public static final int DEFAULT_PORT = 5555;

    @Keep @SerializedName("v") public int v = 1;
    @Keep @SerializedName("ip") public String ip = "";
    @Keep @SerializedName("port") public int port = DEFAULT_PORT;

    public static AdbPhoneIrConfig defaultConfig() {
        return new AdbPhoneIrConfig();
    }

    public static AdbPhoneIrConfig fromJson(String json) {
        AdbPhoneIrConfig c;
        try {
            c = json == null || json.trim().isEmpty()
                    ? defaultConfig() : GSON.fromJson(json, AdbPhoneIrConfig.class);
        } catch (RuntimeException e) {
            c = defaultConfig();
        }
        if (c == null) {
            c = defaultConfig();
        }
        if (c.v < 1) {
            c.v = 1;
        }
        if (c.ip == null) {
            c.ip = "";
        }
        c.ip = c.ip.trim();
        if (c.port <= 0 || c.port > 65535) {
            c.port = DEFAULT_PORT;
        }
        return c;
    }

    public String toJson() {
        return GSON.toJson(this);
    }

    public boolean isComplete() {
        return ip != null && !ip.trim().isEmpty() && port > 0 && port <= 65535;
    }
}
