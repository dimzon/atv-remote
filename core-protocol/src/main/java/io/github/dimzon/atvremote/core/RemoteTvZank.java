/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Пятый протокол — Zank Remote: приёмник на ТВ слушает UDP/1028 и принимает простые
 * текстовые команды. Сопряжения и шифрования нет; discovery — `getName`.
 */
public final class RemoteTvZank extends RemoteTV {
    /** Для тестов: сервер в loopback слушает произвольный порт. */
    static volatile int portForTest = -1;

    private static final int CONNECT_TIMEOUT_MS = 2500;
    private static final int TAP_SLOP_PX = 24;

    private final String host;
    private final int udpPort;
    private final int tcpPort;
    private final ProtocolLog log;
    private final AtomicInteger generation = new AtomicInteger();

    private volatile ZankClient client;

    private float lastX;
    private float lastY;
    private float movedPx;

    public RemoteTvZank(String host, int port, String clientName, IdentityStore identity,
                        ProtocolLog log, Listener listener) {
        super(log, listener);
        this.host = host;
        // У Zank порты фиксированные: параметр port относится к Google v1/v2 (6466).
        int override = portForTest;
        this.udpPort = override > 0 ? override : ZankClient.PORT;
        this.tcpPort = override > 0 ? override : ZankClient.TCP_PORT;
        this.log = log;
    }

    // ------------------------------------------------------------------ канал

    @Override
    protected void openLink() {
        closeLink();
        final int gen = generation.incrementAndGet();
        ZankClient fresh = null;
        try {
            fresh = new ZankClient(host, udpPort, tcpPort);
            String name = fresh.discover(CONNECT_TIMEOUT_MS);
            if (gen != generation.get()) {
                fresh.close();
                return;
            }
            client = fresh;
            log.log("zank: connected to " + (name.isEmpty() ? host : name));
            ready();
        } catch (Exception e) {
            if (fresh != null) {
                fresh.close();
            }
            if (gen == generation.get()) {
                String reason = e.getMessage() == null ? e.toString() : e.getMessage();
                log.log("zank: connect failed: " + reason);
                linkLost(reason);
            }
        }
    }

    @Override
    protected void closeLink() {
        generation.incrementAndGet();
        ZankClient old = client;
        client = null;
        if (old != null) {
            old.close();
        }
    }

    /** Zank не знает сопряжения: состояние PAIRING_REQUIRED недостижимо. */
    @Override
    protected void runPairing(PinSupplier code) {
    }

    /** В Zank-протоколе нет микрофона/PCM: голос не поддерживается. */
    @Override
    public boolean supportsVoice() {
        return false;
    }

    /**
     * Трекпада (жестов) у Zank нет: сервер понимает мышь ({@code move dx dy} + {@code click})
     * — это курсор, другое поведение. Трекпад на телефоне сам превращает жест в клавишу;
     * мышиный путь остаётся в sendMotion для будущего «режима мыши».
     */
    @Override
    public boolean supportsTouchpad() {
        return false;
    }

    /** В Zank нет доставки текста/IME на ТВ (только голосовой запрос не подключён). */
    @Override
    public boolean supportsText() {
        return false;
    }

    // ------------------------------------------------------------------ ввод

    @Override
    protected void sendKey(int action, int keyCode) {
        if (action != ACTION_DOWN) {
            return; // Zank-команды — полное нажатие, UP не нужен
        }
        ZankClient link = client;
        if (link == null) {
            return;
        }
        String command = commandFor(keyCode);
        try {
            if (command != null) {
                link.command(command);
            } else if (keyName(keyCode) != null) {
                link.keycode(keyName(keyCode));
            } else {
                log.log("zank: key " + keyCode + " not mapped");
            }
        } catch (IOException e) {
            log.log("zank: key failed: " + e);
        }
    }

    private static String commandFor(int keyCode) {
        switch (keyCode) {
            case 19: return "dpadUp";
            case 20: return "dpadDown";
            case 21: return "dpadLeft";
            case 22: return "dpadRight";
            case 23: return "dpadCenter";
            case 24: return "volumeUp";
            case 25: return "volumeDown";
            case 3: return "home";
            case 4: return "back";
            case 82: return "pressMenu";
            case 85: return "mediaPlayPause";
            case 86: return "mediaStop";
            case 87: return "mediaNext";
            case 88: return "mediaPrevious";
            case 89: return "fastRewind";
            case 90: return "fastForward";
            case 91: return "volumeMute";
            case 166: return "channelUp";
            case 167: return "channelDown";
            default: return null;
        }
    }

    private static String keyName(int keyCode) {
        switch (keyCode) {
            case 66: return "KEYCODE_ENTER";
            case 67: return "KEYCODE_DEL";
            case 84: return "KEYCODE_SEARCH";
            default: return null;
        }
    }

    /** Трекпад — мышиный режим Zank: относительные `move dx dy`, тап — `click`. */
    @Override
    protected void sendMotion(int action, int[] pointerIds, Touch... touches) {
        ZankClient link = client;
        if (link == null || touches.length == 0 || touches[touches.length - 1].xs.length == 0) {
            return;
        }
        float x = touches[touches.length - 1].xs[0];
        float y = touches[touches.length - 1].ys[0];
        try {
            if (action == ACTION_DOWN) {
                lastX = x;
                lastY = y;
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
                    link.move(stepX, stepY);
                }
            } else if (action == ACTION_UP && movedPx < TAP_SLOP_PX) {
                link.click();
            }
        } catch (IOException e) {
            log.log("zank: motion failed: " + e);
        }
    }

    /** Единицы мыши на экран для `move dx dy`. */
    private static final float MOUSE_UNITS_PER_SCREEN = 1000f;

    @Override
    public boolean supportsMouse() {
        return true;
    }

    @Override
    protected void sendMouseMove(float dx, float dy) {
        ZankClient link = client;
        if (link == null) {
            return;
        }
        int stepX = Math.round(dx * MOUSE_UNITS_PER_SCREEN);
        int stepY = Math.round(dy * MOUSE_UNITS_PER_SCREEN);
        if (stepX == 0 && stepY == 0) {
            return;
        }
        try {
            link.move(stepX, stepY);
        } catch (IOException e) {
            log.log("zank: mouse move failed: " + e);
        }
    }

    @Override
    protected void sendMouseClick() {
        ZankClient link = client;
        if (link == null) {
            return;
        }
        try {
            link.click();
        } catch (IOException e) {
            log.log("zank: mouse click failed: " + e);
        }
    }

    @Override
    protected void sendCommitText(String text, int newCursorPosition) {
        log.log("zank: text not implemented");
    }

    @Override
    protected void sendSetComposingText(String text, int newCursorPosition) {
    }

    @Override
    protected void sendEditorAction(int action) {
        log.log("zank: editor action not implemented");
    }

    @Override
    protected void sendDeleteSurroundingText(int beforeLength, int afterLength) {
        log.log("zank: delete not implemented");
    }

    @Override
    protected void sendFinishComposingText() {
    }

    @Override
    protected void requestVoice() {
        log.log("zank: voice not implemented");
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
