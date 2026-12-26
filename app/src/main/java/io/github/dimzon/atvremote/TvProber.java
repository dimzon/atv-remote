/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import io.github.dimzon.atvremote.core.AdbClient;
import io.github.dimzon.atvremote.core.CetusClient;
import io.github.dimzon.atvremote.core.IdentityStore;
import io.github.dimzon.atvremote.core.ZankClient;
import io.github.dimzon.atvremote.core.LegacyTls;
import io.github.dimzon.atvremote.core.RemoteTV;
import io.github.dimzon.atvremote.core.PacketCodec;
import io.github.dimzon.atvremote.core.Proto;
import io.github.dimzon.atvremote.core.UgoosProbe;
import io.github.dimzon.atvremote.core.ProtocolLog;
import io.github.dimzon.atvremote.core.DroidMoteClient;
import io.github.dimzon.atvremote.core.TvqaClient;
import io.github.dimzon.atvremote.core.RemoteTvAdb;
import io.github.dimzon.atvremote.core.RemoteTvUgoos;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.InetAddress;
import java.security.cert.X509Certificate;
import javax.net.ssl.SSLSocket;

/**
 * Активная проверка адреса: «это ТВ и какого он протокола — v1 или v2». Не сопрягает —
 * только определяет устройство, сертификат и протокол. Порты у протоколов одинаковые
 * (6466/6467), TLS проходят оба, поэтому различаем по поведению:
 * v2-ТВ сам присылает configure (cam поле 1) сразу после TLS на порту управления,
 * v1 молчит и ждёт INTERACTIVE от клиента. Работает и для IPv4, и для IPv6 (включая зону).
 */
public final class TvProber {
    public static final class Result {
        public boolean tv;
        public boolean paired;
        public String fingerprint = "";
        public String name;
        public String protocol = "v1";
        /** Реальный порт протокола (ugoos — 54555); 0 — использовать порт запроса. */
        public int port;
    }

    private TvProber() {
    }

    /**
     * Все протоколы, ответившие на этом адресе: Ugoos (54555) и Google v1/v2 (порт управления).
     * Так один ТВ, поддерживающий оба, даёт две строки в списке — по строке на протокол.
     */
    public static java.util.List<Result> probeAll(String host, int port, IdentityStore identity,
                                                  String fallbackName, ProtocolLog log) {
        java.util.List<Result> results = new java.util.ArrayList<>();
        if (host == null) {
            return results;
        }
        // Специфичный порт протокола (5555 ADB, 2302 DroidMote, 54555 Ugoos, 12305 Cetus,
        // 1028 Zank, 15000/7878 tvQA) — пробуем только его: полная проба всех протоколов на
        // каждый такой кандидат душила очередь скана таймаутами по 900 мс, и ADB-строки
        // запаздывали на минуты. Полный обход — только для «google-портов» (6466 и прочих):
        // там Cetus/Zank/Ugoos находятся попутно.
        boolean specific = port == RemoteTvAdb.DEFAULT_PORT || port == DroidMoteClient.PORT
                || port == RemoteTvUgoos.TCP_PORT || port == CetusClient.PORT
                || port == ZankClient.PORT || port == TvqaClient.DEFAULT_PORT
                || port == TvqaClient.API_PORT;
        // ADB (шестой протокол) — пробуем, когда порт адреса 5555: ручное добавление с явным
        // портом или скан подсети (префильтр ставит хост в очередь именно с портом 5555).
        if (port == RemoteTvAdb.DEFAULT_PORT) {
            Result adb = new Result();
            if (tryAdb(host, port, fallbackName, log, adb)) {
                adb.port = RemoteTvAdb.DEFAULT_PORT;
                results.add(adb);
            }
        }
        // DroidMote (седьмой протокол) — только при явном порту 2302, по той же причине.
        if (port == DroidMoteClient.PORT) {
            Result droidmote = new Result();
            if (tryDroidMote(host, port, fallbackName, log, droidmote)) {
                droidmote.port = DroidMoteClient.PORT;
                results.add(droidmote);
            }
        }
        // tvQA (восьмой протокол): 3.7 — демон «ADB Speed Up» на 15000; 3.10 — HttpApiServer
        // на 7878 (основной) и опциональный легаси-акцептор на 15000 (API одинаковый).
        if (port == TvqaClient.DEFAULT_PORT || port == TvqaClient.API_PORT) {
            Result tvqa = new Result();
            if (tryTvqa(host, port, fallbackName, log, tvqa)) {
                tvqa.port = port;
                results.add(tvqa);
            }
        }
        // CetusPlay (четвёртый протокол) — UDP 12305; discovery тихий: без toast на ТВ
        // и без регистрации клиента. На боксах без сервера просто таймаут.
        Result cetus = new Result();
        if ((!specific || port == CetusClient.PORT) && tryCetus(host, fallbackName, log, cetus)) {
            cetus.port = CetusClient.PORT;
            results.add(cetus);
        }
        // Zank Remote (пятый протокол) — UDP 1028, тоже без сопряжения.
        Result zank = new Result();
        if ((!specific || port == ZankClient.PORT) && tryZank(host, fallbackName, log, zank)) {
            zank.port = ZankClient.PORT;
            results.add(zank);
        }
        // Ugoos (третий протокол) — свой Kryonet-порт; на не-Ugoos боксах connect
        // мгновенно отказывает.
        Result ugoos = new Result();
        if ((!specific || port == RemoteTvUgoos.TCP_PORT)
                && tryUgoos(host, identity, fallbackName, log, ugoos)) {
            ugoos.port = RemoteTvUgoos.TCP_PORT;
            results.add(ugoos);
        }
        if (!specific) {
            // Контрольный порт: v2 определяется «читаем первым», иначе пробуем v1-CONFIGURE.
            Result google = new Result();
            boolean tv = tryControl(host, port, identity, fallbackName, log, google);
            if (!tv) {
                // Контрольный порт не подтвердил ТВ (handshake fail у неспаренного, или не ТВ):
                // порт сопряжения принимает любые клиентские сертификаты — там различаем протоколы
                // ответом ТВ на v2 pairing_request (v1 ждёт Polo JSON и молчит).
                google = new Result();
                tv = tryPairing(host, port + 1, identity, fallbackName, log, google);
                google.paired = false;
            }
            if (tv) {
                google.tv = true;
                google.port = port;
                results.add(google);
            }
        }
        return results;
    }

