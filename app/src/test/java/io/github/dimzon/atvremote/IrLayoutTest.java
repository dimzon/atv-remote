/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.Test;

public class IrLayoutTest {
    private static IrLayout.Row row(Object... spansAndKeys) {
        IrLayout.Row row = new IrLayout.Row();
        for (int i = 0; i < spansAndKeys.length; i += 2) {
            row.cells.add(new IrLayout.Cell((String) spansAndKeys[i],
                    ((Number) spansAndKeys[i + 1]).intValue()));
        }
        return row;
    }

    private static IrLayout sample() {
        IrLayout layout = new IrLayout();
        layout.rows().add(row("power", 4, "input", 4, "mute", 4));
        layout.rows().add(row("up", 4, null, 4, "down", 4));
        return layout;
    }

    private static String key(IrLayout layout, int r, int c) {
        return layout.rows().get(r).cells.get(c).key;
    }

    private static int span(IrLayout layout, int r, int c) {
        return layout.rows().get(r).cells.get(c).span;
    }

    @Test
    public void swapOccupiedCellsKeepsGeometry() {
        IrLayout l = sample();
        assertTrue(l.moveButton(0, 0, 0, 1));
        assertEquals("input", key(l, 0, 0));
        assertEquals("power", key(l, 0, 1));
        assertEquals(4, span(l, 0, 0));
        assertEquals(4, span(l, 0, 1));
        assertEquals("mute", key(l, 0, 2));
    }

    @Test
    public void moveToEmptyCellTakesCellSpanAndLeavesSourceEmpty() {
        IrLayout l = sample();
        IrLayout.Row src = l.rows().get(1);
        src.cells.get(0).span = 6;
        src.cells.get(1).span = 2;
        src.cells.get(2).span = 4;
        assertTrue(l.moveButton(1, 0, 1, 1));
        assertNull(key(l, 1, 0));
        assertEquals(6, span(l, 1, 0));
        assertEquals("up", key(l, 1, 1));
        assertEquals(2, span(l, 1, 1));
    }

    @Test
    public void moveToSlackAppendsCell() {
        IrLayout l = sample();
        l.rows().get(0).cells.get(2).span = 2; // slack = 2
        assertTrue(l.moveButton(0, 0, 0, 3));
        assertEquals(4, l.rows().get(0).cells.size()); // 3 original + 1 new
        assertNull(key(l, 0, 0));
        assertEquals("power", key(l, 0, 3));
        assertEquals(2, span(l, 0, 3));
        assertEquals(0, l.rows().get(0).slack());
    }

    @Test
    public void placeExtraReplacesOccupantOrFillsEmpty() {
        IrLayout l = sample();
        assertFalse(l.placeExtra("power", 0, 0)); // already placed
        assertTrue(l.placeExtra("freeze", 0, 1));
        assertEquals("freeze", key(l, 0, 1));
        assertTrue(l.placeExtra("mouse", 1, 1));
        assertEquals("mouse", key(l, 1, 1));
        assertEquals(4, span(l, 1, 1));
    }

    @Test
    public void removeButtonKeepsEmptySlot() {
        IrLayout l = sample();
        assertTrue(l.removeButton(0, 2));
        assertNull(key(l, 0, 2));
        assertEquals(4, span(l, 0, 2));
        assertFalse(l.removeButton(0, 2));
    }

    @Test
    public void extraKeysAreUnplacedKeysOnly() {
        IrLayout l = sample();
        Set<String> all = new HashSet<>(Arrays.asList(
                "power", "input", "mute", "up", "down", "freeze", "mouse"));
        List<String> extra = l.extraKeys(all);
        assertEquals(Arrays.asList("freeze", "mouse"), extra);
    }

    @Test
    public void insertEmptyRowHasThreeCellsAndOnlyEmptyCanBeDeleted() {
        IrLayout l = sample();
        l.insertEmptyRowAt(1);
        assertEquals(3, l.rows().size());
        IrLayout.Row inserted = l.rows().get(1);
        assertEquals(3, inserted.cells.size());
        for (IrLayout.Cell c : inserted.cells) {
            assertNull(c.key);
            assertEquals(4, c.span);
        }
        assertTrue(inserted.isEmpty());
        assertFalse(l.removeEmptyRow(0));
        assertTrue(l.removeEmptyRow(1));
        assertEquals(2, l.rows().size());
    }

    @Test
    public void moveRowReordersWholeRow() {
        IrLayout l = sample();
        assertTrue(l.moveRow(0, 1));
        assertEquals("up", key(l, 0, 0));
        assertEquals("power", key(l, 1, 0));
        assertFalse(l.moveRow(1, 1));
        assertTrue(l.moveRowBy(1, -1));
        assertEquals("power", key(l, 0, 0));
    }

