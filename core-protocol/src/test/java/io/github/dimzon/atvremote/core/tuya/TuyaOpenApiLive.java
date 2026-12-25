/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.tuya;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.dimzon.atvremote.core.ProtocolLog;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.List;

/** Живая проверка OpenAPI по локальному конфигу (не для CI; секреты не печатаются). */
public final class TuyaOpenApiLive {
    public static void main(String[] args) throws Exception {
        String path = args.length > 0 ? args[0] : "openapi.local.json";
        JsonObject cfg = JsonParser.parseString(
                Files.readString(Paths.get(path), StandardCharsets.UTF_8)).getAsJsonObject();
        String aid = str(cfg, "access_id");
        String secret = str(cfg, "access_secret");
        String region = str(cfg, "region");
        String target = str(cfg, "hub_dev_id");
        ProtocolLog log = msg -> System.out.println("[openapi] " + msg);
        try (TuyaOpenApiClient api = new TuyaOpenApiClient(aid, secret, region, log)) {
            List<TuyaOpenApiClient.Device> devices = api.listDevices();
            System.out.println("[ok] devices=" + devices.size() + " host=" + api.host());
            for (TuyaOpenApiClient.Device d : devices) {
                System.out.println("[dev] " + d.name + " | " + d.id
                        + " | product=" + d.productId
                        + " | online=" + d.online
                        + " | localKey=" + (d.localKey.length() == 16 ? "16 chars OK" : "MISSING"));
                if (!target.isEmpty() && target.equals(d.id)) {
                    System.out.println("[target] found " + d.id
                            + " localKeyLen=" + d.localKey.length());
                }
            }
        }
    }

    private static String str(JsonObject o, String key) {
        return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : "";
    }
}
