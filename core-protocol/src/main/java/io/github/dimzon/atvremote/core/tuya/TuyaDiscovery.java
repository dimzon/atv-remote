/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.tuya;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.dimzon.atvremote.core.ProtocolLog;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Обнаружение Tuya-устройств в LAN: solicited discovery (UDP 7000, 6699 GCM cmd 0x25)
 * и пассивный приём broadcast (UDP 6667, 55AA ECB / 6699 GCM).
 *
 * <p>Ключ discovery фиксирован: MD5("yGAdlopoPVldABfn"). Именно отвечая на
 * solicited-discovery, 3.5-хабы раскрывают devId/версию (на простом широковещании
 * 6667 они часто молчат). Безопасен: ни одного состояния устройства не меняет.
 */
public final class TuyaDiscovery {
    private static final int PORT_BROADCAST = 6667;
    private static final int PORT_APP = 7000;
    private static final int CMD_REQ_DEVINFO = 0x25;
    private static final byte[] UDP_KEY = md5("yGAdlopoPVldABfn");

    private TuyaDiscovery() {
    }

    public static final class Device {
        public final String devId;
        public final String ip;
        public final String version;
        public final String productKey;
        public final String uuid;

        public Device(String devId, String ip, String version, String productKey, String uuid) {
            this.devId = devId;
            this.ip = ip;
            this.version = version;
            this.productKey = productKey;
            this.uuid = uuid;
        }

        @Override
        public String toString() {
            return ip + " (" + devId + ", v" + version + ")";
        }
    }

    public static List<Device> discover(long durationMs, ProtocolLog log) {
        ProtocolLog logger = log == null ? ProtocolLog.NOOP : log;
        Map<String, Device> found = new LinkedHashMap<>();
        DatagramSocket listen6667 = null;
        DatagramSocket listen7000 = null;
        DatagramSocket sender = null;
        try {
            listen6667 = openListener(PORT_BROADCAST);
            listen7000 = openListener(PORT_APP);
            sender = new DatagramSocket();
            sender.setBroadcast(true);

            String localIp = localIpOrEmpty();
            byte[] req;
            try {
                req = TuyaFrameCodec.encode6699(1, CMD_REQ_DEVINFO,
                        ("{\"from\":\"app\",\"ip\":\"" + localIp + "\"}")
                                .getBytes(StandardCharsets.UTF_8), UDP_KEY, false);
            } catch (IOException e) {
                logger.log("tuya discovery request failed: " + e.getMessage());
                return new ArrayList<>();
            }
            long deadline = System.currentTimeMillis() + Math.max(1500, durationMs);
            long nextSend = 0;
            while (System.currentTimeMillis() < deadline) {
                long now = System.currentTimeMillis();
                if (now >= nextSend) {
                    nextSend = now + 1500;
                    try {
                        sender.send(new DatagramPacket(req, req.length,
                                InetAddress.getByName("255.255.255.255"), PORT_APP));
                        for (DatagramSocket s : new DatagramSocket[]{listen6667, listen7000}) {
                            s.setSoTimeout((int) Math.max(200, Math.min(1000, deadline - now)));
                        }
                    } catch (IOException e) {
                        logger.log("tuya discovery send failed: " + e.getMessage());
                    }
                }
                for (DatagramSocket s : new DatagramSocket[]{listen6667, listen7000}) {
                    try {
                        byte[] buf = new byte[4096];
                        DatagramPacket p = new DatagramPacket(buf, buf.length);
                        s.receive(p);
                        Device d = parse(p.getData(), p.getOffset(), p.getLength(),
                                p.getAddress().getHostAddress());
                        if (d != null && !d.devId.isEmpty()) {
                            found.put(d.devId, d);
                        }
                    } catch (IOException ignored) {
                        // Таймаут ожидания или битый пакет — продолжаем слушать.
                    }
                }
            }
        } catch (SocketException e) {
            logger.log("tuya discovery socket failed: " + e.getMessage());
        } finally {
            closeQuietly(listen6667);
            closeQuietly(listen7000);
            closeQuietly(sender);
        }
        List<Device> out = new ArrayList<>(found.values());
        logger.log("tuya discovery found " + out.size() + " device(s)");
        return out;
    }

    private static DatagramSocket openListener(int port) throws SocketException {
        DatagramSocket s = new DatagramSocket(null);
        s.setReuseAddress(true);
        s.bind(new InetSocketAddress(port));
        s.setBroadcast(true);
        s.setSoTimeout(300);
        return s;
    }

    private static Device parse(byte[] data, int offset, int length, String fromIp) {
        byte[] frame = Arrays.copyOfRange(data, offset, offset + length);
        try {
            if (frame.length < 18) {
                return null;
            }
            boolean gcm = frame[0] == 0 && frame[1] == 0 && frame[2] == 0x66 && frame[3] == (byte) 0x99;
            boolean ecb = frame[0] == 0 && frame[1] == 0 && frame[2] == 0x55 && frame[3] == (byte) 0xAA;
            if (!gcm && !ecb) {
                return null;
            }
            TuyaFrameCodec.Frame dec = TuyaFrameCodec.decodeFromDevice(frame, UDP_KEY, gcm);
            String text = new String(TuyaFrameCodec.stripVersionHeader(dec.payload),
                    StandardCharsets.UTF_8).replace("\u0000", "").trim();
            if (!text.startsWith("{")) {
                return null;
            }
            JsonObject o = JsonParser.parseString(text).getAsJsonObject();
            if (o.has("from") && "app".equals(str(o, "from")) && !o.has("gwId")) {
                return null;
            }
            String devId = str(o, "gwId");
            if (devId.isEmpty()) {
                devId = str(o, "devId");
            }
            String ip = str(o, "ip");
            if (ip.isEmpty()) {
                ip = fromIp;
            }
            return new Device(devId, ip, str(o, "version"), str(o, "productKey"), str(o, "uuid"));
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String str(JsonObject o, String key) {
        return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : "";
    }

    private static byte[] md5(String value) {
        try {
            return MessageDigest.getInstance("MD5").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("MD5 unavailable", e);
        }
    }

    private static String localIpOrEmpty() {
        DatagramSocket s = null;
        try {
            s = new DatagramSocket();
            s.connect(InetAddress.getByName("8.8.8.8"), 53);
            return s.getLocalAddress().getHostAddress();
        } catch (Exception ignored) {
            return "";
        } finally {
            if (s != null) {
                s.close();
            }
        }
    }

    private static void closeQuietly(DatagramSocket s) {
        if (s != null) {
            try {
                s.close();
            } catch (Exception ignored) {
            }
        }
    }
}
