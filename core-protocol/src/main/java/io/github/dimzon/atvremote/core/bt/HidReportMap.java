/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.bt;

/**
 * HID Report Map композитного устройства: keyboard (ID 1), Consumer Control (ID 2), Mouse (ID 3).
 * Формат проверен на Android TV в оригинале BtRemote (Atharok/BtRemote, GPLv3) и в его
 * форках, работающих с ПК.
 */
public final class HidReportMap {
    private HidReportMap() {
    }

    public static final int REPORT_ID_KEYBOARD = 0x01;
    public static final int REPORT_ID_CONSUMER = 0x02;
    public static final int REPORT_ID_MOUSE = 0x03;

    public static final byte[] DESCRIPTOR = {
            // Remote Control (Consumer Control)
            0x05, 0x0C,                     // Usage Page (Consumer Devices)
            0x09, 0x01,                     // Usage (Consumer Control)
            (byte) 0xA1, 0x01,              // Collection (Application)
            (byte) 0x85, REPORT_ID_CONSUMER,       //   Report ID (2)
            0x19, 0x00,                     //   Usage Minimum (Unassigned)
            0x2A, (byte) 0xFF, 0x03,        //   Usage Maximum (1023)
            0x75, 0x10,                     //   Report Size (16)
            (byte) 0x95, 0x01,                     //   Report Count (1)
            0x15, 0x00,                     //   Logical Minimum (0)
            0x26, (byte) 0xFF, 0x03,        //   Logical Maximum (1023)
            (byte) 0x81, 0x00,              //   Input (Data,Array,Absolute)
            (byte) 0xC0,                    // End Collection

            // Keyboard
            0x05, 0x01,                     // Usage Page (Generic Desktop)
            0x09, 0x06,                     // Usage (Keyboard)
            (byte) 0xA1, 0x01,              // Collection (Application)
            (byte) 0x85, REPORT_ID_KEYBOARD,       //   Report ID (1)
            0x05, 0x07,                     //   Usage Page (Keyboard Key Codes)
            0x19, (byte) 0xE0,              //   Usage Minimum (224)
            0x29, (byte) 0xE7,              //   Usage Maximum (231)
            0x15, 0x00,                     //   Logical Minimum (0)
            0x25, 0x01,                     //   Logical Maximum (1)
            0x75, 0x01,                     //   Report Size (1)
            (byte) 0x95, 0x08,                     //   Report Count (8)
            (byte) 0x81, 0x02,              //   Input (Data,Variable,Absolute)
            0x75, 0x08,                     //   Report Size (8)
            (byte) 0x95, 0x01,                     //   Report Count (1)
            0x15, 0x00,                     //   Logical Minimum (0)
            0x26, (byte) 0xFF, 0x00,        //   Logical Maximum (255)
            0x05, 0x07,                     //   Usage Page (Keyboard Key Codes)
            0x19, 0x00,                     //   Usage Minimum (0)
            0x29, (byte) 0xFF,              //   Usage Maximum (255)
            (byte) 0x81, 0x00,              //   Input (Data,Array,Absolute)
            (byte) 0xC0,                    // End Collection

            // Mouse
            0x05, 0x01,                     // Usage Page (Generic Desktop)
            0x09, 0x02,                     // Usage (Mouse)
            (byte) 0xA1, 0x01,              // Collection (Application)
            (byte) 0x85, REPORT_ID_MOUSE,          //   Report ID (3)
            0x09, 0x01,                     //   Usage (Pointer)
            (byte) 0xA1, 0x00,              //   Collection (Physical)
            0x05, 0x09,                     //     Usage Page (Button)
            0x19, 0x01,                     //     Usage Minimum (1)
            0x29, 0x03,                     //     Usage Maximum (3)
            0x15, 0x00,                     //     Logical Minimum (0)
            0x25, 0x01,                     //     Logical Maximum (1)
            0x75, 0x01,                     //     Report Size (1)
            (byte) 0x95, 0x03,                     //     Report Count (3)
            (byte) 0x81, 0x02,              //     Input (Data,Variable,Absolute)
            0x75, 0x05,                     //     Report Size (5)
            (byte) 0x95, 0x01,                     //     Report Count (1)
            (byte) 0x81, 0x01,              //     Input (Constant,Array,Absolute)
            0x05, 0x01,                     //     Usage Page (Generic Desktop)
            0x09, 0x30,                     //     Usage (X)
            0x09, 0x31,                     //     Usage (Y)
            0x09, 0x38,                     //     Usage (Wheel)
            0x15, (byte) 0x81,              //     Logical Minimum (-127)
            0x25, 0x7F,                     //     Logical Maximum (127)
            0x75, 0x08,                     //     Report Size (8)
            (byte) 0x95, 0x03,                     //     Report Count (3)
            (byte) 0x81, 0x06,              //     Input (Data,Variable,Relative)
            (byte) 0xC0,                    //   End Collection
            (byte) 0xC0                     // End Collection
    };
}
