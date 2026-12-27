/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.bt;

/** Константы HID Usage Page: Keyboard/Keypad (0x07) и Consumer (0x0C). */
public final class HidUsages {
    private HidUsages() {
    }

    // ---- Keyboard/Keypad page (0x07), usage IDs ----

    public static final int KEY_A = 0x04;
    public static final int KEY_B = 0x05;
    public static final int KEY_C = 0x06;
    public static final int KEY_D = 0x07;
    public static final int KEY_E = 0x08;
    public static final int KEY_F = 0x09;
    public static final int KEY_G = 0x0A;
    public static final int KEY_H = 0x0B;
    public static final int KEY_I = 0x0C;
    public static final int KEY_J = 0x0D;
    public static final int KEY_K = 0x0E;
    public static final int KEY_L = 0x0F;
    public static final int KEY_M = 0x10;
    public static final int KEY_N = 0x11;
    public static final int KEY_O = 0x12;
    public static final int KEY_P = 0x13;
    public static final int KEY_Q = 0x14;
    public static final int KEY_R = 0x15;
    public static final int KEY_S = 0x16;
    public static final int KEY_T = 0x17;
    public static final int KEY_U = 0x18;
    public static final int KEY_V = 0x19;
    public static final int KEY_W = 0x1A;
    public static final int KEY_X = 0x1B;
    public static final int KEY_Y = 0x1C;
    public static final int KEY_Z = 0x1D;

    public static final int KEY_1 = 0x1E;
    public static final int KEY_2 = 0x1F;
    public static final int KEY_3 = 0x20;
    public static final int KEY_4 = 0x21;
    public static final int KEY_5 = 0x22;
    public static final int KEY_6 = 0x23;
    public static final int KEY_7 = 0x24;
    public static final int KEY_8 = 0x25;
    public static final int KEY_9 = 0x26;
    public static final int KEY_0 = 0x27;

    public static final int KEY_ENTER = 0x28;
    public static final int KEY_ESCAPE = 0x29;
    public static final int KEY_BACKSPACE = 0x2A;
    public static final int KEY_TAB = 0x2B;
    public static final int KEY_SPACE = 0x2C;
    public static final int KEY_MINUS = 0x2D;
    public static final int KEY_EQUAL = 0x2E;
    public static final int KEY_LEFT_BRACKET = 0x2F;
    public static final int KEY_RIGHT_BRACKET = 0x30;
    public static final int KEY_BACKSLASH = 0x31;
    public static final int KEY_SEMICOLON = 0x33;
    public static final int KEY_APOSTROPHE = 0x34;
    public static final int KEY_GRAVE = 0x35;
    public static final int KEY_COMMA = 0x36;
    public static final int KEY_DOT = 0x37;
    public static final int KEY_SLASH = 0x38;

    public static final int KEY_F1 = 0x3A;
    public static final int KEY_F2 = 0x3B;
    public static final int KEY_F3 = 0x3C;
    public static final int KEY_F4 = 0x3D;
    public static final int KEY_F5 = 0x3E;
    public static final int KEY_F6 = 0x3F;
    public static final int KEY_F7 = 0x40;
    public static final int KEY_F8 = 0x41;
    public static final int KEY_F9 = 0x42;
    public static final int KEY_F10 = 0x43;
    public static final int KEY_F11 = 0x44;
    public static final int KEY_F12 = 0x45;

    public static final int KEY_PRINT_SCREEN = 0x46;
    public static final int KEY_HOME = 0x4A;
    public static final int KEY_PAGE_UP = 0x4B;
    public static final int KEY_DELETE = 0x4C;
    public static final int KEY_END = 0x4D;
    public static final int KEY_PAGE_DOWN = 0x4E;
    public static final int KEY_RIGHT = 0x4F;
    public static final int KEY_LEFT = 0x50;
    public static final int KEY_DOWN = 0x51;
    public static final int KEY_UP = 0x52;
    public static final int KEY_APPLICATION = 0x65;

    // ---- Keyboard modifiers (bitmask в байте модификаторов) ----

    public static final int MOD_LEFT_CTRL = 0x01;
    public static final int MOD_LEFT_SHIFT = 0x02;
    public static final int MOD_LEFT_ALT = 0x04;
    public static final int MOD_LEFT_GUI = 0x08;

    // ---- Consumer page (0x0C), usage IDs ----

    public static final int CONSUMER_POWER = 0x0030;
    public static final int CONSUMER_MENU = 0x0040;
    public static final int CONSUMER_PICK = 0x0041;
    public static final int CONSUMER_UP = 0x0042;
    public static final int CONSUMER_DOWN = 0x0043;
    public static final int CONSUMER_LEFT = 0x0044;
    public static final int CONSUMER_RIGHT = 0x0045;
    public static final int CONSUMER_BRIGHTNESS_UP = 0x006F;
    public static final int CONSUMER_BRIGHTNESS_DOWN = 0x0070;
    public static final int CONSUMER_CHANNEL_UP = 0x009C;
    public static final int CONSUMER_CHANNEL_DOWN = 0x009D;
    public static final int CONSUMER_PLAY = 0x00B0;
    public static final int CONSUMER_PAUSE = 0x00B1;
    public static final int CONSUMER_FAST_FORWARD = 0x00B3;
    public static final int CONSUMER_REWIND = 0x00B4;
    public static final int CONSUMER_NEXT = 0x00B5;
    public static final int CONSUMER_PREVIOUS = 0x00B6;
    public static final int CONSUMER_STOP = 0x00B7;
    public static final int CONSUMER_REPEAT = 0x00BC;
    public static final int CONSUMER_PLAY_PAUSE = 0x00CD;
    public static final int CONSUMER_VOICE_COMMAND = 0x00CF;
    public static final int CONSUMER_MUTE = 0x00E2;
    public static final int CONSUMER_VOLUME_UP = 0x00E9;
    public static final int CONSUMER_VOLUME_DOWN = 0x00EA;
    public static final int CONSUMER_AC_SEARCH = 0x0221;
    public static final int CONSUMER_AC_HOME = 0x0223;
    public static final int CONSUMER_AC_BACK = 0x0224;
}
