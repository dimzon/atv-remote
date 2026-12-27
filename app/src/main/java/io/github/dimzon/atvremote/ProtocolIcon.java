/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import io.github.dimzon.atvremote.core.RemoteTV;

/**
 * Иконка протокола — один источник правды для списка ТВ и шапки пульта.
 *
 * <p>Знак на строке устройства сразу говорит, по какому протоколу идёт работа,
 * поэтому одна и та же иконка нужна в двух местах: в «Подключении» и в шапке
 * пульта (там видно, к какому ТВ подключены сейчас).
 */
public final class ProtocolIcon {

    private ProtocolIcon() {
    }

    /** @param protocol значение {@link Device#protocol}; null и неизвестные дают v1. */
    public static int of(String protocol) {
        if ("v2".equals(protocol)) {
            return R.drawable.ic_proto_v2;
        }
        if ("ugoos".equals(protocol)) {
            return R.drawable.ic_proto_ugoog;
        }
        if ("cetus".equals(protocol)) {
            return R.drawable.ic_proto_cetus;
        }
        if ("zank".equals(protocol)) {
            return R.drawable.ic_proto_zank;
        }
        if ("adb".equals(protocol)) {
            return R.drawable.ic_proto_adb;
        }
        if ("droidmote".equals(protocol)) {
            return R.drawable.ic_proto_droidmote;
        }
        if ("tvqa".equals(protocol)) {
            return R.drawable.ic_proto_tvqa;
        }
        if (RemoteTV.isBluetooth(protocol)) {
            return R.drawable.ic_proto_bt;
        }
        return R.drawable.ic_proto_v1;
    }
}
