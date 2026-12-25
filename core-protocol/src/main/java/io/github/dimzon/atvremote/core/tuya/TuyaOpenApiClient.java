/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.tuya;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.dimzon.atvremote.core.ProtocolLog;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Официальный Tuya OpenAPI (только учётные данные СВОЕГО IoT-проекта пользователя).
 *
 * <p>Подпись: HMAC-SHA256(accessSecret,
 *   clientId + access_token + t + METHOD + "\n" + SHA256(body) + "\n" + Headers + "\n" + path).
 * Токен и секрет живут только в памяти экземпляра и не пишутся в лог.
 */
public final class TuyaOpenApiClient implements AutoCloseable {
    private static final Map<String, String> HOSTS = new LinkedHashMap<>();
    static {
        HOSTS.put("cn", "openapi.tuyacn.com");
        HOSTS.put("us", "openapi.tuyaus.com");
        HOSTS.put("az", "openapi.tuyaus.com");
        HOSTS.put("us-e", "openapi-ueaz.tuyaus.com");
        HOSTS.put("ue", "openapi-ueaz.tuyaus.com");
        HOSTS.put("eu", "openapi.tuyaeu.com");
        HOSTS.put("eu-w", "openapi-weaz.tuyaeu.com");
        HOSTS.put("we", "openapi-weaz.tuyaeu.com");
        HOSTS.put("in", "openapi.tuyain.com");
        HOSTS.put("sg", "openapi-sg.iotbing.com");
    }

    public static final class Device {
        public final String id;
        public final String name;
        public final String productId;
        public final String localKey;
        public final boolean online;
        /** Заполняется из LAN-discovery, если хаб найден в подсети. */
        public String ip = "";
        public String version = "";

        public Device(String id, String name, String productId, String localKey, boolean online) {
            this.id = id;
            this.name = name;
            this.productId = productId;
            this.localKey = localKey;
            this.online = online;
        }
    }

    private final String clientId;
    private final String secret;
    private final String host;
    private final ProtocolLog log;
    private int timeoutMs = 8000;
    private String accessToken;

    public TuyaOpenApiClient(String clientId, String secret, String region, ProtocolLog log) {
        this.clientId = clientId == null ? "" : clientId.trim();
        this.secret = secret == null ? "" : secret.trim();
        String r = region == null ? "eu" : region.trim().toLowerCase(Locale.US);
        this.host = HOSTS.containsKey(r) ? HOSTS.get(r) : HOSTS.get("eu");
        this.log = log == null ? ProtocolLog.NOOP : log;
    }

    public void setTimeoutMs(int ms) {
        this.timeoutMs = ms > 0 ? ms : 8000;
    }

    public String host() {
        return host;
    }

    /** Получает access_token и список устройств проекта (с local_key, где доступен). */
    public List<Device> listDevices() throws IOException {
        if (clientId.isEmpty() || secret.isEmpty()) {
            throw new IOException("Access ID and Secret are required");
        }
        accessToken = null;
        JsonObject tokenResp = call("GET", "/v1.0/token?grant_type=1", null);
        JsonObject tokenResult = obj(tokenResp, "result");
        if (tokenResult == null || !tokenResult.has("access_token")) {
            throw new IOException("Tuya token request failed: " + msg(tokenResp));
        }
        accessToken = tokenResult.get("access_token").getAsString();
        log.log("tuya openapi " + host + " token ok");

        Map<String, JsonObject> found = new LinkedHashMap<>();
        JsonObject listResp = call("GET", "/v1.0/iot-01/associated-users/devices?size=50", null);
        collectDevices(obj(listResp, "result"), found);
        // Современные проекты: /v1.3/iot-03/devices отдаёт и local_key сразу
        try {
            JsonObject iot3 = call("GET", "/v1.3/iot-03/devices?page_size=100&source_type=tuyaUser", null);
            collectDevices(obj(iot3, "result"), found);
        } catch (IOException ignored) {
            // Старый тариф/проект может не иметь этого эндпоинта — продолжаем с тем, что есть.
        }
        if (found.isEmpty()) {
            throw new IOException("No devices in linked Tuya account: " + msg(listResp));
        }
        List<Device> out = new ArrayList<>();
        for (JsonObject o : found.values()) {
            String id = str(o, "id");
            if (id.isEmpty()) {
                continue;
            }
            String localKey = str(o, "local_key");
            if (localKey.isEmpty()) {
                localKey = fetchLocalKey(id);
            }
            out.add(new Device(id, str(o, "name"), str(o, "product_id"), localKey,
                    o.has("online") && o.get("online").getAsBoolean()));
        }
        log.log("tuya openapi devices " + out.size());
        return out;
    }

