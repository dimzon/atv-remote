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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Local self-contained storage for IR remotes.
 * Remotes saved from catalog/wizard are first stored as previews (saved=0)
 * and only appear in the main list after explicit "Save" (saved=1).
 */
public final class IrRemoteStore {
    private static final String DB_NAME = "atv-ir.db";
    private static final int DB_VERSION = 4;

    public static final class Summary {
        public final String uid;
        public final String name;
        public final String brand;
        public final String model;
        public final String deviceType;

        Summary(String uid, String name, String brand, String model, String deviceType) {
            this.uid = uid;
            this.name = name;
            this.brand = brand;
            this.model = model;
            this.deviceType = deviceType;
        }
    }

    private final Context context;
    private final Helper helper;

    public IrRemoteStore(Context context) {
        this.context = context.getApplicationContext();
        helper = new Helper(this.context);
    }

    public List<Summary> list() {
        List<Summary> out = new ArrayList<>();
        SQLiteDatabase db = helper.getReadableDatabase();
        try (Cursor c = db.query("ir_remotes",
                new String[]{"uid", "name", "brand", "model", "device_type"},
                "saved=1", null, null, null, "name COLLATE NOCASE, uid")) {
            while (c.moveToNext()) {
                out.add(new Summary(c.getString(0), c.getString(1), c.getString(2),
                        c.getString(3), c.getString(4)));
            }
        }
        return out;
    }

    public boolean isSaved(String uid) {
        SQLiteDatabase db = helper.getReadableDatabase();
        try (Cursor c = db.query("ir_remotes", new String[]{"saved"},
                "uid=?", new String[]{uid}, null, null, null)) {
            return c.moveToFirst() && c.getInt(0) != 0;
        }
    }

    public IrRemote load(String uid) {
        SQLiteDatabase db = helper.getReadableDatabase();
        String name;
        String brand;
        String model;
        String deviceType;
        String templateId;
        int catalogRemoteId;
        try (Cursor c = db.query("ir_remotes",
                new String[]{"name", "brand", "model", "device_type",
                        "template_id", "catalog_remote_id"},
                "uid=?", new String[]{uid}, null, null, null)) {
            if (!c.moveToFirst()) {
                return null;
            }
            name = c.getString(0);
            brand = c.getString(1);
            model = c.getString(2);
            deviceType = c.getString(3);
            templateId = c.isNull(4) ? null : c.getString(4);
            catalogRemoteId = c.isNull(5) ? 0 : c.getInt(5);
        }
        Map<String, IrSignal> buttons = new LinkedHashMap<>();
        try (Cursor c = db.query("ir_buttons",
                new String[]{"button_key", "freq", "wide", "pattern"},
                "uid=?", new String[]{uid}, null, null, "button_key")) {
            while (c.moveToNext()) {
                String key = c.getString(0);
                if (!buttons.containsKey(key)) {
                    buttons.put(key, new IrSignal(c.getInt(1), c.getInt(2), c.getBlob(3)));
                }
            }
        }
        if (templateId == null || templateId.isEmpty()) {
            IrLayouts.Variant v = IrLayouts.get(context).select(deviceType, buttons.keySet());
            if (v != null) {
                templateId = v.id;
                IrRemoteStore.this.updateTemplateId(uid, templateId);
            }
        }
        return new IrRemote(uid, name, brand, model, deviceType, buttons,
                templateId, catalogRemoteId);
    }

    private void updateTemplateId(String uid, String templateId) {
        SQLiteDatabase db = helper.getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("template_id", templateId);
        db.update("ir_remotes", cv, "uid=?", new String[]{uid});
    }

    /** Saves/updates a remote as a visible entry in the main list. */
    public void save(IrRemote remote) {
        write(remote, 1);
    }

    /**
     * Saves/updates a remote as a temporary preview. If this uid is already
     * saved in the main list, the existing saved row is left untouched.
     */
    public void savePreview(IrRemote remote) {
        if (isSaved(remote.uid)) {
            return;
        }
        write(remote, 0);
    }

