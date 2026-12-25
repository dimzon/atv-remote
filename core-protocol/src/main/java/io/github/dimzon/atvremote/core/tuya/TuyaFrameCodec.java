/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.tuya;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.zip.CRC32;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Кодек локального протокола Tuya: 55AA (3.1–3.4) и 6699 (3.5, LPV35 GCM).
 *
 * <p>6699: magic(4) | reserved(2) | seq(4) | cmd(4) | length(4) | nonce(12) |
 * ciphertext | tag(16) | 00009966. length = 12 + len(ciphertext) + 16; AAD =
 * 14 байт фиксированного заголовка [4..18). Запросы клиента retcode не содержат,
 * ответы устройства содержат 4-байтовый retcode первым в plaintext.
 *
 * <p>55AA: magic(4) | seq(4) | cmd(4) | length(4) | [retcode(4)] | payload |
 * crc32(4) | 0000AA55. length считается от retcode (в ответах) или payload
 * (в запросах) до конца футера включительно. Для 3.3 префикс «3.3»+12 нулей
 * стоит снаружи AES-ECB шифртекста; для 3.5 — внутри GCM plaintext.
 */
public final class TuyaFrameCodec {
    public static final int MAGIC_55AA = 0x000055AA;
    public static final int SUFFIX_55AA = 0x0000AA55;
    public static final int MAGIC_6699 = 0x00006699;
    public static final int SUFFIX_6699 = 0x00009966;

    private static final int HEAD_55AA = 16;
    private static final int HEAD_6699 = 18;
    private static final int MAX_FRAME = 65536;
    private static final byte[] HDR_33 = versionHeader("3.3");
    private static final byte[] HDR_35 = versionHeader("3.5");
    private static final SecureRandom RANDOM = new SecureRandom();

    private TuyaFrameCodec() {
    }

    /** Разобранный кадр: payload расшифрован, без retcode и заголовка версии. */
    public static final class Frame {
        public final int prefix;
        public final int seqno;
        public final int cmd;
        public final int retcode;
        public final byte[] payload;

        public Frame(int prefix, int seqno, int cmd, int retcode, byte[] payload) {
            this.prefix = prefix;
            this.seqno = seqno;
            this.cmd = cmd;
            this.retcode = retcode;
            this.payload = payload;
        }
    }

    public static byte[] versionHeader(String tag) {
        byte[] out = new byte[15];
        byte[] t = tag.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(t, 0, out, 0, Math.min(t.length, 3));
        return out;
    }