    /** Первый найденный протокол (совместимость со старыми вызовами). */
    public static Result probe(String host, int port, IdentityStore identity, String fallbackName,
                               ProtocolLog log) {
        java.util.List<Result> all = probeAll(host, port, identity, fallbackName, log);
        return all.isEmpty() ? new Result() : all.get(0);
    }

    /** Отдельная проба tvQA (для ручного ввода IP без порта); port<=0 — 15000 (3.7) и 7878 (3.10). */
    public static Result probeTvqa(String host, int port, String fallbackName, ProtocolLog log) {
        if (host == null) {
            return null;
        }
        int[] candidates = port > 0 ? new int[]{port}
                : new int[]{TvqaClient.DEFAULT_PORT, TvqaClient.API_PORT};
        for (int p : candidates) {
            Result result = new Result();
            if (tryTvqa(host, p, fallbackName, log, result)) {
                result.port = p;
                return result;
            }
        }
        return null;
    }

    /** tvQA: HTTP-демон 3.7 на 15000 — живой ответ на /adb?cmd= (Missing or invalid command). */
    private static boolean tryTvqa(String host, int port, String name, ProtocolLog log,
                                   Result result) {
        TvqaClient client = new TvqaClient(host, port, 900);
        if (!client.alive()) {
            log.log("tvqa probe " + host + ":" + port + " failed");
            return false;
        }
        log.log("probe " + host + ":" + port + " tvqa detected");
        result.tv = true;
        result.protocol = RemoteTV.TVQA;
        result.paired = false;
        result.fingerprint = "tvqa:" + host;
        result.name = name == null || name.isEmpty() ? host : name;
        return true;
    }

