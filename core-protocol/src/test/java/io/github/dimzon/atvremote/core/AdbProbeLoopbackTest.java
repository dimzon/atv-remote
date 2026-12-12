/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;
import org.junit.Test;

/**
 * Smoke-тест CNXN-пробы сканера ({@link AdbClient#probe}) против фальшивого adbd на loopback:
 * отвечает AUTH-токеном или CNXN-баннером — проба обязана узнать adbd; мусор и закрытый порт —
 * отклонить. Проба используется сканом подсети и ручным добавлением (явный порт 5555).
 */
public class AdbProbeLoopbackTest {
    private static final int A_CNXN = 0x4e584e43;
    private static final int A_AUTH = 0x48545541;
    private static final ProtocolLog LOG = message -> { };

    @Test(timeout = 15000)
    public void probeDetectsAuthReply() throws Exception {
        int port = serveOnce((in, out) -> {
            readPacket(in); // съедаем CNXN клиента целиком, дальше отвечаем по-своему
            byte[] token = new byte[20];
            for (int i = 0; i < token.length; i++) {
                token[i] = (byte) (i + 1);
            }
            sendPacket(out, A_AUTH, 1, 0, token);
        });
        assertTrue(AdbClient.probe("127.0.0.1", port, 3000, LOG));
    }

    @Test(timeout = 15000)
    public void probeDetectsCnxnBanner() throws Exception {
        int port = serveOnce((in, out) -> {
            readPacket(in);
            sendPacket(out, A_CNXN, 0x01000001, 256 * 1024,
                    "device::ro.product.model=Test\0".getBytes(StandardCharsets.UTF_8));
        });
        assertTrue(AdbClient.probe("127.0.0.1", port, 3000, LOG));
    }

    @Test(timeout = 15000)
    public void probeRejectsGarbage() throws Exception {
        int port = serveOnce((in, out) -> {
            readPacket(in);
            out.write(new byte[24]); // нули: magic не бьётся
            out.flush();
        });
        assertFalse(AdbClient.probe("127.0.0.1", port, 3000, LOG));
    }

    @Test(timeout = 15000)
    public void probeRejectsClosedPort() throws Exception {
        ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        int port = server.getLocalPort();
        server.close(); // порт свободен: connect получит отказ
        assertFalse(AdbClient.probe("127.0.0.1", port, 1000, LOG));
    }

    private interface Handler {
        void handle(DataInputStream in, DataOutputStream out) throws Exception;
    }

    /** Одноразовый фальшивый adbd на эфемерном порту; возвращает порт сервера. */
    private static int serveOnce(Handler handler) throws Exception {
        ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        int port = server.getLocalPort();
        Thread thread = new Thread(() -> {
            try (Socket socket = server.accept()) {
                socket.setSoTimeout(5000);
                handler.handle(new DataInputStream(socket.getInputStream()),
                        new DataOutputStream(socket.getOutputStream()));
            } catch (Exception ignored) {
                // клиент пробы мог закрыть сокет раньше — серверу неважно
            } finally {
                try {
                    server.close();
                } catch (IOException ignored) {
                }
            }
        });
        thread.setDaemon(true);
        thread.start();
        return port;
    }

    private static void sendPacket(DataOutputStream out, int command, int arg0, int arg1,
                                   byte[] payload) throws IOException {
        CRC32 crc = new CRC32();
        crc.update(payload);
        ByteBuffer header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        header.putInt(command);
        header.putInt(arg0);
        header.putInt(arg1);
        header.putInt(payload.length);
        header.putInt((int) crc.getValue());
        header.putInt(command ^ 0xFFFFFFFF);
        out.write(header.array());
        out.write(payload);
        out.flush();
    }

    private static void readPacket(DataInputStream in) throws IOException {
        byte[] header = new byte[24];
        in.readFully(header);
        ByteBuffer buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        buffer.getInt();
        buffer.getInt();
        buffer.getInt();
        int length = buffer.getInt();
        if (length < 0 || length > 1024 * 1024) {
            throw new IOException("bad length");
        }
        byte[] payload = new byte[length];
        in.readFully(payload);
    }
}
