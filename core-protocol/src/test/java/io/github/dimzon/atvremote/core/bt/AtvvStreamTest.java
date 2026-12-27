/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.bt;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class AtvvStreamTest {
    private final List<byte[]> ctl = new ArrayList<>();
    private final List<byte[]> frames = new ArrayList<>();
    private int launches;
    private final AtvvStream stream = new AtvvStream(ctl::add, frames::add, () -> launches++);

    @Test public void timeoutClearsPendingEvenWithoutAudioAndLateOpenDoesNotRecord() {
        assertTrue(stream.request());
        stream.finish();
        stream.finish();
        assertEquals(2, ctl.size());
        assertArrayEquals(new byte[]{12, 15, (byte) 128}, ctl.get(1));
        assertFalse(stream.open(1));
        assertTrue(frames.isEmpty());
        assertTrue(stream.request());
        assertTrue(stream.open(1));
        assertFalse(stream.open(1));
        assertEquals(12, frames.size());
        stream.hostClosed();
        assertArrayEquals(new byte[]{0, 0}, ctl.get(ctl.size() - 1));
    }

    @Test public void smallMtuDoesNotMultiplyPlaybackTimeAndTailPrecedesStop() {
        stream.request();
        stream.open(1);
        stream.write(new byte[1600]); // 100 ms = 3 frames and 64 PCM bytes
        stream.finish();
        assertEquals(16, frames.size());
        long clock = 1000;
        for (int i = 0; i < frames.size(); i++) {
            byte[] frame = frames.get(i);
            assertEquals(i, frame[1]);
            for (int offset = 0; offset < frame.length; offset += 20) stream.audioSent(clock++);
        }
        assertEquals(1517 - clock, stream.drained(clock));
        assertTrue(stream.request());
        assertEquals(1, launches);
        assertEquals(2, ctl.size());
        assertEquals(0, stream.drained(1517));
        assertArrayEquals(new byte[]{0, (byte) 128}, ctl.get(2));
        assertEquals(2, launches);
        assertArrayEquals(new byte[]{8}, ctl.get(3));
        assertTrue(stream.open(1));
        assertEquals(0, frames.get(16)[1]);
    }

    @Test public void disconnectOrHostCloseCancelsDelayedStop() {
        stream.request();
        stream.open(1);
        stream.audioSent(0);
        stream.finish();
        assertTrue(stream.drained(200) > 0);
        stream.hostClosed();
        assertTrue(stream.request());
        stream.drained(500);
        assertTrue(stream.pending());
        stream.reset();
        stream.finish();
        assertEquals(4, ctl.size());
    }

    @Test public void cancelledQueuedPressDoesNotStartAssistantAfterStop() {
        stream.request();
        stream.open(1);
        stream.audioSent(1000);
        stream.finish();
        stream.request();
        stream.finish();
        stream.drained(1600);
        assertEquals(1, launches);
        assertFalse(stream.pending());
        assertArrayEquals(new byte[]{0, (byte) 128}, ctl.get(2));
    }
}
