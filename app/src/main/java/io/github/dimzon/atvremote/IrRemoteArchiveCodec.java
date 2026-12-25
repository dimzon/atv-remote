/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Pure-Java codec for the .pstr IR remote archive (ZIP with manifest.json).
 * No Android dependencies: usable from JVM unit tests.
 */
public final class IrRemoteArchiveCodec {
    public static final String MANIFEST_ENTRY = "manifest.json";
    public static final String ZIP_COMMENT = "PSTR";

    public static final long MAX_ARCHIVE_BYTES = 10L * 1024 * 1024;
    public static final int MAX_MANIFEST_BYTES = 2 * 1024 * 1024;
    public static final int MAX_ENTRIES = 64;
    public static final int MAX_BUTTONS = 500;
    public static final int MAX_POOL = 2000;
    public static final int MAX_PATTERN_BYTES = 65536;
    public static final int MAX_KEY_LEN = 64;
    public static final int MAX_HINT_LEN = 256;
    public static final int MAX_LAYOUT_ROWS = 200;
    public static final int MIN_FREQ = 1000;
    public static final int MAX_FREQ = 1_000_000;

    private IrRemoteArchiveCodec() {
    }

    public static final class ArchiveException extends Exception {
        public enum Reason {
            /** Valid ZIP or JSON but not a Passatizhi remote archive. */
            NOT_OURS,
            /** Archive was written by a newer app with schemaVersion > current. */
            NEWER_VERSION,
            CORRUPT,
            TOO_BIG,
            LIMIT,
            EMPTY
        }

        public final Reason reason;

        ArchiveException(Reason reason) {
            super(reason.name());
            this.reason = reason;
        }

        ArchiveException(Reason reason, Throwable cause) {
            super(reason.name(), cause);
            this.reason = reason;
        }
    }

    /** Validated contents of an imported archive. */
    public static final class ParsedArchive {
        public final String name;
        public final String brand;
        public final String model;
        public final String deviceType;
        public final String templateId;
        public final int catalogRemoteId;
        public final Map<String, IrSignal> buttons;
        /** Custom layout override, or null when the archive has none. */
        public final IrLayout layout;
        public final List<IrPoolSignal> pool;

        ParsedArchive(String name, String brand, String model, String deviceType,
                      String templateId, int catalogRemoteId, Map<String, IrSignal> buttons,
                      IrLayout layout, List<IrPoolSignal> pool) {
            this.name = name;
            this.brand = brand;
            this.model = model;
            this.deviceType = deviceType;
            this.templateId = templateId;
            this.catalogRemoteId = catalogRemoteId;
            this.buttons = buttons;
            this.layout = layout;
            this.pool = pool;
        }

        public IrRemote toRemote(String uid) {
            return new IrRemote(uid, name, brand, model, deviceType, buttons,
                    templateId, catalogRemoteId);
        }
    }

