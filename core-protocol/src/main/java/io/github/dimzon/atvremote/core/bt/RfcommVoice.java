/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.bt;

import io.github.dimzon.atvremote.core.PacketCodec;
import io.github.dimzon.atvremote.core.ProtocolLog;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Один запрос голоса к Android TV Remote v1 по защищённому Bluetooth-сокету. */
public final class RfcommVoice implements AutoCloseable {
    public static final UUID SERVICE = UUID.fromString("cbbfe0e1-f7f3-4206-84e0-84cbb3d09dfc");
    private static final ScheduledExecutorService TIMEOUTS = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "atv-rfcomm-timeout");
        t.setDaemon(true);
        return t;
    });

    public interface Socket extends Closeable {
        void connect() throws IOException;
        InputStream input() throws IOException;
        OutputStream output() throws IOException;
    }

    public interface Listener {
        void opened();
        void ended(boolean requested);
    }

    private final Socket socket;
    private final Listener listener;
    private final ProtocolLog log;
    private final PacketCodec codec = new PacketCodec();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicBoolean stopping = new AtomicBoolean();
    private OutputStream out;
    private enum Setup { CONNECTING, REQUESTED, CANCELLED }
    private final AtomicReference<Setup> setup = new AtomicReference<>(Setup.CONNECTING);
    private volatile boolean opened;
    private volatile int chunks;

    public RfcommVoice(Socket socket, Listener listener, ProtocolLog log) {
        this.socket = socket;
        this.listener = listener;
        this.log = log;
    }

    public void start() {
        // Оставляем время на ATVV в пределах общего таймаута RemoteTV, если нет сервиса v1.
        TIMEOUTS.schedule(() -> {
            if (setup.compareAndSet(Setup.CONNECTING, Setup.CANCELLED)) close();
        }, 2200, TimeUnit.MILLISECONDS);
        Thread reader = new Thread(this::readLoop, "atv-rfcomm-voice");
        reader.setDaemon(true);
        reader.start();
    }

    private void readLoop() {
        try {
            if (closed.get()) return;
            socket.connect();
            DataInputStream input = new DataInputStream(socket.input());
            out = socket.output();
            send(codec.configureVirtualRemote("ATV Remote"));
            while (!closed.get()) {
                int type = PacketCodec.read(input).type;
                if (closed.get()) return;
                if (type == PacketCodec.MT_PING) {
                    send(PacketCodec.pong());
                } else if (type == PacketCodec.MT_CONFIGURE_FAILURE) {
                    throw new IOException("CONFIGURE rejected");
                } else if (type == PacketCodec.MT_CONFIGURE_SUCCESS
                        && setup.compareAndSet(Setup.CONNECTING, Setup.REQUESTED)) {
                    log.log("RFCOMM configured, requesting voice");
                    send(PacketCodec.startVoice());
                } else if (type == PacketCodec.MT_START_VOICE && setup.get() == Setup.REQUESTED
                        && !opened && !stopping.get()) {
                    send(codec.voiceConfigMono16(AtvvProtocol.SAMPLE_RATE));
                    opened = true;
                    log.log("RFCOMM microphone opened");
                    listener.opened();
                } else if (type == PacketCodec.MT_STOP_VOICE) {
                    log.log("RFCOMM STOP_VOICE received");
                    break;
                }
            }
        } catch (IOException | RuntimeException e) {
            if (!closed.get()) log.log("RFCOMM voice: " + e);
        } finally {
            close();
            listener.ended(setup.get() == Setup.REQUESTED);
        }
    }

    private synchronized void send(byte[] packet) throws IOException {
        if (closed.get() || (stopping.get() && packet[1] != PacketCodec.MT_STOP_VOICE)) return;
        out.write(packet);
        out.flush();
    }

    public void write(byte[] pcm) {
        if (!opened || stopping.get() || closed.get()) return;
        try {
            send(codec.voicePacket(pcm));
            chunks++;
        } catch (IOException e) {
            close();
        }
    }

    /** ТВ отвечает STOP_VOICE после остановки AudioTrack. Не обрываем его ответ. */
    public void finish() {
        if (!stopping.compareAndSet(false, true)) return;
        if (setup.getAndUpdate(s -> s == Setup.CONNECTING ? Setup.CANCELLED : s) != Setup.REQUESTED) {
            close();
            return;
        }
        TIMEOUTS.schedule(this::close, 1500, TimeUnit.MILLISECONDS);
        try {
            send(PacketCodec.stopVoice());
        } catch (IOException ignored) {
            close();
        }
    }

    /** Прерывает и ещё не завершившийся BluetoothSocket.connect(). */
    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        try { socket.close(); } catch (IOException ignored) { }
        log.log("RFCOMM voice closed, PCM chunks=" + chunks);
    }
}
