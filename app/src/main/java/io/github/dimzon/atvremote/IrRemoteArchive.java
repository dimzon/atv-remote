/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import androidx.annotation.Keep;
import com.google.gson.annotations.SerializedName;
import com.google.gson.annotations.Since;
import java.util.List;
import java.util.Map;

/**
 * Wire model of manifest.json inside .pstr archives.
 *
 * Versioning: the envelope carries an immutable {@code format} tag and a
 * {@code schemaVersion}. The payload DTOs use Gson {@code @Since}/{@code @Until}
 * together with {@code GsonBuilder.setVersion()} for additive field evolution;
 * structural changes are applied by {@link IrArchiveMigrations}.
 *
 * R8 full mode safe: @Keep + exact @SerializedName on the class and every field.
 */
@Keep
public final class IrRemoteArchive {
    public static final String FORMAT = "passatizhi-remote";
    public static final double CURRENT_SCHEMA = 1.0;
    public static final String PATTERN_ENCODING = "hex-le";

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

        @Keep @Since(1.0) @SerializedName("brand")
        public String brand;

        @Keep @Since(1.0) @SerializedName("model")
        public String model;

        @Keep @Since(1.0) @SerializedName("deviceType")
        public String deviceType;

        @Keep @Since(1.0) @SerializedName("templateId")
        public String templateId;

        @Keep @Since(1.0) @SerializedName("catalogRemoteId")
        public int catalogRemoteId;

        @Keep @Since(1.0) @SerializedName("patternEncoding")
        public String patternEncoding;

        @Keep @Since(1.0) @SerializedName("buttons")
        public Map<String, Signal> buttons;

        /** Custom layout override only; null means "use templateId". */
        @Keep @Since(1.0) @SerializedName("layout")
        public IrSavedLayout layout;

        @Keep @Since(1.0) @SerializedName("pool")
        public List<PoolSignal> pool;
    }

    @Keep
    public static final class Signal {
        @Keep @Since(1.0) @SerializedName("f")
        public int freq;

        @Keep @Since(1.0) @SerializedName("w")
        public int wide;

        /** Raw pattern bytes as lowercase hex, little-endian blob matching IrSignal. */
        @Keep @Since(1.0) @SerializedName("p")
        public String pattern;
    }

    @Keep
    public static final class PoolSignal {
        @Keep @Since(1.0) @SerializedName("f")
        public int freq;

        @Keep @Since(1.0) @SerializedName("w")
        public int wide;

        @Keep @Since(1.0) @SerializedName("p")
        public String pattern;

        @Keep @Since(1.0) @SerializedName("hint")
        public String hint;
    }
}
