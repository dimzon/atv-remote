/*
 * ATV Remote — собственный пульт для ТВ-боксов Android TV.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import io.github.dimzon.atvremote.core.bt.BtHidTransport;
import io.github.dimzon.atvremote.core.bt.BtProfile;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Один телевизор, которым управляет пульт. UI знает только этот класс: вызывает его методы
 * и слушает {@link Listener}. Формат сообщений — деталь подкласса: {@link RemoteTvV1} — старый
 * протокол Android TV Remote, новый (protobuf) появится рядом с ним.
 *
 * <p>Здесь живёт общая для протоколов логика: автомат состояний, переподключение, сессии
 * сопряжения и голосового поиска. Методы можно вызывать с любого потока; пока ТВ не подключён,
 * команды ввода игнорируются. Колбэки приходят на собственственный поток объекта, строго по
 * одному.
 */
public abstract class RemoteTV implements AutoCloseable {
    /** Старый протокол (двоичные пакеты Polo/TCP) — идентификатор для {@link #create}. */
    public static final String LEGACY = "v1";
    /** Второй протокол (protobuf) — предварительная реализация, see docs. */
    public static final String V2 = "v2";

    /** Ugoos Remote (Kryonet: TCP 54555, UDP 54777, AES-128-CTR команды). */
    public static final String UGOOS = "ugoos";

    /** CetusPlay / Wukong (локальный UDP 12305, без сопряжения). */
    public static final String CETUS = "cetus";

    /** Zank Remote (UDP 1028, текстовые команды, без сопряжения). */
    public static final String ZANK = "zank";

    /** ADB по сети (TCP 5555): клавиши через shell, авторизация — диалог на ТВ. */
    public static final String ADB = "adb";

    /** DroidMote (TCP 2302, текстовые строки; сервер на ТВ с root + uinput). */
    public static final String DROIDMOTE = "droidmote";

    /** tvQuickActions (HTTP к демону «ADB Speed Up», порт 15000; демон ставит сам tvQA). */
    public static final String TVQA = "tvqa";

    /** Bluetooth HID Device (классический BR/EDR): клавиатура/мышь/медиа для любой BT-цели. */
    public static final String BT = "bt";

    /** Bluetooth LE HID (HOGP) + Google ATVV (голос) для Android TV. */
    public static final String BLE = "ble";

    /** Classic HID и голос по RFCOMM или ATVV на том же BR/EDR-соединении. */
    public static final String BT_ATVV = "bt_atvv";

    public static boolean isBluetooth(String protocol) {
        return BT.equals(protocol) || BLE.equals(protocol) || BT_ATVV.equals(protocol);
    }

    public enum State {
        /** Не подключены и не пытаемся. */
        DISCONNECTED,
        /** Устанавливаем соединение (для v1 — включая CONFIGURE). */
        CONNECTING,
        /** Наш сертификат ТВ не знает: нужно сопряжение через {@link #startPairing}. */
        PAIRING_REQUIRED,
        /** Идёт сопряжение: ждём код с экрана ТВ. */
        PAIRING,
        /** Можно управлять. */
        CONNECTED,
        /** Связь оборвалась, переподключаемся: следующая попытка через {@link #reconnectInSeconds()}. */
        RECONNECTING,
        /** Связь оборвалась, пока пульт был неактивен; подключимся, когда он вернётся на экран. */
        CONNECTION_LOST,
        /** ТВ отклонил нашу конфигурацию — повторять попытки бессмысленно. */
        FAILED
    }

    public interface Listener {
        /** Состояние изменилось; detail — пояснение или причина (может быть пустым). */
        void onState(State state, String detail);

        /** Сопряжение удалось: в IdentityStore появился сертификат ТВ — его нужно сохранить. */
        void onIdentityChanged();

        /** ТВ открыл наш микрофон: посылайте звук через {@link #sendVoice}. */
        void onVoiceStarted();

        /** Микрофон закрыт: ТВ закончил слушать или поиск остановлен. */
        void onVoiceStopped();

