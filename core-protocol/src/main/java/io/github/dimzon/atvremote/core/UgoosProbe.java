/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * «Обнюхивание» адреса на Ugoos-протокол (Kryonet): register-хендшейк + identity.
 * Нужно пробнику при вводе IP и скане подсети: у Ugoos нет mDNS-анонса Google,
 * но есть TCP 54555/UDP 54777, а identity отдаёт модель и serial (стабильная
 * идентичность устройства).
 */
public final class UgoosProbe {
    public static final class Info {
        public boolean tv;
        public String serial = "";
        public String model = "";
    }

    private UgoosProbe() {
    }

    public static Info identify(String host, int port, int timeoutMs, ProtocolLog log) {
        Info info = new Info();
        Socket socket = null;
        DatagramSocket udp = null;
        try {
            InetAddress address = InetAddress.getByName(host);
            socket = new Socket();
            socket.connect(new InetSocketAddress(address, port), timeoutMs);
            socket.setSoTimeout(timeoutMs);
            socket.setTcpNoDelay(true);
            DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());

            // Сервер сам присылает RegisterTCP; клиент в TCP не пишет.
            UgoosKryo.Incoming registered = await(in, UgoosKryo.REGISTER_TCP, timeoutMs);
            if (registered == null) {
                return info;
            }
            udp = new DatagramSocket();
            udp.connect(address, RemoteTvUgoos.UDP_PORT);
            sendUdp(udp, UgoosKryo.withInt(UgoosKryo.REGISTER_UDP, registered.value));
            if (await(in, UgoosKryo.REGISTER_UDP, timeoutMs) == null) {
                return info;
            }
            sendUdp(udp, UgoosKryo.withText(UgoosKryo.SOME_REQUEST, "server-identity"));
            UgoosKryo.Incoming identity = await(in, UgoosKryo.SOME_RESPONSE, timeoutMs);
            if (identity == null || identity.text == null) {
                return info;
            }
            // MODEL \n IP \n 54555 \n serial
            String[] lines = identity.text.split("\n");
            info.tv = true;
            info.model = lines.length >= 1 ? lines[0].trim() : "";
            info.serial = lines.length >= 4 ? lines[3].trim() : "";
            log.log("ugoos probe " + host + ":" + port + " -> " + info.model + " / " + info.serial);
        } catch (Exception e) {
            log.log("ugoos probe " + host + ":" + port + " failed: " + e.getMessage());
        } finally {
            if (udp != null) {
                udp.close();
            }
            if (socket != null) {
                try {
                    socket.close();
                } catch (Exception ignored) {
                }
            }
        }
        return info;
    }

    /** TCP-кадр Kryonet: [длина: int32 BE][kryo-объект]. */
    private static UgoosKryo.Incoming await(DataInputStream in, int classId, int timeoutMs)
            throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            int length = in.readInt();
            if (length <= 0 || length > 65536) {
                return null;
            }
            byte[] payload = new byte[length];
            in.readFully(payload);
            UgoosKryo.Incoming message = UgoosKryo.read(payload);
            if (message.classId == classId) {
                return message;
            }
        }
        return null;
    }

    private static void sendUdp(DatagramSocket udp, byte[] payload) throws Exception {
        udp.send(new java.net.DatagramPacket(payload, payload.length));
    }
}
