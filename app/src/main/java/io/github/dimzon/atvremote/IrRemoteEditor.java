/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * WYSIWYG editor for a saved remote's full layout: long-press drag buttons
 * (swap/move/to "More"), drag whole rows by the gutter handle, resize width
 * via the right edge or +/- panel, insert/delete empty rows.
 */
final class IrRemoteEditor {
    interface Listener {
        void onLayoutChanged(IrLayout layout);
        void onSelectionChanged();
        void onButtonRemoved(String key);
        void onButtonsRestored(Map<String, IrSignal> buttons);
        void onLearnRequested(String key);
    }

    private static final class Snapshot {
        final IrLayout layout;
        final LinkedHashMap<String, IrSignal> buttons;

        Snapshot(IrLayout layout, Map<String, IrSignal> buttons) {
            this.layout = layout;
            this.buttons = new LinkedHashMap<>(buttons);
        }
    }

    private static final int HISTORY_LIMIT = 30;
    private final ArrayDeque<Snapshot> undoStack = new ArrayDeque<>();
    private final ArrayDeque<Snapshot> redoStack = new ArrayDeque<>();

    private static final long LONG_PRESS_MS = 320;
    private static final int TARGET_NONE = 0;
    private static final int TARGET_CELL = 1;
    private static final int TARGET_EXTRA = 2;
    private static final int DRAG_NONE = 0;
    private static final int DRAG_BUTTON = 1;
    private static final int DRAG_ROW = 2;

    private final Activity activity;
    private final ScrollView scroll;
    private final LinearLayout container;
    private final FrameLayout overlayHost;
    private final IrRemote remote;
    private final Listener listener;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final int touchSlop;
    private IrLayout layout;

    private final List<View> rowWraps = new ArrayList<>();
    private final List<LinearLayout> rowInners = new ArrayList<>();
    private final List<List<View>> cellViews = new ArrayList<>();
    private final List<View> slackViews = new ArrayList<>();
    private View extraSection;

    private int selectedRow = -1;
    private int selectedCell = -1;
    private String placingKey;
    private View decorBorder;
    private View decorHandle;

    // Drag state (button or row)
    private int dragKind = DRAG_NONE;
    private int dragRow = -1;
    private int dragCell = -1;
    private String dragExtraKey;
    private View dragSourceView;
    private float lastRawX;
    private float lastRawY;
    private int dragTargetType = TARGET_NONE;
    private int targetRow = -1;
    private int targetCell = -1;
    private int rowInsertIndex = 0;
    private View ghostView;
    private int ghostWidth;
    private int ghostHeight;
    private View highlightView;
    private View lineView;

    private final Runnable autoScrollRunnable = new Runnable() {
        @Override
        public void run() {
            if (dragKind == DRAG_NONE) {
                return;
            }
            int[] loc = new int[2];
            scroll.getLocationOnScreen(loc);
            int top = loc[1];
            int bottom = top + scroll.getHeight();
            int edge = dp(56);
            int dy = 0;
            if (lastRawY < top + edge) {
                float f = (top + edge - lastRawY) / (float) edge;
                dy = -Math.max(dp(2), Math.round(f * dp(18)));
            } else if (lastRawY > bottom - edge) {
                float f = (lastRawY - (bottom - edge)) / (float) edge;
                dy = Math.max(dp(2), Math.round(f * dp(18)));
            }
            if (dy != 0) {
                int before = scroll.getScrollY();
                scroll.scrollBy(0, dy);
                if (scroll.getScrollY() != before) {
                    if (dragKind == DRAG_BUTTON) {
                        updateButtonDragTarget(lastRawX, lastRawY);
                    } else if (dragKind == DRAG_ROW) {
                        updateRowDragTarget(lastRawX, lastRawY);
                    }
                }
            }
            handler.postDelayed(this, 16);
        }
    };

    IrRemoteEditor(Activity activity, ScrollView scroll, LinearLayout container,
                   FrameLayout overlayHost, IrRemote remote, IrLayout layout,
                   Listener listener) {
        this.activity = activity;
        this.scroll = scroll;
        this.container = container;
        this.overlayHost = overlayHost;
        this.remote = remote;
        this.layout = layout;
        this.listener = listener;
        touchSlop = ViewConfiguration.get(activity).getScaledTouchSlop();
    }

    IrLayout layout() {
        return layout;
    }

    private Snapshot capture() {
        return new Snapshot(layout.copy(), remote.buttons);
    }

    private void pushUndo(Snapshot snapshot) {
        undoStack.push(snapshot);
        while (undoStack.size() > HISTORY_LIMIT) {
            undoStack.removeLast();
        }
        redoStack.clear();
    }

    boolean canUndo() {
        return !undoStack.isEmpty();
    }

    boolean canRedo() {
        return !redoStack.isEmpty();
    }

    void undo() {
        if (undoStack.isEmpty()) {
            return;
        }
        redoStack.push(capture());
        restore(undoStack.pop());
    }

    void redo() {
        if (redoStack.isEmpty()) {
            return;
        }
        undoStack.push(capture());
        restore(redoStack.pop());
    }

