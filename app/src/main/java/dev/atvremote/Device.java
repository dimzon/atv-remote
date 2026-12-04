/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package dev.atvremote;

import androidx.annotation.Keep;
import com.google.gson.annotations.SerializedName;

/** Сериализуется через Gson — строгое правило @Keep + @SerializedName (AGENTS.md). */
@Keep
public final class Device {
    @Keep @SerializedName("name") public String name;
    @Keep @SerializedName("host") public String host;
    @Keep @SerializedName("port") public int port = 6466;

    public Device() {
    }

    public Device(String name, String host, int port) {
        this.name = name;
        this.host = host;
        this.port = port;
    }

    /** Ключ доверенного сертификата в IdentityStore. */
    public String key() {
        return host + ":" + port;
    }
}
