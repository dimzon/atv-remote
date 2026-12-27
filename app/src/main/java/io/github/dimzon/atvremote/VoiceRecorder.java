/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.annotation.SuppressLint;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Process;
import android.os.SystemClock;
import io.github.dimzon.atvremote.core.ProtocolLog;
import io.github.dimzon.atvremote.core.RemoteTV;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Микрофон телефона в формате, который просит ТВ ({@link RemoteTV#voiceFormat()}; для старого
 * протокола — 8000 Гц, моно, PCM16, как VoiceInput оригинального пульта). Открывает и читает
 * AudioRecord на своём потоке и отдаёт звук кусками по 100 мс прямо с него: до ТВ звук идёт
 * без главного потока и не задерживается перерисовками. Методы — на главном потоке, колбэки —
 * на потоке записи (методы RemoteTV можно вызывать с любого потока).
 */
final class VoiceRecorder {
    interface Listener {
        /** Очередные 100 мс звука и его громкость 0..1. */
        void onPacket(byte[] pcm, float level);

        /** Запись оборвалась сама: микрофон выдал ошибку. */
        void onRecordStop();

        /** Микрофон не удалось открыть. */
        void onRecordFailed();
    }

    private static final int CHUNK_MS = 100;
    /** Раз в секунду пишем в лог протокола, с какой скоростью микрофон отдаёт звук. */
    private static final int REPORT_MS = 1000;

    /** Одна открытая запись; потоку прошлой записи не даёт трогать текущую. */
    private static final class Run {
        final int sampleRate;
        final int channelConfig;
        final int chunkBytes;
        final AtomicBoolean stopped = new AtomicBoolean();
        /** Ставится потоком записи, когда микрофон открыт: его закрывает stop(). */
        volatile AudioRecord mic;

        Run(RemoteTV.VoiceFormat format, int channelConfig) {
            this.sampleRate = format.sampleRate;
            this.channelConfig = channelConfig;
            this.chunkBytes = format.bytesPer(CHUNK_MS);
        }
    }

    private final ProtocolLog log;
    private final Listener listener;
    /** Текущая запись или null; закрывшаяся по ошибке снимает себя сама. */
    private final AtomicReference<Run> running = new AtomicReference<>();

    VoiceRecorder(ProtocolLog log, Listener listener) {
        this.log = log;
        this.listener = listener;
    }

    /** @return false — формат не поддерживается или запись уже идёт. Разрешение RECORD_AUDIO проверяет вызывающий. */
    boolean start(RemoteTV.VoiceFormat format) {
        if (format.bitsPerSample != 16) {
            return false;
        }
        int channelConfig = format.channels == 1 ? AudioFormat.CHANNEL_IN_MONO
                : format.channels == 2 ? AudioFormat.CHANNEL_IN_STEREO : 0;
        if (channelConfig == 0) {
            return false;
        }
        Run started = new Run(format, channelConfig);
        if (!running.compareAndSet(null, started)) {
            return false; // уже пишем
        }
        new Thread(() -> pump(started), "atv-voice").start();
        return true;
    }

    void stop() {
        Run current = running.getAndSet(null);
        if (current == null) {
            return;
        }
        current.stopped.set(true);
        AudioRecord mic = current.mic;
        if (mic != null) {
            try {
                mic.stop(); // будит поток из read()
            } catch (IllegalStateException ignored) {
                // поток уже успел закрыть микрофон
            }
        }
    }

    private void pump(Run current) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        AudioRecord mic = open(current);
        if (mic == null) {
            finished(current, true);
            return;
        }
        current.mic = mic;
        try {
            if (!current.stopped.get()) { // запись не успели отменить, пока открывался микрофон
                mic.startRecording();
                read(current, mic);
            }
        } catch (IllegalStateException e) {
            // микрофон закрылся или так и не открылся
        } finally {
            try {
                mic.stop();
            } catch (IllegalStateException ignored) {
                // уже остановлен
            }
            mic.release();
            finished(current, false);
        }
    }

    @SuppressLint("MissingPermission")
    private static AudioRecord open(Run run) {
        int min = AudioRecord.getMinBufferSize(run.sampleRate, run.channelConfig,
                AudioFormat.ENCODING_PCM_16BIT);
        if (min <= 0) {
            return null;
        }
        // Микрофон после быстрого стоп→старт может быть ещё не освобождён предыдущим
        // потоком: без ретраев AudioRecord выходит UNINITIALIZED и голос «через раз».
        for (int attempt = 0; attempt < 5; attempt++) {
            try {
                AudioRecord mic = new AudioRecord(MediaRecorder.AudioSource.MIC, run.sampleRate,
                        run.channelConfig, AudioFormat.ENCODING_PCM_16BIT,
                        Math.max(min, run.chunkBytes) * 2);
                if (mic.getState() == AudioRecord.STATE_INITIALIZED) {
                    return mic;
                }
                mic.release();
            } catch (IllegalArgumentException e) {
                return null;
            }
            try {
                Thread.sleep(150);
            } catch (InterruptedException e) {
                return null;
            }
        }
        return null;
    }

    private void read(Run current, AudioRecord mic) {
        byte[] chunk = new byte[current.chunkBytes];
        int filled = 0;
        int chunks = 0;
        long reportedAt = SystemClock.elapsedRealtime();
        while (!current.stopped.get()) {
            int count = mic.read(chunk, filled, chunk.length - filled);
            if (count <= 0 || current.stopped.get()) {
                break;
            }
            filled += count;
            if (filled == chunk.length) {
                float level = level(chunk);
                listener.onPacket(chunk.clone(), level);
                filled = 0;
                chunks++;
            }
            long now = SystemClock.elapsedRealtime();
            if (now - reportedAt >= REPORT_MS) {
                log.log("Mic: " + chunks + " chunks (" + chunks * CHUNK_MS + " ms of audio) per "
                        + (now - reportedAt) + " ms");
                chunks = 0;
                reportedAt = now;
            }
        }
    }

    /** Итог записи нужен, только если она всё ещё текущая: её не остановили и не подменили новой. */
    private void finished(Run current, boolean failed) {
        if (running.compareAndSet(current, null)) {
            if (failed) {
                listener.onRecordFailed();
            } else {
                listener.onRecordStop();
            }
        }
    }

    /** Громкость куска 0..1: среднеквадратичное 16-битных сэмплов относительно громкой речи (~6000). */
    private static float level(byte[] pcm) {
        long sum = 0;
        int samples = pcm.length / 2;
        for (int i = 0; i + 1 < pcm.length; i += 2) {
            int sample = (short) ((pcm[i + 1] << 8) | (pcm[i] & 0xFF));
            sum += (long) sample * sample;
        }
        double rms = Math.sqrt((double) sum / Math.max(1, samples));
        return (float) Math.min(1.0, rms / 6000);
    }
}
