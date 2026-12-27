/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import io.github.dimzon.atvremote.core.RemoteTV;

/** Одна строка — один известный адрес ТВ. Одна ТВ = {@link #fingerprint}. */
public final class Device {
    public long id;
    public String name;
    public String host;
    public int port = 6466;
    /** Отпечаток сертификата ТВ — стабильная идентичность, не зависящая от адреса. */
    public String fingerprint;
    /** Ключ сети, в которой этот адрес актуален. */
    public String networkHash;
    public String protocol = "v1";
    /** Профиль цели для Bluetooth HID: android_tv / universal. */
    public String btProfile = "android_tv";
    public boolean paired;
    public long lastSeen;
    /** Откуда адрес найден: mdns / probe / scan / manual. */
    public String source;

    public Device() {
    }

    public Device(String name, String host, int port) {
        this.name = name;
        this.host = host;
        this.port = port;
    }

    /** Ключ адреса в таблице. */
    public String key() {
        return host + ":" + port;
    }

    /**
     * Ключ для UI/выбора: протокол важен, потому что v1 и v2 делят один host:port,
     * и без него галочка «текущий ТВ» загоралась бы сразу у обеих строк.
     */
    public String uiKey() {
        return host + ":" + port + ":" + (protocol == null ? "" : protocol);
    }

    /** Это Bluetooth HID-устройство (host — MAC, сеть не важна). */
    public boolean isBluetooth() {
        return RemoteTV.isBluetooth(protocol);
    }

    static String bluetoothFingerprint(String protocol, String address) {
        return protocol + ":" + address.toUpperCase(java.util.Locale.ROOT);
    }
}
