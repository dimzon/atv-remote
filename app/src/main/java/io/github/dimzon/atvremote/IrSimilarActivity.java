/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/** Lists catalog TV remotes sharing actual IR signals with the saved remote. */
public final class IrSimilarActivity extends Activity {
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<IrCatalog.SimilarRemote> items = new ArrayList<>();
    private IrRemoteStore store;
    private IrCatalog catalog;
    private ListView list;
    private TextView empty;
    private TextView status;
    private ArrayAdapter<IrCatalog.SimilarRemote> adapter;
    private boolean destroyed;
    private boolean selecting;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_ir_similar);
        Insets.apply(this);
        ((TextView) findViewById(R.id.top_title)).setText(R.string.ir_similar_title);
        findViewById(R.id.top_back).setOnClickListener(v -> finish());
        store = new IrRemoteStore(this);
        String uid = getIntent().getStringExtra("uid");
        if (uid == null) {
            finish();
            return;
        }
        final IrRemote target = store.load(uid);
        if (target == null) {
            finish();
            return;
        }
        TextView source = findViewById(R.id.ir_similar_source);
        source.setText(getString(R.string.ir_similar_source, target.name));
        status = findViewById(R.id.ir_similar_status);
        status.setText(R.string.ir_similar_searching);
        list = findViewById(R.id.ir_similar_list);
        empty = findViewById(R.id.ir_similar_empty);
        adapter = new ArrayAdapter<IrCatalog.SimilarRemote>(
                this, R.layout.item_ir_remote, items) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                View view = convertView != null ? convertView
                        : getLayoutInflater().inflate(R.layout.item_ir_remote, parent, false);
                IrCatalog.SimilarRemote row = items.get(position);
                ((TextView) view.findViewById(R.id.ir_brand)).setText(row.item.brand);
                ((TextView) view.findViewById(R.id.ir_model)).setText(row.item.model);
                TextView idView = view.findViewById(R.id.ir_id);
                idView.setVisibility(View.VISIBLE);
                idView.setText(getString(R.string.ir_remote_id, row.item.remoteId));
                TextView shared = view.findViewById(R.id.ir_shared);
                shared.setVisibility(View.VISIBLE);
                shared.setText(getString(R.string.ir_similar_shared, row.sharedSignals));
                return view;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> select(position));

        io.execute(() -> {
            try {
                File file = IrCatalogUnpacker.ensureCatalog(this);
                final IrCatalog opened = new IrCatalog(file);
                final List<IrCatalog.SimilarRemote> found = opened.findSimilar(
                        file, target.buttons, target.catalogRemoteId);
                ui.post(() -> {
                    if (destroyed) {
                        try {
                            io.execute(opened::close);
                        } catch (RejectedExecutionException ignored) {
                            opened.close();
                        }
                        return;
                    }
                    catalog = opened;
                    items.clear();
                    items.addAll(found);
                    adapter.notifyDataSetChanged();
                    if (found.isEmpty()) {
                        status.setText("");
                        list.setVisibility(View.GONE);
                        empty.setVisibility(View.VISIBLE);
                    } else {
                        status.setText(getString(R.string.ir_similar_found, found.size()));
                        empty.setVisibility(View.GONE);
                        list.setVisibility(View.VISIBLE);
                    }
                });
            } catch (Exception e) {
                ui.post(() -> {
                    if (destroyed) {
                        return;
                    }
                    status.setText(getString(R.string.ir_catalog_load_failed,
                            String.valueOf(e.getMessage())));
                    list.setVisibility(View.GONE);
                    empty.setVisibility(View.GONE);
                });
            }
        });
    }

    private void select(int position) {
        if (selecting || catalog == null || position < 0 || position >= items.size()) {
            return;
        }
        selecting = true;
        final IrCatalog.Item item = items.get(position).item;
        final int[] candidateIds = new int[items.size()];
        for (int i = 0; i < candidateIds.length; i++) {
            candidateIds[i] = items.get(i).item.remoteId;
        }
        final int candidateIndex = position;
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
                    intent.putExtra(IrRemoteActivity.EXTRA_CANDIDATE_QUERY, "");
                    intent.putExtra(IrRemoteActivity.EXTRA_CANDIDATE_INDEX, candidateIndex);
                    startActivity(intent);
                });
            } catch (RuntimeException e) {
                ui.post(() -> {
                    if (destroyed) {
                        return;
                    }
                    selecting = false;
                    Toast.makeText(this,
                            getString(R.string.ir_catalog_load_failed,
                                    String.valueOf(e.getMessage())),
                            Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        selecting = false;
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        if (catalog != null) {
            try {
                io.execute(catalog::close);
            } catch (RejectedExecutionException ignored) {
                catalog.close();
            }
        }
        io.shutdown();
        if (store != null) {
            store.close();
        }
        super.onDestroy();
    }
}
