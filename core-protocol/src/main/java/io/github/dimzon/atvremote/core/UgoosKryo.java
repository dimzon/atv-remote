/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Мини-кодек Kryo 2.x для протокола Ugoos (docs/protocol-ugoos.md): только нужные нам
 * классы Kryonet и их поля. Формат сверен с декомпилом kryo/kryonet из серверного APK.
 *
 * <p>Объект = varint(classId + 2) + поля. Строка: null → 0x80, пустая → 0x81,
 * ASCII 2..63 → символы, последний с битом 0x80; иначе varint(длина+1) + UTF-8.
 * int — zigzag-varint.
 */
final class UgoosKryo {
    // Kryo сначала регистрирует 9 встроенных классов (Integer, String, Float, Boolean, Byte,
    // Character, Short, Long, Double → id 0..8), затем KryoSerialization — FrameworkMessage
    // (9..13), затем приложение (14..16). Проверено живым сервером .22 (RegisterTCP = 0x0B).
    static final int REGISTER_TCP = 9;
    static final int REGISTER_UDP = 10;
    static final int KEEP_ALIVE = 11;
    static final int DISCOVER_HOST = 12;
    static final int PING = 13;
    static final int SOME_REQUEST = 14;
    static final int SOME_RESPONSE = 15;
    static final int PAIRING_REQUEST = 16;

    private UgoosKryo() {
    }

    /** Результат разбора входящего объекта. */
    static final class Incoming {
        final int classId;
        final int value;   // zigzag-int поле (connectionID / responseType)
        final String text;

        Incoming(int classId, int value, String text) {
            this.classId = classId;
            this.value = value;
            this.text = text;
        }

        @Override
        public String toString() {
            return "Incoming{class=" + classId + ", value=" + value + ", text=" + text + "}";
        }
    }

    // ------------------------------------------------------------------ запись

