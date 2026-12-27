/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.bt;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

/** Относительная мышь: дробные сдвиги, разбиение ±127, клики, ошибки отправки. */
public class HidMouseTest {

    private static final class RecordingSink implements HidMouse.Sink {
        final List<byte[]> reports = new ArrayList<>();
        boolean result = true;

        @Override
        public boolean send(int reportId, byte[] data) {
            assertEquals(HidReportMap.REPORT_ID_MOUSE, reportId);
            if (!result) {
                return false;
            }
            reports.add(data.clone());
            return true;
        }
    }

    @Test
    public void fractionalMovementAccumulates() {
        RecordingSink sink = new RecordingSink();
        HidMouse mouse = new HidMouse(sink);

        assertTrue(mouse.move(0.4f, -0.4f));
        assertEquals(0, sink.reports.size());
        assertTrue(mouse.move(0.3f, -0.3f)); // 0.7 -> 1, -0.7 -> -1
        assertEquals(1, sink.reports.size());
        assertArrayEquals(new byte[]{0x00, 0x01, (byte) 0xFF, 0x00}, sink.reports.get(0));

        // Остаток -0.3/+0.3 сохранён: ещё +0.9/-0.9 даст 0.6/-0.6 -> 1/-1.
        assertTrue(mouse.move(0.9f, -0.9f));
        assertEquals(2, sink.reports.size());
        assertArrayEquals(new byte[]{0x00, 0x01, (byte) 0xFF, 0x00}, sink.reports.get(1));
    }

    @Test
    public void largeMoveIsSplitIntoChunks() {
        RecordingSink sink = new RecordingSink();
        HidMouse mouse = new HidMouse(sink);

        assertTrue(mouse.move(300f, -200f));
        assertEquals(3, sink.reports.size());
        assertArrayEquals(new byte[]{0x00, 127, -127, 0x00}, sink.reports.get(0));
        assertArrayEquals(new byte[]{0x00, 127, -73, 0x00}, sink.reports.get(1));
        assertArrayEquals(new byte[]{0x00, 46, 0, 0x00}, sink.reports.get(2));
    }

    @Test
    public void failedSendResetsPending() {
        RecordingSink sink = new RecordingSink();
        HidMouse mouse = new HidMouse(sink);
        sink.result = false;

        assertFalse(mouse.move(10f, 10f));
        assertEquals(0, sink.reports.size());
        sink.result = true;
        assertTrue(mouse.move(1f, 0f));
        assertArrayEquals(new byte[]{0x00, 1, 0, 0}, sink.reports.get(0));
    }

    @Test
    public void wheelSplitsAndKeepsSign() {
        RecordingSink sink = new RecordingSink();
        HidMouse mouse = new HidMouse(sink);

        assertTrue(mouse.wheel(130));
        assertEquals(2, sink.reports.size());
        assertArrayEquals(new byte[]{0x00, 0, 0, 127}, sink.reports.get(0));
        assertArrayEquals(new byte[]{0x00, 0, 0, 3}, sink.reports.get(1));

        sink.reports.clear();
        assertTrue(mouse.wheel(-2));
        assertArrayEquals(new byte[]{0x00, 0, 0, -2}, sink.reports.get(0));
    }

    @Test
    public void clickSendsPressThenRelease() {
        RecordingSink sink = new RecordingSink();
        HidMouse mouse = new HidMouse(sink);
        assertEquals(0, mouse.buttons());

        assertTrue(mouse.clickLeft());
        assertEquals(2, sink.reports.size());
        assertArrayEquals(new byte[]{0x01, 0, 0, 0}, sink.reports.get(0));
        assertArrayEquals(new byte[]{0x00, 0, 0, 0}, sink.reports.get(1));
        assertEquals(0, mouse.buttons());

        // Если пресс не ушёл — отпускание не шлём.
        sink.reports.clear();
        sink.result = false;
        assertFalse(mouse.clickLeft());
        assertEquals(0, sink.reports.size());
    }

    @Test
    public void zeroMoveSendsNothing() {
        RecordingSink sink = new RecordingSink();
        HidMouse mouse = new HidMouse(sink);
        assertTrue(mouse.move(0f, 0f));
        assertTrue(mouse.wheel(0));
        assertEquals(0, sink.reports.size());
    }
}
