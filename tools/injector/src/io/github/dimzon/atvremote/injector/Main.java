package io.github.dimzon.atvremote.injector;

import android.os.IBinder;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * Минимальный инжектор ввода протокола ADB нашего пульта (по образцу scrcpy-server,
 * только без видео/аудио): живёт процессом app_process на боксе, читает текстовые
 * команды со stdin и инжектит события через InputManager.injectInputEvent (ASYNC) —
 * микросекунды на событие против ~800 мс спавна `input keyevent`.
 *
 * Команды (строка на команду):
 *   K<code>D / K<code>U / K<code>T — DOWN/UP/тап Android keyCode
 *   X<base64 UTF-8>               — текст посимвольно (KeyCharacterMap.getKeyEvents)
 *   Q                             — выход
 * Ответов в stdout нет (fire-and-forget); ошибки — в stderr.
 */
public final class Main {
    private static Object inputManager;
    private static Method injectMethod;

    private Main() {
    }

    private static final String LOG_PATH = "/data/local/tmp/inj.log";

    private static synchronized void log(String text) {
        try (java.io.PrintWriter out = new java.io.PrintWriter(
                new java.io.FileWriter(LOG_PATH, true), true)) {
            out.println(SystemClock.uptimeMillis() + " " + text);
        } catch (Exception ignored) {
        }
    }

    public static void main(String[] args) throws Exception {
        log("START");
        log("STAGE enter");
        // android.os.ServiceManager — hidden API: достаём getService рефлексией (как scrcpy).
        IBinder binder = (IBinder) Class.forName("android.os.ServiceManager")
                .getMethod("getService", String.class).invoke(null, "input");
        Object manager = null;
        for (String stubClass : new String[] {
                "android.hardware.input.IInputManager$Stub",
                "com.android.internal.view.IInputManager$Stub"}) {
            try {
                Class<?> stub = Class.forName(stubClass);
                manager = stub.getMethod("asInterface", IBinder.class).invoke(null, binder);
                break;
            } catch (Exception ignored) {
                // пробуем следующее имя интерфейса
            }
        }
        if (manager == null) {
            throw new IllegalStateException("IInputManager stub not found");
        }
        inputManager = manager;
        log("STAGE binder ok");
        injectMethod = inputManager.getClass().getMethod("injectInputEvent",
                InputEvent.class, int.class);
        log("STAGE method ok");

        KeyCharacterMap kcm = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD);
        log("STAGE kcm ok");
        BufferedReader in = new BufferedReader(
                new InputStreamReader(System.in, StandardCharsets.UTF_8));
        log("STAGE loop");
        String line;
        while ((line = in.readLine()) != null) {
            log("LINE '" + line + "'");
            line = line.trim();
            if (line.isEmpty()) {
                continue;
            }
            try {
                if (line.equals("Q")) {
                    break;
                }
                if (line.startsWith("K") && line.length() > 2) {
                    char kind = line.charAt(line.length() - 1);
                    int code = Integer.parseInt(line.substring(1, line.length() - 1));
                    if (kind == 'D') {
                        injectKey(code, KeyEvent.ACTION_DOWN, kcm);
                    } else if (kind == 'U') {
                        injectKey(code, KeyEvent.ACTION_UP, kcm);
                    } else if (kind == 'T') {
                        injectKey(code, KeyEvent.ACTION_DOWN, kcm);
                        injectKey(code, KeyEvent.ACTION_UP, kcm);
                    }
                } else if (line.startsWith("X")) {
                    String text = new String(Base64.getDecoder().decode(line.substring(1)),
                            StandardCharsets.UTF_8);
                    injectText(text, kcm);
                }
            } catch (Exception e) {
                log("ERR " + line + " -> " + e);
                System.err.println("injector: " + line + " -> " + e);
            }
            System.out.println("A");
            System.out.flush();
        }
        log("EOF exit");
    }

    private static void inject(InputEvent event) throws Exception {
        Object result = injectMethod.invoke(inputManager, event, 0); // ASYNC: не ждём обработки
        log("INJECT " + event.getClass().getSimpleName() + " -> " + result);
    }

    private static void injectKey(int code, int action, KeyCharacterMap kcm) throws Exception {
        long now = SystemClock.uptimeMillis();
        inject(new KeyEvent(now, now, action, code, 0, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD));
    }

    private static void injectText(String text, KeyCharacterMap kcm) throws Exception {
        // KeyCharacterMap.getEvents — hidden API: рефлексия, события инжектятся как есть (как в scrcpy).
        Method getEvents = kcm.getClass().getMethod("getEvents", char[].class);
        for (int i = 0; i < text.length(); i++) {
            KeyEvent[] events = (KeyEvent[]) getEvents.invoke(kcm,
                    new char[] {text.charAt(i)});
            if (events == null) {
                continue;
            }
            for (KeyEvent e : events) {
                inject(e);
            }
        }
    }
}
