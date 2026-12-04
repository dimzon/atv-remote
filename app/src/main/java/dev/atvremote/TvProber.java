/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package dev.atvremote;

import dev.atvremote.core.IdentityStore;
import dev.atvremote.core.LegacyTls;
import dev.atvremote.core.PacketCodec;
import dev.atvremote.core.ProtocolLog;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.InetAddress;
import java.security.cert.X509Certificate;
import javax.net.ssl.SSLSocket;

/**
 * Активная проверка адреса: «это ТВ старого протокола или нет». Не сопрягает — только
 * определяет устройство и сертификат. Работает и для IPv4, и для IPv6 (включая зону).
 */
public final class TvProber {
    public static final class Result {
        public boolean tv;
        public boolean paired;
        public String fingerprint;
        public String name;
    }

    private TvProber() {
    }

    public static Result probe(String host, int port, IdentityStore identity, String fallbackName,
                               ProtocolLog log) {
        Result result = new Result();
        if (host == null) {
            return result;
        }
        // Сначала порт управления: если наш identity уже сопряжён — handshake пройдёт.
        if (tryPort(host, port, identity, fallbackName, log, result, false)) {
            return result;
        }
        // Иначе пробуем порт сопряжения: там сервер принимает любые клиентские сертификаты,
        // и одного успешного handshake достаточно, чтобы считать устройство ТВ.
        result = new Result();
        if (tryPort(host, port + 1, identity, fallbackName, log, result, true)) {
            result.tv = true;
        }
        result.paired = false;
        return result;
    }

    private static boolean tryPort(String host, int port, IdentityStore identity, String name,
                                   ProtocolLog log, Result result, boolean pairingPort) {
        SSLSocket socket = null;
        try {
            socket = LegacyTls.connect(InetAddress.getByName(host), port, identity, true,
                    host + ":" + port, 900, log);
            socket.setSoTimeout(900);
            X509Certificate[] chain = (X509Certificate[]) socket.getSession().getPeerCertificates();
            if (chain == null || chain.length == 0) {
                return false;
            }
            X509Certificate cert = chain[0];
            result.fingerprint = IdentityStore.fingerprint(cert);
            result.paired = identity.isTrusted(cert);
            result.name = name == null || name.isEmpty() ? cert.getSubjectX500Principal().getName() : name;

            if (pairingPort) {
                return true; // Polo говорит JSON-ом, бинарный CONFIGURE тут не нужен
            }
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            out.write(new PacketCodec().interactive(true));
            out.write(new PacketCodec().configureVirtualRemote("ATV Remote"));
            out.flush();
            DataInputStream in = new DataInputStream(socket.getInputStream());
            for (int i = 0; i < 8; i++) {
                byte[] header = new byte[4];
                in.readFully(header);
                byte[] payload = new byte[PacketCodec.payloadLength(header)];
                in.readFully(payload);
                PacketCodec.Packet packet = PacketCodec.decode(join(header, payload));
                if (packet.type == PacketCodec.MT_CONFIGURE_SUCCESS) {
                    result.tv = true;
                    return true;
                }
                if (packet.type == PacketCodec.MT_CONFIGURE_FAILURE) {
                    return false;
                }
                // PING / HIDEIME / DEVELOPER_STATUS — пропускаем, ждём CONFIGURE_SUCCESS
            }
        } catch (Exception e) {
            log.log("probe " + host + ":" + port + " failed: " + e);
        } finally {
            if (socket != null) {
                try {
                    socket.close();
                } catch (Exception ignored) {
                }
            }
        }
        return false;
    }

    private static byte[] join(byte[] header, byte[] payload) {
        byte[] out = new byte[header.length + payload.length];
        System.arraycopy(header, 0, out, 0, header.length);
        System.arraycopy(payload, 0, out, header.length, payload.length);
        return out;
    }
}
