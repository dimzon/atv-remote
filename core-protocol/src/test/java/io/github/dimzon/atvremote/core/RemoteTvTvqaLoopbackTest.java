/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

/**
 * tvQuickActions против мок-сервера 15000: health-проверка при подключении, клавиши
 * {@code /keyevent?keycode=&action=} (0 нажатие, 1 отпускание), {@code /task?screenState=},
 * shell через {@code /adb?cmd=}. Форматы — docs/protocol-tvqa.md + живой daemon .21.
 */
public class RemoteTvTvqaLoopbackTest {
    /** Мок-демон: отвечает как живой (.21), копит path+query каждого запроса. */
    private static HttpServer startMock(List<String> requests) throws Exception {
        HttpServer server = HttpServer.create(
                new java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", (HttpExchange ex) -> {
            String target = ex.getRequestURI().getRawPath()
                    + (ex.getRequestURI().getRawQuery() == null ? "" : "?" + ex.getRequestURI().getRawQuery());
            requests.add(target);
            byte[] body;
            int code;
            if ("/keyevent".equals(ex.getRequestURI().getRawPath())) {
                String q = ex.getRequestURI().getQuery();
                code = q != null && q.contains("keycode=") ? 200 : 500;
                body = (code == 200 ? "ok" : "Missing or invalid 'keycode'").getBytes();
            } else if ("/adb".equals(ex.getRequestURI().getRawPath())) {
                String q = ex.getRequestURI().getQuery();
                if (q == null || !q.contains("cmd=") || q.equals("cmd=")) {
                    code = 400;
                    body = "Missing or invalid command".getBytes();
                } else if (q.contains("cmd=exit")) {
                    code = 500;
                    body = "boom".getBytes();
                } else {
                    code = 200;
                    body = "hello from shell".getBytes();
                }
            } else if ("/task".equals(ex.getRequestURI().getRawPath())) {
                code = 200;
                body = "ok".getBytes();
            } else if ("/swipe".equals(ex.getRequestURI().getRawPath())) {
                code = 200;
                body = "ok".getBytes();
            } else if ("/text".equals(ex.getRequestURI().getRawPath())) {
                String q = ex.getRequestURI().getRawQuery();
                code = q != null && q.startsWith("text=") ? 200 : 500;
                body = (code == 200 ? "ok" : "error").getBytes();
            } else {
                code = 404;
                body = "Invalid endpoint".getBytes();
            }
            ex.getResponseHeaders().add("Content-Type", "text/plain; charset=utf-8");
            ex.sendResponseHeaders(code, body.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        return server;
    }

    @Test
    public void healthCheckThenKeysTaskShell() throws Exception {
        final List<String> requests = Collections.synchronizedList(new ArrayList<>());
        HttpServer server = startMock(requests);
        final CountDownLatch connected = new CountDownLatch(1);
        ProtocolLog log = message -> System.out.println("[test] " + message);
        RemoteTV tv = RemoteTV.create(RemoteTV.TVQA,
                InetAddress.getLoopbackAddress().getHostAddress(), server.getAddress().getPort(),
                "Test phone", IdentityStore.generate("Phone"), log, new RemoteTV.Listener() {
                    @Override public void onState(RemoteTV.State state, String detail) {
                        if (state == RemoteTV.State.CONNECTED) {
                            connected.countDown();
                        }
                    }
                    @Override public void onIdentityChanged() { }
                    @Override public void onVoiceStarted() { }
                    @Override public void onVoiceStopped() { }
                    @Override public void onVoiceFailed(String reason) { }
                });
        try {
            assertFalse(tv.supportsVoice());
            assertFalse("жесты в sendMotion не подтверждены", tv.supportsTouchpad());
            assertFalse(tv.supportsVoiceSearch());
            assertTrue("мышь через source=8194", tv.supportsMouse());
            tv.connect();
            assertTrue("health-проверка должна пройти", connected.await(10, TimeUnit.SECONDS));

            // Первым запросом идёт health-проверка /adb?cmd= — ошибочный ответ без эффектов.
            assertEquals("/adb?cmd=", requests.get(0));

            // Клавиша: press (action=0) + release (action=1), Android-коды как есть.
            tv.pressKey(RemoteKey.DPAD_CENTER);
            tv.releaseKey(RemoteKey.DPAD_CENTER);
            long deadline = System.currentTimeMillis() + 5000;
            while (!(requests.contains("/keyevent?keycode=23&action=0")
                    && requests.contains("/keyevent?keycode=23&action=1"))
                    && System.currentTimeMillis() < deadline) {
                Thread.sleep(20);
            }
            assertTrue("нажатие: " + requests, requests.contains("/keyevent?keycode=23&action=0"));
            assertTrue("отпускание: " + requests, requests.contains("/keyevent?keycode=23&action=1"));

            // Экран и shell — публичные фичи tvQA вне контракта RemoteTV.
            RemoteTvTvqa tvqa = (RemoteTvTvqa) tv;
            assertTrue(tvqa.taskScreen(2));
            assertTrue(requests.contains("/task?screenState=2"));
            assertEquals("hello from shell", tvqa.shell("echo hi"));
            // Пробел в /adb — %20 (не '+'): 3.10 (живой .24) '+' не декодирует в sh-команде.
            assertTrue(requests.contains("/adb?cmd=echo%20hi"));
            assertNull(tvqa.shell("exit 1")); // не-2xx → null, не исключение

            // Текст: /text?text= с UTF-8 percent-encoding (пробел — '+', кириллица — %D0…).
            tv.commitText("Hello world", 1);
            tv.commitText("Привет", 1);
            deadline = System.currentTimeMillis() + 5000;
            while (!requests.contains("/text?text=%D0%9F%D1%80%D0%B8%D0%B2%D0%B5%D1%82")
                    && System.currentTimeMillis() < deadline) {
                Thread.sleep(20);
            }
            assertTrue("ascii текст: " + requests, requests.contains("/text?text=Hello+world"));
            assertTrue("кириллица UTF-8: " + requests,
                    requests.contains("/text?text=%D0%9F%D1%80%D0%B8%D0%B2%D0%B5%D1%82"));

            // Мышь: виртуальный курсор центр (0.5,0.5) → +0.1/-0.05 = (0.6,0.45) → (1152,486) px.
            tv.mouseMove(0.1f, -0.05f);
            tv.mouseClick();
            tv.mouseWheel(1);
            deadline = System.currentTimeMillis() + 5000;
            while (!requests.contains("/swipe?action=8&x=1152&y=486&source=8194&ay=1")
                    && System.currentTimeMillis() < deadline) {
                Thread.sleep(20);
            }
            assertTrue("hover move: " + requests,
                    requests.contains("/swipe?action=7&x=1152&y=486&source=8194"));
            assertTrue("нажатие ЛКМ: " + requests,
                    requests.contains("/swipe?action=0&x=1152&y=486&source=8194&button=1"));
            assertTrue("отпускание ЛКМ: " + requests,
                    requests.contains("/swipe?action=1&x=1152&y=486&source=8194"));
            assertTrue("колесо: " + requests,
                    requests.contains("/swipe?action=8&x=1152&y=486&source=8194&ay=1"));
        } finally {
            tv.close();
            server.stop(0);
        }
    }

    @Test
    public void aliveRejectsAlienHttpServer() throws Exception {
        HttpServer server = HttpServer.create(
                new java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", (HttpExchange ex) -> {
            byte[] body = "Invalid endpoint".getBytes();
            ex.sendResponseHeaders(404, body.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        try {
            TvqaClient client = new TvqaClient(
                    InetAddress.getLoopbackAddress().getHostAddress(),
                    server.getAddress().getPort(), 500);
            assertFalse("404 от чужого HTTP-сервера не tvQA", client.alive());
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void aliveAccepts310JsonSignatureAndRejectsLegacyDisabled() throws Exception {
        HttpServer server = HttpServer.create(
                new java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        final String[] bodyRef = {""};
        server.createContext("/", (HttpExchange ex) -> {
            byte[] body = bodyRef[0].getBytes();
            ex.sendResponseHeaders(400, body.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        try {
            TvqaClient client = new TvqaClient(
                    InetAddress.getLoopbackAddress().getHostAddress(),
                    server.getAddress().getPort(), 500);
            // HttpApiServer 3.10 (живой .24, /adb?cmd=): 400 JSON c Missing 'cmd' parameter.
            bodyRef[0] = "{\"error\":\"Missing 'cmd' parameter\"}";
            assertTrue("3.10-подпись должна приниматься", client.alive());
            // Выключенный легаси-порт 3.10 — не tvQA-демон (не путать с живым сервером).
            bodyRef[0] = "{\"error\":\"legacy_port_disabled\",\"message\":\"Port 15000 is disabled\"}";
            assertFalse("legacy_port_disabled не считается живым", client.alive());
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void calibratesMouseCoordinatesFromScreenshotPng() throws Exception {
        final List<String> requests = Collections.synchronizedList(new ArrayList<>());
        final byte[] png = pngHeader(1280, 720);
        HttpServer server = HttpServer.create(
                new java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", (HttpExchange ex) -> {
            String path = ex.getRequestURI().getRawPath();
            String target = path + (ex.getRequestURI().getRawQuery() == null
                    ? "" : "?" + ex.getRequestURI().getRawQuery());
            requests.add(target);
            byte[] body;
            int code;
            if ("/adb".equals(path)) {
                code = 400;
                body = "Missing or invalid command".getBytes();
            } else if ("/screenshot".equals(path)) {
                code = 200;
                body = png;
            } else if ("/swipe".equals(path)) {
                code = 200;
                body = "ok".getBytes();
            } else {
                code = 404;
                body = "Invalid endpoint".getBytes();
            }
            ex.sendResponseHeaders(code, body.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        final CountDownLatch connected = new CountDownLatch(1);
        ProtocolLog log = message -> System.out.println("[test] " + message);
        RemoteTV tv = RemoteTV.create(RemoteTV.TVQA,
                InetAddress.getLoopbackAddress().getHostAddress(), server.getAddress().getPort(),
                "Test phone", IdentityStore.generate("Phone"), log, new RemoteTV.Listener() {
                    @Override public void onState(RemoteTV.State state, String detail) {
                        if (state == RemoteTV.State.CONNECTED) {
                            connected.countDown();
                        }
                    }
                    @Override public void onIdentityChanged() { }
                    @Override public void onVoiceStarted() { }
                    @Override public void onVoiceStopped() { }
                    @Override public void onVoiceFailed(String reason) { }
                });
        try {
            tv.connect();
            assertTrue(connected.await(10, TimeUnit.SECONDS));
            tv.mouseMove(0.1f, -0.05f);
            long deadline = System.currentTimeMillis() + 5000;
            while (!requests.contains("/swipe?action=7&x=768&y=324&source=8194")
                    && System.currentTimeMillis() < deadline) {
                Thread.sleep(20);
            }
            assertTrue("курсор должен масштабироваться под 1280x720: " + requests,
                    requests.contains("/swipe?action=7&x=768&y=324&source=8194"));
            assertTrue("должен запроситься /screenshot",
                    requests.stream().anyMatch(r -> r.startsWith("/screenshot")));
        } finally {
            tv.close();
            server.stop(0);
        }
    }

    private static byte[] pngHeader(int w, int h) {
        byte[] b = new byte[24];
        byte[] sig = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
        System.arraycopy(sig, 0, b, 0, sig.length);
        b[11] = 13; // IHDR length = 13
        b[12] = 'I';
        b[13] = 'H';
        b[14] = 'D';
        b[15] = 'R';
        b[16] = (byte) (w >>> 24);
        b[17] = (byte) (w >>> 16);
        b[18] = (byte) (w >>> 8);
        b[19] = (byte) w;
        b[20] = (byte) (h >>> 24);
        b[21] = (byte) (h >>> 16);
        b[22] = (byte) (h >>> 8);
        b[23] = (byte) h;
        return b;
    }

    @Test
    public void unreachableDaemonStaysInReconnecting() throws Exception {
        ProtocolLog log = message -> System.out.println("[test] " + message);
        RemoteTV tv = RemoteTV.create(RemoteTV.TVQA,
                InetAddress.getLoopbackAddress().getHostAddress(), 1, // порт без слушателя
                "Test phone", IdentityStore.generate("Phone"), log, new RemoteTV.Listener() {
                    @Override public void onState(RemoteTV.State state, String detail) { }
                    @Override public void onIdentityChanged() { }
                    @Override public void onVoiceStarted() { }
                    @Override public void onVoiceStopped() { }
                    @Override public void onVoiceFailed(String reason) { }
                });
        try {
            tv.setActive(true);
            tv.connect();
            long deadline = System.currentTimeMillis() + 5000;
            while (tv.state() != RemoteTV.State.RECONNECTING
                    && System.currentTimeMillis() < deadline) {
                Thread.sleep(20);
            }
            assertEquals(RemoteTV.State.RECONNECTING, tv.state());
            assertFalse(((RemoteTvTvqa) tv).taskScreen(0)); // вне CONNECTED — без запроса и без исключения
            assertNull(((RemoteTvTvqa) tv).shell("ls"));
        } finally {
            tv.close();
        }
    }
}
