/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.bt;

/**
 * IMA/DVI ADPCM энкодер (4 бита/сэмпл) для голоса ATVV v0.4e.
 * Кадр: [seq:2 BE][0][predictor:2 BE][stepIndex:1][128 байт ADPCM, старший nibble первым].
 * Состояние (predictor/stepIndex) в заголовке — состояние на начало кадра (как ждёт декодер).
 */
public final class ImaAdpcmEncoder {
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

    private int predictor;
    private int stepIndex;
    private int sequence;

    public void reset() {
        predictor = 0;
        stepIndex = 0;
        sequence = 0;
    }

    public int sequence() {
        return sequence;
    }

    public int predictor() {
        return predictor;
    }

    public int stepIndex() {
        return stepIndex;
    }

    /**
     * Кодирует {@link AtvvProtocol#FRAME_SAMPLES} сэмплов PCM16 little-endian в кадр ATVV
     * ({@link AtvvProtocol#FRAME_SIZE} байт).
     *
     * @param pcm  буфер PCM16 LE
     * @param offset смещение начала кадра в PCM
     */
    public byte[] encodeFrame(byte[] pcm, int offset) {
        if (pcm == null || offset < 0 || pcm.length - offset < AtvvProtocol.FRAME_PCM_BYTES) {
            throw new IllegalArgumentException("need " + AtvvProtocol.FRAME_PCM_BYTES + " pcm bytes");
        }
        byte[] frame = new byte[AtvvProtocol.FRAME_SIZE];
        int seq = sequence & 0xFFFF;
        frame[0] = (byte) (seq >>> 8);
        frame[1] = (byte) seq;
        frame[2] = 0;
        frame[3] = (byte) (predictor >> 8);
        frame[4] = (byte) predictor;
        frame[5] = (byte) stepIndex;

        int out = 6;
        for (int i = 0; i < AtvvProtocol.FRAME_SAMPLES; i += 2) {
            int hi = encodeSample(readPcm16(pcm, offset + i * 2));
            int lo = encodeSample(readPcm16(pcm, offset + (i + 1) * 2));
            frame[out++] = (byte) ((hi << 4) | lo);
        }
        sequence = (sequence + 1) & 0xFFFF;
        return frame;
    }

    private int encodeSample(int sample) {
        int step = STEP_TABLE[stepIndex];
        int diff = sample - predictor;
        int code = 0;
        if (diff < 0) {
            code = 8;
            diff = -diff;
        }
        int delta = step >> 3;
        if (diff >= step) {
            code |= 4;
            diff -= step;
            delta += step;
        }
        if (diff >= (step >> 1)) {
            code |= 2;
            diff -= step >> 1;
            delta += step >> 1;
        }
        if (diff >= (step >> 2)) {
            code |= 1;
            delta += step >> 2;
        }
        if ((code & 8) != 0) {
            predictor -= delta;
        } else {
            predictor += delta;
        }
        if (predictor > 32767) {
            predictor = 32767;
        } else if (predictor < -32768) {
            predictor = -32768;
        }
        stepIndex += INDEX_TABLE[code & 7];
        if (stepIndex < 0) {
            stepIndex = 0;
        } else if (stepIndex > 88) {
            stepIndex = 88;
        }
        return code;
    }

    private static int readPcm16(byte[] pcm, int pos) {
        return (short) ((pcm[pos] & 0xFF) | (pcm[pos + 1] << 8));
    }
}
