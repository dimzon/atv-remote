/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetAddress;
import java.net.SocketException;
import java.security.cert.CertificateException;
import java.util.Arrays;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;

/**
 * Одно mTLS-соединение с ТВ: чтение пакетов и ответ на PING. Экземпляр — одна попытка
 * подключения; переподключение делает владелец (новый экземпляр).
 *
 * <p>Keepalive в этом протоколе односторонний: PING шлёт только ТВ, клиент отвечает PONG.
 * Клиентский PING сервер не понимает (unknown type). Поэтому клиент сам ничего не шлёт
 * и держит чтение без таймаута — в простое ТВ молчит по две минуты.
 */
public final class RemoteClient implements AutoCloseable {
    public interface Listener {
        void onConnected();

        void onDisconnected(String reason);

        void onPacket(PacketCodec.Packet packet);

        void onPairingNeeded();

        void onError(String message);
    }

    /**
     * Пока клиент интерактивен (экран пульта на переднем плане), ТВ шлёт PING каждые ~5 с
     * и разрывает соединение после трёх неотвеченных. Значит тишина дольше этого порога
     * при интерактивном клиенте = ТВ пропал, соединение мёртво.
     */
    private static final long INTERACTIVE_SILENCE_MS = 20000;
    private static final long WATCHDOG_PERIOD_MS = 2000;
    /** Голосовые пакеты пишутся в лог сводкой не чаще раза в этот период. */
    private static final long VOICE_LOG_PERIOD_MS = 1000;

    private final InetAddress host;
    private final int port;
    private final String deviceKey;
    private final IdentityStore identity;
    private final ProtocolLog log;
    private final Listener listener;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicLong lastRx = new AtomicLong();
    private final PacketCodec keys = new PacketCodec(); // сквозной index для KEYEVENT
    private final ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "atv-remote-watchdog");
        t.setDaemon(true);
        return t;
    });
    private volatile SSLSocket socket;
    private volatile DataOutputStream out;
    private volatile boolean interactive;
    private volatile boolean closedByUser;
    // Счётчик голосовых пакетов трогается только под монитором stream в send().
    private int voicePackets;
    private long voiceReportAt;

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
        Thread thread = new Thread(this::connectLoop, "atv-remote-net");
        thread.setDaemon(true);
        thread.start();
    }

    public boolean isConnected() {
        SSLSocket s = socket;
        return running.get() && s != null && s.isConnected() && !s.isClosed();
    }

    /** Интерактивен = экран пульта на переднем плане; ТВ начинает пинговать каждые ~5 с. */
    public void setInteractive(boolean value) {
        if (interactive == value) {
            return;
        }
        interactive = value;
        send(new PacketCodec().interactive(value));
        if (value) {
            watchdogTick(); // пока клиент был неинтерактивен, тишина не проверялась — соединение может быть уже мёртвым
        }
    }

    private void connectLoop() {
        try {
            SSLSocket s;
            try {
                log.log("Connecting to " + host.getHostAddress() + ":" + port);
                s = LegacyTls.connect(host, port, identity, false, deviceKey, 15000, log);
            } catch (CertificateException | SSLException e) {
                // TLS не сошёлся: наш сертификат ещё не сопряжён (или ТВ сменил сертификат).
                log.log("TLS handshake failed: " + e);
                listener.onPairingNeeded();
                return;
            }
            this.socket = s;
            this.out = new DataOutputStream(s.getOutputStream());
            // Таймаут чтения нужен был только на handshake; дальше читаем без ограничения.
            try {
                s.setSoTimeout(0);
            } catch (Exception ignored) {
                // не критично
            }
            lastRx.set(System.nanoTime());
            if (interactive) {
                send(new PacketCodec().interactive(true));
            }
            listener.onConnected();
            watchdog.scheduleAtFixedRate(this::watchdogTick, WATCHDOG_PERIOD_MS,
                    WATCHDOG_PERIOD_MS, TimeUnit.MILLISECONDS);
            readLoop(s);
        } catch (Exception e) {
            listener.onDisconnected(reason(e));
        } finally {
            watchdog.shutdownNow();
            running.set(false);
            closeSocket();
        }
    }

    private void readLoop(SSLSocket s) throws IOException {
        DataInputStream in = new DataInputStream(s.getInputStream());
        while (running.get()) {
            byte[] header = new byte[PacketCodec.HEADER_SIZE];
            in.readFully(header);
            int length = PacketCodec.payloadLength(header);
            byte[] full = Arrays.copyOf(header, header.length + length);
            in.readFully(full, header.length, length);
            lastRx.set(System.nanoTime());
            PacketCodec.Packet packet = PacketCodec.decode(full);
            log.log("RX type=" + packet.type + " len=" + length);
            if (packet.type == PacketCodec.MT_PING) {
                send(PacketCodec.pong());
            }
            listener.onPacket(packet);
        }
        throw new IOException("closed");
    }

    private void watchdogTick() {
        if (interactive && isConnected()
                && System.nanoTime() - lastRx.get() > TimeUnit.MILLISECONDS.toNanos(INTERACTIVE_SILENCE_MS)) {
            log.log("TV is silent while interactive — dropping connection");
            closeSocket(); // readLoop проснётся с ошибкой → onDisconnected
        }
    }

    private String reason(Exception e) {
        if (closedByUser) {
            return "closed";
        }
        if (e instanceof EOFException || e instanceof SSLException || e instanceof SocketException) {
            // Обрыв TCP без close_notify приходит как SSLException — это потеря связи, не ошибка TLS.
            return "connection lost" + (e.getMessage() == null ? "" : " (" + e.getMessage() + ")");
        }
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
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
                logSent(packet);
            } catch (IOException e) {
                log.log("Send failed: " + e);
                closeSocket();
            }
        }
    }

    /**
     * Пакеты голоса идут по десять в секунду: чтобы не заливать лог, они считаются и пишутся
     * сводкой раз в секунду (logcat к тому же схлопывает одинаковые строки подряд).
     */
    private void logSent(byte[] packet) {
        int type = packet.length > 1 ? packet[1] & 0xFF : -1;
        if (type != PacketCodec.MT_VOICE_PACKET) {
            flushVoiceLog();
            log.log("TX type=" + type + " bytes=" + packet.length);
            return;
        }
        voicePackets++;
        long now = System.currentTimeMillis();
        if (now - voiceReportAt >= VOICE_LOG_PERIOD_MS) {
            log.log("TX type=" + type + " x" + voicePackets);
            voicePackets = 0;
            voiceReportAt = now;
        }
    }

    /** Дописать в лог голосовые пакеты, накопившиеся с прошлой сводки. */
    private void flushVoiceLog() {
        if (voicePackets > 0) {
            log.log("TX type=" + PacketCodec.MT_VOICE_PACKET + " x" + voicePackets);
            voicePackets = 0;
        }
    }

    /** KEYEVENT: action = {@link PacketCodec#ACTION_DOWN} или {@link PacketCodec#ACTION_UP}. */
    public void sendKeyEvent(int action, int keyCode) {
        send(keys.keyEvent(action, keyCode));
    }

    /** Полное нажатие: DOWN, затем UP. */
    public void pressKey(int keyCode) {
        sendKeyEvent(PacketCodec.ACTION_DOWN, keyCode);
        sendKeyEvent(PacketCodec.ACTION_UP, keyCode);
    }

    @Override
    public void close() {
        closedByUser = true;
        running.set(false);
        watchdog.shutdownNow();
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
