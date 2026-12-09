/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Locale;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Третий протокол — Ugoos Remote (Kryonet). Спека: docs/protocol-ugoos.md.
 * Запросы клиент шлёт UDP (kryo-объекты), ответы приходят по TCP. После сопряжения
 * текст команды шифруется AES-128-CTR (ключ = IV = authKey, 16 ASCII-символов).
 */
public final class RemoteTvUgoos extends RemoteTV {
    public static final int TCP_PORT = 54555;
    public static final int UDP_PORT = 54777;

    /** Для тестов: сервер в loopback слушает случайные порты. */
    static volatile int udpPortForTest = -1;
    static volatile int tcpPortForTest = -1;

    // Люфтовая задержка версии клиента в start_auth: сервер различает «старый» клиент по b<=1963.
    private static final String CLIENT_BUILD = "b2331";

    // Android KeyEvent.KEYCODE_* (значения — контракт API, не зависимость от android.jar).
    private static final int KEY_HOME = 3;
    private static final int KEY_BACK = 4;
    private static final int KEY_DPAD_UP = 19;
    private static final int KEY_DPAD_DOWN = 20;
    private static final int KEY_DPAD_LEFT = 21;
    private static final int KEY_DPAD_RIGHT = 22;
    private static final int KEY_DPAD_CENTER = 23;
    private static final int KEY_VOLUME_UP = 24;
    private static final int KEY_VOLUME_DOWN = 25;
    private static final int KEY_ENTER = 66;
    private static final int KEY_DEL = 67;
    private static final int KEY_MENU = 82;
    private static final int KEY_MUTE = 91;
    private static final int KEY_PLAY_PAUSE = 85;
    private static final int KEY_REWIND = 89;
    private static final int KEY_FAST_FORWARD = 90;
    private static final int KEY_MEDIA_PLAY = 126;
    private static final int KEY_MEDIA_PAUSE = 127;

    private final String host;
    private final int port;
    private final String deviceKey;
    private final IdentityStore identity;
    private final ProtocolLog log;

    private volatile Socket tcp;
    private volatile DataOutputStream tcpOut;
    private volatile DatagramSocket udp;
    private volatile InetAddress address;
    private volatile int connectionId = -1;
    private volatile boolean running;
    private volatile String authKey;
    private volatile String serial = "";
    private final AtomicInteger generation = new AtomicInteger();
    private volatile java.util.Timer keepAlive;

    private volatile float lastX;
    private volatile float lastY;
    private volatile float downX;
    private volatile float downY;
    private volatile float movedPx;

    public RemoteTvUgoos(String host, int port, String clientName, IdentityStore identity,
                         ProtocolLog log, Listener listener) {
        super(log, listener);
        this.host = host;
        // Порт управления у протокола фиксированный: параметр port относится к v1/v2 (6466).
        int override = tcpPortForTest;
        this.port = override > 0 ? override : TCP_PORT;
        this.deviceKey = host + ":" + this.port;
        this.identity = identity;
        this.log = log;
    }

    // ------------------------------------------------------------------ канал

