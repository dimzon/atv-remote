package io.github.dimzon.atvremote.injector;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Point;
import android.os.IBinder;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * Минимальный инжектор ввода протокола ADB нашего пульта (по образцу scrcpy-server,
 * только без видео/аудио): живёт процессом app_process на боксе, слушает loopback-сокет
 * (порт пишет в /data/local/tmp/inj.port) и инжектит события через
 * InputManager.injectInputEvent (ASYNC) — микросекунды на событие против ~800 мс
 * спавна `input keyevent`. Сокет вместо stdin: PTY shell-службы на ряде прошивок
 * молча теряет ввод (проверено на Ugoos X3).
 *
 * Команды (строка на команду), на каждую — ответ "A"; при коннекте — приветствие "R":
 *   K<code>D / K<code>U / K<code>T — DOWN/UP/тап Android keyCode
 *   X<base64 UTF-8>               — текст посимвольно (KeyCharacterMap.getEvents; без кириллицы)
 *   P<base64 UTF-8>               — текст целиком: буфер обмена + Ctrl+V (работает и кириллица)
 *   M<dx>,<dy>                    — мышь: курсор += (dx,dy) долей экрана, ACTION_HOVER_MOVE
 *   B                             — левый клик мыши по текущей позиции курсора
 *   W<steps>                      — колесо мыши (AXIS_VSCROLL)
 *   Q                             — закрыть соединение (процесс продолжает слушать)
 */
public final class Main {
    private static final String LOG_PATH = "/data/local/tmp/inj.log";
    private static final String PORT_PATH = "/data/local/tmp/inj.port";

    private static Object inputManager;
    private static Method injectMethod;
    /** Размер дисплея бокса (точки); курсор мыши ведём долями 0..1 и домножаем здесь. */
    private static int displayW = 1920;
    private static int displayH = 1080;
    private static float cursorFx = 0.5f;
    private static float cursorFy = 0.5f;
    /** Менеджер буфера обмена (для вставки текста с кириллицей); null — binder-путь. */
    private static ClipboardManager clipboardManager;
    private static Object clipboardBinder;

    private Main() {
    }

    private static synchronized void log(String text) {
        try (PrintWriter out = new PrintWriter(
                new java.io.FileWriter(LOG_PATH, true), true)) {
            out.println(SystemClock.uptimeMillis() + " " + text);
        } catch (Exception ignored) {
        }
    }

    public static void main(String[] args) throws Exception {
        log("START");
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

        Context context = resolveContext();
        Point size = resolveDisplaySize(context);
        displayW = size.x;
        displayH = size.y;
        if (context != null) {
            try {
                clipboardManager = (ClipboardManager) context
                        .getSystemService(Context.CLIPBOARD_SERVICE);
            } catch (Exception ignored) {
            }
        }
        if (clipboardManager == null) {
            clipboardBinder = clipboardBinder();
        }
        log("STAGE display ok " + displayW + "x" + displayH
                + " ctx=" + (context != null)
                + " clip=" + (clipboardManager != null || clipboardBinder != null));

        ServerSocket server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        int port = server.getLocalPort();
        java.nio.file.Files.write(java.nio.file.Paths.get(PORT_PATH),
                Integer.toString(port).getBytes(StandardCharsets.UTF_8));
        log("PORT " + port);
        System.out.println("PORT " + port);
        System.out.flush();
        while (true) {
            try (Socket conn = server.accept()) {
                log("ACCEPT");
                serve(conn, kcm);
            } catch (Exception e) {
                log("ACCEPT_ERR " + e);
            }
        }
    }

