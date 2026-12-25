/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

/** Typed errors shared by .pstr archive readers/writers and import validation. */
public final class IrArchiveException extends Exception {
    public enum Reason {
        /** Valid ZIP/JSON but not an archive of this application. */
        NOT_OURS,
        /** Archive was written by a newer app with schemaVersion > current. */
        NEWER_VERSION,
        CORRUPT,
        TOO_BIG,
        LIMIT,
        EMPTY,
        /** Emitter driver type is not registered in this app version. */
        UNSUPPORTED_DRIVER,
        /** Emitter config is damaged, incomplete or rejected by its driver. */
        INVALID_CONFIG
    }

    public final Reason reason;

    public IrArchiveException(Reason reason) {
        super(reason.name());
        this.reason = reason;
    }

    public IrArchiveException(Reason reason, Throwable cause) {
        super(reason.name(), cause);
        this.reason = reason;
    }
}
