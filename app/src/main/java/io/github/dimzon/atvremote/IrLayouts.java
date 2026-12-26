/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Bundled layout templates (assets/ir/layouts.json): parsing, template
 * selection (stable template_id lookup) and building the baseline grid.
 */
public final class IrLayouts {
    public static final class Slot {
        public final String key;
        public final int span;
        public final boolean spacer;

        Slot(String key, int span, boolean spacer) {
            this.key = key;
            this.span = span;
            this.spacer = spacer;
        }
    }

    public static final class Variant {
        public final String id;
        public final List<String> keys;
        public final List<List<Slot>> rows;

        Variant(String id, List<String> keys, List<List<Slot>> rows) {
            this.id = id;
            this.keys = keys;
            this.rows = rows;
        }
    }

    private static volatile IrLayouts cached;
    private final Map<String, List<Variant>> byType;

    IrLayouts(Map<String, List<Variant>> byType) {
        this.byType = byType;
    }

    /**
     * Lazy classloader-based singleton (holder idiom): reads and parses
     * layouts.json from classpath/APK assets only on first actual access
     * (editing, template gallery, or remotes without a saved template/layout).
     */
    private static final class Holder {
        static final IrLayouts INSTANCE = loadFromClassLoader();
    }

    public static IrLayouts get() {
        IrLayouts local = Holder.INSTANCE;
        return local != null ? local
                : new IrLayouts(Collections.<String, List<Variant>>emptyMap());
    }

    public static IrLayouts get(Context context) {
        if (cached != null) {
            return cached;
        }
        IrLayouts local = Holder.INSTANCE;
        if (local != null && !local.isEmpty()) {
            return local;
        }
        synchronized (IrLayouts.class) {
            if (cached == null) {
                cached = load(context.getApplicationContext());
            }
            return cached;
        }
    }

    boolean isEmpty() {
        return byType.isEmpty();
    }

    private static IrLayouts load(Context context) {
        try (InputStream in = context.getAssets().open(IrCatalogUnpacker.ASSET_LAYOUTS)) {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int n;
            while ((n = in.read(chunk)) > 0) {
                buf.write(chunk, 0, n);
            }
            return parse(new String(buf.toByteArray(), StandardCharsets.UTF_8));
        } catch (Exception e) {
            return new IrLayouts(Collections.<String, List<Variant>>emptyMap());
        }
    }

    private static IrLayouts loadFromClassLoader() {
        String[] candidates = {
                "assets/" + IrCatalogUnpacker.ASSET_LAYOUTS,
                IrCatalogUnpacker.ASSET_LAYOUTS
        };
        ClassLoader cl = IrLayouts.class.getClassLoader();
        for (String path : candidates) {
            try (InputStream in = cl != null ? cl.getResourceAsStream(path)
                    : IrLayouts.class.getResourceAsStream("/" + path)) {
                if (in == null) {
                    continue;
                }
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                byte[] chunk = new byte[8192];
                int n;
                while ((n = in.read(chunk)) > 0) {
                    buf.write(chunk, 0, n);
                }
                IrLayouts parsed = parse(new String(buf.toByteArray(), StandardCharsets.UTF_8));
                cached = parsed;
                return parsed;
            } catch (Exception ignored) {
            }
        }
        return new IrLayouts(Collections.<String, List<Variant>>emptyMap());
    }

    static IrLayouts parse(String text) throws Exception {
        JSONObject root = new JSONObject(text);
        JSONObject types = root.getJSONObject("types");
        Map<String, List<Variant>> map = new LinkedHashMap<>();
        Iterator<String> typeIt = types.keys();
        while (typeIt.hasNext()) {
            String typeName = typeIt.next();
            JSONObject typeObj = types.getJSONObject(typeName);
            JSONArray variantsArr = typeObj.optJSONArray("variants");
            List<Variant> variants = new ArrayList<>();
            if (variantsArr != null) {
                for (int i = 0; i < variantsArr.length(); i++) {
                    JSONObject vo = variantsArr.getJSONObject(i);
                    String id = vo.optString("id", "");
                    List<String> keys = new ArrayList<>();
                    JSONArray keysArr = vo.optJSONArray("keys");
                    if (keysArr != null) {
                        for (int k = 0; k < keysArr.length(); k++) {
                            keys.add(keysArr.getString(k));
                        }
                    }
                    List<List<Slot>> rows = new ArrayList<>();
                    JSONArray rowsArr = vo.optJSONArray("rows");
                    if (rowsArr != null) {
                        for (int r = 0; r < rowsArr.length(); r++) {
                            JSONArray rowArr = rowsArr.getJSONArray(r);
                            List<Slot> row = new ArrayList<>();
                            for (int s = 0; s < rowArr.length(); s++) {
                                JSONObject so = rowArr.getJSONObject(s);
                                boolean spacer = so.optBoolean("spacer", false);
                                String key = spacer ? null : so.optString("key", null);
                                if (key != null && key.isEmpty()) {
                                    key = null;
                                }
                                row.add(new Slot(key, so.optInt("span", 4), spacer));
                            }
                            rows.add(row);
                        }
                    }
                    variants.add(new Variant(id, keys, rows));
                }
            }
            map.put(typeName, variants);
        }
        return new IrLayouts(map);
    }

