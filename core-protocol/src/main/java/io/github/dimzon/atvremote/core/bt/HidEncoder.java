/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.bt;

/** Кодирование HID-репортов по Report Map из {@link HidReportMap}. */
public final class HidEncoder {
    private HidEncoder() {
    }

    public static final byte[] KEYBOARD_NONE = {0x00, 0x00};
    public static final byte[] CONSUMER_NONE = {0x00, 0x00};
    public static final byte[] MOUSE_NONE = {0x00, 0x00, 0x00, 0x00};

    /** Keyboard report: [modifier, keyUsage]. */
    public static byte[] keyboard(int modifier, int keyUsage) {
        return new byte[]{(byte) modifier, (byte) keyUsage};
    }

    public static byte[] keyboard(int keyUsage) {
        return keyboard(0, keyUsage);
    }

    /** Consumer report: 16-bit usage little-endian (как в дескрипторе и оригинале BtRemote). */
    public static byte[] consumer(int usage) {
        return new byte[]{(byte) (usage & 0xFF), (byte) ((usage >>> 8) & 0xFF)};
    }

    /** Mouse report: [buttons, dx, dy, wheel]; оси — знаковые 8-битные, клампятся в -127..127. */
    public static byte[] mouse(int buttons, int dx, int dy, int wheel) {
        return new byte[]{
                (byte) (buttons & 0x07),
                (byte) clampAxis(dx),
                (byte) clampAxis(dy),
                (byte) clampAxis(wheel)
        };
    }

    public static int clampAxis(int value) {
        if (value > 127) {
            return 127;
        }
        if (value < -127) {
            return -127;
        }
        return value;
    }
}
