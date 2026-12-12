package dev.atvremote.inputlog;

import android.content.Context;
import android.os.SystemClock;
import android.view.KeyEvent;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Общий построчный лог клавиш (filesDir/inputlog.txt) для Activity и AccessibilityService.
 * Формат KEY: seq src uptime wall eventTime action key repeat source device.
 * uptime/wall/eventTime — миллисекунды (eventTime — момент события по uptime-шкале системы).
 */
final class InputLog {
    static final String FILE_NAME = "inputlog.txt";

    private static final AtomicLong SEQ = new AtomicLong();
    private static PrintWriter writer;

    private InputLog() {
    }

    static synchronized void line(Context context, String text) {
        try {
            if (writer == null) {
                writer = new PrintWriter(new FileWriter(
                        new File(context.getFilesDir(), FILE_NAME), true), true);
            }
            writer.println(text);
            writer.flush();
        } catch (IOException ignored) {
            // лог недоступен — вызывающий не падает
        }
    }

    /** Записать клавишу; origin: "act" (Activity в фокусе) или "svc" (AccessibilityService). */
    static void key(Context context, String origin, KeyEvent event) {
        line(context, "KEY seq=" + SEQ.incrementAndGet()
                + " src=" + origin
                + " uptime=" + SystemClock.uptimeMillis()
                + " wall=" + System.currentTimeMillis()
                + " eventTime=" + event.getEventTime()
                + " action=" + event.getAction()
                + " key=" + event.getKeyCode()
                + " repeat=" + event.getRepeatCount()
                + " source=" + event.getSource()
                + " device=" + event.getDeviceId());
    }

    static void marker(Context context, String tag) {
        line(context, tag + " uptime=" + SystemClock.uptimeMillis()
                + " wall=" + System.currentTimeMillis());
    }
}
