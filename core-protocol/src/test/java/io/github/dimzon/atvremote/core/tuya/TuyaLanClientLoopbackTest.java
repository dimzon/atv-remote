/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.tuya;

import static org.junit.Assert.assertEquals;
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
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.junit.Test;

public class TuyaLanClientLoopbackTest {
    private static final String DEV_ID = "bfac4dde3314fcebd8wu02";
    private static final byte[] LOCAL_KEY = "0123456789abcdef".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] REMOTE_NONCE = "fedcba9876543210".getBytes(StandardCharsets.US_ASCII);

    @Test
    public void version35HandshakeProbeAndIr() throws Exception {
        AtomicReference<String> lastCommand = new AtomicReference<>();
        try (ServerSocket server = new ServerSocket(0)) {
            Thread mock = new Thread(() -> {
                try (Socket s = server.accept()) {
                    InputStream in = s.getInputStream();
                    OutputStream out = s.getOutputStream();
                    // Step 1: client nonce
                    TuyaFrameCodec.Frame f1 = TuyaFrameCodec.decodeFromClient(
                            TuyaFrameCodec.readRawFrame(in), LOCAL_KEY, true);
                    assertEquals(0x03, f1.cmd);
                    assertEquals(16, f1.payload.length);
                    byte[] ourHmac = TuyaFrameCodec.hmacSha256(LOCAL_KEY, f1.payload);
                    byte[] step2 = new byte[4 + 16 + 32];
                    System.arraycopy(REMOTE_NONCE, 0, step2, 4, 16);
                    System.arraycopy(ourHmac, 0, step2, 20, 32);
                    out.write(TuyaFrameCodec.encodeRaw6699(1000, 0x04, step2, LOCAL_KEY));
                    // Step 3: finish
                    TuyaFrameCodec.Frame f3 = TuyaFrameCodec.decodeFromClient(
                            TuyaFrameCodec.readRawFrame(in), LOCAL_KEY, true);
                    assertEquals(0x05, f3.cmd);
                    assertTrue(Arrays.equals(TuyaFrameCodec.hmacSha256(LOCAL_KEY, REMOTE_NONCE),
                            f3.payload));
                    byte[] skey = deriveSession35(f1.payload, REMOTE_NONCE);
                    // Heartbeat
                    TuyaFrameCodec.Frame hb = TuyaFrameCodec.decodeFromClient(
                            TuyaFrameCodec.readRawFrame(in), skey, true);
                    assertEquals(0x09, hb.cmd);
                    out.write(TuyaFrameCodec.encode6699Reply(1001, 0x09, 0,
                            new byte[0], skey, false));
                    // CONTROL_NEW 0x0D
                    TuyaFrameCodec.Frame ctrl = TuyaFrameCodec.decodeFromClient(
                            TuyaFrameCodec.readRawFrame(in), skey, true);
                    assertEquals(0x0D, ctrl.cmd);
                    String json = new String(ctrl.payload, StandardCharsets.UTF_8);
                    assertTrue(json.startsWith("3.5\0"));
                    lastCommand.set(json.substring(15));
                    // Асинхронный push DP 202 перед ACK
                    out.write(TuyaFrameCodec.encode6699Reply(1002, 0x08, 0,
                            "{\"dps\":{\"202\":\"AAA=\"}}".getBytes(StandardCharsets.UTF_8),
                            skey, false));
                    out.write(TuyaFrameCodec.encode6699Reply(1003, 0x0D, 0,
                            new byte[0], skey, false));
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            mock.setDaemon(true);
            mock.start();

            try (TuyaLanClient client = new TuyaLanClient("127.0.0.1", server.getLocalPort(),
                    DEV_ID, new String(LOCAL_KEY, StandardCharsets.US_ASCII),
                    TuyaLanClient.Version.V3_5, ProtocolLog.NOOP)) {
                client.setTimeouts(3000, 3000, 3000);
                final JsonObject[] push = new JsonObject[1];
                client.setListener(new TuyaLanClient.Listener() {
                    @Override
                    public void onDpsPush(JsonObject dps) {
                        push[0] = dps;
                    }

                    @Override
                    public void onDisconnected() {
                    }
                });
                client.probe();
                client.sendIrRaw(38000, new int[]{9000, 4500, 560, 560});
                assertTrue("push DP 202 should be delivered", push[0] != null
                        && push[0].has("202"));
                JsonObject root = JsonParser.parseString(lastCommand.get()).getAsJsonObject();
                assertEquals(5, root.get("protocol").getAsInt());
                JsonObject dps = root.getAsJsonObject("data").getAsJsonObject("dps");
                assertTrue(dps.has("201"));
                assertTrue(dps.get("201").getAsString().contains("\"control\":\"send_ir\""));
            }
            mock.join(3000);
        }
    }

    @Test
    public void version33ProbeAndIr() throws Exception {
        AtomicReference<String> lastCommand = new AtomicReference<>();
        try (ServerSocket server = new ServerSocket(0)) {
            Thread mock = new Thread(() -> {
                try (Socket s = server.accept()) {
                    InputStream in = s.getInputStream();
                    OutputStream out = s.getOutputStream();
                    TuyaFrameCodec.Frame hb = TuyaFrameCodec.decodeFromClient(
                            TuyaFrameCodec.readRawFrame(in), LOCAL_KEY, false);
                    assertEquals(0x09, hb.cmd);
                    out.write(TuyaFrameCodec.encode33Reply(10, 0x09, 0,
                            "{}".getBytes(StandardCharsets.UTF_8), LOCAL_KEY, false));
                    TuyaFrameCodec.Frame ctrl = TuyaFrameCodec.decodeFromClient(
                            TuyaFrameCodec.readRawFrame(in), LOCAL_KEY, false);
                    assertEquals(0x07, ctrl.cmd);
                    lastCommand.set(new String(ctrl.payload, StandardCharsets.UTF_8));
                    out.write(TuyaFrameCodec.encode33Reply(11, 0x07, 0,
                            "{}".getBytes(StandardCharsets.UTF_8), LOCAL_KEY, false));
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            mock.setDaemon(true);
            mock.start();

            try (TuyaLanClient client = new TuyaLanClient("127.0.0.1", server.getLocalPort(),
                    DEV_ID, new String(LOCAL_KEY, StandardCharsets.US_ASCII),
                    TuyaLanClient.Version.V3_3, ProtocolLog.NOOP)) {
                client.setTimeouts(3000, 3000, 3000);
                client.probe();
                client.sendIrRaw(38000, new int[]{9000, 4500, 560, 560});
                assertTrue(lastCommand.get().contains("\"201\""));
                assertTrue(lastCommand.get().contains("send_ir"));
            }
            mock.join(3000);
        }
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
