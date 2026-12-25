/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import org.junit.Test;

public class TvProberTvqaTest {
    /** Мини-мок HTTP на ServerSocket (android.jar в unit-тестах не даёт com.sun.net.httpserver). */
    private static ServerSocket startMock(final boolean tvqa) throws Exception {
        final ServerSocket server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
        Thread t = new Thread(() -> {
            while (!server.isClosed()) {
                try (Socket s = server.accept()) {
                    BufferedReader in = new BufferedReader(new InputStreamReader(
                            s.getInputStream(), StandardCharsets.US_ASCII));
                    String requestLine = in.readLine();
                    while (true) {
                        String line = in.readLine();
                        if (line == null || line.isEmpty()) {
                            break;
                        }
                    }
                    boolean emptyAdb = requestLine != null && requestLine.startsWith("GET /adb?cmd= ");
                    int code = (tvqa && emptyAdb) ? 400 : 404;
                    String body = (tvqa && emptyAdb)
                            ? "Missing or invalid command" : "Invalid endpoint";
                    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                    OutputStream out = s.getOutputStream();
                    String head = "HTTP/1.1 " + code + " X\r\n"
                            + "Content-Type: text/plain; charset=utf-8\r\n"
                            + "Content-Length: " + bytes.length + "\r\n"
                            + "Connection: close\r\n\r\n";
                    out.write(head.getBytes(StandardCharsets.US_ASCII));
                    out.write(bytes);
                    out.flush();
                } catch (Exception ignored) {
                    if (server.isClosed()) {
                        return;
                    }
                }
            }
        });
        t.setDaemon(true);
        t.start();
        return server;
    }

    @Test
    public void detectsTvqaByValidErrorSignature() throws Exception {
        ServerSocket server = startMock(true);
        try {
            TvProber.Result r = TvProber.probeTvqa(
                    InetAddress.getLoopbackAddress().getHostAddress(),
                    server.getLocalPort(), "Test", message -> { });
            assertNotNull("health-сигнатура tvQA 3.7 должна распознаваться", r);
            assertEquals("tvqa", r.protocol);
            assertEquals(server.getLocalPort(), r.port);
        } finally {
            server.close();
        }
    }

    @Test
    public void rejectsRandomHttpServerOnSamePort() throws Exception {
        ServerSocket server = startMock(false);
        try {
            assertNull(TvProber.probeTvqa(
                    InetAddress.getLoopbackAddress().getHostAddress(),
                    server.getLocalPort(), "Test", message -> { }));
        } finally {
            server.close();
        }
    }
}
