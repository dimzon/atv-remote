/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import io.github.dimzon.atvremote.ir.IrEmitterManager;
import io.github.dimzon.atvremote.ir.IrEmitterRecord;
import io.github.dimzon.atvremote.ir.ProbeCallback;
import io.github.dimzon.atvremote.ir.IrTransport;
import java.util.List;

/** Список встроенного и сетевых ИК-излучателей: выбор активного, проверка, правка, удаление. */
public final class IrEmittersActivity extends Activity {
    private IrEmitterManager manager;
    private UiSettings settings;
    private LinearLayout list;
    private TextView phoneRow;
    private TextView empty;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_ir_emitters);
        Insets.apply(this);
        manager = IrEmitterManager.get();
        manager.init(this);
        settings = new UiSettings(this);
        ((TextView) findViewById(R.id.top_title)).setText(R.string.ir_emitters_title);
        findViewById(R.id.top_back).setOnClickListener(v -> finish());
        phoneRow = findViewById(R.id.ir_emitters_phone);
        list = findViewById(R.id.ir_emitters_list);
        empty = findViewById(R.id.ir_emitters_empty);
        findViewById(R.id.ir_emitters_add).setOnClickListener(
                v -> startActivityForResult(new Intent(this, AddIrEmitterActivity.class), 1));
        findViewById(R.id.ir_emitters_import).setOnClickListener(
                v -> startActivityForResult(new Intent(this, IrImportActivity.class)
                        .putExtra(IrImportActivity.EXTRA_PICK, true), 2));
        phoneRow.setOnClickListener(v -> {
            settings.setIrDefaultEmitter("phone");
            render();
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        render();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        render();
    }

    private void render() {
        boolean hasPhone = IrEmitter.isAvailable(this);
        phoneRow.setVisibility(hasPhone ? View.VISIBLE : View.GONE);
        String pref = settings.irDefaultEmitter();
        String active = pref.isEmpty() ? (hasPhone ? "phone" : "") : pref;

        list.removeAllViews();
        List<IrEmitterRecord> records = manager.store().list();
        empty.setVisibility(records.isEmpty() ? View.VISIBLE : View.GONE);
        for (IrEmitterRecord r : records) {
            View row = LayoutInflater.from(this).inflate(R.layout.item_ir_emitter, list, false);
            TextView name = row.findViewById(R.id.ir_emitter_row_name);
            TextView summary = row.findViewById(R.id.ir_emitter_row_summary);
            name.setText(r.name + " · " + manager.typeLabel(r.type));
            boolean isActive = Long.toString(r.uid).equals(active);
            summary.setText(manager.summary(r) + (isActive ? " · " + getString(R.string.ir_emitter_active) : ""));
            summary.setTextColor(getColor(isActive ? R.color.color_success : R.color.color_text_secondary));
            row.setOnClickListener(v -> showActions(r));
            list.addView(row);
        }
    }

    private void showActions(IrEmitterRecord r) {
        String[] items = {
                getString(R.string.ir_emitter_make_active),
                getString(R.string.ir_emitter_check),
                getString(R.string.ir_emitter_share),
                getString(R.string.ir_emitter_edit),
                getString(R.string.ir_emitter_delete)
        };
        new AlertDialog.Builder(this)
                .setTitle(r.name)
                .setItems(items, (dialog, which) -> {
                    if (which == 0) {
                        settings.setIrDefaultEmitter(Long.toString(r.uid));
                        render();
                    } else if (which == 1) {
                        check(r);
                    } else if (which == 2) {
                        IrArchiveShare.shareEmitter(this, r);
                    } else if (which == 3) {
                        Intent i = new Intent(this, AddIrEmitterActivity.class);
                        i.putExtra(AddIrEmitterActivity.EXTRA_UID, r.uid);
                        startActivityForResult(i, 1);
                    } else if (which == 4) {
                        confirmDelete(r);
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void check(IrEmitterRecord r) {
        IrTransport t = manager.byId(r.transportId());
        if (t == null) {
            Toast.makeText(this, R.string.ir_emitter_no_drivers, Toast.LENGTH_SHORT).show();
            return;
        }
        t.probe((ok, detail) -> Toast.makeText(this,
                ok ? getString(R.string.ir_emitter_probe_ok)
                        : getString(R.string.ir_emitter_probe_fail,
                                detail == null ? "" : detail),
                Toast.LENGTH_SHORT).show());
    }

    private void confirmDelete(IrEmitterRecord r) {
        new AlertDialog.Builder(this)
                .setMessage(getString(R.string.ir_emitter_delete_confirm, r.name))
                .setPositiveButton(R.string.ir_emitter_delete, (dialog, which) -> {
                    manager.store().delete(r.uid);
                    manager.invalidate(r.uid);
                    render();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }
}
