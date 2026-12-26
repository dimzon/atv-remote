/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.tlsadb;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;

/**
 * SPAKE2-pairing клиент для wireless debugging (Android 11+):
 * TLS1.3 + клиентский сертификат → экспорт keying material → SPAKE2(пароль = код + EKM)
 * → AES-128-GCM обмен PeerInfo. На выходе устройство записывает наш ADB public key
 * в доверенные; дальше можно подключаться по STLS (см. {@link AdbTlsConnection}).
 *
 * TLS export keying material — через {@link TlsKeyingMaterial}: рефлексией по
 * android.net.ssl.SSLSockets.exportKeyingMaterial (API 31+) / com.android.org.conscrypt.Conscrypt,
 * а на десктопной JVM — через JSSE TLS 1.3 KeyingMaterialExporter (Java 25+).
 */
public final class AdbTlsPairing {
    public static final byte TYPE_ADB_RSA_PUB_KEY = 0;
    public static final byte TYPE_ADB_DEVICE_GUID = 1;

    private static final String EXPORTED_KEY_LABEL = "adb-label\0";
    private static final int EXPORTED_KEY_SIZE = 64;

    /** Результат pairing-а: успех и, при успехе, GUID устройства из PeerInfo. */
    public static final class Result {
        public final boolean ok;
        public final String detail;
        public final String deviceGuid;

        Result(boolean ok, String detail, String deviceGuid) {
            this.ok = ok;
            this.detail = detail;
            this.deviceGuid = deviceGuid;
        }
    }

    /** Подключиться к pairing-порту и завершить SPAKE2-рукопожатие с 6-значным кодом. */
    public static Result pair(String host, int port, String code, AdbTlsIdentity identity,
                              String userName) {
        try {
            return pairInternal(host, port, code, identity, userName);
        } catch (Exception e) {
            String msg = e.getMessage();
            if (msg == null || msg.isEmpty()) {
                msg = e.getClass().getSimpleName();
            }
            return new Result(false, msg, null);
        }
    }

