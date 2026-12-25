/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ir;

/**
 * Реестровая фабрика протокола. {@link #fromJson(String)} возвращает настроенный
 * экземпляр драйвера (TweakedDriver), который уже производит полиморфные продукты.
 */
public interface IrDriverFactory {
    /** Ключ в колонке emitters.type. */
    String type();

    /** Заголовок типа в R.string (все 4 локали). */
    int labelRes();

    ConfiguredIrDriver fromJson(String json);

    ConfiguredIrDriver createDefault();

    /** Канонический JSON с дефолтами и полем "v". */
    String normalizeJson(String json);

    /** Безопасная короткая подпись для списка (без ключей и токенов). */
    String summary(String json);

    /** Проверка полноты нормализованного JSON без сетевого I/O. */
    default boolean isComplete(String json) {
        return true;
    }

    /** Узнаёт то же физическое устройство (для дедупликации при повторном добавлении). */
    default boolean sameDevice(String a, String b) {
        return false;
    }
}
