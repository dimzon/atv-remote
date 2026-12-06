/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.util.Arrays;
import java.util.Base64;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import org.junit.Test;

/** Полный цикл Polo-сопряжения на JVM (без Android и без эмулятора). */
public class PoloPairingLoopbackTest {
    @Test
    public void pairsOverLoopbackTlsAndReturnsServerCertificate() throws Exception {
        IdentityStore client = IdentityStore.generate("Phone");
        IdentityStore tv = IdentityStore.generate("TV");
        final String[] pin = new String[1];
        final CountDownLatch pinReady = new CountDownLatch(1);
        final AtomicReference<Throwable> serverError = new AtomicReference<>();

        SSLContext serverContext = SSLContext.getInstance("TLS");
        serverContext.init(tv.keyManagers(), tv.trustManagers(true, "test"), null);
        final SSLServerSocket serverSocket = (SSLServerSocket) serverContext.getServerSocketFactory()
                .createServerSocket(0, 1, InetAddress.getLoopbackAddress());
        serverSocket.setNeedClientAuth(true);

        ExecutorService server = Executors.newSingleThreadExecutor();
        server.execute(() -> {
            try (SSLSocket socket = (SSLSocket) serverSocket.accept()) {
                socket.startHandshake();
                X509Certificate clientCert = (X509Certificate) socket.getSession().getPeerCertificates()[0];
                DataInputStream in = new DataInputStream(socket.getInputStream());
                DataOutputStream out = new DataOutputStream(socket.getOutputStream());

                JsonObject request = read(in);
                assertEquals(10, request.get("type").getAsInt());
                send(out, 11, "server_name", "TV test");

                JsonObject options = read(in);
                assertEquals(20, options.get("type").getAsInt());
                JsonObject payload = new JsonObject();
                JsonArray encodings = new JsonArray();
                JsonObject enc = new JsonObject();
                enc.addProperty("type", 3);
                enc.addProperty("symbol_length", 4);
                encodings.add(enc);
                payload.add("input_encodings", encodings);
                payload.add("output_encodings", encodings);
                payload.addProperty("preferred_role", 2);
                sendRaw(out, 20, payload);

                JsonObject configuration = read(in);
                assertEquals(30, configuration.get("type").getAsInt());
                sendRaw(out, 31, new JsonObject());

                byte[] nonce = new byte[]{0x42};
                byte[] alpha = alpha(clientCert, tv.certificate(), nonce);
                byte[] gamma = new byte[2];
                System.arraycopy(alpha, 0, gamma, 0, 1);
                System.arraycopy(nonce, 0, gamma, 1, 1);
                pin[0] = String.format("%02X%02X", gamma[0] & 0xFF, gamma[1] & 0xFF);
                pinReady.countDown();

                JsonObject secret = read(in);
                assertEquals(40, secret.get("type").getAsInt());
                String received = secret.getAsJsonObject("payload").get("secret").getAsString();
                assertArrayEquals(alpha, Base64.getDecoder().decode(received));
                JsonObject ackPayload = new JsonObject();
                ackPayload.addProperty("secret", received);
                sendRaw(out, 41, ackPayload);
            } catch (Throwable e) {
                serverError.set(e);
                pinReady.countDown();
            }
        });

        ProtocolLog log = message -> System.out.println("[test] " + message);
        try {
            SSLSocket socket = LegacyTls.connect(InetAddress.getLoopbackAddress(), serverSocket.getLocalPort(),
                    client, true, "test", 5000, log);
            PoloClient polo = new PoloClient(socket, "_androidtvremote", "Test phone", () -> {
                try {
                    if (!pinReady.await(5, TimeUnit.SECONDS)) {
                        return null;
                    }
                } catch (InterruptedException e) {
                    return null;
                }
                return pin[0];
            }, log);
            X509Certificate pairedServer = polo.pair();
            polo.close();

            assertNotNull(pairedServer);
            assertArrayEquals(tv.certificate().getEncoded(), pairedServer.getEncoded());
            if (serverError.get() != null) {
                throw new AssertionError("server side failed", serverError.get());
            }
        } catch (Throwable e) {
            System.out.println("CLIENT ERROR: " + e);
            if (serverError.get() != null) {
                System.out.println("SERVER ERROR: " + serverError.get());
            }
            throw e;
        } finally {
            server.shutdownNow();
            serverSocket.close();
        }
    }

    private static JsonObject read(DataInputStream in) throws Exception {
        int length = in.readInt();
        byte[] bytes = new byte[length];
        in.readFully(bytes);
        return new Gson().fromJson(new String(bytes, StandardCharsets.UTF_8), JsonObject.class);
    }

    private static void send(DataOutputStream out, int type, String key, String value) throws Exception {
        JsonObject payload = new JsonObject();
        payload.addProperty(key, value);
        sendRaw(out, type, payload);
    }

    private static void sendRaw(DataOutputStream out, int type, JsonObject payload) throws Exception {
        JsonObject outer = new JsonObject();
        outer.addProperty("protocol_version", 1);
        outer.addProperty("status", 200);
        outer.addProperty("type", type);
        outer.add("payload", payload);
        byte[] bytes = outer.toString().getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
        out.flush();
    }

    private static byte[] alpha(X509Certificate clientCert, X509Certificate serverCert, byte[] nonce)
            throws Exception {
        RSAPublicKey a = (RSAPublicKey) clientCert.getPublicKey();
        RSAPublicKey b = (RSAPublicKey) serverCert.getPublicKey();
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        digest.update(minimal(a.getModulus()));
        digest.update(minimal(a.getPublicExponent()));
        digest.update(minimal(b.getModulus()));
        digest.update(minimal(b.getPublicExponent()));
        digest.update(nonce);
        return digest.digest();
    }

    private static byte[] minimal(java.math.BigInteger value) {
        byte[] raw = value.abs().toByteArray();
        int skip = 0;
        while (skip < raw.length - 1 && raw[skip] == 0) {
            skip++;
        }
        return Arrays.copyOfRange(raw, skip, raw.length);
    }
}
