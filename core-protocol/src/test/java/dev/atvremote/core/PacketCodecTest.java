/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package dev.atvremote.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import java.nio.ByteBuffer;
import org.junit.Test;

public class PacketCodecTest {
    @Test
    public void pingAndPongAreExactReferenceBytes() {
        assertArrayEquals(new byte[]{1, 20, 0, 0}, PacketCodec.ping());
        assertArrayEquals(new byte[]{1, 21, 0, 0}, PacketCodec.pong());
        assertArrayEquals(new byte[]{1, 11, 0, 0}, PacketCodec.startVoice());
        assertArrayEquals(new byte[]{1, 12, 0, 0}, PacketCodec.stopVoice());
    }

    @Test
    public void keyEventHasIndexKeycodeAndMetaState() {
        PacketCodec codec = new PacketCodec();
        byte[] packet = codec.keyEvent(24, 0); // VOLUME_UP
        assertArrayEquals(new byte[]{1, 2, 0, 16}, java.util.Arrays.copyOf(packet, 4));
        ByteBuffer b = ByteBuffer.wrap(packet, 4, 16);
        assertEquals(0L, b.getLong());
        assertEquals(24, b.getInt());
        assertEquals(0, b.getInt());

        byte[] next = codec.keyEvent(25, 0); // VOLUME_DOWN, следующий индекс
        assertEquals(1L, ByteBuffer.wrap(next, 4, 8).getLong());
    }

    @Test
    public void configureMatchesReferenceLayout() {
        byte[] packet = new PacketCodec().configure(1920, 1080, (byte) 8, (byte) 240, "Phone");
        assertEquals(1, packet[0]);
        assertEquals(0, packet[1]);
        ByteBuffer b = ByteBuffer.wrap(packet, 4, packet.length - 4);
        assertEquals(1920, b.getInt());
        assertEquals(1080, b.getInt());
        assertEquals(8, b.get() & 0xFF);
        assertEquals(240, b.get() & 0xFF);
        assertEquals(0, b.get());
        assertEquals(0, b.get());
        assertEquals(0, b.get()); // charSequence: non-null
        assertEquals(5, b.getInt());
    }

    @Test
    public void commitTextUsesImeSubtype3() {
        byte[] packet = new PacketCodec().commitText("hi", 1);
        assertEquals(1, packet[0]);
        assertEquals(18, packet[1]);
        ByteBuffer b = ByteBuffer.wrap(packet, 4, packet.length - 4);
        assertEquals(3, b.get() & 0xFF);
        assertEquals(0, b.get());
        assertEquals(2, b.getInt());
        assertEquals('h', b.get());
        assertEquals('i', b.get());
        assertEquals(1, b.getInt());
    }

    @Test
    public void motionEventEncodesPointersAndHistory() {
        byte[] packet = new PacketCodec().motionEvent(0, new int[]{0},
                new PacketCodec.Touch[]{new PacketCodec.Touch(123L, new float[]{10.5f}, new float[]{20.5f})});
        assertEquals(3, packet[1]);
        ByteBuffer b = ByteBuffer.wrap(packet, 4, packet.length - 4);
        assertEquals(0, b.getInt());
        assertEquals(1, b.get() & 0xFF);
        assertEquals(0, b.getInt());
        assertEquals(1, b.get() & 0xFF);
        assertEquals(123L, b.getLong());
        assertEquals(10.5f, b.getFloat(), 0.001f);
        assertEquals(20.5f, b.getFloat(), 0.001f);
    }

    @Test
    public void decodeChecksHeaderAndPayload() {
        PacketCodec.Packet p = PacketCodec.decode(new byte[]{1, 20, 0, 0});
        assertEquals(PacketCodec.MT_PING, p.type);
        assertEquals(0, p.payload.length);
        try {
            PacketCodec.decode(new byte[]{2, 20, 0, 0});
            org.junit.Assert.fail("bad version must throw");
        } catch (IllegalArgumentException expected) {
            // ok
        }
    }
}
