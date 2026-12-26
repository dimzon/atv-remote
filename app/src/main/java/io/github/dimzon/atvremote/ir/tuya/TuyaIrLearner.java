/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ir.tuya;

import io.github.dimzon.atvremote.IrSignal;
import io.github.dimzon.atvremote.core.tuya.TuyaIrCodec;
import io.github.dimzon.atvremote.ir.IrLearner;
import java.util.concurrent.atomic.AtomicLong;

/** Обучение кнопки через Tuya LAN (DP 201 study -> DP 202 base64). */
public final class TuyaIrLearner implements IrLearner {
    public static final long DEFAULT_TIMEOUT_MS = 20000L;
    private static final int RAW_FREQ_HZ = 38000;

    private final TuyaLanSession session;
    private final AtomicLong generation = new AtomicLong();

    TuyaIrLearner(TuyaLanSession session) {
        this.session = session;
    }

    @Override
    public void start(LearnCallback callback) {
        if (session == null || callback == null) {
            return;
        }
        final long gen = generation.incrementAndGet();
        session.learn(DEFAULT_TIMEOUT_MS, new TuyaLanSession.LearnCallbacks() {
            @Override
            public void onArmed() {
                if (gen == generation.get()) {
                    callback.onArmed();
                }
            }

            @Override
            public void onLearned(String base64) {
                if (gen != generation.get()) {
                    return;
                }
                final IrSignal signal;
                try {
                    int[] pulses = TuyaIrCodec.rawBase64ToPulses(base64);
                    signal = new IrSignal(RAW_FREQ_HZ, 0,
                            TuyaIrCodec.pulsesToLeBytes(pulses));
                } catch (RuntimeException e) {
                    callback.onError("invalid learned code");
                    return;
                }
                callback.onLearned(signal);
            }

            @Override
            public void onError(String detail) {
                if (gen == generation.get()) {
                    callback.onError(detail == null ? "" : detail);
                }
            }
        });
    }

    @Override
    public void cancel() {
        generation.incrementAndGet();
        if (session != null) {
            session.cancelLearn();
        }
    }
}
