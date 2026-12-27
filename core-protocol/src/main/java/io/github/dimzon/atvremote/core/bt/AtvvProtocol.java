/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.bt;

import java.util.UUID;

/**
 * Google Voice over BLE (ATVV, v0.4e) — UUID, команды и кадры. Используется как телефоном
 * (BLE-периферия, эмуляция голосового пульта), так и в JVM-тестах.
 */
public final class AtvvProtocol {
    private AtvvProtocol() {
    }

    public static final UUID SERVICE_UUID =
            UUID.fromString("AB5E0001-5A21-4F05-BC7D-AF01F617B664");
    public static final UUID CHAR_TX_UUID =
            UUID.fromString("AB5E0002-5A21-4F05-BC7D-AF01F617B664");
    public static final UUID CHAR_AUDIO_UUID =
            UUID.fromString("AB5E0003-5A21-4F05-BC7D-AF01F617B664");
    public static final UUID CHAR_CTL_UUID =
            UUID.fromString("AB5E0004-5A21-4F05-BC7D-AF01F617B664");

    /** Команды хоста (TX → пульт). */
    public static final int OP_GET_CAPS = 0x0A;
    public static final int OP_MIC_OPEN = 0x0C;
    public static final int OP_MIC_CLOSE = 0x0D;
    public static final int OP_MIC_EXTEND = 0x0E;

    /** Команды пульта (CTL → хост). */
    public static final int OP_AUDIO_STOP = 0x00;
    public static final int OP_AUDIO_START = 0x04;
    public static final int OP_START_SEARCH = 0x08;
    public static final int OP_AUDIO_SYNC = 0x0A;
    public static final int OP_CAPS_RESP = 0x0B;
    public static final int OP_MIC_OPEN_ERROR = 0x0C;

    public static final int CODEC_ADPCM_8K = 0x01;
    public static final int SAMPLE_RATE = 8000;
    public static final int FRAME_SAMPLES = 256;          // 32 мс при 8 кГц
    public static final int FRAME_MS = FRAME_SAMPLES * 1000 / SAMPLE_RATE;
    public static final int FRAME_PCM_BYTES = FRAME_SAMPLES * 2;
    public static final int ADPCM_BYTES = FRAME_SAMPLES / 2;
    public static final int FRAME_SIZE = 6 + ADPCM_BYTES; // 134 байта (v0.4e)
    public static final int BYTES_PER_CHARACTERISTIC = FRAME_SIZE;

    /** Разобранная команда хоста с TX-характеристики. */
    public static final class HostCommand {
        public static final HostCommand UNKNOWN = new HostCommand(Type.UNKNOWN, 0, 0);
        public final Type type;
        public final int codec;
        public final int streamId;

        public HostCommand(Type type, int codec, int streamId) {
            this.type = type;
            this.codec = codec;
            this.streamId = streamId;
        }

        public enum Type {
            GET_CAPS, MIC_OPEN, MIC_CLOSE, MIC_EXTEND, UNKNOWN
        }

        @Override
        public String toString() {
            return "HostCommand{" + type + ", codec=" + codec + ", stream=" + streamId + '}';
        }
    }

    public static HostCommand parseHostCommand(byte[] data) {
        if (data == null || data.length == 0) {
            return HostCommand.UNKNOWN;
        }
        int op = data[0] & 0xFF;
        switch (op) {
            case OP_GET_CAPS:
                return new HostCommand(HostCommand.Type.GET_CAPS, 0, 0);
            case OP_MIC_OPEN: {
                // v0.4e: [0C 00 codec], v1.0: [0C 00]
                int codec = data.length >= 3 ? data[2] & 0xFF : 0;
                return new HostCommand(HostCommand.Type.MIC_OPEN, codec, 0);
            }
            case OP_MIC_CLOSE: {
                int stream = data.length >= 2 ? data[1] & 0xFF : 0;
                return new HostCommand(HostCommand.Type.MIC_CLOSE, 0, stream);
            }
            case OP_MIC_EXTEND: {
                int stream = data.length >= 2 ? data[1] & 0xFF : 0;
                return new HostCommand(HostCommand.Type.MIC_EXTEND, 0, stream);
            }
            default:
                return HostCommand.UNKNOWN;
        }
    }

    /**
     * CAPS_RESP v0.4e: 0B 00 04 00 01 00 86 00 86
     * (version 0.4, ADPCM 8кГц, frame=134, bytes per characteristic=134).
     */
    public static byte[] capsResponseV04() {
        return new byte[]{
                OP_CAPS_RESP, 0x00, 0x04,
                0x00, CODEC_ADPCM_8K,
                (byte) (FRAME_SIZE >>> 8), (byte) FRAME_SIZE,
                (byte) (BYTES_PER_CHARACTERISTIC >>> 8), (byte) BYTES_PER_CHARACTERISTIC
        };
    }

    /** AUDIO_START: reason=0 (MIC_OPEN), codec, streamId. */
    public static byte[] audioStart(int codec, int streamId) {
        if (codec != CODEC_ADPCM_8K) {
            throw new IllegalArgumentException("Unsupported ATVV codec");
        }
        return new byte[]{OP_AUDIO_START, 0x00, (byte) codec, (byte) streamId};
    }

    /** Отменить ожидающий MIC_OPEN. Код 0x0F80 не прерывает уже открытый поток на ТВ. */
    public static byte[] micOpenError() {
        return new byte[]{OP_MIC_OPEN_ERROR, 0x0F, (byte) 0x80};
    }

    /** AUDIO_STOP: reason (0 = MIC_CLOSE). */
    public static byte[] audioStop(int reason) {
        return new byte[]{OP_AUDIO_STOP, (byte) reason};
    }

    /** START_SEARCH (legacy / on-request assistant). */
    public static byte[] startSearch() {
        return new byte[]{OP_START_SEARCH};
    }
}
