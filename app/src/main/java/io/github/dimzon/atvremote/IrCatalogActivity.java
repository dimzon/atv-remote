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
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** TV catalog search/selection; runs queries off the main thread. */
public final class IrCatalogActivity extends Activity {
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<IrCatalog.Item> items = new ArrayList<>();
    private IrRemoteStore store;
    private IrCatalog catalog;
    private EditText search;
    private ListView list;
    private TextView empty;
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
        search = findViewById(R.id.ir_search);
        list = findViewById(R.id.ir_list);
        empty = findViewById(R.id.ir_empty);
        adapter = new ArrayAdapter<IrCatalog.Item>(this, R.layout.item_ir_remote, items) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                View view = convertView != null ? convertView
                        : getLayoutInflater().inflate(R.layout.item_ir_remote, parent, false);
                IrCatalog.Item item = items.get(position);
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
        io.execute(() -> {
            try {
                File file = IrCatalogUnpacker.ensureCatalog(this);
                final IrCatalog opened = new IrCatalog(file);
                ui.post(() -> {
                    if (destroyed) {
                        io.execute(opened::close);
                        return;
                    }
                    catalog = opened;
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
                    Intent intent = new Intent(this, IrRemoteActivity.class);
                    intent.putExtra("uid", remote.uid);
                    intent.putExtra(IrRemoteActivity.EXTRA_CANDIDATE_IDS, candidateIds);
                    intent.putExtra(IrRemoteActivity.EXTRA_CANDIDATE_QUERY, query);
                    intent.putExtra(IrRemoteActivity.EXTRA_CANDIDATE_INDEX, index);
                    startActivity(intent);
                    // Stay here so Back from the remote returns to the search results.
                });
            } catch (RuntimeException e) {
                ui.post(() -> {
                    if (destroyed) {
                        return;
                    }
                    selecting = false;
                    Toast.makeText(this,
                            getString(R.string.ir_catalog_load_failed, String.valueOf(e.getMessage())),
                            Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private void showError(Exception e) {
        new AlertDialog.Builder(this)
                .setTitle(R.string.ir_catalog_title)
                .setMessage(getString(R.string.ir_catalog_load_failed, String.valueOf(e.getMessage())))
                .setPositiveButton(android.R.string.ok, (d, w) -> finish())
                .show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        selecting = false;
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        ui.removeCallbacks(doSearch);
        if (catalog != null) {
            io.execute(catalog::close);
        }
        io.shutdown();
        if (store != null) {
            store.close();
        }
        super.onDestroy();
    }
}
