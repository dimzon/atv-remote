/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import com.google.gson.Gson;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Editable 12-column remote layout: rows of cells (button key or empty slot)
 * with spans. Pure Java so it can be unit-tested without Android.
 */
public final class IrLayout {
    public static final int COLUMNS = 12;
    public static final int MIN_BUTTON_SPAN = 2;
    public static final int MIN_EMPTY_SPAN = 1;
    public static final int EMPTY_ROW_CELLS = 3;
    public static final int EMPTY_ROW_CELL_SPAN = 4;

    public static final class Cell {
        public String key; // null = empty slot
        public int span;

        public Cell(String key, int span) {
            this.key = key;
            this.span = span;
        }

        public boolean hasKey() {
            return key != null && !key.isEmpty();
        }

        public Cell copy() {
            return new Cell(key, span);
        }
    }

    public static final class Row {
        public final List<Cell> cells = new ArrayList<>();

        public Row() {
        }

        public Row(List<Cell> cells) {
            this.cells.addAll(cells);
        }

        public int usedSpan() {
            int sum = 0;
            for (Cell c : cells) {
                sum += c.span;
            }
            return sum;
        }

        public int slack() {
            return Math.max(0, COLUMNS - usedSpan());
        }

        public boolean isEmpty() {
            for (Cell c : cells) {
                if (c.hasKey()) {
                    return false;
                }
            }
            return true;
        }

        public Row copy() {
            Row r = new Row();
            for (Cell c : cells) {
                r.cells.add(c.copy());
            }
            return r;
        }

        public static Row empty() {
            Row r = new Row();
            for (int i = 0; i < EMPTY_ROW_CELLS; i++) {
                r.cells.add(new Cell(null, EMPTY_ROW_CELL_SPAN));
            }
            return r;
        }
    }

    private final List<Row> rows = new ArrayList<>();

    public IrLayout() {
    }

    public List<Row> rows() {
        return rows;
    }

    public IrLayout copy() {
        IrLayout out = new IrLayout();
        for (Row r : rows) {
            out.rows.add(r.copy());
        }
        return out;
    }

    public Set<String> placedKeys() {
        Set<String> placed = new HashSet<>();
        for (Row r : rows) {
            for (Cell c : r.cells) {
                if (c.hasKey()) {
                    placed.add(c.key);
                }
            }
        }
        return placed;
    }

    /** Keys of the remote that are not placed in the grid, sorted. */
    public List<String> extraKeys(Set<String> allKeys) {
        Set<String> placed = placedKeys();
        List<String> extra = new ArrayList<>();
        for (String key : allKeys) {
            if (!placed.contains(key)) {
                extra.add(key);
            }
        }
        Collections.sort(extra);
        return extra;
    }

    /**
     * Removes unknown/duplicate keys preserving cell geometry, and clamps spans.
     */
    public void sanitize(Set<String> validKeys) {
        Set<String> seen = new HashSet<>();
        for (Row row : rows) {
            List<Cell> clean = new ArrayList<>();
            int remaining = COLUMNS;
            for (Cell cell : row.cells) {
                if (cell.span < 1 || remaining <= 0) {
                    continue;
                }
                int span = Math.min(cell.span, remaining);
                String key = cell.key;
                if (key != null) {
                    if (key.isEmpty() || !validKeys.contains(key) || !seen.add(key)) {
                        key = null;
                    }
                }
                clean.add(new Cell(key, span));
                remaining -= span;
            }
            if (clean.isEmpty()) {
                clean.addAll(Row.empty().cells);
            }
            row.cells.clear();
            row.cells.addAll(clean);
        }
    }

    /**
     * Sanitizes raw JSON data (no remote key filter): spans, duplicates, empty rows.
     */
    public static IrLayout fromJson(String json) {
        if (json == null || json.isEmpty()) {
            return null;
        }
        try {
            IrSavedLayout saved = new Gson().fromJson(json, IrSavedLayout.class);
            if (saved == null) {
                return null;
            }
            return fromSaved(saved, null);
        } catch (RuntimeException e) {
            return null;
        }
    }

    public String toJson() {
        return new Gson().toJson(toSaved());
    }

    public IrSavedLayout toSaved() {
        IrSavedLayout saved = new IrSavedLayout();
        for (Row r : rows) {
            List<IrSavedLayout.IrSavedCell> row = new ArrayList<>();
            for (Cell c : r.cells) {
                row.add(new IrSavedLayout.IrSavedCell(c.hasKey() ? c.key : null, c.span));
            }
            saved.rows.add(row);
        }
        return saved;
    }

    public static IrLayout fromSaved(IrSavedLayout saved, Set<String> validKeys) {
        IrLayout out = new IrLayout();
        if (saved == null || saved.rows == null) {
            return out;
        }
        Set<String> seen = new HashSet<>();
        for (List<IrSavedLayout.IrSavedCell> savedRow : saved.rows) {
            Row row = new Row();
            int remaining = COLUMNS;
            if (savedRow != null) {
                for (IrSavedLayout.IrSavedCell sc : savedRow) {
                    if (sc == null || sc.span < 1 || remaining <= 0) {
                        continue;
                    }
                    int span = Math.min(sc.span, remaining);
                    String key = sc.key == null ? null : sc.key;
                    if (key != null && key.isEmpty()) {
                        key = null;
                    }
                    if (key != null) {
                        if (validKeys != null && !validKeys.contains(key)) {
                            key = null;
                        } else if (!seen.add(key)) {
                            key = null;
                        }
                    }
                    row.cells.add(new Cell(key, span));
                    remaining -= span;
                }
            }
            if (row.cells.isEmpty()) {
                row.cells.addAll(Row.empty().cells);
            }
            out.rows.add(row);
        }
        return out;
    }

