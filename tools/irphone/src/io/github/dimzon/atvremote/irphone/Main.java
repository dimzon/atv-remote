/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.irphone;

import android.content.Context;
import android.hardware.ConsumerIrManager;
import android.os.Build;
import android.util.Base64;

import java.io.BufferedReader;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Минимальный ИК-сервер для телефона-излучателя: живёт процессом app_process
 * под shell-UID (adb), слушает loopback-сокет (порт в /data/local/tmp/irphone.port)
 * и передаёт ИК-сигналы через ConsumerIrManager (android.permission.TRANSMIT_IR
 * у com.android.shell уже выдан). Как injector для ADB-протокола, только вместо
 * ввода — ИК-передатчик.
 *
 * Строковый протокол (UTF-8, одна команда = строка, на каждую — ответ "A" или "E<ошибка>"):
 *   R ...                        — приветствие при коннекте (ir=1/0, api, model)
 *   T&lt;base64&gt;                     — передать ИК: [int32 BE freq][int32 BE count][count * int32 BE durations]
 *   P / пустая строка            — ping/keepalive
 *   Q                            — закрыть соединение (процесс продолжает слушать)
 */
public final class Main {
    private static final String LOG_PATH = "/data/local/tmp/irphone.log";
    private static final String PORT_PATH = "/data/local/tmp/irphone.port";
    private static final int MAX_PATTERN = 4096;
    private static final int MAX_FREQ = 2000000;

    private static volatile ConsumerIrManager irManager;
    private static volatile Object irService;

    private Main() {
    }

    public static void main(String[] args) throws Exception {
        log("START");
        resolveIr();
        boolean has = hasIrEmitter();
        log("IR has=" + has + " api=" + Build.VERSION.SDK_INT + " model=" + Build.MODEL);
        ServerSocket server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        int port = server.getLocalPort();
        writePort(port);
        log("PORT " + port);
        while (true) {
            try (Socket socket = server.accept()) {
                serve(socket, has);
            } catch (Throwable t) {
                log("ACCEPT_ERR " + t);
            }
        }
    }

