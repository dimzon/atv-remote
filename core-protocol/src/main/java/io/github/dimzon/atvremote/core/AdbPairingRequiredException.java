/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import java.io.IOException;

/** ADB устройство не доверяет нашему ключу: нужен pairing (диалог RSA или 6-значный код). */
public final class AdbPairingRequiredException extends IOException {
    private final boolean tls;

    public AdbPairingRequiredException(String message, Throwable cause) {
        this(message, cause, false);
    }

    public AdbPairingRequiredException(String message, Throwable cause, boolean tls) {
        super(message, cause);
        this.tls = tls;
    }

    public boolean isTls() {
        return tls;
    }
}
