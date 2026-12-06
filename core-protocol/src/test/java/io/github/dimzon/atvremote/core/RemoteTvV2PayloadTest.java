/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Золотые protobuf-сообщения v2: IME batch edit и voice begin/payload/end. */
public class RemoteTvV2PayloadTest {
    @Test
    public void capabilityMaskRequestsImeAndVoice() {
        int mask = RemoteTvV2.capabilityMask();
        assertTrue((mask & 1) != 0);   // PING
        assertTrue((mask & 2) != 0);   // KEYBOARD
        assertTrue((mask & 4) != 0);   // IME
        assertTrue((mask & 8) != 0);   // VOICE
        assertTrue((mask & 16) != 0);  // PTT_ASSISTANT
        assertTrue((mask & 64) != 0);  // VOLUME
    }

    @Test
    public void imeBatchEncoding() {
        byte[] payload = RemoteTvV2.encodeImeBatch(7, 3, 1, 4, "abc");
        Proto.Reader message = new Proto.Reader(payload);
        assertEquals(21, message.nextField());
        Proto.Reader batch = message.readMessage();
        assertEquals(1, batch.nextField());
        assertEquals(7, batch.readVarint());
        assertEquals(2, batch.nextField());
        assertEquals(3, batch.readVarint());
        assertEquals(3, batch.nextField());
        Proto.Reader edit = batch.readMessage();
        assertEquals(1, edit.nextField());
        assertEquals(1, edit.readVarint()); // insert
        assertEquals(2, edit.nextField());
        Proto.Reader obj = edit.readMessage();
        assertEquals(1, obj.nextField());
        assertEquals(1, obj.readVarint()); // start
        assertEquals(2, obj.nextField());
        assertEquals(4, obj.readVarint()); // end
        assertEquals(3, obj.nextField());
        assertEquals("abc", obj.readText());
    }

    @Test
    public void voiceEncoding() {
        Proto.Reader beginMessage = new Proto.Reader(RemoteTvV2.encodeVoiceBegin(-5));
        assertEquals(30, beginMessage.nextField());
        Proto.Reader begin = beginMessage.readMessage();
        assertEquals(1, begin.nextField());
        assertEquals(-5, begin.readVarint());
        assertEquals(10, begin.nextField());
        assertEquals(8000, begin.readVarint());
        assertEquals(11, begin.nextField());
        assertEquals(16, begin.readVarint());
        assertEquals(12, begin.nextField());
        assertEquals(2, begin.readVarint());

        byte[] pcm = new byte[] {1, 2, 3, 4};
        Proto.Reader payloadMessage = new Proto.Reader(RemoteTvV2.encodeVoicePayload(pcm));
        assertEquals(31, payloadMessage.nextField());
        assertArrayEquals(pcm, payloadMessage.readBytes());

        Proto.Reader endMessage = new Proto.Reader(RemoteTvV2.encodeVoiceEnd(5));
        assertEquals(32, endMessage.nextField());
        Proto.Reader end = endMessage.readMessage();
        assertEquals(1, end.nextField());
        assertEquals(5, end.readVarint());
    }
}
