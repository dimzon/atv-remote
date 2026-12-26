/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.tlsadb;

import static org.junit.Assert.assertTrue;

import io.github.dimzon.atvremote.core.IdentityStore;
import io.github.dimzon.atvremote.core.ProtocolLog;
import io.github.dimzon.atvremote.core.SelfSignedCert;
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
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509KeyManager;
import javax.net.ssl.X509TrustManager;
import org.junit.Test;

/**
 * Сквозной loopback-тест TLS-ADB: клиент → STLS → TLS 1.3 → CNXN → shell,
 * против фальшивого adbd с реальным TLS 1.3 на JVM. Устройства не нужны.
 * SPAKE2-рукопожатие не повторяем здесь (оно покрыто Spake2Test + AesGcmCipherTest).
 */
public class AdbTlsLoopbackTest {
    private static final int A_CNXN = 0x4e584e43;
    private static final int A_OPEN = 0x4e45504f;
    private static final int A_OKAY = 0x59414b4f;
    private static final int A_WRTE = 0x45545257;
    private static final int A_CLSE = 0x45534c43;
    private static final int A_STLS = 0x534c5453;
    private static final int A_AUTH = 0x48545541;

    @Test
    public void stlsConnectAndShell() throws Exception {
        IdentityStore identity = IdentityStore.generate("Test");
        AdbTlsIdentity tlsIdentity = AdbTlsIdentity.from(identity);

        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048, new SecureRandom());
        java.security.KeyPair serverPair = g.generateKeyPair();
        X509Certificate serverCert = SelfSignedCert.generate(
                serverPair, "adbd", new BigInteger(64, new SecureRandom()).abs().add(BigInteger.ONE));

        ServerSocket rawServer = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        List<String> commands = Collections.synchronizedList(new ArrayList<>());
        ExecutorService pool = Executors.newSingleThreadExecutor();
        pool.submit(() -> fakeStlsAdbd(rawServer, serverPair, serverCert, commands));

