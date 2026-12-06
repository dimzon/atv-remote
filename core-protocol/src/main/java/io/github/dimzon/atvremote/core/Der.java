/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;

/** Минимальный DER-кодировщик для самоподписанного X.509 v1 (без внешних библиотек). */
final class Der {
    private Der() {
    }

    static byte[] tlv(int tag, byte[] value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(tag);
        length(out, value.length);
        out.write(value, 0, value.length);
        return out.toByteArray();
    }

    static byte[] seq(byte[]... items) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] item : items) {
            out.write(item, 0, item.length);
        }
        return tlv(0x30, out.toByteArray());
    }

    static byte[] set(byte[]... items) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] item : items) {
            out.write(item, 0, item.length);
        }
        return tlv(0x31, out.toByteArray());
    }

    private static void length(ByteArrayOutputStream out, int len) {
        if (len < 128) {
            out.write(len);
        } else if (len < 256) {
            out.write(0x81);
            out.write(len);
        } else {
            out.write(0x82);
            out.write((len >>> 8) & 0xFF);
            out.write(len & 0xFF);
        }
    }

    static byte[] integer(BigInteger value) {
        byte[] raw = value.toByteArray();
        // DER INTEGER — минимальное дополнение до знакового числа.
        int skip = 0;
        while (skip < raw.length - 1 && raw[skip] == 0 && (raw[skip + 1] & 0x80) == 0) {
            skip++;
        }
        byte[] trimmed = new byte[raw.length - skip];
        System.arraycopy(raw, skip, trimmed, 0, trimmed.length);
        return tlv(0x02, trimmed);
    }

    static byte[] oid(String dotted) {
        String[] parts = dotted.split("\\.");
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(Integer.parseInt(parts[0]) * 40 + Integer.parseInt(parts[1]));
        for (int i = 2; i < parts.length; i++) {
            base128(body, new BigInteger(parts[i]));
        }
        return tlv(0x06, body.toByteArray());
    }

    private static void base128(ByteArrayOutputStream out, BigInteger value) {
        int groups = Math.max(1, (value.bitLength() + 6) / 7);
        for (int i = groups - 1; i >= 0; i--) {
            int b = value.shiftRight(i * 7).intValue() & 0x7F;
            out.write(i > 0 ? (b | 0x80) : b);
        }
    }

    static byte[] utcTime(java.util.Date date) {
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyMMddHHmmss'Z'", java.util.Locale.US);
        f.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
        return tlv(0x17, f.format(date).getBytes(java.nio.charset.StandardCharsets.US_ASCII));
    }

    static byte[] utf8(String value) {
        return tlv(0x0C, value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    static byte[] bitString(byte[] bytes) {
        byte[] body = new byte[bytes.length + 1];
        body[0] = 0; // без неиспользуемых битов
        System.arraycopy(bytes, 0, body, 1, bytes.length);
        return tlv(0x03, body);
    }

    static byte[] nullValue() {
        return new byte[]{0x05, 0x00};
    }
}
