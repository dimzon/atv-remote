/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/** Minimal / full IR remote screen backed by a self-contained saved remote. */
public final class IrRemoteActivity extends Activity {
    public static final String EXTRA_CANDIDATE_IDS = "candidate_ids";
    public static final String EXTRA_CANDIDATE_QUERY = "candidate_query";
    public static final String EXTRA_CANDIDATE_INDEX = "candidate_index";

    private static final long VOLUME_REPEAT_MS = 150;

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private IrRemoteStore store;
    private IrEmitter emitter;
    private IrRemote remote;
    private FrameLayout contentHost;
    private LinearLayout container;
    private CandidatePager pager;
    private TextView titleView;
    private Button modeToggle;
    private Button saveButton;
    private boolean preview;
    private boolean showFull;
    private long lastVolumeRepeat;
    private int[] candidateIds;
    private String candidateQuery = "";
    private int candidateIndex;
    private boolean candidateMode;
    private boolean cyclic;
    private int pageSlotCount;
    private int startSlot;
    private final Map<Integer, IrRemote> candidateRemotes = new HashMap<>();
    private final Set<Integer> loadingCandidates = new HashSet<>();
    private List<LayoutVariant> tvLayouts;
    private boolean destroyed;
    private IrCatalog catalog;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_ir_remote);
        Insets.apply(this);
        store = new IrRemoteStore(this);
        String uid = savedInstanceState != null ? savedInstanceState.getString("uid") : null;
        if (uid == null) {
            uid = getIntent().getStringExtra("uid");
        }
        if (uid == null) {
            finish();
            return;
        }
        remote = store.load(uid);
        if (remote == null) {
            finish();
            return;
        }
        candidateIds = getIntent().getIntArrayExtra(EXTRA_CANDIDATE_IDS);
        String queryExtra = getIntent().getStringExtra(EXTRA_CANDIDATE_QUERY);
        if (queryExtra != null) {
            candidateQuery = queryExtra;
        }
        candidateIndex = getIntent().getIntExtra(EXTRA_CANDIDATE_INDEX, 0);
        if (savedInstanceState != null) {
            candidateIndex = savedInstanceState.getInt("candidate_index", candidateIndex);
        }
        if (candidateIds == null || candidateIds.length == 0
                || candidateIndex < 0 || candidateIndex >= candidateIds.length) {
            candidateIds = null;
            candidateIndex = 0;
        }
        candidateMode = candidateIds != null;
        if (candidateMode) {
            int n = candidateIds.length;
            cyclic = n > 1;
            if (cyclic) {
                int cycles = Math.max(3, (200 + n - 1) / n);
                if ((cycles & 1) == 0) {
                    cycles++;
                }
                pageSlotCount = cycles * n;
                startSlot = (cycles / 2) * n + candidateIndex;
            } else {
                pageSlotCount = n;
                startSlot = candidateIndex;
            }
        }

        emitter = new IrEmitter(this);
        preview = !store.isSaved(uid);
        findViewById(R.id.ir_back).setOnClickListener(v -> finish());
        titleView = findViewById(R.id.ir_title);
        ((TextView) findViewById(R.id.ir_subtitle)).setText(
                getString(R.string.ir_badge) + " · " + remote.deviceType);
        contentHost = findViewById(R.id.ir_content_host);
        modeToggle = findViewById(R.id.ir_mode_toggle);
        saveButton = findViewById(R.id.ir_save);
        saveButton.setOnClickListener(v -> onSaveClicked());
        modeToggle.setOnClickListener(v -> onModeToggle());
        if (candidateMode) {
            setupGallery();
        } else {
            showFull = preview || !remote.canShowMini();
            setupSingle();
        }
    }

    private void onSaveClicked() {
        if (remote == null) {
            return;
        }
        store.save(remote);
        preview = false;
        Toast.makeText(this, R.string.ir_remote_saved, Toast.LENGTH_SHORT).show();
        if (candidateMode) {
            updateControls();
        } else {
            saveButton.setVisibility(View.GONE);
            renderSingle();
        }
    }

    private void onModeToggle() {
        showFull = !showFull;
        if (candidateMode) {
            updateControls();
            refreshGalleryPages();
        } else {
            renderSingle();
        }
    }

    private void setupSingle() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));
        container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT));
        scroll.addView(container);
        contentHost.addView(scroll);
        renderSingle();
    }

    private void renderSingle() {
        container.removeAllViews();
        if (preview || !remote.canShowMini()) {
            modeToggle.setVisibility(View.GONE);
            showFull = true;
        } else {
            modeToggle.setVisibility(View.VISIBLE);
            modeToggle.setText(showFull ? R.string.ir_mini_remote : R.string.ir_full_remote);
        }
        if (showFull) {
            buildFull(container, remote);
        } else {
            buildMini(container, remote);
        }
        updateTitle();
    }

    private void setupGallery() {
        candidateRemotes.put(candidateIndex, remote);
        pager = new CandidatePager(this);
        pager.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));
        pager.setPageCount(pageSlotCount);
        pager.setListener(this::onGallerySlotSelected);
        contentHost.addView(pager);
        showFull = true;
        updateControls();
        updateTitle();
        pager.setCurrentPage(startSlot);
        updateGalleryWindow();
    }

    private int logicalOfSlot(int slot) {
        if (!cyclic || candidateIds == null) {
            return slot;
        }
        int n = candidateIds.length;
        return ((slot % n) + n) % n;
    }

    private void updateControls() {
        if (remote == null) {
            return;
        }
        if (preview || !remote.canShowMini()) {
            modeToggle.setVisibility(View.GONE);
            showFull = true;
        } else {
            modeToggle.setVisibility(View.VISIBLE);
            modeToggle.setText(showFull ? R.string.ir_mini_remote : R.string.ir_full_remote);
        }
        saveButton.setVisibility(preview ? View.VISIBLE : View.GONE);
    }

    private boolean isPageFull(IrRemote target) {
        boolean pagePreview = !store.isSaved(target.uid);
        return pagePreview || showFull || !target.canShowMini();
    }

    private View buildPageView(IrRemote target, boolean full) {
        int pad = dp(8);
        if (!full) {
            // Mini mode fits on one page; no ScrollView so vertical swipes
            // reach the mini remote and horizontal swipes reach the pager.
            LinearLayout content = new LinearLayout(this);
            content.setOrientation(LinearLayout.VERTICAL);
            content.setBackgroundResource(R.drawable.ir_candidate_card);
            content.setClipToOutline(true);
            content.setPadding(pad, pad, pad, pad);
            buildMini(content, target);
            return content;
        }
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setBackgroundResource(R.drawable.ir_candidate_card);
        scroll.setClipToOutline(true);
        scroll.setPadding(pad, pad, pad, pad);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(content, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT));
        buildFull(content, target);
        return scroll;
    }

    private void updateGalleryWindow() {
        if (pager == null || candidateIds == null) {
            return;
        }
        int slot = pager.getCurrentPage();
        int start = Math.max(0, slot - 1);
        int end = Math.min(pageSlotCount - 1, slot + 1);
        pager.retainPages(start, end);
        Set<Integer> windowLogical = new HashSet<>();
        for (int s = start; s <= end; s++) {
            windowLogical.add(logicalOfSlot(s));
        }
        Iterator<Integer> it = candidateRemotes.keySet().iterator();
        while (it.hasNext()) {
            if (!windowLogical.contains(it.next())) {
                it.remove();
            }
        }
        for (int s = start; s <= end; s++) {
            int logical = logicalOfSlot(s);
            IrRemote cached = candidateRemotes.get(logical);
            if (cached == null) {
                loadCandidateRemote(logical);
            } else if (!pager.hasPage(s)) {
                pager.setPage(s, buildPageView(cached, isPageFull(cached)));
            }
        }
    }

    private void refreshGalleryPages() {
        if (pager == null) {
            return;
        }
        pager.removeAllPages();
        updateGalleryWindow();
    }

    private boolean isLogicalInGalleryWindow(int logical) {
        if (pager == null || candidateIds == null) {
            return false;
        }
        int slot = pager.getCurrentPage();
        int start = Math.max(0, slot - 1);
        int end = Math.min(pageSlotCount - 1, slot + 1);
        for (int s = start; s <= end; s++) {
            if (logicalOfSlot(s) == logical) {
                return true;
            }
        }
        return false;
    }

    private void loadCandidateRemote(int index) {
        if (candidateRemotes.containsKey(index) || loadingCandidates.contains(index)
                || candidateIds == null) {
            return;
        }
        loadingCandidates.add(index);
        io.execute(() -> {
            IrRemote loaded = null;
            String error = null;
            try {
                IrCatalog cat = ensureCatalog();
                IrCatalog.Item item = cat.loadTvItem(candidateIds[index], candidateQuery);
                if (item != null) {
                    loaded = cat.loadRemote(item);
                }
            } catch (Exception e) {
                error = String.valueOf(e.getMessage());
            }
            final IrRemote result = loaded;
            final String err = error;
            ui.post(() -> {
                if (destroyed) {
                    return;
                }
                loadingCandidates.remove(index);
                if (result == null) {
                    if (index == candidateIndex && err != null) {
                        Toast.makeText(this,
                                getString(R.string.ir_catalog_load_failed, err),
                                Toast.LENGTH_LONG).show();
                    }
                    return;
                }
                if (!isLogicalInGalleryWindow(index)) {
                    return;
                }
                candidateRemotes.put(index, result);
                if (pager != null) {
                    int slot = pager.getCurrentPage();
                    int start = Math.max(0, slot - 1);
                    int end = Math.min(pageSlotCount - 1, slot + 1);
                    for (int s = start; s <= end; s++) {
                        if (logicalOfSlot(s) == index && !pager.hasPage(s)) {
                            pager.setPage(s, buildPageView(result, isPageFull(result)));
                        }
                    }
                }
                if (index == candidateIndex) {
                    applyActiveCandidate(index, result);
                }
            });
        });
    }

    private void onGallerySlotSelected(int slot) {
        if (candidateIds == null || slot < 0 || slot >= pageSlotCount) {
            return;
        }
        int logical = logicalOfSlot(slot);
        candidateIndex = logical;
        IrRemote next = candidateRemotes.get(logical);
        if (next == null) {
            titleView.setText(getString(R.string.ir_candidate_title,
                    "…", logical + 1, candidateIds.length));
            updateGalleryWindow();
            return;
        }
        applyActiveCandidate(logical, next);
        updateGalleryWindow();
    }

    private void applyActiveCandidate(int index, IrRemote candidate) {
        if (candidate == null) {
            return;
        }
        String oldUid = remote != null ? remote.uid : null;
        boolean wasSaved = store.isSaved(candidate.uid);
        if (oldUid != null && !oldUid.equals(candidate.uid)) {
            store.removePreview(oldUid);
        }
        store.savePreview(candidate);
        IrRemote shown = wasSaved ? store.load(candidate.uid) : candidate;
        if (shown == null) {
            shown = candidate;
        }
        boolean modeChanged = !showFull;
        showFull = true;
        remote = shown;
        preview = !store.isSaved(remote.uid);
        candidateIndex = index;
        if (wasSaved) {
            candidateRemotes.put(index, shown);
        }
        if (modeChanged) {
            refreshGalleryPages();
        }
        updateControls();
        updateTitle();
    }

    private void updateTitle() {
        if (titleView == null || remote == null) {
            return;
        }
        if (candidateMode) {
            titleView.setText(getString(R.string.ir_candidate_title,
                    remote.name, candidateIndex + 1, candidateIds.length));
        } else {
            titleView.setText(remote.name);
        }
    }

    private IrCatalog ensureCatalog() throws IOException {
        if (catalog == null) {
            File file = IrCatalogUnpacker.ensureCatalog(this);
            catalog = new IrCatalog(file);
        }
        return catalog;
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (remote != null) {
            outState.putString("uid", remote.uid);
        }
        if (candidateMode) {
            outState.putInt("candidate_index", candidateIndex);
        }
    }

    private void buildMini(LinearLayout target, IrRemote targetRemote) {
        LinearLayout mini;
        if (targetRemote.has("ch_up") && targetRemote.has("ch_down")) {
            ChannelSwipeLayout swipe = new ChannelSwipeLayout(this, 48);
            swipe.setSwipeListener(direction ->
                    sendKey(targetRemote, direction > 0 ? "ch_up" : "ch_down"));
            mini = swipe;
        } else {
            mini = new LinearLayout(this);
        }
        mini.setOrientation(LinearLayout.VERTICAL);
        mini.setGravity(Gravity.CENTER_HORIZONTAL);
        mini.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT));
        target.addView(mini);

        if (targetRemote.has("power")) {
            ImageButton power = new ImageButton(this);
            power.setImageResource(R.drawable.ic_power);
            power.setBackgroundResource(R.drawable.ir_power_button);
            power.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            power.setContentDescription("Power");
            int size = dp(116);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
            lp.gravity = Gravity.CENTER_HORIZONTAL;
            lp.topMargin = dp(28);
            power.setLayoutParams(lp);
            power.setOnClickListener(v -> sendKey(targetRemote, "power"));
            mini.addView(power);
        } else {
            LinearLayout powerRow = new LinearLayout(this);
            powerRow.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rowLp.topMargin = dp(28);
            powerRow.setLayoutParams(rowLp);
            Button on = bigButton(getString(R.string.ir_power_on));
            on.setOnClickListener(v -> sendKey(targetRemote, "power_on"));
            Button off = bigButton(getString(R.string.ir_power_off));
            off.setOnClickListener(v -> sendKey(targetRemote, "power_off"));
            powerRow.addView(on, weighted(1, dp(6)));
            powerRow.addView(off, weighted(1, dp(6)));
            mini.addView(powerRow);
        }

        LinearLayout channels = new LinearLayout(this);
        channels.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams chLp = new LinearLayout.LayoutParams(dp(230),
                LinearLayout.LayoutParams.WRAP_CONTENT);
        chLp.topMargin = dp(32);
        channels.setLayoutParams(chLp);
        Button up = bigButton(getString(R.string.ir_ch_plus));
        up.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        up.setOnClickListener(v -> sendKey(targetRemote, "ch_up"));
        Button down = bigButton(getString(R.string.ir_ch_minus));
        down.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        down.setOnClickListener(v -> sendKey(targetRemote, "ch_down"));
        channels.addView(up, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(82)));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(82));
        dlp.topMargin = dp(8);
        channels.addView(down, dlp);
        mini.addView(channels);

        TextView channelHint = new TextView(this);
        channelHint.setText(R.string.ir_channel_swipe_hint);
        channelHint.setTextColor(0xFFB0BEC5);
        channelHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        channelHint.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams chHlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        chHlp.topMargin = dp(20);
        channelHint.setLayoutParams(chHlp);
        mini.addView(channelHint);

        if (targetRemote.hasVolumePair()) {
            TextView hint = new TextView(this);
            hint.setText(R.string.ir_volume_hint);
            hint.setTextColor(0xFFB0BEC5);
            hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            hint.setGravity(Gravity.CENTER_HORIZONTAL);
            LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            hlp.topMargin = dp(6);
            hint.setLayoutParams(hlp);
            mini.addView(hint);
        }
    }

    private Button bigButton(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(0xFFE8EAF2);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        b.setAllCaps(false);
        b.setBackgroundResource(R.drawable.glass_outline_rect);
        return b;
    }

    private static LinearLayout.LayoutParams weighted(float weight, int marginStart) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, weight);
        lp.setMarginStart(marginStart);
        return lp;
    }

    private void buildFull(LinearLayout target, IrRemote targetRemote) {
        List<LayoutVariant> variants = getTvLayouts();
        LayoutVariant best = null;
        int bestCover = -1;
        int bestSize = Integer.MAX_VALUE;
        for (LayoutVariant v : variants) {
            int cover = 0;
            for (String key : v.keys) {
                if (targetRemote.has(key)) {
                    cover++;
                }
            }
            if (cover > bestCover || (cover == bestCover && v.keys.size() < bestSize)) {
                bestCover = cover;
                bestSize = v.keys.size();
                best = v;
            }
        }
        Set<String> placed = new HashSet<>();
        if (best != null) {
            for (String key : best.keys) {
                placed.add(key);
            }
            for (List<LayoutSlot> row : best.rows) {
                addFullRow(target, targetRemote, row);
            }
        }
        List<String> extra = new ArrayList<>();
        for (String key : targetRemote.buttons.keySet()) {
            if (!placed.contains(key)) {
                extra.add(key);
            }
        }
        if (!extra.isEmpty()) {
            Collections.sort(extra);
            if (best != null) {
                TextView header = new TextView(this);
                header.setText(R.string.ir_extra_buttons);
                header.setTextColor(0xFFB0BEC5);
                header.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                header.setGravity(Gravity.CENTER_HORIZONTAL);
                LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT);
                hlp.topMargin = dp(14);
                hlp.bottomMargin = dp(4);
                header.setLayoutParams(hlp);
                target.addView(header);
            }
            List<LayoutSlot> row = new ArrayList<>();
            int span = 0;
            for (String key : extra) {
                row.add(new LayoutSlot(key, 4, false));
                span += 4;
                if (span >= 12) {
                    addFullRow(target, targetRemote, row);
                    row = new ArrayList<>();
                    span = 0;
                }
            }
            if (!row.isEmpty()) {
                addFullRow(target, targetRemote, row);
            }
        }
    }

    private void addFullRow(LinearLayout target, IrRemote targetRemote,
                            List<LayoutSlot> slots) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setWeightSum(12f);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rlp.bottomMargin = dp(4);
        row.setLayoutParams(rlp);
        int used = 0;
        for (LayoutSlot slot : slots) {
            used += slot.span;
        }
        // Fill slightly short authored rows to keep the grid aligned.
        for (int i = 0; i < slots.size(); i++) {
            LayoutSlot slot = slots.get(i);
            int span = slot.span;
            if (used < 12 && i == slots.size() - 1) {
                span += 12 - used;
            }
            if (slot.spacer || !targetRemote.has(slot.key)) {
                View spacer = new View(this);
                row.addView(spacer, new LinearLayout.LayoutParams(0, dp(50), span));
            } else {
                Button b = new Button(this);
                b.setText(labelFor(slot.key));
                b.setAllCaps(false);
                b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
                b.setTextColor(textColorFor(slot.key));
                b.setBackgroundResource(R.drawable.glass_outline_chip);
                b.setPadding(dp(2), 0, dp(2), 0);
                final String key = slot.key;
                b.setOnClickListener(v -> sendKey(targetRemote, key));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(50), span);
                lp.setMarginStart(dp(2));
                lp.setMarginEnd(dp(2));
                row.addView(b, lp);
            }
        }
        target.addView(row);
    }

    private int textColorFor(String key) {
        switch (key) {
            case "red":
                return 0xFFFF6B6B;
            case "green":
                return 0xFF6BFF8E;
            case "yellow":
                return 0xFFFFE066;
            case "blue":
                return 0xFF7FB3FF;
            case "power":
            case "power_on":
            case "power_off":
                return 0xFFFFA198;
            default:
                return 0xFFE8EAF2;
        }
    }

    private String labelFor(String key) {
        switch (key) {
            case "power":
                return "PWR";
            case "power_on":
                return "ON";
            case "power_off":
                return "OFF";
            case "up":
                return "\u25B2";
            case "down":
                return "\u25BC";
            case "left":
                return "\u25C0";
            case "right":
                return "\u25B6";
            case "ok":
                return "OK";
            case "vol_up":
                return "VOL +";
            case "vol_down":
                return "VOL \u2212";
            case "ch_up":
                return "CH +";
            case "ch_down":
                return "CH \u2212";
            case "play":
                return "\u25B6";
            case "pause":
                return "II";
            case "play_pause":
                return "\u25B6II";
            case "stop":
                return "\u25A0";
            case "rew":
                return "\u25C0\u25C0";
            case "ff":
                return "\u25B6\u25B6";
            case "prev":
                return "|\u25C0";
            case "next":
                return "\u25B6|";
            case "record":
                return "\u25CF";
            case "eject":
                return "EJECT";
            case "red":
                return "R";
            case "green":
                return "G";
            case "yellow":
                return "Y";
            case "blue":
                return "B";
            default:
                return key.toUpperCase(Locale.US).replace('_', ' ');
        }
    }

    private void sendKey(IrRemote target, String key) {
        if (target == null || emitter == null) {
            return;
        }
        IrSignal signal = target.signal(key);
        if (signal == null) {
            return;
        }
        if (!emitter.isAvailable()) {
            Toast.makeText(this, R.string.ir_no_emitter, Toast.LENGTH_SHORT).show();
            return;
        }
        emitter.send(signal);
    }

    private static boolean isVolumeKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN;
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (isVolumeKey(keyCode) && remote != null && remote.hasVolumePair()) {
            long now = SystemClock.uptimeMillis();
            if (event.getRepeatCount() == 0 || now - lastVolumeRepeat >= VOLUME_REPEAT_MS) {
                sendKey(remote, keyCode == KeyEvent.KEYCODE_VOLUME_UP ? "vol_up" : "vol_down");
                lastVolumeRepeat = now;
            }
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (isVolumeKey(keyCode) && remote != null && remote.hasVolumePair()) {
            return true;
        }
        return super.onKeyUp(keyCode, event);
    }

    private List<LayoutVariant> getTvLayouts() {
        if (tvLayouts != null) {
            return tvLayouts;
        }
        List<LayoutVariant> out = new ArrayList<>();
        try (InputStream in = getAssets().open(IrCatalogUnpacker.ASSET_LAYOUTS)) {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int n;
            while ((n = in.read(chunk)) > 0) {
                buf.write(chunk, 0, n);
            }
            JSONObject root = new JSONObject(new String(buf.toByteArray(), StandardCharsets.UTF_8));
            JSONObject tv = root.getJSONObject("types").getJSONObject("TV");
            JSONArray variants = tv.getJSONArray("variants");
            for (int i = 0; i < variants.length(); i++) {
                JSONObject v = variants.getJSONObject(i);
                JSONArray keysJson = v.getJSONArray("keys");
                List<String> keys = new ArrayList<>();
                for (int k = 0; k < keysJson.length(); k++) {
                    keys.add(keysJson.getString(k));
                }
                JSONArray rowsJson = v.getJSONArray("rows");
                List<List<LayoutSlot>> rows = new ArrayList<>();
                for (int r = 0; r < rowsJson.length(); r++) {
                    JSONArray rowJson = rowsJson.getJSONArray(r);
                    List<LayoutSlot> row = new ArrayList<>();
                    for (int s = 0; s < rowJson.length(); s++) {
                        JSONObject slotJson = rowJson.getJSONObject(s);
                        int span = slotJson.optInt("span", 4);
                        if (slotJson.optBoolean("spacer", false)) {
                            row.add(new LayoutSlot(null, span, true));
                        } else {
                            row.add(new LayoutSlot(slotJson.getString("key"), span, false));
                        }
                    }
                    rows.add(row);
                }
                out.add(new LayoutVariant(keys, rows));
            }
        } catch (Exception ignored) {
            // Fall back to a plain grid of all buttons.
        }
        tvLayouts = out;
        return tvLayouts;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        if (emitter != null) {
            emitter.shutdown();
        }
        if (store != null) {
            if (remote != null) {
                store.removePreview(remote.uid);
            }
            store.close();
        }
        io.execute(() -> {
            if (catalog != null) {
                catalog.close();
                catalog = null;
            }
        });
        io.shutdown();
        super.onDestroy();
    }

    private static final class LayoutSlot {
        final String key;
        final int span;
        final boolean spacer;

        LayoutSlot(String key, int span, boolean spacer) {
            this.key = key;
            this.span = span;
            this.spacer = spacer;
        }
    }

    private static final class LayoutVariant {
        final List<String> keys;
        final List<List<LayoutSlot>> rows;

        LayoutVariant(List<String> keys, List<List<LayoutSlot>> rows) {
            this.keys = keys;
            this.rows = rows;
        }
    }
}