    // ---- Editing operations -------------------------------------------------

    public static int minSpan(Cell cell) {
        return cell.hasKey() ? MIN_BUTTON_SPAN : MIN_EMPTY_SPAN;
    }

    public void insertEmptyRowAt(int index) {
        int at = Math.max(0, Math.min(index, rows.size()));
        rows.add(at, Row.empty());
    }

    public void appendEmptyRow() {
        rows.add(Row.empty());
    }

    /** Deletes a row only if it has no buttons. */
    public boolean removeEmptyRow(int index) {
        if (index < 0 || index >= rows.size()) {
            return false;
        }
        if (!rows.get(index).isEmpty()) {
            return false;
        }
        rows.remove(index);
        return true;
    }

    /** Moves row {@code from} to final index {@code to}. */
    public boolean moveRow(int from, int to) {
        if (from < 0 || from >= rows.size()) {
            return false;
        }
        int target = Math.max(0, Math.min(to, rows.size() - 1));
        if (target == from) {
            return false;
        }
        Row row = rows.remove(from);
        rows.add(target, row);
        return true;
    }

    public boolean moveRowBy(int index, int delta) {
        int target = index + delta;
        if (index < 0 || index >= rows.size() || target < 0 || target >= rows.size()) {
            return false;
        }
        return moveRow(index, target);
    }

    /**
     * Moves a grid button onto a grid cell (occupied -> swap keys; empty -> fills
     * the cell with its width) or onto the row's trailing slack (cell == cells.size()).
     */
    public boolean moveButton(int fromRow, int fromCell, int toRow, int toCell) {
        if (fromRow < 0 || fromRow >= rows.size() || toRow < 0 || toRow >= rows.size()) {
            return false;
        }
        Row srcRow = rows.get(fromRow);
        Row dstRow = rows.get(toRow);
        if (fromCell < 0 || fromCell >= srcRow.cells.size()) {
            return false;
        }
        Cell src = srcRow.cells.get(fromCell);
        if (!src.hasKey() || (fromRow == toRow && fromCell == toCell)) {
            return false;
        }
        if (toCell == dstRow.cells.size()) {
            int slack = dstRow.slack();
            if (slack < MIN_BUTTON_SPAN) {
                return false;
            }
            dstRow.cells.add(new Cell(src.key, slack));
            src.key = null;
            return true;
        }
        if (toCell < 0 || toCell > dstRow.cells.size()) {
            return false;
        }
        Cell dst = dstRow.cells.get(toCell);
        if (dst.hasKey()) {
            String tmp = dst.key;
            dst.key = src.key;
            src.key = tmp;
        } else {
            dst.key = src.key;
            src.key = null;
        }
        return true;
    }

    /**
     * Places a button from the "More" bucket into a grid cell (replacing the
     * occupant, which returns to "More") or into trailing slack.
     */
    public boolean placeExtra(String key, int toRow, int toCell) {
        if (key == null || key.isEmpty() || placedKeys().contains(key)) {
            return false;
        }
        if (toRow < 0 || toRow >= rows.size()) {
            return false;
        }
        Row row = rows.get(toRow);
        if (toCell == row.cells.size()) {
            int slack = row.slack();
            if (slack < MIN_BUTTON_SPAN) {
                return false;
            }
            row.cells.add(new Cell(key, slack));
            return true;
        }
        if (toCell < 0 || toCell > row.cells.size()) {
            return false;
        }
        row.cells.get(toCell).key = key;
        return true;
    }

    /** Removes a button from the grid (it stays in the remote's "More" bucket). */
    public boolean removeButton(int rowIdx, int cellIdx) {
        if (rowIdx < 0 || rowIdx >= rows.size()) {
            return false;
        }
        Row row = rows.get(rowIdx);
        if (cellIdx < 0 || cellIdx >= row.cells.size()) {
            return false;
        }
        Cell cell = row.cells.get(cellIdx);
        if (!cell.hasKey()) {
            return false;
        }
        cell.key = null;
        return true;
    }

    public boolean resizeCell(int rowIdx, int cellIdx, int delta) {
        if (rowIdx < 0 || rowIdx >= rows.size() || delta == 0) {
            return false;
        }
        Row row = rows.get(rowIdx);
        if (cellIdx < 0 || cellIdx >= row.cells.size()) {
            return false;
        }
        boolean changed = false;
        int dir = delta > 0 ? 1 : -1;
        for (int i = 0; i < Math.abs(delta); i++) {
            if (!resizeOne(row, cellIdx, dir)) {
                break;
            }
            changed = true;
        }
        return changed;
    }

    private static boolean resizeOne(Row row, int cellIdx, int dir) {
        Cell cell = row.cells.get(cellIdx);
        if (dir > 0) {
            if (cell.span >= COLUMNS) {
                return false;
            }
            for (int i = cellIdx + 1; i < row.cells.size(); i++) {
                Cell donor = row.cells.get(i);
                if (donor.span > minSpan(donor)) {
                    donor.span--;
                    cell.span++;
                    return true;
                }
            }
            if (row.slack() > 0) {
                cell.span++;
                return true;
            }
            for (int i = cellIdx - 1; i >= 0; i--) {
                Cell donor = row.cells.get(i);
                if (donor.span > minSpan(donor)) {
                    donor.span--;
                    cell.span++;
                    return true;
                }
            }
            return false;
        }
        if (cell.span <= minSpan(cell)) {
            return false;
        }
        cell.span--;
        if (cellIdx + 1 < row.cells.size()) {
            row.cells.get(cellIdx + 1).span++;
        }
        return true;
    }
}
