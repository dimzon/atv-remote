/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.tuya;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.dimzon.atvremote.core.ProtocolLog;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Arrays;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.junit.Test;

/** Smoke-тест обучения: study -> асинхронный DP 202 -> study_exit. */
public class TuyaLanLearnTest {
    private static final String DEV_ID = "bfac4dde3314fcebd8wu02";
    private static final byte[] LOCAL_KEY = "0123456789abcdef".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] REMOTE_NONCE = "fedcba9876543210".getBytes(StandardCharsets.US_ASCII);
    private static final int[] LEARNED_PULSES = {9000, 4500, 560, 560, 560, 1690, 560, 40000};
    private static final String LEARNED_B64 =
            Base64.getEncoder().encodeToString(TuyaIrCodec.pulsesToLeBytes(LEARNED_PULSES));

    @Test
    public void learnReceivesDp202AndSendsStudyExit() throws Exception {
        checkLearning("{\"dps\":{\"202\":\"" + LEARNED_B64 + "\"}}", false);
    }

    @Test
    public void learnReceivesVersionedNestedDp202AndNotifiesListener() throws Exception {
        checkLearning("{\"protocol\":4,\"data\":{\"dps\":{\"202\":\"" + LEARNED_B64 + "\"}}}", true);
    }

    private void checkLearning(String report, boolean withVersionHeader) throws Exception {
        AtomicBoolean started = new AtomicBoolean();
        AtomicBoolean studyExitSeen = new AtomicBoolean();
        AtomicReference<String> pushSeen = new AtomicReference<>();
        AtomicReference<String> error = new AtomicReference<>();

        try (ServerSocket server = new ServerSocket(0)) {
            Thread mock = new Thread(() -> {
                try (Socket s = server.accept()) {
                    InputStream in = s.getInputStream();
                    OutputStream out = s.getOutputStream();
                    // Handshake 3.5
                    TuyaFrameCodec.Frame f1 = TuyaFrameCodec.decodeFromClient(
                            TuyaFrameCodec.readRawFrame(in), LOCAL_KEY, true);
                    byte[] step2 = new byte[4 + 16 + 32];
                    System.arraycopy(REMOTE_NONCE, 0, step2, 4, 16);
                    System.arraycopy(TuyaFrameCodec.hmacSha256(LOCAL_KEY, f1.payload), 0, step2, 20, 32);
                    out.write(TuyaFrameCodec.encodeRaw6699(1000, 0x04, step2, LOCAL_KEY));
                    TuyaFrameCodec.Frame f3 = TuyaFrameCodec.decodeFromClient(
                            TuyaFrameCodec.readRawFrame(in), LOCAL_KEY, true);
                    assertEquals(0x05, f3.cmd);
                    byte[] skey = deriveSession35(f1.payload, REMOTE_NONCE);
                    // study_exit (сброс перед study)
                    TuyaFrameCodec.Frame reset = TuyaFrameCodec.decodeFromClient(
                            TuyaFrameCodec.readRawFrame(in), skey, true);
                    JsonObject resetRoot = JsonParser.parseString(tailJson(reset.payload)).getAsJsonObject();
                    assertTrue(resetRoot.getAsJsonObject("data").getAsJsonObject("dps")
                            .get("201").getAsString().contains("\"control\":\"study_exit\""));
                    out.write(TuyaFrameCodec.encode6699Reply(1000, 0x0D, 0,
                            new byte[0], skey, false));
                    // study
                    TuyaFrameCodec.Frame study = TuyaFrameCodec.decodeFromClient(
                            TuyaFrameCodec.readRawFrame(in), skey, true);
                    assertEquals(0x0D, study.cmd);
                    JsonObject root = JsonParser.parseString(tailJson(study.payload)).getAsJsonObject();
                    assertTrue(root.getAsJsonObject("data").getAsJsonObject("dps")
                            .get("201").getAsString().contains("\"control\":\"study\""));
                    out.write(TuyaFrameCodec.encode6699Reply(1001, 0x0D, 0,
                            new byte[0], skey, false));
                    // DP 202 приходит асинхронно, до study_exit.
                    out.write(TuyaFrameCodec.encode6699Reply(1002, 0x08, 0,
                            report.getBytes(StandardCharsets.UTF_8), skey, withVersionHeader));
                    // study_exit
                    TuyaFrameCodec.Frame exit = TuyaFrameCodec.decodeFromClient(
                            TuyaFrameCodec.readRawFrame(in), skey, true);
                    JsonObject exitRoot = JsonParser.parseString(tailJson(exit.payload)).getAsJsonObject();
                    String dps201 = exitRoot.getAsJsonObject("data").getAsJsonObject("dps")
                            .get("201").getAsString();
                    studyExitSeen.set(dps201.contains("\"control\":\"study_exit\""));
                    out.write(TuyaFrameCodec.encode6699Reply(1003, 0x0D, 0,
                            new byte[0], skey, false));
                } catch (Exception e) {
                    error.set(e.toString());
                }
            });
            mock.setDaemon(true);
            mock.start();

            try (TuyaLanClient client = new TuyaLanClient("127.0.0.1", server.getLocalPort(),
                    DEV_ID, new String(LOCAL_KEY, StandardCharsets.US_ASCII),
                    TuyaLanClient.Version.V3_5, ProtocolLog.NOOP)) {
                client.setTimeouts(3000, 3000, 3000);
                client.setListener(new TuyaLanClient.Listener() {
                    @Override
                    public void onDpsPush(JsonObject dps) {
                        if (dps.has("202")) {
                            pushSeen.set(dps.get("202").getAsString());
                        }
                    }

                    @Override
                    public void onDisconnected() {
                    }
                });
                String b64 = client.learn(5000, () -> started.set(true));
                assertEquals(LEARNED_B64, b64);
                assertArrayEquals(LEARNED_PULSES, TuyaIrCodec.rawBase64ToPulses(b64));
                assertTrue("onStarted should fire", started.get());
                assertTrue("DP 202 push should reach listener",
                        LEARNED_B64.equals(pushSeen.get()));
            }
            mock.join(3000);
            assertTrue("study_exit should be sent", studyExitSeen.get());
            assertEquals("mock thread error: " + error.get(), null, error.get());
        }
    }

    @Test
    public void learnWaitsLongerThanAckTimeout() throws Exception {
        AtomicReference<String> learned = new AtomicReference<>();
        AtomicReference<String> error = new AtomicReference<>();
        try (ServerSocket server = new ServerSocket(0)) {
            Thread mock = new Thread(() -> {
                try (Socket s = server.accept()) {
                    InputStream in = s.getInputStream();
                    OutputStream out = s.getOutputStream();
                    TuyaFrameCodec.Frame f1 = TuyaFrameCodec.decodeFromClient(
                            TuyaFrameCodec.readRawFrame(in), LOCAL_KEY, true);
                    byte[] step2 = new byte[4 + 16 + 32];
                    System.arraycopy(REMOTE_NONCE, 0, step2, 4, 16);
                    System.arraycopy(TuyaFrameCodec.hmacSha256(LOCAL_KEY, f1.payload), 0, step2, 20, 32);
                    out.write(TuyaFrameCodec.encodeRaw6699(1000, 0x04, step2, LOCAL_KEY));
                    TuyaFrameCodec.Frame f3 = TuyaFrameCodec.decodeFromClient(
                            TuyaFrameCodec.readRawFrame(in), LOCAL_KEY, true);
                    assertEquals(0x05, f3.cmd);
                    byte[] skey = deriveSession35(f1.payload, REMOTE_NONCE);
                    // study_exit + study
                    for (int i = 0; i < 2; i++) {
                        TuyaFrameCodec.Frame f = TuyaFrameCodec.decodeFromClient(
                                TuyaFrameCodec.readRawFrame(in), skey, true);
                        out.write(TuyaFrameCodec.encode6699Reply(1001 + i, 0x0D, 0,
                                new byte[0], skey, false));
                    }
                    // Имитируем паузу 4.2 с — больше ackTimeoutMs (3 с) и socketTimeoutMs (3 с).
                    // Раньше reader умирал по Read timed out до прихода DP 202.
                    Thread.sleep(4200);
                    out.write(TuyaFrameCodec.encode6699Reply(1003, 0x08, 0,
                            ("{\"dps\":{\"202\":\"" + LEARNED_B64 + "\"}}")
                                    .getBytes(StandardCharsets.UTF_8), skey, false));
                    TuyaFrameCodec.Frame exit = TuyaFrameCodec.decodeFromClient(
                            TuyaFrameCodec.readRawFrame(in), skey, true);
                    assertEquals(0x0D, exit.cmd);
                    out.write(TuyaFrameCodec.encode6699Reply(1004, 0x0D, 0,
                            new byte[0], skey, false));
                } catch (Exception e) {
                    error.set(e.toString());
                }
            });
            mock.setDaemon(true);
            mock.start();
            try (TuyaLanClient client = new TuyaLanClient("127.0.0.1", server.getLocalPort(),
                    DEV_ID, new String(LOCAL_KEY, StandardCharsets.US_ASCII),
                    TuyaLanClient.Version.V3_5, ProtocolLog.NOOP)) {
                client.setTimeouts(3000, 3000, 3000);
                client.connect();
                long startedAt = System.currentTimeMillis();
                learned.set(client.learn(10000, null));
                assertTrue("learn must wait for delayed DP 202",
                        System.currentTimeMillis() - startedAt >= 4000);
            }
            mock.join(3000);
            assertEquals("mock thread error: " + error.get(), null, error.get());
            assertEquals(LEARNED_B64, learned.get());
        }
    }

    @Test
    public void learnRearmsAfterIsolatedNecRepeatAndReturnsNextButton() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            FutureTask<Void> hub = new FutureTask<>(() -> {
                try (Socket s = server.accept()) {
                    s.setSoTimeout(3000);
                    byte[] key = serverHandshake35(s);
                    InputStream in = s.getInputStream();
                    OutputStream out = s.getOutputStream();
                    int seq = 1200;
                    boolean firstReport = true;
                    for (String expected : new String[]{"study_exit", "study", "study_exit",
                            "study", "study_exit"}) {
                        TuyaFrameCodec.Frame command = TuyaFrameCodec.decodeFromClient(
                                TuyaFrameCodec.readRawFrame(in), key, true);
                        assertEquals(0x0D, command.cmd);
                        String inner = JsonParser.parseString(tailJson(command.payload)).getAsJsonObject()
                                .getAsJsonObject("data").getAsJsonObject("dps").get("201").getAsString();
                        assertEquals(expected, JsonParser.parseString(inner).getAsJsonObject()
                                .get("control").getAsString());
                        out.write(TuyaFrameCodec.encode6699Reply(seq++, 0x0D, 0, new byte[0], key, false));
                        if ("study".equals(expected)) {
                            String code = firstReport ? "ySKrCFEC0Ps=" : LEARNED_B64;
                            firstReport = false;
                            String report = "{\"data\":{\"dps\":{\"202\":\"" + code + "\"}}}";
                            out.write(TuyaFrameCodec.encode6699Reply(seq++, 0x08, 0,
                                    report.getBytes(StandardCharsets.UTF_8), key, true));
                        }
                    }
                }
                return null;
            });
            Thread mock = new Thread(hub, "tuya-repeat-test");
            mock.setDaemon(true);
            mock.start();
            AtomicInteger starts = new AtomicInteger();
            try (TuyaLanClient client = new TuyaLanClient("127.0.0.1", server.getLocalPort(),
                    DEV_ID, new String(LOCAL_KEY, StandardCharsets.US_ASCII),
                    TuyaLanClient.Version.V3_5, ProtocolLog.NOOP)) {
                assertEquals(LEARNED_B64, client.learn(5000, starts::incrementAndGet));
                assertEquals(1, starts.get());
            }
            hub.get(3, TimeUnit.SECONDS);
        }
    }

    @Test
    public void learnKeepsSessionAliveAndAcceptsPushBeforeHeartbeatAck() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            FutureTask<Void> hub = new FutureTask<>(() -> {
                try (Socket s = server.accept()) {
                    s.setSoTimeout(14000);
                    byte[] key = serverHandshake35(s);
                    InputStream in = s.getInputStream();
                    OutputStream out = s.getOutputStream();
                    for (int i = 0; i < 2; i++) {
                        assertEquals(0x0D, TuyaFrameCodec.decodeFromClient(
                                TuyaFrameCodec.readRawFrame(in), key, true).cmd);
                        out.write(TuyaFrameCodec.encode6699Reply(1100 + i, 0x0D, 0,
                                new byte[0], key, false));
                    }
                    assertEquals(0x09, TuyaFrameCodec.decodeFromClient(
                            TuyaFrameCodec.readRawFrame(in), key, true).cmd);
                    out.write(TuyaFrameCodec.encode6699Reply(1102, 0x08, 0,
                            ("{\"data\":{\"dps\":{\"202\":\"" + LEARNED_B64 + "\"}}}")
                                    .getBytes(StandardCharsets.UTF_8), key, true));
                    out.write(TuyaFrameCodec.encode6699Reply(1103, 0x09, 0, new byte[0], key, false));
                    TuyaFrameCodec.Frame exit = TuyaFrameCodec.decodeFromClient(
                            TuyaFrameCodec.readRawFrame(in), key, true);
                    assertEquals(0x0D, exit.cmd);
                    String command = JsonParser.parseString(tailJson(exit.payload)).getAsJsonObject()
                            .getAsJsonObject("data").getAsJsonObject("dps").get("201").getAsString();
                    assertEquals("study_exit", JsonParser.parseString(command).getAsJsonObject()
                            .get("control").getAsString());
                    out.write(TuyaFrameCodec.encode6699Reply(1104, 0x0D, 0, new byte[0], key, false));
                }
                return null;
            });
            Thread mock = new Thread(hub, "tuya-heartbeat-test");
            mock.setDaemon(true);
            mock.start();
            try (TuyaLanClient client = new TuyaLanClient("127.0.0.1", server.getLocalPort(),
                    DEV_ID, new String(LOCAL_KEY, StandardCharsets.US_ASCII),
                    TuyaLanClient.Version.V3_5, ProtocolLog.NOOP)) {
                assertEquals(LEARNED_B64, client.learn(16000, null));
            }
            hub.get(3, TimeUnit.SECONDS);
        }
    }

    @Test
    public void learnReconnectsWhenHubClosesSocket() throws Exception {
        AtomicReference<String> learned = new AtomicReference<>();
        AtomicReference<String> error = new AtomicReference<>();
        try (ServerSocket server = new ServerSocket(0)) {
            Thread mock = new Thread(() -> {
                try {
                    // Первое соединение: study_exit + study, затем хаб рвёт idle-TCP.
                    try (Socket s = server.accept()) {
                        byte[] skey = serverHandshake35(s);
                        InputStream in = s.getInputStream();
                        OutputStream out = s.getOutputStream();
                        for (int i = 0; i < 2; i++) {
                            TuyaFrameCodec.Frame f = TuyaFrameCodec.decodeFromClient(
                                    TuyaFrameCodec.readRawFrame(in), skey, true);
                            if (f.cmd != 0x0D) {
                                throw new AssertionError("expected study command");
                            }
                            out.write(TuyaFrameCodec.encode6699Reply(1001 + i, 0x0D, 0,
                                    new byte[0], skey, false));
                        }
                    }
                    // Второе соединение: study НЕ повторяется, DP 202 приходит сюда.
                    try (Socket s = server.accept()) {
                        byte[] skey = serverHandshake35(s);
                        InputStream in = s.getInputStream();
                        OutputStream out = s.getOutputStream();
                        out.write(TuyaFrameCodec.encode6699Reply(2001, 0x08, 0,
                                ("{\"dps\":{\"202\":\"" + LEARNED_B64 + "\"}}")
                                        .getBytes(StandardCharsets.UTF_8), skey, false));
                        TuyaFrameCodec.Frame exit = TuyaFrameCodec.decodeFromClient(
                                TuyaFrameCodec.readRawFrame(in), skey, true);
                        if (exit.cmd != 0x0D) {
                            throw new AssertionError("expected study_exit after DP 202");
                        }
                        out.write(TuyaFrameCodec.encode6699Reply(2002, 0x0D, 0,
                                new byte[0], skey, false));
                    }
                } catch (Throwable e) {
                    error.set(e.toString());
                }
            });
            mock.setDaemon(true);
            mock.start();
            try (TuyaLanClient client = new TuyaLanClient("127.0.0.1", server.getLocalPort(),
                    DEV_ID, new String(LOCAL_KEY, StandardCharsets.US_ASCII),
                    TuyaLanClient.Version.V3_5, ProtocolLog.NOOP)) {
                client.setTimeouts(3000, 3000, 3000);
                client.connect();
                learned.set(client.learn(10000, null));
            }
            mock.join(3000);
            assertEquals("mock thread error: " + error.get(), null, error.get());
            assertEquals(LEARNED_B64, learned.get());
        }
    }

    @Test
    public void learnCanBeCancelledAndSendsStudyExit() throws Exception {
        AtomicBoolean armed = new AtomicBoolean();
        AtomicBoolean studyExitSeen = new AtomicBoolean();
        AtomicReference<String> error = new AtomicReference<>();
        AtomicReference<String> cancelFailure = new AtomicReference<>();
        try (ServerSocket server = new ServerSocket(0)) {
            Thread mock = new Thread(() -> {
                try (Socket s = server.accept()) {
                    s.setSoTimeout(3000);
                    byte[] skey = serverHandshake35(s);
                    InputStream in = s.getInputStream();
                    OutputStream out = s.getOutputStream();
                    for (int i = 0; i < 2; i++) {
                        assertEquals(0x0D, TuyaFrameCodec.decodeFromClient(
                                TuyaFrameCodec.readRawFrame(in), skey, true).cmd);
                        out.write(TuyaFrameCodec.encode6699Reply(1300 + i, 0x0D, 0,
                                new byte[0], skey, false));
                    }
                    TuyaFrameCodec.Frame exit = TuyaFrameCodec.decodeFromClient(
                            TuyaFrameCodec.readRawFrame(in), skey, true);
                    String dps201 = JsonParser.parseString(tailJson(exit.payload))
                            .getAsJsonObject().getAsJsonObject("data")
                            .getAsJsonObject("dps").get("201").getAsString();
                    studyExitSeen.set(dps201.contains("\"control\":\"study_exit\""));
                    out.write(TuyaFrameCodec.encode6699Reply(1302, 0x0D, 0,
                            new byte[0], skey, false));
                } catch (Throwable e) {
                    error.set(e.toString());
                }
            });
            mock.setDaemon(true);
            mock.start();
            try (TuyaLanClient client = new TuyaLanClient("127.0.0.1", server.getLocalPort(),
                    DEV_ID, new String(LOCAL_KEY, StandardCharsets.US_ASCII),
                    TuyaLanClient.Version.V3_5, ProtocolLog.NOOP)) {
                client.setTimeouts(3000, 3000, 3000);
                Thread learner = new Thread(() -> {
                    try {
                        client.learn(15000, () -> {
                            armed.set(true);
                            client.cancelLearn();
                        });
                        cancelFailure.set("learn returned without cancel");
                    } catch (IOException expected) {
                        if (expected.getMessage() == null
                                || !expected.getMessage().contains("cancelled")) {
                            cancelFailure.set(expected.toString());
                        }
                    }
                });
                long started = System.currentTimeMillis();
                learner.start();
                learner.join(2500);
                assertFalse("learn should stop on cancel", learner.isAlive());
                assertTrue("study should be armed before cancel", armed.get());
                assertTrue("cancel should be fast", System.currentTimeMillis() - started < 2500);
                assertEquals(null, cancelFailure.get());
            }
            mock.join(3000);
            assertEquals("mock thread error: " + error.get(), null, error.get());
            assertTrue("study_exit should be sent after cancel", studyExitSeen.get());
        }
    }

    private static byte[] serverHandshake35(Socket s) throws Exception {
        InputStream in = s.getInputStream();
        OutputStream out = s.getOutputStream();
        TuyaFrameCodec.Frame f1 = TuyaFrameCodec.decodeFromClient(
                TuyaFrameCodec.readRawFrame(in), LOCAL_KEY, true);
        byte[] step2 = new byte[4 + 16 + 32];
        System.arraycopy(REMOTE_NONCE, 0, step2, 4, 16);
        System.arraycopy(TuyaFrameCodec.hmacSha256(LOCAL_KEY, f1.payload), 0, step2, 20, 32);
        out.write(TuyaFrameCodec.encodeRaw6699(1000, 0x04, step2, LOCAL_KEY));
        TuyaFrameCodec.Frame f3 = TuyaFrameCodec.decodeFromClient(
                TuyaFrameCodec.readRawFrame(in), LOCAL_KEY, true);
        if (f3.cmd != 0x05) {
            throw new AssertionError("unexpected handshake cmd");
        }
        return deriveSession35(f1.payload, REMOTE_NONCE);
    }

    private static String tailJson(byte[] payload) {
        return new String(TuyaFrameCodec.stripVersionHeader(payload), StandardCharsets.UTF_8);
    }

    private static byte[] deriveSession35(byte[] clientNonce, byte[] remoteNonce) throws Exception {
        byte[] xor = new byte[16];
        for (int i = 0; i < 16; i++) {
            xor[i] = (byte) (clientNonce[i] ^ remoteNonce[i]);
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(LOCAL_KEY, "AES"),
                new GCMParameterSpec(128, Arrays.copyOf(clientNonce, 12)));
        return Arrays.copyOf(cipher.doFinal(xor), 16);
    }
}
