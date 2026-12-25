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
    private static final int DB_VERSION = 5;

    public static final class Summary {
        public final String uid;
        public final String name;
        public final String brand;
        public final String model;
        public final String deviceType;
        public final int catalogRemoteId;

        Summary(String uid, String name, String brand, String model, String deviceType,
                int catalogRemoteId) {
            this.uid = uid;
            this.name = name;
            this.brand = brand;
            this.model = model;
            this.deviceType = deviceType;
            this.catalogRemoteId = catalogRemoteId;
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
                new String[]{"uid", "name", "brand", "model", "device_type",
                        "catalog_remote_id"},
                "saved=1", null, null, null, "name COLLATE NOCASE, uid")) {
            while (c.moveToNext()) {
                int cid = c.isNull(5) ? 0 : c.getInt(5);
                out.add(new Summary(c.getString(0), c.getString(1), c.getString(2),
                        c.getString(3), c.getString(4), cid));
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
            IrLayouts.Variant v = IrLayouts.get(context).selectOptimal(buttons.keySet());
            if (v != null) {
                templateId = v.id;
            }
        }
        return new IrRemote(uid, name, brand, model, deviceType, buttons,
                templateId, catalogRemoteId);
    }

    public void setTemplateId(String uid, String templateId) {
        SQLiteDatabase db = helper.getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("template_id", templateId);
        db.update("ir_remotes", cv, "uid=?", new String[]{uid});
    }

    public boolean rename(String uid, String newName) {
        String name = newName == null ? "" : newName.trim();
        if (name.isEmpty()) {
            return false;
        }
        SQLiteDatabase db = helper.getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("name", name);
        return db.update("ir_remotes", cv, "uid=?", new String[]{uid}) > 0;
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
            IrLayouts.Variant v = IrLayouts.get(context).selectOptimal(remote.buttons.keySet());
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

    /** Удаляет одну кнопку из пульта (остальные кнопки не трогает). */
    public boolean removeButton(String uid, String key) {
        if (uid == null || key == null) {
            return false;
        }
        SQLiteDatabase db = helper.getWritableDatabase();
        return db.delete("ir_buttons", "uid=? AND button_key=?",
                new String[]{uid, key}) > 0;
    }

    /** Полностью заменяет набор кнопок пульта (для Undo/Redo в редакторе). */
    public void replaceButtons(String uid, Map<String, IrSignal> buttons) {
        if (uid == null || buttons == null) {
            return;
        }
        SQLiteDatabase db = helper.getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete("ir_buttons", "uid=?", new String[]{uid});
            for (Map.Entry<String, IrSignal> e : buttons.entrySet()) {
                IrSignal s = e.getValue();
                ContentValues bv = new ContentValues();
                bv.put("uid", uid);
                bv.put("button_key", e.getKey());
                bv.put("freq", s.freq);
                bv.put("wide", s.wide);
                bv.put("pattern", s.rawPattern());
                db.insertWithOnConflict("ir_buttons", null, bv,
                        SQLiteDatabase.CONFLICT_REPLACE);
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    public List<IrPoolSignal> loadPool(String uid) {
        List<IrPoolSignal> out = new ArrayList<>();
        SQLiteDatabase db = helper.getReadableDatabase();
        try (Cursor c = db.query("ir_signal_pool",
                new String[]{"freq", "wide", "pattern", "hint"},
                "uid=?", new String[]{uid}, null, null, "id")) {
            while (c.moveToNext()) {
                IrSignal signal = new IrSignal(c.getInt(0), c.getInt(1), c.getBlob(2));
                out.add(new IrPoolSignal(signal, c.isNull(3) ? null : c.getString(3)));
            }
        }
        return out;
    }

    public int countPool(String uid) {
        SQLiteDatabase db = helper.getReadableDatabase();
        try (Cursor c = db.rawQuery(
                "SELECT COUNT(*) FROM ir_signal_pool WHERE uid=?", new String[]{uid})) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        }
    }

    /** Adds pool signals, skipping duplicates and signals already assigned to buttons. */
    public int addPool(String uid, List<IrPoolSignal> signals) {
        if (signals == null || signals.isEmpty()) {
            return 0;
        }
        SQLiteDatabase db = helper.getWritableDatabase();
        int added = 0;
        db.beginTransaction();
        try {
            java.util.Set<String> buttonSigs = new java.util.HashSet<>();
            try (Cursor c = db.query("ir_buttons",
                    new String[]{"freq", "wide", "pattern"},
                    "uid=?", new String[]{uid}, null, null, null)) {
                while (c.moveToNext()) {
                    buttonSigs.add(sigKey(c.getInt(0), c.getInt(1), c.getBlob(2)));
                }
            }
            for (IrPoolSignal item : signals) {
                if (item == null || item.signal == null) {
                    continue;
                }
                IrSignal s = item.signal;
                if (buttonSigs.contains(sigKey(s.freq, s.wide, s.rawPattern()))) {
                    continue;
                }
                ContentValues cv = new ContentValues();
                cv.put("uid", uid);
                cv.put("freq", s.freq);
                cv.put("wide", s.wide);
                cv.put("pattern", s.rawPattern());
                cv.put("hint", item.hint);
                long row = db.insertWithOnConflict("ir_signal_pool", null, cv,
                        SQLiteDatabase.CONFLICT_IGNORE);
                if (row != -1) {
                    added++;
                }
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        return added;
    }

    public void removePoolSignal(String uid, IrSignal signal) {
        if (signal == null) {
            return;
        }
        SQLiteDatabase db = helper.getWritableDatabase();
        db.execSQL("DELETE FROM ir_signal_pool WHERE uid=? AND freq=? AND wide=? AND pattern=?",
                new Object[]{uid, signal.freq, signal.wide, signal.rawPattern()});
    }

    /**
     * Assigns {@code signal} to button {@code key}; if the key already existed
     * with another signal, the old signal is returned to the pool. The used
     * signal is removed from the pool.
     */
    public boolean assignButton(String uid, String key, IrSignal signal) {
        String cleanKey = key == null ? "" : key.trim();
        if (cleanKey.isEmpty() || signal == null) {
            return false;
        }
        SQLiteDatabase db = helper.getWritableDatabase();
        db.beginTransaction();
        try {
            int oldFreq = 0;
            int oldWide = 0;
            byte[] oldPattern = null;
            boolean hadOld = false;
            try (Cursor c = db.query("ir_buttons",
                    new String[]{"freq", "wide", "pattern"},
                    "uid=? AND button_key=?", new String[]{uid, cleanKey}, null, null, null)) {
                if (c.moveToFirst()) {
                    hadOld = true;
                    oldFreq = c.getInt(0);
                    oldWide = c.getInt(1);
                    oldPattern = c.getBlob(2);
                }
            }
            if (hadOld && !(oldFreq == signal.freq && oldWide == signal.wide
                    && java.util.Arrays.equals(oldPattern, signal.rawPattern()))) {
                boolean usedElsewhere = false;
                try (Cursor c = db.query("ir_buttons",
                        new String[]{"button_key", "freq", "wide", "pattern"},
                        "uid=?", new String[]{uid}, null, null, null)) {
                    while (c.moveToNext()) {
                        if (cleanKey.equals(c.getString(0))) {
                            continue;
                        }
                        if (c.getInt(1) == oldFreq && c.getInt(2) == oldWide
                                && java.util.Arrays.equals(c.getBlob(3), oldPattern)) {
                            usedElsewhere = true;
                            break;
                        }
                    }
                }
                if (!usedElsewhere) {
                    ContentValues pv = new ContentValues();
                    pv.put("uid", uid);
                    pv.put("freq", oldFreq);
                    pv.put("wide", oldWide);
                    pv.put("pattern", oldPattern);
                    pv.putNull("hint");
                    db.insertWithOnConflict("ir_signal_pool", null, pv,
                            SQLiteDatabase.CONFLICT_IGNORE);
                }
            }
            db.execSQL("DELETE FROM ir_signal_pool WHERE uid=? AND freq=? AND wide=? AND pattern=?",
                    new Object[]{uid, signal.freq, signal.wide, signal.rawPattern()});
            ContentValues bv = new ContentValues();
            bv.put("uid", uid);
            bv.put("button_key", cleanKey);
            bv.put("freq", signal.freq);
            bv.put("wide", signal.wide);
            bv.put("pattern", signal.rawPattern());
            db.insertWithOnConflict("ir_buttons", null, bv, SQLiteDatabase.CONFLICT_REPLACE);
            db.setTransactionSuccessful();
            return true;
        } finally {
            db.endTransaction();
        }
    }

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private static String sigKey(int freq, int wide, byte[] pattern) {
        StringBuilder sb = new StringBuilder(24 + (pattern == null ? 0 : pattern.length * 2));
        sb.append(freq).append(':').append(wide).append(':');
        if (pattern != null) {
            for (byte b : pattern) {
                sb.append(HEX[(b >>> 4) & 0xF]).append(HEX[b & 0xF]);
            }
        }
        return sb.toString();
    }

    public void remove(String uid) {
        SQLiteDatabase db = helper.getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete("ir_buttons", "uid=?", new String[]{uid});
            db.delete("ir_layouts", "uid=?", new String[]{uid});
            db.delete("ir_signal_pool", "uid=?", new String[]{uid});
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
                db.delete("ir_signal_pool", "uid=?", new String[]{uid});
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
            db.execSQL("CREATE TABLE ir_signal_pool("
                    + "id INTEGER PRIMARY KEY AUTOINCREMENT, "
                    + "uid TEXT NOT NULL, "
                    + "freq INTEGER NOT NULL, "
                    + "wide INTEGER NOT NULL, "
                    + "pattern BLOB NOT NULL, "
                    + "hint TEXT, "
                    + "UNIQUE(uid, freq, wide, pattern))");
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
            if (oldVersion < 5) {
                db.execSQL("CREATE TABLE IF NOT EXISTS ir_signal_pool("
                        + "id INTEGER PRIMARY KEY AUTOINCREMENT, "
                        + "uid TEXT NOT NULL, "
                        + "freq INTEGER NOT NULL, "
                        + "wide INTEGER NOT NULL, "
                        + "pattern BLOB NOT NULL, "
                        + "hint TEXT, "
                        + "UNIQUE(uid, freq, wide, pattern))");
            }
        }
    }
}