    /**
     * DroidMote: парольная авторизация — ответ «password ok» / «password error»,
     * либо обфусцированный «43'u%4&&...» (тот же успех, см. {@link DroidMoteClient}).
     */
    private static boolean tryDroidMote(String host, int port, String name, ProtocolLog log,
                                        Result result) {
        java.net.Socket socket = new java.net.Socket();
        try {
            socket.connect(new java.net.InetSocketAddress(host, port), 900);
            socket.setSoTimeout(900);
            java.io.PrintWriter out = new java.io.PrintWriter(new java.io.OutputStreamWriter(
                    socket.getOutputStream(), java.nio.charset.StandardCharsets.US_ASCII), true);
            // Строго одиночный LF: println() на Windows шлёт CR+LF, и сервер получает
            // пароль «password\r» (живой баг, ловили на .21; так же в DroidMoteClient).
            out.print("passwg:" + DroidMoteClient.DEFAULT_PASSWORD);
            out.write(10);
            out.flush();
            java.io.BufferedReader in = new java.io.BufferedReader(new java.io.InputStreamReader(
                    socket.getInputStream(), java.nio.charset.StandardCharsets.US_ASCII));
            String line = in.readLine();
            if (line == null) {
                return false;
            }
            boolean ok = line.contains("password ok") || line.contains("43'u%4&&");
            if (!ok && !line.contains("password error")) {
                return false;
            }
            log.log("probe " + host + ":" + port + " droidmote detected: " + line.trim());
            result.tv = true;
            result.protocol = RemoteTV.DROIDMOTE;
            result.paired = ok;
            result.fingerprint = "droidmote:" + host;
            result.name = name == null || name.isEmpty() ? host : name;
            return true;
        } catch (Exception e) {
            log.log("droidmote probe " + host + ":" + port + " failed: " + e.getMessage());
            return false;
        } finally {
            try {
                socket.close();
            } catch (Exception ignored) {
            }
        }
    }

    /** ADB с явным портом (например STLS-порт из mDNS {@code _adb-tls-connect._tcp}). */
    public static Result probeAdb(String host, int port, String fallbackName, ProtocolLog log) {
        if (host == null || port <= 0) {
            return null;
        }
        Result r = new Result();
        if (!tryAdb(host, port, fallbackName, log, r)) {
            return null;
        }
        r.port = port;
        return r;
    }

    /** ADB: CNXN-проба ядра ({@link AdbClient#probe}) — AUTH/CNXN/STLS-ответ значит adbd. */
    private static boolean tryAdb(String host, int port, String name, ProtocolLog log,
                                  Result result) {
        if (!AdbClient.probe(host, port, 900, log)) {
            return false;
        }
        result.tv = true;
        result.protocol = RemoteTV.ADB;
        result.paired = false;
        result.fingerprint = "adb:" + host;
        result.name = name == null || name.isEmpty() ? host : name;
        return true;
    }

    /** Zank Remote: UDP 1028; `getName` возвращает `Brand Model`, сопряжения нет. */
    private static boolean tryZank(String host, String name, ProtocolLog log, Result result) {
        ZankClient client = null;
        try {
            client = new ZankClient(host);
            String serverName = client.discover(900);
            log.log("zank: discovered " + serverName + " at " + host);
            result.tv = true;
            result.protocol = RemoteTV.ZANK;
            result.paired = true;
            result.port = ZankClient.PORT;
            result.fingerprint = "zank:" + host;
            result.name = name == null || name.isEmpty()
                    ? (serverName == null || serverName.isEmpty() ? host : serverName) : name;
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            if (client != null) {
                client.close();
            }
        }
    }

    /** CetusPlay: UDP 12305; у протокола нет сертификата и сопряжения — имя из 2080. */
    private static boolean tryCetus(String host, String name, ProtocolLog log, Result result) {
        CetusClient client = null;
        try {
            client = new CetusClient(host);
            String serverName = client.discover(900);
            log.log("cetus: discovered " + serverName + " at " + host);
            result.tv = true;
            result.protocol = RemoteTV.CETUS;
            result.paired = true; // CetusPlay не знает сопряжения
            result.port = CetusClient.PORT;
            result.fingerprint = "cetus:" + host; // синтетический ключ, сертификата нет
            result.name = name == null || name.isEmpty()
                    ? (serverName == null || serverName.isEmpty() ? host : serverName) : name;
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            if (client != null) {
                client.close();
            }
        }
    }

    /** Ugoos: TCP 54555; identity отдаёт модель и serial — serial и есть идентичность ТВ. */
    private static boolean tryUgoos(String host, IdentityStore identity, String name,
                                    ProtocolLog log, Result result) {
        UgoosProbe.Info info = UgoosProbe.identify(host, 54555, 900, log);
        if (!info.tv) {
            return false;
        }
        result.tv = true;
        result.protocol = "ugoos";
        result.fingerprint = "ugoos:" + info.serial;
        result.name = name == null || name.isEmpty()
                ? (info.model.isEmpty() ? host : info.model) : name;
        result.paired = identity.authKeyFor("ugoos:" + info.serial) != null;
        return true;
    }

