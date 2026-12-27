/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

/** Отображаемые имена протоколов (не переводятся: бренды/названия). */
public final class ProtocolNames {
    private ProtocolNames() {
    }

    public static String label(String protocol) {
        if ("ugoos".equals(protocol)) {
            return "Ugoos";
        }
        if ("cetus".equals(protocol)) {
            return "CetusPlay";
        }
        if ("zank".equals(protocol)) {
            return "Zank";
        }
        if ("adb".equals(protocol)) {
            return "ADB";
        }
        if ("droidmote".equals(protocol)) {
            return "DroidMote";
        }
        if ("tvqa".equals(protocol)) {
            return "tvQA";
        }
        if ("ble".equals(protocol)) {
            return "Bluetooth LE";
        }
        if ("bt_atvv".equals(protocol)) {
            return "Bluetooth Classic + Voice";
        }
        if ("bt".equals(protocol)) {
            return "Bluetooth";
        }
        return protocol == null ? "" : protocol;
    }
}