        ProtocolLog log = message -> System.out.println("[tls] " + message);
        AdbTlsConnection connection = AdbTlsConnection.connect(
                InetAddress.getLoopbackAddress().getHostAddress(), rawServer.getLocalPort(),
                tlsIdentity, log);
        try {
            String out = connection.shell("echo hello");
            assertTrue("shell output contains hello: " + out, out.contains("hello"));
            assertTrue("command recorded: " + commands, commands.contains("echo hello"));
        } finally {
            connection.close();
            pool.shutdownNow();
            rawServer.close();
        }
    }

    @Test
    public void classicAuthInsteadOfStlsFails() throws Exception {
        IdentityStore identity = IdentityStore.generate("Test");
        AdbTlsIdentity tlsIdentity = AdbTlsIdentity.from(identity);
        ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        ExecutorService pool = Executors.newSingleThreadExecutor();
        pool.submit(() -> {
            try (Socket s = server.accept()) {
                DataInputStream in = new DataInputStream(s.getInputStream());
                DataOutputStream out = new DataOutputStream(s.getOutputStream());
                read(in);
                send(out, A_AUTH, 1, 0, new byte[20]);
            } catch (Exception ignored) {
            }
        });
        try {
            AdbTlsConnection.connect(InetAddress.getLoopbackAddress().getHostAddress(),
                    server.getLocalPort(), tlsIdentity, ProtocolLog.NOOP);
        } catch (Exception e) {
            String msg = e.getMessage() == null ? "" : e.getMessage();
            assertTrue("expected classic auth error: " + msg,
                    msg.contains("AUTH") || msg.contains("classic"));
            return;
        } finally {
            pool.shutdownNow();
            server.close();
        }
        throw new AssertionError("expected failure");
    }

    /** adbd: принимает CNXN, отвечает STLS, поднимает TLS 1.3, шлёт CNXN и обслуживает shell. */
    private static void fakeStlsAdbd(ServerSocket server, java.security.KeyPair serverPair,
                                     X509Certificate serverCert, List<String> commands) {
        try (Socket raw = server.accept()) {
            DataInputStream rawIn = new DataInputStream(raw.getInputStream());
            DataOutputStream rawOut = new DataOutputStream(raw.getOutputStream());
            read(rawIn);
            send(rawOut, A_STLS, 1, 0, new byte[0]);
            read(rawIn); // STLS от клиента

            SSLContext sc = SSLContext.getInstance("TLS");
            sc.init(new KeyManager[]{new X509KeyManager() {
                @Override public String[] getClientAliases(String keyType, java.security.Principal[] issuers) {
                    return new String[]{"adbd"};
                }

                @Override public String chooseClientAlias(String[] keyType, java.security.Principal[] issuers,
                                                          Socket socket) {
                    return "adbd";
                }

                @Override public String[] getServerAliases(String keyType, java.security.Principal[] issuers) {
                    return new String[]{"adbd"};
                }

                @Override public String chooseServerAlias(String keyType, java.security.Principal[] issuers,
                                                          Socket socket) {
                    return "adbd";
                }

                @Override public X509Certificate[] getCertificateChain(String alias) {
                    return new X509Certificate[]{serverCert};
                }

                @Override public java.security.PrivateKey getPrivateKey(String alias) {
                    return serverPair.getPrivate();
                }
            }}, new TrustManager[]{new X509TrustManager() {
                @Override public void checkClientTrusted(X509Certificate[] chain, String authType) {
                }

                @Override public void checkServerTrusted(X509Certificate[] chain, String authType) {
                }

                @Override public X509Certificate[] getAcceptedIssuers() {
                    return new X509Certificate[0];
                }
            }}, new SecureRandom());
            SSLSocket tls = (SSLSocket) sc.getSocketFactory().createSocket(
                    raw, raw.getInetAddress().getHostAddress(), raw.getPort(), true);
            tls.setUseClientMode(false);
            tls.setEnabledProtocols(new String[]{"TLSv1.3"});
            tls.setSoTimeout(30000);
            tls.startHandshake();

            DataInputStream in = new DataInputStream(tls.getInputStream());
            DataOutputStream out = new DataOutputStream(tls.getOutputStream());
            send(out, A_CNXN, 0x01000001, 256 * 1024,
                    "device::\0".getBytes(StandardCharsets.ISO_8859_1));
            int nextDeviceLocal = 10;
            while (true) {
                Packet packet = read(in);
                if (packet.command == A_OPEN) {
                    String service = new String(packet.payload, StandardCharsets.UTF_8)
                            .replace("\0", "");
                    int hostLocal = packet.arg0;
                    int deviceLocal = nextDeviceLocal++;
                    send(out, A_OKAY, deviceLocal, hostLocal, new byte[0]);
                    if (service.startsWith("shell:")) {
                        String command = service.substring("shell:".length());
                        commands.add(command);
                        send(out, A_WRTE, deviceLocal, hostLocal,
                                (command.startsWith("echo ") ? command.substring(5) + "\n" : "")
                                        .getBytes(StandardCharsets.UTF_8));
                        send(out, A_CLSE, deviceLocal, hostLocal, new byte[0]);
                    } else {
                        send(out, A_CLSE, deviceLocal, hostLocal, new byte[0]);
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    // ---------- пакетный кодек тестового adbd ----------

    private static void send(DataOutputStream out, int command, int arg0, int arg1, byte[] payload)
            throws Exception {
        int length = payload.length;
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(payload);
        ByteBuffer header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        header.putInt(command);
        header.putInt(arg0);
        header.putInt(arg1);
        header.putInt(length);
        header.putInt((int) crc.getValue());
        header.putInt(command ^ 0xFFFFFFFF);
        out.write(header.array());
        if (length > 0) {
            out.write(payload);
        }
        out.flush();
    }

    private static Packet read(DataInputStream in) throws Exception {
        byte[] header = new byte[24];
        in.readFully(header);
        ByteBuffer b = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        int command = b.getInt();
        int arg0 = b.getInt();
        int arg1 = b.getInt();
        int length = b.getInt();
        b.getInt();
        b.getInt();
        byte[] payload = new byte[length];
        in.readFully(payload);
        return new Packet(command, arg0, arg1, payload);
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
}
