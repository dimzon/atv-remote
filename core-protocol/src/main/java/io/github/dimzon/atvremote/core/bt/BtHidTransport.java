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
}