    public static byte[] hmacSha256(byte[] key, byte[] data) throws IOException {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new IOException("HMAC failed", e);
        }
    }

    /** 6699-кадр запроса клиента (без retcode). */
    public static byte[] encode6699(int seqno, int cmd, byte[] body, byte[] key,
                                    boolean withVersionHeader) throws IOException {
        byte[] plain = withVersionHeader ? concat(HDR_35, body) : body;
        return encodeRaw6699(seqno, cmd, plain, key);
    }

    /** 6699-кадр с готовым plaintext (используется handshake и discovery). */
    public static byte[] encodeRaw6699(int seqno, int cmd, byte[] plain, byte[] key) throws IOException {
        byte[] iv = new byte[12];
        RANDOM.nextBytes(iv);
        byte[] aad = ByteBuffer.allocate(14).order(ByteOrder.BIG_ENDIAN)
                .putShort((short) 0).putInt(seqno).putInt(cmd).putInt(12 + plain.length + 16)
                .array();
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(128, iv));
            cipher.updateAAD(aad);
            byte[] enc = cipher.doFinal(plain); // ciphertext + tag(16)
            ByteBuffer out = ByteBuffer.allocate(HEAD_6699 + 12 + enc.length + 4)
                    .order(ByteOrder.BIG_ENDIAN);
            out.putInt(MAGIC_6699).putShort((short) 0).putInt(seqno).putInt(cmd)
                    .putInt(12 + enc.length).put(iv).put(enc).putInt(SUFFIX_6699);
            return out.array();
        } catch (GeneralSecurityException e) {
            throw new IOException("GCM encrypt failed", e);
        }
    }

    /** 6699-кадр от устройства (с retcode) — для loopback-тестов и эмуляторов. */
    public static byte[] encode6699Reply(int seqno, int cmd, int retcode, byte[] body,
                                         byte[] key, boolean withVersionHeader) throws IOException {
        byte[] plainBody = withVersionHeader ? concat(HDR_35, body) : body;
        byte[] plain = ByteBuffer.allocate(4 + plainBody.length).order(ByteOrder.BIG_ENDIAN)
                .putInt(retcode).put(plainBody).array();
        return encodeRaw6699(seqno, cmd, plain, key);
    }

    /** 55AA кадр запроса клиента 3.3 (AES-ECB, префикс 3.3 снаружи, CRC32). */
    public static byte[] encode33(int seqno, int cmd, byte[] jsonBody, byte[] key,
                                  boolean withVersionHeader) throws IOException {
        byte[] payload = concat(withVersionHeader ? HDR_33 : new byte[0], aesEcb(jsonBody, key, true));
        int length = payload.length + 8; // crc32(4) + suffix(4)
        ByteBuffer buf = ByteBuffer.allocate(HEAD_55AA + length).order(ByteOrder.BIG_ENDIAN);
        buf.putInt(MAGIC_55AA).putInt(seqno).putInt(cmd).putInt(length).put(payload);
        CRC32 crc = new CRC32();
        crc.update(buf.array(), 0, HEAD_55AA + payload.length);
        buf.putInt((int) crc.getValue()).putInt(SUFFIX_55AA);
        return buf.array();
    }

    /** 55AA кадр от устройства 3.3 (с retcode). */
    public static byte[] encode33Reply(int seqno, int cmd, int retcode, byte[] jsonBody,
                                       byte[] key, boolean withVersionHeader) throws IOException {
        byte[] body = concat(withVersionHeader ? HDR_33 : new byte[0], aesEcb(jsonBody, key, true));
        int length = 4 + body.length + 8; // retcode + body + crc + suffix
        ByteBuffer buf = ByteBuffer.allocate(HEAD_55AA + length).order(ByteOrder.BIG_ENDIAN);
        buf.putInt(MAGIC_55AA).putInt(seqno).putInt(cmd).putInt(length)
                .putInt(retcode).put(body);
        CRC32 crc = new CRC32();
        crc.update(buf.array(), 0, HEAD_55AA + 4 + body.length);
        buf.putInt((int) crc.getValue()).putInt(SUFFIX_55AA);
        return buf.array();
    }

    /** Читает ровно один кадр из потока (ресинхронизация по magic). */
    public static byte[] readRawFrame(InputStream in) throws IOException {
        while (true) {
            int first = in.read();
            if (first < 0) {
                throw new EOFException("connection closed");
            }
            if (first != 0x00) {
                continue;
            }
            int second = in.read();
            if (second < 0) {
                throw new EOFException("connection closed");
            }
            if (second == 0x00) {
                int third = in.read();
                if (third == 0x66) {
                    return readTail(in, MAGIC_6699, new byte[]{0, 0, 0x66},
                            HEAD_6699, HEAD_6699 - 3);
                }
                if (third == 0x55) {
                    return readTail(in, MAGIC_55AA, new byte[]{0, 0, 0x55},
                            HEAD_55AA, HEAD_55AA - 3);
                }
                if (third == 0x00) {
                    // Может быть 00 00 00 55 AA — вернёмся к сканированию, только если дальше не совпало
                    continue;
                }
                continue;
            }
        }
    }

    private static byte[] readTail(InputStream in, int magic, byte[] prefix,
                                   int headLen, int rest) throws IOException {
        byte[] head = new byte[headLen];
        System.arraycopy(prefix, 0, head, 0, prefix.length);
        readFully(in, head, prefix.length, rest);
        int length = ByteBuffer.wrap(head).order(ByteOrder.BIG_ENDIAN).getInt(headLen - 4);
        int minLen = magic == MAGIC_6699 ? 28 : 8;
        if (length < minLen || length > MAX_FRAME) {
            throw new IOException("bad frame length: " + length + " magic=" + Integer.toHexString(magic));
        }
        int total = headLen + length + (magic == MAGIC_6699 ? 4 : 0);
        byte[] frame = new byte[total];
        System.arraycopy(head, 0, frame, 0, headLen);
        readFully(in, frame, headLen, total - headLen);
        return frame;
    }

    /** Разбор кадра от устройства (ключ — sessionKey или localKey до handshake). */
    public static Frame decodeFromDevice(byte[] frame, byte[] key, boolean gcmSession) throws IOException {
        return decodeFrame(frame, key, gcmSession, true);
    }

    /** Разбор кадра клиента (для loopback-серверов/эмуляторов; retcode отсутствует). */
    public static Frame decodeFromClient(byte[] frame, byte[] key, boolean gcmSession) throws IOException {
        return decodeFrame(frame, key, gcmSession, false);
    }

    private static Frame decodeFrame(byte[] frame, byte[] key, boolean gcmSession,
                                     boolean fromDevice) throws IOException {
        ByteBuffer buf = ByteBuffer.wrap(frame).order(ByteOrder.BIG_ENDIAN);
        int magic = buf.getInt();
        if (magic == MAGIC_6699) {
            int seqno = buf.getInt(6);
            int cmd = buf.getInt(10);
            int length = buf.getInt(14);
            if (length < 28 || HEAD_6699 + length > frame.length) {
                throw new IOException("corrupt 6699 frame");
            }
            int suffix = ByteBuffer.wrap(frame).order(ByteOrder.BIG_ENDIAN)
                    .getInt(HEAD_6699 + length);
            if (suffix != SUFFIX_6699) {
                throw new IOException("bad 6699 suffix");
            }
            byte[] iv = Arrays.copyOfRange(frame, HEAD_6699, HEAD_6699 + 12);
            byte[] enc = Arrays.copyOfRange(frame, HEAD_6699 + 12, HEAD_6699 + length);
            byte[] plain = gcmDecrypt(key, iv, frame, 4, 14, enc);
            int retcode = 0;
            byte[] body;
            if (fromDevice && plain.length >= 4 && !looksLikePayload(plain)
                    && !startsWithVersion(plain)) {
                retcode = ByteBuffer.wrap(plain, 0, 4).order(ByteOrder.BIG_ENDIAN).getInt();
                body = Arrays.copyOfRange(plain, 4, plain.length);
            } else {
                body = plain;
            }
            return new Frame(magic, seqno, cmd, retcode, body);
        }
        if (magic == MAGIC_55AA) {
            int seqno = buf.getInt(4);
            int cmd = buf.getInt(8);
            int length = buf.getInt(12);
            if (length < 8 || HEAD_55AA + length > frame.length) {
                throw new IOException("corrupt 55AA frame");
            }
            int crcOffset = HEAD_55AA + length - 8;
            int expectedCrc = buf.getInt(crcOffset);
            CRC32 crc = new CRC32();
            crc.update(frame, 0, crcOffset);
            if ((int) crc.getValue() != expectedCrc) {
                throw new IOException("bad 55AA crc");
            }
            boolean hasRet = fromDevice && crcOffset >= HEAD_55AA + 4;
            int retcode = hasRet ? buf.getInt(HEAD_55AA) : 0;
            int bodyStart = hasRet ? HEAD_55AA + 4 : HEAD_55AA;
            byte[] body = Arrays.copyOfRange(frame, bodyStart, crcOffset);
            body = decodeBody55aa(body, key);
            return new Frame(magic, seqno, cmd, retcode, body);
        }
        throw new IOException("unknown frame magic");
    }

    /** Только CONTROL/CONTROL_NEW несут 15-байтный префикс версии внутри payload. */
    public static boolean hasVersionHeader(int cmd) {
        return cmd == 0x07 || cmd == 0x0D;
    }

    private static boolean looksLikePayload(byte[] b) {
        return b.length > 0 && (b[0] == '{' || b[0] == '[');
    }

    private static boolean startsWithVersion(byte[] b) {
        return b.length >= 15 && b[0] == '3' && b[1] == '.' && b[3] == 0;
    }

    static byte[] stripVersionHeader(byte[] body) {
        if (startsWithVersion(body)) {
            return Arrays.copyOfRange(body, 15, body.length);
        }
        return body;
    }

    private static byte[] decodeBody55aa(byte[] body, byte[] key) throws IOException {
        byte[] plain = startsWithVersion(body) ? Arrays.copyOfRange(body, 15, body.length) : body;
        if (plain.length == 0 || plain[0] == '{' || plain.length % 16 != 0) {
            return plain;
        }
        return aesEcb(plain, key, false);
    }

    private static byte[] aesEcb(byte[] data, byte[] key, boolean encrypt) throws IOException {
        try {
            Cipher cipher = Cipher.getInstance("AES/ECB/PKCS5Padding");
            cipher.init(encrypt ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE,
                    new SecretKeySpec(key, "AES"));
            return cipher.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new IOException("AES-ECB failed", e);
        }
    }

    private static byte[] gcmDecrypt(byte[] key, byte[] iv, byte[] frame, int aadOff,
                                     int aadLen, byte[] enc) throws IOException {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(128, iv));
            cipher.updateAAD(frame, aadOff, aadLen);
            return cipher.doFinal(enc);
        } catch (GeneralSecurityException e) {
            throw new IOException("GCM decrypt failed", e);
        }
    }

    private static void readFully(InputStream in, byte[] buf, int off, int len) throws IOException {
        int done = 0;
        while (done < len) {
            int n = in.read(buf, off + done, len - done);
            if (n < 0) {
                throw new EOFException("unexpected end of frame");
            }
            done += n;
        }
    }

    static byte[] concat(byte[] a, byte[] b) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(a.length + b.length);
        out.write(a, 0, a.length);
        out.write(b, 0, b.length);
        return out.toByteArray();
    }
}
