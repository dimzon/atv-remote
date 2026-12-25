/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import androidx.annotation.Keep;
import com.google.gson.JsonObject;
import com.google.gson.annotations.SerializedName;
import com.google.gson.annotations.Since;

/**
 * Wire model of manifest.json inside emitter .pstr archives.
 *
 * Versioning follows the same rules as {@link IrRemoteArchive}:
 * immutable format tag + schemaVersion, Gson @Since/@Until for additive fields,
 * structural migrations in {@link IrArchiveMigrations}.
 *
 * R8 full mode safe: @Keep + exact @SerializedName on the class and every field.
 */
@Keep
public final class IrEmitterArchive {
    public static final String FORMAT = "passatizhi-emitter";
    public static final double CURRENT_SCHEMA = 1.0;

    @Keep @SerializedName("format")
    public String format;

    @Keep @SerializedName("schemaVersion")
    public double schemaVersion;

    @Keep @SerializedName("data")
    public Data data;

    @Keep
    public static final class Data {
        @Keep @Since(1.0) @SerializedName("name")
        public String name;

        /** Driver key matching IrDriverFactory.type() / emitters.type. */
        @Keep @Since(1.0) @SerializedName("type")
        public String type;

        /** Driver-specific config object (contains secrets such as Tuya localKey). */
        @Keep @Since(1.0) @SerializedName("config")
        public JsonObject config;
    }
}
