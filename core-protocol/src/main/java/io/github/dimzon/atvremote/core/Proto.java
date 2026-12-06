/*
 * ATV Remote — собственный пульт для ТВ-боксов Android TV.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;

/**
 * Минимальный protobuf-кодек для протокола v2: varint и length-delimited поля.
 * Никакой внешней protobuf-библиотеки — это единственные два wire type, которые нам нужны.
 */
public final class Proto {
    private Proto() {
    }

    public static final class Writer {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        private void tag(int field, int wireType) {
            rawVarint(((long) field << 3) | wireType);
        }

        private void rawVarint(long value) {
            long v = value;
            while ((v & ~0x7FL) != 0) {
                out.write((int) ((v & 0x7F) | 0x80));
                v >>>= 7;
            }
            out.write((int) v);
        }

        public Writer varint(int field, long value) {
            tag(field, 0);
            rawVarint(value);
            return this;
        }

        public Writer bytes(int field, byte[] data) {
            tag(field, 2);
            rawVarint(data.length);
            out.write(data, 0, data.length);
            return this;
        }

        public Writer text(int field, String value) {
            return bytes(field, value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }

        public Writer message(int field, Writer nested) {
            return bytes(field, nested.toByteArray());
        }

        public byte[] toByteArray() {
            return out.toByteArray();
        }
    }

    public static final class Reader {
        private final byte[] data;
        private int pos;
        private int lastWireType = -1;

        public Reader(byte[] data) {
            this.data = data;
        }

        public boolean hasNext() {
            return pos < data.length;
        }

        /** Wire type последнего прочитанного тега (для пропуска неизвестных полей). */
        public int wireType() {
            return lastWireType;
        }

        /** Пропустить значение неизвестного поля по его wire type. */
        public void skipValue() {
            if (lastWireType == 2) {
                readBytes();
            } else if (lastWireType == 0) {
                readVarint();
            } else {
                throw new IllegalArgumentException("cannot skip wire type: " + lastWireType);
            }
        }

        public int nextField() {
            long tag = readVarint();
            lastWireType = (int) (tag & 7);
            if (lastWireType != 0 && lastWireType != 2) {
                throw new IllegalArgumentException("unsupported protobuf wire type: " + lastWireType);
            }
            return (int) (tag >>> 3);
        }

        public long readVarint() {
            long result = 0;
            int shift = 0;
            while (true) {
                if (pos >= data.length || shift > 63) {
                    throw new IllegalArgumentException("truncated varint");
                }
                int b = data[pos++] & 0xFF;
                result |= (long) (b & 0x7F) << shift;
                if ((b & 0x80) == 0) {
                    return result;
                }
                shift += 7;
            }
        }

        public byte[] readBytes() {
            int length = (int) readVarint();
            if (length < 0 || pos + length > data.length) {
                throw new IllegalArgumentException("bad protobuf length: " + length);
            }
            byte[] value = Arrays.copyOfRange(data, pos, pos + length);
            pos += length;
            return value;
        }

        public String readText() {
            return new String(readBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }

        public Reader readMessage() {
            return new Reader(readBytes());
        }
    }
}