    static byte[] empty(int classId) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        writeClassId(bytes, classId);
        return bytes.toByteArray();
    }

    static byte[] withText(int classId, String text) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        writeClassId(bytes, classId);
        writeString(bytes, text);
        return bytes.toByteArray();
    }

    static byte[] withInt(int classId, int value) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        writeClassId(bytes, classId);
        writeVarint(bytes, zigzag(value));
        return bytes.toByteArray();
    }

    private static void writeClassId(ByteArrayOutputStream out, int classId) {
        writeVarint(out, classId + 2);
    }

    /** Стандартный LEB128 (Kryo writeInt(value, true)). */
    static void writeVarint(ByteArrayOutputStream out, int value) {
        long v = value & 0xFFFFFFFFL;
        while ((v & ~0x7FL) != 0) {
            out.write((int) ((v & 0x7F) | 0x80));
            v >>>= 7;
        }
        out.write((int) v);
    }

    static int zigzag(int value) {
        return (value << 1) ^ (value >> 31);
    }

    static int unzigzag(int value) {
        return (value >>> 1) ^ -(value & 1);
    }

    /** Kryo 2.x Output.writeString. */
    static void writeString(ByteArrayOutputStream out, String text) {
        if (text == null) {
            out.write(0x80);
            return;
        }
        int length = text.length();
        if (length == 0) {
            out.write(0x81);
            return;
        }
        boolean ascii = length > 1 && length < 64;
        if (ascii) {
            for (int i = 0; i < length; i++) {
                if (text.charAt(i) > 127) {
                    ascii = false;
                    break;
                }
            }
        }
        if (ascii) {
            for (int i = 0; i < length; i++) {
                int c = text.charAt(i);
                if (i == length - 1) {
                    c |= 0x80;
                }
                out.write(c);
            }
            return;
        }
        // Kryo пишет длину в СИМВОЛАХ (UTF-16 code units), байты — стандартным UTF-8.
        byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
        writeUtf8Length(out, text.length() + 1);
        out.write(utf8, 0, utf8.length);
    }

    /** Kryo 2.x Output.writeUtf8Length: 6/13/20/27-битные группы с флагами 0x80/0x40. */
    static void writeUtf8Length(ByteArrayOutputStream out, int value) {
        if ((value >>> 6) == 0) {
            out.write(value | 0x80);
            return;
        }
        if ((value >>> 13) == 0) {
            out.write(value | 0x40 | 0x80);
            out.write(value >>> 6);
            return;
        }
        if ((value >>> 20) == 0) {
            out.write(value | 0x40 | 0x80);
            out.write((value >>> 6) | 0x80);
            out.write(value >>> 13);
            return;
        }
        out.write(value | 0x40 | 0x80);
        out.write((value >>> 6) | 0x80);
        out.write((value >>> 13) | 0x80);
        out.write(value >>> 20);
    }

    // ------------------------------------------------------------------ чтение

    /** Разбор потока объекта; поля, которых нет в кадре, остаются по умолчанию. */
    static Incoming read(byte[] payload) {
        Cursor in = new Cursor(payload);
        int classId = in.varint() - 2;
        int value = 0;
        String text = null;
        // Клиентский RegisterTCP/RegisterUDP идёт без полей; id приходит только от сервера.
        if (classId == REGISTER_TCP || classId == REGISTER_UDP) {
            if (in.hasRemaining()) {
                value = unzigzag(in.varint());
            }
        } else if (classId == SOME_RESPONSE) {
            if (in.hasRemaining()) {
                value = unzigzag(in.varint());
                text = in.hasRemaining() ? in.string() : null;
            }
        } else if (classId == SOME_REQUEST || classId == PAIRING_REQUEST) {
            text = in.hasRemaining() ? in.string() : null;
        }
        return new Incoming(classId, value, text);
    }

    private static final class Cursor {
        private final byte[] data;
        private int pos;

        Cursor(byte[] data) {
            this.data = data;
        }

        boolean hasRemaining() {
            return pos < data.length;
        }

        int varint() {
            int result = 0;
            int shift = 0;
            while (true) {
                int b = data[pos++] & 0xFF;
                result |= (b & 0x7F) << shift;
                if ((b & 0x80) == 0) {
                    return result;
                }
                shift += 7;
            }
        }

        /** Kryo 2.x Input.readString. */
        String string() {
            int first = data[pos++] & 0xFF;
            if ((first & 0x80) == 0) {
                // ASCII с терминатором в старшем бите последнего символа.
                StringBuilder sb = new StringBuilder();
                int b = first;
                while (true) {
                    if ((b & 0x80) != 0) {
                        sb.append((char) (b & 0x7F));
                        return sb.toString();
                    }
                    sb.append((char) b);
                    b = data[pos++] & 0xFF;
                }
            }
            int length = utf8Length(first);
            if (length == 0) {
                return null;
            }
            int chars = length - 1;
            StringBuilder sb = new StringBuilder(chars);
            while (sb.length() < chars) {
                int b0 = data[pos++] & 0xFF;
                if (b0 < 0x80) {
                    sb.append((char) b0);
                } else if ((b0 & 0xE0) == 0xC0) {
                    int b1 = data[pos++] & 0x3F;
                    sb.append((char) (((b0 & 0x1F) << 6) | b1));
                } else if ((b0 & 0xF0) == 0xE0) {
                    int b1 = data[pos++] & 0x3F;
                    int b2 = data[pos++] & 0x3F;
                    sb.append((char) (((b0 & 0x0F) << 12) | (b1 << 6) | b2));
                } else {
                    int b1 = data[pos++] & 0x3F;
                    int b2 = data[pos++] & 0x3F;
                    int b3 = data[pos++] & 0x3F;
                    int codePoint = ((b0 & 0x07) << 18) | (b1 << 12) | (b2 << 6) | b3;
                    sb.append(Character.highSurrogate(codePoint));
                    sb.append(Character.lowSurrogate(codePoint));
                }
            }
            return sb.toString();
        }

        private int utf8Length(int first) {
            int value = first & 63;
            if ((first & 64) == 0) {
                return value;
            }
            int b = data[pos++] & 0xFF;
            value |= (b & 0x7F) << 6;
            if ((b & 0x80) == 0) {
                return value;
            }
            b = data[pos++] & 0xFF;
            value |= (b & 0x7F) << 13;
            if ((b & 0x80) == 0) {
                return value;
            }
            b = data[pos++] & 0xFF;
            value |= (b & 0x7F) << 20;
            if ((b & 0x80) == 0) {
                return value;
            }
            b = data[pos++] & 0xFF;
            return value | ((b & 0x7F) << 27);
        }
    }

    /** Кадр Kryonet TCP: [длина: int32 BE][kryo-объект]. */
    static void writeFrame(DataOutputStream out, byte[] payload) throws Exception {
        out.writeInt(payload.length);
        out.write(payload);
        out.flush();
    }
}