    private void restore(Snapshot snapshot) {
        cleanupDrag();
        layout = snapshot.layout.copy();
        remote.buttons.clear();
        remote.buttons.putAll(snapshot.buttons);
        selectedRow = -1;
        selectedCell = -1;
        placingKey = null;
        listener.onLayoutChanged(layout);
        listener.onButtonsRestored(remote.buttons);
        render();
        listener.onSelectionChanged();
    }

    void resetLayout(IrLayout baseline) {
        Snapshot before = capture();
        cleanupDrag();
        pushUndo(before);
        layout = baseline.copy();
        selectedRow = -1;
        selectedCell = -1;
        placingKey = null;
        listener.onLayoutChanged(layout);
        render();
        listener.onSelectionChanged();
    }

    boolean isPlacing() {
        return placingKey != null;
    }

    String placingKey() {
        return placingKey;
    }

    void beginPlacement(String key) {
        if (key == null || key.isEmpty()) {
            return;
        }
        placingKey = key;
        selectedRow = -1;
        selectedCell = -1;
        cleanupDrag();
        render();
        scroll.scrollTo(0, 0);
        listener.onSelectionChanged();
    }

    void cancelPlacement() {
        if (placingKey == null) {
            return;
        }
        placingKey = null;
        render();
        listener.onSelectionChanged();
    }

    private void placeAt(int row, int cell) {
        if (placingKey == null || row < 0 || cell < 0) {
            return;
        }
        Snapshot before = capture();
        if (layout.placeExtra(placingKey, row, cell)) {
            pushUndo(before);
            placingKey = null;
            selectedRow = row;
            selectedCell = cell;
            listener.onLayoutChanged(layout);
            render();
            listener.onSelectionChanged();
        }
    }

    void dispose() {
        handler.removeCallbacksAndMessages(null);
        placingKey = null;
        cleanupDrag();
        removeOverlay(ghostView);
        ghostView = null;
        removeOverlay(highlightView);
        highlightView = null;
        removeOverlay(lineView);
        lineView = null;
        container.removeAllViews();
        rowWraps.clear();
        rowInners.clear();
        cellViews.clear();
        slackViews.clear();
        extraSection = null;
    }

    private void removeOverlay(View v) {
        if (v == null) {
            return;
        }
        ViewParent parent = v.getParent();
        if (parent instanceof ViewGroup) {
            ((ViewGroup) parent).removeView(v);
        }
    }

    // ---- Selection ----------------------------------------------------------

    boolean hasRowSelection() {
        return selectedRow >= 0 && selectedRow < layout.rows().size();
    }

    boolean hasCellSelection() {
        if (!hasRowSelection() || selectedCell < 0) {
            return false;
        }
        IrLayout.Row row = layout.rows().get(selectedRow);
        return selectedCell < row.cells.size() && row.cells.get(selectedCell).hasKey();
    }

    int selectedRow() {
        return selectedRow;
    }

    int selectedCell() {
        return selectedCell;
    }

    String selectedKey() {
        if (!hasCellSelection()) {
            return null;
        }
        return layout.rows().get(selectedRow).cells.get(selectedCell).key;
    }

    boolean isSelectedRowEmpty() {
        return hasRowSelection() && layout.rows().get(selectedRow).isEmpty();
    }

    private void setSelection(int row, int cell) {
        selectedRow = row;
        selectedCell = cell;
        updateSelectionVisuals();
        listener.onSelectionChanged();
    }

    private void selectRow(int row) {
        if (row < 0 || row >= layout.rows().size()) {
            return;
        }
        setSelection(row, -1);
    }

    private void selectCell(int row, int cell) {
        if (row < 0 || row >= layout.rows().size()) {
            return;
        }
        IrLayout.Row r = layout.rows().get(row);
        if (cell < 0 || cell >= r.cells.size() || !r.cells.get(cell).hasKey()) {
            selectRow(row);
            return;
        }
        setSelection(row, cell);
    }

    private void normalizeSelection() {
        if (selectedRow < 0 || selectedRow >= layout.rows().size()) {
            selectedRow = -1;
            selectedCell = -1;
            return;
        }
        if (selectedCell >= 0) {
            IrLayout.Row row = layout.rows().get(selectedRow);
            if (selectedCell >= row.cells.size() || !row.cells.get(selectedCell).hasKey()) {
                selectedCell = -1;
            }
        }
    }

    private void updateSelectionVisuals() {
        for (int r = 0; r < rowWraps.size(); r++) {
            rowWraps.get(r).setBackgroundResource(
                    r == selectedRow ? R.drawable.ir_edit_row_selected : 0);
        }
        removeDecorations();
        if (hasCellSelection() && selectedRow < cellViews.size()
                && selectedCell < cellViews.get(selectedRow).size()) {
            decorateCell(cellViews.get(selectedRow).get(selectedCell),
                    selectedRow, selectedCell);
        }
    }

    private void removeDecorations() {
        removeOverlay(decorBorder);
        removeOverlay(decorHandle);
        decorBorder = null;
        decorHandle = null;
    }

    private void decorateCell(View cellView, int row, int cell) {
        if (!(cellView instanceof FrameLayout) || !(cellView.getParent() instanceof ViewGroup)) {
            return;
        }
        FrameLayout wrapper = (FrameLayout) cellView;
        View border = new View(activity);
        border.setBackgroundResource(R.drawable.ir_edit_selected_chip);
        border.setClickable(false);
        wrapper.addView(border,
                new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT));
        decorBorder = border;

