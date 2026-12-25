/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ir.tuya;

import androidx.annotation.Keep;
import com.google.gson.Gson;
import com.google.gson.annotations.SerializedName;

/**
 * Конфиг Tuya LAN (JSON в колонке emitters.json).
 * По правилу Gson: @Keep на классе и каждом поле + явный @SerializedName.
 */
@Keep
public final class TuyaIrConfig {
    private static final Gson GSON = new Gson();

    @Keep @SerializedName("v") public int v = 1;
    @Keep @SerializedName("ip") public String ip = "";
    @Keep @SerializedName("port") public int port = 6668;
    @Keep @SerializedName("version") public String version = "3.5";
    @Keep @SerializedName("devId") public String devId = "";
    @Keep @SerializedName("localKey") public String localKey = "";

    public static TuyaIrConfig defaultConfig() {
        return new TuyaIrConfig();
    }

    public static TuyaIrConfig fromJson(String json) {
        TuyaIrConfig c;
        try {
            c = json == null || json.trim().isEmpty()
                    ? defaultConfig() : GSON.fromJson(json, TuyaIrConfig.class);
        } catch (RuntimeException e) {
            c = defaultConfig();
        }
        if (c == null) {
            c = defaultConfig();
        }
        if (c.v < 1) {
            c.v = 1;
        }
        if (c.port <= 0) {
            c.port = 6668;
        }
        if (c.ip == null) {
            c.ip = "";
        }
        if (c.version == null || c.version.trim().isEmpty()) {
            c.version = "3.5";
        }
        if (c.devId == null) {
            c.devId = "";
        }
        if (c.localKey == null) {
            c.localKey = "";
        }
        return c;
    }

    public String toJson() {
        return GSON.toJson(this);
    }

    public boolean isComplete() {
        return !ip.trim().isEmpty() && !devId.trim().isEmpty()
                && localKey.length() == 16 && port > 0
                && ("3.3".equals(version) || "3.5".equals(version));
    }
}
