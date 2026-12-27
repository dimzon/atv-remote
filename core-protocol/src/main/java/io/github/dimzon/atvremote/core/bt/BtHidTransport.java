/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.bt;

/**
 * Канал Bluetooth HID Device для {@code RemoteTvBtHid}. В JVM-тестах подменяется фейком;
 * Android-реализация — {@code AndroidBtHidTransport} в app-модуле.
 */
public interface BtHidTransport {

    interface Callback {
        /** HID-профиль зарегистрирован и связь с устройством установлена. */
        void onConnected();

        /** Связь с устройством потеряна (не терминальная ошибка — ядро переподключится). */
        void onDisconnected(String reason);

        /** Терминальная ошибка: адаптер выключен, нет разрешения, устройство не сопряжено и т. п. */
        void onFailed(String reason);
    }

    /**
     * Зарегистрировать HID-профиль (если ещё не зарегистрирован) и подключиться к устройству.
     *
     * @return false, если запуск невозможен прямо сейчас (якорь: будет вызван onFailed/rejected)
     */
    boolean connect(String address, Callback callback);

    /** Разорвать связь с текущим устройством и забыть колбэк. */
    void disconnect();

    /** Отправить HID-репорт. Безопасно вызывать с любого потока. */
    boolean sendReport(int reportId, byte[] data);

    // ---- Голос: ATVV, при наличии Classic также Android TV Remote v1 ----

    /** Неподключённый RFCOMM-сокет только для текущей сопряжённой Classic-цели. */
    default RfcommVoice.Socket voiceSocket() { return null; }

    interface VoiceCallback {
        /** Хост открыл микрофон (прислал MIC_OPEN) — можно слать PCM в sendVoicePcm. */
        void onVoiceOpened();

        /** Хост закрыл микрофон (MIC_CLOSE) или сессия оборвалась. */
        void onVoiceClosed();
    }

    default boolean supportsVoice() {
        return false;
    }

    default void setVoiceCallback(VoiceCallback callback) {
    }

    /** Попросить ассистента на хосте открыть микрофон (START_SEARCH). */
    default boolean requestVoice() {
        return false;
    }

    /** Порция PCM16 LE 8кГц моно; транспорт кодирует и отправляет по ATVV. */
    default boolean sendVoicePcm(byte[] pcm) {
        return false;
    }

    /** Завершить голосовую сессию (хост закрыл микрофон / отмена). */
    default void finishVoice() {
    }
}
