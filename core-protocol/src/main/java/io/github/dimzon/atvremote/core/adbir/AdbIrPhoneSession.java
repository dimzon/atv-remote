/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.adbir;

import io.github.dimzon.atvremote.core.AdbClient;
import io.github.dimzon.atvremote.core.AdbLink;
import io.github.dimzon.atvremote.core.AdbStream;
import io.github.dimzon.atvremote.core.IdentityStore;
import io.github.dimzon.atvremote.core.ProtocolLog;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Сессия телефона-излучателя по ADB (classic 5555 или TLS wireless debugging).
 *
 * <p>Один раз заливает helper-dex {@code /irphone.bin} в /data/local/tmp, стартует его
 * через app_process в удерживаемой shell-сессии, открывает loopback-стрим и шлёт
 * ИК-сигналы строками {@code T<base64(freq,count,durations)>} с подтверждением ACK.
 * Все операции с каналом выполняются в одной очереди {@code tx}; keepalive — в ней же.
 */
public final class AdbIrPhoneSession implements Closeable {
    public interface ResultCallback {
        void onResult(boolean ok, String detail);
    }

    /** Точка подключения (для JVM-тестов подменяется фейковым AdbLink). */
    interface LinkFactory {
        AdbLink connect(String host, int port, IdentityStore identity, ProtocolLog log)
                throws IOException;
    }

    private static final String HELPER_PATH = "/data/local/tmp/atv-irphone-1.dex";
    private static final String PORT_PATH = "/data/local/tmp/irphone.port";
    private static final String HELPER_CLASS = "io.github.dimzon.atvremote.irphone.Main";
    private static final int MAX_PATTERN = 4096;
    private static final long KEEPALIVE_MS = 10000;
    private static final long ACK_TIMEOUT_MS = 4000;
    private static final long CONNECT_TIMEOUT_MS = 20000;

    private final String host;
    private final int port;
    private final IdentityStore identity;
    private final ProtocolLog log;
    private final byte[] dexBytes;
    private final LinkFactory linkFactory;

