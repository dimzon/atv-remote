/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import static org.junit.Assert.assertArrayEquals;

import org.junit.Test;

/**
 * Код на экране ТВ — 6 hex-символов [alpha[0]|nonce], буквы A–F легитимны:
 * nonce — это hex-декод последних 4 символов, а не «цифры PIN».
 */
public class RemoteTvV2AlphaTest {
    @Test
    public void hexLettersInCodeAreNonceNotNoise() {
        // 5C4A1C: 5C — байт alpha, nonce = 4A 1C (живой код с бокса 21)
        assertArrayEquals(new byte[] {(byte) 0x4A, (byte) 0x1C},
                RemoteTvV2.nonceFromCode("5C4A1C"));
        assertArrayEquals(new byte[] {(byte) 0x4A, (byte) 0x1C},
                RemoteTvV2.nonceFromCode("5c4a1c"));
        // разделители не мешают
        assertArrayEquals(new byte[] {(byte) 0x4A, (byte) 0x1C},
                RemoteTvV2.nonceFromCode("5C 4A 1C"));
    }

    @Test
    public void numericCodeStillDecodesAsHex() {
        // код 123456: nonce = 34 56 (последние 4 СИМВОЛА как hex), не «0541» и не «1234»
        assertArrayEquals(new byte[] {0x34, 0x56}, RemoteTvV2.nonceFromCode("123456"));
        // нулевой байт сохраняется как 0x05, а не выпадает
        assertArrayEquals(new byte[] {0x05, 0x41}, RemoteTvV2.nonceFromCode("AB0541"));
    }
}
