/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.tuya;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.Test;

public class TuyaFrameCodecTest {
    private static final byte[] KEY = "0123456789abcdef".getBytes(StandardCharsets.US_ASCII);

    @Test
    public void gcm6699Roundtrip() throws Exception {
        byte[] body = "{\"dps\":{\"201\":\"ok\"}}".getBytes(StandardCharsets.UTF_8);
        byte[] frame = TuyaFrameCodec.encode6699Reply(42, 0x0D, 0, body, KEY, true);
        assertEquals(TuyaFrameCodec.MAGIC_6699,
                ByteBuffer.wrap(frame).order(java.nio.ByteOrder.BIG_ENDIAN).getInt(0));
        byte[] read = TuyaFrameCodec.readRawFrame(new ByteArrayInputStream(frame));
        assertArrayEquals(frame, read);
        TuyaFrameCodec.Frame dec = TuyaFrameCodec.decodeFromDevice(read, KEY, true);
        assertEquals(0x0D, dec.cmd);
        assertEquals(0, dec.retcode);
        assertEquals("{\"dps\":{\"201\":\"ok\"}}",
                new String(TuyaFrameCodec.stripVersionHeader(dec.payload), StandardCharsets.UTF_8));
    }

    @Test
    public void gcmTamperDetected() throws Exception {
        byte[] frame = TuyaFrameCodec.encode6699Reply(1, 0x0D, 0,
                "{}".getBytes(StandardCharsets.UTF_8), KEY, false);
        frame[25] ^= 0x01; // подмена шифртекста
        try {
            TuyaFrameCodec.decodeFromDevice(frame, KEY, true);
            fail("GCM tag should reject tampered ciphertext");
        } catch (java.io.IOException expected) {
            assertTrue(expected.getMessage().contains("GCM"));
        }
    }

    @Test
    public void ecb55aaRoundtrip() throws Exception {
        byte[] body = "{\"dps\":{\"201\":\"ok\"}}".getBytes(StandardCharsets.UTF_8);
        byte[] frame = TuyaFrameCodec.encode33Reply(7, 0x07, 0, body, KEY, true);
        byte[] read = TuyaFrameCodec.readRawFrame(new ByteArrayInputStream(frame));
        assertArrayEquals(frame, read);
        TuyaFrameCodec.Frame dec = TuyaFrameCodec.decodeFromDevice(read, KEY, false);
        assertEquals(0x07, dec.cmd);
        assertEquals(0, dec.retcode);
        assertEquals("{\"dps\":{\"201\":\"ok\"}}",
                new String(TuyaFrameCodec.stripVersionHeader(dec.payload), StandardCharsets.UTF_8));
    }

    @Test
    public void crcTamperDetected() throws Exception {
        byte[] frame = TuyaFrameCodec.encode33Reply(1, 0x07, 0,
                "{}".getBytes(StandardCharsets.UTF_8), KEY, true);
        frame[22] ^= 0x01;
        try {
            TuyaFrameCodec.decodeFromDevice(frame, KEY, false);
            fail("CRC32 should reject tampered frame");
        } catch (java.io.IOException expected) {
            assertTrue(expected.getMessage().contains("crc"));
        }
    }

    @Test
    public void handshakeStep2RetcodeStrip() throws Exception {
        byte[] remoteNonce = "fedcba9876543210".getBytes(StandardCharsets.US_ASCII);
        byte[] hmac = TuyaFrameCodec.hmacSha256(KEY, "0123456789abcdef".getBytes(StandardCharsets.US_ASCII));
        byte[] plain = new byte[4 + remoteNonce.length + hmac.length];
        System.arraycopy(remoteNonce, 0, plain, 4, remoteNonce.length);
        System.arraycopy(hmac, 0, plain, 4 + remoteNonce.length, hmac.length);
        byte[] frame = TuyaFrameCodec.encodeRaw6699(99, 0x04, plain, KEY);
        TuyaFrameCodec.Frame dec = TuyaFrameCodec.decodeFromDevice(frame, KEY, true);
        assertEquals(0x04, dec.cmd);
        assertEquals(0, dec.retcode);
        assertEquals(48, dec.payload.length);
        assertArrayEquals(remoteNonce, Arrays.copyOfRange(dec.payload, 0, 16));
        assertArrayEquals(hmac, Arrays.copyOfRange(dec.payload, 16, 48));
    }
}
