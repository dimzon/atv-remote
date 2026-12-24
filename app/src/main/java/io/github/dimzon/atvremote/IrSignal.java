/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

/**
 * One stored IR signal: carrier frequency + raw pattern blob
 * (uint16 or uint32 little-endian durations, matching catalog signals.pattern).
 * The catalog database is compressed as a whole (LZMA asset); individual
 * patterns are stored raw to avoid double compression.
 */
public final class IrSignal {
    public final int freq;
    public final int wide;
    private final byte[] patternRaw;
    private int[] patternCache;

    public IrSignal(int freq, int wide, byte[] patternRaw) {
        this.freq = freq;
        this.wide = wide;
        this.patternRaw = patternRaw;
    }

    /** Original raw little-endian pattern blob (for storing the self-contained snapshot). */
    public byte[] rawPattern() {
        return patternRaw;
    }

    /** Returns the pattern in microseconds (cached). */
    public synchronized int[] pattern() {
        if (patternCache != null) {
            return patternCache;
        }
        byte[] raw = patternRaw;
        int width = wide != 0 ? 4 : 2;
        if (raw == null || raw.length == 0 || raw.length % width != 0) {
            throw new IllegalStateException("Bad IR pattern size: "
                    + (raw == null ? -1 : raw.length));
        }
        int count = raw.length / width;
        int[] out = new int[count];
        if (wide == 0) {
            for (int i = 0; i < count; i++) {
                out[i] = (raw[i * 2] & 0xFF) | ((raw[i * 2 + 1] & 0xFF) << 8);
            }
        } else {
            for (int i = 0; i < count; i++) {
                int o = i * 4;
                out[i] = (raw[o] & 0xFF)
                        | ((raw[o + 1] & 0xFF) << 8)
                        | ((raw[o + 2] & 0xFF) << 16)
                        | ((raw[o + 3] & 0xFF) << 24);
            }
        }
        patternCache = out;
        return out;
    }
}
