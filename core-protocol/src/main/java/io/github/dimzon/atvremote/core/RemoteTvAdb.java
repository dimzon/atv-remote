/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

/**
 * Шестой протокол: управление боксом по сетевому ADB (TCP 5555).
 *
 * <p>Клавиши — {@code input keyevent N} (полное нажатие на ТВ, поэтому на ACTION_UP ничего
 * не шлём); текст — {@code input text}; D-pad-шаги с нашего трекпада приходят как обычные
 * клавиши. Первое подключение: на экране ТВ всплывает «Разрешить отладку?» — подтвердить
 * физическим пультом один раз, дальше ключ запоминается самим ТВ. Сопряжения в смысле
 * v1 (код с экрана) здесь нет — это и есть авторизация.
 */
public final class RemoteTvAdb extends RemoteTV {
    public static final int DEFAULT_PORT = 5555;

    private final String host;
    private final int port;
    private final IdentityStore identity;
    private final ProtocolLog log;
    private AdbClient client;

    public RemoteTvAdb(String host, int port, String clientName, IdentityStore identity,
                       ProtocolLog log, Listener listener) {
        super(log, listener);
        this.log = log;
        this.host = host;
        this.port = port <= 0 ? DEFAULT_PORT : port;
        this.identity = identity;
    }

    @Override
    protected void openLink() {
        AdbClient connection = null;
        try {
            connection = AdbClient.connect(host, port, identity.keyPair(), log);
            synchronized (this) {
                client = connection;
            }
            ready();
        } catch (Exception e) {
            if (connection != null) {
                connection.close();
            }
            String reason = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            if (e instanceof java.net.SocketTimeoutException) {
                reason = "ADB: confirm debugging on the TV screen";
            }
            linkLost(reason);
        }
    }

    @Override
    protected void closeLink() {
        AdbClient old;
        synchronized (this) {
            old = client;
            client = null;
        }
        if (old != null) {
            old.close();
        }
    }

    /** Отдельного сопряжения нет: авторизация происходит при подключении (диалог на ТВ). */
    @Override
    protected void runPairing(PinSupplier code) {
    }

    @Override
    protected void sendKey(int action, int keyCode) {
        if (action != ACTION_DOWN) {
            return; // input keyevent — уже полное нажатие
        }
        shell("input keyevent " + keyCode);
    }

    @Override
    protected void sendCommitText(String text, int newCursorPosition) {
        if (text == null || text.isEmpty()) {
            return;
        }
        // input text: %s — пробел; кавычки экранируем под shell.
        String escaped = text.replace("%", "\\%").replace(" ", "%s")
                .replace("'", "'\\''").replace("\"", "\\\"");
        shell("input text '" + escaped + "'");
    }

    @Override
    protected void sendSetComposingText(String text, int newCursorPosition) {
        // Живого composing по ADB нет — символ набирается только отправкой текста.
    }

    @Override
    protected void sendEditorAction(int action) {
        shell("input keyevent 66"); // KEYCODE_ENTER
    }

    @Override
    protected void sendDeleteSurroundingText(int beforeLength, int afterLength) {
        StringBuilder command = new StringBuilder();
        int count = Math.max(beforeLength, 0) + Math.max(afterLength, 0);
        for (int i = 0; i < count; i++) {
            command.append("input keyevent 67; "); // KEYCODE_DEL
        }
        if (command.length() > 0) {
            shell(command.toString());
        }
    }

    @Override
    protected void sendFinishComposingText() {
        // Завершать нечего: composing не поддерживается.
    }

    @Override
    protected void sendMotion(int action, int[] pointerIds, Touch... touches) {
        // Жестов по ADB нет; трекпад на телефоне превращается в клавиши (supportsTouchpad=false).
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
        return false; // PCM-канала в ADB нет
    }

    @Override
    public boolean supportsTouchpad() {
        return false; // жестов нет — UI гонит тапы/свайпы как клавиши
    }

    private void shell(final String command) {
        final AdbClient current;
        synchronized (this) {
            current = client;
        }
        if (current == null) {
            return;
        }
        try {
            current.shell(command);
        } catch (Exception e) {
            linkLost(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
    }
}
