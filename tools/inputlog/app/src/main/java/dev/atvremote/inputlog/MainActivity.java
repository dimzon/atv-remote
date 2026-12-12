package dev.atvremote.inputlog;

import android.app.Activity;
import android.os.Bundle;
import android.view.KeyEvent;
import android.widget.Button;
import android.widget.TextView;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

/**
 * Фокусный приёмник клавиш для замеров: пока Activity на переднем плане, dispatchKeyEvent
 * видит КАЖДУЮ клавишу, включая инжекты `input keyevent` через ADB (src=act в логе).
 * Клавиши не перехватывает (после лога — штатная обработка). Внизу — хвост лога.
 */
public final class MainActivity extends Activity {
    private TextView logView;

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        InputLog.key(this, "act", event);
        return super.dispatchKeyEvent(event);
    }

    @Override
    public boolean dispatchTouchEvent(android.view.MotionEvent event) {
        InputLog.motion(this, "TOUCH", event);
        return super.dispatchTouchEvent(event);
    }

    @Override
    public boolean dispatchGenericMotionEvent(android.view.MotionEvent event) {
        InputLog.motion(this, "GENERIC", event);
        return super.dispatchGenericMotionEvent(event);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        logView = findViewById(R.id.log);
        Button clear = findViewById(R.id.clear);
        clear.setOnClickListener(v -> {
            try {
                Files.write(new File(getFilesDir(), InputLog.FILE_NAME).toPath(),
                        new byte[0]);
            } catch (Exception ignored) {
            }
            refresh();
        });
        InputLog.marker(this, "ACTIVITY");
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private void refresh() {
        try {
            File file = new File(getFilesDir(), InputLog.FILE_NAME);
            if (!file.exists()) {
                logView.setText("(лога нет)");
                return;
            }
            List<String> lines = Files.readAllLines(file.toPath(), StandardCharsets.UTF_8);
            int from = Math.max(0, lines.size() - 40);
            logView.setText(String.join("\n", lines.subList(from, lines.size())));
        } catch (Exception e) {
            logView.setText("ошибка чтения лога: " + e);
        }
    }
}
