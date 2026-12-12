/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * Транспорт DroidMote: TCP 2302, строки ASCII (PrintWriter/BufferedReader), как у
 * официального клиента. На подключении — {@code passwg:<urlencoded пароль>}; сервер
 * отвечает строкой с «password ok» (например «afr password ok157») или «password error».
 * Дальше команды строками: {@code uke<код>}/{@code dke<код>} — у демона uke = нажатие,
 * dke = отпускание (инверсия, проверено живым боксом; коды — LINUX, не Android!).
 */
public final class DroidMoteClient implements Closeable {
    public static final int PORT = 2302;
    /** Пароль сервера по умолчанию (такой же дефолт у DroidMote Server). */
    public static final String DEFAULT_PASSWORD = "password";
    /** Код перевода строки: пишем его вручную, без платформенного line separator. */
    private static final int LF = 10;

    private final Socket socket;
    private final BufferedReader in;
    private final PrintWriter out;
    private final ProtocolLog log;

    private DroidMoteClient(Socket socket, ProtocolLog log) throws IOException {
        this.socket = socket;
        this.in = new BufferedReader(new InputStreamReader(socket.getInputStream(),
                StandardCharsets.US_ASCII));
        this.out = new PrintWriter(new OutputStreamWriter(socket.getOutputStream(),
                StandardCharsets.US_ASCII), true);
        this.log = log;
    }

    /** Подключается и проходит парольную авторизацию. Пароль null/пустой — default. */
    public static DroidMoteClient connect(String host, int port, String password,
                                          ProtocolLog log) throws IOException {
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(host, port), 2500);
            socket.setSoTimeout(5000);
            socket.setTcpNoDelay(true);
            DroidMoteClient client = new DroidMoteClient(socket, log);
            String secret = password == null || password.isEmpty() ? DEFAULT_PASSWORD : password;
            client.send("passwg:" + URLEncoder.encode(secret, "UTF-8"));
            String reply;
            try {
                reply = client.in.readLine();
            } catch (IOException e) {
                throw new IOException("DroidMote: no password reply", e);
            }
            // Сервер иногда отвечает обфусцированным токеном «43'u%4&&...» вместо
            // «afr password ok» — официальный клиент принимает оба, команды те же.
            if (reply == null || !(reply.contains("password ok")
                    || reply.contains("43'u%4&&"))) {
                throw new IOException("DroidMote: password rejected, reply: " + reply);
            }
            log.log("droidmote: connected (" + reply.trim() + ")");
            return client;
        } catch (IOException | RuntimeException e) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
            throw e;
        }
    }

    /**
     * Отправить строку-команду. Строго одиночный LF: println() на Windows шлёт CR+LF,
     * и сервер принимает CR за часть пароля/команды (живой баг, ловили на .21).
     */
    public void send(String command) {
        out.print(command);
        out.write(LF);
        out.flush();
    }

    @Override
    public void close() {
        try {
            socket.close();
        } catch (IOException ignored) {
            // уже закрыт
        }
    }
}
