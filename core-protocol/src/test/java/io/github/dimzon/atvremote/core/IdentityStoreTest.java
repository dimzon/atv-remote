/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import org.junit.Test;

public class IdentityStoreTest {
    @Test
    public void generatesValidSelfSignedCertificateAndRoundTrips() throws Exception {
        IdentityStore store = IdentityStore.generate("ATV Remote test");
        assertNotNull(store.certificate());
        assertEquals("RSA", store.certificate().getPublicKey().getAlgorithm());
        assertEquals(2048, ((java.security.interfaces.RSAPublicKey) store.certificate().getPublicKey())
                .getModulus().bitLength());

        IdentityStore restored = IdentityStore.restore(store.serialize());
        assertArrayEquals(store.certificate().getEncoded(), restored.certificate().getEncoded());
    }

    @Test
    public void remembersAndForgetsServerCertificates() throws Exception {
        IdentityStore store = IdentityStore.generate("ATV Remote test");
        IdentityStore other = IdentityStore.generate("TV");
        String key = "192.168.1.21:6466";
        assertEquals(false, store.isTrusted(key, other.certificate()));
        store.rememberServer(key, other.certificate());
        assertEquals(true, store.isTrusted(key, other.certificate()));
        store.forgetServer(key);
        assertEquals(false, store.isTrusted(key, other.certificate()));
    }
}
