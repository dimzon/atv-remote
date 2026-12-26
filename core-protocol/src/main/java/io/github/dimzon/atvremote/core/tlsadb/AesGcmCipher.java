/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.tlsadb;

import java.security.GeneralSecurityException;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * AES-128-GCM поверх HKDF(SPAKE2 key material, "adb pairing_auth aes-128-gcm key", 16).
 * Nonce = 12 байт: первые 8 — little-endian счётчик сообщения, остальные нули (BoringSSL).
 */
final class AesGcmCipher {
    private static final byte[] INFO =
            "adb pairing_auth aes-128-gcm key".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    private static final int KEY_LEN = 16;

    private final SecretKeySpec key;
    private long encSeq;
    private long decSeq;

    AesGcmCipher(byte[] keyMaterial) {
        this.key = new SecretKeySpec(hkdfSha256(keyMaterial, INFO, KEY_LEN), "AES");
    }

    synchronized byte[] encrypt(byte[] plain) throws GeneralSecurityException {
        return run(Cipher.ENCRYPT_MODE, encSeq++, plain);
    }

    synchronized byte[] decrypt(byte[] sealed) throws GeneralSecurityException {
        try {
            return run(Cipher.DECRYPT_MODE, decSeq, sealed);
        } finally {
            decSeq++;
        }
    }

    private byte[] run(int mode, long seq, byte[] data) throws GeneralSecurityException {
        byte[] nonce = new byte[12];
        for (int i = 0; i < 8; i++) {
            nonce[i] = (byte) (seq >>> (8 * i));
        }
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(mode, key, new GCMParameterSpec(128, nonce));
        return c.doFinal(data);
    }

    /** HKDF-SHA256: extract(salt = 32 нуля, ikm) → expand(info, 0x01). */
    private static byte[] hkdfSha256(byte[] ikm, byte[] info, int outLen) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(new byte[32], "HmacSHA256"));
            byte[] prk = mac.doFinal(ikm);
            mac.init(new SecretKeySpec(prk, "HmacSHA256"));
            mac.update(info);
            mac.update((byte) 0x01);
            return Arrays.copyOf(mac.doFinal(), outLen);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
