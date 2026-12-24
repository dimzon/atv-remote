/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import java.io.ByteArrayOutputStream;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * One stored IR signal: carrier frequency + zlib-compressed raw pattern blob
 * (uint16 or uint32 little-endian durations, matching catalog signals.pattern).
 */
public final class IrSignal {
    public final int freq;
    public final int wide;
    private final byte[] patternZlib;
    private int[] patternCache;

    public IrSignal(int freq, int wide, byte[] patternZlib) {
        this.freq = freq;
        this.wide = wide;
        this.patternZlib = patternZlib;
    }

    /** Original compressed blob (for storing the self-contained snapshot). */
    public byte[] rawPattern() {
        return patternZlib;
    }

    /** Returns the decompressed pattern in microseconds (cached). */
    public synchronized int[] pattern() {
        if (patternCache != null) {
            return patternCache;
        }
        byte[] raw = inflate(patternZlib);
        int width = wide != 0 ? 4 : 2;
        if (raw.length == 0 || raw.length % width != 0) {
            throw new IllegalStateException("Bad IR pattern size: " + raw.length);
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

    private static byte[] inflate(byte[] zlib) {
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(zlib);
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(64, zlib.length * 3));
            byte[] buf = new byte[4096];
            while (!inflater.finished()) {
                int n = inflater.inflate(buf);
                if (n > 0) {
                    out.write(buf, 0, n);
                } else if (inflater.needsInput() || inflater.needsDictionary()) {
                    break;
                }
            }
            return out.toByteArray();
        } catch (DataFormatException e) {
            throw new IllegalStateException("Bad compressed IR pattern", e);
        } finally {
            inflater.end();
        }
    }
}
