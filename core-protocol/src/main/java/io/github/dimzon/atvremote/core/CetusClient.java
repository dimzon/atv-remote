/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Клиент локального протокола CetusPlay / Wukong (UDP 12305). Формат и коды команд
 * выведены из APK `CetusPlay For TV 3.9.4.0` и клиента 4.9.6.592, см. analysis/cetusplay.
 *
 * <p>Пакет: 24-байтовый big-endian заголовок (47123, 20120222, cmd, arg1, arg2, len)
 * и полезная нагрузка. Клавиша — cmd 2081 с Android keyCode в arg1; свайп — 2113
 * (float bits x/y); тап — 2114.
 */
public final class CetusClient {
    public static final int PORT = 12305;
    public static final int MAGIC1 = 47123;
    public static final int MAGIC2 = 20120222;

    public static final int CMD_DISCOVER = 2073;
    /** Ответ на discovery: arg1=38 → имя, модель, продукт, host, канал (len-prefixed строки). */
    public static final int CMD_DISCOVERED = 2080;
    public static final int CMD_KEY = 2081;
    public static final int CMD_VOLUME = 2083;
    public static final int CMD_CONNECT = 2086;
    public static final int CMD_CONNECTED = 2087;
    public static final int CMD_MOUSE = 2088;
    public static final int CMD_CURSOR = 2089;
    public static final int CMD_SWIPE = 2113;
    public static final int CMD_TAP = 2114;

    private final InetAddress address;
    private final DatagramSocket udp;
    private final int port;

    public CetusClient(String host) throws IOException {
        this(host, PORT);
    }

    /** Явный порт — для loopback-тестов поверх протокола. */
    public CetusClient(String host, int port) throws IOException {
        this(InetAddress.getByName(host), new DatagramSocket(), port);
    }

    /** Конструктор для тестов с поддельным сокетом. */
    CetusClient(InetAddress address, DatagramSocket udp) {
        this(address, udp, PORT);
    }

    CetusClient(InetAddress address, DatagramSocket udp, int port) {
        this.address = address;
        this.udp = udp;
        this.port = port;
    }

    /** Пакет вwire-формате — отдельно, чтобы тест мог сверить золотые байты. */
    public static byte[] packet(int cmd, int arg1, int arg2, byte[] payload) {
        int length = payload == null ? 0 : payload.length;
        ByteBuffer buffer = ByteBuffer.allocate(24 + length).order(ByteOrder.BIG_ENDIAN);
        buffer.putInt(MAGIC1).putInt(MAGIC2).putInt(cmd).putInt(arg1).putInt(arg2)
                .putInt(length);
        if (length > 0) {
            buffer.put(payload, 0, length);
        }
        return buffer.array();
    }

    /** Заголовок разобранного входящего пакета. */
    public static final class Incoming {
        public final int cmd;
        public final int arg1;
        public final int arg2;
        public final String text;

        Incoming(int cmd, int arg1, int arg2, String text) {
            this.cmd = cmd;
            this.arg1 = arg1;
            this.arg2 = arg2;
            this.text = text;
        }
    }

    /** Разбор пакета; null — не наш протокол. */
    public static Incoming parse(byte[] data) {
        if (data == null || data.length < 24) {
            return null;
        }
        ByteBuffer buffer = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN);
        if (buffer.getInt() != MAGIC1 || buffer.getInt() != MAGIC2) {
            return null;
        }
        int cmd = buffer.getInt();
        int arg1 = buffer.getInt();
        int arg2 = buffer.getInt();
        int length = buffer.getInt();
        if (length < 0 || 24 + length > data.length) {
            return null;
        }
        String text = length == 0 ? "" : new String(data, 24, length, StandardCharsets.UTF_8);
        return new Incoming(cmd, arg1, arg2, text);
    }

    private void send(int cmd, int arg1, int arg2, byte[] payload) throws IOException {
        byte[] bytes = packet(cmd, arg1, arg2, payload);
        udp.send(new DatagramPacket(bytes, bytes.length, new InetSocketAddress(address, port)));
    }

    /** Hello/обнаружение: сервер отвечает 2087 и запоминает адрес клиента. */
    public String connect(String name, int timeoutMs) throws IOException {
        String json = "{\"name\":\"" + name.replace("\"", "") + "\",\"channel\":\"atv-remote\"}";
        send(CMD_CONNECT, 30, 0, json.getBytes(StandardCharsets.UTF_8));
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            byte[] data = new byte[2048];
            DatagramPacket reply = new DatagramPacket(data, data.length);
            udp.setSoTimeout((int) Math.max(1, deadline - System.currentTimeMillis()));
            udp.receive(reply);
            Incoming incoming = parse(reply.getData());
            if (incoming != null && incoming.cmd == CMD_CONNECTED) {
                return incoming.text;
            }
        }
        throw new IOException("CetusPlay: no connect reply");
    }

    /**
     * Тихий зонд: 2073 (arg1=38) → 2080; сервер не показывает toast и не запоминает клиента.
     * Возвращает имя устройства из первого len-prefixed поля ответа.
     */
    public String discover(int timeoutMs) throws IOException {
        send(CMD_DISCOVER, 38, 0, null);
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            byte[] data = new byte[2048];
            DatagramPacket reply = new DatagramPacket(data, data.length);
            udp.setSoTimeout((int) Math.max(1, deadline - System.currentTimeMillis()));
            udp.receive(reply);
            Incoming incoming = parse(reply.getData());
            if (incoming != null && incoming.cmd == CMD_DISCOVERED) {
                ByteBuffer info = ByteBuffer.wrap(reply.getData(), 24, reply.getLength() - 24)
                        .order(ByteOrder.BIG_ENDIAN);
                if (info.remaining() < 4) {
                    return "";
                }
                int length = info.getInt();
                if (length < 0 || length > info.remaining()) {
                    return "";
                }
                byte[] name = new byte[length];
                info.get(name);
                return new String(name, StandardCharsets.UTF_8);
            }
        }
        throw new IOException("CetusPlay: no discovery reply");
    }

    /** Полное нажатие клавиши (DOWN+UP на стороне сервера). */
    public void key(int keyCode) throws IOException {
        send(CMD_KEY, keyCode, 0, null);
    }

    /** Клавиша с состоянием (1/2 — вниз/вверх, как у оригинального клиента). */
    public void key(int keyCode, int action) throws IOException {
        send(CMD_KEY, keyCode, action, null);
    }

    public void swipe(float dx, float dy) throws IOException {
        send(CMD_SWIPE, Float.floatToIntBits(dx), Float.floatToIntBits(dy), null);
    }

    public void tap() throws IOException {
        send(CMD_TAP, 0, 0, null);
    }

    /**
     * Мышь (оверлей-курсор сервера): относительный сдвиг в долях экрана — arg1/arg2 как
     * float-биты, payload int32 BE > 0 включает/двигает курсор (CetusPlay CursorView).
     */
    public void mouseMove(float dx, float dy) throws IOException {
        send(CMD_MOUSE, Float.floatToIntBits(dx), Float.floatToIntBits(dy),
                new byte[]{0, 0, 0, 1});
    }

    public void close() {
        udp.close();
    }
}
