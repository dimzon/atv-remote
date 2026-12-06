/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.SSLSocket;

/** Старый протокол Android TV Remote: двоичные пакеты поверх mTLS (docs/protocol-v1.md). */
public final class RemoteTvV1 extends RemoteTV {
    /** android.media.AudioFormat.CHANNEL_IN_MONO и ENCODING_PCM_16BIT — их ждёт VOICE_CONFIG. */
    private static final int CHANNEL_IN_MONO = 16;
    private static final int ENCODING_PCM_16BIT = 2;

    private final String host;
    private final int port;
    private final String deviceKey;
    private final String clientName;
    private final IdentityStore identity;
    private final ProtocolLog log;
    private final PacketCodec codec = new PacketCodec();
    private volatile RemoteClient client;
    private volatile SSLSocket pairingSocket;

    public RemoteTvV1(String host, int port, String clientName, IdentityStore identity,
                      ProtocolLog log, Listener listener) {
        super(log, listener);
        this.host = host;
        this.port = port;
        this.deviceKey = host + ":" + port;
        this.clientName = clientName;
        this.identity = identity;
        this.log = log;
    }

    @Override
    protected void openLink() {
        closeLink();
        InetAddress address;
        try {
            address = InetAddress.getByName(host);
        } catch (IOException e) {
            linkLost(e.getMessage());
            return;
        }
        final RemoteClient[] me = new RemoteClient[1];
        RemoteClient created = new RemoteClient(address, port, deviceKey, identity, log,
                new RemoteClient.Listener() {
                    @Override
                    public void onConnected() {
                        // Как в оригинале: 1×1, 32 указателя, inputMode 3 (виртуальный пульт).
                        whenCurrent(() -> me[0].send(codec.configureVirtualRemote(clientName)));
                    }

                    @Override
                    public void onPacket(PacketCodec.Packet packet) {
                        whenCurrent(() -> handle(packet));
                    }

                    @Override
                    public void onPairingNeeded() {
                        whenCurrent(RemoteTvV1.this::pairingNeeded);
                    }

                    @Override
                    public void onDisconnected(String reason) {
                        whenCurrent(() -> linkLost(reason));
                    }

                    @Override
                    public void onError(String message) {
                        log.log("Error: " + message);
                    }

                    /** Событие учитывается, только пока этот канал — текущий. */
                    private void whenCurrent(Runnable event) {
                        onThread(() -> {
                            if (me[0] == client) {
                                event.run();
                            }
                        });
                    }
                });
        me[0] = created;
        client = created;
        if (isActive()) {
            created.setInteractive(true); // INTERACTIVE уйдёт сразу после TLS
        }
        created.connectAsync();
    }

    private void handle(PacketCodec.Packet packet) {
        if (packet.type == PacketCodec.MT_CONFIGURE_SUCCESS) {
            log.log("Configured: " + describe(packet.payload));
            ready();
        } else if (packet.type == PacketCodec.MT_CONFIGURE_FAILURE) {
            // 1 — размер вне 1..10000, 2 — inputMode вне 0..3, 4 — maxPointers вне 1..32
            int reason = packet.payload.length >= 4
                    ? ByteBuffer.wrap(packet.payload).getInt() : -1;
            rejected("TV refused configuration (reason " + reason + ")");
        } else if (packet.type == PacketCodec.MT_SHOWIME) {
            ImeInfo info = PacketCodec.parseShowIme(packet.payload);
            log.log("ShowIme: " + (info == null ? "no field info" : info));
            imeShown(info);
        } else if (packet.type == PacketCodec.MT_HIDEIME) {
            imeHidden();
        } else if (packet.type == PacketCodec.MT_START_VOICE) {
            // ТВ открыл наш микрофон: объявляем формат звука, как VoiceInput оригинала.
            send(codec.voiceConfig(voiceFormat().sampleRate, CHANNEL_IN_MONO, ENCODING_PCM_16BIT));
            voiceOpened();
        } else if (packet.type == PacketCodec.MT_STOP_VOICE) {
            voiceClosed();
        }
    }

    @Override
    protected void closeLink() {
        RemoteClient old = client;
        client = null;
        if (old != null) {
            old.close();
        }
    }

    @Override
    protected void runPairing(PinSupplier code) throws Exception {
        // Порт сопряжения = порт управления + 1; сервер здесь проверить нечем — доверяем после Polo.
        SSLSocket socket = LegacyTls.connect(InetAddress.getByName(host), port + 1, identity, true,
                deviceKey, 15000, log);
        pairingSocket = socket;
        try {
            identity.rememberServer(deviceKey, new PoloClient(socket, clientName, clientName,
                    code::get, log).pair());
        } finally {
            pairingSocket = null;
            socket.close();
        }
    }

    @Override
    protected void abortPairing() {
        SSLSocket socket = pairingSocket;
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
                // сокет и так закрывается
            }
        }
    }

    private void send(byte[] packet) {
        RemoteClient c = client;
        if (c != null) {
            c.send(packet); // RemoteClient сам проверяет, открыт ли канал
        }
    }

    @Override
    protected void sendKey(int action, int keyCode) {
        RemoteClient c = client;
        if (c != null) {
            c.sendKeyEvent(action, keyCode);
        }
    }

    @Override
    protected void sendMotion(int action, int[] pointerIds, Touch... touches) {
        send(codec.motionEvent(action, pointerIds, touches));
    }

    @Override
    protected void sendCommitText(String text, int newCursorPosition) {
        send(codec.commitText(text, newCursorPosition));
    }

    @Override
    protected void sendSetComposingText(String text, int newCursorPosition) {
        send(codec.setComposingText(text, newCursorPosition));
    }

    @Override
    protected void sendEditorAction(int action) {
        send(codec.performEditorAction(action));
    }

    @Override
    protected void sendDeleteSurroundingText(int beforeLength, int afterLength) {
        send(codec.deleteSurroundingText(beforeLength, afterLength));
    }

    @Override
    protected void sendFinishComposingText() {
        send(codec.finishComposingText());
    }

    @Override
    protected void requestVoice() {
        send(PacketCodec.startVoice());
    }

    @Override
    protected void sendVoiceOnLink(byte[] pcm) {
        send(codec.voicePacket(pcm));
    }

    @Override
    protected void endVoice() {
        send(PacketCodec.stopVoice());
    }

    @Override
    protected void linkActive(boolean value) {
        RemoteClient c = client;
        if (c != null) {
            c.setInteractive(value);
        }
    }

    /** CONFIGURE_SUCCESS: [controllerNumber:int][name][fingerprint][buildId][manufacturer][model][sdk:int]. */
    private static String describe(byte[] payload) {
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload));
            StringBuilder text = new StringBuilder("controller=").append(in.readInt());
            for (String label : new String[]{"name", "fingerprint", "id", "manufacturer", "model"}) {
                String value = in.readUnsignedByte() == 1 ? "null" : readString(in);
                text.append(' ').append(label).append('=').append(value);
            }
            return text.append(" sdk=").append(in.readInt()).toString();
        } catch (IOException e) {
            return "malformed payload (" + payload.length + " bytes)";
        }
    }

    private static String readString(DataInputStream in) throws IOException {
        byte[] bytes = new byte[in.readInt()];
        in.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
