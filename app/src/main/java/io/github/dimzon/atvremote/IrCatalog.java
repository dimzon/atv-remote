/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.File;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Read-only access to the unpacked catalog cache (TV remotes for the trial MVP). */
public final class IrCatalog {
    public static final class Item {
        public final int remoteId;
        public final String brand;
        public final String model;
        public final int buttonsCount;

        Item(int remoteId, String brand, String model, int buttonsCount) {
            this.remoteId = remoteId;
            this.brand = brand == null ? "" : brand;
            this.model = model == null ? "" : model;
            this.buttonsCount = buttonsCount;
        }
    }

    public static final class TestCandidate {
        public final Item item;
        public final String testKey;
        public final int testSigId;
        public final Map<String, Integer> signals;

        TestCandidate(Item item, String testKey, int testSigId,
                      Map<String, Integer> signals) {
            this.item = item;
            this.testKey = testKey;
            this.testSigId = testSigId;
            this.signals = signals;
        }
    }

    private final SQLiteDatabase db;

    public IrCatalog(File file) {
        db = SQLiteDatabase.openDatabase(file.getAbsolutePath(), null,
                SQLiteDatabase.OPEN_READONLY);
    }

    public void close() {
        db.close();
    }

    public int countTv(String query) {
        String qLower = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        String like = "%" + escapeLike(qLower) + "%";
        try (Cursor c = db.rawQuery(
                "SELECT COUNT(*) FROM tv_search WHERE search LIKE ? ESCAPE '\\'",
                new String[]{like})) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        }
    }

    /**
     * Loads all TV remotes matching the current filter, choosing one visible
     * test button per remote (power/off preferred, then menu/input/channel/...).
     * Remotes without any test key are omitted.
     */
    public List<TestCandidate> loadTestCandidates(String query) {
        List<Item> items = searchTv(query, 10000);
        if (items.isEmpty()) {
            return new ArrayList<>();
        }
        Map<Integer, Item> byId = new LinkedHashMap<>();
        for (Item item : items) {
            byId.put(item.remoteId, item);
        }
        final String[] priority = {
                "power", "power_off", "menu", "input", "ch_up",
                "ok", "mute", "vol_up", "vol_down", "back", "exit"
        };
        StringBuilder in = new StringBuilder();
        for (int i = 0; i < priority.length; i++) {
            if (i > 0) {
                in.append(',');
            }
            in.append('?');
        }
        String qLower = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        String like = "%" + escapeLike(qLower) + "%";
        String sql = "SELECT ts.remote_id, b.button_key, rb.sig_id "
                + "FROM tv_search ts "
                + "JOIN remote_buttons rb ON rb.remote_id=ts.remote_id "
                + "JOIN buttons b ON b.id=rb.button_id "
                + "WHERE ts.search LIKE ? ESCAPE '\\' "
                + "AND b.button_key IN (" + in + ") "
                + "ORDER BY ts.remote_id, rb.sig_id";
        String[] args = new String[priority.length + 1];
        args[0] = like;
        System.arraycopy(priority, 0, args, 1, priority.length);
        Map<Integer, Map<String, Integer>> sigs = new LinkedHashMap<>();
        try (Cursor c = db.rawQuery(sql, args)) {
            while (c.moveToNext()) {
                int rid = c.getInt(0);
                if (!byId.containsKey(rid)) {
                    continue;
                }
                String key = c.getString(1);
                Map<String, Integer> m = sigs.get(rid);
                if (m == null) {
                    m = new LinkedHashMap<>();
                    sigs.put(rid, m);
                }
                if (!m.containsKey(key)) {
                    m.put(key, c.getInt(2));
                }
            }
        }
        List<TestCandidate> out = new ArrayList<>();
        for (Item item : items) {
            Map<String, Integer> m = sigs.get(item.remoteId);
            if (m == null) {
                continue;
            }
            for (String key : priority) {
                Integer sig = m.get(key);
                if (sig != null) {
                    Map<String, Integer> copy = new LinkedHashMap<>();
                    for (String k : new String[]{"vol_up", "vol_down", "mute"}) {
                        Integer s = m.get(k);
                        if (s != null) {
                            copy.put(k, s);
                        }
                    }
                    out.add(new TestCandidate(item, key, sig, copy));
                    break;
                }
            }
        }
        return out;
    }

    public IrSignal loadSignal(int sigId) {
        try (Cursor c = db.rawQuery(
                "SELECT freq, wide, pattern FROM signals WHERE id=?",
                new String[]{String.valueOf(sigId)})) {
            if (c.moveToFirst()) {
                return new IrSignal(c.getInt(0), c.getInt(1), c.getBlob(2));
            }
            return null;
        }
    }

    public List<Item> searchTv(String query, int limit) {
        String q = query == null ? "" : query.trim();
        String qLower = q.toLowerCase(Locale.ROOT);
        String like = "%" + escapeLike(qLower) + "%";
        String sql = "SELECT remote_id, brand, model, buttons_count, aliases "
                + "FROM tv_search "
                + "WHERE search LIKE ? ESCAPE '\\' "
                + "ORDER BY CASE WHEN model = ? COLLATE NOCASE THEN 0 ELSE 1 END, "
                + "CASE WHEN (brand || ' ' || model) = ? COLLATE NOCASE THEN 0 ELSE 1 END, "
                + "buttons_count DESC, brand COLLATE NOCASE, model COLLATE NOCASE "
                + "LIMIT ?";
        List<Item> out = new ArrayList<>();
        try (Cursor c = db.rawQuery(sql,
                new String[]{like, q, q, String.valueOf(limit)})) {
            while (c.moveToNext()) {
                int remoteId = c.getInt(0);
                String[] display = displayIdentity(c.getString(1), c.getString(2),
                        c.getString(4), qLower);
                out.add(new Item(remoteId, display[0], display[1], c.getInt(3)));
            }
        }
        return out;
    }

    /**
     * Reconstructs the same display item that {@link #searchTv} returned for a
     * remote when the wizard filtered candidates by {@code query}.
     */
    public Item loadTvItem(int remoteId, String query) {
        String qLower = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        try (Cursor c = db.rawQuery(
                "SELECT remote_id, brand, model, buttons_count, aliases "
                        + "FROM tv_search WHERE remote_id=?",
                new String[]{String.valueOf(remoteId)})) {
            if (!c.moveToFirst()) {
                return null;
            }
            String[] display = displayIdentity(c.getString(1), c.getString(2),
                    c.getString(4), qLower);
            return new Item(c.getInt(0), display[0], display[1], c.getInt(3));
        }
    }

    private static String[] displayIdentity(String brand, String model, String aliases,
                                            String qLower) {
        if (!qLower.isEmpty() && aliases != null) {
            for (String line : aliases.split("\n")) {
                int tab = line.indexOf('\t');
                if (tab < 0) {
                    continue;
                }
                String b = line.substring(0, tab);
                String m = line.substring(tab + 1);
                String combined = (b + " " + m).trim().toLowerCase(Locale.ROOT);
                if (combined.contains(qLower)) {
                    return new String[]{b, m};
                }
            }
        }
        return new String[]{brand, model};
    }

    /**
     * Loads all canonical buttons of a remote, keeping the first signal for each
     * button_key, and builds a self-contained IrRemote snapshot.
     */
    public IrRemote loadRemote(Item item) {
        Map<String, IrSignal> buttons = new LinkedHashMap<>();
        Map<String, Integer> sigIds = new LinkedHashMap<>();
        String sql = "SELECT b.button_key, rb.sig_id, s.freq, s.wide, s.pattern "
                + "FROM remote_buttons rb "
                + "JOIN buttons b ON b.id=rb.button_id "
                + "JOIN signals s ON s.id=rb.sig_id "
                + "WHERE rb.remote_id=? "
                + "ORDER BY b.id, rb.sig_id";
        try (Cursor c = db.rawQuery(sql, new String[]{String.valueOf(item.remoteId)})) {
            while (c.moveToNext()) {
                String key = c.getString(0);
                if (!buttons.containsKey(key)) {
                    int sigId = c.getInt(1);
                    buttons.put(key, new IrSignal(c.getInt(2), c.getInt(3), c.getBlob(4)));
                    sigIds.put(key, sigId);
                }
            }
        }
        String uid = computeUid(sigIds);
        String name = (item.brand + " " + item.model).trim();
        if (name.isEmpty()) {
            name = "TV";
        }
        return new IrRemote(uid, name, item.brand, item.model, "TV", buttons);
    }

    private static String computeUid(Map<String, Integer> sigIds) {
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, Integer> e : sigIds.entrySet()) {
            parts.add(e.getKey() + ":" + e.getValue());
        }
        Collections.sort(parts);
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            sb.append(p).append('\n');
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] d = md.digest(sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder("ir-");
            for (int i = 0; i < 8; i++) {
                hex.append(String.format("%02x", d[i] & 0xFF));
            }
            return hex.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String escapeLike(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
