/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import org.junit.Test;

/** Проверка потока пакетов (CONFIGURE / KEYEVENT / PING-PONG) на JVM без Android. */
public class RemoteClientLoopbackTest {
    @Test
    public void sendsButtonsAndReceivesServerPackets() throws Exception {
        IdentityStore phone = IdentityStore.generate("Phone");
        IdentityStore tv = IdentityStore.generate("TV");
        String deviceKey = "127.0.0.1:test";
        phone.rememberServer(deviceKey, tv.certificate());

        SSLContext serverContext = SSLContext.getInstance("TLS");
        serverContext.init(tv.keyManagers(), tv.trustManagers(true, "test"), null);
        SSLServerSocket serverSocket = (SSLServerSocket) serverContext.getServerSocketFactory()
                .createServerSocket(0, 1, InetAddress.getLoopbackAddress());
        serverSocket.setNeedClientAuth(true);

        final List<Integer> serverTypes = new ArrayList<>();
        final List<String> keys = new ArrayList<>(); // index:action:keyCode
        final CountDownLatch gotFour = new CountDownLatch(4);
        final AtomicReference<Throwable> serverError = new AtomicReference<>();
        Thread server = new Thread(() -> {
            try (SSLSocket socket = (SSLSocket) serverSocket.accept()) {
                socket.startHandshake();
                DataInputStream in = new DataInputStream(socket.getInputStream());
                DataOutputStream out = new DataOutputStream(socket.getOutputStream());
                for (int i = 0; i < 4; i++) {
                    byte[] header = new byte[4];
                    in.readFully(header);
                    int length = PacketCodec.payloadLength(header);
                    byte[] payload = new byte[length];
                    in.readFully(payload);
                    int type = header[1] & 0xFF;
                    serverTypes.add(type);
                    if (type == PacketCodec.MT_KEYEVENT) {
                        // index:long, action:int, keyCode:int
                        ByteBuffer b = ByteBuffer.wrap(payload);
                        keys.add(b.getLong() + ":" + b.getInt() + ":" + b.getInt());
                    }
                    gotFour.countDown();
                }
                out.write(PacketCodec.ping());
                out.flush();
                // Ждём PONG от клиента
                byte[] header = new byte[4];
                in.readFully(header);
                assertEquals(PacketCodec.MT_PONG, header[1] & 0xFF);
            } catch (Throwable e) {
                serverError.set(e);
            }
        });
        server.setDaemon(true);
        server.start();

        final List<Integer> clientTypes = new ArrayList<>();
        final CountDownLatch connected = new CountDownLatch(1);
        final CountDownLatch clientGotPing = new CountDownLatch(1);
        RemoteClient client = new RemoteClient(InetAddress.getLoopbackAddress(),
                serverSocket.getLocalPort(), deviceKey, phone, ProtocolLog.NOOP,
                new RemoteClient.Listener() {
                    @Override
                    public void onConnected() {
                        connected.countDown();
                    }

                    @Override
                    public void onDisconnected(String reason) {
                    }

                    @Override
                    public void onPacket(PacketCodec.Packet packet) {
                        clientTypes.add(packet.type);
                        clientGotPing.countDown();
                    }

                    @Override
                    public void onPairingNeeded() {
                    }

                    @Override
                    public void onError(String message) {
                    }
                });
        try {
            client.connectAsync();
            assertTrue("not connected", connected.await(5, TimeUnit.SECONDS));
            client.send(new PacketCodec().configureVirtualRemote("Phone"));
            client.pressKey(24); // VOLUME_UP: DOWN + UP
            client.sendKeyEvent(PacketCodec.ACTION_DOWN, 25); // VOLUME_DOWN удерживается
            assertTrue("no CONFIGURE/KEYEVENT packets", gotFour.await(5, TimeUnit.SECONDS));
            assertTrue("no PING from server", clientGotPing.await(5, TimeUnit.SECONDS));

            if (serverError.get() != null) {
                throw new AssertionError("server failed", serverError.get());
            }
            assertEquals(Arrays.asList(0, 2, 2, 2), serverTypes);
            assertEquals(Arrays.asList("0:0:24", "1:1:24", "2:0:25"), keys);
            assertTrue(clientTypes.contains(PacketCodec.MT_PING));
        } finally {
            client.close();
            serverSocket.close();
        }
    }
}
