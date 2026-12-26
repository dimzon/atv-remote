/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.tlsadb;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import io.github.dimzon.atvremote.core.SelfSignedCert;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509KeyManager;
import javax.net.ssl.X509TrustManager;
import org.junit.Test;

/**
 * Полный loopback pairing-протокола: наш клиент ({@link AdbTlsPairing}) против
 * сервера, написанного по тем же правилам AOSP (TLS 1.3 → export KMT → SPAKE2
 * серверная сторона → AES-128-GCM PeerInfo). Проверяет, что клиент успешно
 * сопрягается при верном коде и отвергается при неверном.
 */
public class AdbTlsPairingLoopbackTest {
    private static final String CODE = "123456";
    private static final String EXPORTED_KEY_LABEL = "adb-label\0";
    private static final int EXPORTED_KEY_SIZE = 64;

    private static final class ServerState {
        final AtomicReference<String> guid = new AtomicReference<>();
        final AtomicReference<String> error = new AtomicReference<>();
        final CountDownLatch done = new CountDownLatch(1);
    }

    @Test
    public void pairingSucceedsWithCorrectCode() throws Exception {
        AdbTlsIdentity client = AdbTlsIdentity.generate("client");
        AdbTlsIdentity server = AdbTlsIdentity.generate("adbd");
        ServerSocket listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        ServerState state = new ServerState();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        pool.submit(() -> runPairingServer(listener, server, CODE, state));

        AdbTlsPairing.Result result = AdbTlsPairing.pair(
                InetAddress.getLoopbackAddress().getHostAddress(), listener.getLocalPort(),
                CODE, client, "atv-test");
        assertTrue("pairing should succeed: " + result.detail, result.ok);
        assertTrue("server saw guid: " + state.error.get(),
                state.done.await(10, TimeUnit.SECONDS));
        assertTrue("device guid non-empty", !result.deviceGuid.isEmpty()
                || !state.guid.get().isEmpty());
        pool.shutdownNow();
        listener.close();
    }

    @Test
    public void pairingRejectedWithWrongCode() throws Exception {
        AdbTlsIdentity client = AdbTlsIdentity.generate("client");
        AdbTlsIdentity server = AdbTlsIdentity.generate("adbd");
        ServerSocket listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        ServerState state = new ServerState();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        pool.submit(() -> runPairingServer(listener, server, "654321", state));

        AdbTlsPairing.Result result = AdbTlsPairing.pair(
                InetAddress.getLoopbackAddress().getHostAddress(), listener.getLocalPort(),
                CODE, client, "atv-test");
        assertFalse("pairing must fail with wrong code: " + result.detail, result.ok);
        // При неверном коде сервер рвёт соединение до/на decrypt-е — важен сам факт отказа.
        pool.shutdownNow();
        listener.close();
    }

    /** Серверная сторона pairing: TLS → export KMT → SPAKE2(Bob) → AES-GCM PeerInfo. */
    private static void runPairingServer(ServerSocket listener, AdbTlsIdentity serverIdentity,
                                         String code, ServerState state) {
        try (Socket raw = listener.accept()) {
            raw.setSoTimeout(20000);
            SSLContext sc = SSLContext.getInstance("TLS");
            sc.init(serverIdentity.keyManagers(), serverIdentity.trustAllManagers(),
                    new SecureRandom());
            SSLSocket tls = (SSLSocket) sc.getSocketFactory().createSocket(
                    raw, raw.getInetAddress().getHostAddress(), raw.getPort(), true);
            tls.setUseClientMode(false);
            tls.setEnabledProtocols(new String[]{"TLSv1.3"});
            tls.startHandshake();

            byte[] exported = TlsKeyingMaterial.export(tls, EXPORTED_KEY_LABEL, EXPORTED_KEY_SIZE);
            assertNotNull(exported);
            // пароль = ASCII-код + сырые байты EKM (без перекодировок)
            byte[] codeBytes = code.getBytes(StandardCharsets.US_ASCII);
            byte[] password = new byte[codeBytes.length + exported.length];
            System.arraycopy(codeBytes, 0, password, 0, codeBytes.length);
            System.arraycopy(exported, 0, password, codeBytes.length, exported.length);

            Spake2 spake = Spake2.newServer();
            byte[] myMsg = spake.generateMsg(password);
            DataInputStream in = new DataInputStream(tls.getInputStream());
            OutputStream out = tls.getOutputStream();
            PairingFrames.Frame clientFrame = PairingFrames.readFrame(in);
            if (clientFrame.type != PairingFrames.TYPE_SPAKE2_MSG) {
                state.error.set("expected SPAKE2_MSG");
                state.done.countDown();
                return;
            }
            PairingFrames.writeFrame(out, PairingFrames.TYPE_SPAKE2_MSG, myMsg);
            byte[] keyMaterial = spake.processMsg(clientFrame.payload);
            AesGcmCipher cipher = new AesGcmCipher(keyMaterial);

            PairingFrames.Frame peerFrame = PairingFrames.readFrame(in);
            if (peerFrame.type != PairingFrames.TYPE_PEER_INFO) {
                state.error.set("expected PEER_INFO");
                state.done.countDown();
                return;
            }
            byte[] peerInfo = cipher.decrypt(peerFrame.payload);
            if (peerInfo.length == 0 || peerInfo[0] != AdbTlsPairing.TYPE_ADB_RSA_PUB_KEY) {
                state.error.set("bad peer info type");
                state.done.countDown();
                return;
            }
            state.guid.set(new String(peerInfo, 1,
                    Math.min(64, peerInfo.length - 1), StandardCharsets.US_ASCII).split("\0")[0]);

            byte[] reply = new byte[PairingFrames.PEER_INFO_SIZE];
            reply[0] = AdbTlsPairing.TYPE_ADB_DEVICE_GUID;
            byte[] guid = "test-guid-0001".getBytes(StandardCharsets.US_ASCII);
            System.arraycopy(guid, 0, reply, 1, guid.length);
            PairingFrames.writeFrame(out, PairingFrames.TYPE_PEER_INFO, cipher.encrypt(reply));
            state.done.countDown();
        } catch (Exception e) {
            state.error.set(e.getClass().getSimpleName() + ": " + e.getMessage());
            state.done.countDown();
        }
    }
}
