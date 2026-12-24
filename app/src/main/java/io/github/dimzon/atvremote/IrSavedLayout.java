/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import androidx.annotation.Keep;
import com.google.gson.annotations.SerializedName;
import java.util.ArrayList;
import java.util.List;

/**
 * Persisted per-remote layout override (stored as JSON in ir_layouts).
 * R8 full mode safe: @Keep + exact @SerializedName on the class and every field.
 */
@Keep
public final class IrSavedLayout {
    @Keep @SerializedName("rows") public List<List<IrSavedCell>> rows;

    public IrSavedLayout() {
        rows = new ArrayList<>();
    }

    @Keep
    public static final class IrSavedCell {
        @Keep @SerializedName("key") public String key;
        @Keep @SerializedName("span") public int span;

        public IrSavedCell() {
        }

        public IrSavedCell(String key, int span) {
            this.key = key;
            this.span = span;
        }
    }
}