    private static boolean tryControl(String host, int port, IdentityStore identity, String name,
                                      ProtocolLog log, Result result) {
        SSLSocket socket = null;
        try {
            socket = LegacyTls.connect(InetAddress.getByName(host), port, identity, true,
                    host + ":" + port, 900, log);
            X509Certificate cert = leaf(socket);
            if (cert == null) {
                return false;
            }
            fill(result, identity, cert, name);
            // Первый байт различает поведение: тишина = v1 (ждёт INTERACTIVE), 0x01 = v1
            // присылает пакет (VER/PING) сразу после TLS, иначе — varint-кадр v2.
            java.io.PushbackInputStream pushed =
                    new java.io.PushbackInputStream(socket.getInputStream(), 1);
            DataInputStream in = new DataInputStream(pushed);
            socket.setSoTimeout(700);
            int first;
            try {
                first = in.readUnsignedByte();
            } catch (java.net.SocketTimeoutException e) {
                first = -1;
            }
            if (first >= 0 && first != 0x01) {
                pushed.unread(first);
                byte[] frame = readFrame(in);
                if (frame != null && firstFieldIsMessage(frame, 1)) {
                    result.tv = true;
                    result.protocol = "v2";
                    String model = v2DeviceModel(frame);
                    if (model != null && (name == null || name.isEmpty())) {
                        result.name = model;
                    }
                    log.log("probe " + host + ":" + port + " -> v2");
                    return true;
                }
                // Похоже на v2, но не разобралось — v1-логика требует чистого потока.
                closeQuietly(socket);
                socket = LegacyTls.connect(InetAddress.getByName(host), port, identity, true,
                        host + ":" + port + "-v1", 900, log);
                in = new DataInputStream(socket.getInputStream());
            } else if (first == 0x01) {
                pushed.unread(first); // пакет v1 вернём в поток — цикл v1 разберёт его сам
            }

            // v1: INTERACTIVE + CONFIGURE, ждём CONFIGURE_SUCCESS (PING/VER и пр. пропускаем).
            if (!v1Handshake(socket, in, result)) {
                return false;
            }
            log.log("probe " + host + ":" + port + " -> v1");
            return true;
        } catch (Exception e) {
            log.log("probe " + host + ":" + port + " failed: " + e);
        } finally {
            closeQuietly(socket);
        }
        return false;
    }

    /** v1: INTERACTIVE + CONFIGURE, ждём CONFIGURE_SUCCESS. true = подтвердился v1. */
    private static boolean v1Handshake(SSLSocket socket, DataInputStream in, Result result)
            throws Exception {
        socket.setSoTimeout(900);
        DataOutputStream out = new DataOutputStream(socket.getOutputStream());
        out.write(new PacketCodec().interactive(true));
        out.write(new PacketCodec().configureVirtualRemote(result.name));
        out.flush();
        for (int i = 0; i < 8; i++) {
            byte[] header = new byte[4];
            in.readFully(header);
            byte[] payload = new byte[PacketCodec.payloadLength(header)];
            in.readFully(payload);
            PacketCodec.Packet packet = PacketCodec.decode(join(header, payload));
            if (packet.type == PacketCodec.MT_CONFIGURE_SUCCESS) {
                result.tv = true;
                result.protocol = "v1";
                return true;
            }
            if (packet.type == PacketCodec.MT_CONFIGURE_FAILURE) {
                return false;
            }
        }
        return false;
    }

    private static boolean tryPairing(String host, int port, IdentityStore identity, String name,
                                      ProtocolLog log, Result result) {
        SSLSocket socket = null;
        try {
            socket = LegacyTls.connect(InetAddress.getByName(host), port, identity, true,
                    host + ":" + port, 900, log);
            X509Certificate cert = leaf(socket);
            if (cert == null) {
                return false;
            }
            fill(result, identity, cert, name);
            // pairing_request одно только код на ТВ не показывает — диалог появляется позже
            // (после option/configuration), сессия умирает при закрытии сокета.
            boolean v2Confirmed = false;
            try {
                DataOutputStream out = new DataOutputStream(socket.getOutputStream());
                writeFrame(out, new Proto.Writer()
                        .varint(1, 2).varint(2, 200)
                        .message(10, new Proto.Writer()
                                .text(1, "ATV Remote").text(2, "ATV Remote")).toByteArray());
                socket.setSoTimeout(900);
                byte[] response;
                try {
                    response = readFrame(new DataInputStream(socket.getInputStream()));
                } catch (java.net.SocketTimeoutException e) {
                    response = null;
                }
                // Ответ v2 — PairMessage: version=2 в поле 1 (v1 protobuf не шлёт вовсе).
                v2Confirmed = response != null && isPairingMessageV2(response);
            } catch (Exception e) {
                // v1-сервер на чужой протокол рвёт соединение — но handshake прошёл: это ТВ.
            }
            result.protocol = v2Confirmed ? "v2" : "v1";
            log.log("probe " + host + ":" + port + " -> " + result.protocol + " (unpaired)");
            return true;
        } catch (Exception e) {
            log.log("probe " + host + ":" + port + " failed: " + e);
        } finally {
            closeQuietly(socket);
        }
        return false;
    }

