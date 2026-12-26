/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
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
import io.github.dimzon.atvremote.ir.IrEmitterManager;
import io.github.dimzon.atvremote.ir.IrTransport;
import io.github.dimzon.atvremote.ui.EmitterPickerSheet;
import io.github.dimzon.atvremote.ui.FontMode;
import io.github.dimzon.atvremote.ui.IrRemoteSheets;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Minimal / compact / full IR remote screen backed by a self-contained saved remote. */
public final class IrRemoteActivity extends Activity {
    public static final String EXTRA_CANDIDATE_IDS = "candidate_ids";
    public static final String EXTRA_CANDIDATE_QUERY = "candidate_query";
    public static final String EXTRA_CANDIDATE_INDEX = "candidate_index";
    public static final String EXTRA_CUSTOM_DRAFT = "custom_draft";

    private static final int MODE_MINI = 0;
    private static final int MODE_COMPACT = 1;
    private static final int MODE_GRID = 2;

    private static final long VOLUME_REPEAT_MS = 150;
    private static final int REQUEST_POOL = 4001;
    private static final int REQUEST_LEARN = 4002;
    private static final int REQUEST_TEMPLATE = 4003;
    private static final int REQUEST_LEARN_BATCH = 4004;

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private IrRemoteStore store;
    private UiSettings settings;
    private IrTransport emitter;
    private IrRemote remote;
    private FrameLayout contentHost;
    private CandidatePager modePager;
    private final List<Integer> availableModes = new ArrayList<>();
    private final List<Runnable> pagePopulate = new ArrayList<>();
    private ScrollView scrollView;
    private LinearLayout container;
    private CandidatePager pager;
    private TextView titleView;
    private TextView subtitleView;
    private int poolCount;
    private LinearLayout modeGroup;
    private Button modeMini;
    private Button modeCompact;
    private Button modeFull;
    private View errorBanner;
    private TextView errorBannerText;
    private IrRemote lastFailedTarget;
    private String lastFailedKey;
    private Button saveButton;
    private ImageButton shareButton;
    private ImageButton editButton;
    private LinearLayout editPanel;
    private IrLayouts layouts;
    private IrRemoteEditor editor;
    private boolean editing;
    private boolean preview;
    private int viewMode = MODE_GRID;
    private long lastVolumeRepeat;
    private int[] candidateIds;
    private String candidateQuery = "";
    private int candidateIndex;
    private boolean candidateMode;
    private boolean customDraft;
    private String pendingLearnKey;
    private boolean cyclic;
    private int pageSlotCount;
    private int startSlot;
    private final Map<Integer, IrRemote> candidateRemotes = new HashMap<>();
    private final Set<Integer> loadingCandidates = new HashSet<>();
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
        customDraft = getIntent().getBooleanExtra(EXTRA_CUSTOM_DRAFT, false);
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

