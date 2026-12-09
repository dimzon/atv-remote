/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

/**
 * Седьмой протокол: DroidMote (TCP 2302, текстовые строки).
 *
 * <p>Сервер DroidMote (root + uinput) принимает {@code dke<code>}/{@code uke<code>} —
 * клавиша вниз/вверх, коды — LINUX input-event-codes. Android-коды из UI переводим
 * нашей таблицей {@link #linuxKey(int)}. Пароль сервера — из IdentityStore
 * ({@code authKeyFor("droidmote:" + host)}), иначе дефолт «password».
 *
 * <p>Голоса и текста в протоколе нет; трекпад — через клавиши (как у v2/ADB).
 */
public final class RemoteTvDroidMote extends RemoteTV {
    private final String host;
    private final int port;
    private final IdentityStore identity;
    private final ProtocolLog log;
    private DroidMoteClient client;

    public RemoteTvDroidMote(String host, int port, String clientName, IdentityStore identity,
                             ProtocolLog log, Listener listener) {
        super(log, listener);
        this.host = host;
        this.port = port <= 0 ? DroidMoteClient.PORT : port;
        this.identity = identity;
        this.log = log;
    }

    /** Пароль конкретного сервера из IdentityStore (общий механизм authKeys). */
    private String password() {
        String stored = identity.authKeyFor("droidmote:" + host);
        return stored == null || stored.isEmpty() ? DroidMoteClient.DEFAULT_PASSWORD : stored;
    }

    @Override
    protected void openLink() {
        DroidMoteClient connection = null;
        try {
            connection = DroidMoteClient.connect(host, port, password(), log);
            synchronized (this) {
                client = connection;
            }
            ready();
        } catch (Exception e) {
            if (connection != null) {
                connection.close();
            }
            linkLost(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
    }

    @Override
    protected void closeLink() {
        DroidMoteClient old;
        synchronized (this) {
            old = client;
            client = null;
        }
        if (old != null) {
            old.close();
        }
    }

    /** Пароль проверяется при подключении — отдельного сопряжения нет. */
    @Override
    protected void runPairing(PinSupplier code) {
    }

    @Override
    protected void sendKey(int action, int keyCode) {
        int linux = linuxKey(keyCode);
        if (linux <= 0) {
            log.log("droidmote: no linux code for key " + keyCode);
            return;
        }
        DroidMoteClient current;
        synchronized (this) {
            current = client;
        }
        if (current == null) {
            return;
        }
        current.send((action == ACTION_DOWN ? "dke" : "uke") + linux);
    }

    /**
     * Android keycode → Linux input-event-code, которые понимает сервер DroidMote
     * (его uinput-устройство описано droidmote.kl/kcm). Неизвестные — 0 (пропуск).
     */
    static int linuxKey(int android) {
        switch (android) {
            case 19: return 103;  // DPAD_UP
            case 20: return 108;  // DPAD_DOWN
            case 21: return 105;  // DPAD_LEFT
            case 22: return 106;  // DPAD_RIGHT
            case 23: return 28;   // DPAD_CENTER = KEY_ENTER
            case 3: return 102;   // HOME
            case 4: return 158;   // BACK
            case 82: return 139;  // MENU
            case 26: return 116;  // POWER
            case 24: return 115;  // VOLUME_UP
            case 25: return 114;  // VOLUME_DOWN
            case 164: return 113; // MUTE
            case 66: return 28;   // ENTER
            case 67: return 14;   // DEL
            case 85: return 164;  // PLAY_PAUSE -> KEY_PLAYPAUSE
            case 126: return 164; // MEDIA_PLAY -> KEY_PLAYPAUSE
            case 127: return 164; // MEDIA_PAUSE -> KEY_PLAYPAUSE
            case 87: return 163;  // MEDIA_NEXT -> KEY_NEXTSONG
            case 88: return 165;  // MEDIA_PREVIOUS -> KEY_PREVIOUSSONG
            case 86: return 166;  // MEDIA_STOP -> KEY_STOPCD
            case 89: return 168;  // MEDIA_REWIND -> KEY_REWIND
            case 90: return 208;  // MEDIA_FAST_FORWARD -> KEY_FASTFORWARD
            case 166: return 402; // CHANNEL_UP -> KEY_CHANNELUP
            case 167: return 403; // CHANNEL_DOWN -> KEY_CHANNELDOWN
            case 176: return 141; // SETTINGS -> KEY_SETUP
            case 165: return 358; // INFO -> KEY_INFO
            case 178: return 377; // TV_INPUT -> KEY_TV
            case 7: return 11;    // 0 -> KEY_0
            case 8: return 2;     // 1 -> KEY_1
            case 9: return 3;
            case 10: return 4;
            case 11: return 5;
            case 12: return 6;
            case 13: return 7;
            case 14: return 8;
            case 15: return 9;
            case 16: return 10;   // 9 -> KEY_9
            default: return 0;
        }
    }

    // ------------------------------------------------------------------ мышь

    /** Абсолютный курсор 0..100% экрана — DroidMote сам так позиционирует указатель. */
    private float cursorX = 50f;
    private float cursorY = 50f;

    @Override
    public boolean supportsMouse() {
        return true;
    }

    @Override
    protected void sendMouseMove(float dx, float dy) {
        DroidMoteClient current;
        synchronized (this) {
            current = client;
        }
        if (current == null) {
            return;
        }
        cursorX = clampPercent(cursorX + dx * 100f);
        cursorY = clampPercent(cursorY + dy * 100f);
        current.send(mousePositionCommand(cursorX, cursorY));
    }

    @Override
    protected void sendMouseClick() {
        DroidMoteClient current;
        synchronized (this) {
            current = client;
        }
        if (current == null) {
            return;
        }
        // Как у официального клиента: x0y0 (сброс тач-точки), затем BTN_LEFT (272).
        current.send("x0y0");
        current.send("uke272");
        current.send("dke272");
    }

    @Override
    protected void sendMouseWheel(int steps) {
        DroidMoteClient current;
        synchronized (this) {
            current = client;
        }
        if (current == null) {
            return;
        }
        for (int i = 0; i < Math.abs(steps); i++) {
            current.send(steps > 0 ? "r0" : "r1");
        }
    }

    private static float clampPercent(float value) {
        return Math.max(0f, Math.min(100f, value));
    }

    /** Чистый формат абсолютной позиции — проверяется JVM-тестом. */
    static String mousePositionCommand(float xPercent, float yPercent) {
        return "t0x" + Math.round(xPercent) + "y" + Math.round(yPercent);
    }

    @Override
    protected void sendCommitText(String text, int newCursorPosition) {
        // Текстовой команды в протоколе нет.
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
        for (int i = 0; i < Math.max(beforeLength, 0) + Math.max(afterLength, 0); i++) {
            sendKey(ACTION_DOWN, 67);
            sendKey(ACTION_UP, 67);
        }
    }

    @Override
    protected void sendFinishComposingText() {
    }

    @Override
    protected void sendMotion(int action, int[] pointerIds, Touch... touches) {
        // Жестов в протоколе для нас нет — трекпад гонит клавиши (supportsTouchpad=false).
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
        return false; // трекпад на телефоне сам превращает жест в клавишу
    }
}
