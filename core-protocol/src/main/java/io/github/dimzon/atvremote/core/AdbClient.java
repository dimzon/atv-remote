/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.security.Signature;
import java.util.Arrays;
import java.util.Base64;

/**
 * Минимальный ADB-клиент (classic RSAAUTH, как у adb на Android ≤ 10 и на большинстве
 * прошивок): TCP 5555 → CNXN → AUTH (подпись токена нашим RSA-ключом; первый раз ТВ
 * покажет «Разрешить отладку?», ключ запоминается по согласию) → CNXN → shell-сервисы.
 *
 * <p>Команды выполняются через {@code shell:<cmd>}: клавиши — {@code input keyevent N},
 * текст — {@code input text ...}. Короткоживущие сессии: каждое нажатие = OPEN/OKAY/
 * WRTE…/CLSE. Это просто и предсказуемо; при желании ускоряется постоянным shell-потоком.
 *
 * <p>Подключение на TLS-портах (STLS, wireless debugging) — {@link #connectTls}: тот же
 * сокет и пакетный слой после TLS 1.3.
 */
public final class AdbClient implements AdbLink {
    private static final int A_CNXN = 0x4e584e43;
    private static final int A_AUTH = 0x48545541;
    private static final int A_OPEN = 0x4e45504f;
    private static final int A_OKAY = 0x59414b4f;
    private static final int A_WRTE = 0x45545257;
    private static final int A_CLSE = 0x45534c43;
    private static final int A_STLS = 0x534c5453;

    private static final int AUTH_TOKEN = 1;
    private static final int AUTH_SIGNATURE = 2;
    private static final int AUTH_RSAPUBLICKEY = 3;

    private static final int VERSION = 0x01000001;
    private static final int MAX_DATA = 256 * 1024;
    /** Сколько ждём решения «Разрешить отладку?» на экране ТВ. */
    private static final int AUTH_TIMEOUT_MS = 60000;
    private static final int SHELL_TIMEOUT_MS = 30000;

    private Socket socket;
    private DataInputStream in;
    private DataOutputStream out;
    private int nextLocalId = 1;
    /** Живые стримы по localId; единственный поток чтения маршрутизирует пакеты сюда. */
    private final java.util.Map<Integer, ShellSession> streams = new java.util.HashMap<>();
    private Thread dispatchThread;
    private final ProtocolLog log;
    private volatile boolean tls;

    private AdbClient(Socket socket, ProtocolLog log) throws IOException {
        this.log = log;
        rebind(socket);
    }

    private void rebind(Socket socket) throws IOException {
        this.socket = socket;
        this.in = new DataInputStream(socket.getInputStream());
        this.out = new DataOutputStream(socket.getOutputStream());
    }

    /**
     * Подключение к wireless debugging (STLS, TLS 1.3): CNXN → STLS → TLS с клиентским
     * сертификатом → CNXN (ключ должен быть уже сопряжён через {@code AdbTlsPairing}).
     * На выходе — тот же {@link AdbClient}, поэтому инжектор и shell работают без изменений.
     */
    public static AdbClient connectTls(String host, int port,
                                       io.github.dimzon.atvremote.core.tlsadb.AdbTlsIdentity identity,
                                       ProtocolLog log) throws IOException {
        Socket raw = new Socket();
        raw.connect(new InetSocketAddress(host, port), 8000);
        raw.setSoTimeout(20000);
        AdbClient client = new AdbClient(raw, log);
        try {
            log.log("ADB-STLS: CNXN");
            client.send(A_CNXN, VERSION, MAX_DATA, "host::\0".getBytes(StandardCharsets.UTF_8));
            Packet first = client.read();
            if (first.command != A_STLS) {
                throw new IOException("ADB-STLS: expected STLS, got 0x"
                        + Integer.toHexString(first.command));
            }
            client.send(A_STLS, 1, 0, new byte[0]);
            javax.net.ssl.SSLContext sc = javax.net.ssl.SSLContext.getInstance("TLS");
            sc.init(identity.keyManagers(), identity.trustAllManagers(),
                    new java.security.SecureRandom());
            javax.net.ssl.SSLSocket tls = (javax.net.ssl.SSLSocket) sc.getSocketFactory()
                    .createSocket(raw, host, port, true);
            tls.setUseClientMode(true);
            tls.setEnabledProtocols(new String[]{"TLSv1.3"});
            tls.setSoTimeout(SHELL_TIMEOUT_MS);
            tls.startHandshake();
            client.rebind(tls);
            client.tls = true;
            Packet cnxn = client.read();
            if (cnxn.command != A_CNXN) {
                throw new IOException("ADB-STLS: expected CNXN after TLS, got 0x"
                        + Integer.toHexString(cnxn.command));
            }
            log.log("ADB-STLS: connected");
            return client;
        } catch (Exception e) {
            client.close();
            String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            // Похоже на отказ в TLS-сертификате (ключ не сопряжён) — пробросим понятную причину.
            throw new IOException("ADB-STLS: " + msg, e);
        }
    }

