/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.tuya;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.dimzon.atvremote.core.ProtocolLog;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Локальный клиент Tuya LAN: один экземпляр = один ИК-хаб.
 *
 * <p>Поддерживаются версии 3.5 (6699/AES-GCM, 3-шаговый handshake) и 3.3
 * (55AA/AES-ECB + CRC32, без handshake). Проверка связи идёт через HEART_BEAT,
 * не через DP_QUERY (IR-хабы отклоняют DP_QUERY строкой «json obj data unvalid»).
 */
public final class TuyaLanClient implements AutoCloseable {
    public enum Version {
        V3_3("3.3"),
        V3_5("3.5");

        public final String tag;

        Version(String tag) {
            this.tag = tag;
        }

        public static Version fromTag(String value) {
            if ("3.3".equals(value)) {
                return V3_3;
            }
            if ("3.5".equals(value)) {
                return V3_5;
            }
            return null;
        }
    }

    public interface Listener {
        /** Асинхронный DP-пуш устройства (например, DP 202 при обучении). */
        void onDpsPush(JsonObject dps);

        /** Соединение закрыто (по ошибке или вызовом close()). */
        void onDisconnected();
    }

    public interface LearnerListener {
        /** Вызывается после отправки DP 201 study, до ожидания нажатия на пульт. */
        void onStarted();
    }

    private static final int DEFAULT_PORT = 6668;
    // LQ-W06 closes an idle LAN connection after about 31 seconds.
    private static final long LEARN_HEARTBEAT_NS = TimeUnit.SECONDS.toNanos(10);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final String host;
    private final int port;
    private final String devId;
    private final byte[] localKey;
    private final Version version;
    private final ProtocolLog log;
    private int connectTimeoutMs = 5000;
    private int socketTimeoutMs = 4000;
    private int ackTimeoutMs = 3000;
    private Listener listener;

    private volatile Socket socket;
    private InputStream in;
    private OutputStream out;
    private byte[] sessionKey;
    private int seqno = 1;
    private volatile boolean closed;
    private volatile boolean cancelLearn;
    /** Постоянный reader: ответы на запросы и асинхронные DP-пуши (DP 202). */
    private Thread readerThread;
    private final BlockingQueue<TuyaFrameCodec.Frame> incoming = new LinkedBlockingQueue<>(64);
    private final BlockingQueue<String> learnedCodes = new LinkedBlockingQueue<>(8);

