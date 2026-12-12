/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import org.junit.Test;

/**
 * {@link RemoteTvV1} целиком на JVM: настоящий {@link RemoteTV}, который создаёт приложение,
 * против TLS-сервера на loopback. Формат на проводе здесь доказывает ровно то, что кодер и декодер
 * согласованы; истину формата подтверждает только живой бокс (LivePair).
 */
public class RemoteTvV1LoopbackTest {
    @Test
    public void configuresSendsInputAndStreamsVoice() throws Exception {
        IdentityStore phone = IdentityStore.generate("Phone");
        IdentityStore tv = IdentityStore.generate("TV");
        SSLContext serverContext = SSLContext.getInstance("TLS");
        serverContext.init(tv.keyManagers(), tv.trustManagers(true, "test"), null);
        SSLServerSocket serverSocket = (SSLServerSocket) serverContext.getServerSocketFactory()
                .createServerSocket(0, 1, InetAddress.getLoopbackAddress());
        serverSocket.setNeedClientAuth(true);
        int port = serverSocket.getLocalPort();
        phone.rememberServer("127.0.0.1:" + port, tv.certificate()); // RemoteTvV1 нумерует ТВ как host:port

        final List<Integer> clientTypes = new ArrayList<>();
        final List<String> keys = new ArrayList<>(); // action:keyCode
        final CountDownLatch serverDone = new CountDownLatch(1);
        final AtomicReference<Throwable> serverError = new AtomicReference<>();
        Thread server = new Thread(() -> {
            try (SSLSocket socket = (SSLSocket) serverSocket.accept()) {
                socket.startHandshake();
                DataInputStream in = new DataInputStream(socket.getInputStream());
                DataOutputStream out = new DataOutputStream(socket.getOutputStream());
                for (int i = 0; i < 10; i++) {
                    byte[] header = new byte[4];
                    in.readFully(header);
                    byte[] payload = new byte[PacketCodec.payloadLength(header)];
                    in.readFully(payload);
                    int type = header[1] & 0xFF;
                    clientTypes.add(type);
                    if (type == PacketCodec.MT_KEYEVENT) {
                        ByteBuffer b = ByteBuffer.wrap(payload);
                        b.getLong();
                        keys.add(b.getInt() + ":" + b.getInt());
                    } else if (type == PacketCodec.MT_CONFIGURE) {
                        // [controllerNumber:int] + 5 строк + [sdk:int]
                        ByteBuffer b = ByteBuffer.allocate(4 + 5 * 6 + 4);
                        b.putInt(1);
                        for (String ignored : new String[]{"a", "b", "c", "d", "e"}) {
                            b.put((byte) 0).putInt(0); // пустая строка: маркер 0 и длина
                        }
                        out.write(packet(PacketCodec.MT_CONFIGURE_SUCCESS, b.putInt(28).array()));
                    } else if (type == PacketCodec.MT_START_VOICE) {
                        out.write(packet(PacketCodec.MT_START_VOICE, new byte[0]));
                    }
                }
                out.write(packet(PacketCodec.MT_STOP_VOICE, new byte[0])); // ответ на STOP_VOICE
            } catch (Throwable e) {
                serverError.set(e);
            } finally {
                try {
                    serverSocket.close(); // переподключение не должно никуда попасть
                } catch (IOException ignored) {
                }
                serverDone.countDown();
            }
        }, "test-tv");
        server.setDaemon(true);
        server.start();

        final CountDownLatch connected = new CountDownLatch(1);
        final CountDownLatch voiceStarted = new CountDownLatch(1);
        final CountDownLatch voiceStopped = new CountDownLatch(1);
        RemoteTV remote = RemoteTV.create(RemoteTV.LEGACY, "127.0.0.1", port, "Phone", phone,
                ProtocolLog.NOOP, new RemoteTV.Listener() {
                    @Override
                    public void onState(RemoteTV.State state, String detail) {
                        if (state == RemoteTV.State.CONNECTED) {
                            connected.countDown();
                        }
                    }

                    @Override
                    public void onIdentityChanged() {
                    }

                    @Override
                    public void onVoiceStarted() {
                        voiceStarted.countDown();
                    }

                    @Override
                    public void onVoiceStopped() {
                        voiceStopped.countDown();
                    }

                    @Override
                    public void onVoiceFailed(String reason) {
                    }
                });
        try {
            remote.setActive(true); // INTERACTIVE уходит до CONFIGURE
            remote.connect();
            assertTrue("not connected", connected.await(10, TimeUnit.SECONDS));
            assertEquals(RemoteTV.State.CONNECTED, remote.state());

            remote.pressKey(RemoteKey.DPAD_RIGHT);
            remote.releaseKey(RemoteKey.DPAD_RIGHT);
            remote.motion(RemoteTV.ACTION_DOWN, new int[]{0}, new Touch(1, new float[]{10}, new float[]{20}));
            remote.commitText("hi", 1);
            remote.startVoiceSearch();
            assertTrue("TV did not open the mic", voiceStarted.await(10, TimeUnit.SECONDS));
            assertTrue(remote.isVoiceActive());
            remote.sendVoice(new byte[1600]);
            remote.stopVoiceSearch();
            assertTrue("voice not stopped", voiceStopped.await(10, TimeUnit.SECONDS));

            assertTrue("server did not finish", serverDone.await(10, TimeUnit.SECONDS));
            if (serverError.get() != null) {
                throw new AssertionError(serverError.get());
            }
            assertEquals(Arrays.asList(
                    PacketCodec.MT_INTERACTIVE, PacketCodec.MT_CONFIGURE,
                    PacketCodec.MT_KEYEVENT, PacketCodec.MT_KEYEVENT, PacketCodec.MT_MOTIONEVENT,
                    PacketCodec.MT_IME_MESSAGE, PacketCodec.MT_START_VOICE,
                    PacketCodec.MT_VOICE_CONFIG, PacketCodec.MT_VOICE_PACKET,
                    PacketCodec.MT_STOP_VOICE), clientTypes);
            assertEquals(Arrays.asList("0:22", "1:22"), keys);
        } finally {
            remote.close();
        }
    }

