/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import com.google.gson.JsonObject;

/**
 * Structural migrations between {@code schemaVersion}s of the .pstr manifest.
 *
 * Additive fields are handled declaratively by Gson {@code @Since}/{@code @Until}
 * (see {@link IrRemoteArchive}). Put only breaking transformations here, one
 * branch per version, and never modify or remove old branches: every older
 * schema must keep migrating to the current one.
 */
final class IrArchiveMigrations {
    private IrArchiveMigrations() {
    }

    static JsonObject migrate(JsonObject data, double fromVersion) throws IrRemoteArchiveCodec.ArchiveException {
        int from = (int) fromVersion;
        int current = (int) IrRemoteArchive.CURRENT_SCHEMA;
        JsonObject result = data;
        for (int v = from; v < current; v++) {
            switch (v) {
                // case 1: result = v1ToV2(result); break;
                default:
                    throw new IrRemoteArchiveCodec.ArchiveException(
                            IrRemoteArchiveCodec.ArchiveException.Reason.CORRUPT);
            }
        }
        return result;
    }
}
