/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.dimzon.atvremote.ir.IrEmitterRecord;
import java.io.IOException;
import java.io.InputStream;

/**
 * Pure-Java codec for the .pstr IR emitter archive (one emitters table row).
 * Config is stored as a JSON object and intentionally includes connection
 * secrets (e.g. Tuya localKey); archives are plaintext by design.
 */
public final class IrEmitterArchiveCodec {
    public static final long MAX_ARCHIVE_BYTES = 1024L * 1024;
    public static final int MAX_MANIFEST_BYTES = 256 * 1024;
    public static final int MAX_CONFIG_CHARS = 64 * 1024;
    public static final int MAX_NAME_LEN = 200;
    public static final int MAX_TYPE_LEN = 32;

    private IrEmitterArchiveCodec() {
    }

    /** Validated contents of an imported emitter archive. */
    public static final class ParsedEmitter {
        public final String name;
        public final String type;
        public final JsonObject config;

        ParsedEmitter(String name, String type, JsonObject config) {
            this.name = name;
            this.type = type;
            this.config = config;
        }

        public String configJson() {
            return config.toString();
        }
    }

    public static byte[] writeArchive(IrEmitterRecord record) throws IOException {
        if (record == null) {
            throw new IOException("No emitter");
        }
        if (record.type == null || record.type.trim().isEmpty()) {
            throw new IOException("No emitter type");
        }
        JsonElement configEl;
        try {
            configEl = JsonParser.parseString(record.json == null ? "{}" : record.json);
        } catch (RuntimeException e) {
            throw new IOException("Bad emitter config", e);
        }
        if (configEl == null || !configEl.isJsonObject()) {
            throw new IOException("Emitter config is not an object");
        }
        IrEmitterArchive archive = new IrEmitterArchive();
        archive.format = IrEmitterArchive.FORMAT;
        archive.schemaVersion = IrEmitterArchive.CURRENT_SCHEMA;
        IrEmitterArchive.Data data = new IrEmitterArchive.Data();
        data.name = record.name == null ? "" : record.name;
        data.type = record.type;
        data.config = configEl.getAsJsonObject();
        archive.data = data;
        Gson gson = new GsonBuilder()
                .setVersion(IrEmitterArchive.CURRENT_SCHEMA)
                .create();
        return IrArchiveEnvelope.writeZip(gson.toJson(archive));
    }

    public static ParsedEmitter readArchive(InputStream input)
            throws IOException, IrArchiveException {
        IrArchiveEnvelope env = IrArchiveEnvelope.read(input,
                MAX_ARCHIVE_BYTES, MAX_MANIFEST_BYTES);
        return fromEnvelope(env);
    }

    public static ParsedEmitter fromEnvelope(IrArchiveEnvelope env)
            throws IrArchiveException {
        env.requireFormatAndVersion(IrEmitterArchive.FORMAT, IrEmitterArchive.CURRENT_SCHEMA);
        if (env.archiveSize > MAX_ARCHIVE_BYTES) {
            throw new IrArchiveException(IrArchiveException.Reason.TOO_BIG);
        }
        Gson versioned = new GsonBuilder().setVersion(env.schemaVersion).create();
        IrEmitterArchive archive;
        try {
            archive = versioned.fromJson(env.root, IrEmitterArchive.class);
        } catch (RuntimeException e) {
            throw new IrArchiveException(IrArchiveException.Reason.CORRUPT, e);
        }
        if (archive == null || archive.data == null) {
            throw new IrArchiveException(IrArchiveException.Reason.CORRUPT);
        }
        IrEmitterArchive.Data data = archive.data;
        if (env.schemaVersion < IrEmitterArchive.CURRENT_SCHEMA) {
            JsonElement dataTree;
            try {
                dataTree = versioned.toJsonTree(data);
            } catch (RuntimeException e) {
                throw new IrArchiveException(IrArchiveException.Reason.CORRUPT, e);
            }
            if (dataTree == null || !dataTree.isJsonObject()) {
                throw new IrArchiveException(IrArchiveException.Reason.CORRUPT);
            }
            JsonObject migrated = IrArchiveMigrations.migrateEmitter(
                    dataTree.getAsJsonObject(), env.schemaVersion);
            Gson current = new GsonBuilder()
                    .setVersion(IrEmitterArchive.CURRENT_SCHEMA).create();
            try {
                data = current.fromJson(migrated, IrEmitterArchive.Data.class);
            } catch (RuntimeException e) {
                throw new IrArchiveException(IrArchiveException.Reason.CORRUPT, e);
            }
        }
        return validate(data);
    }

    static ParsedEmitter parseManifest(String json) throws IrArchiveException {
        return fromEnvelope(IrArchiveEnvelope.fromJson(json));
    }

    private static ParsedEmitter validate(IrEmitterArchive.Data data)
            throws IrArchiveException {
        if (data == null) {
            throw new IrArchiveException(IrArchiveException.Reason.CORRUPT);
        }
        String type = data.type == null ? "" : data.type.trim();
        if (type.isEmpty() || type.length() > MAX_TYPE_LEN) {
            throw new IrArchiveException(IrArchiveException.Reason.CORRUPT);
        }
        for (int i = 0; i < type.length(); i++) {
            char c = type.charAt(i);
            if (c < 0x21 || c > 0x7e) {
                throw new IrArchiveException(IrArchiveException.Reason.CORRUPT);
            }
        }
        String name = data.name == null ? "" : data.name;
        if (name.length() > MAX_NAME_LEN) {
            throw new IrArchiveException(IrArchiveException.Reason.LIMIT);
        }
        if (name.trim().isEmpty()) {
            name = type;
        }
        if (data.config == null) {
            throw new IrArchiveException(IrArchiveException.Reason.CORRUPT);
        }
        String configJson = data.config.toString();
        if (configJson.length() > MAX_CONFIG_CHARS) {
            throw new IrArchiveException(IrArchiveException.Reason.LIMIT);
        }
        return new ParsedEmitter(name, type, data.config.deepCopy());
    }
}
