/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.bt;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** IMA ADPCM: кадры ATVV (134 байта), заголовок и качество декодирования. */
public class ImaAdpcmEncoderTest {
    private static final int[] INDEX_TABLE = {-1, -1, -1, -1, 2, 4, 6, 8};
    private static final int[] STEP_TABLE = {
            7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37,
            41, 45, 50, 55, 60, 66, 73, 80, 88, 97, 107, 118, 130, 143, 157, 173,
            190, 209, 230, 253, 279, 307, 337, 371, 408, 449, 494, 544, 598, 658,
            724, 796, 876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066,
            2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358, 5894,
            6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899, 15289,
            16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767
    };

    private static byte[] pcmSine(int samples, int offset, double freq) {
        byte[] pcm = new byte[samples * 2];
        for (int i = 0; i < samples; i++) {
            int s = (int) Math.round(12000.0 * Math.sin(
                    2.0 * Math.PI * freq * (i + offset) / 8000.0));
            pcm[i * 2] = (byte) s;
            pcm[i * 2 + 1] = (byte) (s >> 8);
        }
        return pcm;
    }

    @Test
    public void frameHeaderAndSequence() {
        ImaAdpcmEncoder enc = new ImaAdpcmEncoder();
        byte[] pcm = new byte[AtvvProtocol.FRAME_PCM_BYTES];
        byte[] f0 = enc.encodeFrame(pcm, 0);
        assertEquals(AtvvProtocol.FRAME_SIZE, f0.length);
        // seq=0, pad=0, predictor=0 (BE), stepIndex=0
        assertArrayEquals(new byte[]{0, 0, 0, 0, 0, 0}, java.util.Arrays.copyOf(f0, 6));
        byte[] f1 = enc.encodeFrame(new byte[AtvvProtocol.FRAME_PCM_BYTES], 0);
        assertEquals(1, ((f1[0] & 0xFF) << 8) | (f1[1] & 0xFF));
        assertEquals(0, f1[2]);
        assertEquals(2, enc.sequence());
    }

    @Test
    public void decodeFrameRoundTripProducesClosePcm() {
        ImaAdpcmEncoder enc = new ImaAdpcmEncoder();
        byte[] pcm = pcmSine(AtvvProtocol.FRAME_SAMPLES, 0, 440.0);
        byte[] frame = enc.encodeFrame(pcm, 0);
        short[] decoded = decode(frame);
        assertEquals(AtvvProtocol.FRAME_SAMPLES, decoded.length);

        // Сравниваем без первых сэмплов (разгон предсказателя) — ошибка должна быть небольшой.
        long signal = 0;
        long error = 0;
        for (int i = 16; i < AtvvProtocol.FRAME_SAMPLES; i++) {
            int want = (short) ((pcm[i * 2] & 0xFF) | (pcm[i * 2 + 1] << 8));
            int d = decoded[i] - want;
            error += (long) d * d;
            signal += (long) want * want;
        }
        double snrDb = 10.0 * Math.log10((double) signal / Math.max(1, error));
        assertTrue("SNR too low: " + snrDb, snrDb > 15.0);
    }

    @Test
    public void sequentialFramesDecodeWithHeaderState() {
        ImaAdpcmEncoder enc = new ImaAdpcmEncoder();
        byte[] pcm = pcmSine(AtvvProtocol.FRAME_SAMPLES * 2, 0, 300.0);
        byte[] f0 = enc.encodeFrame(pcm, 0);
        byte[] f1 = enc.encodeFrame(pcm, AtvvProtocol.FRAME_PCM_BYTES);
        short[] d0 = decode(f0);
        short[] d1 = decode(f1);
        // Второй кадр должен быть декодирован с состояния из своего заголовка.
        int base = AtvvProtocol.FRAME_PCM_BYTES;
        int want = (short) ((pcm[base + 40 * 2] & 0xFF) | (pcm[base + 40 * 2 + 1] << 8));
        int diff = Math.abs(d1[40] - want);
        assertTrue("second frame diff=" + diff, diff < 2500);
        assertEquals(2, enc.sequence());
        assertEquals(AtvvProtocol.FRAME_SAMPLES, d0.length);
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsShortPcm() {
        new ImaAdpcmEncoder().encodeFrame(new byte[100], 0);
    }

    /** Независимый декодер по алгоритму хоста (AtvRemoteService Spec04/AdpcmDecoder). */
    private static short[] decode(byte[] frame) {
        int predictor = (short) (((frame[3] & 0xFF) << 8) | (frame[4] & 0xFF));
        int index = frame[5] & 0xFF;
        short[] out = new short[AtvvProtocol.FRAME_SAMPLES];
        int pos = 0;
        for (int i = 6; i < frame.length; i++) {
            int b = frame[i] & 0xFF;
            int[] state = decodeNibble(b >> 4, predictor, index);
            predictor = state[0];
            index = state[1];
            out[pos++] = (short) predictor;
            state = decodeNibble(b & 0x0F, predictor, index);
            predictor = state[0];
            index = state[1];
            out[pos++] = (short) predictor;
        }
        return out;
    }

    private static int[] decodeNibble(int code, int predictor, int index) {
        int step = STEP_TABLE[index];
        int diff = step >> 3;
        if ((code & 1) != 0) {
            diff += step >> 2;
        }
        if ((code & 2) != 0) {
            diff += step >> 1;
        }
        if ((code & 4) != 0) {
            diff += step;
        }
        if ((code & 8) != 0) {
            predictor -= diff;
            if (predictor < -32768) {
                predictor = -32768;
            }
        } else {
            predictor += diff;
            if (predictor > 32767) {
                predictor = 32767;
            }
        }
        index += INDEX_TABLE[code & 7];
        if (index < 0) {
            index = 0;
        } else if (index > 88) {
            index = 88;
        }
        return new int[]{predictor, index};
    }
}