    private static void resolveIr() {
        try {
            Context ctx = resolveContext();
            if (ctx != null) {
                Object svc = ctx.getSystemService(Context.CONSUMER_IR_SERVICE);
                if (svc instanceof ConsumerIrManager) {
                    irManager = (ConsumerIrManager) svc;
                    return;
                }
            }
        } catch (Throwable t) {
            log("CTX consumer_ir err " + t);
        }
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            Object binder = sm.getMethod("getService", String.class).invoke(null, "consumer_ir");
            if (binder != null) {
                Class<?> stub = Class.forName("android.hardware.IConsumerIrService$Stub");
                irService = stub.getMethod("asInterface", android.os.IBinder.class)
                        .invoke(null, binder);
                log("BINDER consumer_ir ok " + (irService != null));
                if (irService != null) {
                    for (Method m : irService.getClass().getMethods()) {
                        if (m.getName().contains("transmit") || m.getName().contains("hasIr")
                                || m.getName().contains("Carrier")) {
                            log("METHOD " + m);
                        }
                    }
                    for (Class<?> iface : irService.getClass().getInterfaces()) {
                        log("IFACE " + iface.getName());
                        for (Method m : iface.getDeclaredMethods()) {
                            if (m.getName().contains("transmit") || m.getName().contains("hasIr")) {
                                log("IFACE_METHOD " + m);
                            }
                        }
                    }
                }
            }
        } catch (Throwable t) {
            log("BINDER consumer_ir err " + t);
        }
    }

    private static Context resolveContext() {
        try {
            if (android.os.Looper.myLooper() == null) {
                android.os.Looper.prepareMainLooper();
            }
        } catch (Throwable t) {
            log("CTX looper err " + t);
        }
        try {
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            try {
                Object app = activityThread.getMethod("currentApplication").invoke(null);
                if (app instanceof Context) {
                    return (Context) app;
                }
            } catch (Throwable ignored) {
            }
            try {
                Object thread = activityThread.getMethod("systemMain").invoke(null);
                Object ctx = thread.getClass().getMethod("getSystemContext").invoke(thread);
                if (ctx instanceof Context) {
                    return (Context) ctx;
                }
            } catch (Throwable t) {
                Throwable c = t.getCause() == null ? t : t.getCause();
                log("CTX systemMain err " + c);
            }
        } catch (Throwable t) {
            log("CTX class err " + t);
        }
        return null;
    }

    private static boolean hasIrEmitter() {
        try {
            if (irManager != null) {
                return irManager.hasIrEmitter();
            }
            if (irService != null) {
                Object r = irService.getClass().getMethod("hasIrEmitter").invoke(irService);
                return Boolean.TRUE.equals(r);
            }
        } catch (Throwable t) {
            log("hasIrEmitter err " + t);
        }
        return false;
    }

    private static void transmit(int freq, int[] pattern) throws Exception {
        if (irManager != null) {
            irManager.transmit(freq, pattern);
            return;
        }
        if (irService != null) {
            // Android 12+: transmit(String packageName, int freq, int[] pattern);
            // старые версии: transmit(int freq, int[] pattern).
            for (Method m : irService.getClass().getMethods()) {
                if (!m.getName().equals("transmit")) {
                    continue;
                }
                Class<?>[] p = m.getParameterTypes();
                if (p.length == 3 && p[0] == String.class) {
                    m.invoke(irService, "com.android.shell", freq, pattern);
                    return;
                }
                if (p.length == 2 && p[0] == int.class && p[1] == int[].class) {
                    m.invoke(irService, freq, pattern);
                    return;
                }
            }
            throw new IllegalStateException("no transmit method");
        }
        throw new IllegalStateException("no IR service");
    }

    private static void serve(Socket socket, boolean has) throws Exception {
        BufferedReader in = new BufferedReader(
                new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        PrintWriter out = new PrintWriter(
                new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true);
        out.println("R ir=" + (has ? 1 : 0) + " api=" + Build.VERSION.SDK_INT
                + " model=" + sanitize(Build.MODEL));
        String line;
        while ((line = in.readLine()) != null) {
            if (line.equals("Q")) {
                break;
            }
            if (line.isEmpty() || line.equals("P")) {
                out.println("A");
                continue;
            }
            if (line.startsWith("T")) {
                try {
                    int[] parsed = decode(line.substring(1));
                    transmit(parsed[0], copyOfRange(parsed, 1, parsed.length));
                    out.println("A");
                } catch (Throwable t) {
                    log("TX_ERR " + t);
                    out.println("E" + sanitize(String.valueOf(t.getMessage())));
                }
            } else {
                out.println("Eunknown");
            }
        }
    }

    /** Возвращает [freq, duration0, duration1, ...]. */
    private static int[] decode(String b64) {
        byte[] data = Base64.decode(b64, Base64.DEFAULT);
        ByteBuffer b = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN);
        if (data.length < 8) {
            throw new IllegalArgumentException("bad payload");
        }
        int freq = b.getInt();
        int count = b.getInt();
        if (freq <= 0 || freq > MAX_FREQ || count <= 0 || count > MAX_PATTERN
                || data.length != 8 + count * 4) {
            throw new IllegalArgumentException("bad header f=" + freq + " n=" + count);
        }
        int[] out = new int[count + 1];
        out[0] = freq;
        for (int i = 0; i < count; i++) {
            out[i + 1] = b.getInt();
        }
        return out;
    }

    private static int[] copyOfRange(int[] src, int from, int to) {
        int[] out = new int[to - from];
        System.arraycopy(src, from, out, 0, out.length);
        return out;
    }

    private static void writePort(int port) throws Exception {
        try (FileOutputStream out = new FileOutputStream(PORT_PATH, false)) {
            out.write(Integer.toString(port).getBytes(StandardCharsets.US_ASCII));
        }
    }

    private static void log(String text) {
        try (FileWriter w = new FileWriter(LOG_PATH, true)) {
            w.write(text + "\n");
        } catch (Throwable ignored) {
        }
    }

    private static String sanitize(String s) {
        if (s == null) {
            return "";
        }
        return s.replace('\n', ' ').replace('\r', ' ').trim();
    }
}
