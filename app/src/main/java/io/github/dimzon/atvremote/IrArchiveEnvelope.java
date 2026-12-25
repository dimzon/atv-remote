/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Common ZIP + manifest envelope used by all .pstr archives
 * (remote and emitter payloads share format/schemaVersion rules).
 */
public final class IrArchiveEnvelope {
    public static final String MANIFEST_ENTRY = "manifest.json";
    public static final String ZIP_COMMENT = "PSTR";
    public static final int MAX_ENTRIES = 64;

    public final JsonObject root;
    public final String format;
    public final double schemaVersion;
    /** Total ZIP byte size; 0 when created from raw JSON (tests/fixtures). */
    public final long archiveSize;

    private IrArchiveEnvelope(JsonObject root, String format, double schemaVersion,
                              long archiveSize) {
        this.root = root;
        this.format = format;
        this.schemaVersion = schemaVersion;
        this.archiveSize = archiveSize;
    }

    /**
     * Validates the shared envelope. Does not reject newer schema versions:
     * each payload codec checks its own CURRENT_SCHEMA via
     * {@link #requireFormatAndVersion(String, double)}.
     */
    public static IrArchiveEnvelope read(InputStream input, long maxArchiveBytes,
                                         int maxManifestBytes)
            throws IOException, IrArchiveException {
        byte[] raw = readBounded(input, maxArchiveBytes, IrArchiveException.Reason.TOO_BIG);
        byte[] manifest = null;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(raw))) {
            int entries = 0;
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (++entries > MAX_ENTRIES) {
                    throw new IrArchiveException(IrArchiveException.Reason.LIMIT);
                }
                if (MANIFEST_ENTRY.equals(entry.getName())) {
                    if (manifest != null) {
                        throw new IrArchiveException(IrArchiveException.Reason.CORRUPT);
                    }
                    manifest = readBounded(zip, maxManifestBytes,
                            IrArchiveException.Reason.TOO_BIG);
                }
                zip.closeEntry();
            }
        } catch (ZipException | EOFException e) {
            throw new IrArchiveException(IrArchiveException.Reason.CORRUPT, e);
        } catch (IllegalArgumentException e) {
            throw new IrArchiveException(IrArchiveException.Reason.CORRUPT, e);
        }
        if (manifest == null) {
            throw new IrArchiveException(IrArchiveException.Reason.NOT_OURS);
        }
        return fromJson(new String(manifest, StandardCharsets.UTF_8), raw.length);
    }

    public static IrArchiveEnvelope fromJson(String json) throws IrArchiveException {
        return fromJson(json, 0L);
    }

    private static IrArchiveEnvelope fromJson(String json, long archiveSize)
            throws IrArchiveException {
        JsonElement rootElement;
        try {
            rootElement = JsonParser.parseString(json);
        } catch (RuntimeException e) {
            throw new IrArchiveException(IrArchiveException.Reason.CORRUPT, e);
        }
        if (rootElement == null || !rootElement.isJsonObject()) {
            throw new IrArchiveException(IrArchiveException.Reason.CORRUPT);
        }
        JsonObject root = rootElement.getAsJsonObject();
        JsonElement formatEl = root.get("format");
        if (formatEl == null || !formatEl.isJsonPrimitive()
                || !formatEl.getAsJsonPrimitive().isString()) {
            throw new IrArchiveException(IrArchiveException.Reason.NOT_OURS);
        }
        String format = formatEl.getAsString();
        JsonElement versionEl = root.get("schemaVersion");
        if (versionEl == null || !versionEl.isJsonPrimitive()
                || !versionEl.getAsJsonPrimitive().isNumber()) {
            throw new IrArchiveException(IrArchiveException.Reason.CORRUPT);
        }
        double version;
        try {
            version = versionEl.getAsDouble();
        } catch (RuntimeException e) {
            throw new IrArchiveException(IrArchiveException.Reason.CORRUPT, e);
        }
        if (Double.isNaN(version) || Double.isInfinite(version)
                || version < 1.0 || version != Math.floor(version)) {
            throw new IrArchiveException(IrArchiveException.Reason.CORRUPT);
        }
        return new IrArchiveEnvelope(root, format, version, archiveSize);
    }

    public void requireFormatAndVersion(String expectedFormat, double currentSchema)
            throws IrArchiveException {
        if (expectedFormat == null || !expectedFormat.equals(format)) {
            throw new IrArchiveException(IrArchiveException.Reason.NOT_OURS);
        }
        if (schemaVersion > currentSchema) {
            throw new IrArchiveException(IrArchiveException.Reason.NEWER_VERSION);
        }
    }

    public static byte[] writeZip(String manifestJson) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.setComment(ZIP_COMMENT);
            zip.putNextEntry(new ZipEntry(MANIFEST_ENTRY));
            zip.write(manifestJson.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return bytes.toByteArray();
    }

    public static byte[] readBounded(InputStream in, long max,
                                     IrArchiveException.Reason tooBig)
            throws IOException, IrArchiveException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        long total = 0;
        int n;
        while ((n = in.read(buffer)) != -1) {
            total += n;
            if (total > max) {
                throw new IrArchiveException(tooBig);
            }
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }
}