    private final ExecutorService tx = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "adb-ir-tx");
        t.setDaemon(true);
        return t;
    });
    private final ScheduledExecutorService keepAlive = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "adb-ir-keepalive");
        t.setDaemon(true);
        return t;
    });
    private volatile ScheduledFuture<?> keepAliveTask;
    private volatile boolean closed;

    // Доступ к этим полям — только из задач tx.
    private AdbLink link;
    private AdbStream holder;
    private AdbStream stream;

    public AdbIrPhoneSession(String host, int port, IdentityStore identity, ProtocolLog log) {
        this(host, port, identity, log, loadResource("/irphone.bin"), AdbClient::connectAuto);
    }

    AdbIrPhoneSession(String host, int port, IdentityStore identity, ProtocolLog log,
                      byte[] dexBytes, LinkFactory linkFactory) {
        this.host = host;
        this.port = port;
        this.identity = identity;
        this.log = log == null ? ProtocolLog.NOOP : log;
        this.dexBytes = dexBytes;
        this.linkFactory = linkFactory;
    }

    /** Подключиться и проверить, что на телефоне есть ИК-передатчик; null — успех, иначе текст ошибки. */
    public String probe() {
        try {
            return tx.submit(() -> {
                try {
                    ensureConnected();
                    String err = command("P", ACK_TIMEOUT_MS);
                    if (err != null) {
                        dropConnection();
                        return err;
                    }
                    return null;
                } catch (Exception e) {
                    dropConnection();
                    return message(e);
                }
            }).get(25, TimeUnit.SECONDS);
        } catch (Exception e) {
            return message(e);
        }
    }

    /** Отправить сигнал асинхронно; колбэк вызывается на потоке tx (обёртка маршалит в UI). */
    public void send(int freq, int[] pattern, ResultCallback callback) {
        if (closed) {
            if (callback != null) {
                callback.onResult(false, "session closed");
            }
            return;
        }
        tx.execute(() -> {
            String err = transmitInternal(freq, pattern);
            if (callback != null) {
                callback.onResult(err == null, err);
            }
        });
    }

    public void send(int freq, int[] pattern) {
        send(freq, pattern, null);
    }

    /** Синхронная отправка (для автоподбора/тестов); безопасна с любого потока, кроме tx. */
    public boolean transmitBlocking(int freq, int[] pattern) {
        if (closed) {
            return false;
        }
        try {
            Future<String> f = tx.submit(() -> transmitInternal(freq, pattern));
            return f.get(ACK_TIMEOUT_MS + 5000, TimeUnit.MILLISECONDS) == null;
        } catch (Exception e) {
            return false;
        }
    }

    private String transmitInternal(int freq, int[] pattern) {
        if (freq <= 0 || pattern == null || pattern.length == 0
                || pattern.length > MAX_PATTERN) {
            return "bad IR signal";
        }
        try {
            ensureConnected();
            String payload = "T" + encodeSignal(freq, pattern);
            String err = command(payload, ACK_TIMEOUT_MS);
            if (err != null) {
                log.log("ADB-IR send failed: " + err);
                dropConnection();
            }
            return err;
        } catch (Exception e) {
            String msg = message(e);
            log.log("ADB-IR send failed: " + msg);
            dropConnection();
            return msg;
        }
    }

    /**
     * Отправить команду, дождаться ответа helper'а и разобрать его:
     * строка, начинающаяся с 'A', — успех; 'E...' — ошибка.
     */
    private String command(String line, long timeoutMs) throws IOException {
        AdbStream s = stream;
        if (s == null || s.isClosed()) {
            throw new IOException("helper stream closed");
        }
        int lenBefore = s.capturedOutput().length();
        s.writeLine(line);
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (s.isClosed()) {
                throw new IOException("helper stream closed");
            }
            String all = s.capturedOutput();
            if (all.length() > lenBefore) {
                String fresh = all.substring(lenBefore);
                String last = "";
                for (String part : fresh.split("\n")) {
                    if (!part.trim().isEmpty()) {
                        last = part.trim();
                    }
                }
                if (last.startsWith("A")) {
                    return null;
                }
                if (last.startsWith("E")) {
                    return last.substring(1).isEmpty() ? "helper error" : last.substring(1);
                }
                if (!last.isEmpty() && !last.startsWith("R ")) {
                    return "unexpected helper reply: " + last;
                }
            }
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted", e);
            }
        }
        throw new IOException("helper timeout");
    }

    private void ensureConnected() throws IOException {
        AdbStream s = stream;
        if (s != null && !s.isClosed()) {
            return;
        }
        dropConnection();
        long deadline = System.currentTimeMillis() + CONNECT_TIMEOUT_MS;
        AdbLink l = linkFactory.connect(host, port, identity, log);
        AdbStream h = null;
        AdbStream st = null;
        try {
            byte[] dex = dexBytes;
            if (dex != null && dex.length > 0) {
                String sizeOut = l.shell("wc -c < " + HELPER_PATH + " 2>/dev/null");
                int remoteSize = lastNumber(sizeOut);
                if (remoteSize != dex.length) {
                    l.shell("printf %s '" + base64(dex) + "' | base64 -d > " + HELPER_PATH);
                    remoteSize = lastNumber(l.shell("wc -c < " + HELPER_PATH + " 2>/dev/null"));
                    if (remoteSize != dex.length) {
                        throw new IOException("IR helper dex write failed (size " + remoteSize
                                + " != " + dex.length + ")");
                    }
                    log.log("ADB-IR helper dex delivered (" + dex.length + " bytes)");
                }
            }
            l.shell("rm -f " + PORT_PATH);
            h = l.openShell("shell:CLASSPATH=" + HELPER_PATH + " app_process / " + HELPER_CLASS);
            int helperPort = -1;
            for (int i = 0; i < 15 && helperPort < 0; i++) {
                helperPort = lastNumber(l.shell("cat " + PORT_PATH + " 2>/dev/null"));
                if (helperPort < 0) {
                    if (System.currentTimeMillis() > deadline) {
                        break;
                    }
                    Thread.sleep(300);
                }
            }
            if (helperPort <= 0) {
                throw new IOException("IR helper did not report port");
            }
            st = l.openStream("tcp:" + helperPort);
            if (!st.awaitAck(0, 3000)) {
                throw new IOException("IR helper did not greet");
            }
            String greeting = st.capturedOutput();
            if (!greeting.contains("ir=1")) {
                throw new IOException("no IR emitter on the phone (ir=0)");
            }
            this.link = l;
            this.holder = h;
            this.stream = st;
            startKeepAlive();
            log.log("ADB-IR helper connected on port " + helperPort);
        } catch (Exception e) {
            closeQuiet(st);
            closeQuiet(h);
            closeQuiet(l);
            if (e instanceof IOException) {
                throw (IOException) e;
            }
            throw new IOException(message(e), e);
        }
    }

    private void startKeepAlive() {
        stopKeepAlive();
        keepAliveTask = keepAlive.scheduleAtFixedRate(() -> {
            if (closed) {
                return;
            }
            tx.execute(() -> {
                AdbStream s = stream;
                if (s == null || s.isClosed()) {
                    return;
                }
                try {
                    s.writeLine("P");
                } catch (Exception e) {
                    dropConnection();
                }
            });
        }, KEEPALIVE_MS, KEEPALIVE_MS, TimeUnit.MILLISECONDS);
    }

    private void stopKeepAlive() {
        ScheduledFuture<?> task = keepAliveTask;
        keepAliveTask = null;
        if (task != null) {
            task.cancel(false);
        }
    }

    private void dropConnection() {
        closeQuiet(stream);
        closeQuiet(holder);
        closeQuiet(link);
        stream = null;
        holder = null;
        link = null;
    }

    private static void closeQuiet(Closeable c) {
        if (c != null) {
            try {
                c.close();
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        stopKeepAlive();
        try {
            tx.execute(this::dropConnection);
        } catch (Exception ignored) {
        }
        tx.shutdown();
        keepAlive.shutdownNow();
    }

    // ---------------------------------------------------------------- helpers

    /** Декодировать/закодировать сигнал: freq int32 BE, count int32 BE, count * duration int32 BE. */
    public static String encodeSignal(int freq, int[] pattern) {
        ByteBuffer b = ByteBuffer.allocate(8 + pattern.length * 4).order(ByteOrder.BIG_ENDIAN);
        b.putInt(freq);
        b.putInt(pattern.length);
        for (int d : pattern) {
            b.putInt(d);
        }
        return base64(b.array());
    }

    private static byte[] loadResource(String path) {
        try (InputStream in = AdbIrPhoneSession.class.getResourceAsStream(path)) {
            if (in == null) {
                return new byte[0];
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } catch (IOException e) {
            return new byte[0];
        }
    }

    private static final char[] B64 =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();

    private static String base64(byte[] data) {
        StringBuilder out = new StringBuilder((data.length + 2) / 3 * 4);
        for (int i = 0; i < data.length; i += 3) {
            int b0 = data[i] & 0xFF;
            int b1 = i + 1 < data.length ? data[i + 1] & 0xFF : 0;
            int b2 = i + 2 < data.length ? data[i + 2] & 0xFF : 0;
            out.append(B64[b0 >>> 2]);
            out.append(B64[((b0 & 0x3) << 4) | (b1 >>> 4)]);
            out.append(i + 1 < data.length ? B64[((b1 & 0xF) << 2) | (b2 >>> 6)] : '=');
            out.append(i + 2 < data.length ? B64[b2 & 0x3F] : '=');
        }
        return out.toString();
    }

    private static int lastNumber(String text) {
        if (text == null) {
            return -1;
        }
        int value = -1;
        int i = 0;
        while (i < text.length()) {
            if (Character.isDigit(text.charAt(i))) {
                int j = i;
                while (j < text.length() && Character.isDigit(text.charAt(j))) {
                    j++;
                }
                try {
                    value = Integer.parseInt(text.substring(i, j));
                } catch (NumberFormatException ignored) {
                }
                i = j;
            } else {
                i++;
            }
        }
        return value;
    }

    private static String message(Throwable e) {
        String m = e.getMessage();
        return m == null || m.isEmpty() ? e.getClass().getSimpleName() : m;
    }
}
