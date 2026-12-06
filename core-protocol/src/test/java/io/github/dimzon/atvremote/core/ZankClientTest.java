/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import static org.junit.Assert.assertEquals;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.Test;

/** Zank: TCP-discovery (`writeUTF`) и UDP-команды через поддельный приёмник. */
public class ZankClientTest {
    @Test
    public void discoverAndCommands() throws Exception {
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        ServerSocket tcpServer = new ServerSocket(0, 1, loopback);
        int port = tcpServer.getLocalPort();
        DatagramSocket udpServer = new DatagramSocket(port, loopback);
        List<String> received = Collections.synchronizedList(new ArrayList<>());
        ExecutorService worker = Executors.newFixedThreadPool(2);
        worker.execute(() -> {
            try (Socket socket = tcpServer.accept()) {
                DataInputStream in = new DataInputStream(socket.getInputStream());
                DataOutputStream out = new DataOutputStream(socket.getOutputStream());
                assertEquals("getName", in.readUTF());
                out.writeUTF(" Model Model-X3");
                out.flush();
            } catch (Exception ignored) {
            }
        });
        worker.execute(() -> {
            try {
                for (int i = 0; i < 4; i++) {
                    byte[] data = new byte[512];
                    DatagramPacket packet = new DatagramPacket(data, data.length);
                    udpServer.receive(packet);
                    received.add(new String(packet.getData(), packet.getOffset(),
                            packet.getLength(), StandardCharsets.UTF_8));
                }
            } catch (Exception ignored) {
            }
        });
        ZankClient client = new ZankClient("127.0.0.1", port, port);
        try {
            assertEquals("Model Model-X3", client.discover(2000));
            client.command("dpadRight");
            client.keycode("KEYCODE_HOME");
            client.move(5, -3);
            client.click();
            long deadline = System.currentTimeMillis() + 2000;
            while (received.size() < 4 && System.currentTimeMillis() < deadline) {
                Thread.sleep(20);
            }
            assertEquals(4, received.size());
            assertEquals("dpadRight", received.get(0));
            assertEquals("keycode KEYCODE_HOME", received.get(1));
            assertEquals("move 5 -3", received.get(2));
            assertEquals("click", received.get(3));
        } finally {
            client.close();
            udpServer.close();
            tcpServer.close();
            worker.shutdownNow();
        }
    }
}