    public List<Variant> allVariants() {
        List<Variant> out = new ArrayList<>();
        for (List<Variant> list : byType.values()) {
            out.addAll(list);
        }
        return out;
    }

    public List<String> types() {
        return new ArrayList<>(byType.keySet());
    }

    public List<Variant> variants(String deviceType) {
        List<Variant> list = deviceType == null ? null : byType.get(deviceType);
        if (list == null) {
            list = byType.get("TV");
        }
        return list == null ? Collections.<Variant>emptyList() : list;
    }

    /**
     * Best template across ALL layout variants (device type ignored):
     * max matched buttons, then fewer empty template slots, then smaller template,
     * then deterministic variant id order.
     */
    public Variant selectOptimal(Set<String> availableKeys) {
        return selectOptimal(allVariants(), availableKeys);
    }

    static Variant selectOptimal(List<Variant> variants, Set<String> availableKeys) {
        Variant best = null;
        int bestMatched = -1;
        int bestMissing = Integer.MAX_VALUE;
        int bestSize = Integer.MAX_VALUE;
        for (Variant v : variants) {
            int matched = 0;
            for (String key : v.keys) {
                if (availableKeys.contains(key)) {
                    matched++;
                }
            }
            int missing = v.keys.size() - matched;
            boolean better;
            if (matched != bestMatched) {
                better = matched > bestMatched;
            } else if (missing != bestMissing) {
                better = missing < bestMissing;
            } else if (v.keys.size() != bestSize) {
                better = v.keys.size() < bestSize;
            } else {
                better = best != null && v.id.compareTo(best.id) < 0;
            }
            if (best == null || better) {
                best = v;
                bestMatched = matched;
                bestMissing = missing;
                bestSize = v.keys.size();
            }
        }
        return best;
    }

    public Variant select(String deviceType, Set<String> availableKeys) {
        return selectOptimal(availableKeys);
    }

    public Variant select(String deviceType, IrRemote remote) {
        return selectOptimal(remote.buttons.keySet());
    }

    public Variant byId(String deviceType, String templateId) {
        if (templateId == null || templateId.isEmpty()) {
            return null;
        }
        for (Variant v : allVariants()) {
            if (templateId.equals(v.id)) {
                return v;
            }
        }
        return null;
    }

    public Variant variantFor(IrRemote remote) {
        if (remote == null) {
            return null;
        }
        Variant variant = byId(remote.deviceType, remote.templateId);
        if (variant == null) {
            variant = selectOptimal(remote.buttons.keySet());
        }
        return variant;
    }

    public Set<String> templateKeys(IrRemote remote) {
        Variant variant = variantFor(remote);
        return variant == null ? Collections.<String>emptySet()
                : new HashSet<>(variant.keys);
    }

    public IrLayout baseline(IrRemote remote) {
        if (remote == null) {
            return new IrLayout();
        }
        return baselineTemplate(variantFor(remote));
    }

    /** Шаблон целиком: ключи без выученных сигналов остаются placeholder'ами редактора. */
    public IrLayout baselineTemplate(Variant variant) {
        IrLayout layout = new IrLayout();
        if (variant == null) {
            return layout;
        }
        Set<String> seen = new HashSet<>();
        for (List<Slot> rowSlots : variant.rows) {
            IrLayout.Row row = new IrLayout.Row();
            int remaining = IrLayout.COLUMNS;
            for (Slot slot : rowSlots) {
                if (remaining <= 0) {
                    break;
                }
                int span = Math.max(1, Math.min(slot.span, remaining));
                String key = slot.key;
                if (slot.spacer || key == null || key.isEmpty() || !seen.add(key)) {
                    key = null;
                }
                row.cells.add(new IrLayout.Cell(key, span));
                remaining -= span;
            }
            if (row.cells.isEmpty()) {
                row.cells.addAll(IrLayout.Row.empty().cells);
            }
            layout.rows().add(row);
        }
        return layout;
    }

    public IrLayout baseline(Variant variant, Set<String> availableKeys) {
        IrLayout layout = new IrLayout();
        if (variant == null) {
            return layout;
        }
        Set<String> seen = new HashSet<>();
        for (List<Slot> rowSlots : variant.rows) {
            IrLayout.Row row = new IrLayout.Row();
            int remaining = IrLayout.COLUMNS;
            for (Slot slot : rowSlots) {
                if (remaining <= 0) {
                    break;
                }
                int span = Math.max(1, Math.min(slot.span, remaining));
                String key = slot.key;
                if (slot.spacer || key == null || !availableKeys.contains(key) || !seen.add(key)) {
                    key = null;
                }
                row.cells.add(new IrLayout.Cell(key, span));
                remaining -= span;
            }
            if (row.cells.isEmpty()) {
                row.cells.addAll(IrLayout.Row.empty().cells);
            }
            layout.rows().add(row);
        }
        return layout;
    }
}
