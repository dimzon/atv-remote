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
import java.util.Locale;

/**
 * Транспорт tvQuickActions (восьмой протокол): короткие HTTP GET к демону на боксе
 * (порт 15000 — «Ускорение ADB», 7878 — HTTP API сервер 3.10+). Состояния соединения нет:
 * одна команда = один запрос; живость канала — отдельная health-проверка.
 *
 * <p>Ответы демона — text/plain; ошибки — не-2xx с пояснением в теле («Missing or invalid
 * 'keycode'» и т.п.), текст зависит от версии — клиент смотрит только код статуса.
 */
public final class TvqaClient {
    /** Дефолтный порт legacy-демона («ADB Speed Up» 3.5–3.7) и легаси-акцептора 3.10. */
    public static final int DEFAULT_PORT = 15000;
    /** Основной порт HTTP API 3.10+ («HTTP Server», http_server_port по умолчанию). */
    public static final int API_PORT = 7878;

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

    private static final int MAX_BODY = 4096;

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
            BodyResult result = readBody(in);
            return new Response(code, result.body, result.truncated);
        } finally {
            conn.disconnect();
        }
    }

    private static final class BodyResult {
        final String body;
        final boolean truncated;

        BodyResult(String body, boolean truncated) {
            this.body = body;
            this.truncated = truncated;
        }
    }

    private BodyResult readBody(InputStream in) throws Exception {
        if (in == null) {
            return new BodyResult("", false);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[1024];
        boolean truncated = false;
        try {
            while (out.size() < MAX_BODY) {
                int want = Math.min(buffer.length, MAX_BODY - out.size());
                int read = in.read(buffer, 0, want);
                if (read < 0) {
                    break;
                }
                out.write(buffer, 0, read);
            }
            if (out.size() >= MAX_BODY && in.read() >= 0) {
                truncated = true;
            }
        } finally {
            closeQuietly(in);
        }
        String body = out.toString("UTF-8").trim();
        return new BodyResult(truncated ? body + "…" : body, truncated);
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

    /**
     * Shell-команда от имени shell-UID демона; тело ответа — вывод команды.
     * Пробел кодируем %20 (не '+'): 3.10 (живой .24) не декодирует '+' в /adb,
     * и команда `echo+hi` уходит в sh буквально.
     */
    public Response adb(String command) throws Exception {
        return get("/adb?cmd=" + URLEncoder.encode(command, StandardCharsets.UTF_8.name())
                .replace("+", "%20"));
    }

    /** Текст в активное поле ввода; кодировка — UTF-8 percent-encoding (кириллица работает). */
    public Response text(String text) throws Exception {
        return get("/text?text=" + URLEncoder.encode(text, StandardCharsets.UTF_8.name()));
    }

    /**
     * Проверка живости tvQA: /adb?cmd= без команды даёт
     * 400 "Missing or invalid command" (демон 3.7, живой .21) или
     * 400 {"error":"Missing 'cmd' parameter"} (HttpApiServer 3.10, живой .24);
     * 404 и ответы чужих HTTP-серверов (включая legacy_port_disabled) не считаются.
     */
    public boolean alive() {
        try {
            Response r = get("/adb?cmd=");
            String body = r.body == null ? "" : r.body.toLowerCase(Locale.ROOT);
            if (r.code == 400 && (body.contains("missing or invalid")
                    || body.contains("@@err@@")
                    || (body.contains("missing") && body.contains("cmd")))) {
                return true;
            }
            return r.ok() && body.contains("command executed");
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Размер экрана ТВ из PNG-заголовка /screenshot; null, если эндпоинт недоступен
     * или ответ не PNG. Читает только первые 24 байта (сигнатура + IHDR).
     */
    public int[] screenSize() {
        HttpURLConnection conn = null;
        try {
            URL url = new URL("http://" + host + ":" + port
                    + "/screenshot?_t=" + System.currentTimeMillis());
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            conn.setRequestProperty("Connection", "close");
            if (conn.getResponseCode() != 200) {
                return null;
            }
            byte[] header = new byte[24];
            try (InputStream in = conn.getInputStream()) {
                int off = 0;
                while (off < header.length) {
                    int r = in.read(header, off, header.length - off);
                    if (r < 0) {
                        return null;
                    }
                    off += r;
                }
            }
            if ((header[0] & 0xFF) != 0x89 || header[1] != 'P'
                    || header[2] != 'N' || header[3] != 'G'
                    || header[4] != 0x0D || header[5] != 0x0A
                    || header[6] != 0x1A || header[7] != 0x0A) {
                return null;
            }
            if (header[12] != 'I' || header[13] != 'H'
                    || header[14] != 'D' || header[15] != 'R') {
                return null;
            }
            int w = ((header[16] & 0xFF) << 24) | ((header[17] & 0xFF) << 16)
                    | ((header[18] & 0xFF) << 8) | (header[19] & 0xFF);
            int h = ((header[20] & 0xFF) << 24) | ((header[21] & 0xFF) << 16)
                    | ((header[22] & 0xFF) << 8) | (header[23] & 0xFF);
            if (w <= 0 || h <= 0 || w > 16384 || h > 16384) {
                return null;
            }
            return new int[]{w, h};
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }
}