    /** Открыть TLS 1.3 сокет поверх уже открытого raw (используется автодетектом). */
    private static Socket upgradeToTls(Socket raw, String host, int port,
                                       io.github.dimzon.atvremote.core.tlsadb.AdbTlsIdentity identity)
            throws Exception {
        javax.net.ssl.SSLContext sc = javax.net.ssl.SSLContext.getInstance("TLS");
        sc.init(identity.keyManagers(), identity.trustAllManagers(),
                new java.security.SecureRandom());
        javax.net.ssl.SSLSocket tls = (javax.net.ssl.SSLSocket) sc.getSocketFactory()
                .createSocket(raw, host, port, true);
        tls.setUseClientMode(true);
        tls.setEnabledProtocols(new String[]{"TLSv1.3"});
        tls.setSoTimeout(SHELL_TIMEOUT_MS);
        tls.startHandshake();
        return tls;
    }

    /**
     * Автодетект ADB на указанном адресе/порту:
     * - ответ STLS → TLS 1.3 с ключом из {@code identity} (сертификат должен быть сопряжён);
     * - AUTH/CNXN → classic RSA-AUTH (при необходимости — диалог на ТВ).
     * При таймауте classic AUTH выбрасываем {@link AdbPairingRequiredException}.
     */
    public static AdbLink connectAuto(String host, int port, IdentityStore identity,
                                      ProtocolLog log) throws IOException {
        Socket socket = new Socket();
        socket.connect(new InetSocketAddress(host, port), 8000);
        socket.setSoTimeout(AUTH_TIMEOUT_MS);
        AdbClient client = new AdbClient(socket, log);
        boolean stlsSent = false;
        try {
            log.log("ADB: CNXN (auto)");
            client.send(A_CNXN, VERSION, MAX_DATA, "host::\0".getBytes(StandardCharsets.UTF_8));
            Packet packet = client.read();
            if (packet.command == A_STLS) {
                log.log("ADB: STLS negotiated -> TLS 1.3");
                client.send(A_STLS, 1, 0, new byte[0]);
                stlsSent = true;
                Socket tls = upgradeToTls(socket, host, port,
                        io.github.dimzon.atvremote.core.tlsadb.AdbTlsIdentity.from(identity));
                client.rebind(tls);
                client.tls = true;
                Packet cnxn = client.read();
                if (cnxn.command != A_CNXN) {
                    throw new IOException("ADB: expected CNXN after STLS, got 0x"
                            + Integer.toHexString(cnxn.command));
                }
                socket.setSoTimeout(SHELL_TIMEOUT_MS);
                return client;
            }
            // Классический путь: продолжаем handshake с уже прочитанным первым пакетом.
            client.handshakeFrom(keyPairOf(identity), packet, socket);
            socket.setSoTimeout(SHELL_TIMEOUT_MS);
            return client;
        } catch (AdbPairingRequiredException e) {
            client.close();
            throw e;
        } catch (Exception e) {
            client.close();
            String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            if (stlsSent || e instanceof java.net.SocketTimeoutException
                    || e instanceof javax.net.ssl.SSLException) {
                boolean wasTls = stlsSent || e instanceof javax.net.ssl.SSLException;
                throw new AdbPairingRequiredException(msg, e, wasTls);
            }
            throw new IOException(msg, e);
        }
    }