    public static byte[] writeArchive(IrRemote remote, IrLayout layoutOverride,
                                      List<IrPoolSignal> pool) throws IOException {
        if (remote == null) {
            throw new IOException("No remote");
        }
        IrRemoteArchive archive = new IrRemoteArchive();
        archive.format = IrRemoteArchive.FORMAT;
        archive.schemaVersion = IrRemoteArchive.CURRENT_SCHEMA;

        IrRemoteArchive.Data data = new IrRemoteArchive.Data();
        data.name = remote.name == null ? "" : remote.name;
        data.brand = remote.brand == null ? "" : remote.brand;
        data.model = remote.model == null ? "" : remote.model;
        data.deviceType = remote.deviceType == null ? "" : remote.deviceType;
        data.templateId = remote.templateId;
        data.catalogRemoteId = remote.catalogRemoteId;
        data.patternEncoding = IrRemoteArchive.PATTERN_ENCODING;

        Map<String, IrRemoteArchive.Signal> buttons = new LinkedHashMap<>();
        for (Map.Entry<String, IrSignal> e : remote.buttons.entrySet()) {
            if (e.getKey() == null || e.getValue() == null) {
                continue;
            }
            IrSignal s = e.getValue();
            IrRemoteArchive.Signal wire = new IrRemoteArchive.Signal();
            wire.freq = s.freq;
            wire.wide = s.wide;
            wire.pattern = encodeHex(s.rawPattern());
            buttons.put(e.getKey(), wire);
        }
        data.buttons = buttons;
        data.layout = layoutOverride == null ? null : layoutOverride.toSaved();

        if (pool != null && !pool.isEmpty()) {
            List<IrRemoteArchive.PoolSignal> poolWire = new ArrayList<>();
            for (IrPoolSignal item : pool) {
                if (item == null || item.signal == null) {
                    continue;
                }
                IrRemoteArchive.PoolSignal wire = new IrRemoteArchive.PoolSignal();
                wire.freq = item.signal.freq;
                wire.wide = item.signal.wide;
                wire.pattern = encodeHex(item.signal.rawPattern());
                wire.hint = item.hint;
                poolWire.add(wire);
            }
            data.pool = poolWire;
        }
        archive.data = data;

        Gson gson = new GsonBuilder()
                .setVersion(IrRemoteArchive.CURRENT_SCHEMA)
                .create();
        String json = gson.toJson(archive);

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.setComment(ZIP_COMMENT);
            zip.putNextEntry(new ZipEntry(MANIFEST_ENTRY));
            zip.write(json.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return bytes.toByteArray();
    }

    public static ParsedArchive readArchive(InputStream input) throws IOException, ArchiveException {
        byte[] raw = readBounded(input, MAX_ARCHIVE_BYTES,
                ArchiveException.Reason.TOO_BIG);
        byte[] manifest = null;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(raw))) {
            int entries = 0;
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (++entries > MAX_ENTRIES) {
                    throw new ArchiveException(ArchiveException.Reason.LIMIT);
                }
                if (MANIFEST_ENTRY.equals(entry.getName())) {
                    if (manifest != null) {
                        throw new ArchiveException(ArchiveException.Reason.CORRUPT);
                    }
                    manifest = readBounded(zip, MAX_MANIFEST_BYTES,
                            ArchiveException.Reason.TOO_BIG);
                }
                zip.closeEntry();
            }
        } catch (ZipException | EOFException e) {
            throw new ArchiveException(ArchiveException.Reason.CORRUPT, e);
        } catch (IllegalArgumentException e) {
            throw new ArchiveException(ArchiveException.Reason.CORRUPT, e);
        }
        if (manifest == null) {
            throw new ArchiveException(ArchiveException.Reason.NOT_OURS);
        }
        return parseManifest(new String(manifest, StandardCharsets.UTF_8));
    }

    static ParsedArchive parseManifest(String json) throws ArchiveException {
        JsonElement rootElement;
        try {
            rootElement = JsonParser.parseString(json);
        } catch (RuntimeException e) {
            throw new ArchiveException(ArchiveException.Reason.CORRUPT, e);
        }
        if (rootElement == null || !rootElement.isJsonObject()) {
            throw new ArchiveException(ArchiveException.Reason.CORRUPT);
        }
        JsonObject root = rootElement.getAsJsonObject();
        JsonElement formatEl = root.get("format");
        if (formatEl == null || !formatEl.isJsonPrimitive()
                || !formatEl.getAsJsonPrimitive().isString()
                || !IrRemoteArchive.FORMAT.equals(formatEl.getAsString())) {
            throw new ArchiveException(ArchiveException.Reason.NOT_OURS);
        }
        JsonElement versionEl = root.get("schemaVersion");
        if (versionEl == null || !versionEl.isJsonPrimitive()
                || !versionEl.getAsJsonPrimitive().isNumber()) {
            throw new ArchiveException(ArchiveException.Reason.CORRUPT);
        }
        double version;
        try {
            version = versionEl.getAsDouble();
        } catch (RuntimeException e) {
            throw new ArchiveException(ArchiveException.Reason.CORRUPT, e);
        }
        if (Double.isNaN(version) || Double.isInfinite(version)
                || version < 1.0 || version != Math.floor(version)) {
            throw new ArchiveException(ArchiveException.Reason.CORRUPT);
        }
        if (version > IrRemoteArchive.CURRENT_SCHEMA) {
            throw new ArchiveException(ArchiveException.Reason.NEWER_VERSION);
        }

        Gson versioned = new GsonBuilder().setVersion(version).create();
        IrRemoteArchive envelope;
        try {
            envelope = versioned.fromJson(root, IrRemoteArchive.class);
        } catch (RuntimeException e) {
            throw new ArchiveException(ArchiveException.Reason.CORRUPT, e);
        }
        if (envelope == null || envelope.data == null) {
            throw new ArchiveException(ArchiveException.Reason.CORRUPT);
        }
        IrRemoteArchive.Data data = envelope.data;
        if (version < IrRemoteArchive.CURRENT_SCHEMA) {
            JsonElement dataTree;
            try {
                dataTree = versioned.toJsonTree(data);
            } catch (RuntimeException e) {
                throw new ArchiveException(ArchiveException.Reason.CORRUPT, e);
            }
            if (dataTree == null || !dataTree.isJsonObject()) {
                throw new ArchiveException(ArchiveException.Reason.CORRUPT);
            }
            JsonObject migrated = IrArchiveMigrations.migrate(
                    dataTree.getAsJsonObject(), version);
            Gson current = new GsonBuilder()
                    .setVersion(IrRemoteArchive.CURRENT_SCHEMA).create();
            try {
                data = current.fromJson(migrated, IrRemoteArchive.Data.class);
            } catch (RuntimeException e) {
                throw new ArchiveException(ArchiveException.Reason.CORRUPT, e);
            }
        }
        return validate(data);
    }

    private static ParsedArchive validate(IrRemoteArchive.Data data) throws ArchiveException {
        if (data == null) {
            throw new ArchiveException(ArchiveException.Reason.CORRUPT);
        }
        if (!IrRemoteArchive.PATTERN_ENCODING.equals(data.patternEncoding)) {
            throw new ArchiveException(ArchiveException.Reason.CORRUPT);
        }
        if (data.buttons == null || data.buttons.isEmpty()) {
            throw new ArchiveException(ArchiveException.Reason.EMPTY);
        }
        if (data.buttons.size() > MAX_BUTTONS) {
            throw new ArchiveException(ArchiveException.Reason.LIMIT);
        }
        Map<String, IrSignal> buttons = new LinkedHashMap<>();
        for (Map.Entry<String, IrRemoteArchive.Signal> entry : data.buttons.entrySet()) {
            String key = entry.getKey();
            validateKey(key);
            IrRemoteArchive.Signal signal = entry.getValue();
            if (signal == null) {
                throw new ArchiveException(ArchiveException.Reason.CORRUPT);
            }
            buttons.put(key, decodeSignal(signal.freq, signal.wide, signal.pattern));
        }

        IrLayout layout = null;
        if (data.layout != null) {
            if (data.layout.rows != null && data.layout.rows.size() > MAX_LAYOUT_ROWS) {
                throw new ArchiveException(ArchiveException.Reason.LIMIT);
            }
            layout = IrLayout.fromSaved(data.layout, buttons.keySet());
        }

        List<IrPoolSignal> pool = new ArrayList<>();
        if (data.pool != null) {
            if (data.pool.size() > MAX_POOL) {
                throw new ArchiveException(ArchiveException.Reason.LIMIT);
            }
            for (IrRemoteArchive.PoolSignal item : data.pool) {
                if (item == null) {
                    throw new ArchiveException(ArchiveException.Reason.CORRUPT);
                }
                IrSignal signal = decodeSignal(item.freq, item.wide, item.pattern);
                if (item.hint != null && item.hint.length() > MAX_HINT_LEN) {
                    throw new ArchiveException(ArchiveException.Reason.LIMIT);
                }
                pool.add(new IrPoolSignal(signal, item.hint));
            }
        }

        String brand = checkText(data.brand, 200);
        String model = checkText(data.model, 200);
        String name = checkText(data.name, 200);
        if (name.isEmpty()) {
            name = (brand + " " + model).trim();
        }
        if (name.isEmpty()) {
            name = "IR";
        }
        String deviceType = checkText(data.deviceType, 32);
        if (deviceType.isEmpty()) {
            deviceType = "TV";
        }
        String templateId = data.templateId == null || data.templateId.isEmpty()
                ? null : checkText(data.templateId, 32);
        if (data.catalogRemoteId < 0) {
            throw new ArchiveException(ArchiveException.Reason.CORRUPT);
        }
        return new ParsedArchive(name, brand, model, deviceType, templateId,
                data.catalogRemoteId, buttons, layout, pool);
    }

    private static String checkText(String value, int maxLen) throws ArchiveException {
        if (value == null) {
            return "";
        }
        if (value.length() > maxLen) {
            throw new ArchiveException(ArchiveException.Reason.LIMIT);
        }
        return value;
    }

    private static void validateKey(String key) throws ArchiveException {
        if (key == null || key.isEmpty() || key.length() > MAX_KEY_LEN) {
            throw new ArchiveException(ArchiveException.Reason.CORRUPT);
        }
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            if (c < 0x20 || c == 0x7f) {
                throw new ArchiveException(ArchiveException.Reason.CORRUPT);
            }
        }
    }

    private static IrSignal decodeSignal(int freq, int wide, String hex)
            throws ArchiveException {
        if (freq < MIN_FREQ || freq > MAX_FREQ) {
            throw new ArchiveException(ArchiveException.Reason.CORRUPT);
        }
        if (wide != 0 && wide != 1) {
            throw new ArchiveException(ArchiveException.Reason.CORRUPT);
        }
        if (hex == null || (hex.length() & 1) != 0) {
            throw new ArchiveException(ArchiveException.Reason.CORRUPT);
        }
        int byteLen = hex.length() / 2;
        int width = wide == 0 ? 2 : 4;
        if (byteLen == 0 || byteLen % width != 0) {
            throw new ArchiveException(ArchiveException.Reason.CORRUPT);
        }
        if (byteLen > MAX_PATTERN_BYTES) {
            throw new ArchiveException(ArchiveException.Reason.LIMIT);
        }
        byte[] raw = new byte[byteLen];
        for (int i = 0; i < byteLen; i++) {
            int hi = hexVal(hex.charAt(i * 2));
            int lo = hexVal(hex.charAt(i * 2 + 1));
            if (hi < 0 || lo < 0) {
                throw new ArchiveException(ArchiveException.Reason.CORRUPT);
            }
            raw[i] = (byte) ((hi << 4) | lo);
        }
        return new IrSignal(freq, wide, raw);
    }

    private static int hexVal(char c) {
        if (c >= '0' && c <= '9') {
            return c - '0';
        }
        if (c >= 'a' && c <= 'f') {
            return c - 'a' + 10;
        }
        if (c >= 'A' && c <= 'F') {
            return c - 'A' + 10;
        }
        return -1;
    }

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private static String encodeHex(byte[] raw) throws IOException {
        if (raw == null) {
            throw new IOException("No pattern");
        }
        char[] out = new char[raw.length * 2];
        for (int i = 0; i < raw.length; i++) {
            int v = raw[i] & 0xFF;
            out[i * 2] = HEX[v >>> 4];
            out[i * 2 + 1] = HEX[v & 0x0F];
        }
        return new String(out);
    }

    private static byte[] readBounded(InputStream in, long max, ArchiveException.Reason tooBig)
            throws IOException, ArchiveException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        long total = 0;
        int n;
        while ((n = in.read(buffer)) != -1) {
            total += n;
            if (total > max) {
                throw new ArchiveException(tooBig);
            }
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }
}