    public TuyaLanClient(String host, int port, String devId, String localKey,
                         Version version, ProtocolLog log) {
        this.host = host;
        this.port = port > 0 ? port : DEFAULT_PORT;
        this.devId = devId == null ? "" : devId;
        this.localKey = localKey == null ? new byte[0]
                : localKey.getBytes(StandardCharsets.US_ASCII);
        this.version = version == null ? Version.V3_5 : version;
        this.log = log == null ? ProtocolLog.NOOP : log;
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public void setTimeouts(int connectTimeoutMs, int socketTimeoutMs, int ackTimeoutMs) {
        this.connectTimeoutMs = connectTimeoutMs;
        this.socketTimeoutMs = socketTimeoutMs;
        this.ackTimeoutMs = ackTimeoutMs;
    }

    public String host() {
        return host;
    }

    public String devId() {
        return devId;
    }

    public Version version() {
        return version;
    }

    public synchronized boolean isConnected() {
        return socket != null && !socket.isClosed() && sessionKey != null;
    }

    /** Открывает соединение и (для 3.5) выполняет обмен nonces/HMAC. */
    public synchronized void connect() throws IOException {
        if (isConnected()) {
            return;
        }
        if (closed) {
            throw new IOException("client closed");
        }
        closeSocketQuietly();
        Socket fresh = new Socket();
        try {
            fresh.connect(new InetSocketAddress(host, port), connectTimeoutMs);
            // Таймаут сокета нужен только на время handshake; постоянный reader
            // затем читает без SO_TIMEOUT, а все ожидания ограничиваются очередями.
            fresh.setSoTimeout(socketTimeoutMs);
            in = fresh.getInputStream();
            out = fresh.getOutputStream();
            socket = fresh;
            seqno = 1;
            if (version == Version.V3_5) {
                handshake35();
            } else {
                sessionKey = localKey.clone();
            }
            fresh.setSoTimeout(0);
            incoming.clear();
            startReader();
            log.log("tuya " + host + ":" + port + " connected v" + version.tag);
        } catch (IOException e) {
            closeSocketQuietly();
            throw e;
        }
    }

    private void handshake35() throws IOException {
        if (localKey.length != 16) {
            throw new IOException("invalid localKey length: " + localKey.length);
        }
        byte[] clientNonce = new byte[16];
        RANDOM.nextBytes(clientNonce);
        writeFrame(TuyaFrameCodec.encodeRaw6699(nextSeq(), 0x03, clientNonce, localKey));
        TuyaFrameCodec.Frame resp = readFrame(localKey, true);
        if (resp.cmd != 0x04 || resp.retcode != 0 || resp.payload.length < 48) {
            throw new IOException("handshake step 2 failed (cmd="
                    + resp.cmd + ", ret=" + resp.retcode + ", len=" + resp.payload.length + ")");
        }
        byte[] remoteNonce = Arrays.copyOfRange(resp.payload, 0, 16);
        byte[] theirHmac = Arrays.copyOfRange(resp.payload, 16, 48);
        byte[] ourHmac = TuyaFrameCodec.hmacSha256(localKey, clientNonce);
        if (!MessageDigest.isEqual(ourHmac, theirHmac)) {
            throw new IOException("handshake HMAC mismatch (check localKey/version)");
        }
        writeFrame(TuyaFrameCodec.encodeRaw6699(nextSeq(), 0x05,
                TuyaFrameCodec.hmacSha256(localKey, remoteNonce), localKey));
        byte[] xor = new byte[16];
        for (int i = 0; i < 16; i++) {
            xor[i] = (byte) (clientNonce[i] ^ remoteNonce[i]);
        }
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(localKey, "AES"),
                    new GCMParameterSpec(128, Arrays.copyOf(clientNonce, 12)));
            sessionKey = Arrays.copyOf(cipher.doFinal(xor), 16);
        } catch (Exception e) {
            throw new IOException("session key derivation failed", e);
        }
    }

    /** Лёгкая проверка доступности и ключа: HEART_BEAT (без ИК-излучения). */
    public synchronized void probe() throws IOException {
        connect();
        heartbeat(socketTimeoutMs);
        log.log("tuya " + host + " probe ok");
    }

    private synchronized void heartbeat(int timeoutMs) throws IOException {
        if (!isConnected()) {
            throw new IOException("connection closed before heartbeat");
        }
        String body = "{\"gwId\":\"" + escape(devId) + "\",\"devId\":\"" + escape(devId) + "\"}";
        byte[] req = version == Version.V3_5
                ? TuyaFrameCodec.encode6699(nextSeq(), 0x09,
                        body.getBytes(StandardCharsets.UTF_8), sessionKey, false)
                : TuyaFrameCodec.encode33(nextSeq(), 0x09,
                        body.getBytes(StandardCharsets.UTF_8), sessionKey, false);
        writeFrame(req);
        TuyaFrameCodec.Frame resp = awaitFrame(timeoutMs);
        if (resp == null || resp.cmd != 0x09 || resp.retcode != 0) {
            closeSocketQuietly();
            throw new IOException("heartbeat rejected: retcode="
                    + (resp == null ? "timeout" : resp.retcode));
        }
    }

    /** Отправка DPS-объекта (например {"201":"..."}) с ожиданием ACK устройства. */
    public synchronized void sendDps(JsonObject dps) throws IOException {
        if (dps == null || dps.size() == 0) {
            throw new IllegalArgumentException("empty dps");
        }
        connect();
        byte[] req;
        int cmd;
        if (version == Version.V3_5) {
            JsonObject payload = new JsonObject();
            payload.addProperty("protocol", 5);
            payload.addProperty("t", System.currentTimeMillis() / 1000L);
            JsonObject data = new JsonObject();
            data.add("dps", dps);
            payload.add("data", data);
            cmd = 0x0D;
            req = TuyaFrameCodec.encode6699(nextSeq(), cmd,
                    payload.toString().getBytes(StandardCharsets.UTF_8), sessionKey, true);
        } else {
            cmd = 0x07;
            req = TuyaFrameCodec.encode33(nextSeq(), cmd,
                    dps.toString().getBytes(StandardCharsets.UTF_8), sessionKey, true);
        }
        writeFrame(req);
        // После записи команды НЕ повторяем её при таймауте: toggle-команда
        // (mute/power) может выполниться дважды, если устройство просто не прислало ACK.
        long deadline = System.currentTimeMillis() + ackTimeoutMs;
        while (true) {
            int remain = (int) (deadline - System.currentTimeMillis());
            if (remain <= 0) {
                closeSocketQuietly();
                throw new IOException("no ACK from device (command may have been delivered)");
            }
            TuyaFrameCodec.Frame resp = awaitFrame(remain);
            if (resp == null) {
                closeSocketQuietly();
                throw new IOException("no ACK from device (command may have been delivered)");
            }
            if (resp.retcode != 0) {
                closeSocketQuietly();
                throw new IOException("device rejected command: retcode=" + resp.retcode);
            }
            if (resp.cmd == cmd) {
                log.log("tuya " + host + " dps ack");
                return;
            }
            // Иные кадры (асинхронные пуши) уже разобраны reader-потоком.
        }
    }

    /** Отправка сырого ИК-паттерна через DP 201 (raw base64, 38 кГц). */
    public void sendIrRaw(int freqHz, int[] patternUs) throws IOException {
        sendDps(TuyaIrCodec.wrapDp201(TuyaIrCodec.rawSendJson(patternUs)));
    }

    /** Отправка кода из облачной базы Tuya (head + compressPulse). */
    public void sendIrHeadKey(String headHex, String compressPulse) throws IOException {
        if (headHex == null || compressPulse == null) {
            throw new IllegalArgumentException("head/key required");
        }
        JsonObject inner = new JsonObject();
        inner.addProperty(TuyaIrCodec.CONTROL, TuyaIrCodec.SEND_IR);
        inner.addProperty(TuyaIrCodec.HEAD, headHex);
        inner.addProperty(TuyaIrCodec.KEY1, "0" + compressPulse);
        inner.addProperty(TuyaIrCodec.TYPE, 0);
        inner.addProperty(TuyaIrCodec.DELAY, 300);
        sendDps(TuyaIrCodec.wrapDp201(inner.toString()));
    }

    /** Запускает обучение ИК (DP 201 study), ждёт DP 202 и выходит из режима (study_exit).
     *  Возвращает base64 сырых длительностей u16 LE; fallback-выход из study не бросает ошибку.
     */
    public String learn(long timeoutMs, LearnerListener learnerListener) throws IOException {
        cancelLearn = false;
        long waitMs = Math.max(1000, timeoutMs);
        // Сброс предыдущего сеанса, как в TinyTuya receive_button().
        try {
            studyExit();
        } catch (IOException ignored) {
        }
        // Отбросить старые отчёты до study, не потеряв push перед его ACK.
        learnedCodes.clear();
        try {
            studyStart();
            final long started = System.nanoTime();
            final long deadline = started + TimeUnit.MILLISECONDS.toNanos(waitMs);
            long nextHeartbeat = started + LEARN_HEARTBEAT_NS;
            if (learnerListener != null) {
                learnerListener.onStarted();
            }
            long retryAfter = started;
            boolean disconnectLogged = false;
            boolean sawRepeat = false;
            boolean rearm = false;
            while (true) {
                if (closed) {
                    throw new IOException("client closed during IR learning");
                }
                if (cancelLearn) {
                    throw new IOException("IR learning cancelled");
                }
                long now = System.nanoTime();
                long remainMs = TimeUnit.NANOSECONDS.toMillis(deadline - now);
                if (remainMs <= 0) {
                    throw new IOException(sawRepeat ? "IR learning timeout (only NEC repeats)"
                            : "IR learning timeout (no DP 202 from hub)");
                }
                String b64;
                try {
                    b64 = learnedCodes.poll(Math.min(remainMs, 100), TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("IR learning interrupted", e);
                }
                if (b64 != null) {
                    int[] pulses;
                    try {
                        pulses = TuyaIrCodec.rawBase64ToPulses(b64);
                    } catch (IllegalArgumentException e) {
                        throw new IOException("invalid IR learning report (DP 202)", e);
                    }
                    if (!TuyaIrCodec.isNecRepeatOnly(pulses)) {
                        log.log("tuya " + host + " learned " + pulses.length + " durations");
                        return b64;
                    }
                    // Allow an already arriving full report to win before restarting study.
                    sawRepeat = true;
                    rearm = true;
                    continue;
                }
                now = System.nanoTime();
                remainMs = TimeUnit.NANOSECONDS.toMillis(deadline - now);
                if (closed || remainMs <= 0) {
                    continue;
                }
                boolean connected = isConnected();
                if (!connected && now - retryAfter >= 0) {
                    if (!disconnectLogged) {
                        log.log("tuya " + host
                                + " disconnected during IR learning, reconnecting");
                        disconnectLogged = true;
                    }
                    try {
                        // Восстанавливаем только канал, без повторной отправки study.
                        connect();
                        nextHeartbeat = System.nanoTime() + LEARN_HEARTBEAT_NS;
                        disconnectLogged = false;
                    } catch (IOException e) {
                        retryAfter = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
                    }
                    continue;
                }
                if (connected && rearm) {
                    log.log("tuya " + host + " NEC repeat only, restarting study");
                    studyExit();
                    if (deadline - System.nanoTime() <= 0) {
                        continue;
                    }
                    studyStart();
                    rearm = false;
                    nextHeartbeat = System.nanoTime() + LEARN_HEARTBEAT_NS;
                } else if (connected && now - nextHeartbeat >= 0) {
                    try {
                        heartbeat((int) Math.min(socketTimeoutMs, remainMs));
                        log.log("tuya " + host + " learning heartbeat ack");
                    } catch (IOException e) {
                        if (Thread.currentThread().isInterrupted()) {
                            throw e;
                        }
                        log.log("tuya " + host + " learning heartbeat failed: " + e.getMessage());
                    }
                    nextHeartbeat = System.nanoTime() + LEARN_HEARTBEAT_NS;
                }
            }
        } finally {
            synchronized (this) {
                if (isConnected()) {
                    try {
                        studyExit();
                    } catch (IOException ignored) {
                        // Хаб может закрыть соединение после обучения — это нормально.
                    }
                }
            }
        }
    }

    /** Прервать ожидание DP 202; соединение остаётся, study_exit отправит finally в learn(). */
    public void cancelLearn() {
        cancelLearn = true;
    }

    public void studyStart() throws IOException {
        sendDps(TuyaIrCodec.wrapDp201(TuyaIrCodec.simpleCommandJson(TuyaIrCodec.STUDY)));
    }

    public void studyExit() throws IOException {
        sendDps(TuyaIrCodec.wrapDp201(TuyaIrCodec.simpleCommandJson(TuyaIrCodec.STUDY_EXIT)));
    }

    private void startReader() {
        final Socket source = socket;
        final InputStream input = in;
        final byte[] key = sessionKey;
        final boolean gcm = version == Version.V3_5;
        readerThread = new Thread(() -> {
            while (!closed && source == socket && !source.isClosed()) {
                try {
                    TuyaFrameCodec.Frame frame = TuyaFrameCodec.decodeFromDevice(
                            TuyaFrameCodec.readRawFrame(input), key, gcm);
                    if (source != socket || source.isClosed()) {
                        return;
                    }
                    if (frame.payload.length != 0) {
                        log.log("tuya " + host + " rx cmd=0x" + Integer.toHexString(frame.cmd)
                                + " ret=" + frame.retcode + " bytes=" + frame.payload.length);
                        dispatchPush(frame.payload);
                    }
                    // STATUS is unsolicited and must not displace a heartbeat/control ACK.
                    if (frame.cmd == 0x09 || frame.cmd == 0x0D || frame.cmd == 0x07) {
                        incoming.offer(frame);
                    }
                } catch (IOException e) {
                    synchronized (TuyaLanClient.this) {
                        if (closed || socket != source) {
                            return;
                        }
                        closeSocketQuietly();
                    }
                    log.log("tuya " + host + " reader stopped: " + e.getMessage());
                    Listener l = listener;
                    if (l != null) {
                        l.onDisconnected();
                    }
                    return;
                }
            }
        }, "tuya-ir-read");
        readerThread.setDaemon(true);
        readerThread.start();
    }

    private TuyaFrameCodec.Frame awaitFrame(int timeoutMs) throws IOException {
        try {
            return incoming.poll(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted while waiting for device", e);
        }
    }

    private void dispatchPush(byte[] payload) {
        Listener l = listener;
        String text = new String(TuyaFrameCodec.stripVersionHeader(payload), StandardCharsets.UTF_8)
                .replace("\u0000", "").trim();
        if (!text.startsWith("{")) {
            return;
        }
        JsonObject root;
        try {
            root = JsonParser.parseString(text).getAsJsonObject();
        } catch (RuntimeException ignored) {
            log.log("tuya " + host + " invalid push JSON");
            return;
        }
        // Tuya 3.4/3.5 can wrap reports in data.dps (TinyTuya _decode_payload).
        JsonObject dps = objectField(root, "dps");
        boolean nested = dps == null || dps.size() == 0;
        if (nested) {
            dps = objectField(objectField(root, "data"), "dps");
        }
        if (dps == null || dps.size() == 0) {
            return;
        }
        if (dps.has("202") && dps.get("202").isJsonPrimitive()
                && dps.getAsJsonPrimitive("202").isString()) {
            String b64 = dps.get("202").getAsString();
            if (!b64.isEmpty()) {
                log.log("tuya " + host + (nested ? " data.dps.202" : " dps.202")
                        + " chars=" + b64.length());
                learnedCodes.offer(b64);
            }
        }
        if (l != null) {
            try {
                l.onDpsPush(dps);
            } catch (RuntimeException ignored) {
                log.log("tuya " + host + " push listener failed");
            }
        }
    }

    private static JsonObject objectField(JsonObject parent, String key) {
        return parent != null && parent.has(key) && parent.get(key).isJsonObject()
                ? parent.getAsJsonObject(key) : null;
    }

    private int nextSeq() {
        return seqno++ & 0x7FFFFFFF;
    }

    private void writeFrame(byte[] frame) throws IOException {
        out.write(frame);
        out.flush();
    }

    private TuyaFrameCodec.Frame readFrame(byte[] key, boolean gcm) throws IOException {
        byte[] raw = TuyaFrameCodec.readRawFrame(in);
        return TuyaFrameCodec.decodeFromDevice(raw, key, gcm);
    }

    private void closeSocketQuietly() {
        Thread r = readerThread;
        readerThread = null;
        if (r != null && r != Thread.currentThread()) {
            r.interrupt();
        }
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
        socket = null;
        in = null;
        out = null;
        sessionKey = null;
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        boolean had = socket != null;
        closeSocketQuietly();
        incoming.clear();
        learnedCodes.clear();
        if (had && listener != null) {
            listener.onDisconnected();
        }
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    public static String versionTag(Version v) {
        return v == null ? "" : v.tag.toLowerCase(Locale.US);
    }
}
