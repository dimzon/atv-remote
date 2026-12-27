/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.bt;

/**
 * Профиль цели: от него зависит маппинг кнопок, не имеющих единого HID-эквивалента
 * (D-pad, OK, Home, Back, Menu). Медиа/громкость/цифры/текст одинаковы везде.
 */
public enum BtProfile {
    /** Android TV / Google TV: consumer-коды навигации, как в оригинале BtRemote. */
    ANDROID_TV("android_tv"),
    /** ПК/ноутбуки/телефоны: стрелки и Enter/Escape как обычная клавиатура. */
    UNIVERSAL("universal");

    public final String id;

    BtProfile(String id) {
        this.id = id;
    }

    public static BtProfile fromId(String id) {
        if (UNIVERSAL.id.equals(id)) {
            return UNIVERSAL;
        }
        if (ANDROID_TV.id.equals(id)) {
            return ANDROID_TV;
        }
        return ANDROID_TV;
    }
}
