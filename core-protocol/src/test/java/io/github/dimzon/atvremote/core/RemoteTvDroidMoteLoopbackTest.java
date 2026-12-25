/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

/**
 * DroidMote против фальшивого сервера: парольная авторизация (passwg), затем клавиши —
 * {@code dke}/{@code uke} с LINUX-кодами (23 DPAD_CENTER → 28 KEY_ENTER и т.п.).
 */
public class RemoteTvDroidMoteLoopbackTest {
    @Test
    public void connectsWithPasswordAndSendsLinuxKeycodes() throws Exception {
        IdentityStore identity = IdentityStore.generate("Phone");
        ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        final List<String> lines = Collections.synchronizedList(new ArrayList<>());
        ExecutorService pool = Executors.newSingleThreadExecutor();
        pool.submit(() -> {
            try (Socket socket = server.accept()) {
                BufferedReader in = new BufferedReader(new InputStreamReader(
                        socket.getInputStream(), StandardCharsets.US_ASCII));
                PrintWriter out = new PrintWriter(new OutputStreamWriter(
                        socket.getOutputStream(), StandardCharsets.US_ASCII), true);
                String auth = in.readLine();
                lines.add(auth);
                if (auth != null && auth.startsWith("passwg:")) {
                    out.println("droidmote server android 4.1.2 password ok");
                } else {
                    out.println("password error");
                    return;
                }
                String line;
                while ((line = in.readLine()) != null) {
                    lines.add(line);
                }
            } catch (Exception ignored) {
                // клиент закрыл соединение
            }
        });

        final CountDownLatch connected = new CountDownLatch(1);
        ProtocolLog log = message -> System.out.println("[test] " + message);
        RemoteTV tv = RemoteTV.create(RemoteTV.DROIDMOTE,
                InetAddress.getLoopbackAddress().getHostAddress(), server.getLocalPort(),
                "Test phone", identity, log, new RemoteTV.Listener() {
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
            assertFalse("трекпад гонится клавишами", tv.supportsTouchpad());
            tv.connect();
            assertTrue("должны пройти парольную авторизацию",
                    connected.await(10, TimeUnit.SECONDS));

            tv.pressKey(RemoteKey.DPAD_CENTER); // DPAD_CENTER → uke28 (нажатие) + dke28
            tv.releaseKey(RemoteKey.DPAD_CENTER);
            long deadline = System.currentTimeMillis() + 5000;
            while (!lines.contains("uke28") && System.currentTimeMillis() < deadline) {
                Thread.sleep(20);
            }
            assertTrue(lines.contains("dke28"));
            assertTrue(lines.contains("uke28"));
            assertEquals("passwg:password", lines.get(0));

            // Мышь: относительный курсор + клик BTN_LEFT + колесо; текст — клавишами US.
            tv.mouseMove(0.1f, -0.05f);
            // RemoteTV батчит подряд идущие сдвиги — дождаться отправки первого.
            deadline = System.currentTimeMillis() + 5000;
            while (!lines.contains("x160y-80") && System.currentTimeMillis() < deadline) {
                Thread.sleep(20);
            }
            tv.mouseMove(10f, 10f); // большой относительный сдвиг
            tv.mouseClick();
            tv.commitText("Hi1", 1);
            tv.mouseWheel(1);
            deadline = System.currentTimeMillis() + 5000;
            while (!lines.contains("r0") && System.currentTimeMillis() < deadline) {
                Thread.sleep(20);
            }
            assertTrue("движение курсора: " + lines, lines.contains("x160y-80"));
            assertTrue("большой сдвиг: " + lines, lines.contains("x16000y16000"));
            int clickAt = lines.indexOf("x0y0");
            assertTrue(clickAt >= 0);
            assertEquals("uke272", lines.get(clickAt + 1));
            assertEquals("dke272", lines.get(clickAt + 2));
            // Текст "Hi1": H=Shift+h(35), i=23, 1=2 — порядок и пары нажатие/отпускание.
            int textAt = lines.indexOf("uke42");
            assertTrue("shift для H: " + lines, textAt >= 0);
            assertEquals("uke35", lines.get(textAt + 1));
            assertEquals("dke35", lines.get(textAt + 2));
            assertEquals("dke42", lines.get(textAt + 3));
            assertEquals("uke23", lines.get(textAt + 4));
            assertEquals("dke23", lines.get(textAt + 5));
            assertEquals("uke2", lines.get(textAt + 6));
            assertEquals("dke2", lines.get(textAt + 7));
            assertTrue(lines.contains("r0"));
        } finally {
            tv.close();
            pool.shutdownNow();
            server.close();
        }
    }

    @Test
    public void androidToLinuxKeyTableCoversMainKeys() {
        assertEquals(103, RemoteTvDroidMote.linuxKey(19));
        assertEquals(108, RemoteTvDroidMote.linuxKey(20));
        assertEquals(105, RemoteTvDroidMote.linuxKey(21));
        assertEquals(106, RemoteTvDroidMote.linuxKey(22));
        assertEquals(28, RemoteTvDroidMote.linuxKey(23));
        assertEquals(158, RemoteTvDroidMote.linuxKey(4));
        assertEquals(102, RemoteTvDroidMote.linuxKey(3));
        assertEquals(139, RemoteTvDroidMote.linuxKey(82));
        assertEquals(2, RemoteTvDroidMote.linuxKey(8));
        assertEquals(0, RemoteTvDroidMote.linuxKey(999));
    }
}
