/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.tuya;

import com.google.gson.JsonObject;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Base64;
import java.util.Map;

/**
 * Формирование команд ИК для DP 201 (layout type 1: 201/202).
 *
 * <p>Raw-режим: head="", key1="1"+base64(u16 LE µs). Частота в raw-режиме 38 кГц,
 * поэтому freqHz передаётся только для информации — несущую хаб сам кодирует в 38 кГц.
 */
public final class TuyaIrCodec {
    public static final String CONTROL = "control";
    public static final String SEND_IR = "send_ir";
    public static final String STUDY = "study";
    public static final String STUDY_EXIT = "study_exit";
    public static final String HEAD = "head";
    public static final String KEY1 = "key1";
    public static final String TYPE = "type";
    public static final String DELAY = "delay";

    private TuyaIrCodec() {
    }

    /** Внутренний JSON для значения DP 201: {"control":"send_ir",...}. */
    public static String rawSendJson(int[] patternUs) {
        JsonObject o = new JsonObject();
        o.addProperty(CONTROL, SEND_IR);
        o.addProperty(HEAD, "");
        o.addProperty(KEY1, "1" + toRawBase64(patternUs));
        o.addProperty(TYPE, 0);
        o.addProperty(DELAY, 300);
        return o.toString();
    }

    public static String simpleCommandJson(String command) {
        JsonObject o = new JsonObject();
        o.addProperty(CONTROL, command);
        return o.toString();
    }

    /** Обернутый объект dps для sendDps: {"201": "<json-строка>"}. */
    public static JsonObject wrapDp201(String innerJson) {
        JsonObject dps = new JsonObject();
        dps.addProperty("201", innerJson);
        return dps;
    }

