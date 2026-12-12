/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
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

/** Сквозной тест четвёртого протокола: поддельный UDP-сервер + RemoteTV.create("cetus"). */
public class CetusEndToEndTest {
    private DatagramSocket server;
    private ExecutorService worker;
    private final List<CetusClient.Incoming> received = Collections.synchronizedList(new ArrayList<>());

    @Before
    public void setUp() throws Exception {
        server = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"));
        RemoteTvCetus.portForTest = server.getLocalPort();
        worker = Executors.newSingleThreadExecutor();
        worker.execute(() -> {
            try {
                for (int i = 0; i < 5; i++) {
                    byte[] data = new byte[2048];
                    DatagramPacket packet = new DatagramPacket(data, data.length);
                    server.receive(packet);
                    CetusClient.Incoming incoming = CetusClient.parse(packet.getData());
                    if (incoming == null) {
                        continue;
                    }
                    received.add(incoming);
                    if (incoming.cmd == CetusClient.CMD_CONNECT) {
                        byte[] reply = CetusClient.packet(CetusClient.CMD_CONNECTED, 0, 0,
                                "Fake TV".getBytes(StandardCharsets.UTF_8));
                        server.send(new DatagramPacket(reply, reply.length,
                                packet.getAddress(), packet.getPort()));
                    }
                }
            } catch (Exception ignored) {
                // тест сам закроет сокет
            }
        });
    }

    @After
    public void tearDown() throws Exception {
        RemoteTvCetus.portForTest = -1;
        worker.shutdownNow();
        server.close();
    }

    @Test
    public void connectKeysAndTrackpad() throws Exception {
        BlockingQueue<RemoteTV.State> states = new LinkedBlockingQueue<>();
        CountDownLatch connected = new CountDownLatch(1);
        RemoteTV tv = RemoteTV.create(RemoteTV.CETUS, "127.0.0.1", 6466, "ATV Test",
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
            assertFalse("CetusPlay has no voice channel", tv.supportsVoice());
            tv.connect();
            assertTrue("CONNECTED", connected.await(3, TimeUnit.SECONDS));
            tv.startVoiceSearch(); // кнопка микрофона у Cetus скрыта, вызов безопасен
            assertFalse(tv.isVoiceActive());
            tv.pressKey(RemoteKey.DPAD_RIGHT); // DOWN + UP
            tv.releaseKey(RemoteKey.DPAD_RIGHT);
            tv.motion(RemoteTV.ACTION_DOWN, new int[] {1}, new Touch(1, new float[] {10}, new float[] {10}));
            tv.motion(RemoteTV.ACTION_MOVE, new int[] {1}, new Touch(2, new float[] {15}, new float[] {7}));
            tv.motion(RemoteTV.ACTION_UP, new int[] {1}, new Touch(3, new float[] {15}, new float[] {7}));

            long deadline = System.currentTimeMillis() + 3000;
            while (received.size() < 5 && System.currentTimeMillis() < deadline) {
                Thread.sleep(20);
            }
            assertEquals(5, received.size());
            assertEquals(CetusClient.CMD_CONNECT, received.get(0).cmd);
            assertTrue(received.get(0).text.contains("ATV Test"));
            assertEquals(CetusClient.CMD_KEY, received.get(1).cmd);
            assertEquals(22, received.get(1).arg1);
            assertEquals(1, received.get(1).arg2);
            assertEquals(2, received.get(2).arg2);
            assertEquals(CetusClient.CMD_SWIPE, received.get(3).cmd);
            assertEquals(Float.floatToIntBits(5f), received.get(3).arg1);
            assertEquals(Float.floatToIntBits(-3f), received.get(3).arg2);
            assertEquals(CetusClient.CMD_TAP, received.get(4).cmd);
            assertFalse(states.contains(RemoteTV.State.PAIRING_REQUIRED));
        } finally {
            tv.close();
        }
    }
}
