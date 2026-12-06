/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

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
    public void keyEventIsIndexActionKeyCode() {
        // Как в оригинале: encodeKeyEvent(index, action, keyCode); сервер ждёт action 0 (DOWN) / 1 (UP).
        PacketCodec codec = new PacketCodec();
        byte[] packet = codec.keyEvent(PacketCodec.ACTION_DOWN, 24); // VOLUME_UP
        assertArrayEquals(new byte[]{1, 2, 0, 16}, java.util.Arrays.copyOf(packet, 4));
        ByteBuffer b = ByteBuffer.wrap(packet, 4, 16);
        assertEquals(0L, b.getLong());
        assertEquals(0, b.getInt());
        assertEquals(24, b.getInt());

        byte[] next = codec.keyEvent(PacketCodec.ACTION_UP, 24);
        ByteBuffer n = ByteBuffer.wrap(next, 4, 16);
        assertEquals(1L, n.getLong()); // следующий индекс
        assertEquals(1, n.getInt());
        assertEquals(24, n.getInt());
    }

    @Test
    public void configureMatchesReferenceLayout() {
        // Как в оригинале: encodeConfigure(1, 1, MAX_POINTERS=32, INPUT_MODE_VIRTUAL_REMOTE=3, name)
        byte[] packet = new PacketCodec().configureVirtualRemote("Phone");
        assertEquals(1, packet[0]);
        assertEquals(0, packet[1]);
        ByteBuffer b = ByteBuffer.wrap(packet, 4, packet.length - 4);
        assertEquals(1, b.getInt());
        assertEquals(1, b.getInt());
        assertEquals(32, b.get() & 0xFF);
        assertEquals(3, b.get() & 0xFF); // inputMode, не «maxTouches»: иначе CONFIGURE_FAILURE 2
        assertEquals(0, b.get());
        assertEquals(0, b.get());
        assertEquals(0, b.get()); // charSequence: non-null
        assertEquals(5, b.getInt());
        assertEquals("Phone", new String(packet, b.position(), 5, java.nio.charset.StandardCharsets.UTF_8));
    }

    @Test
    public void interactiveIsOneFlagByte() {
        assertArrayEquals(new byte[]{1, 19, 0, 1, 1}, new PacketCodec().interactive(true));
        assertArrayEquals(new byte[]{1, 19, 0, 1, 0}, new PacketCodec().interactive(false));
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
        // Размер на проводе сервер проверяет строго: 4 + 1 + 4*n + records*(8 + 8*n), без байта count.
        byte[] packet = new PacketCodec().motionEvent(0, new int[]{0},
                new Touch[]{new Touch(123L, new float[]{10.5f}, new float[]{20.5f})});
        assertEquals(3, packet[1]);
        assertEquals(4 + 4 + 1 + 4 + 8 + 4 + 4, packet.length);
        ByteBuffer b = ByteBuffer.wrap(packet, 4, packet.length - 4);
        assertEquals(0, b.getInt());
        assertEquals(1, b.get() & 0xFF);
        assertEquals(0, b.getInt());
        assertEquals(123L, b.getLong());
        assertEquals(10.5f, b.getFloat(), 0.001f);
        assertEquals(20.5f, b.getFloat(), 0.001f);
        assertEquals(0, b.remaining());

        // Полный action: ACTION_POINTER_UP (6) с индексом указателя 1 в старшем байте.
        byte[] twoPointers = new PacketCodec().motionEvent((1 << 8) | 6, new int[]{0, 1},
                new Touch[]{
                        new Touch(5L, new float[]{1f, 2f}, new float[]{3f, 4f}),
                        new Touch(6L, new float[]{1f, 2f}, new float[]{3f, 4f})});
        ByteBuffer p = ByteBuffer.wrap(twoPointers, 4, twoPointers.length - 4);
        assertEquals((1 << 8) | 6, p.getInt());
        assertEquals(2, p.get() & 0xFF);
        assertEquals(4 + 4 + 1 + 8 + 2 * (8 + 16), twoPointers.length);
    }

    @Test
    public void bundleCarriesKeysThenValues() {
        // encodeTransmitBundle: marker|type, счётчик, типы значений, затем «ключ, значение» каждой записи.
        byte[] packet = new PacketCodec().bundle(PacketCodec.BM_S_HELLO,
                "b", (byte) 7, "s", (short) 300, "i", 70000, "l", 1L << 40, "f", 1.5f, "ok", true, "n", "x");
        assertEquals(35, packet[1]);
        assertEquals(4 + 4 + 2 + 7 + 7 + 8 + 10 + 14 + 10 + 8 + 12, packet.length);
        ByteBuffer b = ByteBuffer.wrap(packet, 4, packet.length - 4);
        assertEquals(0x00FA0001, b.getInt()); // 0x00FA0000 | BUNDLE_MESSAGE_S_HELLO
        assertEquals(7, b.getShort());
        assertArrayEquals(new byte[]{0, 1, 2, 3, 4, 5, 6},
                java.util.Arrays.copyOfRange(packet, b.position(), b.position() + 7));
        b.position(b.position() + 7);
        assertEquals("b", bundleString(b));
        assertEquals(7, b.get());
        assertEquals("s", bundleString(b));
        assertEquals(300, b.getShort());
        assertEquals("i", bundleString(b));
        assertEquals(70000, b.getInt());
        assertEquals("l", bundleString(b));
        assertEquals(1L << 40, b.getLong());
        assertEquals("f", bundleString(b));
        assertEquals(1.5f, b.getFloat(), 0.001f);
        assertEquals("ok", bundleString(b));
        assertEquals(1, b.get());
        assertEquals("n", bundleString(b));
        assertEquals("x", bundleString(b));
        assertEquals(0, b.remaining());
    }

    private static String bundleString(ByteBuffer b) {
        assertEquals(0, b.get()); // не null
        byte[] bytes = new byte[b.getInt()];
        b.get(bytes);
        return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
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

    @Test
    public void deleteAndFinishAreImeSubtypes() {
        // Серверный парсер (c.b.a): subtype 4 → deleteSurroundingText(before, after); 8 → finishComposingText.
        byte[] delete = new PacketCodec().deleteSurroundingText(3, 1);
        assertEquals(PacketCodec.MT_IME_MESSAGE, delete[1] & 0xFF);
        ByteBuffer b = ByteBuffer.wrap(delete, 4, delete.length - 4);
        assertEquals(4, b.get());
        assertEquals(3, b.getInt());
        assertEquals(1, b.getInt());
        assertArrayEquals(new byte[]{1, 18, 0, 1, 8}, new PacketCodec().finishComposingText());
    }

    @Test
    public void showImeParsesEditorInfoFields() {
        // Порядок полей — клиентский парсер оригинала (ClientPacketParser case 5).
        ByteBuffer b = ByteBuffer.allocate(128);
        b.putInt(131073).putInt(0x51);            // inputType, imeOptions
        putCs(b, "private");                      // privateImeOptions
        b.put((byte) 1);                          // actionLabel = null
        b.putInt(42).putInt(0).putInt(5).putInt(1); // actionId, selStart, selEnd, capsMode
        putCs(b, "подсказка");                    // hintText
        b.put((byte) 1);                          // label = null
        putCs(b, "com.example");                  // packageName
        b.putInt(7);                              // fieldId
        putCs(b, "fieldName");                    // fieldName
        b.put((byte) 1);                          // restart
        ImeInfo info = PacketCodec.parseShowIme(java.util.Arrays.copyOf(b.array(), b.position()));
        assertEquals(131073, info.inputType);
        assertEquals(0x51, info.imeOptions);
        assertEquals("private", info.privateImeOptions);
        assertEquals(null, info.actionLabel);
        assertEquals(42, info.actionId);
        assertEquals(5, info.initialSelEnd);
        assertEquals(1, info.initialCapsMode);
        assertEquals("подсказка", info.hintText);
        assertEquals(null, info.label);
        assertEquals("com.example", info.packageName);
        assertEquals(7, info.fieldId);
        assertEquals("fieldName", info.fieldName);
        assertEquals(true, info.restart);
    }

    @Test
    public void showImeToleratesEmptyAndTruncatedPayload() {
        assertEquals(null, PacketCodec.parseShowIme(new byte[0]));
        assertEquals(null, PacketCodec.parseShowIme(null));
        assertEquals(null, PacketCodec.parseShowIme(new byte[]{0, 0, 0})); // обрыв посередине int
    }

    private static void putCs(ByteBuffer b, String text) {
        byte[] bytes = text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        b.put((byte) 0).putInt(bytes.length).put(bytes);
    }
}
