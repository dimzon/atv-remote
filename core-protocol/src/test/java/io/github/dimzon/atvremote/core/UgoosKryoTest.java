/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

/**
 * Голден-байты kryo-кодека Ugoos: формат выведен из декомпила kryo/kryonet 2.x
 * (docs/protocol-ugoos.md). Ошибка здесь = несовместимость с живым сервером.
 */
public class UgoosKryoTest {
    @Test
    public void requestAsciiStringUsesTerminatorBit() {
        // SomeRequest id 14 → varint(16)=0x10; последний символ строки с битом 0x80.
        assertArrayEquals(new byte[] {
                0x10,
                0x73, 0x65, 0x72, 0x76, 0x65, 0x72, 0x2D, 0x69,
                0x64, 0x65, 0x6E, 0x74, 0x69, 0x74, (byte) 0xF9},
                UgoosKryo.withText(UgoosKryo.SOME_REQUEST, "server-identity"));
    }

    @Test
    public void pairingRequestGolden() {
        assertArrayEquals(new byte[] {
                0x12,
                0x62, 0x65, 0x67, 0x69, 0x6E, 0x5F, 0x6D, 0x65,
                0x73, 0x73, 0x61, 0x67, 0x69, 0x6E, (byte) 0xE7},
                UgoosKryo.withText(UgoosKryo.PAIRING_REQUEST, "begin_messaging"));
    }

    @Test
    public void shortAsciiGolden() {
        // "OK" — 2 символа: 'O' + 'K'|0x80
        assertArrayEquals(new byte[] {0x10, 0x4F, (byte) 0xCB},
                UgoosKryo.withText(UgoosKryo.SOME_REQUEST, "OK"));
    }

    @Test
    public void oneCharStringGoesUtf8Path() {
        // length == 1 не попадает в ascii-быстрый путь: header = (len+1)|0x80
        assertArrayEquals(new byte[] {0x10, (byte) 0x82, 0x61},
                UgoosKryo.withText(UgoosKryo.SOME_REQUEST, "a"));
    }

    @Test
    public void registerUdpZigzag() {
        // RegisterUDP id 10 → varint(12)=0x0C; connectionID 7 → zigzag 14 = 0x0E
        assertArrayEquals(new byte[] {0x0C, 0x0E},
                UgoosKryo.withInt(UgoosKryo.REGISTER_UDP, 7));
    }

    @Test
    public void registerTcpMultiByteVarint() {
        // RegisterTCP id 9 → varint(11)=0x0B; connectionID 300 → zigzag 600 = varint 0xD8 0x04
        assertArrayEquals(new byte[] {0x0B, (byte) 0xD8, 0x04},
                UgoosKryo.withInt(UgoosKryo.REGISTER_TCP, 300));
    }

    @Test
    public void readsServerSomeResponseGolden() {
        // сервер: SomeResponse{responseType=4, text="OK"}: class 6 → 8; zigzag(4)=8; строка.
        UgoosKryo.Incoming in = UgoosKryo.read(new byte[] {
                0x11, 0x08, 0x4F, (byte) 0xCB});
        assertEquals(UgoosKryo.SOME_RESPONSE, in.classId);
        assertEquals(4, in.value);
        assertEquals("OK", in.text);
    }

    @Test
    public void longHexStringRoundtrip() {
        // 344-символьная hex-строка (RSA-блок): двухбайтовый заголовок длины.
        StringBuilder hex = new StringBuilder();
        for (int i = 0; i < 344; i++) {
            hex.append("0123456789abcdef".charAt(i % 16));
        }
        byte[] encoded = UgoosKryo.withText(UgoosKryo.PAIRING_REQUEST, hex.toString());
        assertEquals(0x12, encoded[0] & 0xFF);
        UgoosKryo.Incoming in = UgoosKryo.read(encoded);
        assertEquals(hex.toString(), in.text);
    }

    @Test
    public void nullAndEmptyStrings() {
        UgoosKryo.Incoming empty = UgoosKryo.read(new byte[] {0x10, (byte) 0x81});
        assertEquals("", empty.text);
        UgoosKryo.Incoming absent = UgoosKryo.read(new byte[] {0x10, (byte) 0x80});
        assertNull(absent.text);
    }

    @Test
    public void utf8StringRoundtrip() {
        String text = "Привет, ТВ!";
        assertEquals(text, UgoosKryo.read(
                UgoosKryo.withText(UgoosKryo.SOME_REQUEST, text)).text);
        // эмодзи (суррогатная пара) считается как два Java-символа
        String emoji = "TV \uD83D\uDCFA";
        assertEquals(emoji, UgoosKryo.read(
                UgoosKryo.withText(UgoosKryo.SOME_REQUEST, emoji)).text);
    }
}
