/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * Транспорт tvQuickActions (восьмой протокол): короткие HTTP GET к демону на боксе
 * (порт 15000 — «Ускорение ADB», 7878 — HTTP API сервер 3.10+). Состояния соединения нет:
 * одна команда = один запрос; живость канала — отдельная health-проверка.
 *
 * <p>Ответы демона — text/plain; ошибки — не-2xx с пояснением в теле («Missing or invalid
 * 'keycode'» и т.п.), текст зависит от версии — клиент смотрит только код статуса.
 */
public final class TvqaClient {
    /** Дефолтный порт legacy-демона («ADB Speed Up» 3.5–3.7). */
    public static final int DEFAULT_PORT = 15000;

    private final String host;
    private final int port;
    private final int timeoutMs;

    public TvqaClient(String host, int port, int timeoutMs) {
        this.host = host;
        this.port = port <= 0 ? DEFAULT_PORT : port;
        this.timeoutMs = timeoutMs <= 0 ? 3000 : timeoutMs;
    }

    /** Ответ демона: http-код и тело (до 4 КБ, усечённое пометкой). */
    public static final class Response {
        public final int code;
        public final String body;
        public final boolean truncated;

        Response(int code, String body, boolean truncated) {
            this.code = code;
            this.body = body;
            this.truncated = truncated;
        }

        /** 2xx — команда принята. */
        public boolean ok() {
            return code >= 200 && code < 300;
        }
    }

    /** Выполнить GET {@code http://host:port/pathAndQuery}; IOException уходит вызывающему. */
    public Response get(String pathAndQuery) throws Exception {
        HttpURLConnection conn =
                (HttpURLConnection) new URL("http://" + host + ":" + port + pathAndQuery)
                        .openConnection();
        conn.setConnectTimeout(timeoutMs);
        conn.setReadTimeout(timeoutMs);
        conn.setRequestProperty("Connection", "close");
        try {
            int code = conn.getResponseCode();
            InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String body = readBody(in);
            return new Response(code, body, body.endsWith("…"));
        } finally {
            conn.disconnect();
        }
    }

    private String readBody(InputStream in) throws Exception {
        if (in == null) {
            return "";
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[2048];
        int read;
        while ((read = in.read(buffer)) >= 0 && out.size() < 4096) {
            out.write(buffer, 0, read);
        }
        boolean truncated = read >= 0;
        closeQuietly(in);
        String body = out.toString("UTF-8").trim();
        return truncated ? body + "…" : body;
    }

    private static void closeQuietly(InputStream in) {
        try {
            in.close();
        } catch (Exception ignored) {
        }
    }

    /** Нажатие/отпускание клавиши; action — {@link RemoteTV#ACTION_DOWN} / {@link #ACTION_UP}. */
    public Response keyevent(int action, int keyCode) throws Exception {
        return get("/keyevent?keycode=" + keyCode + "&action=" + action);
    }

    /** Экран: 0 выкл, 1 вкл, 2 переключить (остальные значения — как понимает демон). */
    public Response task(int screenState) throws Exception {
        return get("/task?screenState=" + screenState);
    }

    /** Свайп/тач: action — константы MotionEvent; x/y пиксели экрана; x2/y2 совпадают с x/y для тапа. */
    public Response swipe(int action, int id, float x, float y, float x2, float y2, int durMs)
            throws Exception {
        return get("/swipe?action=" + action + "&x=" + x + "&y=" + y
                + "&x2=" + x2 + "&y2=" + y2 + "&id=" + id + "&dur=" + durMs);
    }

    /** Источник событий SOURCE_MOUSE (0x2002): демон шлёт hover/button/scroll вместо тача. */
    public static final int SOURCE_MOUSE = 8194;

    /** Движение указателя мыши (hover move) в пикселях экрана ТВ. */
    public Response mouseMove(int x, int y) throws Exception {
        return get("/swipe?action=7&x=" + x + "&y=" + y + "&source=" + SOURCE_MOUSE);
    }

    /** Кнопка мыши: action 0 — нажатие (BUTTON_PRESS, button=1), 1 — отпускание (BUTTON_RELEASE). */
    public Response mouseButton(int action, int x, int y) throws Exception {
        return get("/swipe?action=" + action + "&x=" + x + "&y=" + y
                + "&source=" + SOURCE_MOUSE + (action == 0 ? "&button=1" : ""));
    }

    /** Колесо: dir — +1 вверх, -1 вниз (ACTION_SCROLL, ось ay). */
    public Response mouseScroll(int x, int y, int dir) throws Exception {
        return get("/swipe?action=8&x=" + x + "&y=" + y
                + "&source=" + SOURCE_MOUSE + "&ay=" + dir);
    }

    /** Shell-команда от имени shell-UID демона; тело ответа — вывод команды. */
    public Response adb(String command) throws Exception {
        return get("/adb?cmd=" + URLEncoder.encode(command, StandardCharsets.UTF_8.name()));
    }

    /** Текст в активное поле ввода; кодировка — UTF-8 percent-encoding (кириллица работает). */
    public Response text(String text) throws Exception {
        return get("/text?text=" + URLEncoder.encode(text, StandardCharsets.UTF_8.name()));
    }

    /** Проверка живости демона: любой осмысленный HTTP-ответ (даже 4xx/5xx). */
    public boolean alive() {
        try {
            // /adb без параметра — гарантированный ошибочный ответ без побочных эффектов.
            get("/adb?cmd=");
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