    private static KeyPair keyPairOf(IdentityStore identity) {
        return identity.keyPair();
    }

    /** true, если этот экземпляр установлен по STLS (TLS 1.3), иначе — classic. */
    public boolean isTls() {
        return tls;
    }

    private void handshakeFrom(KeyPair keyPair, Packet first, Socket socket) throws IOException {
        Packet packet = first;
        boolean signatureSent = false;
        boolean keySent = false;
        while (true) {
            switch (packet.command) {
                case A_CNXN:
                    log.log("ADB: connected, banner "
                            + new String(packet.payload, StandardCharsets.ISO_8859_1)
                                    .replace('\0', ' ').trim());
                    return;
                case A_AUTH:
                    if (packet.arg0 == AUTH_TOKEN && !signatureSent) {
                        signatureSent = true;
                        send(A_AUTH, AUTH_SIGNATURE, 0, sign(keyPair, packet.payload));
                    } else if (packet.arg0 == AUTH_TOKEN && !keySent) {
                        keySent = true;
                        send(A_AUTH, AUTH_RSAPUBLICKEY, 0, publicKeyPayload(keyPair));
                    } else {
                        throw new AdbPairingRequiredException("ADB: key rejected on the device", null);
                    }
                    break;
                case A_STLS:
                    throw new AdbPairingRequiredException("ADB: unexpected STLS after classic CNXN", null);
                default:
                    throw new IOException("ADB: unexpected packet 0x"
                            + Integer.toHexString(packet.command));
            }
            try {
                packet = read();
            } catch (java.net.SocketTimeoutException timeout) {
                throw new AdbPairingRequiredException(
                        "ADB: confirm debugging on the device screen", timeout);
            }
        }
    }

    /**
     * Подключается и проходит авторизацию. Если ключ ещё не разрешён на ТВ, ждёт до минуты,
     * пока пользователь подтвердит диалог на экране.
     */
    public static AdbClient connect(String host, int port, KeyPair keyPair, ProtocolLog log)
            throws IOException {
        Socket socket = new Socket();
        socket.connect(new InetSocketAddress(host, port), 8000);
        socket.setSoTimeout(AUTH_TIMEOUT_MS);
        AdbClient client = new AdbClient(socket, log);
        try {
            client.handshake(keyPair);
            socket.setSoTimeout(SHELL_TIMEOUT_MS);
            return client;
        } catch (IOException | RuntimeException e) {
            client.close();
            throw e;
        }
    }