    @Override
    protected void openLink() {
        closeLink();
        final int gen = generation.incrementAndGet();
        try {
            address = InetAddress.getByName(host);
            Socket socket = new Socket();
            socket.connect(new InetSocketAddress(address, port), 2000);
            socket.setSoTimeout(3000);
            socket.setTcpNoDelay(true);
            DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            tcp = socket;
            tcpOut = out;

            // Kryonet handshake: сервер сам присылает RegisterTCP{connectionID} сразу после
            // accept. Писать что-либо в TCP до UDP-регистрации нельзя — сервер закроет
            // «pending» соединение.
            UgoosKryo.Incoming registered = await(in, UgoosKryo.REGISTER_TCP, 3000);
            connectionId = registered.value;
            log.log("ugoos: TCP registered id=" + connectionId);

            DatagramSocket datagram = new DatagramSocket();
            datagram.connect(address, udpPort());
            udp = datagram;
            sendUdp(UgoosKryo.withInt(UgoosKryo.REGISTER_UDP, connectionId));
            await(in, UgoosKryo.REGISTER_UDP, 3000);

            // Identity: нужен serial — по нему хранится authKey.
            sendUdp(UgoosKryo.withText(UgoosKryo.SOME_REQUEST, "server-identity"));
            UgoosKryo.Incoming identityResponse = await(in, UgoosKryo.SOME_RESPONSE, 3000);
            serial = parseSerial(identityResponse.text);
            log.log("ugoos: server identity: "
                    + (identityResponse.text == null ? "?" : identityResponse.text.replace('\n', '|')));

            String key = identity.authKeyFor(authKeyId(serial));
            if (key == null) {
                key = identity.authKeyFor(authKeyId("")); // до появления serial (старые записи)
            }
            if (key == null) {
                log.log("ugoos: pairing required (no auth key for serial '" + serial + "')");
                closeLink();
                pairingNeeded();
                return;
            }
            authKey = key;

            // check-connection: подтверждает ключ и что сервер авторизовал наш IP.
            sendCommand("check-connection");
            UgoosKryo.Incoming check = await(in, UgoosKryo.SOME_RESPONSE, 2500);
            String answer = check.value == 4 && check.text != null
                    ? decrypt(check.text) : null;
            if (!"OK".equals(answer)) {
                log.log("ugoos: check-connection failed (" + check + ")");
                closeLink();
                pairingNeeded();
                return;
            }

            running = true;
            Thread reader = new Thread(() -> readLoop(socket, in, gen), "atv-remote-ugoos");
            reader.setDaemon(true);
            reader.start();
            startKeepAlive();
            log.log("ugoos: connected to serial " + serial);
            ready();
        } catch (Exception e) {
            if (gen == generation.get()) {
                log.log("ugoos: connect failed: " + e);
                closeLink();
                linkLost(e.getMessage());
            }
        }
    }

    private void readLoop(Socket socket, DataInputStream in, int gen) {
        while (running && gen == generation.get()) {
            byte[] payload;
            try {
                payload = readFrame(in);
            } catch (java.net.SocketTimeoutException silence) {
                // Сервер молчит между командами — это НЕ обрыв: связь держит KeepAlive.
                continue;
            } catch (Exception e) {
                if (gen == generation.get() && running) {
                    whenCurrent(gen, () -> linkLost("connection lost: " + e));
                }
                return;
            }
            UgoosKryo.Incoming message = UgoosKryo.read(payload);
            onThread(() -> {
                if (gen != generation.get()) {
                    return;
                }
                if (message.classId == UgoosKryo.SOME_RESPONSE) {
                    log.log("ugoos: response type=" + message.value + " " + preview(message.text));
                } else {
                    log.log("ugoos: incoming " + message);
                }
            });
        }
    }

    private void whenCurrent(int gen, Runnable action) {
        onThread(() -> {
            if (gen == generation.get()) {
                action.run();
            }
        });
    }

    private void startKeepAlive() {
        stopKeepAlive();
        java.util.Timer timer = new java.util.Timer("ugoos-keepalive", true);
        timer.schedule(new java.util.TimerTask() {
            @Override
            public void run() {
                DataOutputStream out = tcpOut;
                if (out == null || !running) {
                    return;
                }
                try {
                    UgoosKryo.writeFrame(out, UgoosKryo.empty(UgoosKryo.KEEP_ALIVE));
                } catch (Exception e) {
                    whenCurrent(generation.get(), () -> linkLost("keepalive failed"));
                }
            }
        }, 4000, 4000);
        keepAlive = timer;
    }

    private void stopKeepAlive() {
        java.util.Timer timer = keepAlive;
        keepAlive = null;
        if (timer != null) {
            timer.cancel();
        }
    }

    @Override
    protected void closeLink() {
        running = false;
        generation.incrementAndGet();
        stopKeepAlive();
        DatagramSocket datagram = udp;
        udp = null;
        if (datagram != null) {
            datagram.close();
        }
        Socket socket = tcp;
        tcp = null;
        tcpOut = null;
        if (socket != null) {
            try {
                socket.close();
            } catch (Exception ignored) {
            }
        }
    }

