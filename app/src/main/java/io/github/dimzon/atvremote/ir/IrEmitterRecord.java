/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ir;

/** Одна запись таблицы emitters: name/type фиксированы, весь конфиг — в json. */
public final class IrEmitterRecord {
    public static final long PHONE_ID = 0L;

    public final long uid;
    public final String name;
    public final String type;
    public final String json;

    public IrEmitterRecord(long uid, String name, String type, String json) {
        this.uid = uid;
        this.name = name;
        this.type = type;
        this.json = json;
    }

    public String transportId() {
        return Long.toString(uid);
    }
}
