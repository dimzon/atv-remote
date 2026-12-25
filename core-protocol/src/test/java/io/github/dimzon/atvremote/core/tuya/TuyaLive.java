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

/**
 * Живая проверка Java-клиента на настоящем Tuya IR-хабе (сеть, не для CI):
 *   gradlew :core-protocol:tuyaLive --args="--creds analysis/tuya/live/hub.local.json [--discover]"
 *
 * Params: devId, localKey и IP читаются из локального файла (в git не входит).
 * По умолчанию выполняется только probe() + безопасная команда study_exit
 * (не излучает ИК). С --ir <freq> <p1,p2,...> отправляется сырой ИК-паттерн.
 */
public final class TuyaLive {
    private static final ProtocolLog LOG = msg -> System.out.println("[tuya] " + msg);

    public static void main(String[] args) throws Exception {
        String credsPath = arg(args, "--creds", "analysis/tuya/live/hub.local.json");
        String host = arg(args, "--host", null);
        String json = Files.readString(Paths.get(credsPath), StandardCharsets.UTF_8);
        JsonObject root = JsonParser.parseString(json).getAsJsonObject();
        String devId = str(root, "devId");
        String localKey = str(root, "localKey");
        if (devId.isEmpty() || localKey.isEmpty()) {
            throw new IllegalArgumentException("devId/localKey missing in " + credsPath);
        }
        if (host == null || host.isEmpty()) {
            host = str(root, "ip");
        }
        if (host.isEmpty()) {
            host = "192.168.1.209";
        }
        int port = Integer.parseInt(arg(args, "--port", "6668"));
        String version = arg(args, "--version", "3.5");
        TuyaLanClient.Version v = TuyaLanClient.Version.fromTag(version);
        if (v == null) {
            throw new IllegalArgumentException("version must be 3.3 or 3.5: " + version);
        }
        if (has(args, "--discover")) {
            List<TuyaDiscovery.Device> found = TuyaDiscovery.discover(2600, LOG);
            for (TuyaDiscovery.Device d : found) {
                System.out.println("[discover] " + d);
            }
        }
        try (TuyaLanClient client = new TuyaLanClient(host, port, devId, localKey, v, LOG)) {
            client.setListener(new TuyaLanClient.Listener() {
                @Override
                public void onDpsPush(JsonObject dps) {
                    System.out.println("[push] " + dps);
                }

                @Override
                public void onDisconnected() {
                    System.out.println("[event] disconnected");
                }
            });
            client.probe();
            System.out.println("[ok] probe");
            if (has(args, "--learn")) {
                long timeout = Long.parseLong(arg(args, "--learn-timeout", "20000"));
                System.out.println("[learn] point your ORIGINAL remote at the hub and press a button...");
                String b64 = client.learn(timeout, () ->
                        System.out.println("[learn] armed, waiting for DP 202..."));
                System.out.println("[ok] learned " + TuyaIrCodec.rawBase64ToPulses(b64).length
                        + " durations, base64=" + b64);
            } else if (has(args, "--ir")) {
                String[] pulses = arg(args, "--ir", "").split(",");
                int[] pattern = new int[pulses.length];
                for (int i = 0; i < pulses.length; i++) {
                    pattern[i] = Integer.parseInt(pulses[i].trim());
                }
                client.sendIrRaw(38000, pattern);
                System.out.println("[ok] raw ir sent (" + pattern.length + " durations)");
            } else {
                client.studyExit();
                System.out.println("[ok] study_exit ack (no IR emitted)");
            }
        }
    }

    private static boolean has(String[] args, String key) {
        for (String a : args) {
            if (key.equals(a)) {
                return true;
            }
        }
        return false;
    }

    private static String arg(String[] args, String key, String def) {
        for (int i = 0; i < args.length - 1; i++) {
            if (key.equals(args[i])) {
                return args[i + 1];
            }
        }
        return def;
    }

    private static String str(JsonObject o, String key) {
        return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : "";
    }
}
