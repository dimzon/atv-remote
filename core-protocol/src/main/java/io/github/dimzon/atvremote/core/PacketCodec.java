/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Бинарный протокол v1: [version=1][type:u8][payloadLen:u16 BE][payload].
 * Значения типов взяты из PacketConstants/JADX реверса (docs/protocol-v1.md).
 */
public final class PacketCodec {
    public static final int VERSION = 1;
    public static final int HEADER_SIZE = 4;
    public static final int MAX_PACKET_SIZE = 65539;
    public static final int MAX_STRING_LENGTH = 1024;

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

    // CONFIGURE (PacketConstants): оригинал шлёт 32 указателя и режим «виртуальный пульт».
    public static final int MAX_POINTERS = 32;
    public static final int INPUT_MODE_VIRTUAL_REMOTE = 3;

    // Bundle-маркеры из PacketConstants
    private static final int BUNDLE_MARKER_INTERNAL = 0x00FA0000;
    public static final short BM_S_HELLO = 1;
    public static final short BM_C_HELLO = 2;
    public static final short BM_S_HELLO2 = 3;
    public static final short BM_C_CURRENT_ID = 4;

    /** KEYEVENT: [index:long][action:int][keyCode:int]. Нажатие — два сообщения: DOWN, затем UP. */
    public static final int ACTION_DOWN = 0;
    public static final int ACTION_UP = 1;

    private final AtomicLong index = new AtomicLong();

    public byte[] keyEvent(int action, int keyCode) {
        return packet(MT_KEYEVENT, ByteBuffer.allocate(16)
                .putLong(index.getAndIncrement()).putInt(action).putInt(keyCode).array());
    }

