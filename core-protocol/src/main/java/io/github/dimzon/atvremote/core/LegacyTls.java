/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import java.io.IOException;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;

/** TLS с поддержкой старых протоколов/шифров, которые отключены на Android 10+. */
public final class LegacyTls {
    private LegacyTls() {
    }

    public static SSLSocket connect(InetAddress host, int port, IdentityStore identity,
                                    boolean trustAll, String deviceKey, int timeoutMs,
                                    ProtocolLog log) throws Exception {
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(identity.keyManagers(), identity.trustManagers(trustAll, deviceKey), null);
        SSLSocket socket = (SSLSocket) context.getSocketFactory().createSocket();
        socket.connect(new java.net.InetSocketAddress(host, port), timeoutMs);
        socket.setSoTimeout(timeoutMs);
        socket.setTcpNoDelay(true);
        socket.setKeepAlive(true);

        // Включаем все поддерживаемые провайдером протоколы (включая TLSv1/TLSv1.1),
        // потому что старые ТВ-боксы часто говорят только по ним.
        String[] supported = socket.getSupportedProtocols();
        List<String> protocols = new ArrayList<>();
        for (String preferred : Arrays.asList("TLSv1.3", "TLSv1.2", "TLSv1.1", "TLSv1")) {
            for (String candidate : supported) {
                if (candidate.equals(preferred)) {
                    protocols.add(candidate);
                }
            }
        }
        if (!protocols.isEmpty()) {
            socket.setEnabledProtocols(protocols.toArray(new String[0]));
        }
        // НЕ включаем всё подряд: старые серверы иногда закрывают соединение на ClientHello
        // с экзотическими наборами (анонимные/экспортные). Оставляем дефолтные suite как в оригинале.
        String[] suites = socket.getEnabledCipherSuites();
        log.log("TLS protocols=" + Arrays.toString(socket.getEnabledProtocols()));
        log.log("TLS suites=" + suites.length);
        socket.startHandshake();
        log.log("TLS handshake OK: " + socket.getSession().getProtocol());
        return socket;
    }
}