    // ------------------------------------------------------------------ сопряжение

    @Override
    protected void runPairing(PinSupplier code) throws Exception {
        InetAddress server = InetAddress.getByName(host);
        Socket socket = new Socket();
        socket.connect(new InetSocketAddress(server, port), 2000);
        socket.setSoTimeout(5000);
        DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
        DataOutputStream out = new DataOutputStream(socket.getOutputStream());
        DatagramSocket datagram = new DatagramSocket();
        datagram.connect(server, udpPort());
        java.util.concurrent.atomic.AtomicBoolean pairing = new java.util.concurrent.atomic.AtomicBoolean(true);
        Thread heartbeat = new Thread(() -> {
            // Сервер закрывает TCP после 12 с тишины — во время ожидания кода шлём KeepAlive.
            try {
                while (pairing.get()) {
                    Thread.sleep(4000);
                    if (pairing.get()) {
                        UgoosKryo.writeFrame(out, UgoosKryo.empty(UgoosKryo.KEEP_ALIVE));
                    }
                }
            } catch (Exception ignored) {
            }
        }, "ugoos-pair-heartbeat");
        heartbeat.setDaemon(true);
        heartbeat.start();
        try {
            log.log("ugoos pairing: connected, waiting register");
            int id = await(in, UgoosKryo.REGISTER_TCP, 3000).value;
            log.log("ugoos pairing: register id=" + id);
            sendUdp(datagram, UgoosKryo.withInt(UgoosKryo.REGISTER_UDP, id));
            await(in, UgoosKryo.REGISTER_UDP, 3000);
            log.log("ugoos pairing: udp registered");

            sendUdp(datagram, UgoosKryo.withText(UgoosKryo.SOME_REQUEST, "server-identity"));
            UgoosKryo.Incoming identityResponse = await(in, UgoosKryo.SOME_RESPONSE, 3000);
            String serverSerial = parseSerial(identityResponse.text);
            log.log("ugoos pairing: server serial '" + serverSerial + "'");

            sendUdp(datagram, UgoosKryo.withText(UgoosKryo.PAIRING_REQUEST, "begin_messaging"));
            UgoosKryo.Incoming keyResponse = await(in, UgoosKryo.SOME_RESPONSE, 5000);
            if (keyResponse.value != 3 || keyResponse.text == null) {
                throw new IllegalStateException("no RSA key in pairing response: " + keyResponse);
            }
            // Сервер отдаёт hex ПЕРЕВЁРНУТОЙ строки DER.
            String reversed = new StringBuilder(keyResponse.text).reverse().toString();
            PublicKey publicKey = KeyFactory.getInstance("RSA")
                    .generatePublic(new X509EncodedKeySpec(hex(reversed)));

            String stored = identity.authKeyFor(authKeyId(serverSerial));
            String start = stored != null
                    ? "start_auth " + CLIENT_BUILD + " " + stored
                    : "start_auth " + CLIENT_BUILD;
            sendUdp(datagram, UgoosKryo.withText(UgoosKryo.PAIRING_REQUEST,
                    hex(rsaEncrypt(start.getBytes(StandardCharsets.UTF_8), publicKey))));

            String authKeyValue = null;
            if (stored != null) {
                try {
                    UgoosKryo.Incoming done = await(in, UgoosKryo.SOME_RESPONSE, 5000);
                    String text = rsaText(done, publicKey);
                    if ("SUCCESS_KEY".equals(text)) {
                        authKeyValue = stored;
                        log.log("ugoos pairing: known key accepted");
                    } else {
                        // Ключ устарел/отозван: забываем его и идём по коду — сервер уже
                        // показал новый код на ТВ и ждёт "auth <код>".
                        log.log("ugoos pairing: stored key rejected (" + text + "), fallback to code");
                        identity.forgetAuthKey(authKeyId(serverSerial));
                    }
                } catch (Exception e) {
                    // Даже таймаут/битый ответ на старый ключ: больше им не пользуемся.
                    identity.forgetAuthKey(authKeyId(serverSerial));
                    throw e;
                }
            }
            if (authKeyValue == null) {
                // Сервер показал 5-значный код на ТВ и ждёт "auth <код>".
                String pin = code.get();
                if (pin == null) {
                    throw new IllegalStateException("pairing cancelled");
                }
                sendUdp(datagram, UgoosKryo.withText(UgoosKryo.PAIRING_REQUEST,
                        hex(rsaEncrypt(("auth " + pin.trim()).getBytes(StandardCharsets.UTF_8), publicKey))));
                UgoosKryo.Incoming done = await(in, UgoosKryo.SOME_RESPONSE, 5000);
                String text = rsaText(done, publicKey);
                if (text == null || !text.startsWith("SUCCESS ")) {
                    throw new IllegalStateException("pairing rejected: " + text);
                }
                // Ключ тоже приходит ПЕРЕВЁРНУТЫМ.
                authKeyValue = new StringBuilder(text.substring(8)).reverse().toString();
                log.log("ugoos pairing: success, key stored");
            }
            identity.rememberAuthKey(authKeyId(serverSerial), authKeyValue);
            authKey = authKeyValue;
            serial = serverSerial;
        } finally {
            pairing.set(false);
            heartbeat.interrupt();
            datagram.close();
            socket.close();
        }
    }

