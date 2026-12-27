/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import java.util.ArrayList;
import java.util.List;

/**
 * Одна строка = один известный адрес ТВ в конкретной сети. ТВ идентифицируется по отпечатку
 * сертификата, поэтому один и тот же телевизор может иметь несколько IPv4/IPv6-адресов.
 */
public final class DeviceRepository {
    private static final String DB = "atv-devices.db";
    private static final int VERSION = 3;
    private static final String TABLE = "devices";

    private final SQLiteOpenHelper helper;

    public DeviceRepository(Context context) {
        helper = new SQLiteOpenHelper(context, DB, null, VERSION) {
            @Override
            public void onCreate(SQLiteDatabase db) {
                db.execSQL("CREATE TABLE " + TABLE + " ("
                        + "_id INTEGER PRIMARY KEY AUTOINCREMENT,"
                        + "fingerprint TEXT NOT NULL,"
                        + "network_hash TEXT NOT NULL,"
                        + "name TEXT NOT NULL,"
                        + "host TEXT NOT NULL,"
                        + "port INTEGER NOT NULL,"
                        + "protocol TEXT NOT NULL,"
                        + "bt_profile TEXT NOT NULL DEFAULT 'android_tv',"
                        + "paired INTEGER NOT NULL,"
                        + "last_seen INTEGER NOT NULL,"
                        + "source TEXT NOT NULL,"
                        + "UNIQUE(fingerprint, network_hash, host, port))");
            }

            @Override
            public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
                if (oldVersion < 2) {
                    db.execSQL("ALTER TABLE " + TABLE
                            + " ADD COLUMN bt_profile TEXT NOT NULL DEFAULT 'android_tv'");
                }
                if (oldVersion < 3) {
                    // Classic и BLE могут иметь один MAC. uiKey уже содержит протокол.
                    db.execSQL("UPDATE " + TABLE + " SET fingerprint=protocol || ':' || upper(host)"
                            + " WHERE protocol IN ('bt','ble')");
                }
            }
        };
    }

    /**
     * Одна строка на ТВ (последний использованный адрес) в заданной сети; Bluetooth-устройства
     * не привязаны к сети и показываются всегда.
     */
    public List<Device> forNetwork(String networkHash) {
        String sql = "SELECT * FROM (SELECT * FROM " + TABLE
                + " WHERE network_hash=? OR protocol IN ('bt','ble','bt_atvv') "
                + "ORDER BY last_seen DESC) GROUP BY fingerprint ORDER BY name";
        return query(sql, new String[]{networkHash == null ? "" : networkHash});
    }

    public List<Device> all() {
        return query("SELECT * FROM " + TABLE + " ORDER BY name", null);
    }

    /** Все адреса одного ТВ — для попыток подключения по очереди. */
    public List<Device> addresses(String fingerprint) {
        return query("SELECT * FROM " + TABLE + " WHERE fingerprint=? ORDER BY last_seen DESC",
                new String[]{fingerprint});
    }

    public Device findByAddress(String networkHash, String host, int port) {
        List<Device> found = query("SELECT * FROM " + TABLE
                        + " WHERE network_hash=? AND host=? AND port=? LIMIT 1",
                new String[]{networkHash == null ? "" : networkHash, host, String.valueOf(port)});
        return found.isEmpty() ? null : found.get(0);
    }

    public Device findBluetooth(String protocol, String address) {
        List<Device> found = addresses(Device.bluetoothFingerprint(protocol, address));
        return found.isEmpty() ? null : found.get(0);
    }

    public void upsert(Device device) {
        if (device.host == null) {
            return;
        }
        if (device.isBluetooth()) {
            device.fingerprint = Device.bluetoothFingerprint(device.protocol, device.host);
            device.networkHash = "";
        }
        if (device.fingerprint == null) {
            device.fingerprint = ""; // кандидат, сертификат ещё не проверен
        }
        if (device.networkHash == null) {
            device.networkHash = "";
        }
        if (device.name == null) {
            device.name = device.host;
        }
        if (device.protocol == null) {
            device.protocol = "v1";
        }
        if (device.source == null) {
            device.source = "manual";
        }
        ContentValues v = new ContentValues();
        v.put("fingerprint", device.fingerprint);
        v.put("network_hash", device.networkHash);
        v.put("name", device.name);
        v.put("host", device.host);
        v.put("port", device.port);
        v.put("protocol", device.protocol);
        v.put("bt_profile", device.btProfile == null || device.btProfile.isEmpty()
                ? "android_tv" : device.btProfile);
        v.put("paired", device.paired ? 1 : 0);
        v.put("last_seen", device.lastSeen == 0 ? System.currentTimeMillis() : device.lastSeen);
        v.put("source", device.source);
        SQLiteDatabase db = helper.getWritableDatabase();
        db.beginTransaction();
        try {
            // Если адрес (или порт протокола) сменился у той же ТВ — старую строку удаляем.
            if (!device.fingerprint.isEmpty()) {
                db.delete(TABLE, "fingerprint=? AND network_hash=? AND (host<>? OR port<>?)",
                        new String[]{device.fingerprint, device.networkHash, device.host,
                                String.valueOf(device.port)});
            }
            db.insertWithOnConflict(TABLE, null, v, SQLiteDatabase.CONFLICT_REPLACE);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    /**
     * Удалить устаревшие записи того же устройства (host+protocol) с другим fingerprint:
     * старые ugoos-записи без serial иначе остаются второй строкой в списке.
     */
    public void removeStale(String host, String protocol, String fingerprint, String networkHash) {
        if (fingerprint == null || fingerprint.isEmpty()) {
            return;
        }
        SQLiteDatabase db = helper.getWritableDatabase();
        db.delete(TABLE, "host=? AND protocol=? AND network_hash=? AND fingerprint<>?",
                new String[]{host, protocol, networkHash, fingerprint});
    }

    public void remove(Device device) {
        SQLiteDatabase db = helper.getWritableDatabase();
        if (!device.fingerprint.isEmpty()) {
            db.delete(TABLE, "fingerprint=?", new String[]{device.fingerprint});
        } else {
            db.delete(TABLE, "_id=?", new String[]{String.valueOf(device.id)});
        }
    }

    public void touch(Device device) {
        SQLiteDatabase db = helper.getWritableDatabase();
        ContentValues v = new ContentValues();
        v.put("last_seen", System.currentTimeMillis());
        v.put("paired", device.paired ? 1 : 0);
        db.update(TABLE, v, "_id=?", new String[]{String.valueOf(device.id)});
    }

    /** Переименовать ТВ (alias) в списке устройств. */
    public boolean rename(Device device, String newName) {
        if (device == null || newName == null) {
            return false;
        }
        String name = newName.trim();
        if (name.isEmpty()) {
            return false;
        }
        ContentValues v = new ContentValues();
        v.put("name", name);
        SQLiteDatabase db = helper.getWritableDatabase();
        int updated;
        if (device.fingerprint != null && !device.fingerprint.isEmpty()) {
            updated = db.update(TABLE, v, "fingerprint=?",
                    new String[]{device.fingerprint});
        } else {
            updated = db.update(TABLE, v, "_id=?",
                    new String[]{String.valueOf(device.id)});
        }
        if (updated > 0) {
            device.name = name;
            return true;
        }
        return false;
    }

    private List<Device> query(String sql, String[] args) {
        List<Device> result = new ArrayList<>();
        SQLiteDatabase db = helper.getReadableDatabase();
        Cursor c = db.rawQuery(sql, args);
        try {
            while (c.moveToNext()) {
                Device d = new Device();
                d.id = c.getLong(c.getColumnIndexOrThrow("_id"));
                d.fingerprint = c.getString(c.getColumnIndexOrThrow("fingerprint"));
                d.networkHash = c.getString(c.getColumnIndexOrThrow("network_hash"));
                d.name = c.getString(c.getColumnIndexOrThrow("name"));
                d.host = c.getString(c.getColumnIndexOrThrow("host"));
                d.port = c.getInt(c.getColumnIndexOrThrow("port"));
                d.protocol = c.getString(c.getColumnIndexOrThrow("protocol"));
                d.btProfile = c.getString(c.getColumnIndexOrThrow("bt_profile"));
                d.paired = c.getInt(c.getColumnIndexOrThrow("paired")) != 0;
                d.lastSeen = c.getLong(c.getColumnIndexOrThrow("last_seen"));
                d.source = c.getString(c.getColumnIndexOrThrow("source"));
                result.add(d);
            }
        } finally {
            c.close();
        }
        return result;
    }
}
