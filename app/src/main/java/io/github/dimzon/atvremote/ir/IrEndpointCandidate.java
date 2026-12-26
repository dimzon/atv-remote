/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ir;

/**
 * Кандидат сетевого endpoint для узнавания уже сохранённого излучателя.
 *
 * <p>deviceId — стабильная идентичность (devId/MAC/серийник), если известна;
 * host/port/version/localKey — то, что удалось узнать из discovery, OpenAPI или
 * введено вручную. Пустые поля не затирают сохранённые значения.
 */
public final class IrEndpointCandidate {
    public final String deviceId;
    public final String host;
    public final int port;
    public final String version;
    public final String localKey;

    public IrEndpointCandidate(String deviceId, String host, int port,
                               String version, String localKey) {
        this.deviceId = trim(deviceId);
        this.host = trim(host);
        this.port = port;
        this.version = trim(version);
        this.localKey = trim(localKey);
    }

    public boolean hasDeviceId() {
        return !deviceId.isEmpty();
    }

    public boolean hasHost() {
        return !host.isEmpty();
    }

    public boolean hasLocalKey() {
        return localKey.length() == 16;
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }
}
