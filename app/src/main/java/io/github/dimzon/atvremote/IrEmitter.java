/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.content.Context;
import android.hardware.ConsumerIrManager;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Thin wrapper around Android's ConsumerIrManager with a single transmitter thread. */
public final class IrEmitter {
    private final Object txLock = new Object();
    private final ConsumerIrManager manager;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ir-tx");
        t.setDaemon(true);
        return t;
    });

    public IrEmitter(Context context) {
        Object svc = context.getApplicationContext()
                .getSystemService(Context.CONSUMER_IR_SERVICE);
        manager = svc instanceof ConsumerIrManager ? (ConsumerIrManager) svc : null;
    }

    public static boolean isAvailable(Context context) {
        Object svc = context.getApplicationContext()
                .getSystemService(Context.CONSUMER_IR_SERVICE);
        return svc instanceof ConsumerIrManager && ((ConsumerIrManager) svc).hasIrEmitter();
    }

    public boolean isAvailable() {
        return manager != null && manager.hasIrEmitter();
    }

    public void send(IrSignal signal) {
        if (manager == null || signal == null) {
            return;
        }
        final int freq = signal.freq;
        final int[] pattern;
        try {
            pattern = signal.pattern();
        } catch (RuntimeException e) {
            return;
        }
        if (!manager.hasIrEmitter()) {
            return;
        }
        executor.execute(() -> {
            synchronized (txLock) {
                try {
                    manager.transmit(freq, pattern);
                } catch (RuntimeException ignored) {
                    // Bad carrier/pattern or transmitter busy: nothing sensible to do here.
                }
            }
        });
    }

    /** Blocking transmit for the fast scanner; returns true if the call succeeded. */
    public boolean transmitBlocking(IrSignal signal) {
        if (manager == null || signal == null) {
            return false;
        }
        int freq = signal.freq;
        int[] pattern;
        try {
            pattern = signal.pattern();
        } catch (RuntimeException e) {
            return false;
        }
        if (!manager.hasIrEmitter()) {
            return false;
        }
        synchronized (txLock) {
            try {
                manager.transmit(freq, pattern);
                return true;
            } catch (RuntimeException e) {
                return false;
            }
        }
    }

    public void shutdown() {
        executor.shutdownNow();
    }
}
