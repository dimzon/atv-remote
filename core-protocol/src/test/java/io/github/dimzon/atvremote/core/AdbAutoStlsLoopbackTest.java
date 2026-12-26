/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509KeyManager;
import javax.net.ssl.X509TrustManager;
import org.junit.Test;

/** Автодетект STLS в {@link AdbClient#connectAuto} против фейкового adbd с TLS 1.3. */
public class AdbAutoStlsLoopbackTest {
    private static final int A_CNXN = 0x4e584e43;
    private static final int A_OPEN = 0x4e45504f;
    private static final int A_OKAY = 0x59414b4f;
    private static final int A_WRTE = 0x45545257;
    private static final int A_CLSE = 0x45534c43;
    private static final int A_STLS = 0x534c5453;

    @Test
    public void connectAutoNegotiatesStlsAndRunsShell() throws Exception {
        java.security.KeyPair serverPair = rsa();
        X509Certificate serverCert = SelfSignedCert.generate(serverPair, "adbd",
                new BigInteger(64, new SecureRandom()).abs().add(BigInteger.ONE));
        ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        ExecutorService pool = Executors.newSingleThreadExecutor();
        Future<?> fake = pool.submit(() -> fakeAdbd(server, serverPair, serverCert, false));
        try (AdbLink link = AdbClient.connectAuto(
                InetAddress.getLoopbackAddress().getHostAddress(), server.getLocalPort(),
                IdentityStore.generate("client"), msg -> { })) {
            assertTrue("TLS negotiated", ((AdbClient) link).isTls());
            String out = link.shell("echo hi-tls");
            assertTrue("shell output: " + out, out.contains("hi-tls"));
        } finally {
            fake.get(10, TimeUnit.SECONDS);
            pool.shutdownNow();
            server.close();
        }
    }

    @Test
    public void connectAutoReportsTlsPairingRequiredWhenClientCertRejected() throws Exception {
        java.security.KeyPair serverPair = rsa();
        X509Certificate serverCert = SelfSignedCert.generate(serverPair, "adbd",
                new BigInteger(64, new SecureRandom()).abs().add(BigInteger.ONE));
        ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        ExecutorService pool = Executors.newSingleThreadExecutor();
        Future<?> fake = pool.submit(() -> fakeAdbd(server, serverPair, serverCert, true));
        try {
            AdbClient.connectAuto(InetAddress.getLoopbackAddress().getHostAddress(),
                    server.getLocalPort(), IdentityStore.generate("client"), msg -> { });
            fail("expected AdbPairingRequiredException");
        } catch (AdbPairingRequiredException e) {
            assertTrue("must be a TLS pairing error: " + e.getMessage(), e.isTls());
        } finally {
            pool.shutdownNow();
            server.close();
        }
    }

    private static java.security.KeyPair rsa() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        return g.generateKeyPair();
    }

    private static TrustManager[] trustManagers(final boolean rejectClient) {
        return new TrustManager[]{new X509TrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] c, String t)
                    throws CertificateException {
                if (rejectClient) {
                    throw new CertificateException("client certificate not paired");
                }
            }

            @Override public void checkServerTrusted(X509Certificate[] c, String t) {
            }

            @Override public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        }};
    }

    /** adbd: CNXN → STLS → TLS 1.3 (запрашивает клиентский сертификат) → CNXN → shell. */
    private static void fakeAdbd(ServerSocket server, java.security.KeyPair serverPair,
                                 X509Certificate serverCert, boolean rejectClient) {
        try (Socket raw = server.accept()) {
            DataInputStream rawIn = new DataInputStream(raw.getInputStream());
            DataOutputStream rawOut = new DataOutputStream(raw.getOutputStream());
            read(rawIn);
            send(rawOut, A_STLS, 1, 0, new byte[0]);
            read(rawIn);
            SSLContext sc = SSLContext.getInstance("TLS");
            sc.init(new KeyManager[]{new X509KeyManager() {
                @Override public String[] getClientAliases(String k, java.security.Principal[] i) {
                    return null;
                }

                @Override public String chooseClientAlias(String[] k, java.security.Principal[] i,
                                                          Socket s) {
                    return null;
                }

                @Override public String[] getServerAliases(String k, java.security.Principal[] i) {
                    return new String[]{"adbd"};
                }

                @Override public String chooseServerAlias(String k, java.security.Principal[] i,
                                                          Socket s) {
                    return "adbd";
                }

                @Override public X509Certificate[] getCertificateChain(String alias) {
                    return new X509Certificate[]{serverCert};
                }

                @Override public java.security.PrivateKey getPrivateKey(String alias) {
                    return serverPair.getPrivate();
                }
            }}, trustManagers(rejectClient), new SecureRandom());
            SSLSocket tls = (SSLSocket) sc.getSocketFactory().createSocket(raw,
                    raw.getInetAddress().getHostAddress(), raw.getPort(), true);
            tls.setUseClientMode(false);
            tls.setNeedClientAuth(true);
            tls.setEnabledProtocols(new String[]{"TLSv1.3"});
            tls.startHandshake();
            DataInputStream in = new DataInputStream(tls.getInputStream());
            DataOutputStream out = new DataOutputStream(tls.getOutputStream());
            send(out, A_CNXN, 0x01000001, 256 * 1024,
                    "device::\0".getBytes(StandardCharsets.ISO_8859_1));
            while (true) {
                Packet p = read(in);
                if (p.command == A_OPEN) {
                    String service = new String(p.payload, StandardCharsets.UTF_8)
                            .replace("\0", "");
                    send(out, A_OKAY, 7, p.arg0, new byte[0]);
                    String cmd = service.startsWith("shell:") ? service.substring(6) : "";
                    String result = cmd.startsWith("echo ") ? cmd.substring(5) + "\n" : "";
                    send(out, A_WRTE, 7, p.arg0, result.getBytes(StandardCharsets.UTF_8));
                    send(out, A_CLSE, 7, p.arg0, new byte[0]);
                }
            }
        } catch (Exception ignored) {
        }
    }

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

    private static Packet read(DataInputStream in) throws Exception {
        byte[] header = new byte[24];
        in.readFully(header);
        ByteBuffer b = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        int command = b.getInt();
        int arg0 = b.getInt();
        int arg1 = b.getInt();
        int len = b.getInt();
        b.getInt();
        b.getInt();
        byte[] payload = new byte[len];
        in.readFully(payload);
        return new Packet(command, arg0, arg1, payload);
    }
}
