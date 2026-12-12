package dev.atvremote.inputlog;

import android.app.Activity;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.HashMap;
import java.util.Map;

/**
 * Приложение-цель для проверки пульта по конечному эффекту: сетка фокусируемых кнопок.
 * D-pad навигация двигает фокус (FOCUS в логе), OK/мышь-клик — CLICK по конкретной кнопке,
 * мышь — HOVER по кнопкам под курсором. Плюс общий KEY/TOUCH/GENERIC лог как в MainActivity.
 * Цель пульта — управлять конечным приложением; именно смену фокуса и клик по элементу
 * считаем доказательством работы протокола, а не факт отправки пакетов.
 */
public final class FocusBoardActivity extends Activity {
    private static final int COLS = 4;
    private static final int ROWS = 3;

    private TextView status;
    private final Map<Integer, Integer> clicks = new HashMap<>();

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        InputLog.key(this, "act", event);
        return super.dispatchKeyEvent(event);
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        InputLog.motion(this, "TOUCH", event);
        return super.dispatchTouchEvent(event);
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent event) {
        InputLog.motion(this, "GENERIC", event);
        return super.dispatchGenericMotionEvent(event);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        status = new TextView(this);
        status.setTextSize(20);
        status.setPadding(24, 24, 24, 24);
        root.addView(status);

        GridLayout grid = new GridLayout(this);
        grid.setColumnCount(COLS);
        grid.setRowCount(ROWS);
        Button first = null;
        for (int i = 1; i <= COLS * ROWS; i++) {
            Button button = new Button(this);
            int number = i;
            button.setId(View.generateViewId());
            button.setText("B" + number);
            button.setTextSize(28);
            button.setFocusable(true);
            button.setFocusableInTouchMode(true);
            GridLayout.LayoutParams params = new GridLayout.LayoutParams(
                    GridLayout.spec(GridLayout.UNDEFINED, GridLayout.FILL),
                    GridLayout.spec(GridLayout.UNDEFINED, GridLayout.FILL));
            params.width = 0;
            params.height = 0;
            params.columnSpec = GridLayout.spec((i - 1) % COLS, 1f);
            params.rowSpec = GridLayout.spec((i - 1) / COLS, 1f);
            button.setLayoutParams(params);
            button.setOnFocusChangeListener((v, hasFocus) -> {
                if (hasFocus) {
                    onEvent("FOCUS", button, number);
                    status.setText("Фокус: B" + number);
                }
            });
            button.setOnClickListener(v -> {
                int count = clicks.merge(number, 1, Integer::sum);
                button.setText("B" + number + " x" + count);
                onEvent("CLICK", button, number);
                status.setText("Клик: B" + number + " (#" + count + ")");
            });
            button.setOnHoverListener((v, event) -> {
                if (event.getActionMasked() == MotionEvent.ACTION_HOVER_ENTER
                        || event.getActionMasked() == MotionEvent.ACTION_HOVER_MOVE) {
                    onEvent("HOVER", button, number);
                }
                return false;
            });
            grid.addView(button);
            if (first == null) {
                first = button;
            }
        }
        root.addView(grid, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
        InputLog.marker(this, "BOARD");
        final Button initial = first;
        status.post(() -> initial.requestFocus());
    }

    private void onEvent(String tag, View view, int number) {
        InputLog.tagged(this, tag, "id=B" + number
                + " viewId=" + view.getId()
                + " x=" + (int) (view.getX() + view.getWidth() / 2)
                + " y=" + (int) (view.getY() + view.getHeight() / 2));
    }
}
