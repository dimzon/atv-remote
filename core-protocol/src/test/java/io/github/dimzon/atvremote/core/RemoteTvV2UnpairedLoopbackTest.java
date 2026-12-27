/*
 * ATV Remote — собственный пульт для ТВ-боксов Android TV.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.net.InetAddress;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import org.junit.Test;

/**
 * ТВ в TLS 1.3 отклоняет незнакомый клиентский сертификат уже после завершения
 * handshake — алертом certificate_unknown на первом чтении. Это не обрыв связи, а
 * требование сопряжения: состояние должно стать PAIRING_REQUIRED, а не уходить в
 * бесконечный RECONNECTING (живой лог Grundig Android UHD TV).
 */
public class RemoteTvV2UnpairedLoopbackTest {
    private static TrustManager rejectAllClients() {
        return new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType)
                    throws CertificateException {
                // Как настоящий ТВ на Android: проверка сертификата занимает заметное время.
                // Клиент в TLS 1.3 уже завершил handshake и шлёт configure, когда приходит
                // алерт certificate_unknown (именно так это выглядит в живом логе Grundig).
                try {
                    Thread.sleep(500);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                throw new CertificateException("unknown client certificate");
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) {
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        };
    }

    @Test
    public void certificateUnknownAfterTls13HandshakeRequestsPairing() throws Exception {
        IdentityStore phone = IdentityStore.generate("Phone");
        IdentityStore tv = IdentityStore.generate("TV");
        SSLContext serverContext = SSLContext.getInstance("TLS");
        serverContext.init(tv.keyManagers(), new TrustManager[]{rejectAllClients()}, null);
        SSLServerSocket server = (SSLServerSocket) serverContext.getServerSocketFactory()
                .createServerSocket(0, 1, InetAddress.getLoopbackAddress());
        server.setNeedClientAuth(true);
        int port = server.getLocalPort();

        final AtomicReference<String> serverError = new AtomicReference<>();
        Thread serverThread = new Thread(() -> {
            try (SSLSocket socket = (SSLSocket) server.accept()) {
                socket.startHandshake();
            } catch (Exception e) {
                serverError.set(e.toString());
            }
        }, "test-tv-reject");
        serverThread.setDaemon(true);
        serverThread.start();

        final CountDownLatch settled = new CountDownLatch(1);
        final AtomicReference<RemoteTV.State> stateRef = new AtomicReference<>();
        final AtomicReference<String> detailRef = new AtomicReference<>();
        RemoteTV remote = RemoteTV.create(RemoteTV.V2, "127.0.0.1", port, "Phone", phone,
                ProtocolLog.NOOP, new RemoteTV.Listener() {
                    @Override
                    public void onState(RemoteTV.State state, String detail) {
                        if (state == RemoteTV.State.PAIRING_REQUIRED
                                || state == RemoteTV.State.RECONNECTING
                                || state == RemoteTV.State.CONNECTED) {
                            stateRef.compareAndSet(null, state);
                            detailRef.set(detail);
                            settled.countDown();
                        }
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
            remote.setActive(true);
            remote.connect();
            assertTrue("no state transition", settled.await(10, TimeUnit.SECONDS));
            assertEquals("TV rejected the client certificate: pairing required, detail="
                            + detailRef.get() + ", server=" + serverError.get(),
                    RemoteTV.State.PAIRING_REQUIRED, stateRef.get());
            assertEquals(RemoteTV.State.PAIRING_REQUIRED, remote.state());
        } finally {
            remote.close();
            server.close();
        }
    }

    @Test
    public void recognizesCertificateRejectionAlerts() {
        // Android/BoringSSL (живой лог Grundig).
        assertTrue(RemoteTvV2.isCertificateRejection(new javax.net.ssl.SSLProtocolException(
                "Read error: ssl=0xb4000078f0276d98: Failure in SSL library, usually a protocol error\n"
                        + "error:10000416:SSL routines:OPENSSL_internal:SSLV3_ALERT_CERTIFICATE_UNKNOWN")));
        // Desktop JSSE.
        assertTrue(RemoteTvV2.isCertificateRejection(new javax.net.ssl.SSLHandshakeException(
                "Received fatal alert: certificate_unknown")));
        assertTrue(RemoteTvV2.isCertificateRejection(new javax.net.ssl.SSLHandshakeException(
                "Received fatal alert: bad_certificate")));
        // Обычный обрыв — не повод для сопряжения.
        assertFalse(RemoteTvV2.isCertificateRejection(new java.io.IOException("connection reset")));
    }
}
