/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.bt;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Проверка структуры HID Report Map и констант отчётов. */
public class HidReportMapTest {

    @Test
    public void descriptorIsWellFormedForThreeCollections() {
        byte[] d = HidReportMap.DESCRIPTOR;
        int depth = 0;
        int collections = 0;
        int reportIds = 0;
        for (int i = 0; i < d.length; i++) {
            int b = d[i] & 0xFF;
            if (b == 0xA1) {
                depth++;
                collections++;
            } else if (b == 0xC0) {
                depth--;
            } else if (b == 0x85) {
                reportIds++;
                int id = d[i + 1] & 0xFF;
                assertTrue("report id must be 1..3, got " + id, id >= 1 && id <= 3);
            }
            assertTrue("collection depth went negative at byte " + i, depth >= 0);
        }
        assertEquals("collection depth must return to zero", 0, depth);
        assertEquals("4 collections: consumer + keyboard + mouse + mouse pointer", 4, collections);
        assertEquals("3 report IDs", 3, reportIds);
        assertTrue("descriptor looks too short", d.length > 100);
    }

    @Test
    public void reportIdsMatchDescriptorBytes() {
        assertEquals(1, HidReportMap.REPORT_ID_KEYBOARD);
        assertEquals(2, HidReportMap.REPORT_ID_CONSUMER);
        assertEquals(3, HidReportMap.REPORT_ID_MOUSE);

        byte[] d = HidReportMap.DESCRIPTOR;
        assertTrue("keyboard report id 1 in map", containsReportId(d, 1));
        assertTrue("consumer report id 2 in map", containsReportId(d, 2));
        assertTrue("mouse report id 3 in map", containsReportId(d, 3));

        // Первый collection — Consumer Control (Usage Page 0x0C, Usage 0x01).
        assertEquals(0x05, d[0] & 0xFF);
        assertEquals(0x0C, d[1] & 0xFF);
        assertEquals(0x09, d[2] & 0xFF);
        assertEquals(0x01, d[3] & 0xFF);
        // В конце — Input (Data,Variable,Relative) для X/Y/Wheel и два End Collection.
        assertEquals(0x81, d[d.length - 4] & 0xFF);
        assertEquals(0x06, d[d.length - 3] & 0xFF);
        assertEquals(0xC0, d[d.length - 2] & 0xFF);
        assertEquals(0xC0, d[d.length - 1] & 0xFF);
    }

    private static boolean containsReportId(byte[] data, int id) {
        for (int i = 0; i + 1 < data.length; i++) {
            if ((data[i] & 0xFF) == 0x85 && (data[i + 1] & 0xFF) == id) {
                return true;
            }
        }
        return false;
    }
}
