/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.content.Context;
import android.os.StatFs;
import io.github.dimzon.lzma.LzmaDecoder;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * On-demand unpacker for the bundled IR catalog.
 *
 * The archive in assets/ir/catalog.sqlite.lzma is the immutable source of truth.
 * The unpacked SQLite database in cacheDir/ir/catalog.sqlite is only a derived
 * cache for catalog browsing/search/auto-pick; the OS may evict it at any time
 * and saved remotes must stay self-contained (own buttons/signals), never
 * depending on this cache.
 *
 * Unpack only on first access to the IR catalog screen (with a modal progress
 * dialog), never from Application/Service startup or while using saved remotes.
 * Unpacking is streaming, guarded by a lock, checks free space, verifies the
 * exact uncompressed size and SHA-256, writes a temp file, fsyncs it and only
 * then swaps it into place atomically (with rollback of the previous file).
 */
public final class IrCatalogUnpacker {
    public static final String ASSET_CATALOG = "ir/catalog.sqlite.lzma";
    public static final String ASSET_LAYOUTS = "ir/layouts.json";

    /** Bump when the bundled catalog asset changes. */
    public static final int CATALOG_VERSION = 10;

    private static final long UNPACKED_SIZE = 121643008L;
    private static final String UNPACKED_SHA256 =
            "1fbae50253e082b1df5d0d92c0698cfda7792fba4157ad9c4b7d792018bfa0ff";
    private static final String META_TEXT =
            CATALOG_VERSION + " " + UNPACKED_SIZE + " " + UNPACKED_SHA256;
    private static final long FREE_SPACE_MARGIN = 8L * 1024 * 1024;
    private static final int BUFFER_SIZE = 64 * 1024;
    private static final Object LOCK = new Object();

    public interface ProgressListener {
        void onProgress(long written, long total);
    }

    private IrCatalogUnpacker() {
    }

    /** True if the unpacked catalog cache is already present and valid. */
    public static boolean isCached(Context context) {
        if (context == null) {
            return false;
        }
        File dir = new File(context.getCacheDir(), "ir");
        return isUpToDate(new File(dir, "catalog.sqlite"), new File(dir, "catalog.meta"));
    }

    /**
     * Returns the unpacked catalog file, unpacking it from assets if needed.
     * Call from a background thread.
     */
    public static File ensureCatalog(Context context) throws IOException {
        return ensureCatalog(context, null);
    }

    /**
     * Same as {@link #ensureCatalog(Context)} with optional progress callback
     * (called from the calling thread, throttled to about once per MiB).
     */
    public static File ensureCatalog(Context context, ProgressListener listener) throws IOException {
        if (context == null) {
            throw new NullPointerException("context");
        }
        File dir = new File(context.getCacheDir(), "ir");
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("Cannot create IR catalog directory: " + dir);
        }
        File target = new File(dir, "catalog.sqlite");
        File meta = new File(dir, "catalog.meta");

