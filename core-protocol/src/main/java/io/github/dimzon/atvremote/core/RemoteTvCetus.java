/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Четвёртый протокол — локальный UDP CetusPlay / Wukong (порт 12305). Спека: docs/protocol-cetus.md.
 * Сопряжения нет: connect — hello с именем клиента, ответ 2087 несёт имя ТВ. Клавиши —
 * cmd 2081 с keyCode и состоянием (1 — вниз, 2 — вверх), трекпад — 2113/2114.
 */
public final class RemoteTvCetus extends RemoteTV {
    /** Для тестов: сервер в loopback слушает произвольный порт. */
    static volatile int portForTest = -1;

    private static final int CONNECT_TIMEOUT_MS = 3000;
    private static final int ACTION_DOWN_CETUS = 1;
    private static final int ACTION_UP_CETUS = 2;
    private static final int TAP_SLOP_PX = 24;

    private final String host;
    private final int port;
    private final String clientName;
    private final ProtocolLog log;
    private final AtomicInteger generation = new AtomicInteger();

    private volatile CetusClient client;

    private float lastX;
    private float lastY;
    private float downX;
    private float downY;
    private float movedPx;

    public RemoteTvCetus(String host, int port, String clientName, IdentityStore identity,
                         ProtocolLog log, Listener listener) {
        super(log, listener);
        this.host = host;
        // У CetusPlay порт фиксированный: параметр port относится к Google v1/v2 (6466).
        int override = portForTest;
        this.port = override > 0 ? override : CetusClient.PORT;
        this.clientName = clientName;
        this.log = log;
    }

    // ------------------------------------------------------------------ канал

    @Override
    protected void openLink() {
        closeLink();
        final int gen = generation.incrementAndGet();
        CetusClient fresh = null;
        try {
            fresh = new CetusClient(host, port);
            String serverName = fresh.connect(clientName, CONNECT_TIMEOUT_MS);
            if (gen != generation.get()) {
                fresh.close();
                return;
            }
            client = fresh;
            log.log("cetus: connected to " + serverName);
            ready();
        } catch (Exception e) {
            if (fresh != null) {
                fresh.close();
            }
            if (gen == generation.get()) {
                String reason = e.getMessage() == null ? e.toString() : e.getMessage();
                log.log("cetus: connect failed: " + reason);
                linkLost(reason);
            }
        }
    }

    @Override
    protected void closeLink() {
        generation.incrementAndGet();
        CetusClient old = client;
        client = null;
        if (old != null) {
            old.close();
        }
    }

    /** CetusPlay не знает сопряжения: состояние PAIRING_REQUIRED недостижимо. */
    @Override
    protected void runPairing(PinSupplier code) {
    }

    /** В локальном протоколе CetusPlay нет микрофона и PCM-команд. */
    @Override
    public boolean supportsVoice() {
        return false;
    }

    // ------------------------------------------------------------------ ввод

    @Override
    protected void sendKey(int action, int keyCode) {
        CetusClient link = client;
        if (link == null) {
            return;
        }
        try {
            link.key(keyCode, action == ACTION_DOWN ? ACTION_DOWN_CETUS : ACTION_UP_CETUS);
        } catch (IOException e) {
            log.log("cetus: key failed: " + e);
        }
    }

    /** Трекпад: сервер разбирает жесты сам — шлём сырые относительные пиксели и время. */
    @Override
    protected void sendMotion(int action, int[] pointerIds, Touch... touches) {
        CetusClient link = client;
        if (link == null || touches.length == 0 || touches[touches.length - 1].xs.length == 0) {
            return;
        }
        float x = touches[touches.length - 1].xs[0];
        float y = touches[touches.length - 1].ys[0];
        try {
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
                if (dx != 0f || dy != 0f) {
                    link.swipe(dx, dy);
                }
            } else if (action == ACTION_UP && movedPx < TAP_SLOP_PX) {
                link.tap();
            }
        } catch (IOException e) {
            log.log("cetus: motion failed: " + e);
        }
    }

    @Override
    public boolean supportsTouchpad() {
        // Серверный трекпад (2113-свайп/2114-тап) на живом сервере мёртв: активный
        // бэкенд на .24 свайпы просто роняет (g()==false). Эмулируем жесты клавишами
        // на телефоне — фокус на ТВ свайп всё равно не двигает. sendMotion оставлен
        // на случай серверов с рабочим бэкендом.
        return false;
    }

    @Override
    public boolean supportsMouse() {
        return true; // сервер рисует свой оверлей-курсор (2088), клик — тап (2114)
    }

    /** В CetusPlay нет доставки текста/IME на ТВ. */
    @Override
    public boolean supportsText() {
        return false;
    }

    @Override
    protected void sendMouseMove(float dx, float dy) {
        CetusClient link = client;
        if (link == null) {
            return;
        }
        try {
            link.mouseMove(dx, dy);
        } catch (IOException e) {
            log.log("cetus: mouse move failed: " + e);
        }
    }

    @Override
    protected void sendMouseClick() {
        CetusClient link = client;
        if (link == null) {
            return;
        }
        try {
            link.tap(); // в мышином режиме Cetus клик идёт тапом
        } catch (IOException e) {
            log.log("cetus: mouse click failed: " + e);
        }
    }

    @Override
    protected void sendCommitText(String text, int newCursorPosition) {
        log.log("cetus: text not implemented");
    }

    @Override
    protected void sendSetComposingText(String text, int newCursorPosition) {
    }

    @Override
    protected void sendEditorAction(int action) {
        log.log("cetus: editor action not implemented");
    }

    @Override
    protected void sendDeleteSurroundingText(int beforeLength, int afterLength) {
        log.log("cetus: delete not implemented");
    }

    @Override
    protected void sendFinishComposingText() {
    }

    @Override
    protected void requestVoice() {
        log.log("cetus: voice not implemented");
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
}
