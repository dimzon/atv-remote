/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;
import io.github.dimzon.atvremote.ir.IrEmitterManager;
import io.github.dimzon.atvremote.ir.IrTransport;
import io.github.dimzon.atvremote.ui.EmitterPickerSheet;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** TV IR catalog: inline unpack progress, search, recent chips, autopick card. */
public final class IrCatalogActivity extends Activity {
    private static final String PREFS = "atv-ui";
    private static final String RECENT_KEY = "ir_recent_queries";
    private static final int MAX_RECENT = 8;
    private static final int REQUEST_CUSTOM_TEMPLATE = 5001;
    private static final String[] DEFAULT_BRANDS = {
            "LG", "Samsung", "Sony", "TCL", "Xiaomi", "Philips", "Hisense"
    };

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<IrCatalog.Item> items = new ArrayList<>();
    private IrRemoteStore store;
    private IrCatalog catalog;
    private EditText search;
    private ListView list;
    private TextView empty;
    private View loading;
    private ProgressBar loadingBar;
    private View errorBox;
    private TextView errorText;
    private View chipsScroll;
    private LinearLayout chips;
    private ArrayAdapter<IrCatalog.Item> adapter;
    private int generation;
    private boolean destroyed;
    private boolean selecting;
    private String shownQuery = "";
    private final Runnable doSearch = this::runSearch;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_ir_catalog);
        Insets.apply(this);
        store = new IrRemoteStore(this);
        ((TextView) findViewById(R.id.top_title)).setText(R.string.ir_catalog_title);
        findViewById(R.id.top_back).setOnClickListener(v -> finish());
        search = findViewById(R.id.ir_search);
        list = findViewById(R.id.ir_list);
        empty = findViewById(R.id.ir_empty);
        loading = findViewById(R.id.ir_loading);
        loadingBar = findViewById(R.id.ir_loading_bar);
        errorBox = findViewById(R.id.ir_error);
        errorText = findViewById(R.id.ir_error_text);
        chipsScroll = findViewById(R.id.ir_chips_scroll);
        chips = findViewById(R.id.ir_chips);
        findViewById(R.id.ir_retry).setOnClickListener(v -> loadCatalog());
        setupEmitterChip();
        findViewById(R.id.ir_catalog_custom).setOnClickListener(v -> {
            Intent intent = new Intent(this, IrLayoutGalleryActivity.class);
            startActivityForResult(intent, REQUEST_CUSTOM_TEMPLATE);
        });

        adapter = new ArrayAdapter<IrCatalog.Item>(this, R.layout.item_ir_remote, items) {
            @Override
            public int getViewTypeCount() {
                return 2;
            }

            @Override
            public int getItemViewType(int position) {
                return items.get(position).remoteId < 0 ? 0 : 1;
            }

            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                IrCatalog.Item item = items.get(position);
                if (item.remoteId < 0) {
                    View view = convertView != null ? convertView
                            : getLayoutInflater().inflate(R.layout.item_ir_autopick, parent, false);
                    ((TextView) view.findViewById(R.id.ir_auto_title)).setText(item.brand);
                    ((TextView) view.findViewById(R.id.ir_auto_subtitle)).setText(item.model);
                    return view;
                }
                View view = convertView != null ? convertView
                        : getLayoutInflater().inflate(R.layout.item_ir_remote, parent, false);
                ((TextView) view.findViewById(R.id.ir_brand)).setText(item.brand);
                ((TextView) view.findViewById(R.id.ir_model)).setText(item.model);
                TextView idView = view.findViewById(R.id.ir_id);
                if (item.remoteId > 0) {
                    idView.setVisibility(View.VISIBLE);
                    idView.setText(getString(R.string.ir_remote_id, item.remoteId));
                } else {
                    idView.setVisibility(View.GONE);
                }
                return view;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> {
            IrCatalog.Item item = items.get(position);
            if (item.remoteId < 0) {
                addRecent(search.getText().toString());
                Intent intent = new Intent(this, IrAutoPickActivity.class);
                intent.putExtra("query", search.getText().toString());
                startActivity(intent);
            } else {
                select(position);
            }
        });
        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                ui.removeCallbacks(doSearch);
                ui.postDelayed(doSearch, 250);
            }
        });
        renderChips();
        loadCatalog();
    }

    private void loadCatalog() {
        if (destroyed) {
            return;
        }
        errorBox.setVisibility(View.GONE);
        empty.setVisibility(View.GONE);
        list.setVisibility(View.GONE);
        loading.setVisibility(View.VISIBLE);
        loadingBar.setProgress(0);
        io.execute(() -> {
            try {
                File file = IrCatalogUnpacker.ensureCatalog(this, (written, total) ->
                        ui.post(() -> {
                            if (!destroyed && total > 0) {
                                loadingBar.setProgress((int) (written * 1000 / total));
                            }
                        }));
                final IrCatalog opened = new IrCatalog(file);
                ui.post(() -> {
                    if (destroyed) {
                        io.execute(opened::close);
                        return;
                    }
                    catalog = opened;
                    loading.setVisibility(View.GONE);
                    list.setVisibility(View.VISIBLE);
                    runSearch();
                });
            } catch (Exception e) {
                ui.post(() -> {
                    if (!destroyed) {
                        showError(e);
                    }
                });
            }
        });
    }

    private void showError(Exception e) {
        loading.setVisibility(View.GONE);
        list.setVisibility(View.GONE);
        empty.setVisibility(View.GONE);
        errorBox.setVisibility(View.VISIBLE);
        errorText.setText(getString(R.string.ir_catalog_load_failed,
                String.valueOf(e.getMessage())));
    }

    private void runSearch() {
        if (catalog == null) {
            return;
        }
        final String q = search.getText().toString();
        final int gen = ++generation;
        io.execute(() -> {
            List<IrCatalog.Item> found;
            int total;
            int testTotal;
            try {
                found = catalog.searchTv(q, 150);
                total = catalog.countTv(q);
                testTotal = total > 0 ? catalog.countTestCandidates(q) : 0;
            } catch (RuntimeException e) {
                found = new ArrayList<>();
                total = 0;
                testTotal = 0;
            }
            final List<IrCatalog.Item> result = found;
            final int totalCount = total;
            final int testCount = testTotal;
            ui.post(() -> {
                if (destroyed || gen != generation) {
                    return;
                }
                shownQuery = q;
                items.clear();
                if (totalCount > 0) {
                    items.add(new IrCatalog.Item(-1,
                            getString(R.string.ir_autopick_title),
                            getString(R.string.ir_autopick_subtitle, testCount), 0));
                }
                items.addAll(result);
                adapter.notifyDataSetChanged();
                empty.setVisibility(totalCount == 0 ? View.VISIBLE : View.GONE);
            });
        });
    }

    private void renderChips() {
        chips.removeAllViews();
        List<String> recent = recentQueries();
        if (recent.isEmpty()) {
            for (String brand : DEFAULT_BRANDS) {
                recent.add(brand);
            }
        }
        chipsScroll.setVisibility(recent.isEmpty() ? View.GONE : View.VISIBLE);
        for (String query : recent) {
            TextView chip = new TextView(this);
            chip.setText(query);
            chip.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12.5f);
            chip.setTextColor(getColor(R.color.color_text_primary));
            chip.setPadding(dp(10), dp(6), dp(10), dp(6));
            chip.setBackgroundResource(R.drawable.glass_outline_chip);
            chip.setClickable(true);
            chip.setFocusable(true);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.setMarginEnd(dp(6));
            chip.setOnClickListener(v -> {
                search.setText(query);
                search.setSelection(query.length());
            });
            chips.addView(chip, lp);
        }
    }

    private void setupEmitterChip() {
        Button chip = findViewById(R.id.ir_catalog_emitter_chip);
        if (chip == null) {
            return;
        }
        IrEmitterManager manager = IrEmitterManager.get();
        manager.init(this);
        List<IrTransport> transports = manager.transports();
        chip.setVisibility(transports.size() > 1 ? View.VISIBLE : View.GONE);
        if (transports.size() <= 1) {
            return;
        }
        IrTransport active = manager.resolve();
        chip.setText(getString(R.string.ir_emitter_chip_label, manager.displayName(active)));
        chip.setOnClickListener(v -> EmitterPickerSheet.show(this, transport -> setupEmitterChip()));
    }

    private List<String> recentQueries() {
        String raw = getApplicationContext().getSharedPreferences(PREFS, MODE_PRIVATE)
                .getString(RECENT_KEY, "");
        List<String> out = new ArrayList<>();
        if (!raw.isEmpty()) {
            for (String part : raw.split("\n")) {
                if (!part.trim().isEmpty()) {
                    out.add(part.trim());
                }
            }
        }
        return out;
    }

    private void addRecent(String query) {
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) {
            return;
        }
        List<String> recent = recentQueries();
        recent.remove(q);
        recent.add(0, q);
        while (recent.size() > MAX_RECENT) {
            recent.remove(recent.size() - 1);
        }
        SharedPreferences prefs =
                getApplicationContext().getSharedPreferences(PREFS, MODE_PRIVATE);
        prefs.edit().putString(RECENT_KEY, joinLines(recent)).apply();
        renderChips();
    }

    private static String joinLines(List<String> values) {
        StringBuilder sb = new StringBuilder();
        for (String value : values) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(value);
        }
        return sb.toString();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void select(int position) {
        if (selecting || catalog == null || position < 0 || position >= items.size()) {
            return;
        }
        final IrCatalog.Item item = items.get(position);
        if (item.remoteId < 0) {
            return;
        }
        List<Integer> ids = new ArrayList<>();
        int candidateIndex = 0;
        for (int i = 0; i < items.size(); i++) {
            int rid = items.get(i).remoteId;
            if (rid < 0) {
                continue;
            }
            if (i < position) {
                candidateIndex++;
            }
            ids.add(rid);
        }
        final int[] candidateIds = new int[ids.size()];
        for (int i = 0; i < candidateIds.length; i++) {
            candidateIds[i] = ids.get(i);
        }
        final int index = candidateIndex;
        final String query = shownQuery;
        selecting = true;
        io.execute(() -> {
            try {
                final IrRemote remote = catalog.loadRemote(item);
                store.savePreview(remote);
                ui.post(() -> {
                    if (destroyed) {
                        return;
                    }
                    addRecent(query);
                    Intent intent = new Intent(this, IrRemoteActivity.class);
                    intent.putExtra("uid", remote.uid);
                    intent.putExtra(IrRemoteActivity.EXTRA_CANDIDATE_IDS, candidateIds);
                    intent.putExtra(IrRemoteActivity.EXTRA_CANDIDATE_QUERY, query);
                    intent.putExtra(IrRemoteActivity.EXTRA_CANDIDATE_INDEX, index);
                    startActivity(intent);
                });
            } catch (RuntimeException e) {
                ui.post(() -> {
                    if (destroyed) {
                        return;
                    }
                    selecting = false;
                    list.setVisibility(View.GONE);
                    showError(e);
                });
            }
        });
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_CUSTOM_TEMPLATE || resultCode != RESULT_OK || data == null) {
            return;
        }
        String templateId = data.getStringExtra(IrLayoutGalleryActivity.EXTRA_TEMPLATE_ID);
        if (templateId == null || templateId.isEmpty()) {
            return;
        }
        String uid = "custom-" + UUID.randomUUID();
        IrRemote draft = new IrRemote(uid, getString(R.string.ir_custom_default_name),
                "", "", "TV", new LinkedHashMap<String, IrSignal>(), templateId, 0);
        store.savePreview(draft);
        Intent intent = new Intent(this, IrRemoteActivity.class);
        intent.putExtra("uid", uid);
        intent.putExtra(IrRemoteActivity.EXTRA_CUSTOM_DRAFT, true);
        startActivity(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        selecting = false;
        renderChips();
        setupEmitterChip();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        ui.removeCallbacks(doSearch);
        if (catalog != null) {
            io.execute(catalog::close);
        }
        if (io != null) {
            io.shutdown();
        }
        if (store != null) {
            store.close();
        }
        super.onDestroy();
    }
}
