/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;

/**
 * Derived, cached index for "similar remotes": sorted (hash64, signal_id)
 * entries computed from the unpacked catalog. Never shipped in the asset;
 * invalidated when CATALOG_VERSION changes (the unpacked cache is rebuilt).
 */
final class IrSignalHashIndex {
    private static final int MAGIC = 0x49524958; // "IRIX"
    private static final int FORMAT = 2;
    private static final int MAX_ENTRIES = 5_000_000;

    private final long[] hashes;
    private final int[] ids;

    IrSignalHashIndex(long[] hashes, int[] ids) {
        this.hashes = hashes;
        this.ids = ids;
    }

    /**
     * Канонический хеш формы сигнала для «Похожих пультов» и суперсета пула:
     * - игнорирует несущую частоту (напр. 37.7 vs 38 кГц);
     * - отрезает хвостовые NEC-повторы (~9000/2250/560/gap) и финальную межкадровую паузу;
     * - нормирует длительности относительно медианного короткого импульса (mark),
     *   чтобы сигналы с живого пульта / Tuya и из каталога с разбросом ±5% совпадали.
     */
    static long shapeHash(int[] pulses) {
        int[] norm = normalizeShape(pulses);
        if (norm == null) {
            return 0L;
        }
        long h = 0xcbf29ce484222325L;
        h = mixInt(h, norm.length);
        for (int v : norm) {
            h = mixInt(h, v);
        }
        return h;
    }

    static int[] normalizeShape(int[] pulses) {
        if (pulses == null) {
            return null;
        }
        int end = pulses.length;
        // Отрезаем хвостовые NEC-повторы (9000 мкс mark, 2250 мкс space, 560 мкс mark, пауза >= 15 мс).
        while (end >= 72
                && pulses[end - 4] >= 7500 && pulses[end - 4] <= 10500
                && pulses[end - 3] >= 1800 && pulses[end - 3] <= 2800
                && pulses[end - 2] >= 350 && pulses[end - 2] <= 800
                && pulses[end - 1] >= 15000) {
            end -= 4;
        }
        // Финальная длинная пауза зависит только от периода повтора / отсечки (40мс vs 96мс).
        if (end >= 2 && pulses[end - 1] >= 10000) {
            end--;
        }
        if (end < 6) {
            return null;
        }
        int[] shortMarks = new int[(end + 1) / 2];
        int smCount = 0;
        for (int i = 0; i < end; i += 2) {
            int m = pulses[i];
            if (m >= 200 && m <= 1100) {
                shortMarks[smCount++] = m;
            }
        }
        int unit = 560;
        if (smCount > 0) {
            java.util.Arrays.sort(shortMarks, 0, smCount);
            unit = Math.max(250, shortMarks[smCount / 2]);
        }
        int[] out = new int[end];
        for (int i = 0; i < end; i++) {
            float r = pulses[i] / (float) unit;
            out[i] = r >= 5.5f ? Math.round(r / 2.0f) * 2 : Math.round(r);
        }
        return out;
    }

    static long hash(int freq, int wide, byte[] pattern) {
        long h = 0xcbf29ce484222325L;
        h = mixInt(h, freq);
        h = mixInt(h, wide);
        int len = pattern == null ? 0 : pattern.length;
        h = mixInt(h, len);
        if (pattern != null) {
            for (int i = 0; i < len; i++) {
                h ^= (pattern[i] & 0xFF);
                h *= 0x100000001b3L;
            }
        }
        return h;
    }

    private static long mixInt(long h, int v) {
        for (int i = 0; i < 4; i++) {
            h ^= ((v >>> (i * 8)) & 0xFF);
            h *= 0x100000001b3L;
        }
        return h;
    }

    private static int cmpUnsigned(long a, long b) {
        return Long.compare(a ^ Long.MIN_VALUE, b ^ Long.MIN_VALUE);
    }

    static void sort(long[] hashes, int[] ids) {
        int n = hashes.length;
        if (n < 2) {
            return;
        }
        long[] th = new long[n];
        int[] ti = new int[n];
        long[] srcH = hashes;
        int[] srcI = ids;
        long[] dstH = th;
        int[] dstI = ti;
        for (int width = 1; width < n; width <<= 1) {
            for (int lo = 0; lo < n; lo += 2 * width) {
                int mid = Math.min(lo + width, n);
                int hi = Math.min(lo + 2 * width, n);
                int i = lo;
                int j = mid;
                int k = lo;
                while (i < mid && j < hi) {
                    int c = cmpUnsigned(srcH[i], srcH[j]);
                    if (c < 0 || (c == 0 && srcI[i] <= srcI[j])) {
                        dstH[k] = srcH[i];
                        dstI[k] = srcI[i];
                        i++;
                    } else {
                        dstH[k] = srcH[j];
                        dstI[k] = srcI[j];
                        j++;
                    }
                    k++;
                }
                while (i < mid) {
                    dstH[k] = srcH[i];
                    dstI[k] = srcI[i];
                    i++;
                    k++;
                }
                while (j < hi) {
                    dstH[k] = srcH[j];
                    dstI[k] = srcI[j];
                    j++;
                    k++;
                }
            }
            long[] swH = srcH;
            srcH = dstH;
            dstH = swH;
            int[] swI = srcI;
            srcI = dstI;
            dstI = swI;
        }
        if (srcH != hashes) {
            System.arraycopy(srcH, 0, hashes, 0, n);
            System.arraycopy(srcI, 0, ids, 0, n);
        }
    }

    static IrSignalHashIndex read(File file, int catalogVersion) {
        if (file == null || !file.isFile()) {
            return null;
        }
        try (DataInputStream in = new DataInputStream(
                new BufferedInputStream(new FileInputStream(file)))) {
            int magic = in.readInt();
            int format = in.readInt();
            int version = in.readInt();
            int count = in.readInt();
            if (magic != MAGIC || format != FORMAT || version != catalogVersion
                    || count < 0 || count > MAX_ENTRIES) {
                return null;
            }
            if (file.length() < 16L + (long) count * 12L) {
                return null;
            }
            long[] hashes = new long[count];
            int[] ids = new int[count];
            for (int i = 0; i < count; i++) {
                hashes[i] = in.readLong();
                ids[i] = in.readInt();
            }
            return new IrSignalHashIndex(hashes, ids);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    static void write(File file, int catalogVersion, long[] hashes, int[] ids) {
        if (file == null || file.getParentFile() == null) {
            return;
        }
        File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
        try (DataOutputStream out = new DataOutputStream(
                new BufferedOutputStream(new FileOutputStream(tmp)))) {
            out.writeInt(MAGIC);
            out.writeInt(FORMAT);
            out.writeInt(catalogVersion);
            out.writeInt(ids.length);
            for (int i = 0; i < ids.length; i++) {
                out.writeLong(hashes[i]);
                out.writeInt(ids[i]);
            }
            out.flush();
        } catch (IOException e) {
            tmp.delete();
            return;
        }
        if (file.exists() && !file.delete()) {
            tmp.delete();
            return;
        }
        if (!tmp.renameTo(file)) {
            tmp.delete();
        }
    }

    int size() {
        return ids.length;
    }

    int lowerBound(long hash) {
        int lo = 0;
        int hi = ids.length;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (cmpUnsigned(hashes[mid], hash) < 0) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    boolean hashEquals(int index, long hash) {
        return index >= 0 && index < hashes.length && hashes[index] == hash;
    }

    int idAt(int index) {
        return ids[index];
    }
}
