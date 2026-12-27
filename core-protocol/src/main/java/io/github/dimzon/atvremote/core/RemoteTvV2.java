/*
 * ATV Remote — собственный пульт для ТВ-боксов Android TV.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.net.InetAddress;
import java.security.cert.X509Certificate;
import javax.net.ssl.SSLSocket;

/**
 * Второй протокол Android TV Remote (protobuf). Формат восстановлен из декомпила официального
 * TV Remote Service 7.00 (analysis/v2/official_service_v7, вне git) и проверен живым боксом
 * 192.168.1.21: сопряжение (SecretAck), рукопожатие configure→ready→set_active, KEY_INJECT.
 * Подробности кадра и полей — docs/protocol-v2.md.
 *
 * <p>Оба порта — TLS; кадр = varint-длина + protobuf-сообщение. Направления РАЗНЫЕ:
 * клиент шлёт bzm (configure 1, set_active 2, ping 8, pong 9, key 10), ТВ отвечает cam
 * (configure 1, ready 2, error 3, ping 8, pong 9, app-уведомления 20/50).
 */
public final class RemoteTvV2 extends RemoteTV {
    // Сообщения клиента → ТВ (bzm): configure 1, set_active 2, ping 8, pong 9, key 10.
    private static final int C_CONFIGURE = 1;
    private static final int C_SET_ACTIVE = 2;
    private static final int C_PING = 8;
    private static final int C_PONG = 9;
    private static final int C_KEY = 10;
    private static final int C_IME_BATCH = 21;
    private static final int C_VOICE_BEGIN = 30;
    private static final int C_VOICE_PAYLOAD = 31;
    private static final int C_VOICE_END = 32;
    // Сообщения ТВ → клиенту (cam): configure 1, ready 2, error 3, ping 8, pong 9,
    // IME 20/21/22, voice_end 32.
    private static final int S_CONFIGURE = 1;
    private static final int S_READY = 2;
    private static final int S_ERROR = 3;
    private static final int S_PING = 8;
    private static final int S_IME_KEY_INJECT = 20;
    private static final int S_IME_BATCH = 21;
    private static final int S_IME_SHOW = 22;
    private static final int S_VOICE_BEGIN = 30;
    private static final int S_VOICE_END = 32;

    // Биты возможностей (bzn): PING_CONTROL=1, KEYBOARD=2, IME=4, VOICE=8, POWER=32, VOLUME=64…
    private static final int CAP_PING = 1;
    private static final int CAP_KEYBOARD = 2;
    private static final int CAP_IME = 4;
    private static final int CAP_VOICE = 8;
    private static final int CAP_PTT_ASSISTANT = 16;
    private static final int CAP_VOLUME = 64;

    // direction из key-сообщения (по наблюдению за zank.remote):
    private static final int DIRECTION_START_LONG = 1;
    private static final int DIRECTION_END_LONG = 2;

    private volatile boolean setSent;

    // IME: счётчики и последнее известное значение поля приходят от ТВ (RemoteMessage 20/21/22).
    private int imeCounter;
    private int fieldCounter;
    private String imeValue = "";
    private String imePackage = "";
    private boolean imeKnown;
    // Voice: один сеанс за раз; payload — сырые PCM-сэмплы в поле 31.
    // Отрицательные id — наши запросы (ассистент поднимает сервис), положительный
    // приходит от сервиса, когда ассистент реально открыл микрофон.
    private int clientVoiceSession;
    private int voiceSession;
    private boolean voiceActive;
    private int tvCapabilities = -1;

    private final String host;
    private final int port;
    private final String deviceKey;
    private final String clientName;
    private final IdentityStore identity;
    private final ProtocolLog log;

    private volatile SSLSocket socket;
    private volatile DataOutputStream out;
    private volatile boolean running;