    private String fetchLocalKey(String id) throws IOException {
        String[] paths = {
                "/v1.0/iot-03/devices/" + id,
                "/v1.0/devices/" + id,
                "/v2.0/cloud/thing/" + id
        };
        for (String path : paths) {
            try {
                JsonObject resp = call("GET", path, null);
                String key = str(obj(resp, "result"), "local_key");
                if (key.length() == 16) {
                    return key;
                }
            } catch (IOException ignored) {
            }
        }
        return "";
    }

    private void collectDevices(JsonObject result, Map<String, JsonObject> out) {
        if (result == null) {
            return;
        }
        for (String field : new String[]{"devices", "list"}) {
            if (!result.has(field) || !result.get(field).isJsonArray()) {
                continue;
            }
            JsonArray arr = result.getAsJsonArray(field);
            for (JsonElement e : arr) {
                if (!e.isJsonObject()) {
                    continue;
                }
                JsonObject o = e.getAsJsonObject();
                String id = str(o, "id");
                if (!id.isEmpty()) {
                    JsonObject prev = out.get(id);
                    if (prev == null) {
                        out.put(id, o);
                    } else if (str(prev, "local_key").isEmpty() && !str(o, "local_key").isEmpty()) {
                        out.put(id, o);
                    }
                }
            }
        }
    }

    private JsonObject call(String method, String path, String body) throws IOException {
        long t = System.currentTimeMillis();
        String signatureHeaders = "";
        String stringToSign = method + "\n" + sha256Hex(body == null ? "" : body)
                + "\n" + signatureHeaders + "\n" + path;
        String payload = clientId + (accessToken == null ? "" : accessToken) + t + stringToSign;
        String sign = hmacSha256Hex(secret, payload);

        HttpURLConnection conn = (HttpURLConnection) new URL("https://" + host + path).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(timeoutMs);
        conn.setReadTimeout(timeoutMs);
        conn.setRequestProperty("client_id", clientId);
        conn.setRequestProperty("t", Long.toString(t));
        conn.setRequestProperty("sign_method", "HMAC-SHA256");
        conn.setRequestProperty("sign", sign);
        if (accessToken != null) {
            conn.setRequestProperty("access_token", accessToken);
        }
        if (body != null) {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");
            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.getBytes(StandardCharsets.UTF_8));
            }
        }
        int code = conn.getResponseCode();
        InputStream stream = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String text = stream == null ? "" : readAll(stream);
        conn.disconnect();
        try {
            return JsonParser.parseString(text).getAsJsonObject();
        } catch (RuntimeException e) {
            throw new IOException("Invalid Tuya OpenAPI response (HTTP " + code + ")", e);
        }
    }

    /** Формирует строку подписи для тестов. */
    static String stringToSign(String method, String body, String headers, String path) {
        return method + "\n" + sha256Hex(body == null ? "" : body)
                + "\n" + (headers == null ? "" : headers) + "\n" + path;
    }

    static String sign(String secret, String clientId, String token, long t,
                       String stringToSign) throws IOException {
        return hmacSha256Hex(secret, clientId + (token == null ? "" : token) + t + stringToSign);
    }

    private static String sha256Hex(String s) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(s.getBytes(StandardCharsets.UTF_8));
            return hex(digest);
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String hmacSha256Hex(String key, String data) throws IOException {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return hex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8))).toUpperCase(Locale.US);
        } catch (Exception e) {
            throw new IOException("HMAC failed", e);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    private static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static JsonObject obj(JsonObject parent, String key) {
        return parent != null && parent.has(key) && parent.get(key).isJsonObject()
                ? parent.getAsJsonObject(key) : null;
    }

    private static String str(JsonObject o, String key) {
        return o != null && o.has(key) && !o.get(key).isJsonNull()
                ? o.get(key).getAsString() : "";
    }

    private static String msg(JsonObject o) {
        return o == null ? "no response" : str(o, "msg");
    }

    @Override
    public void close() {
        accessToken = null;
    }
}
