/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

/**
 * Седьмой протокол: DroidMote (TCP 2302, текстовые строки).
 *
 * <p>Сервер DroidMote (root + uinput) принимает {@code uke<code>}/{@code dke<code>} —
 * у демона инверсия: uke = нажатие, dke = отпускание (проверено живым боксом);
 * коды — LINUX input-event-codes. Android-коды из UI переводим
 * нашей таблицей {@link #linuxKey(int)}. Пароль сервера — из IdentityStore
 * ({@code authKeyFor("droidmote:" + host)}), иначе дефолт «password».
 *
 * <p>PCM-голоса нет (голосовой поиск — распознавание на телефоне); текст — посимвольно
 * клавишами US-раскладки демона (кириллица без RU-раскладки на сервере не вводится);
 * трекпад — через клавиши (как у v2/ADB).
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
        // Инверсия демона (проверено живым боксом .24): uke = нажатие (KEY DOWN + авторепет),
        // dke = отпускание. Имена префиксов читаются наоборот — ловушка протокола.
        current.send((action == ACTION_DOWN ? "uke" : "dke") + linux);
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
            case 219: return 579; // ASSIST -> KEY_VOICEASSIST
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
        // Движение указателя у демона — относительное x<dx>y<dy> (единицы ~1.19px);
        // t0x..y.. двигает только touch-устройство и курсор мыши не трогает (проверено на .24).
        String command = mouseMoveCommand(dx, dy);
        if (!command.equals("x0y0")) {
            current.send(command);
        }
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
        // BTN_LEFT у демона инвертирован так же, как клавиатура: uke272 = нажатие, dke272 = отпускание.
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

    /** Единицы относительного движения на экран (демон домножает ~1.19px/ед.). */
    private static final float MOUSE_UNITS_PER_SCREEN = 1600f;

    /** Чистый формат относительного движения мыши — проверяется JVM-тестом. */
    static String mouseMoveCommand(float dx, float dy) {
        return "x" + Math.round(dx * MOUSE_UNITS_PER_SCREEN)
                + "y" + Math.round(dy * MOUSE_UNITS_PER_SCREEN);
    }

    @Override
    protected void sendCommitText(String text, int newCursorPosition) {
        if (text == null || text.isEmpty()) {
            return;
        }
        DroidMoteClient current;
        synchronized (this) {
            current = client;
        }
        if (current == null) {
            return;
        }
        // Текстовой команды в протоколе нет: печатаем посимвольно клавишами демона
        // (US-раскладка его .kl; uke = нажатие, dke = отпускание — инверсия демона).
        int skipped = 0;
        for (int i = 0; i < text.length(); i++) {
            int packed = packedCharKey(text.charAt(i));
            if (packed == 0) {
                skipped++;
                continue;
            }
            boolean shift = (packed & 0x8000) != 0;
            String code = Integer.toString(packed & 0x7FFF);
            if (shift) {
                current.send("uke42"); // LEFTSHIFT down
            }
            current.send("uke" + code);
            current.send("dke" + code);
            if (shift) {
                current.send("dke42");
            }
        }
        if (skipped > 0) {
            log.log("droidmote: skipped " + skipped + " chars without US keymap");
        }
    }

    /** Символ → linux-код US-клавиатуры; бит 0x8000 = нужен Shift. 0 — не маппится. */
    static int packedCharKey(char c) {
        if (c >= 'a' && c <= 'z') {
            return linuxLetter(c);
        }
        if (c >= 'A' && c <= 'Z') {
            return linuxLetter((char) (c - 'A' + 'a')) | 0x8000;
        }
        switch (c) {
            case '1': return 2;
            case '2': return 3;
            case '3': return 4;
            case '4': return 5;
            case '5': return 6;
            case '6': return 7;
            case '7': return 8;
            case '8': return 9;
            case '9': return 10;
            case '0': return 11;
            case ' ': return 57;
            case '\n': return 28;
            case '\t': return 15;
            case '-': return 12;
            case '=': return 13;
            case '[': return 26;
            case ']': return 27;
            case ';': return 39;
            case '\'': return 40;
            case '`': return 41;
            case '\\': return 43;
            case ',': return 51;
            case '.': return 52;
            case '/': return 53;
            case '!': return 2 | 0x8000;
            case '@': return 3 | 0x8000;
            case '#': return 4 | 0x8000;
            case '$': return 5 | 0x8000;
            case '%': return 6 | 0x8000;
            case '^': return 7 | 0x8000;
            case '&': return 8 | 0x8000;
            case '*': return 9 | 0x8000;
            case '(': return 10 | 0x8000;
            case ')': return 11 | 0x8000;
            case '_': return 12 | 0x8000;
            case '+': return 13 | 0x8000;
            case '{': return 26 | 0x8000;
            case '}': return 27 | 0x8000;
            case ':': return 39 | 0x8000;
            case '"': return 40 | 0x8000;
            case '~': return 41 | 0x8000;
            case '|': return 43 | 0x8000;
            case '<': return 51 | 0x8000;
            case '>': return 52 | 0x8000;
            case '?': return 53 | 0x8000;
            default: return 0;
        }
    }

    private static int linuxLetter(char lower) {
        switch (lower) {
            case 'q': return 16;
            case 'w': return 17;
            case 'e': return 18;
            case 'r': return 19;
            case 't': return 20;
            case 'y': return 21;
            case 'u': return 22;
            case 'i': return 23;
            case 'o': return 24;
            case 'p': return 25;
            case 'a': return 30;
            case 's': return 31;
            case 'd': return 32;
            case 'f': return 33;
            case 'g': return 34;
            case 'h': return 35;
            case 'j': return 36;
            case 'k': return 37;
            case 'l': return 38;
            case 'z': return 44;
            case 'x': return 45;
            case 'c': return 46;
            case 'v': return 47;
            case 'b': return 48;
            case 'n': return 49;
            case 'm': return 50;
            default: return 0;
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

    @Override
    public boolean supportsVoiceSearch() {
        return true; // распознаёт телефон, текст печатаем клавишами US-раскладки
    }
}