    private static void serve(Socket conn, KeyCharacterMap kcm) throws Exception {
        BufferedReader in = new BufferedReader(
                new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8));
        PrintWriter out = new PrintWriter(conn.getOutputStream(), true);
        out.println("R");
        String line;
        while ((line = in.readLine()) != null) {
            log("LINE '" + line + "'");
            String trimmed = line.trim();
            if (!trimmed.isEmpty()) {
                if (trimmed.equals("Q")) {
                    break;
                }
                try {
                    if (trimmed.startsWith("K") && trimmed.length() > 2) {
                        char kind = trimmed.charAt(trimmed.length() - 1);
                        int code = Integer.parseInt(trimmed.substring(1, trimmed.length() - 1));
                        if (kind == 'D') {
                            injectKey(code, KeyEvent.ACTION_DOWN, kcm);
                        } else if (kind == 'U') {
                            injectKey(code, KeyEvent.ACTION_UP, kcm);
                        } else if (kind == 'T') {
                            injectKey(code, KeyEvent.ACTION_DOWN, kcm);
                            injectKey(code, KeyEvent.ACTION_UP, kcm);
                        }
                    } else if (trimmed.startsWith("X")) {
                        String text = new String(Base64.getDecoder().decode(trimmed.substring(1)),
                                StandardCharsets.UTF_8);
                        injectText(text, kcm);
                    } else if (trimmed.startsWith("P")) {
                        String text = new String(Base64.getDecoder().decode(trimmed.substring(1)),
                                StandardCharsets.UTF_8);
                        injectPaste(text);
                    } else if (trimmed.startsWith("M") && trimmed.contains(",")) {
                        String[] parts = trimmed.substring(1).split(",");
                        injectMouseMove(Float.parseFloat(parts[0]), Float.parseFloat(parts[1]));
                    } else if (trimmed.equals("B")) {
                        injectMouseClick();
                    } else if (trimmed.startsWith("W")) {
                        injectMouseWheel(Integer.parseInt(trimmed.substring(1)));
                    }
                } catch (Exception e) {
                    log("ERR " + trimmed + " -> " + e);
                }
                out.println("A");
            }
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

    /** Контекст системного процесса: буфер обмена и размер дисплея — через него. */
    private static Context resolveContext() {
        try {
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            try {
                Object app = activityThread.getMethod("currentApplication").invoke(null);
                if (app instanceof Context) {
                    return (Context) app;
                }
            } catch (Exception ignored) {
            }
            try {
                Object thread = activityThread.getMethod("systemMain").invoke(null);
                java.lang.reflect.Method getSystemContext;
                try {
                    getSystemContext = thread.getClass().getMethod("getSystemContext");
                } catch (NoSuchMethodException ignored) {
                    getSystemContext = thread.getClass().getDeclaredMethod("getSystemContext");
                    getSystemContext.setAccessible(true);
                }
                Object context = getSystemContext.invoke(thread);
                if (context instanceof Context) {
                    return (Context) context;
                }
            } catch (Exception ignored) {
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static IBinder serviceBinder(String name) {
        try {
            return (IBinder) Class.forName("android.os.ServiceManager")
                    .getMethod("getService", String.class).invoke(null, name);
        } catch (Exception ignored) {
            return null;
        }
    }

    /** IClipboard через binder (Android 9: setPrimaryClip(ClipData, String, int)). */
    private static Object clipboardBinder() {
        try {
            IBinder binder = serviceBinder("clipboard");
            if (binder == null) {
                return null;
            }
            for (String stubClass : new String[] {
                    "android.content.IClipboard$Stub",
                    "com.android.internal.view.IClipboard$Stub"}) {
                try {
                    return Class.forName(stubClass)
                            .getMethod("asInterface", IBinder.class).invoke(null, binder);
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static Point resolveDisplaySize(Context context) {
        if (context != null) {
            try {
                Object displayManager = context.getSystemService(Context.DISPLAY_SERVICE);
                Object display = displayManager.getClass()
                        .getMethod("getDisplay", int.class).invoke(displayManager, 0);
                Point point = new Point();
                display.getClass().getMethod("getSize", Point.class).invoke(display, point);
                if (point.x > 0 && point.y > 0) {
                    return point;
                }
            } catch (Exception ignored) {
            }
        }
        try {
            Object windowManager = windowManagerBinder();
            if (windowManager != null) {
                Point point = new Point();
                windowManager.getClass().getMethod("getBaseDisplaySize", int.class, Point.class)
                        .invoke(windowManager, 0, point);
                if (point.x > 0 && point.y > 0) {
                    return point;
                }
            }
        } catch (Exception ignored) {
        }
        return new Point(1920, 1080);
    }

    private static Object windowManagerBinder() {
        try {
            IBinder binder = serviceBinder("window");
            if (binder == null) {
                return null;
            }
            for (String stubClass : new String[] {
                    "com.android.internal.view.IWindowManager$Stub",
                    "android.view.IWindowManager$Stub"}) {
                try {
                    return Class.forName(stubClass)
                            .getMethod("asInterface", IBinder.class).invoke(null, binder);
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }

    private static MotionEvent mouseEvent(int action, long downTime, int buttonState,
                                          float vScroll) {
        long now = SystemClock.uptimeMillis();
        MotionEvent.PointerProperties[] properties = new MotionEvent.PointerProperties[1];
        properties[0] = new MotionEvent.PointerProperties();
        properties[0].id = 0;
        properties[0].toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[1];
        coords[0] = new MotionEvent.PointerCoords();
        coords[0].x = cursorFx * displayW;
        coords[0].y = cursorFy * displayH;
        coords[0].pressure = action == MotionEvent.ACTION_DOWN ? 1f : 0f;
        coords[0].size = 1f;
        if (vScroll != 0f) {
            coords[0].setAxisValue(MotionEvent.AXIS_VSCROLL, vScroll);
        }
        return MotionEvent.obtain(downTime, now, action, 1, properties, coords, 0,
                buttonState, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0);
    }

    private static void injectMouseMove(float dx, float dy) throws Exception {
        if (Float.isNaN(dx) || Float.isNaN(dy)) {
            return;
        }
        cursorFx = clamp01(cursorFx + dx);
        cursorFy = clamp01(cursorFy + dy);
        long now = SystemClock.uptimeMillis();
        // Голый ACTION_MOVE окно как hover не доставляет; настоящий путь мыши — HOVER_MOVE.
        inject(mouseEvent(MotionEvent.ACTION_HOVER_MOVE, now, 0, 0f));
    }

    private static void injectMouseClick() throws Exception {
        long now = SystemClock.uptimeMillis();
        inject(mouseEvent(MotionEvent.ACTION_DOWN, now, MotionEvent.BUTTON_PRIMARY, 0f));
        inject(mouseEvent(MotionEvent.ACTION_UP, now, 0, 0f));
    }

    private static void injectMouseWheel(int steps) throws Exception {
        long now = SystemClock.uptimeMillis();
        inject(mouseEvent(MotionEvent.ACTION_SCROLL, now, 0, steps));
    }

    /** Текст целиком в буфер + Ctrl+V: работает и кириллица (getEvents её не маппит). */
    private static void injectPaste(String text) throws Exception {
        ClipData clip = ClipData.newPlainText("atv-remote", text);
        boolean clipped = false;
        if (clipboardManager != null) {
            clipboardManager.setPrimaryClip(clip);
            clipped = true;
        } else if (clipboardBinder != null) {
            // Сигнатура IClipboard плавает по версиям Android (2 или 3 параметра) — собираем по типам.
            for (Method m : clipboardBinder.getClass().getMethods()) {
                if (!m.getName().equals("setPrimaryClip")) {
                    continue;
                }
                Class<?>[] types = m.getParameterTypes();
                Object[] args = new Object[types.length];
                boolean fits = true;
                for (int i = 0; i < types.length; i++) {
                    if (types[i] == ClipData.class) {
                        args[i] = clip;
                    } else if (types[i] == String.class) {
                        args[i] = "io.github.dimzon.atvremote.injector";
                    } else if (types[i] == int.class) {
                        args[i] = 0;
                    } else {
                        fits = false;
                        break;
                    }
                }
                if (fits) {
                    m.invoke(clipboardBinder, args);
                    clipped = true;
                    log("CLIP via binder " + m.toGenericString());
                    break;
                }
            }
        }
        log("CLIP set=" + clipped + " len=" + text.length());
        long now = SystemClock.uptimeMillis();
        int meta = KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON;
        inject(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_V, 0, meta,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD));
        inject(new KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_V, 0, meta,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD));
    }
}