    private static X509Certificate leaf(SSLSocket socket) {
        try {
            X509Certificate[] chain = (X509Certificate[]) socket.getSession().getPeerCertificates();
            return chain == null || chain.length == 0 ? null : chain[0];
        } catch (javax.net.ssl.SSLPeerUnverifiedException e) {
            return null;
        }
    }

    private static void fill(Result result, IdentityStore identity, X509Certificate cert, String name) {
        result.fingerprint = IdentityStore.fingerprint(cert);
        result.paired = identity.isTrusted(cert);
        result.name = name == null || name.isEmpty()
                ? cert.getSubjectX500Principal().getName() : name;
    }

    /** Кадр v2 = varint-длина + payload. Возвращает null при явном не-v2 (мусор/обрыв). */
    private static byte[] readFrame(DataInputStream in) throws Exception {
        int length = 0;
        int shift = 0;
        while (true) {
            int b = in.readUnsignedByte();
            length |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                break;
            }
            shift += 7;
            if (shift > 21) {
                return null; // длина больше 2 МБ — не наш протокол
            }
        }
        if (length <= 0 || length > 4096) {
            return null;
        }
        byte[] payload = new byte[length];
        in.readFully(payload);
        return payload;
    }

    /** Первый тег сообщения — поле field, wire type 2 (length-delimited). */
    private static boolean firstFieldIsMessage(byte[] frame, int field) {
        try {
            Proto.Reader in = new Proto.Reader(frame);
            return in.hasNext() && in.nextField() == field && in.wireType() == 2;
        } catch (Exception e) {
            return false;
        }
    }

    /** PairMessage v2: поле 1 (version) = 2. */
    private static boolean isPairingMessageV2(byte[] frame) {
        try {
            Proto.Reader in = new Proto.Reader(frame);
            boolean version2 = false;
            while (in.hasNext()) {
                int field = in.nextField();
                if (field == 1 && in.wireType() == 0) {
                    version2 = in.readVarint() == 2;
                } else {
                    in.skipValue();
                }
            }
            return version2;
        } catch (Exception e) {
            return false;
        }
    }

    /** cam поле 2 = bzi: 1 — модель устройства (используем как имя, если пользователь не задал). */
    private static String v2DeviceModel(byte[] frame) {
        try {
            Proto.Reader message = new Proto.Reader(frame);
            while (message.hasNext()) {
                int field = message.nextField();
                if (field == 1 && message.wireType() == 2) {
                    Proto.Reader cak = message.readMessage();
                    while (cak.hasNext()) {
                        int f = cak.nextField();
                        if (f == 2 && cak.wireType() == 2) {
                            Proto.Reader bzi = cak.readMessage();
                            while (bzi.hasNext()) {
                                int m = bzi.nextField();
                                if (m == 1 && bzi.wireType() == 2) {
                                    return bzi.readText();
                                }
                                bzi.skipValue();
                            }
                        }
                        cak.skipValue();
                    }
                }
                message.skipValue();
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static void writeFrame(DataOutputStream out, byte[] payload) throws Exception {
        long rest = payload.length;
        while ((rest & ~0x7FL) != 0) {
            out.write((int) ((rest & 0x7F) | 0x80));
            rest >>>= 7;
        }
        out.write((int) rest);
        out.write(payload);
        out.flush();
    }

    private static void closeQuietly(SSLSocket socket) {
        if (socket != null) {
            try {
                socket.close();
            } catch (Exception ignored) {
            }
        }
    }

    private static byte[] join(byte[] header, byte[] payload) {
        byte[] out = new byte[header.length + payload.length];
        System.arraycopy(header, 0, out, 0, header.length);
        System.arraycopy(payload, 0, out, header.length, payload.length);
        return out;
    }
}
