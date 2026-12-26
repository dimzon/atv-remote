/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.tlsadb;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;

import java.nio.charset.StandardCharsets;
import org.junit.Test;

/** AES-128-GCM: round-trip и несовместимость с изменённым ключом. */
public class AesGcmCipherTest {
    @Test
    public void roundTrip() throws Exception {
        byte[] material = "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.US_ASCII);
        AesGcmCipher a = new AesGcmCipher(material);
        AesGcmCipher b = new AesGcmCipher(material);
        byte[] plain = "peer-info".getBytes(StandardCharsets.UTF_8);
        byte[] sealed = a.encrypt(plain);
        assertEquals(plain.length + 16, sealed.length);
        assertArrayEquals(plain, b.decrypt(sealed));
    }

    @Test
    public void tamperedCiphertextFails() throws Exception {
        byte[] material = "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.US_ASCII);
        AesGcmCipher enc = new AesGcmCipher(material);
        AesGcmCipher dec = new AesGcmCipher(material);
        byte[] sealed = enc.encrypt("peer-info".getBytes(StandardCharsets.UTF_8));
        sealed[5] ^= 1;
        assertThrows(Exception.class, () -> dec.decrypt(sealed));
    }

    @Test
    public void differentKeyMaterialFails() throws Exception {
        AesGcmCipher enc = new AesGcmCipher("k".getBytes(StandardCharsets.US_ASCII));
        AesGcmCipher dec = new AesGcmCipher("K".getBytes(StandardCharsets.US_ASCII));
        byte[] sealed = enc.encrypt("peer-info".getBytes(StandardCharsets.UTF_8));
        assertThrows(Exception.class, () -> dec.decrypt(sealed));
    }
}
