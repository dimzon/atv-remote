/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.Test;

public class IrLayoutsTest {
    private static IrLayouts.Variant variant(String id, List<String> keys) {
        List<List<IrLayouts.Slot>> rows = new ArrayList<>();
        List<IrLayouts.Slot> row = new ArrayList<>();
        for (String k : keys) {
            row.add(new IrLayouts.Slot(k, 12 / Math.max(1, keys.size()), false));
        }
        rows.add(row);
        return new IrLayouts.Variant(id, keys, rows);
    }

    @Test
    public void selectsOptimalAcrossAllVariants() {
        IrLayouts.Variant tv = variant("TV-01", Arrays.asList("power", "input", "mute"));
        IrLayouts.Variant avr = variant("AVR-01", Arrays.asList(
                "power", "input", "mute", "vol_up", "vol_down", "play"));
        List<IrLayouts.Variant> all = Arrays.asList(tv, avr);
        Set<String> keys = new HashSet<>(Arrays.asList(
                "power", "input", "mute", "vol_up", "vol_down", "play", "extra1"));
        assertEquals("AVR-01", IrLayouts.selectOptimal(all, keys).id);
    }

    @Test
    public void tieBreaksByFewerMissingKeysThenSmallerTemplate() {
        IrLayouts.Variant big = variant("TV-01", Arrays.asList(
                "power", "input", "mute", "guide", "info"));
        IrLayouts.Variant small = variant("STB-01", Arrays.asList("power", "input", "mute"));
        Set<String> keys = new HashSet<>(Arrays.asList("power", "input", "mute", "x"));
        assertEquals("STB-01", IrLayouts.selectOptimal(
                Arrays.asList(big, small), keys).id);

        IrLayouts.Variant a = variant("TV-02", Arrays.asList("power", "input"));
        IrLayouts.Variant b = variant("DVD-02", Arrays.asList("power", "input"));
        assertEquals("DVD-02", IrLayouts.selectOptimal(Arrays.asList(a, b), keys).id);
    }

    @Test
    public void baselineTemplateKeepsMissingKeysForEditorPlaceholders() {
        IrLayouts.Variant tv = variant("TV-02", Arrays.asList("power", "ok", "back"));
        IrLayouts layouts = new IrLayouts(java.util.Collections.singletonMap(
                "TV", java.util.Collections.singletonList(tv)));
        IrRemote empty = new IrRemote("uid", "name", "", "", "TV",
                new java.util.LinkedHashMap<String, IrSignal>(), "TV-02", 0);
        assertEquals(3, layouts.templateKeys(empty).size());
        IrLayout layout = layouts.baseline(empty);
        assertEquals("power", layout.rows().get(0).cells.get(0).key);
        assertEquals("ok", layout.rows().get(0).cells.get(1).key);
        assertEquals("back", layout.rows().get(0).cells.get(2).key);
    }

    @Test
    public void parsesExactNumericIdOnly() {
        assertEquals(Integer.valueOf(31507), IrCatalog.parseIdQuery(" 31507 "));
        assertNull(IrCatalog.parseIdQuery(""));
        assertNull(IrCatalog.parseIdQuery("0"));
        assertNull(IrCatalog.parseIdQuery("12a"));
        assertNull(IrCatalog.parseIdQuery("999999999999999999"));
        assertNull(IrCatalog.parseIdQuery("Samsung"));
    }
}
