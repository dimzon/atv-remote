/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

/**
 * Восьмой протокол: tvQuickActions (HTTP к демону «ADB Speed Up», порт 15000).
 *
 * <p>На боксе стоит tvQA и поднят его демон (настройка «Ускорение ADB»); он принимает
 * короткие HTTP GET: {@code /keyevent?keycode=&action=} (0 нажатие, 1 отпускание),
 * {@code /task?screenState=}, {@code /swipe?...}, {@code /adb?cmd=} (shell от shell-UID).
 * Сопряжения нет — демон либо отвечает, либо нет; «канал» — health-проверка при
 * подключении и повторных попытках. Спецификация: docs/protocol-tvqa.md.
 *
 * <p>Каждая клавиша — отдельный HTTP-запрос: на LAN это единицы-десятки мс, автоповтор
 * удержания темпом ограничен снизу сетью. Текст — {@code /text?text=} (UTF-8, кириллица
 * подтверждена на .21). Мышь — {@code /swipe} с {@code source=8194} (SOURCE_MOUSE):
 * hover move (action=7), кнопки (0/1 + button=1), колесо (action=8 + ay); координаты —
 * пиксели экрана ТВ (1920x1080 по умолчанию), курсор виртуальный (доли экрана 0..1).
 */
public final class RemoteTvTvqa extends RemoteTV {
    /** Экран ТВ в пикселях для абсолютных координат мыши/тача (1080p-стандарт). */
    static final int SCREEN_W = 1920;
    static final int SCREEN_H = 1080;

    private final String host;
    private final int port;
    private final ProtocolLog log;
    private volatile TvqaClient client;
    /** Виртуальный курсор мыши в долях экрана 0..1 (только поток объекта). */
    private float cursorX = 0.5f;
    private float cursorY = 0.5f;

    public RemoteTvTvqa(String host, int port, String clientName, IdentityStore identity,
                        ProtocolLog log, Listener listener) {
        super(log, listener);
        this.host = host;
        this.port = port <= 0 ? TvqaClient.DEFAULT_PORT : port;
        this.log = log;
    }

    @Override
    protected void openLink() {
        TvqaClient connection = new TvqaClient(host, port, 3000);
        if (!connection.alive()) {
            linkLost("tvqa daemon not reachable on " + host + ":" + port);
            return;
        }
        client = connection;
        cursorX = 0.5f;
        cursorY = 0.5f;
        ready();
    }

    @Override
    protected void closeLink() {
        client = null;
    }

    /** Демон не требует сопряжения. */
    @Override
    protected void runPairing(PinSupplier code) {
    }

