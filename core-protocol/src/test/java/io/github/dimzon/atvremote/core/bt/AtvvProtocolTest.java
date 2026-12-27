/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.bt;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** ATVV v0.4e команды и заголовки кадров. */
public class AtvvProtocolTest {

    @Test
    public void parsesHostCommands() {
        AtvvProtocol.HostCommand caps = AtvvProtocol.parseHostCommand(
                new byte[]{0x0A, 0x00, 0x04, 0x00, 0x03});
        assertEquals(AtvvProtocol.HostCommand.Type.GET_CAPS, caps.type);

        AtvvProtocol.HostCommand v04Open = AtvvProtocol.parseHostCommand(
                new byte[]{0x0C, 0x00, 0x01});
        assertEquals(AtvvProtocol.HostCommand.Type.MIC_OPEN, v04Open.type);
        assertEquals(1, v04Open.codec);

        AtvvProtocol.HostCommand v10Open = AtvvProtocol.parseHostCommand(
                new byte[]{0x0C, 0x00});
        assertEquals(AtvvProtocol.HostCommand.Type.MIC_OPEN, v10Open.type);
        assertEquals(0, v10Open.codec);

        AtvvProtocol.HostCommand v04Close = AtvvProtocol.parseHostCommand(new byte[]{0x0D});
        assertEquals(AtvvProtocol.HostCommand.Type.MIC_CLOSE, v04Close.type);
        assertEquals(0, v04Close.streamId);

        AtvvProtocol.HostCommand v10Close = AtvvProtocol.parseHostCommand(
                new byte[]{0x0D, 0x07});
        assertEquals(AtvvProtocol.HostCommand.Type.MIC_CLOSE, v10Close.type);
        assertEquals(7, v10Close.streamId);

        AtvvProtocol.HostCommand ext = AtvvProtocol.parseHostCommand(new byte[]{0x0E, 0x02});
        assertEquals(AtvvProtocol.HostCommand.Type.MIC_EXTEND, ext.type);
        assertEquals(2, ext.streamId);

        assertEquals(AtvvProtocol.HostCommand.Type.UNKNOWN,
                AtvvProtocol.parseHostCommand(new byte[]{0x55}).type);
        assertEquals(AtvvProtocol.HostCommand.Type.UNKNOWN,
                AtvvProtocol.parseHostCommand(new byte[0]).type);
        assertEquals(AtvvProtocol.HostCommand.Type.UNKNOWN,
                AtvvProtocol.parseHostCommand(null).type);
    }

    @Test
    public void capsResponseMatchesHostSpec04ParserExpectations() {
        // Разбор как в AtvRemoteService (Spec04): 0B, version 0.4, codecs 0001,
        // frameSize 0086, bytesPerCharacteristic 0086 (-> хост просит MTU 137).
        byte[] caps = AtvvProtocol.capsResponseV04();
        assertArrayEquals(new byte[]{
                0x0B, 0x00, 0x04, 0x00, 0x01, 0x00, (byte) 0x86, 0x00, (byte) 0x86
        }, caps);
        assertEquals(AtvvProtocol.FRAME_SIZE, 134);
        int frameSize = ((caps[5] & 0xFF) << 8) | (caps[6] & 0xFF);
        int bytesPerChar = ((caps[7] & 0xFF) << 8) | (caps[8] & 0xFF);
        assertEquals(134, frameSize);
        assertEquals(134, bytesPerChar);
    }

    @Test
    public void controlMessages() {
        assertArrayEquals(new byte[]{0x04, 0x00, 0x01, 0x00}, AtvvProtocol.audioStart(1, 0));
        assertArrayEquals(new byte[]{0x00, 0x00}, AtvvProtocol.audioStop(0));
        assertArrayEquals(new byte[]{0x00, 0x02}, AtvvProtocol.audioStop(2));
        assertArrayEquals(new byte[]{0x08}, AtvvProtocol.startSearch());
    }

    @Test
    public void uuidsAreGoogleAtvv() {
        assertEquals("AB5E0001-5A21-4F05-BC7D-AF01F617B664",
                AtvvProtocol.SERVICE_UUID.toString().toUpperCase());
        assertEquals("AB5E0002-5A21-4F05-BC7D-AF01F617B664",
                AtvvProtocol.CHAR_TX_UUID.toString().toUpperCase());
        assertEquals("AB5E0003-5A21-4F05-BC7D-AF01F617B664",
                AtvvProtocol.CHAR_AUDIO_UUID.toString().toUpperCase());
        assertEquals("AB5E0004-5A21-4F05-BC7D-AF01F617B664",
                AtvvProtocol.CHAR_CTL_UUID.toString().toUpperCase());
        assertTrue(AtvvProtocol.SAMPLE_RATE == 8000);
    }
}
