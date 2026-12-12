/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * Сквозной тест Ugoos-протокола: фейковый сервер написан по декомпилу KryonetServer
 * (register-хендшейк, identity, RSA-сопряжение с 5-значным кодом, AES-команды)
 * и наш клиент проходит путь: сопряжение → подключение → клавиши.
 */
public class UgoosEndToEndTest {
    private static final String CODE = "12345";
    private static final String AUTH_KEY = "0123456789ABCDEF";
    private static final String SERIAL = "SN-42";

    private FakeUgoosServer server;

    @Before
    public void setUp() throws Exception {
        server = new FakeUgoosServer();
        RemoteTvUgoos.udpPortForTest = server.udpPort();
        RemoteTvUgoos.tcpPortForTest = server.tcpPort();
    }

    @After
    public void tearDown() throws Exception {
        RemoteTvUgoos.udpPortForTest = -1;
        RemoteTvUgoos.tcpPortForTest = -1;
        server.close();
    }

    @Test
    public void pairConnectAndSendKeys() throws Exception {
        IdentityStore identity = IdentityStore.generate("test-client");
        BlockingQueue<RemoteTV.State> states = new LinkedBlockingQueue<>();
        List<String> logs = Collections.synchronizedList(new ArrayList<>());
        RemoteTV tv = RemoteTV.create(RemoteTV.UGOOS, "127.0.0.1", server.tcpPort(), "ATV Test",
                identity,
                message -> { System.out.println("PLOG " + message); logs.add(message); },
                new RemoteTV.Listener() {
                    @Override
                    public void onState(RemoteTV.State state, String detail) {
                        System.out.println("STATE " + state + " " + detail);
                        states.add(state);
                        logs.add("STATE " + state + " " + detail);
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
            tv.startPairing(() -> {
                try {
                    assertTrue("код не появился на «ТВ»", server.codeIssued.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
                return CODE;
            });
            assertTrue("не дождались CONNECTED: " + logs,
                    waitState(states, RemoteTV.State.CONNECTED, 10_000));
            assertEquals(AUTH_KEY, identity.authKeyFor("ugoos:" + SERIAL));

            tv.pressKey(RemoteKey.DPAD_UP);
            tv.releaseKey(RemoteKey.DPAD_UP);
            // сервер уже получил check-connection; ждём «kd up» и «ku up»
            List<String> commands = server.awaitCommands(3, 5_000);
            assertEquals("kd up", commands.get(1));
            assertEquals("ku up", commands.get(2));

            // reconnect: ключ берётся из IdentityStore, повторное сопряжение не нужно
            tv.disconnect();
            tv.connect();
            assertTrue("не дождались CONNECTED после переподключения: " + logs,
                    waitState(states, RemoteTV.State.CONNECTED, 10_000));
        } finally {
            tv.close();
        }
    }

    /** Ждём нужное состояние, пропуская промежуточные. */
    private static boolean waitState(BlockingQueue<RemoteTV.State> states,
                                     RemoteTV.State expected, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            RemoteTV.State state = states.poll(200, TimeUnit.MILLISECONDS);
            if (state == expected) {
                return true;
            }
        }
        return false;
    }

    /** Сервер по декомпилу KryonetServer. */
    private static final class FakeUgoosServer implements AutoCloseable {
        private final ServerSocket tcp = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        private final DatagramSocket udp = new DatagramSocket(0, InetAddress.getLoopbackAddress());
        private final KeyPair rsa;
        private final Map<Integer, Conn> byId = new ConcurrentHashMap<>();
        private final Map<String, Conn> byUdpSource = new ConcurrentHashMap<>();
        private final List<String> commands = Collections.synchronizedList(new ArrayList<>());
        private final java.util.concurrent.atomic.AtomicInteger nextId =
                new java.util.concurrent.atomic.AtomicInteger(1);
        final CountDownLatch codeIssued = new CountDownLatch(1);
        final java.util.concurrent.atomic.AtomicInteger knownKeyAccepts =
                new java.util.concurrent.atomic.AtomicInteger();
        private volatile boolean closed;

        FakeUgoosServer() throws Exception {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            rsa = generator.generateKeyPair();
            Thread acceptThread = new Thread(this::acceptLoop, "fake-ugoos-tcp");
            acceptThread.setDaemon(true);
            acceptThread.start();
            Thread udpThread = new Thread(this::udpLoop, "fake-ugoos-udp");
            udpThread.setDaemon(true);
            udpThread.start();
        }

        int tcpPort() {
            return tcp.getLocalPort();
        }

        int udpPort() {
            return udp.getLocalPort();
        }

        List<String> awaitCommands(int count, long timeoutMs) throws Exception {
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (System.currentTimeMillis() < deadline) {
                synchronized (commands) {
                    if (commands.size() >= count) {
                        return new ArrayList<>(commands.subList(0, count));
                    }
                }
                Thread.sleep(20);
            }
            throw new AssertionError("не дождались команд: " + commands);
        }

        private void acceptLoop() {
            while (!closed) {
                try {
                    Socket socket = tcp.accept();
                    Thread worker = new Thread(() -> serveTcp(socket), "fake-ugoos-conn");
                    worker.setDaemon(true);
                    worker.start();
                } catch (Exception e) {
                    return;
                }
            }
        }

        private void serveTcp(Socket socket) {
            try {
                // Как настоящий Kryonet: сервер сам присылает RegisterTCP сразу после accept,
                // а TCP-данные клиента до UDP-регистрации не читает (и закрывает при попытке).
                DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
                DataOutputStream out = new DataOutputStream(socket.getOutputStream());
                int id = nextId.getAndIncrement();
                Conn conn = new Conn(socket, out, id);
                byId.put(id, conn);
                send(out, UgoosKryo.withInt(UgoosKryo.REGISTER_TCP, id));
                while (true) {
                    int length = in.readInt();
                    byte[] payload = new byte[length];
                    in.readFully(payload);
                    UgoosKryo.Incoming message = UgoosKryo.read(payload);
                    if (message.classId != UgoosKryo.KEEP_ALIVE) {
                        System.out.println("SERVER unexpected tcp: " + message);
                    }
                }
            } catch (Exception e) {
                System.out.println("SERVER tcp end: " + e);
            }
        }

        private void udpLoop() {
            byte[] buffer = new byte[65536];
            while (!closed) {
                try {
                    DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                    udp.receive(packet);
                    if (closed) {
                        return;
                    }
                    UgoosKryo.Incoming message = UgoosKryo.read(
                            java.util.Arrays.copyOf(buffer, packet.getLength()));
                    String source = packet.getAddress().getHostAddress() + ":" + packet.getPort();
                    if (message.classId == UgoosKryo.REGISTER_UDP) {
                        Conn conn = byId.get(message.value);
                        if (conn != null) {
                            byUdpSource.put(source, conn);
                            send(conn.out, UgoosKryo.withInt(UgoosKryo.REGISTER_UDP, 0));
                        }
                        continue;
                    }
                    Conn conn = byUdpSource.get(source);
                    if (conn != null) {
                        handle(conn, message);
                    }
                } catch (Exception e) {
                    if (closed) {
                        return;
                    }
                    System.out.println("SERVER udp: " + e);
                }
            }
        }

        private void handle(Conn conn, UgoosKryo.Incoming message) throws Exception {
            if (message.classId == UgoosKryo.SOME_REQUEST) {
                if ("server-identity".equals(message.text)) {
                    send(conn.out, withResponseText(0, "FakeTV\n127.0.0.1\n54555\n" + SERIAL));
                    return;
                }
                String command = aesDecryptHex(message.text);
                commands.add(command);
                if ("check-connection".equals(command)) {
                    send(conn.out, withResponseText(4, aesEncryptHex("OK")));
                }
                return;
            }
            if (message.classId == UgoosKryo.PAIRING_REQUEST) {
                if ("begin_messaging".equals(message.text)) {
                    String publicHex = hexOf(rsa.getPublic().getEncoded());
                    send(conn.out, withResponseText(3,
                            new StringBuilder(publicHex).reverse().toString()));
                    return;
                }
                String payload = new String(rsaDecrypt(hex(message.text)), StandardCharsets.UTF_8);
                if (payload.startsWith("start_auth")) {
                    String[] parts = payload.split(" ");
                    if (parts.length >= 3) {
                        // известный ключ
                        if (AUTH_KEY.equals(parts[2])) {
                            knownKeyAccepts.incrementAndGet();
                            send(conn.out, withResponseText(2, hexOf(rsaSign("SUCCESS_KEY"))));
                        } else {
                            send(conn.out, withResponseText(2, hexOf(rsaSign("FAIL_KEY"))));
                        }
                    } else {
                        codeIssued.countDown(); // сервер показал код на ТВ и молчит
                    }
                    return;
                }
                if (payload.startsWith("auth ")) {
                    boolean ok = payload.substring(5).trim().equals(CODE);
                    String answer = ok
                            ? "SUCCESS " + new StringBuilder(AUTH_KEY).reverse()
                            : "FAIL";
                    send(conn.out, withResponseText(2, hexOf(rsaSign(answer))));
                }
            }
        }

        private static byte[] withResponseText(int type, String text) {
            // SomeResponse{responseType, text}: класс 6 → 8, zigzag(type), строка.
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            UgoosKryo.writeVarint(out, UgoosKryo.SOME_RESPONSE + 2);
            UgoosKryo.writeVarint(out, UgoosKryo.zigzag(type));
            UgoosKryo.writeString(out, text);
            return out.toByteArray();
        }

        /** Протокол использует RAW RSA (проверено живым .22): без паддинга, блок слева с нулями. */
        private byte[] rsaDecrypt(byte[] data) throws Exception {
            Cipher cipher = Cipher.getInstance("RSA/ECB/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, rsa.getPrivate());
            byte[] out = cipher.doFinal(data);
            int i = 0;
            while (i < out.length - 1 && out[i] == 0) {
                i++;
            }
            return java.util.Arrays.copyOfRange(out, i, out.length);
        }

        private byte[] rsaSign(String text) throws Exception {
            byte[] msg = text.getBytes(StandardCharsets.UTF_8);
            byte[] block = new byte[256];
            System.arraycopy(msg, 0, block, block.length - msg.length, msg.length);
            Cipher cipher = Cipher.getInstance("RSA/ECB/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, rsa.getPrivate());
            return cipher.doFinal(block);
        }

        private String aesDecryptHex(String hexText) throws Exception {
            Cipher cipher = Cipher.getInstance("AES/CTR/NoPadding");
            byte[] key = AUTH_KEY.getBytes(StandardCharsets.UTF_8);
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(key));
            return new String(cipher.doFinal(hex(hexText)), StandardCharsets.UTF_8);
        }

        private String aesEncryptHex(String text) throws Exception {
            Cipher cipher = Cipher.getInstance("AES/CTR/NoPadding");
            byte[] key = AUTH_KEY.getBytes(StandardCharsets.UTF_8);
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(key));
            return hexOf(cipher.doFinal(text.getBytes(StandardCharsets.UTF_8)));
        }

        private static String hexOf(byte[] data) {
            StringBuilder sb = new StringBuilder();
            for (byte b : data) {
                sb.append(String.format("%02x", b & 0xFF));
            }
            return sb.toString();
        }

        private static byte[] hex(String text) {
            byte[] out = new byte[text.length() / 2];
            for (int i = 0; i < out.length; i++) {
                out[i] = (byte) Integer.parseInt(text.substring(i * 2, i * 2 + 2), 16);
            }
            return out;
        }

        private static void send(DataOutputStream out, byte[] payload) throws Exception {
            UgoosKryo.writeFrame(out, payload);
        }

        @Override
        public void close() throws Exception {
            closed = true;
            tcp.close();
            udp.close();
        }

        private static final class Conn {
            final Socket socket;
            final DataOutputStream out;
            final int id;

            Conn(Socket socket, DataOutputStream out, int id) {
                this.socket = socket;
                this.out = out;
                this.id = id;
            }
        }
    }
}
