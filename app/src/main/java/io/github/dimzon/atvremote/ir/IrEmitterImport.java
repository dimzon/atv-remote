/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ir;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import io.github.dimzon.atvremote.IrArchiveException;
import java.util.List;

/**
 * Driver-aware validation and deduplication for imported emitters.
 * Pure Java (no Android UI), usable from JVM tests.
 */
public final class IrEmitterImport {
    private IrEmitterImport() {
    }

    public static final class Result {
        public final String name;
        public final String type;
        public final String normalizedJson;
        public final String summary;
        /** -1 when no existing emitters has the same normalized config. */
        public final long duplicateUid;
        public final String duplicateName;

        Result(String name, String type, String normalizedJson, String summary,
               long duplicateUid, String duplicateName) {
            this.name = name;
            this.type = type;
            this.normalizedJson = normalizedJson;
            this.summary = summary;
            this.duplicateUid = duplicateUid;
            this.duplicateName = duplicateName;
        }

        public boolean isDuplicate() {
            return duplicateUid >= 0;
        }
    }

    /**
     * Validates the driver type/config and finds an existing emitter for the
     * same physical device: either the same normalized JSON or a driver-level
     * identity match (e.g. Tuya devId). Import never rewrites an existing row:
     * a duplicate is only reported, not applied.
     */
    public static Result resolve(String archiveName, String type, String configJson,
                                 List<IrEmitterRecord> existing) throws IrArchiveException {
        IrDriverRegistry.init();
        IrDriverFactory factory = type == null ? null : IrDriverRegistry.get(type);
        if (factory == null) {
            throw new IrArchiveException(IrArchiveException.Reason.UNSUPPORTED_DRIVER);
        }
        String normalized;
        try {
            normalized = factory.normalizeJson(configJson);
        } catch (RuntimeException e) {
            throw new IrArchiveException(IrArchiveException.Reason.INVALID_CONFIG, e);
        }
        if (normalized == null || normalized.trim().isEmpty()) {
            throw new IrArchiveException(IrArchiveException.Reason.INVALID_CONFIG);
        }
        try {
            JsonElement parsed = JsonParser.parseString(normalized);
            if (parsed == null || !parsed.isJsonObject()) {
                throw new IrArchiveException(IrArchiveException.Reason.INVALID_CONFIG);
            }
        } catch (IrArchiveException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IrArchiveException(IrArchiveException.Reason.INVALID_CONFIG, e);
        }
        boolean complete;
        try {
            complete = factory.isComplete(normalized);
        } catch (RuntimeException e) {
            throw new IrArchiveException(IrArchiveException.Reason.INVALID_CONFIG, e);
        }
        if (!complete) {
            throw new IrArchiveException(IrArchiveException.Reason.INVALID_CONFIG);
        }
        String summary;
        try {
            summary = factory.summary(normalized);
        } catch (RuntimeException e) {
            summary = "";
        }
        String name = archiveName == null ? "" : archiveName.trim();
        if (name.isEmpty()) {
            name = type;
        }
        long duplicateUid = -1;
        String duplicateName = null;
        if (existing != null) {
            for (IrEmitterRecord record : existing) {
                if (record == null || !type.equals(record.type)) {
                    continue;
                }
                String otherNormalized;
                try {
                    otherNormalized = factory.normalizeJson(record.json);
                } catch (RuntimeException e) {
                    continue;
                }
                boolean same = normalized.equals(otherNormalized);
                if (!same) {
                    try {
                        same = factory.sameDevice(normalized, otherNormalized);
                    } catch (RuntimeException ignored) {
                        same = false;
                    }
                }
                if (same) {
                    duplicateUid = record.uid;
                    duplicateName = record.name;
                    break;
                }
            }
        }
        return new Result(name, type, normalized, summary == null ? "" : summary,
                duplicateUid, duplicateName);
    }
}