    private static Result pairInternal(String host, int port, String code,
                                       AdbTlsIdentity identity, String userName) throws Exception {
        String trimmed = code == null ? "" : code.trim();
        if (trimmed.length() != 6) {
            return new Result(false, "pairing code must be 6 digits", null);
        }
        byte[] codeBytes = trimmed.getBytes(StandardCharsets.US_ASCII);

        Socket raw = new Socket();
        raw.connect(new java.net.InetSocketAddress(host, port), 8000);
        raw.setSoTimeout(15000);
        try {
            SSLContext sc = SSLContext.getInstance("TLS");
            sc.init(identity.keyManagers(), identity.trustAllManagers(), new SecureRandom());
            SSLSocket socket = (SSLSocket) sc.getSocketFactory()
                    .createSocket(raw, host, port, true);
            socket.setUseClientMode(true);
            socket.setEnabledProtocols(new String[]{"TLSv1.3"});
            socket.setSoTimeout(15000);
            socket.startHandshake();

            byte[] exported = TlsKeyingMaterial.export(socket, EXPORTED_KEY_LABEL, EXPORTED_KEY_SIZE);
            if (exported == null || exported.length != EXPORTED_KEY_SIZE) {
                socket.close();
                return new Result(false, "TLS keying material export failed", null);
            }

            byte[] password = new byte[codeBytes.length + exported.length];
            System.arraycopy(codeBytes, 0, password, 0, codeBytes.length);
            System.arraycopy(exported, 0, password, codeBytes.length, exported.length);

            Spake2 spake = Spake2.newClient();
            byte[] myMsg = spake.generateMsg(password);
            DataInputStream in = new DataInputStream(socket.getInputStream());
            OutputStream out = socket.getOutputStream();
            PairingFrames.writeFrame(out, PairingFrames.TYPE_SPAKE2_MSG, myMsg);
            PairingFrames.Frame their = PairingFrames.readFrame(in);
            if (their.type != PairingFrames.TYPE_SPAKE2_MSG) {
                socket.close();
                return new Result(false, "expected SPAKE2_MSG, got " + their.type, null);
            }
            byte[] keyMaterial = spake.processMsg(their.payload);
            AesGcmCipher cipher = new AesGcmCipher(keyMaterial);

            byte[] peerInfo = new byte[PairingFrames.PEER_INFO_SIZE];
            peerInfo[0] = TYPE_ADB_RSA_PUB_KEY;
            byte[] pubLine = androidPublicKeyLine(
                    (RSAPublicKey) identity.certificate().getPublicKey(),
                    userName == null || userName.isEmpty() ? "atv-remote" : userName);
            System.arraycopy(pubLine, 0, peerInfo, 1,
                    Math.min(pubLine.length, PairingFrames.PEER_INFO_SIZE - 2));
            PairingFrames.writeFrame(out, PairingFrames.TYPE_PEER_INFO, cipher.encrypt(peerInfo));

            PairingFrames.Frame reply = PairingFrames.readFrame(in);
            socket.close();
            if (reply.type != PairingFrames.TYPE_PEER_INFO) {
                return new Result(false, "expected PEER_INFO, got " + reply.type, null);
            }
            byte[] theirInfo;
            try {
                theirInfo = cipher.decrypt(reply.payload);
            } catch (GeneralSecurityException e) {
                return new Result(false, "pairing code rejected", null);
            }
            if (theirInfo.length == 0 || theirInfo[0] != TYPE_ADB_DEVICE_GUID) {
                return new Result(false, "unexpected peer info type", null);
            }
            return new Result(true, "", extractGuid(theirInfo));
        } finally {
            try {
                raw.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static String extractGuid(byte[] peerInfo) {
        int end = 1;
        while (end < peerInfo.length && peerInfo[end] != 0) {
            end++;
        }
        return end > 1 ? new String(peerInfo, 1, end - 1, StandardCharsets.US_ASCII) : "";
    }

    /**
     * Строка ADB public key для PeerInfo: base64(ANDROID_PUBKEY 524 байта) + " user@host",
     * как в AOSP CalculatePublicKey. Формат блоба — как у {@code AdbClient.publicKeyBlob}.
     */
    private static byte[] androidPublicKeyLine(RSAPublicKey rsa, String userName) {
        byte[] blob = androidPubkeyBytes(rsa.getModulus(), rsa.getPublicExponent());
        String base64 = java.util.Base64.getEncoder().encodeToString(blob);
        return (base64 + " " + userName).getBytes(StandardCharsets.US_ASCII);
    }

    private static byte[] androidPubkeyBytes(java.math.BigInteger n, java.math.BigInteger e) {
        final int mod = 256;
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream(4 + 4 + mod + mod + 4);
        writeLeU32(b, 64); // modulus size words
        long n0 = n.mod(java.math.BigInteger.ONE.shiftLeft(32)).longValue() & 0xFFFFFFFFL;
        long inv = java.math.BigInteger.valueOf(n0)
                .modInverse(java.math.BigInteger.ONE.shiftLeft(32)).longValue() & 0xFFFFFFFFL;
        writeLeU32(b, (0x100000000L - inv) & 0xFFFFFFFFL);
        writeLePadded(b, stripLeadingZero(n.toByteArray()), mod);
        writeLePadded(b, stripLeadingZero(
                java.math.BigInteger.ONE.shiftLeft(4096).mod(n).toByteArray()), mod);
        writeLeU32(b, e.longValue() & 0xFFFFFFFFL);
        return b.toByteArray();
    }

    private static void writeLePadded(java.io.ByteArrayOutputStream b, byte[] bigEndian, int size) {
        for (int i = 0; i < size; i++) {
            int src = bigEndian.length - 1 - i;
            b.write(src >= 0 ? (bigEndian[src] & 0xff) : 0);
        }
    }

    private static void writeLeU32(java.io.ByteArrayOutputStream b, long v) {
        b.write((int) (v & 0xff));
        b.write((int) ((v >> 8) & 0xff));
        b.write((int) ((v >> 16) & 0xff));
        b.write((int) ((v >> 24) & 0xff));
    }

    private static byte[] stripLeadingZero(byte[] in) {
        int off = 0;
        while (off < in.length - 1 && in[off] == 0) {
            off++;
        }
        if (off == 0) {
            return in;
        }
        byte[] out = new byte[in.length - off];
        System.arraycopy(in, off, out, 0, out.length);
        return out;
    }
}