    /**
     * Лёгкая CNXN-проба для сканера подсети: настоящий adbd отвечает на наш CNXN пакетом
     * AUTH (токен, когда ключ ещё не разрешён) или CNXN с баннером (авторизация не требуется).
     * Ничего не подписываем — состояние ТВ не меняется, только удостоверяемся, что на адресе adbd.
     */
    public static boolean probe(String host, int port, int timeoutMs, ProtocolLog log) {
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(host, port), timeoutMs);
            socket.setSoTimeout(timeoutMs);
            AdbClient client = new AdbClient(socket, log);
            try {
                client.send(A_CNXN, VERSION, MAX_DATA, "host::\0".getBytes(StandardCharsets.UTF_8));
                Packet packet = client.read();
                boolean adb = packet.command == A_AUTH || packet.command == A_CNXN
                        || packet.command == A_STLS;
                if (log != null) {
                    log.log("adb probe " + host + ":" + port + " -> "
                            + (adb ? "adbd" : "packet 0x" + Integer.toHexString(packet.command)));
                }
                return adb;
            } finally {
                client.close();
            }
        } catch (Exception e) {
            if (log != null) {
                log.log("adb probe " + host + ":" + port + " failed: " + e.getMessage());
            }
            return false;
        }
    }

    private void handshake(KeyPair keyPair) throws IOException {
        log.log("ADB: CNXN");
        send(A_CNXN, VERSION, MAX_DATA, "host::\0".getBytes(StandardCharsets.UTF_8));
        boolean signatureSent = false;
        boolean keySent = false;
        while (true) {
            Packet packet = read();
            switch (packet.command) {
                case A_CNXN:
                    log.log("ADB: connected, device banner " + new String(packet.payload,
                            StandardCharsets.ISO_8859_1).replace('\0', ' ').trim());
                    return;
                case A_AUTH:
                    if (packet.arg0 == AUTH_TOKEN && !signatureSent) {
                        signatureSent = true;
                        byte[] signature = sign(keyPair, packet.payload);
                        log.log("ADB: AUTH token -> signature");
                        send(A_AUTH, AUTH_SIGNATURE, 0, signature);
                    } else if (packet.arg0 == AUTH_TOKEN && !keySent) {
                        keySent = true;
                        log.log("ADB: AUTH token -> public key (confirm debugging on TV)");
                        send(A_AUTH, AUTH_RSAPUBLICKEY, 0, publicKeyPayload(keyPair));
                    } else {
                        throw new IOException("ADB: key rejected on the TV");
                    }
                    break;
                case A_STLS:
                    throw new IOException("ADB: device requires TLS (STLS) - Android 11+");
                default:
                    throw new IOException("ADB: unexpected packet 0x"
                            + Integer.toHexString(packet.command));
            }
        }
    }

    /** Выполнить shell-команду и вернуть её stdout (через стрим в demux-очереди). */
    @Override
    public String shell(String command) throws IOException {
        log.log("ADB shell: " + command);
        ShellSession session = (ShellSession) openStream("shell:" + command);
        try {
            StringBuilder output = new StringBuilder();
            while (true) {
                Packet packet;
                try {
                    // Без таймаута зависший стрим клинит поток команд навсегда (жалобы на «виснет до переподключения»).
                    packet = session.pollPacket(5000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("ADB: interrupted shell");
                }
                if (packet == null) {
                    throw new IOException("ADB: shell timeout: " + command);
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

    /**
     * Долгоживущий shell-поток: строки пишутся в stdin сервиса, вывод дренится фоновым
     * потоком. Нужен инжектору ввода (app_process живёт в таком потоке постоянно):
     * одна строка = одно событие, без OPEN/CLSE и спавна процесса на клавишу.
     * Одновременно с {@link #shell(String)} на одном подключении не использовать —
     * читатель сессии владеет входом.
     */
    public static final class ShellSession implements AdbStream {
        private final AdbClient client;
        private final int localId;
        private volatile int remoteId;
        private volatile boolean closed;
        /** Число строк-подтверждений от сервиса (ack на команду; см. инжектор). */
        private volatile long ackCount;
        /** Весь вывод сервиса текстом (для интерактивных shell-сессий: ответы на команды). */
        private final StringBuilder captured = new StringBuilder();
        /** Пакеты этого стрима от единого читателя соединения (demux в AdbClient). */
        private final java.util.concurrent.BlockingQueue<Packet> inbox =
                new java.util.concurrent.LinkedBlockingQueue<>();

        private ShellSession(AdbClient client, int localId) {
            this.client = client;
            this.localId = localId;
        }

        /** Вызывается единственным потоком чтения соединения: ack, захват вывода, очередь. */
        void onPacket(Packet packet) {
            if (packet.command == A_WRTE) {
                for (byte b : packet.payload) {
                    if (b == '\n') {
                        ackCount++;
                    }
                }
                synchronized (captured) {
                    captured.append(new String(packet.payload,
                            java.nio.charset.StandardCharsets.ISO_8859_1));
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

        Packet takePacket() throws InterruptedException {
            return inbox.take();
        }

        Packet pollPacket(long timeoutMs) throws InterruptedException {
            return inbox.poll(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
        }

        /** Сколько строк-подтверждений пришло от сервиса за всё время сессии. */
        @Override
        public long ackCount() {
            return ackCount;
        }

        /** Весь захваченный вывод сессии на текущий момент. */
        @Override
        public String capturedOutput() {
            synchronized (captured) {
                return captured.toString();
            }
        }

        /** Дождаться маркера в выводе сессии (интерактивный shell: ответ на команду). */
        public boolean awaitOutput(String marker, long timeoutMs) {
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (System.currentTimeMillis() < deadline) {
                if (capturedOutput().contains(marker)) {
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
            return capturedOutput().contains(marker);
        }

        /** Дождаться роста счётчика подтверждений (таймаут — сессия молчит/мёртва). */
        @Override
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
                throw new IOException("ADB: shell session closed");
            }
            client.send(A_WRTE, localId, remoteId,
                    (line + "\n").getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public boolean isClosed() {
            return closed;
        }

        /** Дождаться CLSE от пира после close() (demux ставит closed при его получении). */
        public boolean awaitClosed(long timeoutMs) {
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (System.currentTimeMillis() < deadline) {
                if (closed) {
                    return true;
                }
                try {
                    Thread.sleep(10);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return closed;
                }
            }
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

    /**
     * Открыть долгоживущий shell-сервис и вернуть сессию для построчной записи в его stdin.
     * Ряд прошивок (Ugoos X3) отказывает OPEN-ом второй shell-сессии сразу после предыдущей,
     * пока та не остыла, — повторяем с паузой, прежде чем сдаться.
     */
    public ShellSession openShellSession(String service) throws IOException {
        return (ShellSession) openStream(service);
    }

    /** Открыть любой долгоживущий стрим-сервис (shell|tcp|...): retry как у shell. */
    @Override
    public AdbStream openStream(String service) throws IOException {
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
                first = session.inbox.poll(3000, java.util.concurrent.TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                synchronized (streams) {
                    streams.remove(localId, session);
                }
                throw new IOException("ADB: interrupted opening stream");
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
                throw new IOException("ADB: unexpected packet 0x"
                        + Integer.toHexString(first.command));
            }
            try {
                Thread.sleep(350);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("ADB: interrupted opening stream");
            }
        }
        throw new IOException("ADB: shell service refused: " + service);
    }

    /** Единственный читатель сокета после хендшейка: маршрутизирует пакеты по стримам. */
    private void ensureDispatch() {
        synchronized (streams) {
            if (dispatchThread == null) {
                dispatchThread = new Thread(this::dispatchLoop, "adb-dispatch");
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
                    continue; // сокет с таймаутом после хендшейка — просто ждём дальше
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
            // сокет закрыли — все стримы мертвы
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

    private static byte[] sign(KeyPair keyPair, byte[] token) throws IOException {
        // Классический ADB-quirk: adbd публичным ключом расшифровывает подпись и сверяет
        // хвост с самим токеном (не с его хешем) — подпись строится вручную:
        // EM = 0x00 0x01 PS(0xFF) 0x00 || DigestInfo-SHA1 || token, sig = EM^d mod n.
        // Стандартный SHA1withRSA (DigestInfo||SHA1(token)) настоящий adbd отклоняет.
        try {
            java.security.interfaces.RSAPrivateKey priv =
                    (java.security.interfaces.RSAPrivateKey) keyPair.getPrivate();
            byte[] digestInfo = {
                    0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00,
                    0x04, 0x14};
            int size = (priv.getModulus().bitLength() + 7) / 8;
            int tLen = digestInfo.length + token.length;
            if (size < tLen + 11) {
                throw new IOException("ADB: token too long for key");
            }
            byte[] em = new byte[size];
            em[1] = 0x01;
            int psLen = size - tLen - 3;
            java.util.Arrays.fill(em, 2, 2 + psLen, (byte) 0xFF);
            System.arraycopy(digestInfo, 0, em, size - tLen, digestInfo.length);
            System.arraycopy(token, 0, em, size - token.length, token.length);
            java.math.BigInteger sig = new java.math.BigInteger(1, em)
                    .modPow(priv.getPrivateExponent(), priv.getModulus());
            byte[] out = new byte[size];
            byte[] raw = sig.toByteArray();
            System.arraycopy(raw, Math.max(0, raw.length - size), out,
                    Math.max(0, size - raw.length), Math.min(size, raw.length));
            return out;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("ADB: token signing failed", e);
        }
    }

    /**
     * Публичный ключ в формате adb (android_pubkey): base64 от
     * {len_words, n0inv, modulus LE, rr LE, exponent} + " " + userinfo + '\0'.
     */
    static byte[] publicKeyPayload(KeyPair keyPair) throws IOException {
        byte[] blob = publicKeyBlob(keyPair);
        String base64 = Base64.getEncoder().encodeToString(blob);
        byte[] payload = (base64 + " passatizhi@atv\0").getBytes(StandardCharsets.US_ASCII);
        return payload;
    }

    /** 524-байтный Android-блоб RSA-ключа (modulus 2048). */
    static byte[] publicKeyBlob(KeyPair keyPair) throws IOException {
        BigInteger modulus = ((java.security.interfaces.RSAPublicKey) keyPair.getPublic())
                .getModulus();
        BigInteger exponent = ((java.security.interfaces.RSAPublicKey) keyPair.getPublic())
                .getPublicExponent();
        int length = (modulus.bitLength() + 7) / 8;
        if (length > 256) {
            throw new IOException("ADB: key longer than 2048 bits");
        }
        byte[] n = toLittleEndian(modulus, 256);
        BigInteger n0 = modulus.mod(BigInteger.ONE.shiftLeft(32));
        // n0inv = -1 / n0 (mod 2^32)
        long n0inv = (0x100000000L - n0.modInverse(BigInteger.valueOf(1L << 32))
                .longValue() % 0x100000000L) % 0x100000000L;
        BigInteger rr = BigInteger.valueOf(2).pow(4096).mod(modulus);
        byte[] rrBytes = toLittleEndian(rr, 256);
        ByteBuffer buffer = ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN);
        buffer.putInt(length / 4);          // len в 32-битных словах (64)
        buffer.putInt((int) n0inv);
        buffer.put(n);
        buffer.put(rrBytes);
        buffer.putInt(exponent.intValue());
        return buffer.array();
    }

    private static byte[] toLittleEndian(BigInteger value, int size) {
        byte[] big = value.toByteArray();
        int offset = big.length > size && big[0] == 0 ? 1 : 0;
        int copy = Math.min(big.length - offset, size);
        byte[] out = new byte[size];
        for (int i = 0; i < copy; i++) {
            out[i] = big[big.length - 1 - i]; // reverse: BE → LE
        }
        return out;
    }

    // synchronized: заголовок и payload должны уйти одним куском — читатель сессии
    // шлёт OKAY-подтверждения с другого потока, без атомарности пакеты перемешиваются.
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
        } catch (EOFException e) {
            throw new IOException("ADB: connection closed by device", e);
        }
        ByteBuffer buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        int command = buffer.getInt();
        int arg0 = buffer.getInt();
        int arg1 = buffer.getInt();
        int length = buffer.getInt();
        int checksum = buffer.getInt();
        int magic = buffer.getInt();
        if ((command ^ 0xFFFFFFFF) != magic) {
            throw new IOException("ADB: bad packet (magic)");
        }
        if (length < 0 || length > MAX_DATA) {
            throw new IOException("ADB: bad packet length " + length);
        }
        byte[] payload = new byte[length];
        in.readFully(payload);
        // С протокола 0x01000001 «skip checksum»: adbd кладёт 0 — проверяем, только
        // если контрольная сумма реально прислана (старые устройства считают её честно).
        if (length > 0 && checksum != 0 && (int) crc32(payload) != checksum) {
            throw new IOException("ADB: bad packet (crc)");
        }
        return new Packet(command, arg0, arg1, payload);
    }

    private static long crc32(byte[] data) {
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(data);
        return crc.getValue() & 0xFFFFFFFFL;
    }

    @Override
    public void close() {
        try {
            socket.close();
        } catch (IOException ignored) {
            // уже закрыт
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
}
