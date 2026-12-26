/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.tlsadb;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Method;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.junit.Test;

/** SPAKE2 по BoringSSL: точка 2*B (вектор Ed25519), совпадение ключей Alice/Bob. */
public class Spake2Test {
    private static byte[] hex(String s) {
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    @Test
    public void basePointTimesTwoMatchesEd25519Vector() throws Exception {
        Method m = Spake2.class.getDeclaredMethod("scalarmult", BigInteger.class, BigInteger[].class);
        m.setAccessible(true);
        Method decode = Spake2.class.getDeclaredMethod("decode", byte[].class);
        decode.setAccessible(true);
        Method encode = Spake2.class.getDeclaredMethod("encode", BigInteger[].class);
        encode.setAccessible(true);
        byte[] base = new byte[32];
        base[0] = 0x58;
        for (int i = 1; i < 32; i++) {
            base[i] = 0x66;
        }
        BigInteger[] b = (BigInteger[]) decode.invoke(null, (Object) base);
        BigInteger[] twoB = (BigInteger[]) m.invoke(null, BigInteger.valueOf(2), (Object) b);
        byte[] enc = (byte[]) encode.invoke(null, (Object) twoB);
        assertArrayEquals(
                hex("c9a3f86aae465f0e56513864510f3997561fa2c9e85ea21dc2292309f3cd6022"),
                enc);
    }

    @Test
    public void aliceBobSamePasswordSameKey() {
        byte[] pwd = "123456".getBytes(StandardCharsets.US_ASCII);
        Spake2 alice = Spake2.newClient();
        Spake2 bob = Spake2.newServer();
        byte[] aMsg = alice.generateMsg(pwd);
        byte[] bMsg = bob.generateMsg(pwd);
        assertEquals(32, aMsg.length);
        assertEquals(32, bMsg.length);
        byte[] aKey = alice.processMsg(bMsg);
        byte[] bKey = bob.processMsg(aMsg);
        assertEquals(64, aKey.length);
        assertEquals(64, bKey.length);
        assertArrayEquals(aKey, bKey);
    }

    @Test
    public void differentPasswordsDifferentKeys() {
        Spake2 alice = Spake2.newClient();
        Spake2 bob = Spake2.newServer();
        byte[] aMsg = alice.generateMsg("123456".getBytes(StandardCharsets.US_ASCII));
        byte[] bMsg = bob.generateMsg("654321".getBytes(StandardCharsets.US_ASCII));
        byte[] aKey = alice.processMsg(bMsg);
        byte[] bKey = bob.processMsg(aMsg);
        assertFalse(MessageDigest.isEqual(aKey, bKey));
    }

    @Test
    public void tamperedServerMessageChangesKey() {
        byte[] pwd = "123456".getBytes(StandardCharsets.US_ASCII);
        Spake2 alice = Spake2.newClient();
        Spake2 bob = Spake2.newServer();
        byte[] aMsg = alice.generateMsg(pwd);
        byte[] bMsg = bob.generateMsg(pwd);
        bMsg[0] ^= 1; // подмена точки
        boolean failed = false;
        byte[] aKey;
        try {
            aKey = alice.processMsg(bMsg);
        } catch (IllegalArgumentException e) {
            failed = true;
            aKey = null;
        }
        if (!failed && aKey != null) {
            byte[] bKey = bob.processMsg(aMsg);
            assertFalse(MessageDigest.isEqual(aKey, bKey));
        }
    }
}
