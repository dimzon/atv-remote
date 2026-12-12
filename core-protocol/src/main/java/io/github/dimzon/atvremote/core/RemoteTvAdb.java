/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

/**
 * Шестой протокол: управление боксом по сетевому ADB (TCP 5555).
 *
 * <p>Без инжектора: клавиши — {@code input keyevent N} (полное нажатие на ТВ, поэтому
 * на ACTION_UP ничего не шлём), текст — {@code input text}. С инжектором (app_process на боксе)
 * клавиши/текст/мышь уходят строками его loopback-сокету за миллисекунды (см. startInjector).
 * D-pad-шаги с нашего трекпада приходят как обычные клавиши. Первое подключение: на экране ТВ
 * всплывает «Разрешить отладку?» — подтвердить
 * физическим пультом один раз, дальше ключ запоминается самим ТВ. Сопряжения в смысле
 * v1 (код с экрана) здесь нет — это и есть авторизация.
 */
public final class RemoteTvAdb extends RemoteTV {
    public static final int DEFAULT_PORT = 5555;

    private static final String INJECTOR_PATH = "/data/local/tmp/atv-inject.dex";
    private static final String INJECTOR_CLASS = "io.github.dimzon.atvremote.injector.Main";

    private final String host;
    private final int port;
    private final IdentityStore identity;
    private final ProtocolLog log;
    private AdbClient client;
    /** Живой инжектор на боксе; null — работаем через shell_once (`input ...`). */
    private volatile AdbClient.ShellSession injector;
    /** Shell-сессия, удерживающая процесс инжектора (фон через & при CLSE сразу умирает). */
    private volatile AdbClient.ShellSession injectorShell;
    /** Кэш dex инжектора из classpath-ресурса; пустой массив = ресурса нет (фолбэк). */
    private byte[] injectorDex;

