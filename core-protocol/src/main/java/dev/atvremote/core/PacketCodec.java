/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package dev.atvremote.core;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Бинарный протокол v1: [version=1][type:u8][payloadLen:u16 BE][payload].
 * Значения типов взяты из PacketConstants/JADX реверса (docs/protocol-v1.md).
 */
public final class PacketCodec {
    public static final int VERSION = 1;
    public static final int HEADER_SIZE = 4;
    public static final int MAX_PACKET_SIZE = 65539;

    public static final int MT_CONFIGURE = 0;
    public static final int MT_KEYEVENT = 2;
    public static final int MT_MOTIONEVENT = 3;
    public static final int MT_SHOWIME = 5;
    public static final int MT_HIDEIME = 6;
    public static final int MT_CONFIGURE_SUCCESS = 7;
    public static final int MT_CONFIGURE_FAILURE = 8;
    public static final int MT_VERSION_TOO_HIGH = 9;
    public static final int MT_VERSION_TOO_LOW = 10;
    public static final int MT_START_VOICE = 11;
    public static final int MT_STOP_VOICE = 12;
    public static final int MT_VOICE_CONFIG = 13;
    public static final int MT_VOICE_PACKET = 14;
    public static final int MT_STRING = 15;
    public static final int MT_INTENT = 16;
    public static final int MT_COMPLETION_INFO = 17;
    public static final int MT_IME_MESSAGE = 18;
    public static final int MT_INTERACTIVE = 19;
    public static final int MT_PING = 20;
    public static final int MT_PONG = 21;
    public static final int MT_REPLY_GET_TEXT_BEFORE_CURSOR = 22;
    public static final int MT_REPLY_GET_TEXT_AFTER_CURSOR = 23;
    public static final int MT_REPLY_GET_CURSOR_CAPS_MODE = 24;
    public static final int MT_REPLY_GET_EXTRACTED_TEXT = 25;
    public static final int MT_REPLY_GET_SELECTED_TEXT = 26;
    public static final int MT_DEVELOPER_STATUS = 27;
    public static final int MT_TAKE_BUGREPORT = 28;
    public static final int MT_CANCEL_BUGREPORT = 29;
    public static final int MT_BUGREPORT_STATUS = 30;
    public static final int MT_ASSET_HEADER = 32;
    public static final int MT_ASSET_FOOTER = 33;
    public static final int MT_ASSET_DATA = 34;
    public static final int MT_BUNDLE = 35;
    public static final int MT_CAPABILITIES = 36;

    // Bundle-маркеры из PacketConstants
    private static final int BUNDLE_MARKER_INTERNAL = 0x00FA0000;
    public static final short BM_S_HELLO = 1;
    public static final short BM_C_HELLO = 2;
    public static final short BM_S_HELLO2 = 3;
    public static final short BM_C_CURRENT_ID = 4;

    private long index;

    public byte[] keyEvent(int keyCode, int metaState) {
        return packet(MT_KEYEVENT, ByteBuffer.allocate(16)
                .putLong(index++).putInt(keyCode).putInt(metaState).array());
    }

    /** Одна запись истории жеста: время + координаты всех указателей (dip). */
    public static final class Touch {
        public final long time;
        public final float[] xs;
        public final float[] ys;

        public Touch(long time, float[] xs, float[] ys) {
            this.time = time;
            this.xs = xs;
            this.ys = ys;
        }
    }

    public byte[] motionEvent(int action, int[] pointerIds, Touch[] touches) {
        int size = 4 + 1 + pointerIds.length * 4 + 1
                + touches.length * (8 + pointerIds.length * 8);
        ByteBuffer b = buffer(size);
        b.putInt(action);
        b.put((byte) pointerIds.length);
        for (int id : pointerIds) {
            b.putInt(id);
        }
        b.put((byte) touches.length);
        for (Touch t : touches) {
            b.putLong(t.time);
            if (t.xs.length != pointerIds.length || t.ys.length != pointerIds.length) {
                throw new IllegalArgumentException("each touch must contain every pointer");
            }
            for (int i = 0; i < pointerIds.length; i++) {
                b.putFloat(t.xs[i]).putFloat(t.ys[i]);
            }
        }
        return packet(MT_MOTIONEVENT, b.array());
    }

    public byte[] configure(int widthDip, int heightDip, int maxPointers, int maxTouches, String name) {
        ByteBuffer b = buffer(10 + 1 + 1 + 1 + 1 + 1 + (name == null ? 0 : 5 + name.getBytes(StandardCharsets.UTF_8).length));
        b.putInt(widthDip).putInt(heightDip);
        b.put((byte) maxPointers).put((byte) maxTouches);
        b.put((byte) 0).put((byte) 0);
        putCharSequence(b, name);
        trimAndFlip(b);
        return packet(MT_CONFIGURE, Arrays.copyOf(b.array(), b.position()));
    }

    public byte[] commitText(String text, int newCursorPosition) {
        ByteBuffer b = buffer(1 + 5 + text.getBytes(StandardCharsets.UTF_8).length + 4);
        b.put((byte) 3);
        putCharSequence(b, text);
        b.putInt(newCursorPosition);
        return packet(MT_IME_MESSAGE, Arrays.copyOf(b.array(), b.position()));
    }

    public byte[] setComposingText(String text, int newCursorPosition) {
        ByteBuffer b = buffer(1 + 5 + text.getBytes(StandardCharsets.UTF_8).length + 4);
        b.put((byte) 2);
        putCharSequence(b, text);
        b.putInt(newCursorPosition);
        return packet(MT_IME_MESSAGE, Arrays.copyOf(b.array(), b.position()));
    }

