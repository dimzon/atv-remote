/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * Клиент Zank Remote: приёмник на ТВ слушает UDP/1028 (текстовые команды) и TCP/1029
 * (Java writeUTF-команды). Discovery надёжнее по TCP: UDP-ответ приёмника иногда теряется
 * из-за гонки в его потоке; команды шлём по UDP. Спека — docs/protocol-zank.md.
 */
public final class ZankClient {
    /** UDP-порт команд. */
    public static final int PORT = 1028;
    /** TCP-порт служебных команд (discovery, файлы, список приложений). */
    public static final int TCP_PORT = 1029;

    private final InetAddress address;
    private final DatagramSocket udp;
    private final int udpPort;
    private final int tcpPort;

    public ZankClient(String host) throws IOException {
        this(host, PORT, TCP_PORT);
    }

    /** Явные порты — для loopback-тестов. */
    public ZankClient(String host, int udpPort, int tcpPort) throws IOException {
        this(InetAddress.getByName(host), new DatagramSocket(), udpPort, tcpPort);
    }

    ZankClient(InetAddress address, DatagramSocket udp, int udpPort, int tcpPort) {
        this.address = address;
        this.udp = udp;
        this.udpPort = udpPort;
        this.tcpPort = tcpPort;
    }

    private void send(String command) throws IOException {
        byte[] bytes = command.getBytes(StandardCharsets.UTF_8);
        udp.send(new DatagramPacket(bytes, bytes.length, new InetSocketAddress(address, udpPort)));
    }

    /**
     * Тихий зонд: TCP/1029 `writeUTF("getName")` → `readUTF()` с именем `Brand Model`.
     * TCP выбран из-за нестабильного UDP-ответа приёмника.
     */
    public String discover(int timeoutMs) throws IOException {
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(address, tcpPort), timeoutMs);
            socket.setSoTimeout(timeoutMs);
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            DataInputStream in = new DataInputStream(socket.getInputStream());
            out.writeUTF("getName");
            out.flush();
            return in.readUTF().trim();
        } finally {
            try {
                socket.close();
            } catch (Exception ignored) {
            }
        }
    }

    /** Команда без аргументов: dpadUp/Down/Left/Right/Center, home, back, click, ... */
    public void command(String command) throws IOException {
        send(command);
    }

    /** Клавиша по имени Android: keycode KEYCODE_HOME и т.п. */
    public void keycode(String name) throws IOException {
        send("keycode " + name);
    }

    /** Относительное движение курсора (мышиный режим). */
    public void move(int dx, int dy) throws IOException {
        send("move " + dx + " " + dy);
    }

    public void click() throws IOException {
        send("click");
    }

    public void close() {
        udp.close();
    }
}
