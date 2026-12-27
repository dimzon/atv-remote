/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.bt;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** Кодирование репортов и неизменяемость binding-ов. */
public class HidEncoderTest {

    @Test
    public void keyboardReportIsModifierPlusUsage() {
        assertArrayEquals(new byte[]{0x02, 0x04}, HidEncoder.keyboard(0x02, 0x04));
        assertArrayEquals(new byte[]{0x00, 0x28}, HidEncoder.keyboard(0x28));
        assertArrayEquals(new byte[]{0x00, 0x00}, HidEncoder.KEYBOARD_NONE);
    }

    @Test
    public void consumerReportIsLittleEndian16() {
        assertArrayEquals(new byte[]{0x23, 0x02}, HidEncoder.consumer(0x0223));
        assertArrayEquals(new byte[]{(byte) 0xE9, 0x00}, HidEncoder.consumer(0x00E9));
        assertArrayEquals(new byte[]{(byte) 0xCF, 0x00}, HidEncoder.consumer(0x00CF));
        assertArrayEquals(new byte[]{0x00, 0x00}, HidEncoder.CONSUMER_NONE);
    }

    @Test
    public void mouseReportClampsAxesAndMasksButtons() {
        assertArrayEquals(new byte[]{0x01, 0x7F, (byte) 0x81, 0x00},
                HidEncoder.mouse(0x01, 500, -500, 0));
        assertArrayEquals(new byte[]{0x07, 0x00, 0x00, 0x00},
                HidEncoder.mouse(0xFF, 0, 0, 0));
        assertArrayEquals(HidEncoder.MOUSE_NONE, HidEncoder.mouse(0, 0, 0, 0));
    }

    @Test
    public void clampAxisBounds() {
        assertEquals(127, HidEncoder.clampAxis(128));
        assertEquals(-127, HidEncoder.clampAxis(-128));
        assertEquals(42, HidEncoder.clampAxis(42));
    }

    @Test
    public void bindingsUseCorrectReportIdsAndCopies() {
        HidBinding kb = HidBinding.keyboard(HidUsages.MOD_LEFT_SHIFT, HidUsages.KEY_1);
        assertEquals(HidReportMap.REPORT_ID_KEYBOARD, kb.reportId());
        assertArrayEquals(new byte[]{0x02, 0x1E}, kb.down());
        assertArrayEquals(new byte[]{0x00, 0x00}, kb.up());

        HidBinding cons = HidBinding.consumer(HidUsages.CONSUMER_VOLUME_UP);
        assertEquals(HidReportMap.REPORT_ID_CONSUMER, cons.reportId());
        assertArrayEquals(new byte[]{(byte) 0xE9, 0x00}, cons.down());
        assertArrayEquals(new byte[]{0x00, 0x00}, cons.up());

        byte[] first = kb.down();
        first[0] = 0x7F;
        assertArrayEquals("down() must return a fresh copy", new byte[]{0x02, 0x1E}, kb.down());
    }
}
