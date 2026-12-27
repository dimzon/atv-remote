/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.bt;

import java.util.Arrays;
import java.util.function.Consumer;

/** Один поток ATVV 0.4e. Вызывать последовательно, до разбиения кадров по ATT MTU. */
public final class AtvvStream {
    private static final int LEAD_FRAMES = 12;
    private enum Phase { IDLE, REQUESTED, STREAMING, DRAINING }

    private final ImaAdpcmEncoder encoder = new ImaAdpcmEncoder();
    private final byte[] pcm = new byte[AtvvProtocol.FRAME_PCM_BYTES];
    private final Consumer<byte[]> control;
    private final Runnable launchAssistant;
    private final Consumer<byte[]> audio;
    private Phase phase = Phase.IDLE;
    private int filled;
    private long startedAt = -1;
    private int frames;
    private boolean nextRequested;

    public AtvvStream(Consumer<byte[]> control, Consumer<byte[]> audio, Runnable launchAssistant) {
        this.control = control;
        this.audio = audio;
        this.launchAssistant = launchAssistant;
    }

    public boolean request() {
        if (phase == Phase.DRAINING) {
            // Не позволяем новому START_SEARCH обогнать хвост и STOP предыдущей фразы.
            nextRequested = true;
            return true;
        }
        if (phase != Phase.IDLE) return false;
        phase = Phase.REQUESTED;
        control.accept(AtvvProtocol.startSearch());
        launchAssistant.run();
        return true;
    }

    public boolean open(int codec) {
        if (phase == Phase.STREAMING) return false;
        if (phase != Phase.REQUESTED || (codec != 0 && codec != AtvvProtocol.CODEC_ADPCM_8K)) {
            control.accept(AtvvProtocol.micOpenError());
            if (phase == Phase.REQUESTED) reset();
            return false;
        }
        phase = Phase.STREAMING;
        encoder.reset();
        control.accept(AtvvProtocol.audioStart(AtvvProtocol.CODEC_ADPCM_8K, 0));
        // Заполняем буфер ТВ на время открытия AudioRecord и первых 100 мс PCM.
        Arrays.fill(pcm, (byte) 0);
        for (int i = 0; i < LEAD_FRAMES; i++) emit();
        return true;
    }

    public void write(byte[] chunk) {
        if (phase != Phase.STREAMING) return;
        for (int src = 0; src < chunk.length;) {
            int count = Math.min(pcm.length - filled, chunk.length - src);
            System.arraycopy(chunk, src, pcm, filled, count);
            src += count;
            filled += count;
            if (filled == pcm.length) emit();
        }
    }

    private void emit() {
        filled = 0;
        frames++;
        audio.accept(encoder.encodeFrame(pcm, 0));
    }

    public void audioSent(long now) {
        if (startedAt < 0) startedAt = now;
    }

    public void finish() {
        nextRequested = false;
        if (phase == Phase.REQUESTED) {
            control.accept(AtvvProtocol.micOpenError());
            reset();
        } else if (phase == Phase.STREAMING) {
            phase = Phase.DRAINING;
            if (filled > 0) {
                Arrays.fill(pcm, filled, pcm.length, (byte) 0);
                emit();
            }
        }
    }

    /** После опустошения очереди GATT: задержка до STOP или 0, если ждать больше нечего. */
    public long drained(long now) {
        if (phase != Phase.DRAINING) return 0;
        // Старт воспроизведения ~25 мс, доставка STOP ~20 мс. Считаем кадры, не фрагменты.
        long remaining = startedAt + 25L + (long) frames * AtvvProtocol.FRAME_MS - 20L - now;
        if (startedAt >= 0 && remaining > 0) return remaining;
        stop(0x80);
        return 0;
    }

    private void stop(int reason) {
        boolean again = nextRequested;
        reset();
        control.accept(AtvvProtocol.audioStop(reason));
        if (again) request();
    }

    /** MIC_CLOSE во время ожидания тоже должен очистить pending session у хоста. */
    public void hostClosed() {
        if (phase == Phase.REQUESTED) {
            control.accept(AtvvProtocol.micOpenError());
            reset();
        } else if (phase != Phase.IDLE) {
            stop(0);
        }
    }

    public boolean pending() { return phase == Phase.REQUESTED; }
    public boolean queued() { return nextRequested; }
    public boolean active() { return phase == Phase.STREAMING; }
    public boolean draining() { return phase == Phase.DRAINING; }

    public void reset() {
        phase = Phase.IDLE;
        nextRequested = false;
        startedAt = -1;
        frames = filled = 0;
    }
}
