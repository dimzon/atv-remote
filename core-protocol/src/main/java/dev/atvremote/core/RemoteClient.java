/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package dev.atvremote.core;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.util.Arrays;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;
import java.security.cert.CertificateException;

/** Постоянное mTLS-соединение с ТВ: чтение пакетов, ping/keepalive, авторазъединение. */
public final class RemoteClient implements AutoCloseable {
    public interface Listener {
        void onConnected();

        void onDisconnected(String reason);

        void onPacket(PacketCodec.Packet packet);

        void onPairingNeeded();

        void onError(String message);
    }

    private final InetAddress host;
    private final int port;
    private final String deviceKey;
    private final IdentityStore identity;
    private final ProtocolLog log;
    private final Listener listener;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "atv-remote-net");
        t.setDaemon(true);
        return t;
    });
    private final ScheduledExecutorService pinger = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "atv-remote-ping");
        t.setDaemon(true);
        return t;
    });
    private volatile SSLSocket socket;
    private volatile DataOutputStream out;
    private volatile int missedPongs;

    public RemoteClient(InetAddress host, int port, String deviceKey, IdentityStore identity,
                        ProtocolLog log, Listener listener) {
        this.host = host;
        this.port = port;
        this.deviceKey = deviceKey;
        this.identity = identity;
        this.log = log;
        this.listener = listener;
    }

    public void connectAsync() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        worker.execute(this::connectLoop);
    }

    public boolean isConnected() {
        return running.get() && socket != null && socket.isConnected() && !socket.isClosed();
    }

    private void connectLoop() {
        String reason = "disconnected";
        boolean pairingRequested = false;
        try {
            log.log("Connecting to " + host.getHostAddress() + ":" + port);
            SSLSocket s = LegacyTls.connect(host, port, identity, false, deviceKey, 15000, log);
            this.socket = s;
            this.out = new DataOutputStream(s.getOutputStream());
            missedPongs = 0;
            listener.onConnected();

            pinger.scheduleAtFixedRate(this::pingTick, 15, 15, TimeUnit.SECONDS);
            DataInputStream in = new DataInputStream(s.getInputStream());
            while (running.get()) {
                byte[] header = new byte[PacketCodec.HEADER_SIZE];
                in.readFully(header);
                int length = PacketCodec.payloadLength(header);
                byte[] payload = new byte[length];
                in.readFully(payload);
                byte[] full = Arrays.copyOf(header, header.length + length);
                System.arraycopy(payload, 0, full, header.length, length);
                PacketCodec.Packet packet = PacketCodec.decode(full);
                log.log("RX type=" + packet.type + " len=" + length);
                if (packet.type == PacketCodec.MT_PING) {
                    send(PacketCodec.pong());
                } else if (packet.type == PacketCodec.MT_PONG) {
                    missedPongs = 0;
                }
                listener.onPacket(packet);
            }
        } catch (CertificateException | SSLException e) {
            reason = "TLS handshake failed";
            pairingRequested = true;
            log.log(reason + ": " + e);
            listener.onPairingNeeded();
        } catch (Exception e) {
            reason = String.valueOf(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            log.log("Connection error: " + e);
            listener.onError(reason);
        } finally {
            closeSocket();
            running.set(false);
            if (!pairingRequested) {
                listener.onDisconnected(reason);
            }
        }
    }

    private void pingTick() {
        if (!isConnected()) {
            return;
        }
        if (missedPongs >= 3) {
            log.log("Ping timeout — reconnecting");
            closeSocket();
            return;
        }
        missedPongs++;
        send(PacketCodec.ping());
    }

    public void send(byte[] packet) {
        DataOutputStream stream = out;
        if (stream == null || !running.get()) {
            return;
        }
        synchronized (stream) {
            try {
                stream.write(packet);
                stream.flush();
                log.log("TX type=" + (packet.length > 1 ? packet[1] & 0xFF : -1) + " bytes=" + packet.length);
            } catch (IOException e) {
                log.log("Send failed: " + e);
                closeSocket();
            }
        }
    }

    public void sendKeyEvent(int keyCode, int metaState) {
        send(new PacketCodec().keyEvent(keyCode, metaState));
    }

    @Override
    public void close() {
        running.set(false);
        pinger.shutdownNow();
        worker.shutdownNow();
        closeSocket();
    }

    private void closeSocket() {
        SSLSocket s = socket;
        socket = null;
        out = null;
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }
}
