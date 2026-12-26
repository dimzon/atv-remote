/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.tlsadb;

import io.github.dimzon.atvremote.core.ProtocolLog;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.zip.CRC32;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;

/**
 * TLS-транспорт ADB для wireless debugging (Android 11+).
 *
 * <p>Классический путь: TCP → CNXN → AUTH (RSA, dialog на ТВ) → CNXN.
 * Здесь: TCP → CNXN → STLS → TLS 1.3 (клиентский сертификат) → CNXN (без AUTH).
 * После TLS апгрейда используем тот же пакетный слой и мультиплексор потоков,
 * что и в {@code AdbClient}: {@link #shell(String)} и {@link #openStream(String)}.
 */
public final class AdbTlsConnection implements Closeable {
    private static final int A_CNXN = 0x4e584e43;
    private static final int A_AUTH = 0x48545541;
    private static final int A_OPEN = 0x4e45504f;
    private static final int A_OKAY = 0x59414b4f;
    private static final int A_WRTE = 0x45545257;
    private static final int A_CLSE = 0x45534c43;
    private static final int A_STLS = 0x534c5453;

    private static final int VERSION = 0x01000001;
    private static final int MAX_DATA = 256 * 1024;
    private static final int CONNECT_TIMEOUT_MS = 8000;
    private static final int HANDSHAKE_TIMEOUT_MS = 20000;
    private static final int SHELL_TIMEOUT_MS = 30000;

    private Socket socket;
    private DataInputStream in;
    private OutputStream out;
    private int nextLocalId = 1;
    private final Map<Integer, ShellSession> streams = new HashMap<>();
    private Thread dispatchThread;
    private final ProtocolLog log;
    private final AdbTlsIdentity identity;

    private AdbTlsConnection(AdbTlsIdentity identity, ProtocolLog log) {
        this.identity = identity;
        this.log = log;
    }

    /** Подключиться по STLS-порту wireless debugging; сертификат должен быть уже сопряжён. */
    public static AdbTlsConnection connect(String host, int port, AdbTlsIdentity identity,
                                           ProtocolLog log) throws IOException {
        AdbTlsConnection client = new AdbTlsConnection(identity, log);
        try {
            client.open(host, port);
            return client;
        } catch (IOException | RuntimeException e) {
            client.close();
            throw e;
        }
    }

    private void open(String host, int port) throws IOException {
        Socket raw = new Socket();
        raw.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
        raw.setSoTimeout(HANDSHAKE_TIMEOUT_MS);
        this.socket = raw;
        this.in = new DataInputStream(raw.getInputStream());
        this.out = raw.getOutputStream();

        log.log("ADB-TLS: CNXN");
        send(A_CNXN, VERSION, MAX_DATA, "host::\0".getBytes(StandardCharsets.UTF_8));
        Packet reply = read();
        if (reply.command == A_AUTH) {
            // Устройство не сопряжено и предлагает классический RSA AUTH — TLS-пути здесь нет.
            throw new IOException("ADB-TLS: device expects classic RSA AUTH (not paired for TLS)");
        }
        if (reply.command != A_STLS) {
            throw new IOException("ADB-TLS: expected STLS, got 0x"
                    + Integer.toHexString(reply.command));
        }
        log.log("ADB-TLS: STLS");
        send(A_STLS, 1, 0, new byte[0]);

        try {
            SSLContext sc = SSLContext.getInstance("TLS");
            sc.init(identity.keyManagers(), identity.trustAllManagers(),
                    new java.security.SecureRandom());
            SSLSocket tls = (SSLSocket) sc.getSocketFactory()
                    .createSocket(raw, host, port, true);
            tls.setUseClientMode(true);
            tls.setEnabledProtocols(new String[]{"TLSv1.3"});
            tls.setSoTimeout(SHELL_TIMEOUT_MS);
            tls.startHandshake();
            this.socket = tls;
            this.in = new DataInputStream(tls.getInputStream());
            this.out = tls.getOutputStream();
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("ADB-TLS: handshake failed: " + e.getMessage(), e);
        }

        // После TLS устройство само присылает CNXN — сессия авторизована сертификатом.
        Packet cnxn = read();
        if (cnxn.command != A_CNXN) {
            throw new IOException("ADB-TLS: expected CNXN after TLS, got 0x"
                    + Integer.toHexString(cnxn.command));
        }
        log.log("ADB-TLS: connected, banner " + new String(cnxn.payload,
                StandardCharsets.ISO_8859_1).replace('\0', ' ').trim());
    }