    /** Расшифровка подписи сервера публичным ключом и разбор текста. */
    private static String rsaText(UgoosKryo.Incoming response, PublicKey publicKey) throws Exception {
        if (response.value != 2 || response.text == null) {
            throw new IllegalStateException("unexpected pairing response: " + response);
        }
        return new String(rsaDecrypt(hex(response.text), publicKey), StandardCharsets.UTF_8);
    }

    /**
     * ВАЖНО (проверено живым .22): протокол использует RAW RSA без паддинга
     * (на вендорской прошивке Cipher "RSA" ведёт себя как NoPadding). Вход слева
     * добиваем нулями до длины модуля — сервер расшифровывает и получает сообщение.
     */
    private static byte[] rsaEncrypt(byte[] data, PublicKey publicKey) throws Exception {
        int size = (((java.security.interfaces.RSAPublicKey) publicKey).getModulus().bitLength() + 7) / 8;
        if (data.length > size) {
            throw new IllegalStateException("RSA payload too big");
        }
        byte[] block = new byte[size];
        System.arraycopy(data, 0, block, size - data.length, data.length);
        Cipher cipher = Cipher.getInstance("RSA/ECB/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, publicKey);
        return cipher.doFinal(block);
    }

    /** Проверка «подписи» сервера: raw-дешифровка публичным ключом, ведущие нули срезаем. */
    private static byte[] rsaDecrypt(byte[] data, PublicKey publicKey) throws Exception {
        Cipher cipher = Cipher.getInstance("RSA/ECB/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, publicKey);
        byte[] out = cipher.doFinal(data);
        int i = 0;
        while (i < out.length - 1 && out[i] == 0) {
            i++;
        }
        return java.util.Arrays.copyOfRange(out, i, out.length);
    }

    // ------------------------------------------------------------------ команды

    /** Имя команды kd/ku для клавиши или kc-клик (только на DOWN). */
    private static final class Command {
        final String name;
        final boolean clickOnly;

        Command(String name, boolean clickOnly) {
            this.name = name;
            this.clickOnly = clickOnly;
        }
    }

    private static Command commandFor(int keyCode) {
        switch (keyCode) {
            case KEY_DPAD_UP: return new Command("up", false);
            case KEY_DPAD_DOWN: return new Command("down", false);
            case KEY_DPAD_LEFT: return new Command("left", false);
            case KEY_DPAD_RIGHT: return new Command("right", false);
            case KEY_DPAD_CENTER: return new Command("center", false);
            case KEY_ENTER: return new Command("enter", false);
            case KEY_BACK: return new Command("back", false);
            case KEY_HOME: return new Command("home", false);
            case KEY_MENU: return new Command("menu", false);
            // Mute в именах сервера нет — Linux KEY_MUTE = 113, raw-код сервер принимает.
            case KEY_MUTE: return new Command("113", false);
            case KEY_DEL: return new Command("backspace", false);
            case KEY_PLAY_PAUSE:
            case KEY_MEDIA_PLAY:
            case KEY_MEDIA_PAUSE: return new Command("playpause", true);
            case KEY_REWIND: return new Command("rewind", true);
            case KEY_FAST_FORWARD: return new Command("fastforward", true);
            case KEY_VOLUME_UP: return new Command("volume_up", true);
            case KEY_VOLUME_DOWN: return new Command("volume_down", true);
            default: return null;
        }
    }

    @Override
    protected void sendKey(int action, int keyCode) {
        Command command = commandFor(keyCode);
        if (command == null) {
            log.log("ugoos: key " + keyCode + " not mapped");
            return;
        }
        if (command.clickOnly) {
            if (action == ACTION_DOWN) {
                sendCommand("kc " + command.name);
            }
            return;
        }
        if (action == ACTION_DOWN) {
            sendCommand("kd " + command.name);
        } else if (action == ACTION_UP) {
            sendCommand("ku " + command.name);
        }
    }

    /** Трекпад: относительные движения "m dx dy", тап — "mc left". */
    @Override
    protected void sendMotion(int action, int[] pointerIds, Touch... touches) {
        if (touches.length == 0 || touches[touches.length - 1].xs.length == 0) {
            return;
        }
        float x = touches[touches.length - 1].xs[0];
        float y = touches[touches.length - 1].ys[0];
        if (action == ACTION_DOWN) {
            lastX = x;
            lastY = y;
            downX = x;
            downY = y;
            movedPx = 0;
        } else if (action == ACTION_MOVE) {
            float dx = x - lastX;
            float dy = y - lastY;
            lastX = x;
            lastY = y;
            movedPx += Math.abs(dx) + Math.abs(dy);
            int stepX = Math.round(dx);
            int stepY = Math.round(dy);
            if (stepX != 0 || stepY != 0) {
                sendCommand("m " + stepX + " " + stepY);
            }
        } else if (action == ACTION_UP) {
            if (movedPx < 24) { // тап без заметного сдвига
                sendCommand("mc left");
            }
        }
    }

    /** Единицы мыши на экран: протокол Ugoos принимает относительные дельты. */
    private static final float MOUSE_UNITS_PER_SCREEN = 1000f;

    @Override
    public boolean supportsMouse() {
        return true;
    }

    @Override
    protected void sendMouseMove(float dx, float dy) {
        String command = mouseMoveCommand(dx, dy);
        if (command != null) {
            sendCommand(command);
        }
    }

    @Override
    protected void sendMouseClick() {
        sendCommand(mouseClickCommand());
    }

    @Override
    protected void sendMouseWheel(int steps) {
        if (steps != 0) {
            sendCommand(mouseWheelCommand(steps));
        }
    }

    /** Чистые форматеры команд мыши — их проверяют JVM-тесты. */
    static String mouseMoveCommand(float dx, float dy) {
        int stepX = Math.round(dx * MOUSE_UNITS_PER_SCREEN);
        int stepY = Math.round(dy * MOUSE_UNITS_PER_SCREEN);
        return stepX == 0 && stepY == 0 ? null : "m " + stepX + " " + stepY;
    }

    static String mouseClickCommand() {
        return "mc left";
    }

    static String mouseWheelCommand(int steps) {
        return "w " + steps;
    }

    @Override
    protected void sendCommitText(String text, int newCursorPosition) {
        sendCommand("text " + text);
    }

    @Override
    protected void sendSetComposingText(String text, int newCursorPosition) {
        log.log("ugoos: composing text not supported");
    }

    @Override
    protected void sendEditorAction(int action) {
        sendCommand("kc enter");
    }

    @Override
    protected void sendDeleteSurroundingText(int beforeLength, int afterLength) {
        for (int i = 0; i < beforeLength; i++) {
            sendCommand("kd backspace");
            sendCommand("ku backspace");
        }
    }

    @Override
    protected void sendFinishComposingText() {
    }

    /** У протокола Ugoos нет голосового канала. */
    @Override
    public boolean supportsVoice() {
        return false;
    }

    /**
     * Трекпада (жестов) у Ugoos нет: сервер понимает мышь ({@code m dx dy} + {@code mc}
     * клики) — это курсор, другое поведение. Трекпад на телефоне сам превращает жест
     * в клавишу; мышиный путь остаётся в sendMotion для будущего «режима мыши».
     */
    @Override
    public boolean supportsTouchpad() {
        return false;
    }

    @Override
    protected void requestVoice() {
        log.log("ugoos: voice not implemented");
        voiceClosed();
    }

    @Override
    protected void sendVoiceOnLink(byte[] pcm) {
    }

    @Override
    protected void endVoice() {
    }

    @Override
    protected void linkActive(boolean active) {
    }

    // ------------------------------------------------------------------ шифрование команд

    private void sendCommand(String command) {
        String key = authKey;
        DatagramSocket datagram = udp;
        if (key == null || datagram == null) {
            log.log("ugoos: drop command without key/socket: " + command);
            return;
        }
        try {
            sendUdp(UgoosKryo.withText(UgoosKryo.SOME_REQUEST, encrypt(command)));
            log.log("ugoos TX " + command);
        } catch (Exception e) {
            log.log("ugoos: send failed: " + e);
        }
    }

    /** AES-128-CTR, ключ = IV = 16 символов authKey; каждая команда шифруется заново. */
    String encrypt(String text) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/CTR/NoPadding");
        byte[] key = authKey.getBytes(StandardCharsets.UTF_8);
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"),
                new IvParameterSpec(key));
        return hex(cipher.doFinal(text.getBytes(StandardCharsets.UTF_8)));
    }

