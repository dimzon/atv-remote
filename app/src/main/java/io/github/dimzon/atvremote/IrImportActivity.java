/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;
import java.io.IOException;
import java.io.InputStream;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Handles incoming .pstr archives from file managers (ACTION_VIEW) and from
 * the in-app "Import remote from file" entry (EXTRA_PICK). Shows a
 * confirmation with remote metadata before saving a fresh UID.
 */
public final class IrImportActivity extends Activity {
    public static final String EXTRA_PICK = "pick_file";
    private static final int REQ_PICK = 5001;
    private static final int STATE_LOADING = 1;
    private static final int STATE_CONFIRM = 2;
    private static final int STATE_ERROR = 3;

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private ProgressBar progress;
    private TextView status;
    private TextView details;
    private Button primary;
    private Button secondary;
    private IrRemoteArchiveCodec.ParsedArchive pending;
    private int state = STATE_LOADING;
    private boolean destroyed;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_ir_import);
        Insets.apply(this);
        ((TextView) findViewById(R.id.top_title)).setText(R.string.ir_import_title);
        findViewById(R.id.top_back).setOnClickListener(v -> finish());
        progress = findViewById(R.id.ir_import_progress);
        status = findViewById(R.id.ir_import_status);
        details = findViewById(R.id.ir_import_details);
        primary = findViewById(R.id.ir_import_primary);
        secondary = findViewById(R.id.ir_import_secondary);
        primary.setOnClickListener(v -> {
            if (state == STATE_CONFIRM) {
                importPending();
            } else if (state == STATE_ERROR) {
                pickFile();
            }
        });
        secondary.setOnClickListener(v -> finish());
        handleIntent(getIntent());
    }

    private void handleIntent(Intent intent) {
        if (intent == null) {
            showError(R.string.ir_import_error_not_ours);
            return;
        }
        Uri data = intent.getData();
        if (data != null) {
            loadUri(data);
            return;
        }
        if (intent.getBooleanExtra(EXTRA_PICK, false)) {
            pickFile();
            return;
        }
        showError(R.string.ir_import_error_not_ours);
    }

    private void pickFile() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        try {
            startActivityForResult(intent, REQ_PICK);
        } catch (RuntimeException e) {
            showError(R.string.ir_import_error_io);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PICK) {
            return;
        }
        if (resultCode == RESULT_OK && data != null && data.getData() != null) {
            loadUri(data.getData());
        } else if (state != STATE_ERROR) {
            finish();
        }
    }

    private void loadUri(final Uri uri) {
        showLoading();
        io.execute(() -> {
            IrRemoteArchiveCodec.ParsedArchive parsed = null;
            int errorRes = 0;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) {
                    throw new IOException("No input stream");
                }
                parsed = IrRemoteArchiveCodec.readArchive(in);
            } catch (IrRemoteArchiveCodec.ArchiveException e) {
                errorRes = messageResFor(e.reason);
            } catch (IOException | SecurityException | IllegalArgumentException e) {
                errorRes = R.string.ir_import_error_io;
            }
            final IrRemoteArchiveCodec.ParsedArchive result = parsed;
            final int error = errorRes;
            ui.post(() -> {
                if (destroyed || isFinishing()) {
                    return;
                }
                if (result != null) {
                    showConfirm(result);
                } else {
                    showError(error);
                }
            });
        });
    }

    private int messageResFor(IrRemoteArchiveCodec.ArchiveException.Reason reason) {
        switch (reason) {
            case NOT_OURS:
                return R.string.ir_import_error_not_ours;
            case NEWER_VERSION:
                return R.string.ir_import_error_newer;
            case TOO_BIG:
                return R.string.ir_import_error_too_big;
            case LIMIT:
                return R.string.ir_import_error_limits;
            case EMPTY:
                return R.string.ir_import_error_empty;
            case CORRUPT:
            default:
                return R.string.ir_import_error_corrupt;
        }
    }

    private void showLoading() {
        state = STATE_LOADING;
        pending = null;
        progress.setVisibility(View.VISIBLE);
        status.setText(R.string.ir_import_reading);
        details.setVisibility(View.GONE);
        details.setText("");
        primary.setVisibility(View.GONE);
        primary.setEnabled(false);
        secondary.setEnabled(true);
        secondary.setText(R.string.cancel);
    }

    private void showConfirm(IrRemoteArchiveCodec.ParsedArchive parsed) {
        state = STATE_CONFIRM;
        pending = parsed;
        progress.setVisibility(View.GONE);
        status.setText(parsed.name);
        details.setText(buildDetails(parsed));
        details.setVisibility(View.VISIBLE);
        primary.setVisibility(View.VISIBLE);
        primary.setEnabled(true);
        primary.setText(R.string.ir_import_import);
        secondary.setEnabled(true);
        secondary.setText(R.string.cancel);
    }

    private void showError(int messageRes) {
        state = STATE_ERROR;
        pending = null;
        progress.setVisibility(View.GONE);
        status.setText(messageRes);
        details.setVisibility(View.GONE);
        details.setText("");
        primary.setVisibility(View.VISIBLE);
        primary.setEnabled(true);
        primary.setText(R.string.ir_import_choose_file);
        secondary.setEnabled(true);
        secondary.setText(R.string.ir_import_close);
    }

    private String buildDetails(IrRemoteArchiveCodec.ParsedArchive parsed) {
        StringBuilder sb = new StringBuilder();
        String brandModel = (parsed.brand + " " + parsed.model).trim();
        if (!brandModel.isEmpty()) {
            sb.append(brandModel);
            if (!parsed.deviceType.isEmpty()) {
                sb.append(" (").append(parsed.deviceType).append(')');
            }
            sb.append('\n');
        }
        sb.append(getString(R.string.ir_import_buttons_count, parsed.buttons.size()));
        if (parsed.layout != null) {
            sb.append('\n').append(getString(R.string.ir_import_layout_custom));
        }
        if (!parsed.pool.isEmpty()) {
            sb.append('\n').append(getString(R.string.ir_import_pool_count, parsed.pool.size()));
        }
        return sb.toString();
    }

    private void importPending() {
        if (pending == null || state != STATE_CONFIRM) {
            return;
        }
        IrRemoteArchiveCodec.ParsedArchive parsed = pending;
        pending = null;
        primary.setEnabled(false);
        secondary.setEnabled(false);
        String uid = "import-" + UUID.randomUUID();
        try {
            IrRemoteStore store = new IrRemoteStore(this);
            try {
                IrRemote remote = parsed.toRemote(uid);
                store.save(remote);
                if (parsed.layout != null) {
                    store.saveLayout(uid, parsed.layout);
                }
                if (!parsed.pool.isEmpty()) {
                    store.addPool(uid, parsed.pool);
                }
            } finally {
                store.close();
            }
            Toast.makeText(this, R.string.ir_import_success, Toast.LENGTH_SHORT).show();
            Intent intent = new Intent(this, IrRemoteActivity.class);
            intent.putExtra("uid", uid);
            startActivity(intent);
            finish();
        } catch (RuntimeException e) {
            showError(R.string.ir_import_error_save);
        }
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        io.shutdownNow();
        super.onDestroy();
    }
}
