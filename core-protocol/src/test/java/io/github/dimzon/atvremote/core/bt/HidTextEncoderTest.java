/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.bt;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.List;
import org.junit.Test;

/** Текст → HID-нажатия: ASCII/US-раскладка, модификаторы, пропуск непечатного. */
public class HidTextEncoderTest {

    private static byte[] down(HidBinding b) {
        return b.down();
    }

    @Test
    public void lettersAndCase() {
        assertArrayEquals(new byte[]{0x00, HidUsages.KEY_A}, down(HidTextEncoder.forChar('a')));
        assertArrayEquals(new byte[]{0x00, HidUsages.KEY_Z}, down(HidTextEncoder.forChar('z')));
        assertArrayEquals(new byte[]{0x02, HidUsages.KEY_A}, down(HidTextEncoder.forChar('A')));
        assertArrayEquals(new byte[]{0x00, HidUsages.KEY_0}, down(HidTextEncoder.forChar('0')));
        assertArrayEquals(new byte[]{0x00, HidUsages.KEY_9}, down(HidTextEncoder.forChar('9')));
    }

    @Test
    public void punctuationAndShiftedSymbols() {
        assertArrayEquals(new byte[]{0x00, HidUsages.KEY_SPACE}, down(HidTextEncoder.forChar(' ')));
        assertArrayEquals(new byte[]{0x00, HidUsages.KEY_MINUS}, down(HidTextEncoder.forChar('-')));
        assertArrayEquals(new byte[]{0x02, HidUsages.KEY_MINUS}, down(HidTextEncoder.forChar('_')));
        assertArrayEquals(new byte[]{0x02, HidUsages.KEY_1}, down(HidTextEncoder.forChar('!')));
        assertArrayEquals(new byte[]{0x02, HidUsages.KEY_0}, down(HidTextEncoder.forChar(')')));
        assertArrayEquals(new byte[]{0x00, HidUsages.KEY_SLASH}, down(HidTextEncoder.forChar('/')));
        assertArrayEquals(new byte[]{0x02, HidUsages.KEY_SLASH}, down(HidTextEncoder.forChar('?')));
        assertArrayEquals(new byte[]{0x02, HidUsages.KEY_APOSTROPHE}, down(HidTextEncoder.forChar('"')));
        assertArrayEquals(new byte[]{0x00, HidUsages.KEY_GRAVE}, down(HidTextEncoder.forChar('`')));
        assertArrayEquals(new byte[]{0x02, HidUsages.KEY_EQUAL}, down(HidTextEncoder.forChar('+')));
    }

    @Test
    public void controlsAndCrlf() {
        assertArrayEquals(new byte[]{0x00, HidUsages.KEY_ENTER}, down(HidTextEncoder.forChar('\n')));
        assertArrayEquals(new byte[]{0x00, HidUsages.KEY_BACKSPACE}, down(HidTextEncoder.forChar('\b')));
        assertArrayEquals(new byte[]{0x00, HidUsages.KEY_TAB}, down(HidTextEncoder.forChar('\t')));

        List<HidBinding> crlf = HidTextEncoder.encode("a\r\nb");
        assertEquals(3, crlf.size());
        assertArrayEquals(new byte[]{0x00, HidUsages.KEY_A}, crlf.get(0).down());
        assertArrayEquals(new byte[]{0x00, HidUsages.KEY_ENTER}, crlf.get(1).down());
        assertArrayEquals(new byte[]{0x00, HidUsages.KEY_B}, crlf.get(2).down());
    }

    @Test
    public void unsupportedCharsAreSkipped() {
        assertNull(HidTextEncoder.forChar('Ж'));
        assertNull(HidTextEncoder.forChar('\u0001'));
        List<HidBinding> encoded = HidTextEncoder.encode("okЖ!");
        assertEquals(3, encoded.size());
        assertArrayEquals(new byte[]{0x00, HidUsages.KEY_O}, encoded.get(0).down());
        assertArrayEquals(new byte[]{0x00, HidUsages.KEY_K}, encoded.get(1).down());
        assertArrayEquals(new byte[]{0x02, HidUsages.KEY_1}, encoded.get(2).down());
    }

    @Test
    public void nullAndEmpty() {
        assertEquals(0, HidTextEncoder.encode(null).size());
        assertEquals(0, HidTextEncoder.encode("").size());
    }

    @Test
    public void everyPrintableAsciiCharIsEncoded() {
        for (char c = 0x20; c <= 0x7E; c++) {
            HidBinding b = HidTextEncoder.forChar(c);
            org.junit.Assert.assertNotNull("char '" + c + "' must be mapped", b);
            assertEquals(HidReportMap.REPORT_ID_KEYBOARD, b.reportId());
            assertEquals(2, b.down().length);
        }
    }
}