    /** Выполнить shell-команду и вернуть stdout (короткоживущий стрим). */
    public String shell(String command) throws IOException {
        log.log("ADB-TLS shell: " + command);
        ShellSession session = openStream("shell:" + command);
        try {
            StringBuilder output = new StringBuilder();
            while (true) {
                Packet packet;
                try {
                    packet = session.pollPacket(5000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("ADB-TLS: interrupted shell");
                }
                if (packet == null) {
                    throw new IOException("ADB-TLS: shell timeout: " + command);
                }
                if (packet.command == A_CLSE) {
                    return output.toString();
                }
                if (packet.command == A_WRTE) {
                    output.append(new String(packet.payload, StandardCharsets.UTF_8));
                }
            }
        } finally {
            session.close();
        }
    }

    /** Открыть долгоживущий стрим-сервис (shell|tcp|...): retry как у классического AdbClient. */
    public ShellSession openStream(String service) throws IOException {
        ensureDispatch();
        for (int attempt = 0; attempt < 6; attempt++) {
            int localId = nextLocalId++;
            ShellSession session = new ShellSession(this, localId);
            synchronized (streams) {
                streams.put(localId, session);
            }
            send(A_OPEN, localId, 0, (service + "\0").getBytes(StandardCharsets.UTF_8));
            Packet first;
            try {
                first = session.inbox.poll(3000, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                synchronized (streams) {
                    streams.remove(localId, session);
                }
                throw new IOException("ADB-TLS: interrupted opening stream");
            }
            if (first != null && first.command == A_OKAY) {
                session.remoteId = first.arg0;
                return session;
            }
            synchronized (streams) {
                streams.remove(localId, session);
            }
            session.closed = true;
            if (first != null && first.command != A_CLSE) {
                throw new IOException("ADB-TLS: unexpected packet 0x"
                        + Integer.toHexString(first.command));
            }
            try {
                Thread.sleep(350);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("ADB-TLS: interrupted opening stream");
            }
        }
        throw new IOException("ADB-TLS: shell service refused: " + service);
    }

    private void ensureDispatch() {
        synchronized (streams) {
            if (dispatchThread == null) {
                dispatchThread = new Thread(this::dispatchLoop, "adb-tls-dispatch");
                dispatchThread.setDaemon(true);
                dispatchThread.start();
            }
        }
    }

    private void dispatchLoop() {
        try {
            while (true) {
                Packet packet;
                try {
                    packet = read();
                } catch (java.net.SocketTimeoutException idle) {
                    continue;
                }
                ShellSession session;
                synchronized (streams) {
                    session = streams.get(packet.arg1);
                }
                if (session != null) {
                    session.onPacket(packet);
                }
            }
        } catch (Exception ignored) {
        } finally {
            java.util.List<ShellSession> all;
            synchronized (streams) {
                all = new java.util.ArrayList<>(streams.values());
                streams.clear();
            }
            for (ShellSession session : all) {
                session.markClosed();
            }
        }
    }

    private synchronized void send(int command, int arg0, int arg1, byte[] payload) throws IOException {
        int length = payload.length;
        int checksum = (int) crc32(payload);
        ByteBuffer header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        header.putInt(command);
        header.putInt(arg0);
        header.putInt(arg1);
        header.putInt(length);
        header.putInt(checksum);
        header.putInt(command ^ 0xFFFFFFFF);
        out.write(header.array());
        if (length > 0) {
            out.write(payload);
        }
        out.flush();
    }

    private Packet read() throws IOException {
        byte[] header = new byte[24];
        try {
            in.readFully(header);
        } catch (java.io.EOFException e) {
            throw new IOException("ADB-TLS: connection closed by device", e);
        }
        ByteBuffer buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        int command = buffer.getInt();
        int arg0 = buffer.getInt();
        int arg1 = buffer.getInt();
        int length = buffer.getInt();
        int checksum = buffer.getInt();
        int magic = buffer.getInt();
        if ((command ^ 0xFFFFFFFF) != magic) {
            throw new IOException("ADB-TLS: bad packet (magic)");
        }
        if (length < 0 || length > MAX_DATA) {
            throw new IOException("ADB-TLS: bad packet length " + length);
        }
        byte[] payload = new byte[length];
        in.readFully(payload);
        if (length > 0 && checksum != 0 && (int) crc32(payload) != checksum) {
            throw new IOException("ADB-TLS: bad packet (crc)");
        }
        return new Packet(command, arg0, arg1, payload);
    }

    private static long crc32(byte[] data) {
        CRC32 crc = new CRC32();
        crc.update(data);
        return crc.getValue() & 0xFFFFFFFFL;
    }

    @Override
    public void close() {
        try {
            if (socket != null) {
                socket.close();
            }
        } catch (IOException ignored) {
        }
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

    /** Долгоживущий стрим поверх TLS-ADB: строки пишутся в stdin сервиса, вывод — в очередь. */
    public static final class ShellSession implements Closeable {
        private final AdbTlsConnection client;
        private final int localId;
        private volatile int remoteId;
        private volatile boolean closed;
        private volatile long ackCount;
        private final StringBuilder captured = new StringBuilder();
        final BlockingQueue<Packet> inbox = new LinkedBlockingQueue<>();

        private ShellSession(AdbTlsConnection client, int localId) {
            this.client = client;
            this.localId = localId;
        }

        void onPacket(Packet packet) {
            if (packet.command == A_WRTE) {
                for (byte b : packet.payload) {
                    if (b == '\n') {
                        ackCount++;
                    }
                }
                synchronized (captured) {
                    captured.append(new String(packet.payload,
                            StandardCharsets.ISO_8859_1));
                }
                try {
                    client.send(A_OKAY, localId, packet.arg0, new byte[0]);
                } catch (Exception ignored) {
                }
            } else if (packet.command == A_CLSE) {
                closed = true;
                client.streams.remove(localId, this);
            }
            inbox.offer(packet);
        }

        void markClosed() {
            closed = true;
            inbox.offer(new Packet(A_CLSE, 0, 0, new byte[0]));
        }

        Packet pollPacket(long timeoutMs) throws InterruptedException {
            return inbox.poll(timeoutMs, TimeUnit.MILLISECONDS);
        }

        public long ackCount() {
            return ackCount;
        }

        public String capturedOutput() {
            synchronized (captured) {
                return captured.toString();
            }
        }

        public boolean awaitAck(long since, long timeoutMs) {
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (System.currentTimeMillis() < deadline) {
                if (ackCount > since) {
                    return true;
                }
                if (closed) {
                    return false;
                }
                try {
                    Thread.sleep(10);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
            return ackCount > since;
        }

        public synchronized void writeLine(String line) throws IOException {
            if (closed) {
                throw new IOException("ADB-TLS: shell session closed");
            }
            client.send(A_WRTE, localId, remoteId,
                    (line + "\n").getBytes(StandardCharsets.UTF_8));
        }

        public boolean isClosed() {
            return closed;
        }

        @Override
        public void close() {
            try {
                client.send(A_CLSE, localId, remoteId, new byte[0]);
            } catch (Exception ignored) {
            }
        }
    }
}
