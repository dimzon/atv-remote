/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure-Java codec for the .pstr IR remote archive (ZIP with manifest.json).
 * No Android dependencies: usable from JVM unit tests.
 */
public final class IrRemoteArchiveCodec {
    public static final long MAX_ARCHIVE_BYTES = 10L * 1024 * 1024;
    public static final int MAX_MANIFEST_BYTES = 2 * 1024 * 1024;
    public static final int MAX_ENTRIES = IrArchiveEnvelope.MAX_ENTRIES;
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

    /** Validated contents of an imported remote archive. */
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
        return IrArchiveEnvelope.writeZip(gson.toJson(archive));
    }

    public static ParsedArchive readArchive(InputStream input)
            throws IOException, IrArchiveException {
        IrArchiveEnvelope env = IrArchiveEnvelope.read(input,
                MAX_ARCHIVE_BYTES, MAX_MANIFEST_BYTES);
        return fromEnvelope(env);
    }

    public static ParsedArchive fromEnvelope(IrArchiveEnvelope env)
            throws IrArchiveException {
        env.requireFormatAndVersion(IrRemoteArchive.FORMAT, IrRemoteArchive.CURRENT_SCHEMA);
        Gson versioned = new GsonBuilder().setVersion(env.schemaVersion).create();
        IrRemoteArchive envelope;
        try {
            envelope = versioned.fromJson(env.root, IrRemoteArchive.class);
        } catch (RuntimeException e) {
            throw new IrArchiveException(IrArchiveException.Reason.CORRUPT, e);
        }
        if (envelope == null || envelope.data == null) {
            throw new IrArchiveException(IrArchiveException.Reason.CORRUPT);
        }
        IrRemoteArchive.Data data = envelope.data;
        if (env.schemaVersion < IrRemoteArchive.CURRENT_SCHEMA) {
            JsonElement dataTree;
            try {
                dataTree = versioned.toJsonTree(data);
            } catch (RuntimeException e) {
                throw new IrArchiveException(IrArchiveException.Reason.CORRUPT, e);
            }
            if (dataTree == null || !dataTree.isJsonObject()) {
                throw new IrArchiveException(IrArchiveException.Reason.CORRUPT);
            }
            com.google.gson.JsonObject migrated = IrArchiveMigrations.migrateRemote(
                    dataTree.getAsJsonObject(), env.schemaVersion);
            Gson current = new GsonBuilder()
                    .setVersion(IrRemoteArchive.CURRENT_SCHEMA).create();
            try {
                data = current.fromJson(migrated, IrRemoteArchive.Data.class);
            } catch (RuntimeException e) {
                throw new IrArchiveException(IrArchiveException.Reason.CORRUPT, e);
            }
        }
        return validate(data);
    }

    static ParsedArchive parseManifest(String json) throws IrArchiveException {
        return fromEnvelope(IrArchiveEnvelope.fromJson(json));
    }

    private static ParsedArchive validate(IrRemoteArchive.Data data) throws IrArchiveException {
        if (data == null) {
            throw new IrArchiveException(IrArchiveException.Reason.CORRUPT);
        }
        if (!IrRemoteArchive.PATTERN_ENCODING.equals(data.patternEncoding)) {
            throw new IrArchiveException(IrArchiveException.Reason.CORRUPT);
        }
        if (data.buttons == null || data.buttons.isEmpty()) {
            throw new IrArchiveException(IrArchiveException.Reason.EMPTY);
        }
        if (data.buttons.size() > MAX_BUTTONS) {
            throw new IrArchiveException(IrArchiveException.Reason.LIMIT);
        }
        Map<String, IrSignal> buttons = new LinkedHashMap<>();
        for (Map.Entry<String, IrRemoteArchive.Signal> entry : data.buttons.entrySet()) {
            String key = entry.getKey();
            validateKey(key);
            IrRemoteArchive.Signal signal = entry.getValue();
            if (signal == null) {
                throw new IrArchiveException(IrArchiveException.Reason.CORRUPT);
            }
            buttons.put(key, decodeSignal(signal.freq, signal.wide, signal.pattern));
        }

        IrLayout layout = null;
        if (data.layout != null) {
            if (data.layout.rows != null && data.layout.rows.size() > MAX_LAYOUT_ROWS) {
                throw new IrArchiveException(IrArchiveException.Reason.LIMIT);
            }
            layout = IrLayout.fromSaved(data.layout, buttons.keySet());
        }

        List<IrPoolSignal> pool = new ArrayList<>();
        if (data.pool != null) {
            if (data.pool.size() > MAX_POOL) {
                throw new IrArchiveException(IrArchiveException.Reason.LIMIT);
            }
            for (IrRemoteArchive.PoolSignal item : data.pool) {
                if (item == null) {
                    throw new IrArchiveException(IrArchiveException.Reason.CORRUPT);
                }
                IrSignal signal = decodeSignal(item.freq, item.wide, item.pattern);
                if (item.hint != null && item.hint.length() > MAX_HINT_LEN) {
                    throw new IrArchiveException(IrArchiveException.Reason.LIMIT);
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
            throw new IrArchiveException(IrArchiveException.Reason.CORRUPT);
        }
        return new ParsedArchive(name, brand, model, deviceType, templateId,
                data.catalogRemoteId, buttons, layout, pool);
    }

    private static String checkText(String value, int maxLen) throws IrArchiveException {
        if (value == null) {
            return "";
        }
        if (value.length() > maxLen) {
            throw new IrArchiveException(IrArchiveException.Reason.LIMIT);
        }
        return value;
    }

    private static void validateKey(String key) throws IrArchiveException {
        if (key == null || key.isEmpty() || key.length() > MAX_KEY_LEN) {
            throw new IrArchiveException(IrArchiveException.Reason.CORRUPT);
        }
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            if (c < 0x20 || c == 0x7f) {
                throw new IrArchiveException(IrArchiveException.Reason.CORRUPT);
            }
        }
    }

    private static IrSignal decodeSignal(int freq, int wide, String hex)
            throws IrArchiveException {
        if (freq < MIN_FREQ || freq > MAX_FREQ) {
            throw new IrArchiveException(IrArchiveException.Reason.CORRUPT);
        }
        if (wide != 0 && wide != 1) {
            throw new IrArchiveException(IrArchiveException.Reason.CORRUPT);
        }
        if (hex == null || (hex.length() & 1) != 0) {
            throw new IrArchiveException(IrArchiveException.Reason.CORRUPT);
        }
        int byteLen = hex.length() / 2;
        int width = wide == 0 ? 2 : 4;
        if (byteLen == 0 || byteLen % width != 0) {
            throw new IrArchiveException(IrArchiveException.Reason.CORRUPT);
        }
        if (byteLen > MAX_PATTERN_BYTES) {
            throw new IrArchiveException(IrArchiveException.Reason.LIMIT);
        }
        byte[] raw = new byte[byteLen];
        for (int i = 0; i < byteLen; i++) {
            int hi = hexVal(hex.charAt(i * 2));
            int lo = hexVal(hex.charAt(i * 2 + 1));
            if (hi < 0 || lo < 0) {
                throw new IrArchiveException(IrArchiveException.Reason.CORRUPT);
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
}
