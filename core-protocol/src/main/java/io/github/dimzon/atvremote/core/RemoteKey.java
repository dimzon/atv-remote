/*
 * ATV Remote — собственный пульт для ТВ-боксов Android TV.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

/**
 * Семантические клавиши пульта: UI и тесты оперируют enum, маппинг в Android keyCode —
 * внутреннее дело (протоколы переводят дальше по-своему: ADB — `input keyevent`,
 * DroidMote — Linux-коды, Cetus/Zank — свои команды).
 */
public enum RemoteKey {
    BACK(4),
    HOME(3),
    POWER(26),
    MENU(82),
    SEARCH(84),
    ASSIST(219),
    DPAD_UP(19),
    DPAD_DOWN(20),
    DPAD_LEFT(21),
    DPAD_RIGHT(22),
    DPAD_CENTER(23),
    ENTER(66),
    BACKSPACE(67),
    VOLUME_UP(24),
    VOLUME_DOWN(25),
    MUTE(164),
    MEDIA_PLAY_PAUSE(85),
    MEDIA_STOP(86),
    MEDIA_NEXT(87),
    MEDIA_PREVIOUS(88),
    MEDIA_REWIND(89),
    MEDIA_FAST_FORWARD(90),
    MEDIA_PLAY(126),
    MEDIA_PAUSE(127),
    CHANNEL_UP(166),
    CHANNEL_DOWN(167),
    GUIDE(172),
    INFO(165),
    SETTINGS(176),
    TV_INPUT(178),
    ESCAPE(111),
    FORWARD_DELETE(112),
    MOVE_HOME(122),
    MOVE_END(123),
    PAGE_UP(92),
    PAGE_DOWN(93),
    NUM_0(7),
    NUM_1(8),
    NUM_2(9),
    NUM_3(10),
    NUM_4(11),
    NUM_5(12),
    NUM_6(13),
    NUM_7(14),
    NUM_8(15),
    NUM_9(16);

    /** Android keyCode (android.view.KeyEvent) — проводной эквивалент для протоколов. */
    public final int androidCode;

    RemoteKey(int androidCode) {
        this.androidCode = androidCode;
    }

    /** Enum по Android-коду; null — такой клавиши в семантической модели нет. */
    public static RemoteKey fromAndroidCode(int androidCode) {
        for (RemoteKey key : values()) {
            if (key.androidCode == androidCode) {
                return key;
            }
        }
        return null;
    }
}
