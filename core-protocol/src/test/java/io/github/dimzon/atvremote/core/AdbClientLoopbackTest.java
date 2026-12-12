/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.Test;

/**
 * ADB-клиент против фальшивого adbd на loopback: CNXN → AUTH (подпись токена нашим
 * ключом проверяется на «устройстве») → CNXN → shell-сервис (OPEN/OKAY/WRTE/CLSE).
 * Доказывает формат пакетов, подпись SHA1withRSA и формат shell-команд — то, что потом
 * идёт на живой бокс.
 */
public class AdbClientLoopbackTest {
    private static final int A_CNXN = 0x4e584e43;
    private static final int A_AUTH = 0x48545541;
    private static final int A_OPEN = 0x4e45504f;
    private static final int A_OKAY = 0x59414b4f;
    private static final int A_WRTE = 0x45545257;
    private static final int A_CLSE = 0x45534c43;

    @Test
    public void connectsSignsTokenAndRunsShell() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048); // ADB-блоб — фиксированно 2048 бит
        KeyPair keys = generator.generateKeyPair();
        final byte[] token = new byte[20];
        for (int i = 0; i < token.length; i++) {
            token[i] = (byte) (i * 7 + 1);
        }
        final Map<String, String> executed = new HashMap<>();
        final Exception[] serverError = new Exception[1];

        ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        ExecutorService pool = Executors.newSingleThreadExecutor();
        Future<?> fake = pool.submit(() -> {
            try (java.net.Socket socket = server.accept()) {
                DataInputStream in = new DataInputStream(socket.getInputStream());
                DataOutputStream out = new DataOutputStream(socket.getOutputStream());

                Packet cnxn = read(in);
                assertEquals(A_CNXN, cnxn.command);
                String banner = new String(cnxn.payload, StandardCharsets.ISO_8859_1);
                assertTrue("banner должен быть host:", banner.startsWith("host"));

                // Ключ неизвестен: отдаём токен, ждём подпись и проверяем её нашим ключом.
                send(out, A_AUTH, 1, 0, token);
                Packet auth = read(in);
                assertEquals(A_AUTH, auth.command);
                assertEquals(2, auth.arg0); // AUTH_SIGNATURE
                // Проверка как у настоящего adbd: публичная операция, хвост EM — сам токен
                // (не SHA1(token)): подпись строится вручную с DigestInfo-заголовком.
                java.security.interfaces.RSAPublicKey pub =
                        (java.security.interfaces.RSAPublicKey) keys.getPublic();
                java.math.BigInteger em = new java.math.BigInteger(1, auth.payload)
                        .modPow(pub.getPublicExponent(), pub.getModulus());
                byte[] emBytes = new byte[256];
                byte[] emRaw = em.toByteArray();
                System.arraycopy(emRaw, Math.max(0, emRaw.length - 256), emBytes,
                        Math.max(0, 256 - emRaw.length), Math.min(256, emRaw.length));
                org.junit.Assert.assertArrayEquals("подпись токена (adbd-формат)",
                        token, java.util.Arrays.copyOfRange(emBytes, emBytes.length - token.length,
                                emBytes.length));

                // Пользователь «разрешил» — отдаём CNXN.
                send(out, A_CNXN, 0x01000001, 256 * 1024,
                        "device::ro.product.name=x3;ro.product.model=Model-X3;\0"
                                .getBytes(StandardCharsets.ISO_8859_1));

                // Один shell-сервис: input keyevent 22.
                Packet open = read(in);
                assertEquals(A_OPEN, open.command);
                String service = new String(open.payload, StandardCharsets.UTF_8)
                        .replace("\0", "");
                assertEquals("shell:input keyevent 22", service);
                int hostLocal = open.arg0;
                int deviceLocal = 7;
                send(out, A_OKAY, deviceLocal, hostLocal, new byte[0]);
                send(out, A_WRTE, deviceLocal, hostLocal, "".getBytes(StandardCharsets.UTF_8));
                send(out, A_CLSE, deviceLocal, hostLocal, new byte[0]);
                Packet ackOkay = read(in);
                assertEquals(A_OKAY, ackOkay.command);
                Packet ackClose = read(in);
                assertEquals(A_CLSE, ackClose.command);
                executed.put(service, "ok");
            } catch (Exception e) {
                serverError[0] = e;
            }
        });

        ProtocolLog log = message -> System.out.println("[test] " + message);
        try {
            AdbClient client = AdbClient.connect(InetAddress.getLoopbackAddress().getHostAddress(),
                    server.getLocalPort(), keys, log);
            try {
                client.shell("input keyevent 22");
            } finally {
                client.close();
            }
        } finally {
            fake.get(10, java.util.concurrent.TimeUnit.SECONDS);
            pool.shutdownNow();
            server.close();
        }
        if (serverError[0] != null) {
            throw new AssertionError("server side failed", serverError[0]);
        }
        assertEquals("ok", executed.get("shell:input keyevent 22"));
        assertTrue("shell должен был выполниться", executed.containsKey("shell:input keyevent 22"));
    }

    @Test
    public void publicKeyBlobIs524BytesAndPublicKeyIsSentWhenNeeded() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048); // ADB-блоб — фиксированно 2048 бит
        KeyPair keys = generator.generateKeyPair();
        byte[] blob = AdbClient.publicKeyBlob(keys);
        assertEquals(524, blob.length);
        ByteBuffer buffer = ByteBuffer.wrap(blob).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(64, buffer.getInt()); // 2048 бит = 64 слова

        // Тест «ключа нет на ТВ»: на второй токен клиент шлёт публичный ключ.
        ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        ExecutorService pool = Executors.newSingleThreadExecutor();
        final byte[] token = new byte[20];
        Future<?> fake = pool.submit(() -> {
            try (java.net.Socket socket = server.accept()) {
                DataInputStream in = new DataInputStream(socket.getInputStream());
                DataOutputStream out = new DataOutputStream(socket.getOutputStream());
                read(in); // CNXN
                send(out, A_AUTH, 1, 0, token);
                Packet signature = read(in);
                assertEquals(2, signature.arg0);
                send(out, A_AUTH, 1, 0, token); // ключ незнаком — просим ещё раз
                Packet publicKey = read(in);
                assertEquals(3, publicKey.arg0);
                String payload = new String(publicKey.payload, StandardCharsets.US_ASCII);
                int space = payload.indexOf(' ');
                assertTrue("ключ и userinfo разделены пробелом", space > 600);
                String base64 = payload.substring(0, space);
                assertTrue("ключ — base64 (524 байта -> >690 символов)",
                        base64.matches("[A-Za-z0-9+/]+=*") && base64.length() > 690);
                send(out, A_CNXN, 0x01000001, 256 * 1024,
                        "device::\0".getBytes(StandardCharsets.ISO_8859_1));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        ProtocolLog log = message -> { };
        try (AdbClient client = AdbClient.connect(
                InetAddress.getLoopbackAddress().getHostAddress(), server.getLocalPort(),
                keys, log)) {
            // только рукопожатие
        } finally {
            fake.get(10, java.util.concurrent.TimeUnit.SECONDS);
            pool.shutdownNow();
            server.close();
        }
    }

    // ---------------------------------------------------------------- утилиты

    private static final class Packet {
        final int command;
        final int arg0;
        final int arg1;
        final byte[] payload;

        Packet(int command, int arg0, int arg1, byte[] payload) {
            this.command = command;
            this.arg0 = arg0;
            this.arg1 = arg1;
            this.payload = payload;
        }
    }

    private static Packet read(DataInputStream in) throws Exception {
        byte[] header = new byte[24];
        in.readFully(header);
        ByteBuffer buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        int command = buffer.getInt();
        int arg0 = buffer.getInt();
        int arg1 = buffer.getInt();
        int length = buffer.getInt();
        buffer.getInt(); // crc
        int magic = buffer.getInt();
        assertEquals(command ^ 0xFFFFFFFF, magic);
        byte[] payload = new byte[length];
        in.readFully(payload);
        return new Packet(command, arg0, arg1, payload);
    }

    private static void send(DataOutputStream out, int command, int arg0, int arg1,
                             byte[] payload) throws Exception {
        ByteBuffer header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        header.putInt(command);
        header.putInt(arg0);
        header.putInt(arg1);
        header.putInt(payload.length);
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(payload);
        header.putInt((int) crc.getValue());
        header.putInt(command ^ 0xFFFFFFFF);
        out.write(header.array());
        out.write(payload);
        out.flush();
    }
}