    public RemoteTvV2(String host, int port, String clientName, IdentityStore identity,
                      ProtocolLog log, Listener listener) {
        // Холодный старт ассистента на ТВ иногда занимает больше 5 с: ждём его
        // положительный VoiceBegin, иначе обрываем сессию раньше, чем он попросит микрофон.
        super(log, listener, 10000);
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
        } catch (Exception e) {
            linkLost(e.getMessage());
            return;
        }
        final SSLSocket[] me = new SSLSocket[1];
        try {
            // В v2 сервер не требует проверенного сертификата ТВ на этом этапе
            // (observed: trust-all у клиента), инициатива доверия — в сопряжении.
            SSLSocket created = LegacyTls.connect(address, port, identity, true,
                    deviceKey, 15000, log);
            created.setSoTimeout(0);
            socket = created;
            me[0] = created;
            out = new DataOutputStream(created.getOutputStream());
            running = true;
            setSent = false;
            Thread reader = new Thread(() -> readLoop(created, me), "atv-remote-v2");
            reader.setDaemon(true);
            reader.start();
            // Шаг 1: configure = {1: маска возможностей, 2: информация о клиенте}.
            // set_active шлём только после «ready» ТВ (cam поле 2).
            send(C_CONFIGURE, configureMessage().toByteArray());
        } catch (javax.net.ssl.SSLException e) {
            // ТВ не знает наш сертификат (CERTIFICATE_UNKNOWN): это не обрыв, а требование
            // сопряжения — как onSslHandshakeFailed → PairingClient в оригинале.
            closeLink();
            pairingNeeded();
        } catch (Exception e) {
            linkLost(e.getMessage());
        }
    }

    private void readLoop(SSLSocket created, SSLSocket[] me) {
        try {
            DataInputStream in = new DataInputStream(created.getInputStream());
            while (running) {
                int length = readLength(in);
                byte[] payload = new byte[length];
                in.readFully(payload);
                StringBuilder hex = new StringBuilder();
                for (byte b : payload) {
                    if (hex.length() >= 400) {
                        hex.append("…");
                        break;
                    }
                    hex.append(String.format("%02x", b & 0xFF));
                }
                log.log("RX v2 " + length + "B: " + hex);
                whenCurrent(me, () -> handle(new Proto.Reader(payload)));
            }
        } catch (EOFException e) {
            whenCurrent(me, () -> linkLost("connection lost"));
        } catch (Exception e) {
            if (isCertificateRejection(e)) {
                // TLS 1.3: ТВ отклоняет незнакомый клиентский сертификат уже после handshake —
                // алертом certificate_unknown на первом чтении. Это требование сопряжения.
                whenCurrent(me, this::pairingNeeded);
            } else {
                whenCurrent(me, () -> linkLost(e.getMessage()));
            }
        }
    }

    /**
     * ТВ не знает наш клиентский сертификат (TLS-алерт certificate_unknown). В TLS 1.2 это
     * исключение приходит из handshake, в TLS 1.3 — позже, при первом чтении/записи.
     * Android/BoringSSL пишет «SSLV3_ALERT_CERTIFICATE_UNKNOWN», JSSE — «certificate_unknown».
     */
    static boolean isCertificateRejection(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            String message = t.getMessage();
            if (message == null) {
                continue;
            }
            String lower = message.toLowerCase(java.util.Locale.ROOT);
            if (lower.contains("certificate_unknown")
                    || lower.contains("certificate unknown")
                    || lower.contains("certificateunknown")
                    || lower.contains("bad_certificate")
                    || lower.contains("bad certificate")
                    || lower.contains("unknown_ca")
                    || lower.contains("unknown ca")) {
                return true;
            }
        }
        return false;
    }

    /** Оба порта (6466/6467) используют protobuf-delimited кадр: длина — varint. */
    private static int readLength(DataInputStream in) throws Exception {
        int result = 0;
        int shift = 0;
        while (true) {
            int b = in.readUnsignedByte();
            result |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                return result;
            }
            shift += 7;
        }
    }

    /** configure клиента: маска возможностей + bzi (модель/ОС/приложение). */
    static int capabilityMask() {
        return CAP_PING | CAP_KEYBOARD | CAP_IME | CAP_VOICE | CAP_PTT_ASSISTANT | CAP_VOLUME;
    }

    private Proto.Writer configureMessage() {
        int mask = capabilityMask();
        log.log("v2: requested features=" + mask);
        return new Proto.Writer().message(C_CONFIGURE, new Proto.Writer()
                .varint(1, mask)
                .message(2, new Proto.Writer()
                        .text(1, "desktop")
                        .text(2, "atvremote")
                        .varint(3, 2)                       // OS_ANDROID
                        .text(4, System.getProperty("os.version", ""))
                        .text(5, clientName)
                        .text(6, "1.0")));
    }

    void handle(Proto.Reader message) {
        while (message.hasNext()) {
            int field = message.nextField();
            if (field == S_READY) {
                // ТВ разобрал configure и поднял все фичи (cal — пустое сообщение).
                message.readMessage(); // съесть length-delimited значение (пустое)
                if (setSent) {
                    continue;
                }
                setSent = true;
                int mask = capabilityMask();
                send(C_SET_ACTIVE, new Proto.Writer()
                        .message(C_SET_ACTIVE, new Proto.Writer().varint(1, mask)).toByteArray());
                ready();
            } else if (field == S_PING) {
                Proto.Reader ping = message.readMessage();
                long value = 25;
                if (ping.hasNext()) {
                    ping.nextField();
                    if (ping.hasNext()) {
                        value = ping.readVarint();
                    }
                }
                send(C_PONG, new Proto.Writer().message(C_PONG,
                        new Proto.Writer().varint(1, value)).toByteArray());
            } else if (field == S_CONFIGURE) {
                Proto.Reader cak = message.readMessage();
                tvCapabilities = (int) readFirstVarint(cak);
                log.log("v2: TV capabilities=" + tvCapabilities);
            } else if (field == S_IME_BATCH) {
                handleImeBatch(message.readMessage());
            } else if (field == S_IME_KEY_INJECT) {
                handleImeKeyInject(message.readMessage());
            } else if (field == S_IME_SHOW) {
                handleImeShow(message.readMessage());
            } else if (field == S_VOICE_BEGIN) {
                handleTvVoiceBegin(message.readMessage());
            } else if (field == S_VOICE_END) {
                message.skipValue();
                if (voiceActive) {
                    voiceActive = false;
                    voiceClosed();
                }
            } else if (field == S_ERROR) {
                // caj = {c: код (перечисление с нуля), d: исходное сообщение}.
                Proto.Reader caj = message.readMessage();
                int code = -1;
                while (caj.hasNext()) {
                    int f = caj.nextField();
                    if (f == 1) {
                        code = (int) caj.readVarint() + 1;
                    } else {
                        caj.skipValue();
                    }
                }
                log.log("v2 error #" + code + " (" + errorName(code) + ")");
            } else if (field == C_PONG || field == C_KEY) {
                message.skipValue();
            } else {
                // Неизвестные поля пропускаем по wire type — не рвём разбор остальных полей.
                log.log("v2: field " + field + " (wire " + message.wireType() + ") skipped");
                message.skipValue();
            }
        }
    }

    /**
     * ТВ (точнее, аудио-провайдер сервиса) сам открыл сессию и прислал положительный
     * session id: так сервис сообщает, что ассистент запросил микрофон. Подтверждаем
     * тот же id обычным VoiceBegin — после этого payload'ы сервис принимает только
     * с этим id — и разрешаем UI отправлять звук.
     */
    private void handleTvVoiceBegin(Proto.Reader begin) {
        int session = -1;
        String app = "";
        while (begin.hasNext()) {
            int field = begin.nextField();
            if (field == 1) {
                session = (int) begin.readVarint();
            } else if (field == 2) {
                app = begin.readText();
            } else {
                begin.skipValue();
            }
        }
        if (session <= 0) {
            log.log("v2: TV voice begin with invalid session " + session);
            return;
        }
        voiceSession = session;
        voiceActive = true;
        // ACK: эхо положительного VoiceBegin, как автоматический ответ в рабочем клиенте.
        send(C_VOICE_BEGIN, encodeVoiceBegin(session));
        log.log("v2: TV voice session " + session
                + (app.isEmpty() ? "" : " (" + app + ")") + ", ack sent");
        voiceOpened();
    }

    /** ТВ переслал свои счётчики IME: ими должны отвечать наши batch-edit. */
    private void handleImeBatch(Proto.Reader batch) {
        while (batch.hasNext()) {
            int field = batch.nextField();
            if (field == 1) {
                imeCounter = (int) batch.readVarint();
                imeKnown = true;
            } else if (field == 2) {
                fieldCounter = Math.max(fieldCounter, (int) batch.readVarint());
                imeKnown = true;
            } else {
                batch.skipValue();
            }
        }
    }

    /** app_info + text_field_status: обновляем пакет/счётчики, клавиатуру не открываем. */
    private void handleImeKeyInject(Proto.Reader message) {
        while (message.hasNext()) {
            int field = message.nextField();
            if (field == 1) {
                parseAppInfo(message.readMessage());
            } else if (field == 2) {
                // 20 тоже несёт статус активного поля: для пульта это повод показать клавиатуру.
                parseTextFieldStatus(message.readMessage(), true);
            } else {
                message.skipValue();
            }
        }
    }

    /** ТВ просит показать IME: отдаём поля статуса в UI и открываем клавиатуру. */
    private void handleImeShow(Proto.Reader message) {
        while (message.hasNext()) {
            int field = message.nextField();
            if (field == 2) {
                parseTextFieldStatus(message.readMessage(), true);
            } else {
                message.skipValue();
            }
        }
    }

    private void parseAppInfo(Proto.Reader app) {
        while (app.hasNext()) {
            int field = app.nextField();
            if (field == 12) {
                imePackage = app.readText();
            } else {
                app.skipValue();
            }
        }
    }

    private void parseTextFieldStatus(Proto.Reader status, boolean show) {
        int counter = -1;
        int start = -1;
        int end = -1;
        String value = null;
        String label = null;
        while (status.hasNext()) {
            int field = status.nextField();
            if (field == 1) {
                counter = (int) status.readVarint();
            } else if (field == 2) {
                value = status.readText();
            } else if (field == 3) {
                start = (int) status.readVarint();
            } else if (field == 4) {
                end = (int) status.readVarint();
            } else if (field == 6) {
                label = status.readText();
            } else {
                status.skipValue();
            }
        }
        if (counter >= 0) {
            fieldCounter = Math.max(fieldCounter, counter);
            imeKnown = true;
        }
        if (value != null) {
            imeValue = value;
        }
        if (show) {
            int selStart = start < 0 ? 0 : start;
            int selEnd = end < 0 ? selStart : end;
            imeShown(new ImeInfo(0, 0, 0, selStart, selEnd, 0, 0, false,
                    null, label, null, label, imePackage, null));
        }
    }

    // ---------------------------------------------------------------- wire-энкодеры (тесты)

    /** RemoteMessage{21: RemoteImeBatchEdit{1:imeCounter,2:fieldCounter,3:RemoteEditInfo}}. */
    static byte[] encodeImeBatch(int imeCounter, int fieldCounter, int start, int end, String value) {
        Proto.Writer obj = new Proto.Writer().varint(1, start).varint(2, end).text(3, value);
        Proto.Writer edit = new Proto.Writer().varint(1, 1).bytes(2, obj.toByteArray());
        Proto.Writer batch = new Proto.Writer().varint(1, imeCounter).varint(2, fieldCounter)
                .bytes(3, edit.toByteArray());
        return new Proto.Writer().bytes(C_IME_BATCH, batch.toByteArray()).toByteArray();
    }

    /**
     * RemoteMessage{30: RemoteVoiceBegin{1:session, 10:8000, 11:16, 12:2}}.
     * Отрицательный session — запрос клиента поднять ассистента; положительный —
     * ACK/эхо сессии, которую сервис открыл для ассистента. Поля 10/11/12 —
     * частота, битность и число каналов (на X3 v7: 8000/16/2).
     */
    static byte[] encodeVoiceBegin(int session) {
        Proto.Writer begin = new Proto.Writer().varint(1, session)
                .varint(10, 8000).varint(11, 16).varint(12, 2);
        return new Proto.Writer().bytes(C_VOICE_BEGIN, begin.toByteArray()).toByteArray();
    }

    /** RemoteMessage{31: raw PCM bytes} — без вложенного сообщения и session id. */
    static byte[] encodeVoicePayload(byte[] pcm) {
        return new Proto.Writer().bytes(C_VOICE_PAYLOAD, pcm).toByteArray();
    }

    /** RemoteMessage{32: RemoteVoiceEnd{1:session}}. */
    static byte[] encodeVoiceEnd(int session) {
        Proto.Writer end = new Proto.Writer().varint(1, session);
        return new Proto.Writer().bytes(C_VOICE_END, end.toByteArray()).toByteArray();
    }

    /** Состояние голосового сеанса — для JVM-тестов входящего voice_end. */
    boolean voiceActiveForTest() {
        return voiceActive;
    }

    private static long readFirstVarint(Proto.Reader in) {
        while (in.hasNext()) {
            int field = in.nextField();
            if (field == 1) {
                return in.readVarint();
            }
            in.skipValue();
        }
        return -1;
    }

    private static String errorName(int code) {
        switch (code) {
            case 2: return "ALREADY_CONFIGURED";
            case 3: return "NOT_READY";
            case 4: return "FEATURE_NOT_AVAILABLE";
            case 5: return "FEATURE_NOT_REQUESTED";
            case 6: return "UNKNOWN_CLIENT_MESSAGE";
            case 7: return "GENERIC_FAILURE";
            case 8: return "INVALID_ARGUMENT";
            default: return code < 0 ? "UNSPECIFIED" : "?" + code;
        }
    }

    private void whenCurrent(SSLSocket[] me, Runnable event) {
        onThread(() -> {
            if (me[0] == socket) {
                event.run();
            }
        });
    }

    private void send(int field, byte[] payload) {
        DataOutputStream stream = out;
        SSLSocket current = socket;
        if (stream == null || current == null) {
            return;
        }
        synchronized (stream) {
            try {
                // Кадр = varint-длина + payload (protobuf delimited).
                long rest = payload.length;
                while ((rest & ~0x7FL) != 0) {
                    stream.write((int) ((rest & 0x7F) | 0x80));
                    rest >>>= 7;
                }
                stream.write((int) rest);
                stream.write(payload);
                stream.flush();
                log.log("TX v2 field=" + field + " bytes=" + payload.length);
            } catch (Exception e) {
                log.log("v2 send failed: " + e);
                // Ошибка записи тоже может нести алерт certificate_unknown (TLS 1.3):
                // переводим канал в то же событие, что и обрыв, а не молча закрываем сокет.
                if (isCertificateRejection(e)) {
                    onThread(() -> {
                        if (socket == current) {
                            pairingNeeded();
                        }
                    });
                } else {
                    onThread(() -> {
                        if (socket == current) {
                            linkLost(e.getMessage());
                        }
                    });
                }
            }
        }
    }

    @Override
    protected void closeLink() {
        running = false;
        SSLSocket old = socket;
        socket = null;
        out = null;
        imeCounter = 0;
        fieldCounter = 0;
        imeValue = "";
        imeKnown = false;
        voiceActive = false;
        tvCapabilities = -1;
        if (old != null) {
            try {
                old.close();
            } catch (Exception ignored) {
            }
        }
    }

    /**
     * Код на экране ТВ — 6 hex-символов [alpha[0]][nonce[0]][nonce[1]]:
     * nonce — hex-декод последних 4 символов (буквы A–F легитимны, «не цифры» вырезать нельзя).
     */
    static byte[] nonceFromCode(String code) {
        String hex = code.replaceAll("[^0-9A-Fa-f]", "");
        if (hex.length() < 4) {
            throw new IllegalStateException("pairing code too short: " + code);
        }
        String tail = hex.substring(hex.length() - 4);
        byte[] nonce = new byte[2];
        nonce[0] = (byte) Integer.parseInt(tail.substring(0, 2), 16);
        nonce[1] = (byte) Integer.parseInt(tail.substring(2, 4), 16);
        return nonce;
    }

    /** alpha = SHA256(client mod|exp|server mod|exp|nonce). */
    private static byte[] deriveAlpha(X509Certificate clientCert, X509Certificate serverCert, String pin)
            throws Exception {
        java.security.interfaces.RSAPublicKey client =
                (java.security.interfaces.RSAPublicKey) clientCert.getPublicKey();
        java.security.interfaces.RSAPublicKey server =
                (java.security.interfaces.RSAPublicKey) serverCert.getPublicKey();
        byte[] nonce = nonceFromCode(pin);
        java.security.MessageDigest sha = java.security.MessageDigest.getInstance("SHA-256");
        sha.update(minimal(client.getModulus().toByteArray()));
        sha.update(minimal(client.getPublicExponent().toByteArray()));
        sha.update(minimal(server.getModulus().toByteArray()));
        sha.update(minimal(server.getPublicExponent().toByteArray()));
        sha.update(nonce);
        return sha.digest();
    }

    private static byte[] minimal(byte[] value) {
        int i = 0;
        while (i < value.length - 1 && value[i] == 0) {
            i++;
        }
        return java.util.Arrays.copyOfRange(value, i, value.length);
    }

    @Override
    protected void runPairing(PinSupplier code) throws Exception {
        InetAddress address = InetAddress.getByName(host);
        SSLSocket pairingSocket = LegacyTls.connect(address, port + 1, identity, true,
                deviceKey + "-pair", 15000, log);
        pairingSocket.setSoTimeout(5000);
        try {
            DataOutputStream pairOut = new DataOutputStream(pairingSocket.getOutputStream());
            DataInputStream pairIn = new DataInputStream(pairingSocket.getInputStream());
            // Все сообщения сопряжения несут version=2 и status=OK(200) в поле 2.
            Proto.Writer request = pairPrefix()
                    .message(10, new Proto.Writer()
                            .text(1, clientName).text(2, clientName));
            sendPair(pairOut, pairIn, request.toByteArray(), log);

            // option: encoding {type=HEXADECIMAL(3), symbol_length=6}, role=INPUT(1)
            Proto.Writer option = pairPrefix().message(20, new Proto.Writer()
                    .message(1, new Proto.Writer().varint(1, 3).varint(2, 6))
                    .varint(3, 1));
            sendPair(pairOut, pairIn, option.toByteArray(), log);

            Proto.Writer configuration = pairPrefix().message(30, new Proto.Writer()
                    .message(1, new Proto.Writer().varint(1, 3).varint(2, 6))
                    .varint(2, 1));
            sendPair(pairOut, pairIn, configuration.toByteArray(), log);

            String pin = code.get();
            if (pin == null) {
                throw new IllegalStateException("pairing cancelled");
            }
            X509Certificate[] chain = (X509Certificate[]) pairingSocket.getSession().getPeerCertificates();
            if (chain == null || chain.length == 0) {
                throw new IllegalStateException("TV certificate not received");
            }
            byte[] alpha = deriveAlpha(identity.certificate(), chain[0], pin);
            StringBuilder ah = new StringBuilder();
            for (int i = 0; i < Math.min(8, alpha.length); i++) {
                ah.append(String.format("%02x", alpha[i] & 0xFF));
            }
            log.log("v2 alpha(" + pin + "): " + ah + "... len=" + alpha.length);
            // Самопроверка: ТВ показывает hex(alpha[0]) как первые два символа кода.
            try {
                int expected = Integer.parseInt(pin.trim().substring(0, 2), 16);
                if ((alpha[0] & 0xFF) != expected) {
                    log.log("v2 WARNING: alpha[0]=" + String.format("%02x", alpha[0] & 0xFF)
                            + " != code prefix " + pin.trim().substring(0, 2));
                }
            } catch (Exception ignored) {
                // некрасивый PIN — проверка неприменима
            }
            // secret — вложенное сообщение с raw 32 байтами alpha (не hex, не gamma).
            Proto.Writer secret = pairPrefix().message(40, new Proto.Writer().bytes(1, alpha));
            byte[] response = sendPair(pairOut, pairIn, secret.toByteArray(), log);
            if (!pairStatusOk(response)) {
                throw new IllegalStateException("TV rejected the pairing secret");
            }
            identity.rememberServer(deviceKey, chain[0]);
            log.log("v2: pairing OK, TV certificate trusted");
        } finally {
            pairingSocket.close();
        }
    }

    private static Proto.Writer pairPrefix() {
        return new Proto.Writer().varint(1, 2).varint(2, 200);
    }

    /** Ответ ТВ сопряжения читаем по полям: version=2 (поле 1), status=200 (поле 2). */
    private static boolean pairStatusOk(byte[] response) {
        if (response == null) {
            return false;
        }
        try {
            Proto.Reader in = new Proto.Reader(response);
            while (in.hasNext()) {
                int field = in.nextField();
                if (field == 2) {
                    return in.readVarint() == 200;
                }
                in.skipValue();
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    /** Один кадр сопряжения: varint-длина + payload, ответ ТВ читаем и возвращаем. */
    private static byte[] sendPair(DataOutputStream out, DataInputStream in, byte[] payload,
                                   ProtocolLog log) throws Exception {
        long rest = payload.length;
        while ((rest & ~0x7FL) != 0) {
            out.write((int) ((rest & 0x7F) | 0x80));
            rest >>>= 7;
        }
        out.write((int) rest);
        out.write(payload);
        out.flush();
        try {
            int shift = 0;
            int length = 0;
            while (true) {
                int b = in.readUnsignedByte();
                length |= (b & 0x7F) << shift;
                if ((b & 0x80) == 0) {
                    break;
                }
                shift += 7;
            }
            byte[] response = new byte[length];
            in.readFully(response);
            StringBuilder hex = new StringBuilder();
            for (byte b : response) {
                hex.append(String.format("%02x", b & 0xFF));
            }
            log.log("v2 pairing response: " + hex);
            return response;
        } catch (java.net.SocketTimeoutException e) {
            return null; // ТВ отвечает не на каждый шаг
        }
    }

    @Override
    protected void sendKey(int action, int keyCode) {
        int direction;
        if (action == ACTION_DOWN) {
            direction = DIRECTION_START_LONG;
        } else if (action == ACTION_UP) {
            direction = DIRECTION_END_LONG;
        } else {
            return; // ACTION_MOVE в v2 не определён
        }
        send(C_KEY, new Proto.Writer().message(C_KEY, new Proto.Writer()
                .varint(1, keyCode).varint(2, direction)).toByteArray());
    }

    /** В схеме v2 нет touch/motion-сообщения. */
    @Override
    public boolean supportsTouchpad() {
        return false;
    }

    @Override
    protected void sendMotion(int action, int[] pointerIds, Touch... touches) {
        log.log("v2: motion is not part of the protocol");
    }

    @Override
    protected void sendCommitText(String text, int newCursorPosition) {
        sendImeReplace(text);
    }

    @Override
    protected void sendSetComposingText(String text, int newCursorPosition) {
        sendImeReplace(text);
    }

    /**
     * Наше поле ввода — весь текст целиком, поэтому шлём замену диапазона [0, len) на новый
     * текст: operation 1 по контракту RemoteImeBatchEdit заменяет полуинтервал.
     */
    private void sendImeReplace(String text) {
        String current = imeValue == null ? "" : imeValue;
        if (text.equals(current)) {
            return;
        }
        send(C_IME_BATCH, encodeImeBatch(imeCounter, fieldCounter, 0, current.length(), text));
        imeValue = text;
        log.log("v2: ime replace [" + current.length() + "]->" + text.length()
                + " counters=" + imeCounter + "/" + fieldCounter);
    }

    @Override
    protected void sendEditorAction(int action) {
        sendKey(ACTION_DOWN, 66); // KEYCODE_ENTER
        sendKey(ACTION_UP, 66);
    }

    @Override
    protected void sendDeleteSurroundingText(int beforeLength, int afterLength) {
        for (int i = 0; i < beforeLength; i++) {
            sendKey(ACTION_DOWN, 67); // KEYCODE_DEL
            sendKey(ACTION_UP, 67);
        }
    }

    @Override
    protected void sendFinishComposingText() {
    }

    @Override
    protected void requestVoice() {
        if (tvCapabilities >= 0 && (tvCapabilities & CAP_VOICE) == 0) {
            log.log("v2: TV did not advertise voice");
            voiceClosed();
            return;
        }
        voiceSession = --clientVoiceSession; // отрицательный id = просьба поднять ассистента
        voiceActive = true;
        send(C_VOICE_BEGIN, encodeVoiceBegin(voiceSession));
        // Микрофон откроется, когда сервис пришлёт свой VoiceBegin с положительным id:
        // это значит, что ассистент реально запросил аудио. До этого звук не шлём.
        log.log("v2: voice launch session " + voiceSession + " sent");
    }

    @Override
    protected void sendVoiceOnLink(byte[] pcm) {
        if (!voiceActive) {
            return;
        }
        send(C_VOICE_PAYLOAD, encodeVoicePayload(pcm));
    }

    @Override
    protected void endVoice() {
        if (!voiceActive) {
            return;
        }
        voiceActive = false;
        send(C_VOICE_END, encodeVoiceEnd(voiceSession));
    }

    @Override
    protected void linkActive(boolean active) {
        // Семантика повторного set_active в v7 не выяснена — не шлём, чтобы не рвать сессию.
        log.log("v2: linkActive(" + active + ") ignored");
    }
}