        /** Голосовой поиск не удался (ТВ не открыл микрофон и т. п.). */
        void onVoiceFailed(String reason);

        /** ТВ просит ввод: на нём стало активно поле ввода (info может быть null). */
        default void onShowIme(ImeInfo info) {
        }

        /** Поле ввода на ТВ закрылось: клавиатуру пульта можно спрятать. */
        default void onHideIme() {
        }
    }

    /** Поставщик кода сопряжения: блокирует, пока пользователь не введёт код с экрана ТВ; null — отмена. */
    public interface PinSupplier {
        String get();
    }

    /** Поставщик целого значения (например актуального порта сопряжения ADB wireless). */
    public interface IntSupplier {
        int getAsInt();
    }

    /** Формат звука для {@link #sendVoice}: несжатые целые сэмплы (little-endian). */
    public static final class VoiceFormat {
        public static final VoiceFormat PCM_8000_MONO_16 = new VoiceFormat(8000, 1, 16);

        public final int sampleRate;
        public final int channels;
        public final int bitsPerSample;

        public VoiceFormat(int sampleRate, int channels, int bitsPerSample) {
            this.sampleRate = sampleRate;
            this.channels = channels;
            this.bitsPerSample = bitsPerSample;
        }

        /** Размер порции звука длительностью {@code ms} миллисекунд. */
        public int bytesPer(int ms) {
            return sampleRate * channels * (bitsPerSample / 8) * ms / 1000;
        }
    }

    /** Те же значения, что у android.view.MotionEvent / KeyEvent: DOWN=0, UP=1, MOVE=2. */
    public static final int ACTION_DOWN = 0;
    public static final int ACTION_UP = 1;
    public static final int ACTION_MOVE = 2;

    private static final long RECONNECT_MAX_MS = 10000;
    private static final long VOICE_OPEN_TIMEOUT_MS = 5000;