    String decrypt(String hexText) {
        try {
            Cipher cipher = Cipher.getInstance("AES/CTR/NoPadding");
            byte[] key = authKey.getBytes(StandardCharsets.UTF_8);
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new IvParameterSpec(key));
            return new String(cipher.doFinal(hex(hexText)), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ утилиты

    private void sendUdp(byte[] payload) throws Exception {
        DatagramSocket datagram = udp;
        if (datagram == null) {
            throw new IllegalStateException("udp closed");
        }
        sendUdp(datagram, payload);
    }

    private static void sendUdp(DatagramSocket datagram, byte[] payload) throws Exception {
        datagram.send(new DatagramPacket(payload, payload.length));
    }

    private static byte[] readFrame(DataInputStream in) throws Exception {
        int length = in.readInt();
        if (length <= 0 || length > 65536) {
            throw new IllegalStateException("bad frame length: " + length);
        }
        byte[] payload = new byte[length];
        in.readFully(payload);
        return payload;
    }

    /** Дождаться входящего сообщения нужного класса (остальное пропуская). */
    private static UgoosKryo.Incoming await(DataInputStream in, int classId, int timeoutMs)
            throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            byte[] payload = readFrame(in);
            UgoosKryo.Incoming message = UgoosKryo.read(payload);
            if (message.classId == classId) {
                return message;
            }
        }
        throw new IllegalStateException("timeout waiting for class " + classId);
    }

    private static int udpPort() {
        int override = udpPortForTest;
        return override > 0 ? override : UDP_PORT;
    }

    private static String authKeyId(String serial) {
        // Ключ живёт по serial сервера (IP может меняться); до identity — пустой serial.
        return "ugoos:" + serial;
    }

    private static String parseSerial(String identityText) {
        if (identityText == null) {
            return "";
        }
        String[] lines = identityText.split("\n");
        return lines.length >= 4 ? lines[3].trim() : "";
    }

    private static String preview(String text) {
        if (text == null) {
            return "";
        }
        return text.length() <= 40 ? text : text.substring(0, 40) + "…";
    }

    static String hex(byte[] data) {
        StringBuilder sb = new StringBuilder(data.length * 2);
        for (byte b : data) {
            sb.append(String.format(Locale.US, "%02x", b & 0xFF));
        }
        return sb.toString();
    }

    static byte[] hex(String text) {
        int length = text.length() / 2;
        byte[] out = new byte[length];
        for (int i = 0; i < length; i++) {
            out[i] = (byte) Integer.parseInt(text.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }
}