        synchronized (LOCK) {
            if (isUpToDate(target, meta)) {
                return target;
            }
            File tmp = new File(dir, "catalog.sqlite.tmp");
            File bak = new File(dir, "catalog.sqlite.bak");
            if (tmp.exists() && !tmp.delete()) {
                throw new IOException("Cannot remove stale temp file: " + tmp);
            }
            if (bak.exists()) {
                // Stale backup from an interrupted update.
                bak.delete();
            }
            ensureFreeSpace(dir);

            boolean unpacked = false;
            try {
                unpack(context, tmp, listener);
                unpacked = true;
            } finally {
                if (!unpacked) {
                    tmp.delete();
                }
            }

            boolean hadTarget = target.exists();
            boolean movedOld = false;
            if (hadTarget) {
                if (!target.renameTo(bak)) {
                    tmp.delete();
                    throw new IOException("Cannot backup old IR catalog");
                }
                movedOld = true;
            }
            if (!tmp.renameTo(target)) {
                if (movedOld && !bak.renameTo(target)) {
                    throw new IOException("Cannot install IR catalog; rollback failed");
                }
                tmp.delete();
                throw new IOException("Cannot install unpacked IR catalog");
            }
            if (movedOld) {
                bak.delete();
            }
            writeMeta(meta);
            return target;
        }
    }

    private static boolean isUpToDate(File target, File meta) {
        if (!target.isFile() || target.length() != UNPACKED_SIZE) {
            return false;
        }
        if (!meta.isFile() || meta.length() > 256) {
            return false;
        }
        byte[] buf = new byte[(int) meta.length()];
        try (FileInputStream in = new FileInputStream(meta)) {
            int off = 0;
            while (off < buf.length) {
                int n = in.read(buf, off, buf.length - off);
                if (n < 0) {
                    return false;
                }
                off += n;
            }
        } catch (IOException e) {
            return false;
        }
        if (!META_TEXT.equals(new String(buf, StandardCharsets.US_ASCII).trim())) {
            return false;
        }
        return hasSqliteHeader(target);
    }

    private static boolean hasSqliteHeader(File file) {
        byte[] header = new byte[16];
        try (FileInputStream in = new FileInputStream(file)) {
            int off = 0;
            while (off < header.length) {
                int n = in.read(header, off, header.length - off);
                if (n < 0) {
                    return false;
                }
                off += n;
            }
        } catch (IOException e) {
            return false;
        }
        String s = new String(header, StandardCharsets.US_ASCII);
        return "SQLite format 3\u0000".equals(s);
    }

    private static void ensureFreeSpace(File dir) throws IOException {
        StatFs stat = new StatFs(dir.getAbsolutePath());
        long available = stat.getAvailableBytes();
        long needed = UNPACKED_SIZE + FREE_SPACE_MARGIN;
        if (available < needed) {
            throw new IOException("Not enough free space for IR catalog: need "
                    + needed + " bytes, available " + available);
        }
    }

    private static void unpack(Context context, File tmp, ProgressListener listener)
            throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("SHA-256 unavailable", e);
        }
        boolean ok = false;
        try (InputStream asset = new BufferedInputStream(
                     context.getAssets().open(ASSET_CATALOG), BUFFER_SIZE);
             FileOutputStream fos = new FileOutputStream(tmp)) {
            BufferedOutputStream bos = new BufferedOutputStream(fos, BUFFER_SIZE);
            DigestOutputStream dos = new DigestOutputStream(bos, digest);
            ProgressOutputStream progress = new ProgressOutputStream(dos, listener, UNPACKED_SIZE);
            long written = LzmaDecoder.decompress(asset, progress);
            progress.flush();
            bos.flush();
            fos.getFD().sync();
            if (written != UNPACKED_SIZE) {
                throw new IOException("Unexpected IR catalog size: " + written);
            }
            String actual = hex(digest.digest());
            if (!UNPACKED_SHA256.equals(actual)) {
                throw new IOException("IR catalog checksum mismatch: " + actual);
            }
            if (!hasSqliteHeader(tmp)) {
                throw new IOException("Unpacked IR catalog is not a SQLite database");
            }
            ok = true;
        } finally {
            if (!ok) {
                tmp.delete();
            }
        }
    }

    private static void writeMeta(File meta) throws IOException {
        File tmp = new File(meta.getParentFile(), meta.getName() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(META_TEXT.getBytes(StandardCharsets.US_ASCII));
            out.getFD().sync();
        } catch (IOException e) {
            tmp.delete();
            throw e;
        }
        if (meta.exists() && !meta.delete()) {
            tmp.delete();
            throw new IOException("Cannot replace IR catalog metadata");
        }
        if (!tmp.renameTo(meta)) {
            tmp.delete();
            throw new IOException("Cannot save IR catalog metadata");
        }
    }

    private static String hex(byte[] bytes) {
        char[] chars = "0123456789abcdef".toCharArray();
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            out[i * 2] = chars[v >>> 4];
            out[i * 2 + 1] = chars[v & 0x0F];
        }
        return new String(out);
    }

    private static final class ProgressOutputStream extends FilterOutputStream {
        private final ProgressListener listener;
        private final long total;
        private long written;
        private long lastReported;

        ProgressOutputStream(OutputStream out, ProgressListener listener, long total) {
            super(out);
            this.listener = listener;
            this.total = total;
        }

        @Override
        public void write(int b) throws IOException {
            out.write(b);
            written++;
            report();
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            out.write(b, off, len);
            written += len;
            report();
        }

        private void report() {
            if (listener == null) {
                return;
            }
            long mb = written >>> 20;
            if (mb != lastReported || written == total) {
                lastReported = mb;
                listener.onProgress(written, total);
            }
        }
    }
}