    @Override
    protected void sendKey(int action, int keyCode) {
        TvqaClient current = client;
        if (current == null) {
            return;
        }
        try {
            TvqaClient.Response response = current.keyevent(action, keyCode);
            if (!response.ok()) {
                log.log("tvqa: keyevent " + keyCode + " action " + action
                        + " -> " + response.code + " " + response.body);
            }
        } catch (Exception e) {
            // Сеть отвалилась: передаём в автомат переподключения, команду не теряем молча.
            client = null;
            linkLost(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
    }

    /** Экран: 0 выкл, 1 вкл, 2 переключить. Вне общего контракта — фича tvQA. */
    public boolean taskScreen(int screenState) {
        TvqaClient current = client;
        if (current == null) {
            return false;
        }
        try {
            return current.task(screenState).ok();
        } catch (Exception e) {
            log.log("tvqa: task " + screenState + " failed: " + e.getMessage());
            return false;
        }
    }

    /** Shell-команда через демон; вывод команды или null при ошибке (диагностика). */
    public String shell(String command) {
        TvqaClient current = client;
        if (current == null) {
            return null;
        }
        try {
            TvqaClient.Response response = current.adb(command);
            return response.ok() ? response.body : null;
        } catch (Exception e) {
            log.log("tvqa: adb '" + command + "' failed: " + e.getMessage());
            return null;
        }
    }

    // ------------------------------------------------------- мышь (source=8194)

    @Override
    public boolean supportsMouse() {
        return true;
    }

    /** Курсор в пикселях экрана ТВ (0..W-1, 0..H-1). */
    private int[] cursorPx() {
        int x = Math.round(cursorX * SCREEN_W);
        int y = Math.round(cursorY * SCREEN_H);
        return new int[]{
                Math.max(0, Math.min(SCREEN_W - 1, x)),
                Math.max(0, Math.min(SCREEN_H - 1, y))
        };
    }

    private static float clamp01(float value) {
        return value < 0f ? 0f : Math.min(1f, value);
    }

    @Override
    protected void sendMouseMove(float dx, float dy) {
        TvqaClient current = client;
        if (current == null) {
            return;
        }
        cursorX = clamp01(cursorX + dx);
        cursorY = clamp01(cursorY + dy);
        int[] p = cursorPx();
        try {
            // action=7 HOVER_MOVE + source=8194 → GENERIC action=7 tool=MOUSE + hover на цели.
            current.mouseMove(p[0], p[1]);
        } catch (Exception e) {
            client = null;
            linkLost(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
    }

    @Override
    protected void sendMouseClick() {
        TvqaClient current = client;
        if (current == null) {
            return;
        }
        int[] p = cursorPx();
        try {
            // Проверено на .21: action=0 + button=1 → BUTTON_PRESS (11), action=1 → BUTTON_RELEASE (12).
            current.mouseButton(ACTION_DOWN, p[0], p[1]);
            current.mouseButton(ACTION_UP, p[0], p[1]);
        } catch (Exception e) {
            client = null;
            linkLost(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
    }

    @Override
    protected void sendMouseWheel(int steps) {
        TvqaClient current = client;
        if (current == null || steps == 0) {
            return;
        }
        int[] p = cursorPx();
        try {
            // action=8 ACTION_SCROLL + source=8194 (на .21 приходит GENERIC action=8).
            current.mouseScroll(p[0], p[1], steps > 0 ? 1 : -1);
        } catch (Exception e) {
            client = null;
            linkLost(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
    }

    // ------------------------------------------------------- не подключено

    @Override
    protected void sendMotion(int action, int[] pointerIds, Touch... touches) {
        // Сырые touch-жесты (/swipe action 0/2/1 без source) не подключены: трекпад
        // клиентский (жест → клавиша), мышь работает через source=8194 выше.
    }

    @Override
    protected void sendCommitText(String text, int newCursorPosition) {
        if (text == null || text.isEmpty()) {
            return;
        }
        TvqaClient current = client;
        if (current == null) {
            return;
        }
        try {
            // /text?text=... — UTF-8 percent-encoding; кириллица подтверждена на .21 (testfield).
            TvqaClient.Response response = current.text(text);
            if (!response.ok()) {
                log.log("tvqa: text -> " + response.code + " " + response.body);
            }
        } catch (Exception e) {
            client = null;
            linkLost(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
    }

    @Override
    protected void sendSetComposingText(String text, int newCursorPosition) {
    }

    @Override
    protected void sendEditorAction(int action) {
        sendKey(ACTION_DOWN, 66);
        sendKey(ACTION_UP, 66);
    }

    @Override
    protected void sendDeleteSurroundingText(int beforeLength, int afterLength) {
    }

    @Override
    protected void sendFinishComposingText() {
    }

    @Override
    protected void requestVoice() {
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

    @Override
    public boolean supportsVoice() {
        return false;
    }

    @Override
    public boolean supportsTouchpad() {
        // Жесты в sendMotion пока не ходят; UI сам превращает жест в клавишу.
        return false;
    }

    @Override
    public boolean supportsVoiceSearch() {
        // PCM-голоса нет; распознанный текст на ТВ пока доставить нечем (/text не подтверждён).
        return false;
    }
}