        IrEmitterManager.get().init(this);
        settings = new UiSettings(this);
        emitter = IrEmitterManager.get().resolve();
        preview = !store.isSaved(uid);
        findViewById(R.id.ir_back).setOnClickListener(v -> finish());
        titleView = findViewById(R.id.ir_title);
        subtitleView = findViewById(R.id.ir_subtitle);
        titleView.setOnClickListener(v -> promptRename());
        contentHost = findViewById(R.id.ir_content_host);
        layouts = null;
        modeGroup = findViewById(R.id.ir_mode_group);
        modeMini = findViewById(R.id.ir_mode_mini);
        modeCompact = findViewById(R.id.ir_mode_compact);
        modeFull = findViewById(R.id.ir_mode_full);
        errorBanner = findViewById(R.id.ir_error_banner);
        errorBannerText = findViewById(R.id.ir_error_banner_text);
        findViewById(R.id.ir_error_retry).setOnClickListener(v -> retryLastFailed());
        findViewById(R.id.ir_error_switch).setOnClickListener(v -> openEmitterPicker());
        saveButton = findViewById(R.id.ir_save);
        shareButton = findViewById(R.id.ir_share);
        editButton = findViewById(R.id.ir_edit);
        editPanel = findViewById(R.id.ir_edit_panel);
        saveButton.setOnClickListener(v -> onSaveClicked());
        modeMini.setOnClickListener(v -> setViewMode(MODE_MINI));
        modeCompact.setOnClickListener(v -> setViewMode(MODE_COMPACT));
        modeFull.setOnClickListener(v -> setViewMode(MODE_GRID));
        shareButton.setOnClickListener(v -> shareCurrentRemote());
        editButton.setOnClickListener(v -> enterEditMode());
        if (candidateMode) {
            setupGallery();
        } else {
            viewMode = initialMode(remote, preview);
            setupSingle();
        }
        setupEmitterChip();
        setupModeBarSwipe();
        if (customDraft) {
            enterEditMode();
        }
    }

    private void setupModeBarSwipe() {
        if (modeGroup == null) {
            return;
        }
        final float slop = android.view.ViewConfiguration.get(this).getScaledTouchSlop();
        // Свайп по фону/зазорам строки вкладок
        modeGroup.setOnTouchListener(new View.OnTouchListener() {
            float sx;
            float sy;
            boolean moved;

            @Override
            public boolean onTouch(View v, android.view.MotionEvent ev) {
                if (candidateMode || editing || availableModes.size() <= 1) {
                    return false;
                }
                switch (ev.getActionMasked()) {
                    case android.view.MotionEvent.ACTION_DOWN:
                        sx = ev.getRawX();
                        sy = ev.getRawY();
                        moved = false;
                        return true;
                    case android.view.MotionEvent.ACTION_MOVE:
                        float dx = ev.getRawX() - sx;
                        float dy = ev.getRawY() - sy;
                        if (Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy)) {
                            moved = true;
                        }
                        return true;
                    case android.view.MotionEvent.ACTION_UP:
                        if (moved) {
                            float dxUp = ev.getRawX() - sx;
                            stepViewMode(dxUp < 0 ? 1 : -1);
                        }
                        return true;
                    case android.view.MotionEvent.ACTION_CANCEL:
                        moved = false;
                        return true;
                    default:
                        return false;
                }
            }
        });
        // Тап по кнопке остаётся тапом, а горизонтальный свайп поверх кнопок переключает режим
        View.OnTouchListener childSwipe = new View.OnTouchListener() {
            float sx;
            float sy;
            boolean moved;

            @Override
            public boolean onTouch(View v, android.view.MotionEvent ev) {
                if (candidateMode || editing || availableModes.size() <= 1) {
                    return false;
                }
                switch (ev.getActionMasked()) {
                    case android.view.MotionEvent.ACTION_DOWN:
                        sx = ev.getRawX();
                        sy = ev.getRawY();
                        moved = false;
                        return false;
                    case android.view.MotionEvent.ACTION_MOVE:
                        float dx = ev.getRawX() - sx;
                        float dy = ev.getRawY() - sy;
                        if (Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy)) {
                            moved = true;
                            return true;
                        }
                        return false;
                    case android.view.MotionEvent.ACTION_UP:
                        if (moved) {
                            float dxUp = ev.getRawX() - sx;
                            v.setPressed(false);
                            stepViewMode(dxUp < 0 ? 1 : -1);
                            return true;
                        }
                        return false;
                    case android.view.MotionEvent.ACTION_CANCEL:
                        moved = false;
                        v.setPressed(false);
                        return false;
                    default:
                        return false;
                }
            }
        };
        modeMini.setOnTouchListener(childSwipe);
        modeCompact.setOnTouchListener(childSwipe);
        modeFull.setOnTouchListener(childSwipe);
    }

    private void stepViewMode(int delta) {
        if (availableModes.size() <= 1) {
            return;
        }
        int cur = availableModes.indexOf(viewMode);
        if (cur < 0) {
            cur = 0;
        }
        int next = ((cur + delta) % availableModes.size() + availableModes.size())
                % availableModes.size();
        setViewMode(availableModes.get(next));
    }

    private boolean firstResume = true;

    @Override
    protected void onResume() {
        super.onResume();
        FontMode.applyToDecor(this);
        if (!preview && remote != null) {
            LastDeviceStore.setIr(this, remote.uid);
        }
        if (firstResume) {
            firstResume = false;
            return;
        }
        emitter = IrEmitterManager.get().resolve();
        setupEmitterChip();
    }

    private void setupEmitterChip() {
        Button chip = findViewById(R.id.ir_emitter_chip);
        if (chip == null) {
            return;
        }
        IrEmitterManager manager = IrEmitterManager.get();
        List<IrTransport> transports = manager.transports();
        chip.setVisibility(transports.size() > 1 ? View.VISIBLE : View.GONE);
        if (transports.size() <= 1) {
            return;
        }
        chip.setText(getString(R.string.ir_emitter_chip_label, manager.displayName(emitter)));
        chip.setOnClickListener(v -> openEmitterPicker());
    }

    private void openEmitterPicker() {
        EmitterPickerSheet.show(this, transport -> {
            emitter = transport;
            hideErrorBanner();
            setupEmitterChip();
        });
    }

    private void hideErrorBanner() {
        lastFailedTarget = null;
        lastFailedKey = null;
        if (errorBanner != null) {
            errorBanner.setVisibility(View.GONE);
        }
    }

    private void retryLastFailed() {
        if (lastFailedTarget != null && lastFailedKey != null) {
            IrRemote target = lastFailedTarget;
            String key = lastFailedKey;
            hideErrorBanner();
            sendKey(target, key, true);
        }
    }

    private int initialMode(IrRemote target, boolean isPreview) {
        if (isPreview || target == null) {
            return MODE_GRID;
        }
        int savedMode = settings != null ? settings.irRemoteMode(target.uid) : -1;
        if (savedMode == MODE_MINI && target.canShowMini()) {
            return MODE_MINI;
        }
        if (savedMode == MODE_COMPACT && target.canShowCompact()) {
            return MODE_COMPACT;
        }
        if (savedMode == MODE_GRID) {
            return MODE_GRID;
        }
        return defaultMode(target, false);
    }

    private int defaultMode(IrRemote target, boolean isPreview) {
        if (isPreview || target == null) {
            return MODE_GRID;
        }
        if (target.canShowMini()) {
            return MODE_MINI;
        }
        if (target.canShowCompact()) {
            return MODE_COMPACT;
        }
        return MODE_GRID;
    }

    private void setViewMode(int mode) {
        if (viewMode == mode) {
            return;
        }
        viewMode = mode;
        if (!preview && remote != null && settings != null) {
            settings.setIrRemoteMode(remote.uid, mode);
        }
        if (candidateMode) {
            updateControls();
            refreshGalleryPages();
        } else if (modePager != null) {
            int idx = availableModes.indexOf(mode);
            if (idx >= 0) {
                populatePage(idx);
                modePager.smoothSetCurrentPage(idx);
            }
            updateModeButtons();
            updateEditButton();
        } else {
            renderSingle();
        }
    }

    private void updateModeButtons() {
        if (modeMini == null || modeCompact == null || modeFull == null || remote == null) {
            return;
        }
        boolean miniAvail = remote.canShowMini();
        boolean compactAvail = remote.canShowCompact();
        modeMini.setVisibility(miniAvail ? View.VISIBLE : View.GONE);
        modeCompact.setVisibility(compactAvail ? View.VISIBLE : View.GONE);
        if (viewMode == MODE_MINI && !miniAvail) {
            viewMode = compactAvail ? MODE_COMPACT : MODE_GRID;
        } else if (viewMode == MODE_COMPACT && !compactAvail) {
            viewMode = MODE_GRID;
        }
        modeMini.setSelected(viewMode == MODE_MINI);
        modeCompact.setSelected(viewMode == MODE_COMPACT);
        modeFull.setSelected(viewMode == MODE_GRID);
        int accent = getColor(R.color.color_accent);
        int primary = getColor(R.color.color_text_primary);
        modeMini.setTextColor(viewMode == MODE_MINI ? accent : primary);
        modeCompact.setTextColor(viewMode == MODE_COMPACT ? accent : primary);
        modeFull.setTextColor(viewMode == MODE_GRID ? accent : primary);
    }

    private void setupSingle() {
        modePager = new CandidatePager(this, false);
        modePager.setCircular(true);
        modePager.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));
        modePager.setListener(pageIndex -> {
            if (pageIndex >= 0 && pageIndex < availableModes.size()) {
                populatePage(pageIndex);
                int next = availableModes.get(pageIndex);
                if (viewMode != next) {
                    viewMode = next;
                    if (!preview && remote != null && settings != null) {
                        settings.setIrRemoteMode(remote.uid, next);
                    }
                    updateModeButtons();
                    updateEditButton();
                }
            }
        });
        modePager.setNeighborListener(this::populatePage);
        contentHost.addView(modePager);
        renderSingle();
    }

    private void renderSingle() {
        availableModes.clear();
        if (preview) {
            availableModes.add(MODE_GRID);
            viewMode = MODE_GRID;
        } else {
            if (remote.canShowMini()) {
                availableModes.add(MODE_MINI);
            }
            if (remote.canShowCompact()) {
                availableModes.add(MODE_COMPACT);
            }
            availableModes.add(MODE_GRID);
            if (!availableModes.contains(viewMode)) {
                viewMode = defaultMode(remote, false);
            }
        }
        boolean hasExtraModes = availableModes.size() > 1;
        modeGroup.setVisibility(hasExtraModes ? View.VISIBLE : View.GONE);
        updateModeButtons();

        modePager.removeAllPages();
        modePager.setPageCount(availableModes.size());
        modePager.setSwipeEnabled(!editing && availableModes.size() > 1);
        pagePopulate.clear();
        scrollView = null;
        container = null;
        for (int i = 0; i < availableModes.size(); i++) {
            int m = availableModes.get(i);
            View page = buildSingleModePage(m, m == viewMode);
            modePager.setPage(i, page);
        }
        int targetIndex = Math.max(0, availableModes.indexOf(viewMode));
        modePager.setCurrentPage(targetIndex);

        updateTitle();
        updateEditButton();
        saveButton.setVisibility(preview ? View.VISIBLE : View.GONE);
    }

    private void populatePage(int pageIndex) {
        if (pageIndex < 0 || pageIndex >= pagePopulate.size()) {
            return;
        }
        Runnable populate = pagePopulate.get(pageIndex);
        if (populate != null) {
            pagePopulate.set(pageIndex, null);
            populate.run();
        }
    }

    private View buildSingleModePage(int mode, boolean activeNow) {
        if (mode == MODE_MINI) {
            // Мини-пульт помещается на один экран: без ScrollView, чтобы вертикальный свайп
            // забирал ChannelSwipeLayout, а горизонтальный — CandidatePager без задержек.
            final LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setLayoutParams(new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));
            final int popIndex = pagePopulate.size();
            Runnable populate = () -> {
                if (destroyed || box.getChildCount() > 0) {
                    return;
                }
                buildMini(box, remote);
            };
            pagePopulate.add(populate);
            if (activeNow) {
                populatePage(popIndex);
            }
            return box;
        }
        final ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));
        final LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT));
        sv.addView(box);
        final boolean isGrid = mode == MODE_GRID;
        if (isGrid) {
            scrollView = sv;
            container = box;
        }
        final int popIndex = pagePopulate.size();
        Runnable populate = () -> {
            if (destroyed || box.getChildCount() > 0) {
                return;
            }
            if (isGrid) {
                scrollView = sv;
                container = box;
            }
            if (mode == MODE_COMPACT) {
                buildCompact(box, remote);
            } else {
                buildFull(box, remote);
            }
        };
        pagePopulate.add(populate);
        if (activeNow) {
            populatePage(popIndex);
        }
        return sv;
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
        viewMode = MODE_GRID;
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

    private void onSaveClicked() {
        if (remote == null) {
            return;
        }
        store.save(remote);
        IrRemote saved = store.load(remote.uid);
        if (saved != null) {
            remote.templateId = saved.templateId;
        }
        preview = false;
        LastDeviceStore.setIr(this, remote.uid);
        Toast.makeText(this, R.string.ir_remote_saved, Toast.LENGTH_SHORT).show();
        if (candidateMode) {
            updateControls();
        } else {
            viewMode = initialMode(remote, false);
            saveButton.setVisibility(View.GONE);
            renderSingle();
        }
    }

    private void updateControls() {
        if (remote == null) {
            return;
        }
        boolean hasExtraModes = !preview && (remote.canShowMini() || remote.canShowCompact());
        if (!hasExtraModes) {
            modeGroup.setVisibility(View.GONE);
            viewMode = MODE_GRID;
        } else {
            modeGroup.setVisibility(View.VISIBLE);
            updateModeButtons();
        }
        saveButton.setVisibility(preview ? View.VISIBLE : View.GONE);
        updateEditButton();
    }

    private void updateEditButton() {
        if (shareButton != null) {
            shareButton.setVisibility(remote != null && !editing ? View.VISIBLE : View.GONE);
        }
        if (editButton == null) {
            return;
        }
        boolean visible = remote != null && !editing && !candidateMode
                && viewMode == MODE_GRID && scrollView != null && (!preview || customDraft);
        editButton.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    private void shareCurrentRemote() {
        if (remote == null) {
            return;
        }
        IrLayout layout = store.loadLayout(remote.uid);
        if (layout != null) {
            layout.sanitize(remote.buttons.keySet());
        }
        List<IrPoolSignal> pool = store.loadPool(remote.uid);
        IrArchiveShare.shareRemote(this, remote, layout, pool);
    }

    private void openSimilar() {
        if (remote == null) {
            return;
        }
        Intent intent = new Intent(this, IrSimilarActivity.class);
        intent.putExtra("uid", remote.uid);
        startActivity(intent);
    }

    private void enterEditMode() {
        if (editing || remote == null || candidateMode || viewMode != MODE_GRID
                || container == null || scrollView == null
                || (preview && !customDraft)) {
            return;
        }
        IrLayout layout = store.loadLayout(remote.uid);
        Set<String> allowed = new HashSet<>(remote.buttons.keySet());
        allowed.addAll(layouts().templateKeys(remote));
        if (layout == null) {
            layout = layouts().baseline(remote);
        } else {
            layout.sanitize(allowed);
        }
        editing = true;
        if (modePager != null) {
            modePager.setSwipeEnabled(false);
        }
        poolCount = store.countPool(remote.uid);
        updateEditButton();
        editButton.setVisibility(View.GONE);
        modeGroup.setVisibility(View.GONE);
        saveButton.setVisibility(View.GONE);
        titleView.setText(R.string.ir_editor_title);
        editPanel.setVisibility(View.VISIBLE);
        editor = new IrRemoteEditor(this, scrollView, container, contentHost, remote, layout,
                new IrRemoteEditor.Listener() {
                    @Override
                    public void onLayoutChanged(IrLayout changed) {
                        if (remote != null) {
                            store.saveLayout(remote.uid, changed);
                        }
                    }

                    @Override
                    public void onSelectionChanged() {
                        updateEditPanel();
                    }

                    @Override
                    public void onButtonRemoved(String key) {
                        if (remote != null) {
                            store.removeButton(remote.uid, key);
                        }
                    }

                    @Override
                    public void onButtonsRestored(Map<String, IrSignal> buttons) {
                        if (remote != null) {
                            store.replaceButtons(remote.uid, buttons);
                        }
                    }

                    @Override
                    public void onLearnRequested(String key) {
                        requestLearn(key);
                    }
                });
        editor.render();
        updateEditPanel();
    }

    private void exitEditMode() {
        if (!editing) {
            return;
        }
        editing = false;
        if (editor != null) {
            editor.dispose();
            editor = null;
        }
        editPanel.setVisibility(View.GONE);
        editPanel.removeAllViews();
        viewMode = MODE_GRID;
        if (!preview && remote != null && settings != null) {
            settings.setIrRemoteMode(remote.uid, MODE_GRID);
        }
        renderSingle();
    }

    private Button editPanelButton(int textRes, boolean enabled, Runnable action) {
        return editPanelButton(getString(textRes), enabled, action);
    }

    private Button editPanelButton(String text, boolean enabled, Runnable action) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        b.setTextColor(enabled ? 0xFFE8EAF2 : 0x59E8EAF2);
        b.setBackgroundResource(R.drawable.glass_outline_chip);
        b.setEnabled(enabled);
        b.setPadding(dp(2), 0, dp(2), 0);
        b.setOnClickListener(v -> action.run());
        return b;
    }

    private void updateEditPanel() {
        if (!editing || editor == null) {
            return;
        }
        editPanel.removeAllViews();

        LinearLayout history = new LinearLayout(this);
        history.setOrientation(LinearLayout.HORIZONTAL);
        history.setBaselineAligned(false);
        history.addView(editPanelButton(R.string.ir_editor_undo, editor.canUndo(),
                () -> editor.undo()), weighted(1, 0));
        history.addView(editPanelButton(R.string.ir_editor_redo, editor.canRedo(),
                () -> editor.redo()), weighted(1, dp(4)));
        editPanel.addView(history, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        if (editor.isPlacing()) {
            LinearLayout placeRow = new LinearLayout(this);
            placeRow.setOrientation(LinearLayout.HORIZONTAL);
            placeRow.setBaselineAligned(false);
            placeRow.setGravity(Gravity.CENTER_VERTICAL);
            TextView placeHint = new TextView(this);
            placeHint.setText(getString(R.string.ir_editor_place_hint,
                    labelFor(editor.placingKey())));
            placeHint.setTextColor(0xFFFFD54F);
            placeHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            placeRow.addView(placeHint, new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            Button later = editPanelButton(R.string.ir_editor_place_later, true,
                    () -> editor.cancelPlacement());
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            llp.setMarginStart(dp(4));
            placeRow.addView(later, llp);
            editPanel.addView(placeRow, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        } else {
            LinearLayout context = new LinearLayout(this);
            context.setOrientation(LinearLayout.HORIZONTAL);
            context.setBaselineAligned(false);
            if (editor.hasCellSelection()) {
                context.addView(editPanelButton(R.string.ir_editor_width_minus, true,
                        () -> editor.resizeSelected(-1)), weighted(0.9f, 0));
                context.addView(editPanelButton(R.string.ir_editor_width_plus, true,
                        () -> editor.resizeSelected(1)), weighted(0.9f, dp(4)));
                context.addView(editPanelButton(R.string.ir_editor_learn, true,
                        () -> requestLearn(editor.selectedKey())), weighted(1.1f, dp(4)));
                context.addView(editPanelButton(R.string.ir_editor_to_extra, true,
                        () -> editor.removeSelectedToExtra()), weighted(1.3f, dp(4)));
            } else if (editor.hasRowSelection()) {
                int row = editor.selectedRow();
                int rows = editor.layout().rows().size();
                context.addView(editPanelButton(R.string.ir_editor_row_up, row > 0,
                        () -> editor.moveSelectedRowBy(-1)), weighted(0.6f, 0));
                context.addView(editPanelButton(R.string.ir_editor_row_down, row < rows - 1,
                        () -> editor.moveSelectedRowBy(1)), weighted(0.6f, dp(4)));
                context.addView(editPanelButton(R.string.ir_editor_add_row, true,
                        () -> editor.insertRowAfterSelected()), weighted(1.3f, dp(4)));
                context.addView(editPanelButton(R.string.ir_editor_delete_row,
                        editor.isSelectedRowEmpty(),
                        () -> editor.deleteSelectedRow()), weighted(1.6f, dp(4)));
            } else {
                context.addView(editPanelButton(R.string.ir_editor_add_row, true,
                        () -> editor.insertRowAfterSelected()), weighted(1, 0));
            }
            editPanel.addView(context, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            LinearLayout tools = new LinearLayout(this);
            tools.setOrientation(LinearLayout.HORIZONTAL);
            tools.setBaselineAligned(false);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            tlp.topMargin = dp(4);
            tools.addView(editPanelButton(getString(R.string.ir_editor_pool, poolCount), true,
                    this::openPool), weighted(0.95f, 0));
            tools.addView(editPanelButton(R.string.ir_similar_button, true,
                    this::openSimilar), weighted(0.95f, dp(4)));
            tools.addView(editPanelButton(R.string.ir_editor_template, true,
                    this::onRepickTemplate), weighted(1.1f, dp(4)));
            tools.addView(editPanelButton(R.string.ir_editor_remove, editor.hasCellSelection(),
                    () -> editor.removeSelectedButton()), weighted(1.2f, dp(4)));
            editPanel.addView(tools, tlp);
        }

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setBaselineAligned(false);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        alp.topMargin = dp(4);
        List<String> missing = editor.missingKeys();
        if (!missing.isEmpty() && !editor.isPlacing()) {
            actions.addView(editPanelButton(
                    getString(R.string.ir_editor_learn_all, missing.size()), true,
                    this::requestLearnBatch), weighted(1.4f, 0));
            actions.addView(editPanelButton(R.string.ir_editor_done, true,
                    this::exitEditMode), weighted(0.9f, dp(4)));
            actions.addView(editPanelButton(R.string.ir_editor_reset, true,
                    this::confirmResetLayout), weighted(1.1f, dp(4)));
        } else {
            actions.addView(editPanelButton(R.string.ir_editor_done, true,
                    this::exitEditMode), weighted(1, 0));
            actions.addView(editPanelButton(R.string.ir_editor_reset, true,
                    this::confirmResetLayout), weighted(1.4f, dp(4)));
        }
        editPanel.addView(actions, alp);
    }

    private void openPool() {
        if (!editing || remote == null) {
            return;
        }
        Intent intent = new Intent(this, IrSignalPoolActivity.class);
        intent.putExtra("uid", remote.uid);
        startActivityForResult(intent, REQUEST_POOL);
    }

    private void onRepickTemplate() {
        if (remote == null || editor == null) {
            return;
        }
        Intent intent = new Intent(this, IrLayoutGalleryActivity.class);
        if (remote.templateId != null && !remote.templateId.isEmpty()) {
            intent.putExtra(IrLayoutGalleryActivity.EXTRA_CURRENT_TEMPLATE, remote.templateId);
        }
        startActivityForResult(intent, REQUEST_TEMPLATE);
    }

    private void requestLearn(String key) {
        if (remote == null || editor == null || key == null || key.isEmpty()) {
            return;
        }
        pendingLearnKey = key;
        IrEmitterManager manager = IrEmitterManager.get();
        manager.init(this);
        emitter = manager.resolve();
        String emitterId = emitter != null ? emitter.id() : "";
        startActivityForResult(IrLearnActivity.intent(this, emitterId, labelFor(key)),
                REQUEST_LEARN);
    }

    private void requestLearnBatch() {
        if (remote == null || editor == null) {
            return;
        }
        List<String> missing = editor.missingKeys();
        if (missing.isEmpty()) {
            return;
        }
        IrEmitterManager manager = IrEmitterManager.get();
        manager.init(this);
        emitter = manager.resolve();
        String emitterId = emitter != null ? emitter.id() : "";
        String[] keys = missing.toArray(new String[0]);
        String[] labels = new String[keys.length];
        for (int i = 0; i < keys.length; i++) {
            labels[i] = labelFor(keys[i]);
        }
        startActivityForResult(IrLearnActivity.batchIntent(this, emitterId, keys, labels),
                REQUEST_LEARN_BATCH);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_LEARN) {
            String key = pendingLearnKey;
            pendingLearnKey = null;
            if (resultCode == RESULT_OK && data != null && key != null && editor != null) {
                IrSignal signal = IrLearnActivity.signalFromResult(data);
                if (signal != null) {
                    editor.applyLearnedSignal(key, signal);
                }
            }
            emitter = IrEmitterManager.get().resolve();
            setupEmitterChip();
            return;
        }
        if (requestCode == REQUEST_LEARN_BATCH) {
            if (resultCode == RESULT_OK && data != null && editor != null) {
                Map<String, IrSignal> batch = IrLearnActivity.batchSignalsFromResult(data);
                if (!batch.isEmpty()) {
                    editor.applyLearnedSignals(batch);
                }
            }
            emitter = IrEmitterManager.get().resolve();
            setupEmitterChip();
            return;
        }
        if (requestCode == REQUEST_TEMPLATE) {
            if (resultCode != RESULT_OK || data == null || remote == null || editor == null) {
                return;
            }
            String id = data.getStringExtra(IrLayoutGalleryActivity.EXTRA_TEMPLATE_ID);
            if (id == null || id.isEmpty()) {
                return;
            }
            final IrLayouts.Variant variant = layouts().byId(remote.deviceType, id);
            if (variant == null) {
                return;
            }
            if (id.equals(remote.templateId) && store.loadLayout(remote.uid) == null) {
                return;
            }
            new AlertDialog.Builder(this)
                    .setTitle(R.string.ir_template_change_title)
                    .setMessage(getString(R.string.ir_template_change_message, id))
                    .setPositiveButton(R.string.ir_template_change_action, (dialog, which) -> {
                        if (remote == null || editor == null) {
                            return;
                        }
                        remote.templateId = id;
                        store.setTemplateId(remote.uid, id);
                        store.removeLayout(remote.uid);
                        editor.resetLayout(layouts().baselineTemplate(variant));
                    })
                    .setNegativeButton(R.string.cancel, null)
                    .show();
            return;
        }
        if (requestCode != REQUEST_POOL || remote == null) {
            return;
        }
        IrRemote updated = store.load(remote.uid);
        if (updated != null) {
            remote.buttons.clear();
            remote.buttons.putAll(updated.buttons);
            remote.name = updated.name;
            remote.templateId = updated.templateId;
        }
        poolCount = store.countPool(remote.uid);
        String placeKey = resultCode == RESULT_OK && data != null
                ? data.getStringExtra(IrSignalPoolActivity.EXTRA_PLACE_KEY) : null;
        if (editing && editor != null) {
            if (placeKey != null && !placeKey.isEmpty()
                    && !editor.layout().placedKeys().contains(placeKey)) {
                editor.beginPlacement(placeKey);
            } else {
                editor.render();
                updateEditPanel();
            }
        } else if (updated != null) {
            renderSingle();
        }
    }

    private void confirmResetLayout() {
        if (remote == null) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.ir_editor_reset_title)
                .setMessage(R.string.ir_editor_reset_message)
                .setPositiveButton(R.string.ir_editor_reset_action, (dialog, which) -> {
                    store.removeLayout(remote.uid);
                    if (editor != null) {
                        editor.resetLayout(layouts().baseline(remote));
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private int modeForPage(IrRemote target) {
        boolean pagePreview = !store.isSaved(target.uid);
        if (pagePreview) {
            return MODE_GRID;
        }
        if (viewMode == MODE_MINI && target.canShowMini()) {
            return MODE_MINI;
        }
        if (viewMode == MODE_COMPACT && target.canShowCompact()) {
            return MODE_COMPACT;
        }
        return MODE_GRID;
    }

    private View buildPageView(IrRemote target, int mode) {
        int pad = dp(8);
        if (mode == MODE_MINI) {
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
        if (mode == MODE_COMPACT) {
            buildCompact(content, target);
        } else {
            buildFull(content, target);
        }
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
                pager.setPage(s, buildPageView(cached, modeForPage(cached)));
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
                            pager.setPage(s, buildPageView(result, modeForPage(result)));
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
        boolean modeChanged = viewMode != MODE_GRID;
        viewMode = MODE_GRID;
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
        updateSubtitle();
    }

    private void updateSubtitle() {
        if (subtitleView == null || remote == null) {
            return;
        }
        String text = getString(R.string.ir_badge) + " · " + remote.deviceType;
        if (remote.catalogRemoteId > 0) {
            text += " · " + getString(R.string.ir_remote_id, remote.catalogRemoteId);
        }
        subtitleView.setText(text);
    }

    private void promptRename() {
        if (remote == null || candidateMode || (preview && !customDraft)) {
            return;
        }
        final android.widget.EditText input = new android.widget.EditText(this);
        input.setSingleLine(true);
        input.setText(remote.name);
        input.setSelection(input.getText().length());
        new AlertDialog.Builder(this)
                .setTitle(R.string.rename_remote_title)
                .setView(input)
                .setPositiveButton(R.string.save_name, (dialog, which) -> {
                    if (remote == null) {
                        return;
                    }
                    String newName = input.getText().toString().trim();
                    if (newName.isEmpty()) {
                        return;
                    }
                    if (store.rename(remote.uid, newName)) {
                        remote.name = newName;
                        updateTitle();
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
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
        ChannelSwipeLayout swipe = targetRemote.has("ch_up") && targetRemote.has("ch_down")
                ? new ChannelSwipeLayout(this, 48) : null;
        LinearLayout mini;
        if (swipe != null) {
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
            powerRow.setBaselineAligned(false);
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

        if (swipe != null) {
            final MiniChannelVisual visual = new MiniChannelVisual(up, down);
            swipe.setSwipeListener(direction -> {
                visual.flash(direction);
                sendKey(targetRemote, direction > 0 ? "ch_up" : "ch_down");
            });
            swipe.setFeedbackListener(new ChannelSwipeLayout.FeedbackListener() {
                @Override
                public void onChannelPreview(int direction) {
                    visual.preview(direction);
                }

                @Override
                public void onChannelEnd() {
                    visual.end();
                }
            });
        }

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

    private void buildCompact(LinearLayout target, final IrRemote targetRemote) {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT));
        target.addView(root);

        // Верхний ряд: Power / Input или Mute / Menu
        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setBaselineAligned(false);
        topRow.setWeightSum(3f);
        String topLeft = targetRemote.has("power") ? "power"
                : (targetRemote.has("power_on") ? "power_on" : null);
        String topMid = targetRemote.has("mute") ? "mute"
                : (targetRemote.has("input") ? "input" : null);
        String topRight = targetRemote.has("menu") ? "menu"
                : (targetRemote.has("settings") ? "settings" : null);
        addCompactSlot(topRow, targetRemote, topLeft, 1f, 0);
        addCompactSlot(topRow, targetRemote, topMid, 1f, dp(6));
        addCompactSlot(topRow, targetRemote, topRight, 1f, dp(6));
        root.addView(topRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        // Центр: качели громкости слева, Back/Home по центру, качели каналов справа
        LinearLayout midRow = new LinearLayout(this);
        midRow.setOrientation(LinearLayout.HORIZONTAL);
        midRow.setBaselineAligned(false);
        midRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams midLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        midLp.topMargin = dp(12);
        midRow.addView(buildCompactRocker(targetRemote, "vol_up", "vol_down"),
                weighted(1f, 0));

        LinearLayout centerNav = new LinearLayout(this);
        centerNav.setOrientation(LinearLayout.VERTICAL);
        if (targetRemote.has("back")) {
            Button back = compactKeyButton(targetRemote, "back");
            centerNav.addView(back, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(52)));
        }
        if (targetRemote.has("home")) {
            Button home = compactKeyButton(targetRemote, "home");
            LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(52));
            hlp.topMargin = dp(6);
            centerNav.addView(home, hlp);
        } else if (targetRemote.has("exit")) {
            Button exit = compactKeyButton(targetRemote, "exit");
            LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(52));
            elp.topMargin = dp(6);
            centerNav.addView(exit, elp);
        }
        midRow.addView(centerNav, weighted(1f, dp(8)));
        midRow.addView(buildCompactRocker(targetRemote, "ch_up", "ch_down"),
                weighted(1f, dp(8)));
        root.addView(midRow, midLp);

        // Большой круглый DpadView
        DpadView dpad = new DpadView(this, null);
        dpad.setListener((action, keyCode) -> {
            if (action != KeyEvent.ACTION_DOWN) {
                return;
            }
            String key = null;
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                key = "up";
            } else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                key = "down";
            } else if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                key = "left";
            } else if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                key = "right";
            } else if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER) {
                key = "ok";
            }
            if (key != null && targetRemote.has(key)) {
                sendKey(targetRemote, key);
            }
        });
        LinearLayout.LayoutParams dpadLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        dpadLp.topMargin = dp(8);
        dpadLp.bottomMargin = dp(8);
        dpad.setMinimumHeight(dp(200));
        root.addView(dpad, dpadLp);

        // Нижний ряд: шторка 123 и шторка Ещё
        Set<String> primaryShown = new HashSet<>(Arrays.asList(
                "up", "down", "left", "right", "ok",
                "vol_up", "vol_down", "ch_up", "ch_down"));
        if (topLeft != null) {
            primaryShown.add(topLeft);
        }
        if (topMid != null) {
            primaryShown.add(topMid);
        }
        if (topRight != null) {
            primaryShown.add(topRight);
        }
        if (targetRemote.has("back")) {
            primaryShown.add("back");
        }
        if (targetRemote.has("home")) {
            primaryShown.add("home");
        } else if (targetRemote.has("exit")) {
            primaryShown.add("exit");
        }
        boolean hasNumbers = false;
        for (int n = 0; n <= 9; n++) {
            String nk = Integer.toString(n);
            if (targetRemote.has(nk)) {
                hasNumbers = true;
                primaryShown.add(nk);
            }
        }
        primaryShown.add("ch_prev");
        primaryShown.add("last");

        final List<String> moreKeys = new ArrayList<>();
        for (String key : targetRemote.buttons.keySet()) {
            if (!primaryShown.contains(key)) {
                moreKeys.add(key);
            }
        }

        LinearLayout bottomRow = new LinearLayout(this);
        bottomRow.setOrientation(LinearLayout.HORIZONTAL);
        bottomRow.setBaselineAligned(false);
        if (hasNumbers) {
            Button numBtn = bigButton("123");
            numBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            numBtn.setOnClickListener(v -> IrRemoteSheets.showNumbers(
                    this, targetRemote, key -> sendKey(targetRemote, key)));
            bottomRow.addView(numBtn, weighted(1f, 0));
        }
        if (!moreKeys.isEmpty()) {
            Button moreBtn = bigButton(getString(R.string.ir_extra_buttons)
                    + " (" + moreKeys.size() + ")");
            moreBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            moreBtn.setOnClickListener(v -> IrRemoteSheets.showMore(
                    this, targetRemote, moreKeys, key -> sendKey(targetRemote, key)));
            bottomRow.addView(moreBtn, weighted(1f, hasNumbers ? dp(8) : 0));
        }
        if (bottomRow.getChildCount() > 0) {
            root.addView(bottomRow, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(50)));
        }
    }

    private void addCompactSlot(LinearLayout row, IrRemote target, String key,
                                float weight, int marginStart) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(50), weight);
        lp.setMarginStart(marginStart);
        if (key != null && target.has(key)) {
            row.addView(compactKeyButton(target, key), lp);
        } else {
            row.addView(new View(this), lp);
        }
    }

    private LinearLayout buildCompactRocker(IrRemote target, String upKey, String downKey) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundResource(R.drawable.glass_outline_capsule);
        box.setClipToOutline(true);
        if (target.has(upKey)) {
            Button up = compactRockerButton(target, upKey);
            box.addView(up, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(52)));
        } else {
            box.addView(new View(this), new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(52)));
        }
        View divider = new View(this);
        divider.setBackgroundColor(0x33FFFFFF);
        box.addView(divider, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 1));
        if (target.has(downKey)) {
            Button down = compactRockerButton(target, downKey);
            box.addView(down, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(52)));
        } else {
            box.addView(new View(this), new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(52)));
        }
        return box;
    }

    private Button compactRockerButton(final IrRemote target, final String key) {
        Button b = new Button(this);
        styleKeyButton(b, key);
        b.setBackgroundResource(selectableBgRes());
        b.setPadding(dp(2), 0, dp(2), 0);
        b.setOnClickListener(v -> sendKey(target, key));
        return b;
    }

    private Button compactKeyButton(final IrRemote target, final String key) {
        Button b = new Button(this);
        styleKeyButton(b, key);
        b.setBackgroundResource(R.drawable.glass_outline_chip);
        b.setPadding(dp(4), 0, dp(4), 0);
        b.setOnClickListener(v -> sendKey(target, key));
        return b;
    }

    private int selectableBgRes() {
        TypedValue tv = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true);
        return tv.resourceId;
    }

    private IrLayouts layouts() {
        if (layouts == null) {
            layouts = IrLayouts.get(this);
        }
        return layouts;
    }

    private IrLayout layoutFor(IrRemote target) {
        if (target == null) {
            return new IrLayout();
        }
        if (editing && editor != null && target == remote) {
            return editor.layout();
        }
        IrLayout override = store.loadLayout(target.uid);
        if (override != null) {
            Set<String> allowed = new HashSet<>(target.buttons.keySet());
            override.sanitize(allowed);
            return override;
        }
        return layouts().baseline(target);
    }

    private void buildFull(LinearLayout target, IrRemote targetRemote) {
        IrLayout layout = layoutFor(targetRemote);
        for (IrLayout.Row row : layout.rows()) {
            addLayoutRow(target, targetRemote, row);
        }
        List<String> extra = layout.extraKeys(targetRemote.buttons.keySet());
        if (!extra.isEmpty()) {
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

    private void addLayoutRow(LinearLayout target, IrRemote targetRemote, IrLayout.Row layoutRow) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(false);
        row.setWeightSum(IrLayout.COLUMNS);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rlp.bottomMargin = dp(4);
        row.setLayoutParams(rlp);
        for (IrLayout.Cell cell : layoutRow.cells) {
            boolean hasButton = cell.hasKey() && targetRemote.has(cell.key);
            if (hasButton) {
                Button b = new Button(this);
                styleKeyButton(b, cell.key);
                b.setBackgroundResource(R.drawable.glass_outline_chip);
                b.setPadding(dp(2), 0, dp(2), 0);
                final String key = cell.key;
                b.setOnClickListener(v -> sendKey(targetRemote, key));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(50), cell.span);
                lp.setMarginStart(dp(2));
                lp.setMarginEnd(dp(2));
                row.addView(b, lp);
            } else {
                View spacer = new View(this);
                row.addView(spacer, new LinearLayout.LayoutParams(0, dp(50), cell.span));
            }
        }
        int slack = layoutRow.slack();
        if (slack > 0) {
            View spacer = new View(this);
            row.addView(spacer, new LinearLayout.LayoutParams(0, dp(50), slack));
        }
        target.addView(row);
    }

    private void addFullRow(LinearLayout target, IrRemote targetRemote,
                            List<LayoutSlot> slots) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(false);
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
                styleKeyButton(b, slot.key);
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

    public static int textColorFor(String key) {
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

    public static String glyphFor(String key) {
        if (key == null) {
            return "";
        }
        switch (key) {
            case "power":
                return "\uE001";
            case "up":
                return "\uE002";
            case "down":
                return "\uE003";
            case "left":
                return "\uE004";
            case "right":
                return "\uE005";
            case "play":
                return "\uE006";
            case "pause":
                return "\uE007";
            case "play_pause":
                return "\uE008";
            case "stop":
                return "\uE009";
            case "rew":
                return "\uE00A";
            case "ff":
                return "\uE00B";
            case "prev":
                return "\uE00C";
            case "next":
                return "\uE00D";
            case "record":
                return "\uE00E";
            case "eject":
                return "\uE00F";
            case "mute":
                return "\uE010";
            case "back":
                return "\uE011";
            case "home":
                return "\uE012";
            case "menu":
                return "\uE013";
            case "settings":
                return "\uE014";
            case "info":
                return "\uE015";
            case "input":
                return "\uE016";
            default:
                return labelFor(key);
        }
    }

    public static void styleKeyButton(Button b, String key) {
        String glyph = glyphFor(key);
        boolean isIcon = glyph.length() == 1 && glyph.charAt(0) >= 0xE001 && glyph.charAt(0) <= 0xE018;
        b.setText(glyph);
        b.setAllCaps(false);
        b.setTypeface(FontMode.remoteGlyphFont(b.getContext(), false));
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, isIcon ? 19 : 13);
        b.setTextColor(textColorFor(key));
        b.setSingleLine(true);
    }

    public static String labelFor(String key) {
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
        sendKey(target, key, true);
    }

    private void sendKey(final IrRemote target, final String key, boolean haptic) {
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
        if (haptic) {
            performHaptic();
        }
        final IrTransport sentWith = emitter;
        sentWith.send(signal, (ok, detail) -> {
            if (destroyed || isFinishing() || emitter != sentWith) {
                return;
            }
            if (ok) {
                hideErrorBanner();
            } else {
                lastFailedTarget = target;
                lastFailedKey = key;
                if (errorBanner != null && errorBannerText != null) {
                    String reason = detail == null || detail.trim().isEmpty()
                            ? getString(R.string.ir_send_failed_unknown) : detail.trim();
                    errorBannerText.setText(getString(R.string.ir_send_failed_banner, reason));
                    errorBanner.setVisibility(View.VISIBLE);
                }
            }
        });
    }

    private void performHaptic() {
        View anchor = contentHost != null ? contentHost : getWindow().getDecorView();
        if (anchor != null) {
            anchor.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        }
    }

    /** Armed highlight while swiping + double-blink when the channel key fires. */
    private final class MiniChannelVisual {
        private final Button up;
        private final Button down;
        private boolean armedUp;
        private boolean armedDown;
        private boolean blinkingUp;
        private boolean blinkingDown;
        private int genUp;
        private int genDown;

        MiniChannelVisual(Button up, Button down) {
            this.up = up;
            this.down = down;
        }

        void preview(int direction) {
            applyArmed(true, direction > 0, up);
            applyArmed(false, direction < 0, down);
        }

        void end() {
            applyArmed(true, false, up);
            applyArmed(false, false, down);
        }

        void flash(int direction) {
            boolean isUp = direction > 0;
            Button b = isUp ? up : down;
            applyArmed(isUp, false, b);
            int gen = isUp ? ++genUp : ++genDown;
            if (isUp) {
                blinkingUp = true;
            } else {
                blinkingDown = true;
            }
            b.animate().cancel();
            blinkStage(b, isUp, gen, 0);
        }

        private void blinkStage(Button b, boolean isUp, int gen, int stage) {
            if (!stillCurrent(isUp, gen)) {
                return;
            }
            float alpha;
            float scale;
            long duration;
            switch (stage) {
                case 0:
                    alpha = 0.35f;
                    scale = 0.96f;
                    duration = 55;
                    break;
                case 1:
                    alpha = 1f;
                    scale = 1f;
                    duration = 85;
                    break;
                case 2:
                    alpha = 0.4f;
                    scale = 0.96f;
                    duration = 55;
                    break;
                default:
                    alpha = 1f;
                    scale = 1f;
                    duration = 120;
                    break;
            }
            b.animate().alpha(alpha).scaleX(scale).scaleY(scale).setDuration(duration)
                    .withEndAction(() -> {
                        if (stage >= 3) {
                            finishBlink(b, isUp, gen);
                        } else {
                            blinkStage(b, isUp, gen, stage + 1);
                        }
                    })
                    .start();
        }

        private void finishBlink(Button b, boolean isUp, int gen) {
            if (!stillCurrent(isUp, gen)) {
                return;
            }
            if (isUp) {
                blinkingUp = false;
            } else {
                blinkingDown = false;
            }
            boolean armed = isUp ? armedUp : armedDown;
            b.setAlpha(armed ? 0.72f : 1f);
            b.setScaleX(armed ? 0.97f : 1f);
            b.setScaleY(armed ? 0.97f : 1f);
        }

        private boolean stillCurrent(boolean isUp, int gen) {
            return isUp ? gen == genUp : gen == genDown;
        }

        private void applyArmed(boolean isUp, boolean armed, Button b) {
            boolean current = isUp ? armedUp : armedDown;
            if (current == armed) {
                return;
            }
            if (isUp) {
                armedUp = armed;
            } else {
                armedDown = armed;
            }
            boolean blinking = isUp ? blinkingUp : blinkingDown;
            if (blinking) {
                return;
            }
            b.setAlpha(armed ? 0.72f : 1f);
            b.setScaleX(armed ? 0.97f : 1f);
            b.setScaleY(armed ? 0.97f : 1f);
        }
    }

    private static boolean isVolumeKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN;
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (isVolumeKey(keyCode) && remote != null && remote.hasVolumePair()) {
            long now = SystemClock.uptimeMillis();
            if (event.getRepeatCount() == 0 || now - lastVolumeRepeat >= VOLUME_REPEAT_MS) {
                sendKey(remote, keyCode == KeyEvent.KEYCODE_VOLUME_UP ? "vol_up" : "vol_down",
                        event.getRepeatCount() == 0);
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

    @Override
    public void onBackPressed() {
        if (editing) {
            exitEditMode();
            return;
        }
        super.onBackPressed();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        if (editor != null) {
            editor.dispose();
            editor = null;
        }
        emitter = null;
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

}