        View handle = new View(activity);
        handle.setBackgroundResource(R.drawable.ir_edit_width_handle);
        handle.setContentDescription(activity.getString(R.string.ir_editor_width_handle));
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(dp(12),
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.END | Gravity.CENTER_VERTICAL);
        hlp.rightMargin = dp(2);
        handle.setLayoutParams(hlp);
        handle.setOnTouchListener(new WidthTouch(row, cell));
        wrapper.addView(handle);
        decorHandle = handle;
    }

    // ---- Render -------------------------------------------------------------

    void render() {
        handler.removeCallbacksAndMessages(null);
        cleanupDragKeepSelection();
        container.removeAllViews();
        decorBorder = null;
        decorHandle = null;
        rowWraps.clear();
        rowInners.clear();
        cellViews.clear();
        slackViews.clear();
        extraSection = null;
        normalizeSelection();

        TextView hint = new TextView(activity);
        boolean hasMissing = false;
        for (IrLayout.Row row : layout.rows()) {
            for (IrLayout.Cell cell : row.cells) {
                if (cell.hasKey() && !remote.has(cell.key)) {
                    hasMissing = true;
                    break;
                }
            }
            if (hasMissing) {
                break;
            }
        }
        if (placingKey != null) {
            hint.setText(activity.getString(R.string.ir_editor_place_hint,
                    IrRemoteActivity.labelFor(placingKey)));
        } else if (hasMissing) {
            hint.setText(R.string.ir_editor_hint_missing);
        } else {
            hint.setText(R.string.ir_editor_hint);
        }
        hint.setTextColor(0xFFB0BEC5);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(dp(8), dp(2), dp(8), dp(12));
        container.addView(hint, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        for (int r = 0; r < layout.rows().size(); r++) {
            IrLayout.Row row = layout.rows().get(r);
            LinearLayout rowWrap = new LinearLayout(activity);
            rowWrap.setOrientation(LinearLayout.HORIZONTAL);
            rowWrap.setBaselineAligned(false);
            LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            wlp.bottomMargin = dp(4);

            TextView handle = new TextView(activity);
            handle.setText("\u22EE\u22EE");
            handle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            handle.setTextColor(0xFFB0BEC5);
            handle.setGravity(Gravity.CENTER);
            handle.setContentDescription(activity.getString(R.string.ir_editor_row_handle));
            handle.setOnTouchListener(new RowHandleTouch(r));
            rowWrap.addView(handle, new LinearLayout.LayoutParams(dp(24), dp(50)));

            LinearLayout rowInner = new LinearLayout(activity);
            rowInner.setOrientation(LinearLayout.HORIZONTAL);
            rowInner.setBaselineAligned(false);
            rowInner.setWeightSum(IrLayout.COLUMNS);
            rowWrap.addView(rowInner, new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            List<View> rowCellViews = new ArrayList<>();
            for (int c = 0; c < row.cells.size(); c++) {
                IrLayout.Cell cell = row.cells.get(c);
                View cellView = createCellView(r, c, cell);
                rowInner.addView(cellView, cellParams(cell.span));
                rowCellViews.add(cellView);
            }
            View slack = createSlackView(r, row);
            rowInner.addView(slack, cellParams(row.slack()));
            slackViews.add(slack);

            cellViews.add(rowCellViews);
            rowInners.add(rowInner);
            rowWraps.add(rowWrap);
            container.addView(rowWrap, wlp);
        }

        buildExtraSection();
        updateSelectionVisuals();
    }

    private LinearLayout.LayoutParams cellParams(int span) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(50), Math.max(0, span));
        lp.setMarginStart(dp(2));
        lp.setMarginEnd(dp(2));
        return lp;
    }

    private View createCellView(int row, int cell, IrLayout.Cell layoutCell) {
        FrameLayout wrapper = new FrameLayout(activity);
        String key = layoutCell.hasKey() ? layoutCell.key : null;
        if (key != null) {
            Button b = remote.has(key) ? editButton(key) : missingButton(key);
            wrapper.addView(b, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            wrapper.setOnTouchListener(new CellTouch(row, cell, key, wrapper));
        } else {
            TextView empty = new TextView(activity);
            empty.setText("+");
            empty.setGravity(Gravity.CENTER);
            empty.setTextColor(0x59FFFFFF);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
            empty.setBackgroundResource(R.drawable.ir_edit_empty_cell);
            empty.setContentDescription(activity.getString(R.string.ir_editor_empty_cell));
            empty.setClickable(false);
            wrapper.addView(empty, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            wrapper.setOnTouchListener(new CellTouch(row, cell, null, wrapper));
        }
        return wrapper;
    }

    private View createSlackView(int row, IrLayout.Row layoutRow) {
        TextView view = new TextView(activity);
        view.setText("+");
        view.setGravity(Gravity.CENTER);
        view.setTextColor(0x59FFFFFF);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        view.setBackgroundResource(R.drawable.ir_edit_empty_cell);
        view.setContentDescription(activity.getString(R.string.ir_editor_empty_cell));
        view.setVisibility(layoutRow.slack() > 0 ? View.VISIBLE : View.GONE);
        view.setOnTouchListener(new CellTouch(row, -1, null, view));
        return view;
    }

    private Button editButton(String key) {
        Button b = new Button(activity);
        IrRemoteActivity.styleKeyButton(b, key);
        b.setBackgroundResource(R.drawable.glass_outline_chip);
        b.setPadding(dp(2), 0, dp(2), 0);
        b.setClickable(false);
        b.setFocusable(false);
        return b;
    }

    private Button missingButton(String key) {
        Button b = new Button(activity);
        IrRemoteActivity.styleKeyButton(b, key);
        b.setTextColor(activity.getColor(R.color.color_danger));
        b.setBackgroundResource(R.drawable.ir_learn_missing_chip);
        b.setPadding(dp(2), 0, dp(2), 0);
        b.setClickable(false);
        b.setFocusable(false);
        return b;
    }

    private void buildExtraSection() {
        LinearLayout section = new LinearLayout(activity);
        section.setOrientation(LinearLayout.VERTICAL);
        section.setPadding(0, dp(12), 0, dp(6));

        TextView header = new TextView(activity);
        header.setText(R.string.ir_extra_buttons);
        header.setTextColor(0xFFB0BEC5);
        header.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        header.setGravity(Gravity.CENTER);
        header.setPadding(0, dp(4), 0, dp(4));
        section.addView(header, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        List<String> extra = layout.extraKeys(remote.buttons.keySet());
        if (extra.isEmpty()) {
            TextView dropHint = new TextView(activity);
            dropHint.setText(R.string.ir_editor_extra_drop_hint);
            dropHint.setTextColor(0x99B0BEC5);
            dropHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            dropHint.setGravity(Gravity.CENTER);
            dropHint.setBackgroundResource(R.drawable.ir_edit_empty_cell);
            dropHint.setPadding(dp(6), dp(4), dp(6), dp(4));
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(50));
            dlp.setMarginStart(dp(2));
            dlp.setMarginEnd(dp(2));
            section.addView(dropHint, dlp);
        } else {
            int i = 0;
            while (i < extra.size()) {
                int remaining = extra.size() - i;
                int count = Math.min(3, remaining);
                LinearLayout row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setBaselineAligned(false);
                row.setWeightSum(IrLayout.COLUMNS);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT);
                rlp.bottomMargin = dp(4);
                int used = 0;
                for (int k = 0; k < count; k++) {
                    String key = extra.get(i + k);
                    int span = 4;
                    if (k == count - 1 && count < 3) {
                        span = IrLayout.COLUMNS - used;
                    }
                    FrameLayout chip = new FrameLayout(activity);
                    Button b = editButton(key);
                    b.setText(IrRemoteActivity.labelFor(key));
                    chip.addView(b, new FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            FrameLayout.LayoutParams.MATCH_PARENT));
                    chip.setOnTouchListener(new CellTouch(-1, -1, key, chip));
                    row.addView(chip, cellParams(span));
                    used += span;
                }
                section.addView(row, rlp);
                i += count;
            }
        }
        extraSection = section;
        container.addView(section, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    // ---- Panel-driven operations -------------------------------------------

    void resizeSelected(int delta) {
        if (!hasCellSelection()) {
            return;
        }
        Snapshot before = capture();
        if (layout.resizeCell(selectedRow, selectedCell, delta)) {
            pushUndo(before);
            persistAndRender();
        }
    }

    void removeSelectedToExtra() {
        if (!hasCellSelection()) {
            return;
        }
        Snapshot before = capture();
        if (layout.removeButton(selectedRow, selectedCell)) {
            pushUndo(before);
            selectedCell = -1;
            persistAndRender();
        }
    }

    /** Удаляет выбранную кнопку из пульта целиком (кнопка и сигнал). */
    void removeSelectedButton() {
        if (!hasCellSelection()) {
            return;
        }
        IrLayout.Row row = layout.rows().get(selectedRow);
        String key = row.cells.get(selectedCell).key;
        if (key == null || !remote.buttons.containsKey(key)) {
            return;
        }
        Snapshot before = capture();
        remote.buttons.remove(key);
        layout.rows().get(selectedRow).cells.get(selectedCell).key = null;
        selectedCell = -1;
        pushUndo(before);
        listener.onButtonRemoved(key);
        listener.onLayoutChanged(layout);
        render();
        listener.onSelectionChanged();
    }

    /** Список ключей шаблона, у которых ещё нет выученного сигнала (по порядку в раскладке). */
    List<String> missingKeys() {
        List<String> out = new ArrayList<>();
        for (IrLayout.Row row : layout.rows()) {
            for (IrLayout.Cell cell : row.cells) {
                if (cell.hasKey() && !remote.has(cell.key) && !out.contains(cell.key)) {
                    out.add(cell.key);
                }
            }
        }
        return out;
    }

    /** Записывает выученный сигнал в кнопку; placeholder остаётся на своём месте. */
    void applyLearnedSignal(String key, IrSignal signal) {
        if (key == null || key.isEmpty() || signal == null) {
            return;
        }
        Snapshot before = capture();
        remote.buttons.put(key, signal);
        pushUndo(before);
        selectedRow = -1;
        selectedCell = -1;
        for (int r = 0; r < layout.rows().size(); r++) {
            List<IrLayout.Cell> cells = layout.rows().get(r).cells;
            for (int c = 0; c < cells.size(); c++) {
                if (key.equals(cells.get(c).key)) {
                    selectedRow = r;
                    selectedCell = c;
                    break;
                }
            }
            if (selectedCell >= 0) {
                break;
            }
        }
        listener.onLayoutChanged(layout);
        listener.onButtonsRestored(remote.buttons);
        render();
        listener.onSelectionChanged();
    }

    /** Записывает пакетно выученные сигналы одним шагом Undo. */
    void applyLearnedSignals(Map<String, IrSignal> signals) {
        if (signals == null || signals.isEmpty()) {
            return;
        }
        Snapshot before = capture();
        remote.buttons.putAll(signals);
        pushUndo(before);
        selectedRow = -1;
        selectedCell = -1;
        listener.onLayoutChanged(layout);
        listener.onButtonsRestored(remote.buttons);
        render();
        listener.onSelectionChanged();
    }

    void insertRowAfterSelected() {
        Snapshot before = capture();
        if (hasRowSelection()) {
            layout.insertEmptyRowAt(selectedRow + 1);
            selectedRow = selectedRow + 1;
            selectedCell = -1;
        } else {
            layout.appendEmptyRow();
            selectedRow = layout.rows().size() - 1;
            selectedCell = -1;
        }
        pushUndo(before);
        persistAndRender();
    }

    void moveSelectedRowBy(int delta) {
        if (!hasRowSelection()) {
            return;
        }
        int from = selectedRow;
        Snapshot before = capture();
        if (layout.moveRowBy(from, delta)) {
            pushUndo(before);
            selectedRow = from + delta;
            selectedCell = -1;
            persistAndRender();
        }
    }

    void deleteSelectedRow() {
        if (!hasRowSelection()) {
            return;
        }
        Snapshot before = capture();
        if (layout.removeEmptyRow(selectedRow)) {
            pushUndo(before);
            selectedRow = -1;
            selectedCell = -1;
            persistAndRender();
        }
    }

    private void persistAndRender() {
        listener.onLayoutChanged(layout);
        render();
        listener.onSelectionChanged();
    }

    // ---- Row handle ---------------------------------------------------------

    private final class RowHandleTouch implements View.OnTouchListener {
        private final int row;
        private float downX;
        private float downY;
        private boolean active;

        RowHandleTouch(int row) {
            this.row = row;
        }

        @Override
        public boolean onTouch(View v, MotionEvent ev) {
            if (placingKey != null) {
                return true;
            }
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = lastRawX = ev.getRawX();
                    downY = lastRawY = ev.getRawY();
                    active = false;
                    if (v.getParent() != null) {
                        v.getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    selectRow(row);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    lastRawX = ev.getRawX();
                    lastRawY = ev.getRawY();
                    if (!active) {
                        float dy = Math.abs(lastRawY - downY);
                        float dx = Math.abs(lastRawX - downX);
                        if (dy > touchSlop && dy >= dx) {
                            active = true;
                            startRowDrag(row, v, lastRawX, lastRawY);
                        }
                    } else {
                        updateRowDragTarget(lastRawX, lastRawY);
                        positionGhost(lastRawX, lastRawY, true);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    lastRawX = ev.getRawX();
                    lastRawY = ev.getRawY();
                    if (active) {
                        finishRowDrag(lastRawX, lastRawY, true);
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    if (active) {
                        cleanupDrag();
                    }
                    return true;
                default:
                    return true;
            }
        }
    }

    // ---- Cell / extra chip touch -------------------------------------------

    private final class CellTouch implements View.OnTouchListener {
        private final int row;
        private final int cell;
        private final String key;
        private final View sourceView;
        private final boolean draggable;
        private float downX;
        private float downY;
        private boolean moved;
        private boolean active;
        private boolean pending;
        private final Runnable longPress = new Runnable() {
            @Override
            public void run() {
                if (!pending || moved || active) {
                    return;
                }
                pending = false;
                if (sourceView.getParent() != null) {
                    sourceView.getParent().requestDisallowInterceptTouchEvent(true);
                }
                sourceView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                startButtonDrag(row, cell, key, sourceView, lastRawX, lastRawY);
                active = true;
            }
        };

        CellTouch(int row, int cell, String key, View sourceView) {
            this.row = row;
            this.cell = cell;
            this.key = key;
            this.sourceView = sourceView;
            draggable = key != null && remote.has(key);
        }

        private void cancelPending() {
            pending = false;
            handler.removeCallbacks(longPress);
        }

        @Override
        public boolean onTouch(View v, MotionEvent ev) {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = lastRawX = ev.getRawX();
                    downY = lastRawY = ev.getRawY();
                    moved = false;
                    active = false;
                    pending = placingKey == null && draggable;
                    if (pending) {
                        handler.postDelayed(longPress, LONG_PRESS_MS);
                    }
                    return true;
                case MotionEvent.ACTION_MOVE:
                    lastRawX = ev.getRawX();
                    lastRawY = ev.getRawY();
                    if (placingKey != null) {
                        return true;
                    }
                    if (!active) {
                        float dx = lastRawX - downX;
                        float dy = lastRawY - downY;
                        if (dx * dx + dy * dy > touchSlop * touchSlop) {
                            moved = true;
                            cancelPending();
                        }
                    } else {
                        updateButtonDragTarget(lastRawX, lastRawY);
                        positionGhost(lastRawX, lastRawY, false);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    lastRawX = ev.getRawX();
                    lastRawY = ev.getRawY();
                    cancelPending();
                    if (active) {
                        finishButtonDrag(lastRawX, lastRawY, true);
                    } else if (!moved) {
                        if (placingKey != null) {
                            if (row >= 0 && cell >= 0) {
                                placeAt(row, cell);
                            }
                        } else if (key != null && remote.has(key)) {
                            if (row >= 0) {
                                selectCell(row, cell);
                            }
                        } else if (key != null) {
                            listener.onLearnRequested(key);
                        } else if (row >= 0) {
                            selectRow(row);
                        }
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    cancelPending();
                    if (active) {
                        finishButtonDrag(lastRawX, lastRawY, false);
                    }
                    return true;
                default:
                    return true;
            }
        }
    }

    // ---- Width edge drag ----------------------------------------------------

    private final class WidthTouch implements View.OnTouchListener {
        private final int row;
        private final int cell;
        private Snapshot snapshot;
        private float downX;
        private float colWidth;
        private int lastDelta;

        WidthTouch(int row, int cell) {
            this.row = row;
            this.cell = cell;
        }

        @Override
        public boolean onTouch(View v, MotionEvent ev) {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    snapshot = capture();
                    downX = ev.getRawX();
                    lastDelta = 0;
                    int width = row < rowInners.size() ? rowInners.get(row).getWidth() : 0;
                    colWidth = Math.max(1f, width / (float) IrLayout.COLUMNS);
                    if (v.getParent() != null) {
                        v.getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    return true;
                case MotionEvent.ACTION_MOVE:
                    int delta = Math.round((ev.getRawX() - downX) / colWidth);
                    if (delta != lastDelta && snapshot != null) {
                        lastDelta = delta;
                        IrLayout trial = snapshot.layout.copy();
                        trial.resizeCell(row, cell, delta);
                        layout = trial;
                        applyRowWeights(row, trial);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    boolean changed = snapshot != null
                            && !layout.toJson().equals(snapshot.layout.toJson());
                    Snapshot done = snapshot;
                    snapshot = null;
                    if (changed) {
                        pushUndo(done);
                        listener.onLayoutChanged(layout);
                    }
                    container.post(() -> {
                        render();
                        listener.onSelectionChanged();
                    });
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    if (snapshot != null) {
                        layout = snapshot.layout.copy();
                        snapshot = null;
                    }
                    container.post(() -> {
                        render();
                        listener.onSelectionChanged();
                    });
                    return true;
                default:
                    return true;
            }
        }
    }

    private void applyRowWeights(int rowIdx, IrLayout trial) {
        if (rowIdx < 0 || rowIdx >= cellViews.size()) {
            return;
        }
        IrLayout.Row trialRow = trial.rows().get(rowIdx);
        List<View> views = cellViews.get(rowIdx);
        for (int i = 0; i < views.size() && i < trialRow.cells.size(); i++) {
            View view = views.get(i);
            ViewGroup.LayoutParams rawLp = view.getLayoutParams();
            if (rawLp instanceof LinearLayout.LayoutParams) {
                LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) rawLp;
                lp.weight = trialRow.cells.get(i).span;
                view.setLayoutParams(lp);
            }
        }
        View slack = slackViews.get(rowIdx);
        if (slack != null) {
            int slackSpan = trialRow.slack();
            ViewGroup.LayoutParams rawLp = slack.getLayoutParams();
            if (rawLp instanceof LinearLayout.LayoutParams) {
                LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) rawLp;
                lp.weight = slackSpan;
                slack.setLayoutParams(lp);
            }
            slack.setVisibility(slackSpan > 0 ? View.VISIBLE : View.GONE);
        }
    }

    // ---- Button drag --------------------------------------------------------

    private void startButtonDrag(int row, int cell, String key, View sourceView,
                                 float rawX, float rawY) {
        dragKind = DRAG_BUTTON;
        dragRow = row;
        dragCell = cell;
        dragExtraKey = row < 0 ? key : null;
        dragSourceView = sourceView;
        sourceView.setAlpha(0.35f);
        int w = Math.max(dp(72), sourceView.getWidth());
        createGhost(IrRemoteActivity.labelFor(key), IrRemoteActivity.textColorFor(key), w, dp(50));
        positionGhost(rawX, rawY, false);
        updateButtonDragTarget(rawX, rawY);
        startAutoScroll();
    }

    private void updateButtonDragTarget(float rawX, float rawY) {
        lastRawX = rawX;
        lastRawY = rawY;
        dragTargetType = TARGET_NONE;
        targetRow = -1;
        targetCell = -1;

        if (dragRow >= 0 && extraSection != null
                && isPointInside(extraSection, rawX, rawY)) {
            dragTargetType = TARGET_EXTRA;
            showHighlight(extraSection);
            return;
        }
        for (int r = 0; r < cellViews.size(); r++) {
            List<View> views = cellViews.get(r);
            for (int c = 0; c < views.size(); c++) {
                View v = views.get(c);
                if (isPointNear(v, rawX, rawY)) {
                    dragTargetType = TARGET_CELL;
                    targetRow = r;
                    targetCell = c;
                    showHighlight(v);
                    return;
                }
            }
            View slack = r < slackViews.size() ? slackViews.get(r) : null;
            if (slack != null && slack.getVisibility() == View.VISIBLE
                    && isPointNear(slack, rawX, rawY)) {
                dragTargetType = TARGET_CELL;
                targetRow = r;
                targetCell = layout.rows().get(r).cells.size();
                showHighlight(slack);
                return;
            }
        }
        hideHighlight();
    }

    private void finishButtonDrag(float rawX, float rawY, boolean commit) {
        if (!commit) {
            cleanupDrag();
            return;
        }
        updateButtonDragTarget(rawX, rawY);
        Snapshot before = capture();
        boolean changed = false;
        int newSelRow = selectedRow;
        int newSelCell = selectedCell;
        if (dragTargetType == TARGET_CELL && targetRow >= 0) {
            if (dragRow >= 0 && dragCell >= 0) {
                if (!(dragRow == targetRow && dragCell == targetCell)
                        && layout.moveButton(dragRow, dragCell, targetRow, targetCell)) {
                    changed = true;
                    newSelRow = targetRow;
                    newSelCell = targetCell < layout.rows().get(targetRow).cells.size()
                            && layout.rows().get(targetRow).cells.get(targetCell).hasKey()
                            ? targetCell : -1;
                    if (newSelCell < 0 && targetCell == layout.rows().get(targetRow).cells.size() - 1) {
                        newSelCell = targetCell;
                    }
                }
            } else if (dragExtraKey != null) {
                if (layout.placeExtra(dragExtraKey, targetRow, targetCell)) {
                    changed = true;
                    newSelRow = targetRow;
                    newSelCell = targetCell < layout.rows().get(targetRow).cells.size()
                            ? targetCell : layout.rows().get(targetRow).cells.size() - 1;
                }
            }
        } else if (dragTargetType == TARGET_EXTRA && dragRow >= 0 && dragCell >= 0) {
            if (layout.removeButton(dragRow, dragCell)) {
                changed = true;
                newSelRow = dragRow;
                newSelCell = -1;
            }
        }
        cleanupDrag();
        if (changed) {
            pushUndo(before);
            selectedRow = newSelRow;
            selectedCell = newSelCell;
            listener.onLayoutChanged(layout);
            render();
            listener.onSelectionChanged();
        } else {
            render();
        }
    }

    // ---- Row drag -----------------------------------------------------------

    private void startRowDrag(int row, View handleView, float rawX, float rawY) {
        if (row < 0 || row >= layout.rows().size()) {
            return;
        }
        dragKind = DRAG_ROW;
        dragRow = row;
        dragCell = -1;
        dragExtraKey = null;
        dragSourceView = handleView;
        handleView.setAlpha(0.35f);
        if (handleView.getParent() != null) {
            handleView.getParent().requestDisallowInterceptTouchEvent(true);
        }
        int w = rowInners.get(row).getWidth();
        if (w <= 0) {
            w = Math.max(dp(120), overlayHost.getWidth() - dp(32));
        }
        createGhost(rowSummary(row), 0xFFE8EAF2, w, dp(50));
        positionGhost(rawX, rawY, true);
        updateRowDragTarget(rawX, rawY);
        startAutoScroll();
    }

    private String rowSummary(int row) {
        IrLayout.Row layoutRow = layout.rows().get(row);
        StringBuilder sb = new StringBuilder();
        for (IrLayout.Cell cell : layoutRow.cells) {
            if (cell.hasKey() && remote.has(cell.key)) {
                if (sb.length() > 0) {
                    sb.append(" \u00B7 ");
                }
                sb.append(IrRemoteActivity.labelFor(cell.key));
            }
        }
        if (sb.length() == 0) {
            return activity.getString(R.string.ir_editor_empty_row);
        }
        return sb.toString();
    }

    private void updateRowDragTarget(float rawX, float rawY) {
        lastRawX = rawX;
        lastRawY = rawY;
        int count = rowWraps.size();
        if (count == 0) {
            rowInsertIndex = 0;
            return;
        }
        int insert = count;
        for (int i = 0; i < count; i++) {
            int[] loc = new int[2];
            rowWraps.get(i).getLocationOnScreen(loc);
            float center = loc[1] + rowWraps.get(i).getHeight() / 2f;
            if (rawY < center) {
                insert = i;
                break;
            }
        }
        rowInsertIndex = insert;

        if (lineView == null) {
            lineView = new View(activity);
            lineView.setBackgroundColor(0xFF80CBC4);
            lineView.setClickable(false);
            overlayHost.addView(lineView, new FrameLayout.LayoutParams(0, 0));
        }
        int refIndex = Math.min(insert, count - 1);
        View refInner = rowInners.get(refIndex);
        int[] refLoc = new int[2];
        refInner.getLocationOnScreen(refLoc);
        int[] oloc = new int[2];
        overlayHost.getLocationOnScreen(oloc);
        int lineY;
        if (insert < count) {
            int[] rowLoc = new int[2];
            rowWraps.get(insert).getLocationOnScreen(rowLoc);
            lineY = rowLoc[1] - dp(2);
        } else {
            int[] rowLoc = new int[2];
            rowWraps.get(count - 1).getLocationOnScreen(rowLoc);
            lineY = rowLoc[1] + rowWraps.get(count - 1).getHeight() + dp(1);
        }
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) lineView.getLayoutParams();
        lp.width = Math.max(dp(20), refInner.getWidth());
        lp.height = dp(3);
        lineView.setLayoutParams(lp);
        lineView.setTranslationX(refLoc[0] - oloc[0]);
        lineView.setTranslationY(lineY - oloc[1]);
        lineView.setVisibility(View.VISIBLE);
    }

    private void finishRowDrag(float rawX, float rawY, boolean commit) {
        updateRowDragTarget(rawX, rawY);
        int from = dragRow;
        int insert = rowInsertIndex;
        cleanupDrag();
        if (!commit || from < 0 || from >= layout.rows().size()) {
            return;
        }
        int to = insert;
        if (to > from) {
            to--;
        }
        to = Math.max(0, Math.min(to, layout.rows().size() - 1));
        Snapshot before = capture();
        if (layout.moveRow(from, to)) {
            pushUndo(before);
            selectedRow = to;
            selectedCell = -1;
            listener.onLayoutChanged(layout);
            render();
            listener.onSelectionChanged();
        } else {
            render();
        }
    }

    // ---- Ghost / highlight / cleanup ---------------------------------------

    private void createGhost(String text, int textColor, int width, int height) {
        removeOverlay(ghostView);
        TextView ghost = new TextView(activity);
        ghost.setText(text);
        ghost.setTextColor(textColor);
        ghost.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        ghost.setGravity(Gravity.CENTER);
        ghost.setSingleLine(true);
        ghost.setEllipsize(android.text.TextUtils.TruncateAt.END);
        ghost.setBackgroundResource(R.drawable.glass_outline_chip);
        ghost.setPadding(dp(6), 0, dp(6), 0);
        ghost.setAlpha(0.92f);
        ghost.setElevation(dp(8));
        ghost.setClickable(false);
        ghostWidth = Math.max(1, width);
        ghostHeight = Math.max(1, height);
        overlayHost.addView(ghost, new FrameLayout.LayoutParams(ghostWidth, ghostHeight));
        ghostView = ghost;
    }

    private void positionGhost(float rawX, float rawY, boolean rowDrag) {
        if (ghostView == null) {
            return;
        }
        int[] oloc = new int[2];
        overlayHost.getLocationOnScreen(oloc);
        float x = rawX - oloc[0] - ghostWidth / 2f;
        float y = rawY - oloc[1] - (rowDrag ? ghostHeight / 2f : ghostHeight + dp(10));
        ghostView.setTranslationX(x);
        ghostView.setTranslationY(y);
    }

    private void showHighlight(View target) {
        if (highlightView == null) {
            highlightView = new View(activity);
            highlightView.setBackgroundResource(R.drawable.ir_edit_drop_highlight);
            highlightView.setClickable(false);
            overlayHost.addView(highlightView, new FrameLayout.LayoutParams(0, 0));
        }
        int[] oloc = new int[2];
        overlayHost.getLocationOnScreen(oloc);
        int[] tloc = new int[2];
        target.getLocationOnScreen(tloc);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) highlightView.getLayoutParams();
        lp.width = target.getWidth();
        lp.height = target.getHeight();
        highlightView.setLayoutParams(lp);
        highlightView.setTranslationX(tloc[0] - oloc[0]);
        highlightView.setTranslationY(tloc[1] - oloc[1]);
        highlightView.setVisibility(View.VISIBLE);
    }

    private void hideHighlight() {
        if (highlightView != null) {
            highlightView.setVisibility(View.GONE);
        }
    }

    private boolean isPointInside(View v, float rawX, float rawY) {
        if (v == null || v.getVisibility() != View.VISIBLE || v.getWidth() <= 0) {
            return false;
        }
        int[] loc = new int[2];
        v.getLocationOnScreen(loc);
        return rawX >= loc[0] && rawX < loc[0] + v.getWidth()
                && rawY >= loc[1] && rawY < loc[1] + v.getHeight();
    }

    private boolean isPointNear(View v, float rawX, float rawY) {
        if (v == null || v.getVisibility() != View.VISIBLE || v.getWidth() <= 0) {
            return false;
        }
        int pad = dp(2);
        int[] loc = new int[2];
        v.getLocationOnScreen(loc);
        return rawX >= loc[0] - pad && rawX <= loc[0] + v.getWidth() + pad
                && rawY >= loc[1] - pad && rawY <= loc[1] + v.getHeight() + pad;
    }

    private void startAutoScroll() {
        handler.removeCallbacks(autoScrollRunnable);
        handler.postDelayed(autoScrollRunnable, 16);
    }

    private void cleanupDrag() {
        handler.removeCallbacks(autoScrollRunnable);
        if (dragSourceView != null) {
            dragSourceView.setAlpha(1f);
        }
        removeOverlay(ghostView);
        ghostView = null;
        hideHighlight();
        if (lineView != null) {
            lineView.setVisibility(View.GONE);
        }
        dragKind = DRAG_NONE;
        dragRow = -1;
        dragCell = -1;
        dragExtraKey = null;
        dragSourceView = null;
        dragTargetType = TARGET_NONE;
        targetRow = -1;
        targetCell = -1;
    }

    private void cleanupDragKeepSelection() {
        cleanupDrag();
    }

    private int dp(int v) {
        return Math.round(v * activity.getResources().getDisplayMetrics().density);
    }
}
