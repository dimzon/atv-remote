/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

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
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** Сквозной тест Zank: поддельный TCP-discovery + UDP-приёмник и RemoteTV.create("zank"). */
public class ZankEndToEndTest {
    private ServerSocket tcpServer;
    private DatagramSocket udpServer;
    private ExecutorService worker;
    private final List<String> received = Collections.synchronizedList(new ArrayList<>());

    @Before
    public void setUp() throws Exception {
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        tcpServer = new ServerSocket(0, 1, loopback);
        int port = tcpServer.getLocalPort();
        udpServer = new DatagramSocket(port, loopback);
        RemoteTvZank.portForTest = port;
        worker = Executors.newFixedThreadPool(2);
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
                for (int i = 0; i < 3; i++) {
                    byte[] data = new byte[512];
                    DatagramPacket packet = new DatagramPacket(data, data.length);
                    udpServer.receive(packet);
                    received.add(new String(packet.getData(), packet.getOffset(),
                            packet.getLength(), StandardCharsets.UTF_8));
                }
            } catch (Exception ignored) {
            }
        });
    }

    @After
    public void tearDown() throws Exception {
        RemoteTvZank.portForTest = -1;
        worker.shutdownNow();
        udpServer.close();
        tcpServer.close();
    }

    @Test
    public void connectKeyAndTrackpad() throws Exception {
        BlockingQueue<RemoteTV.State> states = new LinkedBlockingQueue<>();
        CountDownLatch connected = new CountDownLatch(1);
        RemoteTV tv = RemoteTV.create(RemoteTV.ZANK, "127.0.0.1", 6466, "ATV Test",
                IdentityStore.generate("test-client"), message -> { },
                new RemoteTV.Listener() {
                    @Override
                    public void onState(RemoteTV.State state, String detail) {
                        states.add(state);
                        if (state == RemoteTV.State.CONNECTED) {
                            connected.countDown();
                        }
                    }

                    @Override
                    public void onIdentityChanged() {
                    }

                    @Override
                    public void onVoiceStarted() {
                    }

                    @Override
                    public void onVoiceStopped() {
                    }

                    @Override
                    public void onVoiceFailed(String reason) {
                    }
                });
        try {
            assertFalse(tv.supportsVoice());
            tv.connect();
            assertTrue("CONNECTED", connected.await(3, TimeUnit.SECONDS));
            tv.pressKey(RemoteKey.DPAD_RIGHT); // DOWN+UP, но Zank ждёт одну команду
            tv.releaseKey(RemoteKey.DPAD_RIGHT);
            tv.motion(RemoteTV.ACTION_DOWN, new int[] {1}, new Touch(1, new float[] {10}, new float[] {10}));
            tv.motion(RemoteTV.ACTION_MOVE, new int[] {1}, new Touch(2, new float[] {15}, new float[] {7}));
            tv.motion(RemoteTV.ACTION_UP, new int[] {1}, new Touch(3, new float[] {15}, new float[] {7}));

            long deadline = System.currentTimeMillis() + 3000;
            while (received.size() < 3 && System.currentTimeMillis() < deadline) {
                Thread.sleep(20);
            }
            assertEquals(3, received.size());
            assertEquals("dpadRight", received.get(0));
            assertEquals("move 5 -3", received.get(1));
            assertEquals("click", received.get(2));
            assertFalse(states.contains(RemoteTV.State.PAIRING_REQUIRED));
        } finally {
            tv.close();
        }
    }
}