    public byte[] performEditorAction(int action) {
        ByteBuffer b = buffer(5);
        b.put((byte) 1).putInt(action);
        return packet(MT_IME_MESSAGE, b.array());
    }

    public byte[] bundleHello(short messageType, Object... entries) {
        // Marker | type (int), entry count (short), variable type ids (bytes), then values.
        int valueSize = 0;
        byte[] ids = new byte[entries.length];
        for (int i = 0; i < entries.length; i++) {
            Object value = entries[i];
            if (value instanceof Integer) {
                ids[i] = 2;
                valueSize += 4;
            } else if (value instanceof Long) {
                ids[i] = 3;
                valueSize += 8;
            } else if (value instanceof String) {
                ids[i] = 6;
                valueSize += 5 + ((String) value).getBytes(StandardCharsets.UTF_8).length;
            } else if (value instanceof Boolean) {
                ids[i] = 5;
                valueSize += 1;
            } else {
                throw new IllegalArgumentException("Unsupported bundle value type");
            }
        }
        ByteBuffer b = buffer(4 + 2 + ids.length + valueSize);
        b.putInt(BUNDLE_MARKER_INTERNAL | messageType);
        b.putShort((short) entries.length);
        b.put(ids);
        for (Object value : entries) {
            if (value instanceof Integer) {
                b.putInt((Integer) value);
            } else if (value instanceof Long) {
                b.putLong((Long) value);
            } else if (value instanceof Boolean) {
                b.put((byte) ((Boolean) value ? 1 : 0));
            } else {
                putCharSequence(b, (String) value);
            }
        }
        return packet(MT_BUNDLE, Arrays.copyOf(b.array(), b.position()));
    }

    public byte[] string(String text) {
        return packet(MT_STRING, text.getBytes(StandardCharsets.UTF_8));
    }

    public byte[] voiceConfig(int sampleRate, int channelConfig, int format) {
        return packet(MT_VOICE_CONFIG, ByteBuffer.allocate(12)
                .putInt(sampleRate).putInt(channelConfig).putInt(format).array());
    }

    public byte[] voicePacket(byte[] pcm) {
        return packet(MT_VOICE_PACKET, pcm);
    }

    public static byte[] ping() {
        return new byte[]{VERSION, MT_PING, 0, 0};
    }

    public static byte[] pong() {
        return new byte[]{VERSION, MT_PONG, 0, 0};
    }

    public static byte[] showImeSimple() {
        return new byte[]{VERSION, MT_SHOWIME, 0, 0};
    }

    public static byte[] hideIme() {
        return new byte[]{VERSION, MT_HIDEIME, 0, 0};
    }

    public static byte[] startVoice() {
        return new byte[]{VERSION, MT_START_VOICE, 0, 0};
    }

    public static byte[] stopVoice() {
        return new byte[]{VERSION, MT_STOP_VOICE, 0, 0};
    }

    public static byte[] takeBugReport() {
        return new byte[]{VERSION, MT_TAKE_BUGREPORT, 0, 0};
    }

    /** Результат разбора входящего пакета. */
    public static final class Packet {
        public final int type;
        public final byte[] payload;

        public Packet(int type, byte[] payload) {
            this.type = type;
            this.payload = payload;
        }

        public String asString() {
            return new String(payload, StandardCharsets.UTF_8);
        }
    }

    public static Packet decode(byte[] packet) {
        if (packet == null || packet.length < HEADER_SIZE) {
            throw new IllegalArgumentException("packet too short");
        }
        if ((packet[0] & 0xFF) != VERSION) {
            throw new IllegalArgumentException("bad packet version: " + (packet[0] & 0xFF));
        }
        int type = packet[1] & 0xFF;
        int length = ((packet[2] & 0xFF) << 8) | (packet[3] & 0xFF);
        if (length < 0 || HEADER_SIZE + length > packet.length) {
            throw new IllegalArgumentException("bad payload length: " + length);
        }
        return new Packet(type, Arrays.copyOfRange(packet, HEADER_SIZE, HEADER_SIZE + length));
    }

    /** Число байт полезной нагрузки, ожидаемое по заголовку (для чтения из потока). */
    public static int payloadLength(byte[] header) {
        if (header == null || header.length < HEADER_SIZE || (header[0] & 0xFF) != VERSION) {
            throw new IllegalArgumentException("bad packet header");
        }
        return ((header[2] & 0xFF) << 8) | (header[3] & 0xFF);
    }

    private static ByteBuffer buffer(int size) {
        if (size > MAX_PACKET_SIZE) {
            throw new IllegalArgumentException("packet too big");
        }
        return ByteBuffer.allocate(size).order(ByteOrder.BIG_ENDIAN);
    }

    private static void putCharSequence(ByteBuffer b, String text) {
        if (text == null) {
            b.put((byte) 1);
        } else {
            byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
            b.put((byte) 0).putInt(bytes.length).put(bytes);
        }
    }

    private static void trimAndFlip(ByteBuffer b) {
        // No-op: вызывающие используют Arrays.copyOf(b.array(), b.position()).
    }

    private static byte[] packet(int type, byte[] payload) {
        if (payload.length > 0xFFFF) {
            throw new IllegalArgumentException("payload too big");
        }
        ByteBuffer out = buffer(HEADER_SIZE + payload.length);
        out.put((byte) VERSION).put((byte) type).putShort((short) payload.length).put(payload);
        return out.array();
    }
}
