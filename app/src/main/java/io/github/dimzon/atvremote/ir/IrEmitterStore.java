/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ir;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import java.util.ArrayList;
import java.util.List;

/**
 * Хранилище сетевых ИК-излучателей: отдельная БД atv-ir-emitters.db v1.
 *
 * <p>Схема фиксирована: name, type и json. Все поля конкретного протокола
 * (включая новые для Broadlink/Bluetooth/HTTP) живут в json с полем версии "v".
 * Существующая atv-ir.db (пульты/сигналы) не меняется, миграций нет.
 *
 * <p>uid = 0 зарезервирован для встроенного телефонного излучателя.
 */
public final class IrEmitterStore {
    private static final String DB_NAME = "atv-ir-emitters.db";
    private static final int VERSION = 1;
    private static final String TABLE = "emitters";
    private static final String BINDINGS = "bindings";

    private final SQLiteOpenHelper helper;

    public IrEmitterStore(Context context) {
        helper = new SQLiteOpenHelper(context.getApplicationContext(), DB_NAME, null, VERSION) {
            @Override
            public void onCreate(SQLiteDatabase db) {
                db.execSQL("CREATE TABLE " + TABLE + " ("
                        + "uid INTEGER PRIMARY KEY AUTOINCREMENT,"
                        + "name TEXT NOT NULL,"
                        + "type TEXT NOT NULL,"
                        + "json TEXT NOT NULL)");
                db.execSQL("CREATE TABLE " + BINDINGS + " ("
                        + "remote_uid TEXT PRIMARY KEY,"
                        + "emitter_id INTEGER NOT NULL)");
            }

            @Override
            public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
                // Схема фиксирована; версия конфига живёт внутри json, миграций SQL нет.
            }
        };
    }

    public List<IrEmitterRecord> list() {
        List<IrEmitterRecord> out = new ArrayList<>();
        SQLiteDatabase db = helper.getReadableDatabase();
        try (Cursor c = db.query(TABLE,
                new String[]{"uid", "name", "type", "json"},
                null, null, null, null, "name COLLATE NOCASE, uid")) {
            while (c.moveToNext()) {
                out.add(new IrEmitterRecord(c.getLong(0), c.getString(1),
                        c.getString(2), c.getString(3)));
            }
        }
        return out;
    }

    public IrEmitterRecord get(long uid) {
        SQLiteDatabase db = helper.getReadableDatabase();
        try (Cursor c = db.query(TABLE,
                new String[]{"uid", "name", "type", "json"},
                "uid=?", new String[]{Long.toString(uid)}, null, null, null)) {
            return c.moveToFirst()
                    ? new IrEmitterRecord(c.getLong(0), c.getString(1),
                            c.getString(2), c.getString(3)) : null;
        }
    }

    public long insert(String name, String type, String json) {
        ContentValues v = values(name, type, json);
        SQLiteDatabase db = helper.getWritableDatabase();
        return db.insert(TABLE, null, v);
    }

    public boolean update(long uid, String name, String type, String json) {
        ContentValues v = values(name, type, json);
        SQLiteDatabase db = helper.getWritableDatabase();
        return db.update(TABLE, v, "uid=?", new String[]{Long.toString(uid)}) > 0;
    }

    public void delete(long uid) {
        SQLiteDatabase db = helper.getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete(TABLE, "uid=?", new String[]{Long.toString(uid)});
            db.delete(BINDINGS, "emitter_id=?", new String[]{Long.toString(uid)});
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    /** Привязка излучателя к пульту (пока не используется UI, заложена на будущее). */
    public long binding(String remoteUid) {
        if (remoteUid == null) {
            return IrEmitterRecord.PHONE_ID;
        }
        SQLiteDatabase db = helper.getReadableDatabase();
        try (Cursor c = db.query(BINDINGS, new String[]{"emitter_id"},
                "remote_uid=?", new String[]{remoteUid}, null, null, null)) {
            return c.moveToFirst() ? c.getLong(0) : IrEmitterRecord.PHONE_ID;
        }
    }

    public void setBinding(String remoteUid, long emitterId) {
        if (remoteUid == null) {
            return;
        }
        ContentValues v = new ContentValues();
        v.put("remote_uid", remoteUid);
        v.put("emitter_id", emitterId);
        SQLiteDatabase db = helper.getWritableDatabase();
        db.insertWithOnConflict(BINDINGS, null, v, SQLiteDatabase.CONFLICT_REPLACE);
    }

    public void clearBinding(String remoteUid) {
        if (remoteUid == null) {
            return;
        }
        SQLiteDatabase db = helper.getWritableDatabase();
        db.delete(BINDINGS, "remote_uid=?", new String[]{remoteUid});
    }

    private static ContentValues values(String name, String type, String json) {
        ContentValues v = new ContentValues();
        v.put("name", name == null ? "" : name.trim());
        v.put("type", type == null ? "" : type);
        v.put("json", json == null ? "{}" : json);
        return v;
    }
}