    private static byte[] packet(int type, byte[] payload) {
        return ByteBuffer.allocate(4 + payload.length).put((byte) 1).put((byte) type)
                .putShort((short) payload.length).put(payload).array();
    }

    @Test
    public void receivesShowImeAndSendsDeleteAndFinish() throws Exception {
        IdentityStore phone = IdentityStore.generate("Phone");
        IdentityStore tv = IdentityStore.generate("TV");
        SSLContext serverContext = SSLContext.getInstance("TLS");
        serverContext.init(tv.keyManagers(), tv.trustManagers(true, "test"), null);
        SSLServerSocket serverSocket = (SSLServerSocket) serverContext.getServerSocketFactory()
                .createServerSocket(0, 1, InetAddress.getLoopbackAddress());
        serverSocket.setNeedClientAuth(true);
        int port = serverSocket.getLocalPort();
        phone.rememberServer("127.0.0.1:" + port, tv.certificate());

        final List<byte[]> imePayloads = new ArrayList<>();
        final CountDownLatch serverDone = new CountDownLatch(1);
        final AtomicReference<Throwable> serverError = new AtomicReference<>();
        Thread server = new Thread(() -> {
            try (SSLSocket socket = (SSLSocket) serverSocket.accept()) {
                socket.startHandshake();
                DataInputStream in = new DataInputStream(socket.getInputStream());
                DataOutputStream out = new DataOutputStream(socket.getOutputStream());
                for (int i = 0; i < 3; i++) { // CONFIGURE, delete, finish — INTERACTIVE тут не шлётся
                    byte[] header = new byte[4];
                    in.readFully(header);
                    byte[] payload = new byte[PacketCodec.payloadLength(header)];
                    in.readFully(payload);
                    int type = header[1] & 0xFF;
                    if (type == PacketCodec.MT_CONFIGURE) {
                        ByteBuffer b = ByteBuffer.allocate(4 + 5 * 6 + 4);
                        b.putInt(1);
                        for (String ignored : new String[]{"a", "b", "c", "d", "e"}) {
                            b.put((byte) 0).putInt(0);
                        }
                        out.write(packet(PacketCodec.MT_CONFIGURE_SUCCESS, b.putInt(28).array()));
                        // EditorInfo поля ввода, затем «поле закрыто»
                        out.write(packet(PacketCodec.MT_SHOWIME, showImePayload()));
                        out.write(packet(PacketCodec.MT_HIDEIME, new byte[0]));
                        out.flush();
                    } else if (type == PacketCodec.MT_IME_MESSAGE) {
                        imePayloads.add(payload);
                    }
                }
            } catch (Throwable e) {
                serverError.set(e);
            } finally {
                try {
                    serverSocket.close();
                } catch (IOException ignored) {
                }
                serverDone.countDown();
            }
        }, "test-tv");
        server.setDaemon(true);
        server.start();

        final CountDownLatch connected = new CountDownLatch(1);
        final CountDownLatch shown = new CountDownLatch(1);
        final CountDownLatch hidden = new CountDownLatch(1);
        final AtomicReference<ImeInfo> shownInfo = new AtomicReference<>();
        RemoteTV remote = RemoteTV.create(RemoteTV.LEGACY, "127.0.0.1", port, "Phone", phone,
                ProtocolLog.NOOP, new RemoteTV.Listener() {
                    @Override
                    public void onState(RemoteTV.State state, String detail) {
                        if (state == RemoteTV.State.CONNECTED) {
                            connected.countDown();
                        }
                    }

                    @Override
                    public void onShowIme(ImeInfo info) {
                        shownInfo.set(info);
                        shown.countDown();
                    }

                    @Override
                    public void onHideIme() {
                        hidden.countDown();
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
            remote.connect();
            assertTrue("not connected", connected.await(10, TimeUnit.SECONDS));
            assertTrue("SHOWIME not received", shown.await(10, TimeUnit.SECONDS));
            assertEquals("com.android.tv.settings", shownInfo.get().packageName);
            assertEquals("Wi-Fi", shownInfo.get().fieldName);
            remote.deleteSurroundingText(2, 0);
            remote.finishComposingText();
            assertTrue("HIDEIME not received", hidden.await(10, TimeUnit.SECONDS));
            assertTrue("server did not finish", serverDone.await(10, TimeUnit.SECONDS));
            if (serverError.get() != null) {
                throw new AssertionError(serverError.get());
            }
            // subtype 4 = deleteSurroundingText(2, 0); subtype 8 = finishComposingText
            assertArrayEquals(new byte[]{4, 0, 0, 0, 2, 0, 0, 0, 0}, imePayloads.get(0));
            assertArrayEquals(new byte[]{8}, imePayloads.get(1));
        } finally {
            remote.close();
        }
    }

    /** EditorInfo с провода: порядок полей клиентского парсера оригинала. */
    private static byte[] showImePayload() {
        ByteBuffer b = ByteBuffer.allocate(128);
        b.putInt(1).putInt(0);
        b.put((byte) 1); // privateImeOptions = null
        b.put((byte) 1); // actionLabel = null
        b.putInt(0).putInt(0).putInt(0).putInt(0); // actionId, selStart, selEnd, capsMode
        b.put((byte) 1).put((byte) 1); // hintText = null, label = null
        byte[] pkg = "com.android.tv.settings".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        b.put((byte) 0).putInt(pkg.length).put(pkg);
        b.putInt(0);
        byte[] field = "Wi-Fi".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        b.put((byte) 0).putInt(field.length).put(field);
        b.put((byte) 0); // restart = false
        return java.util.Arrays.copyOf(b.array(), b.position());
    }
}
