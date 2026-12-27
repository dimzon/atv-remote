/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.bt;

import java.util.ArrayList;
import java.util.List;

/** Текст → последовательность HID-нажатий клавиатуры (US-раскладка, ASCII). */
public final class HidTextEncoder {
    private HidTextEncoder() {
    }

    /** Символы вне ASCII/US-раскладки пропускаются. CRLF считается одним Enter. */
    public static List<HidBinding> encode(CharSequence text) {
        List<HidBinding> result = new ArrayList<>();
        if (text == null) {
            return result;
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') {
                // CRLF: отправим один Enter на следующем символе.
                continue;
            }
            HidBinding binding = forChar(c);
            if (binding != null) {
                result.add(binding);
            }
        }
        return result;
    }

    public static HidBinding forChar(char c) {
        if (c == '\r' || c == '\n') {
            return HidBinding.keyboard(HidUsages.KEY_ENTER);
        }
        if (c == '\b') {
            return HidBinding.keyboard(HidUsages.KEY_BACKSPACE);
        }
        if (c == '\t') {
            return HidBinding.keyboard(HidUsages.KEY_TAB);
        }
        if (c < 0x20 || c > 0x7E) {
            return null;
        }
        if (c >= 'a' && c <= 'z') {
            return HidBinding.keyboard(HidUsages.KEY_A + (c - 'a'));
        }
        if (c >= 'A' && c <= 'Z') {
            return HidBinding.keyboard(HidUsages.MOD_LEFT_SHIFT,
                    HidUsages.KEY_A + (c - 'A'));
        }
        if (c >= '1' && c <= '9') {
            return HidBinding.keyboard(HidUsages.KEY_1 + (c - '1'));
        }
        if (c == '0') {
            return HidBinding.keyboard(HidUsages.KEY_0);
        }
        switch (c) {
            case ' ':
                return HidBinding.keyboard(HidUsages.KEY_SPACE);
            case '!':
                return HidBinding.keyboard(HidUsages.MOD_LEFT_SHIFT, HidUsages.KEY_1);
            case '@':
                return HidBinding.keyboard(HidUsages.MOD_LEFT_SHIFT, HidUsages.KEY_2);
            case '#':
                return HidBinding.keyboard(HidUsages.MOD_LEFT_SHIFT, HidUsages.KEY_3);
            case '$':
                return HidBinding.keyboard(HidUsages.MOD_LEFT_SHIFT, HidUsages.KEY_4);
            case '%':
                return HidBinding.keyboard(HidUsages.MOD_LEFT_SHIFT, HidUsages.KEY_5);
            case '^':
                return HidBinding.keyboard(HidUsages.MOD_LEFT_SHIFT, HidUsages.KEY_6);
            case '&':
                return HidBinding.keyboard(HidUsages.MOD_LEFT_SHIFT, HidUsages.KEY_7);
            case '*':
                return HidBinding.keyboard(HidUsages.MOD_LEFT_SHIFT, HidUsages.KEY_8);
            case '(':
                return HidBinding.keyboard(HidUsages.MOD_LEFT_SHIFT, HidUsages.KEY_9);
            case ')':
                return HidBinding.keyboard(HidUsages.MOD_LEFT_SHIFT, HidUsages.KEY_0);
            case '-':
                return HidBinding.keyboard(HidUsages.KEY_MINUS);
            case '_':
                return HidBinding.keyboard(HidUsages.MOD_LEFT_SHIFT, HidUsages.KEY_MINUS);
            case '=':
                return HidBinding.keyboard(HidUsages.KEY_EQUAL);
            case '+':
                return HidBinding.keyboard(HidUsages.MOD_LEFT_SHIFT, HidUsages.KEY_EQUAL);
            case '[':
                return HidBinding.keyboard(HidUsages.KEY_LEFT_BRACKET);
            case '{':
                return HidBinding.keyboard(HidUsages.MOD_LEFT_SHIFT, HidUsages.KEY_LEFT_BRACKET);
            case ']':
                return HidBinding.keyboard(HidUsages.KEY_RIGHT_BRACKET);
            case '}':
                return HidBinding.keyboard(HidUsages.MOD_LEFT_SHIFT, HidUsages.KEY_RIGHT_BRACKET);
            case '\\':
                return HidBinding.keyboard(HidUsages.KEY_BACKSLASH);
            case '|':
                return HidBinding.keyboard(HidUsages.MOD_LEFT_SHIFT, HidUsages.KEY_BACKSLASH);
            case ';':
                return HidBinding.keyboard(HidUsages.KEY_SEMICOLON);
            case ':':
                return HidBinding.keyboard(HidUsages.MOD_LEFT_SHIFT, HidUsages.KEY_SEMICOLON);
            case '\'':
                return HidBinding.keyboard(HidUsages.KEY_APOSTROPHE);
            case '"':
                return HidBinding.keyboard(HidUsages.MOD_LEFT_SHIFT, HidUsages.KEY_APOSTROPHE);
            case '`':
                return HidBinding.keyboard(HidUsages.KEY_GRAVE);
            case '~':
                return HidBinding.keyboard(HidUsages.MOD_LEFT_SHIFT, HidUsages.KEY_GRAVE);
            case ',':
                return HidBinding.keyboard(HidUsages.KEY_COMMA);
            case '<':
                return HidBinding.keyboard(HidUsages.MOD_LEFT_SHIFT, HidUsages.KEY_COMMA);
            case '.':
                return HidBinding.keyboard(HidUsages.KEY_DOT);
            case '>':
                return HidBinding.keyboard(HidUsages.MOD_LEFT_SHIFT, HidUsages.KEY_DOT);
            case '/':
                return HidBinding.keyboard(HidUsages.KEY_SLASH);
            case '?':
                return HidBinding.keyboard(HidUsages.MOD_LEFT_SHIFT, HidUsages.KEY_SLASH);
            default:
                return null;
        }
    }
}