    private void write(IrRemote remote, int saved) {
        String templateId = remote.templateId;
        if (templateId == null || templateId.isEmpty()) {
            IrLayouts.Variant v = IrLayouts.get(context).select(
                    remote.deviceType, remote.buttons.keySet());
            if (v != null) {
                templateId = v.id;
            }
        }
        SQLiteDatabase db = helper.getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete("ir_buttons", "uid=?", new String[]{remote.uid});
            ContentValues rv = new ContentValues();
            rv.put("uid", remote.uid);
            rv.put("name", remote.name);
            rv.put("brand", remote.brand);
            rv.put("model", remote.model);
            rv.put("device_type", remote.deviceType);
            rv.put("template_id", templateId);
            if (remote.catalogRemoteId > 0) {
                rv.put("catalog_remote_id", remote.catalogRemoteId);
            } else {
                rv.putNull("catalog_remote_id");
            }
            rv.put("saved", saved);
            db.insertWithOnConflict("ir_remotes", null, rv, SQLiteDatabase.CONFLICT_REPLACE);
            for (Map.Entry<String, IrSignal> e : remote.buttons.entrySet()) {
                IrSignal s = e.getValue();
                ContentValues bv = new ContentValues();
                bv.put("uid", remote.uid);
                bv.put("button_key", e.getKey());
                bv.put("freq", s.freq);
                bv.put("wide", s.wide);
                bv.put("pattern", s.rawPattern());
                db.insertWithOnConflict("ir_buttons", null, bv, SQLiteDatabase.CONFLICT_REPLACE);
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    /** Loads the per-remote layout override, or null when using the template. */
    public IrLayout loadLayout(String uid) {
        SQLiteDatabase db = helper.getReadableDatabase();
        try (Cursor c = db.query("ir_layouts", new String[]{"json"},
                "uid=?", new String[]{uid}, null, null, null)) {
            if (c.moveToFirst()) {
                return IrLayout.fromJson(c.getString(0));
            }
        }
        return null;
    }

    public void saveLayout(String uid, IrLayout layout) {
        SQLiteDatabase db = helper.getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("uid", uid);
        cv.put("json", layout.toJson());
        db.insertWithOnConflict("ir_layouts", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    public void removeLayout(String uid) {
        SQLiteDatabase db = helper.getWritableDatabase();
        db.delete("ir_layouts", "uid=?", new String[]{uid});
    }

    public void remove(String uid) {
        SQLiteDatabase db = helper.getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete("ir_buttons", "uid=?", new String[]{uid});
            db.delete("ir_layouts", "uid=?", new String[]{uid});
            db.delete("ir_remotes", "uid=?", new String[]{uid});
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    /** Removes a preview that was never saved; saved remotes are untouched. */
    public void removePreview(String uid) {
        SQLiteDatabase db = helper.getWritableDatabase();
        db.beginTransaction();
        try {
            int deleted = db.delete("ir_remotes", "uid=? AND saved=0", new String[]{uid});
            if (deleted > 0) {
                db.delete("ir_buttons", "uid=?", new String[]{uid});
                db.delete("ir_layouts", "uid=?", new String[]{uid});
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    public void close() {
        helper.close();
    }

    private static final class Helper extends SQLiteOpenHelper {
        Helper(Context context) {
            super(context, DB_NAME, null, DB_VERSION);
        }

        @Override
        public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE ir_remotes("
                    + "uid TEXT PRIMARY KEY, "
                    + "name TEXT NOT NULL, "
                    + "brand TEXT, "
                    + "model TEXT, "
                    + "device_type TEXT, "
                    + "template_id TEXT, "
                    + "catalog_remote_id INTEGER, "
                    + "saved INTEGER NOT NULL DEFAULT 1)");
            db.execSQL("CREATE TABLE ir_buttons("
                    + "uid TEXT NOT NULL, "
                    + "button_key TEXT NOT NULL, "
                    + "freq INTEGER NOT NULL, "
                    + "wide INTEGER NOT NULL, "
                    + "pattern BLOB NOT NULL, "
                    + "PRIMARY KEY(uid, button_key))");
            db.execSQL("CREATE TABLE ir_layouts("
                    + "uid TEXT PRIMARY KEY, "
                    + "json TEXT NOT NULL)");
        }

        @Override
        public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
            // v2 stored zlib-compressed patterns; v3 stores raw patterns.
            // Deliberately no migration: old saved remotes are dropped and
            // can be found/saved again from the catalog.
            if (oldVersion < 3) {
                db.execSQL("DROP TABLE IF EXISTS ir_layouts");
                db.execSQL("DROP TABLE IF EXISTS ir_buttons");
                db.execSQL("DROP TABLE IF EXISTS ir_remotes");
                onCreate(db);
                return;
            }
            if (oldVersion < 4) {
                db.execSQL("ALTER TABLE ir_remotes ADD COLUMN template_id TEXT");
                db.execSQL("ALTER TABLE ir_remotes ADD COLUMN catalog_remote_id INTEGER");
                db.execSQL("CREATE TABLE IF NOT EXISTS ir_layouts("
                        + "uid TEXT PRIMARY KEY, "
                        + "json TEXT NOT NULL)");
            }
        }
    }
}
