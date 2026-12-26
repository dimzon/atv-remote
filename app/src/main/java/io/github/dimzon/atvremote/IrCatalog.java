/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.File;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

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

    public static final class SimilarRemote {
        public final Item item;
        public final int sharedSignals;

        SimilarRemote(Item item, int sharedSignals) {
            this.item = item;
            this.sharedSignals = sharedSignals;
        }
    }

    public static final class TestCandidate {
        public final Item item;
        public final String testKey;
        public final int testSigId;
        public final Map<String, Integer> signals;
        /** Raw number of matching TV attributions (popularity prior for groups). */
        public final int weight;

        TestCandidate(Item item, String testKey, int testSigId,
                      Map<String, Integer> signals, int weight) {
            this.item = item;
            this.testKey = testKey;
            this.testSigId = testSigId;
            this.signals = signals;
            this.weight = weight;
        }
    }

    private static final Object INDEX_LOCK = new Object();
    private final SQLiteDatabase db;

    public IrCatalog(File file) {
        db = SQLiteDatabase.openDatabase(file.getAbsolutePath(), null,
                SQLiteDatabase.OPEN_READONLY);
    }

    public void close() {
        db.close();
    }

    static Integer parseIdQuery(String query) {
        String q = query == null ? "" : query.trim();
        if (q.isEmpty() || q.length() > 9) {
            return null;
        }
        for (int i = 0; i < q.length(); i++) {
            char ch = q.charAt(i);
            if (ch < '0' || ch > '9') {
                return null;
            }
        }
        try {
            int id = Integer.parseInt(q);
            return id > 0 ? id : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public int countTv(String query) {
        String qLower = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        String like = "%" + escapeLike(qLower) + "%";
        Integer id = parseIdQuery(query);
        if (id != null) {
            try (Cursor c = db.rawQuery(
                    "SELECT COUNT(*) FROM tv_search "
                            + "WHERE search LIKE ? ESCAPE '\\' OR remote_id = ?",
                    new String[]{like, String.valueOf(id)})) {
                return c.moveToFirst() ? c.getInt(0) : 0;
            }
        }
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
    private static final String[] TEST_PRIORITY = {
            "power", "power_off", "menu", "input", "ch_up",
            "ok", "mute", "vol_up", "vol_down", "back", "exit"
    };

    public List<TestCandidate> loadTestCandidates(String query) {
        List<Item> items = searchAllTv(query);
        if (items.isEmpty()) {
            return new ArrayList<>();
        }
        Map<Integer, Item> byId = new LinkedHashMap<>();
        for (Item item : items) {
            byId.put(item.remoteId, item);
        }
        final String[] priority = TEST_PRIORITY;
        StringBuilder in = new StringBuilder();
        for (int i = 0; i < priority.length; i++) {
            if (i > 0) {
                in.append(',');
            }
            in.append('?');
        }
        String qLower = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        String like = "%" + escapeLike(qLower) + "%";
        Integer id = parseIdQuery(query);
        String sql = "SELECT ts.remote_id, b.button_key, rb.sig_id "
                + "FROM tv_search ts "
                + "JOIN remote_buttons rb ON rb.remote_id=ts.remote_id "
                + "JOIN buttons b ON b.id=rb.button_id "
                + "WHERE " + (id != null
                ? "(ts.search LIKE ? ESCAPE '\\' OR ts.remote_id = ?)"
                : "ts.search LIKE ? ESCAPE '\\'")
                + " AND b.button_key IN (" + in + ") "
                + "ORDER BY ts.remote_id, rb.sig_id";
        String[] args = new String[priority.length + (id != null ? 2 : 1)];
        args[0] = like;
        int offset = 1;
        if (id != null) {
            args[1] = String.valueOf(id);
            offset = 2;
        }
        System.arraycopy(priority, 0, args, offset, priority.length);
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
        Map<Integer, Integer> weights = loadAttributionWeights(qLower, id);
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
                    Integer w = weights.get(item.remoteId);
                    out.add(new TestCandidate(item, key, sig, copy, w == null ? 0 : w));
                    break;
                }
            }
        }
        return out;
    }

    /**
     * Raw attribution counts per TV remote (no normalization): for an empty query
     * all TV attributions, for a query only attributions matching the query.
     */
    private Map<Integer, Integer> loadAttributionWeights(String qLower, Integer exactId) {
        Map<Integer, Integer> weights = new LinkedHashMap<>();
        if (qLower.isEmpty()) {
            String sql = "SELECT a.remote_id, COUNT(*) FROM attributions a "
                    + "JOIN device_types d ON d.id=a.device_type_id "
                    + "WHERE d.name='TV' GROUP BY a.remote_id";
            try (Cursor c = db.rawQuery(sql, null)) {
                while (c.moveToNext()) {
                    weights.put(c.getInt(0), c.getInt(1));
                }
            }
            return weights;
        }
        if (exactId != null) {
            String sql = "SELECT COUNT(*) FROM attributions a "
                    + "JOIN device_types d ON d.id=a.device_type_id "
                    + "WHERE d.name='TV' AND a.remote_id=?";
            try (Cursor c = db.rawQuery(sql, new String[]{String.valueOf(exactId)})) {
                if (c.moveToFirst()) {
                    weights.put(exactId, c.getInt(0));
                }
            }
        }
        String like = "%" + escapeLike(qLower) + "%";
        String sql = "SELECT a.remote_id, b.name, m.name FROM attributions a "
                + "JOIN device_types d ON d.id=a.device_type_id "
                + "JOIN brands b ON b.id=a.brand_id "
                + "JOIN models m ON m.id=a.model_id "
                + "JOIN tv_search ts ON ts.remote_id=a.remote_id "
                + "WHERE d.name='TV' AND ts.search LIKE ? ESCAPE '\\'";
        try (Cursor c = db.rawQuery(sql, new String[]{like})) {
            while (c.moveToNext()) {
                String brand = c.getString(1) == null ? "" : c.getString(1);
                String model = c.getString(2) == null ? "" : c.getString(2);
                String combined = (brand + " " + model).toLowerCase(Locale.ROOT);
                if (combined.contains(qLower)) {
                    int rid = c.getInt(0);
                    if (exactId != null && rid == exactId) {
                        continue;
                    }
                    Integer old = weights.get(rid);
                    weights.put(rid, old == null ? 1 : old + 1);
                }
            }
        }
        return weights;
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
        return searchTvInternal(query, limit);
    }

    /** All matching TV remotes, without any display/defensive row limit. */
    public List<Item> searchAllTv(String query) {
        return searchTvInternal(query, 0);
    }

    private List<Item> searchTvInternal(String query, int limit) {
        String q = query == null ? "" : query.trim();
        String qLower = q.toLowerCase(Locale.ROOT);
        String like = "%" + escapeLike(qLower) + "%";
        Integer exactId = parseIdQuery(query);
        StringBuilder sql = new StringBuilder();
        sql.append("SELECT remote_id, brand, model, buttons_count, aliases ")
                .append("FROM tv_search WHERE ")
                .append(exactId != null
                        ? "(search LIKE ? ESCAPE '\\' OR remote_id = ?) "
                        : "search LIKE ? ESCAPE '\\' ")
                .append("ORDER BY ");
        if (exactId != null) {
            sql.append("CASE WHEN remote_id = ? THEN 0 ELSE 1 END, ");
        }
        sql.append("CASE WHEN model = ? COLLATE NOCASE THEN 0 ELSE 1 END, ")
                .append("CASE WHEN (brand || ' ' || model) = ? COLLATE NOCASE THEN 0 ELSE 1 END, ")
                .append("buttons_count DESC, brand COLLATE NOCASE, model COLLATE NOCASE");
        if (limit > 0) {
            sql.append(" LIMIT ?");
        }
        List<String> args = new ArrayList<>();
        args.add(like);
        if (exactId != null) {
            args.add(String.valueOf(exactId));
            args.add(String.valueOf(exactId));
        }
        args.add(q);
        args.add(q);
        if (limit > 0) {
            args.add(String.valueOf(limit));
        }
        List<Item> out = new ArrayList<>();
        try (Cursor c = db.rawQuery(sql.toString(), args.toArray(new String[0]))) {
            while (c.moveToNext()) {
                int remoteId = c.getInt(0);
                String[] display = displayIdentity(c.getString(1), c.getString(2),
                        c.getString(4), qLower);
                out.add(new Item(remoteId, display[0], display[1], c.getInt(3)));
            }
        }
        return out;
    }

    /** Number of TV remotes matching the query that have a testable button. */
    public int countTestCandidates(String query) {
        StringBuilder in = new StringBuilder();
        for (int i = 0; i < TEST_PRIORITY.length; i++) {
            if (i > 0) {
                in.append(',');
            }
            in.append('?');
        }
        String qLower = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        String like = "%" + escapeLike(qLower) + "%";
        Integer exactId = parseIdQuery(query);
        String sql = "SELECT COUNT(*) FROM tv_search ts "
                + "WHERE " + (exactId != null
                ? "(ts.search LIKE ? ESCAPE '\\' OR ts.remote_id = ?)"
                : "ts.search LIKE ? ESCAPE '\\'")
                + " AND EXISTS ("
                + "SELECT 1 FROM remote_buttons rb "
                + "JOIN buttons b ON b.id=rb.button_id "
                + "WHERE rb.remote_id=ts.remote_id AND b.button_key IN (" + in + "))";
        String[] args = new String[TEST_PRIORITY.length + (exactId != null ? 2 : 1)];
        args[0] = like;
        int offset = 1;
        if (exactId != null) {
            args[1] = String.valueOf(exactId);
            offset = 2;
        }
        System.arraycopy(TEST_PRIORITY, 0, args, offset, TEST_PRIORITY.length);
        try (Cursor c = db.rawQuery(sql, args)) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        }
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
        return new IrRemote(uid, name, item.brand, item.model, "TV", buttons,
                null, item.remoteId);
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

    /** Maps local remote signals to exact catalog signal IDs (cached hash index). */
    private List<Integer> matchLocalSignalIds(File catalogFile, Collection<IrSignal> localSignals) {
        List<Integer> matchedIds = new ArrayList<>();
        if (localSignals == null || localSignals.isEmpty() || catalogFile == null) {
            return matchedIds;
        }
        List<IrSignal> unique = new ArrayList<>();
        Set<SigKey> seen = new HashSet<>();
        for (IrSignal s : localSignals) {
            if (s == null) {
                continue;
            }
            SigKey key = new SigKey(s.freq, s.wide, s.rawPattern());
            if (seen.add(key)) {
                unique.add(s);
            }
        }
        if (unique.isEmpty()) {
            return matchedIds;
        }
        IrSignalHashIndex index = ensureSignalIndex(catalogFile);
        Set<Integer> matchedSet = new HashSet<>();
        Set<Long> matchedHashes = new HashSet<>();
        for (IrSignal s : unique) {
            long hash = IrSignalHashIndex.shapeHash(s.freq, s.pattern());
            if (hash == 0L || !matchedHashes.add(hash)) {
                continue;
            }
            int pos = index.lowerBound(hash);
            for (int i = pos; i < index.size() && index.hashEquals(i, hash); i++) {
                int sid = index.idAt(i);
                if (matchedSet.contains(sid)) {
                    continue;
                }
                if (signalMatchesShape(sid, s)) {
                    matchedSet.add(sid);
                    matchedIds.add(sid);
                }
            }
        }
        return matchedIds;
    }

    private List<SimilarRemote> querySimilar(List<Integer> allMatched, int excludeRemoteId) {
        List<SimilarRemote> out = new ArrayList<>();
        if (allMatched.isEmpty()) {
            return out;
        }
        // При нечётком совпадении (разброс длительностей в каталоге) один сигнал может дать
        // несколько sig_id; батчим по 900 параметров, чтобы не обрезать выборку лимитом SQLite 999.
        Map<Integer, Item> itemsById = new LinkedHashMap<>();
        Map<Integer, Set<Integer>> matchedByRemote = new java.util.HashMap<>();
        for (int start = 0; start < allMatched.size(); start += 900) {
            List<Integer> chunk = allMatched.subList(start, Math.min(allMatched.size(), start + 900));
            StringBuilder in = new StringBuilder();
            for (int i = 0; i < chunk.size(); i++) {
                if (i > 0) {
                    in.append(',');
                }
                in.append('?');
            }
            String sql = "SELECT ts.remote_id, ts.brand, ts.model, ts.buttons_count, ts.aliases, rb.sig_id "
                    + "FROM remote_buttons rb "
                    + "JOIN tv_search ts ON ts.remote_id=rb.remote_id "
                    + "WHERE rb.sig_id IN (" + in + ")"
                    + (excludeRemoteId > 0 ? " AND ts.remote_id != ?" : "");
            String[] args = new String[chunk.size() + (excludeRemoteId > 0 ? 1 : 0)];
            for (int i = 0; i < chunk.size(); i++) {
                args[i] = String.valueOf(chunk.get(i));
            }
            if (excludeRemoteId > 0) {
                args[chunk.size()] = String.valueOf(excludeRemoteId);
            }
            try (Cursor c = db.rawQuery(sql, args)) {
                while (c.moveToNext()) {
                    int rid = c.getInt(0);
                    if (rid == excludeRemoteId) {
                        continue;
                    }
                    if (!itemsById.containsKey(rid)) {
                        String[] display = displayIdentity(c.getString(1), c.getString(2),
                                c.getString(4), "");
                        itemsById.put(rid, new Item(rid, display[0], display[1], c.getInt(3)));
                    }
                    Set<Integer> sids = matchedByRemote.get(rid);
                    if (sids == null) {
                        sids = new HashSet<>();
                        matchedByRemote.put(rid, sids);
                    }
                    sids.add(c.getInt(5));
                }
            }
        }
        for (Map.Entry<Integer, Item> e : itemsById.entrySet()) {
            Set<Integer> sids = matchedByRemote.get(e.getKey());
            out.add(new SimilarRemote(e.getValue(), sids == null ? 0 : sids.size()));
        }
        Collections.sort(out, (a, b) -> {
            int c = Integer.compare(b.sharedSignals, a.sharedSignals);
            if (c != 0) {
                return c;
            }
            c = Integer.compare(b.item.buttonsCount, a.item.buttonsCount);
            if (c != 0) {
                return c;
            }
            c = a.item.brand.compareToIgnoreCase(b.item.brand);
            return c != 0 ? c : a.item.model.compareToIgnoreCase(b.item.model);
        });
        return out;
    }

    private static boolean sameSignal(IrSignal a, IrSignal b) {
        if (a == null || b == null) {
            return false;
        }
        if (a.freq == b.freq && a.wide == b.wide
                && Arrays.equals(a.rawPattern(), b.rawPattern())) {
            return true;
        }
        if (IrSignalHashIndex.freqBucket(a.freq) != IrSignalHashIndex.freqBucket(b.freq)) {
            return false;
        }
        int[] na = IrSignalHashIndex.normalizeShape(a.pattern());
        int[] nb = IrSignalHashIndex.normalizeShape(b.pattern());
        return na != null && Arrays.equals(na, nb);
    }

    private boolean sameButtons(Item item, Map<String, IrSignal> localButtons) {
        IrRemote candidate = loadRemote(item);
        if (candidate.buttons.size() != localButtons.size()) {
            return false;
        }
        for (Map.Entry<String, IrSignal> e : localButtons.entrySet()) {
            if (!sameSignal(e.getValue(), candidate.buttons.get(e.getKey()))) {
                return false;
            }
        }
        return true;
    }

    private int findSelfRemoteId(List<Integer> allMatched, Map<String, IrSignal> localButtons) {
        if (localButtons == null || localButtons.isEmpty()) {
            return 0;
        }
        int needShared = Math.min(allMatched.size(), 900);
        for (SimilarRemote row : querySimilar(allMatched, 0)) {
            if (row.sharedSignals >= needShared && sameButtons(row.item, localButtons)) {
                return row.item.remoteId;
            }
        }
        return 0;
    }

    /**
     * Finds TV remotes whose actual signals (freq+wide+pattern, ignoring
     * button labels) intersect with the local remote's signals.
     */
    public List<SimilarRemote> findSimilar(File catalogFile,
                                           Map<String, IrSignal> localButtons,
                                           int excludeRemoteId) {
        List<SimilarRemote> out = new ArrayList<>();
        if (localButtons == null || localButtons.isEmpty() || catalogFile == null) {
            return out;
        }
        List<Integer> allMatched = matchLocalSignalIds(catalogFile, localButtons.values());
        if (allMatched.isEmpty()) {
            return out;
        }
        List<SimilarRemote> raw = querySimilar(allMatched, excludeRemoteId);
        if (excludeRemoteId <= 0 && !localButtons.isEmpty()) {
            int needShared = Math.min(allMatched.size(), 900);
            for (int i = raw.size() - 1; i >= 0; i--) {
                SimilarRemote row = raw.get(i);
                if (row.sharedSignals >= needShared && sameButtons(row.item, localButtons)) {
                    raw.remove(i);
                }
            }
        }
        out.addAll(raw);
        return out;
    }

    /**
     * Union of all unique signals of all similar remotes, excluding signals
     * already present on the local remote. Hints are top canonical button keys
     * seen for that signal in similar remotes.
     */
    public List<IrPoolSignal> collectSimilarSignals(File catalogFile,
                                                    Map<String, IrSignal> localButtons,
                                                    int excludeRemoteId) {
        List<IrPoolSignal> out = new ArrayList<>();
        if (localButtons == null || localButtons.isEmpty() || catalogFile == null) {
            return out;
        }
        Collection<IrSignal> localSignals = localButtons.values();
        List<Integer> allMatched = matchLocalSignalIds(catalogFile, localSignals);
        if (allMatched.isEmpty()) {
            return out;
        }
        int effectiveExclude = excludeRemoteId;
        if (effectiveExclude <= 0) {
            effectiveExclude = findSelfRemoteId(allMatched, localButtons);
        }
        Set<Integer> matchedSet = new HashSet<>(allMatched);
        Set<Long> localShapes = new HashSet<>();
        for (IrSignal s : localSignals) {
            if (s != null) {
                long h = IrSignalHashIndex.shapeHash(s.freq, s.pattern());
                if (h != 0L) {
                    localShapes.add(h);
                }
            }
        }
        // Чанкуем, чтобы не резать кандидатов на 900 sig_id, когда совпадений > 900.
        Map<Integer, List<String>> hintMap = new LinkedHashMap<>();
        Map<Integer, IrPoolSignal> collected = new LinkedHashMap<>();
        for (int start = 0; start < allMatched.size(); start += 900) {
            List<Integer> matchedIds = allMatched.subList(
                    start, Math.min(allMatched.size(), start + 900));
            StringBuilder in = new StringBuilder();
            for (int i = 0; i < matchedIds.size(); i++) {
                if (i > 0) {
                    in.append(',');
                }
                in.append('?');
            }
            String remoteSub = "SELECT DISTINCT rb1.remote_id FROM remote_buttons rb1 "
                    + "JOIN tv_search ts1 ON ts1.remote_id=rb1.remote_id "
                    + "WHERE rb1.sig_id IN (" + in + ")"
                    + (effectiveExclude > 0 ? " AND rb1.remote_id != ?" : "");
            String[] args = new String[matchedIds.size() + (effectiveExclude > 0 ? 1 : 0)];
            for (int i = 0; i < matchedIds.size(); i++) {
                args[i] = String.valueOf(matchedIds.get(i));
            }
            if (effectiveExclude > 0) {
                args[matchedIds.size()] = String.valueOf(effectiveExclude);
            }

            String hintSql = "SELECT rb2.sig_id, b.button_key, COUNT(*) AS c "
                    + "FROM remote_buttons rb2 "
                    + "JOIN buttons b ON b.id=rb2.button_id "
                    + "WHERE rb2.remote_id IN (" + remoteSub + ") "
                    + "GROUP BY rb2.sig_id, b.button_key "
                    + "ORDER BY rb2.sig_id, c DESC, b.button_key";
            try (Cursor c = db.rawQuery(hintSql, args)) {
                while (c.moveToNext()) {
                    int sid = c.getInt(0);
                    String key = c.getString(1);
                    if (key == null || key.isEmpty()) {
                        continue;
                    }
                    List<String> hints = hintMap.get(sid);
                    if (hints == null) {
                        hints = new ArrayList<>();
                        hintMap.put(sid, hints);
                    }
                    if (hints.size() < 3 && !hints.contains(key)) {
                        hints.add(key);
                    }
                }
            }

            String sigSql = "SELECT DISTINCT s.id, s.freq, s.wide, s.pattern "
                    + "FROM remote_buttons rb2 "
                    + "JOIN signals s ON s.id=rb2.sig_id "
                    + "WHERE rb2.remote_id IN (" + remoteSub + ")";
            try (Cursor c = db.rawQuery(sigSql, args)) {
                while (c.moveToNext()) {
                    int sid = c.getInt(0);
                    if (matchedSet.contains(sid) || collected.containsKey(sid)) {
                        continue;
                    }
                    int freq = c.getInt(1);
                    int wide = c.getInt(2);
                    byte[] pattern = c.getBlob(3);
                    IrSignal sig = new IrSignal(freq, wide, pattern);
                    long sh = IrSignalHashIndex.shapeHash(sig.freq, sig.pattern());
                    if (sh != 0L && localShapes.contains(sh)) {
                        continue;
                    }
                    List<String> hints = hintMap.get(sid);
                    String hint = null;
                    if (hints != null && !hints.isEmpty()) {
                        StringBuilder sb = new StringBuilder();
                        for (String k : hints) {
                            if (sb.length() > 0) {
                                sb.append(',');
                            }
                            sb.append(k);
                        }
                        hint = sb.toString();
                    }
                    collected.put(sid, new IrPoolSignal(sig, hint));
                }
            }
        }
        out.addAll(collected.values());
        // Удаляем дубликаты внутри самого пула по форме сигнала, оставляя первый (с лучшей подсказкой)
        Map<Long, IrPoolSignal> dedup = new LinkedHashMap<>();
        for (IrPoolSignal ps : out) {
            long h = IrSignalHashIndex.shapeHash(ps.signal.freq, ps.signal.pattern());
            if (h == 0L) {
                dedup.put((long) dedup.size() + 1, ps);
            } else if (!dedup.containsKey(h)) {
                dedup.put(h, ps);
            }
        }
        out.clear();
        out.addAll(dedup.values());
        Collections.sort(out, (a, b) -> {
            boolean ha = a.hint == null || a.hint.isEmpty();
            boolean hb = b.hint == null || b.hint.isEmpty();
            if (ha != hb) {
                return ha ? 1 : -1;
            }
            if (!ha) {
                int c = a.hint.compareToIgnoreCase(b.hint);
                if (c != 0) {
                    return c;
                }
            }
            int c = Integer.compare(a.signal.freq, b.signal.freq);
            if (c != 0) {
                return c;
            }
            int la = a.signal.rawPattern() == null ? 0 : a.signal.rawPattern().length;
            int lb = b.signal.rawPattern() == null ? 0 : b.signal.rawPattern().length;
            return Integer.compare(la, lb);
        });
        return out;
    }

    private boolean signalMatchesShape(int sigId, IrSignal local) {
        int[] localShape = IrSignalHashIndex.normalizeShape(local.pattern());
        if (localShape == null) {
            return false;
        }
        try (Cursor c = db.rawQuery("SELECT freq, wide, pattern FROM signals WHERE id=?",
                new String[]{String.valueOf(sigId)})) {
            if (c.moveToFirst()) {
                IrSignal cand = new IrSignal(c.getInt(0), c.getInt(1), c.getBlob(2));
                if (IrSignalHashIndex.freqBucket(cand.freq)
                        != IrSignalHashIndex.freqBucket(local.freq)) {
                    return false;
                }
                int[] candShape = IrSignalHashIndex.normalizeShape(cand.pattern());
                return candShape != null && Arrays.equals(localShape, candShape);
            }
        }
        return false;
    }

    private IrSignalHashIndex ensureSignalIndex(File catalogFile) {
        File indexFile = new File(catalogFile.getParentFile(), "signal_hashes.bin");
        synchronized (INDEX_LOCK) {
            IrSignalHashIndex index = IrSignalHashIndex.read(
                    indexFile, IrCatalogUnpacker.CATALOG_VERSION);
            if (index != null) {
                return index;
            }
            int count = 0;
            try (Cursor c = db.rawQuery("SELECT COUNT(*) FROM signals", null)) {
                if (c.moveToFirst()) {
                    count = c.getInt(0);
                }
            }
            long[] hashes = new long[count];
            int[] ids = new int[count];
            int n = 0;
            try (Cursor c = db.rawQuery("SELECT id, freq, wide, pattern FROM signals", null)) {
                while (c.moveToNext() && n < count) {
                    ids[n] = c.getInt(0);
                    IrSignal sig = new IrSignal(c.getInt(1), c.getInt(2), c.getBlob(3));
                    hashes[n] = IrSignalHashIndex.shapeHash(sig.freq, sig.pattern());
                    n++;
                }
            }
            if (n != count) {
                hashes = Arrays.copyOf(hashes, n);
                ids = Arrays.copyOf(ids, n);
            }
            IrSignalHashIndex.sort(hashes, ids);
            IrSignalHashIndex.write(indexFile, IrCatalogUnpacker.CATALOG_VERSION, hashes, ids);
            return new IrSignalHashIndex(hashes, ids);
        }
    }

    private static final class SigKey {
        final int freq;
        final int wide;
        final byte[] pattern;

        SigKey(int freq, int wide, byte[] pattern) {
            this.freq = freq;
            this.wide = wide;
            this.pattern = pattern == null ? new byte[0] : pattern;
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof SigKey)) {
                return false;
            }
            SigKey other = (SigKey) o;
            return freq == other.freq && wide == other.wide
                    && Arrays.equals(pattern, other.pattern);
        }

        @Override
        public int hashCode() {
            int h = 31 * freq + wide;
            return 31 * h + Arrays.hashCode(pattern);
        }
    }

    private static String escapeLike(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