    /** Общий watchdog инжектора: adbd на ряде прошивок убивает простаивающую shell-сессию
     *  за ~20-30 с — пустая строка каждые 10 с держит её живой (проверено на .24). */
    private static final java.util.concurrent.ScheduledExecutorService KEEP_ALIVE =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                Thread thread = new Thread(r, "adb-injector-keepalive");
                thread.setDaemon(true);
                return thread;
            });
    private java.util.concurrent.ScheduledFuture<?> keepAliveTimer;

    public RemoteTvAdb(String host, int port, String clientName, IdentityStore identity,
                       ProtocolLog log, Listener listener) {
        super(log, listener);
        this.log = log;
        this.host = host;
        this.port = port <= 0 ? DEFAULT_PORT : port;
        this.identity = identity;
    }

    /** Dex инжектора — classpath-ресурс ядра (/injector.bin: dex-контент, имя не .dex — иначе R8 ест его как программу) */
    private byte[] injectorDex() {
        if (injectorDex != null) {
            return injectorDex;
        }
        try (java.io.InputStream in = getClass().getResourceAsStream("/injector.bin")) {
            if (in == null) {
                injectorDex = new byte[0];
                return injectorDex;
            }
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) >= 0) {
                out.write(buffer, 0, read);
            }
            injectorDex = out.toByteArray();
        } catch (Exception e) {
            log.log("ADB injector dex resource unavailable: " + e.getMessage());
            injectorDex = new byte[0];
        }
        return injectorDex;
    }

    @Override
    protected void openLink() {
        AdbClient connection = null;
        try {
            connection = AdbClient.connect(host, port, identity.keyPair(), log);
            synchronized (this) {
                client = connection;
            }
            startInjector(connection);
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
        stopKeepAlive();
        closeInjectorSessions();
        AdbClient old;
        synchronized (this) {
            old = client;
            client = null;
        }
        if (old != null) {
            old.close();
        }
    }

    /**
     * Инжектор ввода на боксе (app_process, dex из приложения): ставится один раз,
     * дальше клавиши, текст и мышь уходят строками его loopback-сокету — событие за миллисекунды
     * вместо ~800 мс спавна `input` на слабом боксе. Любой сбой — тихий фолбэк
     * на shell_once в этой же сессии подключения (инжектор просто не взлетит).
     */
    private boolean startInjector(AdbClient connection) {
        byte[] dex = injectorDex();
        if (dex.length == 0) {
            return false;
        }
        try {
            String check = connection.shell("test -s " + INJECTOR_PATH + " && echo ok");
            if (!check.contains("ok")) {
                writeInjectorDex(connection, dex);
            }
            // Инжектор слушает loopback-сокет; порт печатает в stdout exec-сессии.
            // PTY shell-службы на ряде прошивок молча теряет ввод (проверено на Ugoos X3),
            // а интерактивная shell-сессия там вообще не исполняет ввод — только exec-форма.
            // Процесс держит открытая exec-сессия (как scrcpy: одна shell-сессия на жизнь сервера).
            connection.shell("rm -f /data/local/tmp/inj.port");
            injectorShell = connection.openShell(
                    "shell:CLASSPATH=" + INJECTOR_PATH + " app_process / " + INJECTOR_CLASS);
            // Порт — файлом inj.port через shell_once: stdout exec-сессии adbd ряда прошивок
            // в клиент не форвардит вовсе (PTY-вывод теряется), а demux уже не боится shell_once.
            int port = -1;
            for (int i = 0; i < 15 && port < 0; i++) {
                port = lastNumber(connection.shell("cat /data/local/tmp/inj.port 2>/dev/null"));
                if (port < 0) {
                    Thread.sleep(300);
                }
            }
            if (port <= 0) {
                throw new Exception("ADB injector: no port in inj.port output");
            }
            AdbClient.ShellSession session = connection.openStream("tcp:" + port);
            if (!session.awaitAck(0, 2000)) {
                log.log("ADB injector: no greeting from injector socket");
                session.close();
                closeInjectorSessions();
                return false;
            }
            injector = session;
            startKeepAlive();
            log.log("ADB injector started");
            return true;
        } catch (Exception e) {
            log.log("ADB injector unavailable (" + e.getMessage() + "), falling back to shell");
            closeInjectorSessions();
            return false;
        }
    }

    private void closeInjectorSessions() {
        AdbClient.ShellSession inj = injector;
        injector = null;
        if (inj != null) {
            try {
                inj.writeLine("Q");
            } catch (Exception ignored) {
            }
            inj.close();
        }
        AdbClient.ShellSession holder = injectorShell;
        injectorShell = null;
        if (holder != null) {
            holder.close();
        }
    }

    /** Последний числовой токен в выводе shell_once (echo команды идёт до результата). */
    private static int lastNumber(String text) {
        int port = -1;
        int i = 0;
        while (i < text.length()) {
            if (Character.isDigit(text.charAt(i))) {
                int j = i;
                while (j < text.length() && Character.isDigit(text.charAt(j))) {
                    j++;
                }
                port = Integer.parseInt(text.substring(i, j));
                i = j;
            } else {
                i++;
            }
        }
        return port;
    }

    private void writeInjectorDex(AdbClient connection, byte[] dex) throws Exception {
        // Одной shell_once-командой: heredoc в долгой сессии при закрытии стрима
        // убивается раньше, чем shell дочитает ввод (SIGHUP на PTY) — файл не пишется.
        String encoded = base64(dex);
        connection.shell("printf %s '" + encoded + "' | base64 -d > " + INJECTOR_PATH);
        String check = connection.shell("test -s " + INJECTOR_PATH + " && echo ok");
        if (!check.contains("ok")) {
            throw new Exception("dex write verification failed");
        }
        log.log("ADB injector dex delivered (" + dex.length + " bytes)");
    }

    private static final char[] B64_ALPHABET =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();

    private static String base64(byte[] data) {
        StringBuilder out = new StringBuilder((data.length + 2) / 3 * 4);
        for (int i = 0; i < data.length; i += 3) {
            int b0 = data[i] & 0xFF;
            int b1 = i + 1 < data.length ? data[i + 1] & 0xFF : 0;
            int b2 = i + 2 < data.length ? data[i + 2] & 0xFF : 0;
            out.append(B64_ALPHABET[b0 >>> 2]);
            out.append(B64_ALPHABET[((b0 & 0x3) << 4) | (b1 >>> 4)]);
            out.append(i + 1 < data.length ? B64_ALPHABET[((b1 & 0xF) << 2) | (b2 >>> 6)] : '=');
            out.append(i + 2 < data.length ? B64_ALPHABET[b2 & 0x3F] : '=');
        }
        return out.toString();
    }

    /** Отдельного сопряжения нет: авторизация происходит при подключении (диалог на ТВ). */
    @Override
    protected void runPairing(PinSupplier code) {
    }

    /** Строка инжектору; false — писать некуда (сессия умерла, соединение переподнимаем:
     *  читатель сессии владеет сокетом, shell_once рядом с ним не встанет). */
    private boolean injectLine(String line) {
        AdbClient.ShellSession inj = injector;
        if (inj == null) {
            return false;
        }
        try {
            long ackBefore = inj.ackCount();
            inj.writeLine(line);
            if (inj.awaitAck(ackBefore, 2000)) {
                return true;
            }
            log.log("ADB injector silent (no ack), restarting");
        } catch (Exception e) {
            log.log("ADB injector died (" + e.getMessage() + "), restarting");
        }
        closeInjectorSessions();
        AdbClient conn = client;
        if (conn != null) {
            startInjector(conn);
        }
        AdbClient.ShellSession restarted = injector;
        if (restarted == null) {
            return false;
        }
        try {
            long ackBefore = restarted.ackCount();
            restarted.writeLine(line);
            if (!restarted.awaitAck(ackBefore, 2000)) {
                throw new Exception("ADB: injector silent after restart");
            }
            return true;
        } catch (Exception e2) {
            log.log("ADB injector write failed after restart (" + e2.getMessage() + ")");
            closeInjectorSessions();
            linkLost("ADB injector died");
            return false;
        }
    }

    private void startKeepAlive() {
        stopKeepAlive();
        keepAliveTimer = KEEP_ALIVE.scheduleAtFixedRate(() -> {
            AdbClient.ShellSession inj = injector;
            if (inj != null && !inj.isClosed()) {
                try {
                    inj.writeLine("");
                } catch (Exception ignored) {
                    // смерть сессии заметит ближайшая реальная запись (injectLine)
                }
            }
        }, 10, 10, java.util.concurrent.TimeUnit.SECONDS);
    }

    private void stopKeepAlive() {
        if (keepAliveTimer != null) {
            keepAliveTimer.cancel(false);
            keepAliveTimer = null;
        }
    }

    @Override
    protected void sendKey(int action, int keyCode) {
        if (injector != null) {
            injectLine("K" + keyCode + (action == ACTION_DOWN ? "D" : "U"));
            return;
        }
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
        if (injector != null) {
            // P — буфер обмена + Ctrl+V в инжекторе: getEvents кириллицу не маппит (проверено на .24).
            injectLine("P" + base64(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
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
        if (injector != null) {
            injectLine("K66T"); // KEYCODE_ENTER
            return;
        }
        shell("input keyevent 66"); // KEYCODE_ENTER
    }

    @Override
    protected void sendDeleteSurroundingText(int beforeLength, int afterLength) {
        int count = Math.max(beforeLength, 0) + Math.max(afterLength, 0);
        if (injector != null) {
            for (int i = 0; i < count; i++) {
                if (!injectLine("K67T")) { // KEYCODE_DEL
                    return;
                }
            }
            return;
        }
        StringBuilder command = new StringBuilder();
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
    protected void sendMouseMove(float dx, float dy) {
        if (injector != null) {
            injectLine("M" + dx + "," + dy);
        }
    }

    @Override
    protected void sendMouseClick() {
        if (injector != null) {
            injectLine("B");
        }
    }

    @Override
    protected void sendMouseWheel(int steps) {
        if (injector != null && steps != 0) {
            injectLine("W" + steps);
        }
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

    @Override
    public boolean supportsMouse() {
        return injector != null; // курсор умеет только инжектор (MotionEvent SOURCE_MOUSE)
    }

    @Override
    public boolean supportsVoiceSearch() {
        return injector != null; // распознаёт телефон, текст доставляет инжектор (буфер+Ctrl+V)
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