    private final ProtocolLog log;
    private final Listener listener;
    private final long voiceOpenTimeoutMs;
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "atv-remote");
        thread.setDaemon(true);
        return thread;
    });
    // Состояние, которое читают другие потоки.
    private volatile State state = State.DISCONNECTED;
    private volatile String detail = "";
    private volatile int reconnectInSeconds;
    private volatile boolean voiceRequested;
    private volatile boolean listening;
    // Остальное — только на потоке executor.
    private boolean active;
    private int reconnectAttempt;
    private int pairingSession;
    /** Код с экрана ТВ для текущей сессии сопряжения; доставляет {@link #submitPairingPin}. */
    private volatile String pairingPin;
    private ScheduledFuture<?> reconnectTimer;
    private ScheduledFuture<?> voiceTimer;
    /** Удерживаемая клавиша и её запланированный повтор (только на потоке executor). */
    private int heldKeyCode = -1;
    private ScheduledFuture<?> repeatTimer;
    /** Накопитель движений мыши: промежуточные вызовы схлопываются в один. */
    private final Object mouseMoveLock = new Object();
    private float pendingMouseDx;
    private float pendingMouseDy;
    private boolean mouseMovePending;

    protected RemoteTV(ProtocolLog log, Listener listener) {
        this(log, listener, VOICE_OPEN_TIMEOUT_MS);
    }

    RemoteTV(ProtocolLog log, Listener listener, long voiceOpenTimeoutMs) {
        this.log = log;
        this.listener = listener;
        this.voiceOpenTimeoutMs = voiceOpenTimeoutMs;
    }

    /** Телевизор на нужном протоколе. Пока один — старый ({@link #LEGACY}). */
    public static RemoteTV create(String protocol, String host, int port, String clientName,
                                  IdentityStore identity, ProtocolLog log, Listener listener) {
        return create(protocol, host, port, clientName, identity, log, listener, null, null);
    }

    /**
     * То же с транспортом для Bluetooth-протокола ({@link #BT}): чистый JVM-слой не знает
     * Android API, поэтому HID-канал передаёт вызывающая сторона. Для остальных протоколов
     * аргументы игнорируются.
     */
    public static RemoteTV create(String protocol, String host, int port, String clientName,
                                  IdentityStore identity, ProtocolLog log, Listener listener,
                                  BtHidTransport btTransport, BtProfile btProfile) {
        if (isBluetooth(protocol)) {
            if (btTransport == null) {
                throw new IllegalArgumentException("Bluetooth transport required");
            }
            return new RemoteTvBtHid(host, btProfile, btTransport, log, listener);
        }
        if (LEGACY.equals(protocol)) {
            return new RemoteTvV1(host, port, clientName, identity, log, listener);
        }
        if (V2.equals(protocol)) {
            return new RemoteTvV2(host, port, clientName, identity, log, listener);
        }
        if (UGOOS.equals(protocol)) {
            return new RemoteTvUgoos(host, port, clientName, identity, log, listener);
        }
        if (CETUS.equals(protocol)) {
            return new RemoteTvCetus(host, port, clientName, identity, log, listener);
        }
        if (ZANK.equals(protocol)) {
            return new RemoteTvZank(host, port, clientName, identity, log, listener);
        }
        if (ADB.equals(protocol)) {
            return new RemoteTvAdb(host, port, clientName, identity, log, listener);
        }
        if (DROIDMOTE.equals(protocol)) {
            return new RemoteTvDroidMote(host, port, clientName, identity, log, listener);
        }
        if (TVQA.equals(protocol)) {
            return new RemoteTvTvqa(host, port, clientName, identity, log, listener);
        }
        throw new IllegalArgumentException("unknown protocol: " + protocol);
    }

    // ------------------------------------------------------------------ состояние

    public final State state() {
        return state;
    }

    /** Пояснение состояния: причина ошибки или обрыва (пусто, если пояснять нечего). */
    public final String detail() {
        return detail;
    }

    /** Через сколько секунд очередная попытка переподключения (0 — не ждём). */
    public final int reconnectInSeconds() {
        return reconnectInSeconds;
    }

    /** Голосовой поиск запрошен или идёт. */
    public final boolean isVoiceActive() {
        return voiceRequested || listening;
    }

    /**
     * Умеет ли протокол голосовой поиск: ТВ открывает микрофон и принимает PCM через
     * {@link #sendVoice}. UI скрывает кнопку микрофона у протоколов, где этого нет.
     */
    public boolean supportsVoice() {
        return true;
    }

    /**
     * Голосовой поиск с распознаванием на телефоне: протокол умеет доставить
     * распознанный текст на ТВ (и открыть ассистента). UI показывает кнопку
     * микрофона и у таких протоколов, хотя PCM-голоса ({@link #supportsVoice}) у них нет.
     */
    public boolean supportsVoiceSearch() {
        return false;
    }

    /**
     * Умеет ли протокол трекпад/указатель (motion). UI скрывает вкладку трекпада, если нет.
     */
    public boolean supportsTouchpad() {
        return true;
    }

    /**
     * Умеет ли протокол доставлять текст/IME на ТВ (commit/composing text).
     * UI скрывает вкладку «Клавиатура», если нет.
     */
    public boolean supportsText() {
        return true;
    }

    // ------------------------------------------------------------------ соединение

    /** Подключиться (и переподключаться при обрывах, пока пульт активен). */
    public final void connect() {
        onThread(() -> {
            if (state == State.CONNECTING || state == State.CONNECTED || state == State.PAIRING) {
                return;
            }
            attempt();
        });
    }

    /** Отключиться и не переподключаться, пока снова не вызовут {@link #connect}. */
    public final void disconnect() {
        onThread(() -> {
            if (state == State.PAIRING) {
                abortPairing();
            }
            pairingSession++; // идущее сопряжение больше не актуально
            cancel(reconnectTimer);
            stopVoice();
            closeLink();
            setState(State.DISCONNECTED, "");
        });
    }

    /** Отключиться и освободить поток объекта; после этого телевизором пользоваться нельзя. */
    @Override
    public final void close() {
        disconnect();
        executor.shutdown();
    }

    /**
     * Экран пульта на переднем плане. Активному пульту соединение нужно держать (обрыв →
     * переподключение), неактивному — не будить сеть понапрасну: подключимся, когда пульт
     * вернётся на экран. С уходом с экрана останавливается и голосовой поиск.
     */
    public final void setActive(boolean value) {
        onThread(() -> {
            if (active == value) {
                return;
            }
            active = value;
            if (state == State.CONNECTING || state == State.CONNECTED) {
                linkActive(value);
            }
            if (!value) {
                stopVoice();
            } else if (state == State.CONNECTION_LOST) {
                attempt();
            }
        });
    }

    private void attempt() {
        cancel(reconnectTimer);
        reconnectTimer = null;
        setState(State.CONNECTING, reconnectAttempt == 0 ? "" : "attempt " + (reconnectAttempt + 1));
        openLink();
    }

    // ------------------------------------------------------------------ ввод

    /** Отдельное событие клавиши: action — {@link #ACTION_DOWN} или {@link #ACTION_UP}.
     *  Сырой примитив для кодов вне {@link RemoteKey}; обычному UI — семантические методы ниже. */
    public final void sendKeyEvent(int action, int keyCode) {
        onThread(() -> {
            if (state == State.CONNECTED) {
                sendKey(action, keyCode);
            }
        });
    }

    /** Интервал повторов при удержании клавиши, мс. Медленные протоколы могут переопределить;
     *  цепочка повторов в любом случае планируется только после завершения предыдущего
     *  sendKey, поэтому темп снизу ограничен скоростью самого протокола. */
    public int repeatIntervalMs() {
        return 100;
    }

    /** Семантическое нажатие enum-клавиши: только DOWN (полное нажатие = press + release). */
    public final void pressKey(RemoteKey key) {
        sendKeyEvent(ACTION_DOWN, key.androidCode);
    }

    /** Отпустить enum-клавишу: UP и отмена повторов удержания. */
    public final void releaseKey(RemoteKey key) {
        releaseCode(key.androidCode);
    }

    private void releaseCode(int keyCode) {
        onThread(() -> {
            cancelRepeat();
            if (state == State.CONNECTED) {
                sendKey(ACTION_UP, keyCode);
            }
        });
    }

    /** Нажать и удерживать enum-клавишу с автоповтором как у настоящего пульта. */
    public final void pressAndHold(RemoteKey key) {
        pressAndHoldCode(key.androidCode);
    }

    /**
     * Нажать и удерживать: DOWN сразу, затем повторы DOWN каждые {@link #repeatIntervalMs()}
     * до {@link #releaseKey(RemoteKey)}. Очередной повтор планируется только после завершения
     * предыдущего sendKey, поэтому у медленных протоколов очередь не растёт, а release
     * отменяет запланированный повтор — после отпускания доисполняется максимум одно
     * уже летящее нажатие, дрейфа «кнопка едет сама» нет.
     */
    private void pressAndHoldCode(int keyCode) {
        onThread(() -> {
            if (state != State.CONNECTED) {
                return;
            }
            if (heldKeyCode >= 0 && heldKeyCode != keyCode) {
                sendKey(ACTION_UP, heldKeyCode);
            }
            cancelRepeat();
            heldKeyCode = keyCode;
            sendKey(ACTION_DOWN, keyCode);
            scheduleRepeat(keyCode);
        });
    }

    private void scheduleRepeat(int keyCode) {
        try {
            repeatTimer = executor.schedule(() -> guarded(() -> {
                if (state == State.CONNECTED && heldKeyCode == keyCode) {
                    sendKey(ACTION_DOWN, keyCode);
                    scheduleRepeat(keyCode);
                }
            }), repeatIntervalMs(), TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // close() уже выключил исполнитель
        }
    }

    private void cancelRepeat() {
        if (repeatTimer != null) {
            repeatTimer.cancel(false);
            repeatTimer = null;
        }
        heldKeyCode = -1;
    }

    /** Жест по трекпаду: action — полный MotionEvent.getAction(), пиксели экрана телефона. */
    public final void motion(int action, int[] pointerIds, Touch... touches) {
        onThread(() -> {
            if (state == State.CONNECTED) {
                sendMotion(action, pointerIds, touches);
            }
        });
    }

    // ------------------------------------------------------------------ мышь
    // Трекпад (жесты) и мышь (курсор) — РАЗНЫЕ режимы: трекпад есть везде (где нет
    // нативно — жесты превращаются в клавиши на телефоне), мышь — только где протокол
    // умеет двигать курсор. UI показывает «режим мыши» лишь при supportsMouse().

    /** Умеет ли протокол двигать курсор (мышью). По умолчанию — нет. */
    public boolean supportsMouse() {
        return false;
    }

    /** Сдвинуть курсор. dx/dy — доля экрана ТВ (0.1 = 10%), чтобы протоколы сами масштабировали. */
    public final void mouseMove(float dx, float dy) {
        synchronized (mouseMoveLock) {
            pendingMouseDx += dx;
            pendingMouseDy += dy;
            if (mouseMovePending) {
                return;
            }
            mouseMovePending = true;
        }
        onThread(() -> {
            final float moveDx;
            final float moveDy;
            synchronized (mouseMoveLock) {
                moveDx = pendingMouseDx;
                moveDy = pendingMouseDy;
                pendingMouseDx = 0f;
                pendingMouseDy = 0f;
                mouseMovePending = false;
            }
            if (state == State.CONNECTED) {
                sendMouseMove(moveDx, moveDy);
            }
        });
    }

    /** Левый клик мышью (по текущей позиции курсора). */
    public final void mouseClick() {
        onThread(() -> {
            if (state == State.CONNECTED) {
                sendMouseClick();
            }
        });
    }

    /** Колесо: +1 — вверх, -1 — вниз (шаги). */
    public final void mouseWheel(int steps) {
        onThread(() -> {
            if (state == State.CONNECTED) {
                sendMouseWheel(steps);
            }
        });
    }

    /** Сдвиг курсора; протоколы без мыши не переопределяют (и supportsMouse=false). */
    protected void sendMouseMove(float dx, float dy) {
    }

    /** Левый клик; протоколы без мыши не переопределяют. */
    protected void sendMouseClick() {
    }

    /** Колесо; протоколы без колеса не переопределяют. */
    protected void sendMouseWheel(int steps) {
    }

    /** Ввод текста в поле на ТВ (как commitText у InputConnection). */
    public final void commitText(String text, int newCursorPosition) {
        onThread(() -> {
            if (state == State.CONNECTED) {
                sendCommitText(text, newCursorPosition);
            }
        });
    }

    /** Предварительный текст в поле на ТВ (как setComposingText у InputConnection). */
    public final void setComposingText(String text, int newCursorPosition) {
        onThread(() -> {
            if (state == State.CONNECTED) {
                sendSetComposingText(text, newCursorPosition);
            }
        });
    }

    /** Действие редактора: imeEditorAction из android.view.inputmethod.EditorInfo. */
    public final void performEditorAction(int action) {
        onThread(() -> {
            if (state == State.CONNECTED) {
                sendEditorAction(action);
            }
        });
    }

    /** Удалить символы вокруг курсора в поле на ТВ (как deleteSurroundingText у InputConnection). */
    public final void deleteSurroundingText(int beforeLength, int afterLength) {
        onThread(() -> {
            if (state == State.CONNECTED) {
                sendDeleteSurroundingText(beforeLength, afterLength);
            }
        });
    }

    /** Завершить composing-текст в поле на ТВ (как finishComposingText у InputConnection). */
    public final void finishComposingText() {
        onThread(() -> {
            if (state == State.CONNECTED) {
                sendFinishComposingText();
            }
        });
    }

    // ------------------------------------------------------------------ сопряжение

    /**
     * Сопряжение: ТВ покажет код, его вернёт {@code code}. По успехе сертификат ТВ уже
     * в IdentityStore ({@link Listener#onIdentityChanged}) и начинается подключение.
     */
    public final void startPairing(PinSupplier code) {
        startPairing(code, 0);
    }

    /**
     * То же, с явным портом сопряжения (для ADB wireless debugging: pairing-порт из mDNS
     * или с экрана ТВ, отличный от порта подключения). 0 — поведение по умолчанию подкласса.
     */
    public final void startPairing(PinSupplier code, int pairingPort) {
        onThread(() -> {
            if (state == State.PAIRING) {
                return;
            }
            pairingPin = null; // новая сессия — ждём код нового диалога
            cancel(reconnectTimer);
            stopVoice();
            final int session = ++pairingSession;
            closeLink();
            setState(State.PAIRING, "waiting for the code");
            Thread thread = new Thread(() -> {
                String failure = null;
                try {
                    runPairing(code, pairingPort);
                } catch (Exception e) {
                    failure = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                }
                final String reason = failure;
                onThread(() -> {
                    if (session != pairingSession) {
                        return; // отменено
                    }
                    if (reason == null) {
                        listener.onIdentityChanged();
                        reconnectAttempt = 0;
                        attempt();
                    } else {
                        setState(State.PAIRING_REQUIRED, reason);
                    }
                });
            }, "atv-remote-pairing");
            thread.setDaemon(true);
            thread.start();
        });
    }

    private volatile IntSupplier pairingPortSupplier;

    /** То же, но порт сопряжения вычисляется в момент сопряжения (после ввода кода пользователем). */
    public final void startPairing(PinSupplier code, IntSupplier pairingPortSupplier) {
        this.pairingPortSupplier = pairingPortSupplier;
        startPairing(code, 0);
    }

    protected void runPairing(PinSupplier code, int pairingPort) throws Exception {
        runPairing(code);
    }

    /** Текущий порт сопряжения для протоколов с отдельным портом (ADB wireless); 0 — не задан. */
    protected final int currentPairingPort(int explicitPort) {
        if (explicitPort > 0) {
            return explicitPort;
        }
        IntSupplier supplier = pairingPortSupplier;
        return supplier == null ? 0 : supplier.getAsInt();
    }

    /**
     * Доставить код с экрана ТВ в текущую сессию сопряжения. Ядро само владеет кодом:
     * что бы ни происходило с сессиями (перезапуск, отмена), поставщик PIN всегда читает
     * последнее значение отсюда — рассинхрон «латч не той сессии» невозможен.
     */
    public final void submitPairingPin(String pin) {
        log.log("pairing pin submitted (" + (pin == null ? -1 : pin.length()) + " chars)");
        pairingPin = pin;
    }

    /**
     * Поставщику PIN из {@link #startPairing}: ждать код от {@link #submitPairingPin}.
     * Опрос вместо блокировки — отмена сессии (закрытие сокета) не оставляет висящих ждущих.
     */
    public final String awaitPairingPin(long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            String pin = pairingPin;
            if (pin != null) {
                pairingPin = null; // код одноразовый: потреблён живой сессией
                log.log("pairing pin delivered to session");
                return pin;
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                return null;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ голос

    /** Формат, в котором {@link #sendVoice} ждёт звук. */
    public VoiceFormat voiceFormat() {
        return VoiceFormat.PCM_8000_MONO_16;
    }

    /** Попросить ТВ открыть наш микрофон; звук шлём после {@link Listener#onVoiceStarted}. */
    public final void startVoiceSearch() {
        onThread(() -> {
            if (state != State.CONNECTED || listening || !supportsVoice()) {
                return;
            }
            // Как в оригинале: повторное нажатие до открытия микрофона шлёт ещё один
            // START_VOICE — ТВ переживает дубли, а молчаливый гард делал голос «через раз».
            cancel(voiceTimer);
            voiceRequested = true;
            requestVoice();
            voiceTimer = executor.schedule(() -> guarded(() -> {
                if (!voiceRequested) {
                    return;
                }
                voiceRequested = false;
                endVoice(); // ТВ не ответил — отзываем запрос
                listener.onVoiceFailed("TV did not open the microphone");
            }), voiceOpenTimeoutMs, TimeUnit.MILLISECONDS);
        });
    }

    /** Закончить голосовой поиск: пользователь передумал или микрофон недоступен. */
    public final void stopVoiceSearch() {
        onThread(this::stopVoice);
    }

    /** Открыть ассистента (голосовой поиск) на ТВ — KEYCODE_ASSIST обычным клавишным путём. */
    public final void launchAssistant() {
        onThread(() -> {
            if (state == State.CONNECTED) {
                sendAssistant();
            }
        });
    }

    /** Ассистент на ТВ; протоколы могут переопределить открытие под себя. */
    protected void sendAssistant() {
        sendKey(ACTION_DOWN, RemoteKey.ASSIST.androidCode);
        sendKey(ACTION_UP, RemoteKey.ASSIST.androidCode);
    }

    /** Порция звука в формате {@link #voiceFormat()} — уходит ТВ, пока микрофон открыт. */
    public final void sendVoice(byte[] pcm) {
        onThread(() -> {
            if (listening) {
                sendVoiceOnLink(pcm);
            }
        });
    }

    private void stopVoice() {
        cancel(voiceTimer);
        voiceTimer = null;
        boolean was = voiceRequested || listening;
        boolean wasListening = listening;
        voiceRequested = false;
        listening = false;
        if (wasListening) {
            endVoice();
        } else if (was) {
            cancelVoiceRequest();
        }
        if (was) {
            listener.onVoiceStopped();
        }
    }

    // ------------------------------------------------------------------ события подкласса

    /** Канал готов: ТВ принял конфигурацию, можно управлять. */
    protected final void ready() {
        onThread(() -> {
            cancel(reconnectTimer);
            reconnectTimer = null;
            reconnectAttempt = 0;
            setState(State.CONNECTED, "");
        });
    }

    /** ТВ отклонил конфигурацию; повторять попытки бессмысленно. */
    protected final void rejected(String reason) {
        onThread(() -> {
            closeLink();
            setState(State.FAILED, reason);
        });
    }

    /** Канал оборвался или не открылся. */
    protected final void linkLost(String reason) {
        onThread(() -> {
            stopVoice();
            if (state != State.CONNECTING && state != State.CONNECTED
                    && state != State.RECONNECTING) {
                return; // канал уже закрыли сами
            }
            if (!active) {
                setState(State.CONNECTION_LOST, reason);
                return;
            }
            long delay = Math.min(1000L << Math.min(reconnectAttempt, 4), RECONNECT_MAX_MS);
            reconnectAttempt++;
            reconnectInSeconds = (int) (delay / 1000);
            setState(State.RECONNECTING, reason);
            reconnectTimer = executor.schedule(() -> guarded(this::attempt), delay,
                    TimeUnit.MILLISECONDS);
        });
    }

    /** Наш сертификат ТВ не знает: нужно сопряжение. */
    protected final void pairingNeeded() {
        onThread(() -> {
            if (state == State.PAIRING) {
                return;
            }
            closeLink();
            cancel(reconnectTimer);
            setState(State.PAIRING_REQUIRED, "");
        });
    }

    /** Сессия голоса сорвалась до открытия микрофона. */
    protected final void voiceFailed(String reason) {
        onThread(() -> voiceFailedOnThread(reason));
    }

    protected final void voiceFailedOnThread(String reason) {
        cancel(voiceTimer);
        voiceTimer = null;
        boolean was = voiceRequested || listening;
        voiceRequested = false;
        listening = false;
        if (was) listener.onVoiceFailed(reason);
    }

    /** ТВ открыл наш микрофон. Если поиск уже отменён, микрофон тут же закрывается. */
    protected final void voiceOpened() {
        onThread(this::voiceOpenedOnThread);
    }

    /** Для каналов, которые уже на потоке ТВ проверили владельца конкретного запроса. */
    protected final void voiceOpenedOnThread() {
        cancel(voiceTimer);
        voiceTimer = null;
        if (listening) {
            return; // дубль-ответ ТВ на повторный START_VOICE — сессия уже открыта
        }
        if (!voiceRequested) {
            endVoice(); // пользователь успел передумать
            return;
        }
        voiceRequested = false;
        listening = true;
        listener.onVoiceStarted();
    }

    /** ТВ закрыл наш микрофон сам: распознал конец фразы или не дождался звука. */
    protected final void voiceClosed() {
        onThread(this::voiceClosedOnThread);
    }

    protected final void voiceClosedOnThread() {
        cancel(voiceTimer);
        voiceTimer = null;
        boolean was = voiceRequested || listening;
        voiceRequested = false;
        listening = false;
        if (was) listener.onVoiceStopped();
    }

    /** ТВ открыл поле ввода (payload SHOWIME; null — общий запрос без сведений о поле). */
    protected final void imeShown(ImeInfo info) {
        onThread(() -> listener.onShowIme(info));
    }

    /** ТВ закрыл поле ввода. */
    protected final void imeHidden() {
        onThread(listener::onHideIme);
    }

    /** Выполнить на потоке объекта, в порядке вызова. */
    protected final void onThread(Runnable task) {
        if (!executor.isShutdown()) {
            executor.execute(() -> guarded(task));
        }
    }

    private void guarded(Runnable task) {
        try {
            task.run();
        } catch (RuntimeException e) {
            log.log("Remote task failed: " + e);
        }
    }

    private void setState(State value, String reason) {
        state = value;
        detail = reason == null ? "" : reason;
        if (value != State.RECONNECTING) {
            reconnectInSeconds = 0;
        }
        log.log("state " + value + (detail.isEmpty() ? "" : " (" + detail + ")"));
        listener.onState(value, detail);
    }

    private static void cancel(ScheduledFuture<?> timer) {
        if (timer != null) {
            timer.cancel(false);
        }
    }

    // ------------------------------------------------------------------ что реализует протокол

    /** Экран пульта сейчас на переднем плане; протокол учитывает это при открытии канала. */
    protected final boolean isActive() {
        return active;
    }

    /** Открыть канал управления (одна попытка). Исход: ready / rejected / linkLost / pairingNeeded. */
    protected abstract void openLink();

    /** Разорвать канал управления; события прежнего канала больше не нужны. */
    protected abstract void closeLink();

    /** Сопряжение (у v1 — порт управления + 1); блокирует, пока {@code code} не вернёт код. */
    protected abstract void runPairing(PinSupplier code) throws Exception;

    /** Прервать идущее {@link #runPairing}. По умолчанию нечего прерывать. */
    protected void abortPairing() {
    }

    /** KEYEVENT с action = {@link #ACTION_DOWN} / {@link #ACTION_UP}. */
    protected abstract void sendKey(int action, int keyCode);

    protected abstract void sendMotion(int action, int[] pointerIds, Touch... touches);

    protected abstract void sendCommitText(String text, int newCursorPosition);

    protected abstract void sendSetComposingText(String text, int newCursorPosition);

    protected abstract void sendEditorAction(int action);

    protected abstract void sendDeleteSurroundingText(int beforeLength, int afterLength);

    protected abstract void sendFinishComposingText();

    /** Попросить ТВ открыть наш микрофон; ответ придёт через voiceOpened / voiceClosed. */
    protected abstract void requestVoice();

    /** Отмена до ответа ТВ. Некоторые протоколы держат запрос до явного отказа. */
    protected void cancelVoiceRequest() { }

    /** Звук в формате {@link #voiceFormat()}. */
    protected abstract void sendVoiceOnLink(byte[] pcm);

    /** Сообщить ТВ, что звук закончен. */
    protected abstract void endVoice();

    /** Применить активность пульта к открытому каналу (v1 шлёт INTERACTIVE). */
    protected abstract void linkActive(boolean active);
}
