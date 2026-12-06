/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

/** CetusPlay: золотые байты пакета и полный обмен с поддельным UDP-сервером. */
public class CetusClientTest {
    @Test
    public void packetHeaderAndParse() {
        byte[] bytes = CetusClient.packet(CetusClient.CMD_KEY, 22, 0, null);
        assertEquals(24, bytes.length);
        ByteBuffer header = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN);
        assertEquals(47123, header.getInt());
        assertEquals(20120222, header.getInt());
        assertEquals(CetusClient.CMD_KEY, header.getInt());
        assertEquals(22, header.getInt());
        assertEquals(0, header.getInt());
        assertEquals(0, header.getInt());
        CetusClient.Incoming parsed = CetusClient.parse(bytes);
        assertNotNull(parsed);
        assertEquals(CetusClient.CMD_KEY, parsed.cmd);
        assertEquals(22, parsed.arg1);
        assertNull(CetusClient.parse(new byte[] {1, 2, 3}));
    }

    @Test
    public void payloadGolden() {
        byte[] payload = "Privet".getBytes(StandardCharsets.UTF_8);
        byte[] bytes = CetusClient.packet(CetusClient.CMD_CONNECT, 30, 0, payload);
        assertEquals(24 + payload.length, bytes.length);
        assertArrayEquals(payload, new byte[] {
                bytes[24], bytes[25], bytes[26], bytes[27], bytes[28], bytes[29]});
        assertEquals("Privet", CetusClient.parse(bytes).text);
    }

    @Test
    public void connectAndRemoteCommands() throws Exception {
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        final DatagramSocket server = new DatagramSocket(12305, loopback);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        Future<List<String>> captured = worker.submit((Callable<List<String>>) () -> {
            List<String> commands = new ArrayList<>();
            for (int i = 0; i < 5; i++) {
                byte[] data = new byte[2048];
                DatagramPacket packet = new DatagramPacket(data, data.length);
                server.receive(packet);
                CetusClient.Incoming incoming = CetusClient.parse(packet.getData());
                assertNotNull(incoming);
                commands.add(incoming.cmd + ":" + incoming.arg1 + ":" + incoming.arg2
                        + ":" + incoming.text);
                if (incoming.cmd == CetusClient.CMD_CONNECT) {
                    assertTrue(incoming.text.contains("\"name\""));
                    byte[] reply = CetusClient.packet(CetusClient.CMD_CONNECTED, 0, 0,
                            "FakeTV".getBytes(StandardCharsets.UTF_8));
                    server.send(new DatagramPacket(reply, reply.length,
                            packet.getAddress(), packet.getPort()));
                }
            }
            return commands;
        });

        CetusClient client = new CetusClient(loopback, new DatagramSocket());
        try {
            assertEquals("FakeTV", client.connect("Пассатижи", 3000));
            client.key(22);
            client.key(4, 1);
            client.swipe(1.5f, -2.5f);
            client.tap();
            List<String> commands = captured.get(3, TimeUnit.SECONDS);
            assertEquals(5, commands.size());
            assertTrue(commands.get(0).startsWith(CetusClient.CMD_CONNECT + ":30:0:"));
            assertEquals(CetusClient.CMD_KEY + ":22:0:", commands.get(1));
            assertEquals(CetusClient.CMD_KEY + ":4:1:", commands.get(2));
            assertEquals(CetusClient.CMD_SWIPE + ":"
                    + Float.floatToIntBits(1.5f) + ":" + Float.floatToIntBits(-2.5f) + ":",
                    commands.get(3));
            assertEquals(CetusClient.CMD_TAP + ":0:0:", commands.get(4));
        } finally {
            client.close();
            server.close();
            worker.shutdownNow();
        }
    }

    @Test
    public void discoverParsesDeviceName() throws Exception {
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        DatagramSocket server = new DatagramSocket(0, loopback);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        worker.submit((Callable<Void>) () -> {
            byte[] data = new byte[2048];
            DatagramPacket request = new DatagramPacket(data, data.length);
            server.receive(request);
            CetusClient.Incoming incoming = CetusClient.parse(request.getData());
            assertEquals(CetusClient.CMD_DISCOVER, incoming.cmd);
            assertEquals(38, incoming.arg1);
            byte[] name = "Smart TV".getBytes(StandardCharsets.UTF_8);
            byte[] payload = ByteBuffer.allocate(4 + name.length).order(ByteOrder.BIG_ENDIAN)
                    .putInt(name.length).put(name).array();
            byte[] reply = CetusClient.packet(CetusClient.CMD_DISCOVERED, 0, 0, payload);
            server.send(new DatagramPacket(reply, reply.length,
                    request.getAddress(), request.getPort()));
            return null;
        });
        CetusClient client = new CetusClient("127.0.0.1", server.getLocalPort());
        try {
            assertEquals("Smart TV", client.discover(2000));
        } finally {
            client.close();
            server.close();
            worker.shutdownNow();
        }
    }
}