    /**
     * action — полный MotionEvent.getAction() (действие + индекс указателя в старшем байте).
     * Число записей не кодируется: сервер выводит его из размера пакета (до 240).
     */
    public byte[] motionEvent(int action, int[] pointerIds, Touch[] touches) {
        // Ограничения сервера: указателей меньше 32 с id 0..31, записей не больше 240.
        if (pointerIds.length > 31 || touches.length > 240) {
            throw new IllegalArgumentException("at most 31 pointers and 240 touches");
        }
        for (int id : pointerIds) {
            if (id < 0 || id > 31) {
                throw new IllegalArgumentException("pointer id must be 0..31, got " + id);
            }
        }
        int size = 4 + 1 + pointerIds.length * 4
                + touches.length * (8 + pointerIds.length * 8);
        ByteBuffer b = buffer(size);
        b.putInt(action);
        b.put((byte) pointerIds.length);
        for (int id : pointerIds) {
            b.putInt(id);
        }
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

    /**
     * CONFIGURE: [width][height][maxPointers][inputMode][0][0][name].
     * Сервер отвечает CONFIGURE_FAILURE с причиной 1 (размер вне 1..10000),
     * 2 (inputMode вне 0..3) или 4 (maxPointers вне 1..32).
     */
    public byte[] configure(int width, int height, int maxPointers, int inputMode, String name) {
        ByteBuffer b = buffer(8 + 1 + 1 + 1 + 1 + 1 + (name == null ? 0 : 5 + name.getBytes(StandardCharsets.UTF_8).length));
        b.putInt(width).putInt(height);
        b.put((byte) maxPointers).put((byte) inputMode);
        b.put((byte) 0).put((byte) 0);
        putCharSequence(b, name);
        return packet(MT_CONFIGURE, Arrays.copyOf(b.array(), b.position()));
    }

    /**
     * Конфигурация как в оригинальном пульте: 1×1, 32 указателя, INPUT_MODE_VIRTUAL_REMOTE.
     * В этом режиме жесты трекпада (свайпы → D-pad, тап → OK) разбирает сам ТВ.
     */
    public byte[] configureVirtualRemote(String name) {
        return configure(1, 1, MAX_POINTERS, INPUT_MODE_VIRTUAL_REMOTE, name);
    }

    public byte[] interactive(boolean interactive) {
        return packet(MT_INTERACTIVE, new byte[]{(byte) (interactive ? 1 : 0)});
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

    /** Подтип 4: удалить символы перед/после курсора (как deleteSurroundingText у InputConnection). */
    public byte[] deleteSurroundingText(int beforeLength, int afterLength) {
        return packet(MT_IME_MESSAGE, ByteBuffer.allocate(9)
                .put((byte) 4).putInt(beforeLength).putInt(afterLength).array());
    }

    /** Подтип 8: завершить composing-текст (как finishComposingText у InputConnection). */
    public byte[] finishComposingText() {
        return packet(MT_IME_MESSAGE, new byte[]{8});
    }

    /**
     * SHOWIME (пустой payload — общий запрос без поля ввода): EditorInfo с провода в порядке
     * клиентского парсера оригинала. Хвост пакета (ExtractedText) не нужен UI — пропускается.
     * @return null, если разобрать нечего (пустой payload или обрыв посередине).
     */
    public static ImeInfo parseShowIme(byte[] payload) {
        if (payload == null || payload.length <= 0) {
            return null;
        }
        try {
            ByteBuffer b = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN);
            int inputType = b.getInt();
            int imeOptions = b.getInt();
            String privateImeOptions = readCharSequence(b);
            String actionLabel = readCharSequence(b);
            int actionId = b.getInt();
            int initialSelStart = b.getInt();
            int initialSelEnd = b.getInt();
            int initialCapsMode = b.getInt();
            String hintText = readCharSequence(b);
            String label = readCharSequence(b);
            String packageName = readCharSequence(b);
            int fieldId = b.getInt();
            String fieldName = readCharSequence(b);
            boolean restart = b.get() == 1;
            return new ImeInfo(inputType, imeOptions, actionId, initialSelStart, initialSelEnd,
                    initialCapsMode, fieldId, restart, privateImeOptions, actionLabel, hintText,
                    label, packageName, fieldName);
        } catch (RuntimeException e) {
            return null; // обрыв или чужой формат — поля ввода не будет
        }
    }

    /** Чтение CharSequence с провода: 1 = null, 0 + длина + UTF-8 (зеркало putCharSequence). */
    private static String readCharSequence(ByteBuffer b) {
        byte marker = b.get();
        if (marker != 0) {
            return null;
        }
        int length = b.getInt();
        if (length < 0 || length > b.remaining()) {
            throw new IllegalArgumentException("bad charsequence length: " + length);
        }
        byte[] bytes = new byte[length];
        b.get(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    /**
     * BUNDLE: [0x00FA0000|type:int][n:short][types:bytes×n] + [key:cs][value]×n
     * (encodeTransmitBundle). Аргументы — пары «ключ, значение»
     * (Byte/Short/Integer/Long/Float/Boolean/String).
     */
    public byte[] bundle(short messageType, Object... keyValues) {
        if (messageType < BM_S_HELLO || messageType > BM_C_CURRENT_ID || (keyValues.length & 1) != 0) {
            throw new IllegalArgumentException("bundle needs message type 1..4 and key/value pairs");
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        try {
            out.writeInt(BUNDLE_MARKER_INTERNAL | messageType);
            out.writeShort(keyValues.length / 2);
            for (int i = 0; i < keyValues.length; i += 2) {
                out.writeByte(bundleType(keyValues[i + 1]));
            }
            for (int i = 0; i < keyValues.length; i += 2) {
                writeCharSequence(out, (String) keyValues[i]);
                Object value = keyValues[i + 1];
                switch (bundleType(value)) {
                    case 0:
                        out.writeByte((Byte) value);
                        break;
                    case 1:
                        out.writeShort((Short) value);
                        break;
                    case 2:
                        out.writeInt((Integer) value);
                        break;
                    case 3:
                        out.writeLong((Long) value);
                        break;
                    case 4:
                        out.writeFloat((Float) value);
                        break;
                    case 5:
                        out.writeBoolean((Boolean) value);
                        break;
                    default:
                        writeCharSequence(out, (String) value);
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException(e); // ByteArrayOutputStream не бросает IOException
        }
        return packet(MT_BUNDLE, bytes.toByteArray());
    }

    private static int bundleType(Object value) {
        if (value instanceof Byte) {
            return 0;
        }
        if (value instanceof Short) {
            return 1;
        }
        if (value instanceof Integer) {
            return 2;
        }
        if (value instanceof Long) {
            return 3;
        }
        if (value instanceof Float) {
            return 4;
        }
        if (value instanceof Boolean) {
            return 5;
        }
        if (value instanceof String) {
            return 6;
        }
        throw new IllegalArgumentException("Unsupported bundle value type");
    }

    private static void writeCharSequence(DataOutputStream out, String text) throws IOException {
        if (text == null) {
            out.writeByte(1);
            return;
        }
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_STRING_LENGTH) {
            throw new IllegalArgumentException("string too long");
        }
        out.writeByte(0);
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    public byte[] string(String text) {
        return packet(MT_STRING, text.getBytes(StandardCharsets.UTF_8));
    }

    /** android.media.AudioFormat.CHANNEL_IN_MONO и ENCODING_PCM_16BIT для обоих каналов v1. */
    public byte[] voiceConfigMono16(int sampleRate) {
        return voiceConfig(sampleRate, 16, 2);
    }

    public byte[] voiceConfig(int sampleRate, int channelConfig, int format) {
        return packet(MT_VOICE_CONFIG, ByteBuffer.allocate(12)
                .putInt(sampleRate).putInt(channelConfig).putInt(format).array());
    }

    public byte[] voicePacket(byte[] pcm) {
        return packet(MT_VOICE_PACKET, pcm);
    }

    /** PING шлёт только ТВ; клиент обязан отвечать PONG (клиентский PING сервер не понимает). */
    public static byte[] ping() {
        return new byte[]{VERSION, MT_PING, 0, 0};
    }

    public static byte[] pong() {
        return new byte[]{VERSION, MT_PONG, 0, 0};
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

    /** Один пакет v1 из потока TLS или Bluetooth RFCOMM, включая короткие чтения. */
    public static Packet read(DataInputStream in) throws IOException {
        byte[] header = new byte[HEADER_SIZE];
        in.readFully(header);
        int length = payloadLength(header);
        byte[] payload = new byte[length];
        in.readFully(payload);
        return new Packet(header[1] & 0xff, payload);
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

    private static byte[] packet(int type, byte[] payload) {
        if (payload.length > 0xFFFF) {
            throw new IllegalArgumentException("payload too big");
        }
        ByteBuffer out = buffer(HEADER_SIZE + payload.length);
        out.put((byte) VERSION).put((byte) type).putShort((short) payload.length).put(payload);
        return out.array();
    }
}