    public static String toRawBase64(int[] patternUs) {
        if (patternUs == null || patternUs.length == 0) {
            throw new IllegalArgumentException("empty IR pattern");
        }
        int n = (patternUs.length + 1) & ~1; // чётное число: пара импульс+пауза
        ByteBuffer buf = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < n; i++) {
            int v = i < patternUs.length ? patternUs[i] : 40000;
            if (v < 1) {
                v = 1;
            } else if (v > 65000) {
                v = 65000;
            }
            buf.putShort((short) v);
        }
        return Base64.getEncoder().encodeToString(buf.array());
    }

    public static int[] rawBase64ToPulses(String b64) {
        byte[] bytes = Base64.getDecoder().decode(b64);
        if (bytes.length == 0 || (bytes.length & 1) != 0) {
            throw new IllegalArgumentException("invalid IR duration data");
        }
        ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        int[] out = new int[bytes.length / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = buf.getShort() & 0xFFFF;
        }
        return out;
    }

    /** NEC: 9 ms mark, 2.25 ms space, 560 us mark. A repeat carries no button bits. */
    static boolean isNecRepeatOnly(int[] us) {
        if (us.length < 3) {
            return false;
        }
        for (int i = 0; i < us.length; i += 4) {
            if (i + 2 >= us.length || us[i] < 8000 || us[i] > 10000
                    || us[i + 1] < 1900 || us[i + 1] > 2600
                    || us[i + 2] < 400 || us[i + 2] > 750
                    || (i + 3 < us.length && us[i + 3] < 20000)) {
                return false;
            }
        }
        return true;
    }

    /** Удобная сборка байтов u16 LE (для тестов без буферов). */
    public static byte[] pulsesToLeBytes(int[] pulses) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(pulses.length * 2);
        for (int p : pulses) {
            out.write(p & 0xFF);
            out.write((p >> 8) & 0xFF);
        }
        return out.toByteArray();
    }

    public static final String SYMBOL_LIST = "@#$%^&*()QWRLTXKVNM{}[]JUP<>|=HS~";

    /**
     * Разбор облачного кода Tuya (head hex + compressPulse) в длительности µs.
     * Порт tuya Contrib/IRRemoteControlDevice.head_key_to_pulses.
     */
    public static int[] headKeyToPulses(String headHex, String key) {
        if (key == null || key.length() < 4 || headHex == null || headHex.length() < 18) {
            throw new IllegalArgumentException("head/key too short");
        }
        byte[] head = hex(headHex);
        if (head.length < 9) {
            throw new IllegalArgumentException("bad head");
        }
        int headType = head[0] & 0xFF;
        int timescale = ((head[1] & 0xFF) << 8) | (head[2] & 0xFF);
        int numTimings = ((head[7] & 0xFF) << 8) | (head[8] & 0xFF);
        if (timescale <= 0 || numTimings <= 0 || numTimings > SYMBOL_LIST.length()
                || head.length != 9 + numTimings * 2) {
            throw new IllegalArgumentException("bad head layout");
        }
        String bitZero;
        String bitOne;
        if (headType == 1) {
            bitZero = "@@";
            bitOne = "@#";
        } else if (headType == 2) {
            bitZero = "@#";
            bitOne = "@$";
        } else {
            throw new IllegalArgumentException("unsupported head type: " + headType);
        }
        String symbols = SYMBOL_LIST.substring(0, numTimings);
        double timebase = 100000.0 / timescale;
        Map<Character, Integer> symbolTimings = new java.util.HashMap<>();
        for (int i = 0; i < numTimings; i++) {
            int v = ((head[9 + i * 2] & 0xFF) << 8) | (head[9 + i * 2 + 1] & 0xFF);
            symbolTimings.put(symbols.charAt(i), (int) Math.round(timebase * v));
        }
        // Первые 2 hex-цифры — счётчик повторов; дальше символьный поток.
        Integer.parseInt(key.substring(0, 2), 16);
        String data = key.substring(2);
        StringBuilder expanded = new StringBuilder();
        int pos = 0;
        while (pos < data.length()) {
            int copied = 0;
            while (pos + copied < data.length()
                    && symbols.indexOf(data.charAt(pos + copied)) >= 0) {
                expanded.append(data.charAt(pos + copied));
                copied++;
            }
            pos += copied;
            if (pos >= data.length()) {
                break;
            }
            if (pos + 4 > data.length()) {
                throw new IllegalArgumentException("truncated key bits");
            }
            int byts = Integer.parseInt(data.substring(pos, pos + 2), 16);
            int bits = Integer.parseInt(data.substring(pos + 2, pos + 4), 16);
            pos += 4;
            String hexData;
            if (byts != 0) {
                StringBuilder sb = new StringBuilder();
                while (pos < data.length() && isHex(data.charAt(pos))) {
                    sb.append(data.charAt(pos));
                    pos++;
                }
                if ((sb.length() & 1) != 0) {
                    sb.append('0');
                }
                bits = sb.length() * 4;
                hexData = sb.toString();
            } else {
                int len = ((bits + 7) / 8) * 2;
                if (pos + len > data.length()) {
                    throw new IllegalArgumentException("truncated key data");
                }
                hexData = data.substring(pos, pos + len);
                pos += len;
            }
            byte[] bytes = hex(hexData);
            for (byte b : bytes) {
                for (int bit = 7; bit >= 0 && bits > 0; bit--) {
                    expanded.append(((b >> bit) & 1) != 0 ? bitOne : bitZero);
                    bits--;
                }
            }
        }
        int[] out = new int[expanded.length()];
        for (int i = 0; i < out.length; i++) {
            Integer v = symbolTimings.get(expanded.charAt(i));
            if (v == null) {
                throw new IllegalArgumentException("unknown symbol in key: " + expanded.charAt(i));
            }
            out[i] = v;
        }
        return out;
    }

    private static boolean isHex(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    private static byte[] hex(String s) {
        if ((s.length() & 1) != 0) {
            throw new IllegalArgumentException("odd hex length");
        }
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }
}
