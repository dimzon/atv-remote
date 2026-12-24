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
 * удержания темпом ограничен снизу сетью. Текст/мышь/тач в v1 не подтверждены на демоне —
 * см. TODO после живых прогонов.
 */
public final class RemoteTvTvqa extends RemoteTV {
    private final String host;
    private final int port;
    private final ProtocolLog log;
    private volatile TvqaClient client;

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

    // ------------------------------------------------------- не подтверждено на демоне

    @Override
    protected void sendMotion(int action, int[] pointerIds, Touch... touches) {
        // /swipe есть, но семантика action/x2/y2/dur на живом демоне не подтверждена —
        // включим после прогонов с FocusBoard (docs/protocol-tvqa.md, «Живая проверка»).
    }

    @Override
    protected void sendCommitText(String text, int newCursorPosition) {
        // /text в 3.7 не подтверждён; ASCII можно было бы гнать через /adb input text,
        // но это медленный посимвольный спавн — ждём подтверждения /text.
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