    @Test
    public void resizeIncreaseStealsFromRightThenSlackThenLeft() {
        IrLayout l = sample();
        assertTrue(l.resizeCell(0, 0, 1));
        assertEquals(5, span(l, 0, 0));
        assertEquals(3, span(l, 0, 1));
        assertEquals(4, span(l, 0, 2));

        IrLayout.Row r = l.rows().get(1);
        r.cells.get(0).span = 4;
        r.cells.get(1).span = 4;
        r.cells.get(2).span = 4;
        assertTrue(l.resizeCell(1, 0, 1));
        assertEquals(5, span(l, 1, 0));
        assertEquals(3, span(l, 1, 1));

        // Grow the last cell: no right cell -> slack, none -> left donor.
        assertTrue(l.resizeCell(1, 2, 1));
        assertEquals(5, span(l, 1, 2));
        assertEquals(2, span(l, 1, 1));

        // No donor left at all: only column of cell itself cannot grow past 12.
        IrLayout.Row single = l.rows().get(0);
        single.cells.clear();
        single.cells.add(new IrLayout.Cell("only", 12));
        assertFalse(l.resizeCell(0, 0, 1));
        assertEquals(12, span(l, 0, 0));
    }

    @Test
    public void resizeDecreaseGivesToRightOrSlack() {
        IrLayout l = sample();
        assertTrue(l.resizeCell(0, 0, -1));
        assertEquals(3, span(l, 0, 0));
        assertEquals(5, span(l, 0, 1));
        assertEquals(0, l.rows().get(0).slack());

        IrLayout last = sample();
        assertTrue(last.resizeCell(0, 2, -1));
        assertEquals(3, span(last, 0, 2));
        assertEquals(1, last.rows().get(0).slack());

        // Button min span 2, empty slot min span 1.
        IrLayout.Row r = last.rows().get(1);
        r.cells.get(0).span = 4;
        r.cells.get(1).span = 2;
        r.cells.get(2).span = 6;
        assertTrue(last.resizeCell(1, 1, -1));
        assertEquals(1, span(last, 1, 1));
        assertFalse(last.resizeCell(1, 1, -1));
        assertTrue(last.resizeCell(1, 0, -2));
        assertEquals(2, span(last, 1, 0)); // never below min 2 for buttons
        assertFalse(last.resizeCell(1, 0, -1));
    }

    @Test
    public void jsonRoundTripAndSanitize() {
        IrLayout l = sample();
        String json = l.toJson();
        IrLayout back = IrLayout.fromJson(json);
        assertEquals(json, back.toJson());

        IrLayout.Row r = back.rows().get(0);
        r.cells.get(1).span = 7;
        r.cells.get(0).span = 7; // overflow: remaining clamps at 5
        back.rows().get(1).cells.get(2).key = "freeze"; // stale key
        Set<String> valid = new HashSet<>(Arrays.asList("power", "input", "mute", "up", "down"));
        IrLayout clean = IrLayout.fromSaved(back.toSaved(), valid);
        assertEquals("power", key(clean, 0, 0));
        assertEquals(7, span(clean, 0, 0));
        assertEquals("input", key(clean, 0, 1));
        assertEquals(5, span(clean, 0, 1));
        assertEquals(2, clean.rows().get(0).cells.size()); // third cell has no room
        assertEquals("up", key(clean, 1, 0));
        assertNull(key(clean, 1, 2));
        assertEquals(4, span(clean, 1, 2));
    }

    @Test
    public void fromSavedSanitizesBadData() {
        IrSavedLayout saved = new IrSavedLayout();
        List<IrSavedLayout.IrSavedCell> r = new ArrayList<>();
        r.add(new IrSavedLayout.IrSavedCell("power", 8));
        r.add(new IrSavedLayout.IrSavedCell("power", 10)); // duplicate + overflow -> empty 4
        r.add(new IrSavedLayout.IrSavedCell("input", 0)); // skipped
        saved.rows.add(r);
        IrLayout l = IrLayout.fromSaved(saved, null);
        assertEquals(1, l.rows().size());
        assertEquals(2, l.rows().get(0).cells.size());
        assertEquals("power", key(l, 0, 0));
        assertEquals(8, span(l, 0, 0));
        assertNull(key(l, 0, 1));
        assertEquals(4, span(l, 0, 1));
        assertEquals(0, l.rows().get(0).slack());
    }
}
