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
import io.github.dimzon.atvremote.ir.IrEmitterImport;
import io.github.dimzon.atvremote.ir.IrEmitterManager;
import io.github.dimzon.atvremote.ir.IrEmitterRecord;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Handles incoming .pstr archives from file managers (ACTION_VIEW) and from
 * the in-app import entries (EXTRA_PICK). Understands both payload formats:
 * passatizhi-remote and passatizhi-emitter.
 */
public final class IrImportActivity extends Activity {
    public static final String EXTRA_PICK = "pick_file";
    private static final int REQ_PICK = 5001;
    private static final int STATE_LOADING = 1;
    private static final int STATE_CONFIRM_REMOTE = 2;
    private static final int STATE_CONFIRM_EMITTER = 3;
    private static final int STATE_ERROR = 4;

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView topTitle;
    private ProgressBar progress;
    private TextView status;
    private TextView details;
    private Button primary;
    private Button secondary;
    private IrRemoteArchiveCodec.ParsedArchive pendingRemote;
    private IrEmitterImport.Result pendingEmitter;
    private int state = STATE_LOADING;
    private boolean destroyed;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_ir_import);
        Insets.apply(this);
        IrEmitterManager.get().init(this);
        topTitle = findViewById(R.id.top_title);
        topTitle.setText(R.string.ir_import_title);
        findViewById(R.id.top_back).setOnClickListener(v -> finish());
        progress = findViewById(R.id.ir_import_progress);
        status = findViewById(R.id.ir_import_status);
        details = findViewById(R.id.ir_import_details);
        primary = findViewById(R.id.ir_import_primary);
        secondary = findViewById(R.id.ir_import_secondary);
        primary.setOnClickListener(v -> onPrimaryClicked());
        secondary.setOnClickListener(v -> finish());
        handleIntent(getIntent());
    }

    private void onPrimaryClicked() {
        if (state == STATE_CONFIRM_REMOTE) {
            importPendingRemote();
        } else if (state == STATE_CONFIRM_EMITTER) {
            if (pendingEmitter == null) {
                return;
            }
            if (pendingEmitter.isDuplicate()) {
                openEmittersAndFinish();
            } else {
                importPendingEmitter();
            }
        } else if (state == STATE_ERROR) {
            pickFile();
        }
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
            Object result = null;
            boolean isEmitter = false;
            boolean emitterError = false;
            int errorRes = 0;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) {
                    throw new IOException("No input stream");
                }
                IrArchiveEnvelope env = IrArchiveEnvelope.read(in,
                        IrRemoteArchiveCodec.MAX_ARCHIVE_BYTES,
                        IrRemoteArchiveCodec.MAX_MANIFEST_BYTES);
                if (IrRemoteArchive.FORMAT.equals(env.format)) {
                    result = IrRemoteArchiveCodec.fromEnvelope(env);
                } else if (IrEmitterArchive.FORMAT.equals(env.format)) {
                    emitterError = true;
                    IrEmitterArchiveCodec.ParsedEmitter parsed =
                            IrEmitterArchiveCodec.fromEnvelope(env);
                    List<IrEmitterRecord> existing = IrEmitterManager.get().store().list();
                    result = IrEmitterImport.resolve(parsed.name, parsed.type,
                            parsed.configJson(), existing);
                    isEmitter = true;
                } else {
                    throw new IrArchiveException(IrArchiveException.Reason.NOT_OURS);
                }
            } catch (IrArchiveException e) {
                errorRes = messageResFor(e.reason);
            } catch (IOException | SecurityException | IllegalArgumentException e) {
                errorRes = R.string.ir_import_error_io;
            }
            final Object res = result;
            final boolean emitter = isEmitter;
            final boolean emitterTitle = emitterError;
            final int error = errorRes;
            ui.post(() -> {
                if (destroyed || isFinishing()) {
                    return;
                }
                if (res == null) {
                    showError(error, emitterTitle);
                } else if (emitter) {
                    showConfirmEmitter((IrEmitterImport.Result) res);
                } else {
                    showConfirmRemote((IrRemoteArchiveCodec.ParsedArchive) res);
                }
            });
        });
    }

    private int messageResFor(IrArchiveException.Reason reason) {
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
            case UNSUPPORTED_DRIVER:
                return R.string.ir_import_error_unsupported_driver;
            case INVALID_CONFIG:
                return R.string.ir_import_error_invalid_config;
            case CORRUPT:
            default:
                return R.string.ir_import_error_corrupt;
        }
    }

    private void showLoading() {
        state = STATE_LOADING;
        pendingRemote = null;
        pendingEmitter = null;
        topTitle.setText(R.string.ir_import_title);
        progress.setVisibility(View.VISIBLE);
        status.setText(R.string.ir_import_reading);
        details.setVisibility(View.GONE);
        details.setText("");
        primary.setVisibility(View.GONE);
        primary.setEnabled(false);
        secondary.setEnabled(true);
        secondary.setText(R.string.cancel);
    }

    private void showConfirmRemote(IrRemoteArchiveCodec.ParsedArchive parsed) {
        state = STATE_CONFIRM_REMOTE;
        pendingRemote = parsed;
        pendingEmitter = null;
        topTitle.setText(R.string.ir_import_title);
        progress.setVisibility(View.GONE);
        status.setText(parsed.name);
        details.setText(buildRemoteDetails(parsed));
        details.setVisibility(View.VISIBLE);
        primary.setVisibility(View.VISIBLE);
        primary.setEnabled(true);
        primary.setText(R.string.ir_import_import);
        secondary.setEnabled(true);
        secondary.setText(R.string.cancel);
    }

    private void showConfirmEmitter(IrEmitterImport.Result result) {
        state = STATE_CONFIRM_EMITTER;
        pendingEmitter = result;
        pendingRemote = null;
        topTitle.setText(R.string.ir_import_emitter_title);
        progress.setVisibility(View.GONE);
        status.setText(result.name);
        details.setText(buildEmitterDetails(result));
        details.setVisibility(View.VISIBLE);
        primary.setVisibility(View.VISIBLE);
        primary.setEnabled(true);
        primary.setText(result.isDuplicate()
                ? R.string.ir_import_open_emitters : R.string.ir_import_import);
        secondary.setEnabled(true);
        secondary.setText(result.isDuplicate()
                ? R.string.ir_import_close : R.string.cancel);
    }

    private void showError(int messageRes) {
        showError(messageRes, false);
    }

    private void showError(int messageRes, boolean emitterTitle) {
        state = STATE_ERROR;
        pendingRemote = null;
        pendingEmitter = null;
        topTitle.setText(emitterTitle
                ? R.string.ir_import_emitter_title : R.string.ir_import_title);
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

    private String buildRemoteDetails(IrRemoteArchiveCodec.ParsedArchive parsed) {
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

    private String buildEmitterDetails(IrEmitterImport.Result result) {
        StringBuilder sb = new StringBuilder();
        String typeLabel = IrEmitterManager.get().typeLabel(result.type);
        sb.append(getString(R.string.ir_import_emitter_type, typeLabel));
        if (!result.summary.isEmpty()) {
            sb.append(" · ").append(result.summary);
        }
        sb.append('\n').append(getString(R.string.ir_import_emitter_secrets));
        if (result.isDuplicate()) {
            String existing = result.duplicateName == null ? "" : result.duplicateName;
            sb.append('\n').append(getString(R.string.ir_import_emitter_duplicate, existing));
        }
        return sb.toString();
    }

    private void importPendingRemote() {
        if (pendingRemote == null || state != STATE_CONFIRM_REMOTE) {
            return;
        }
        IrRemoteArchiveCodec.ParsedArchive parsed = pendingRemote;
        pendingRemote = null;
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

    private void importPendingEmitter() {
        if (pendingEmitter == null || state != STATE_CONFIRM_EMITTER
                || pendingEmitter.isDuplicate()) {
            return;
        }
        IrEmitterImport.Result result = pendingEmitter;
        pendingEmitter = null;
        primary.setEnabled(false);
        secondary.setEnabled(false);
        try {
            IrEmitterManager manager = IrEmitterManager.get();
            long uid = manager.store().insert(result.name, result.type, result.normalizedJson);
            if (uid < 0) {
                throw new IllegalStateException("emit insert failed");
            }
            manager.invalidate(uid);
            UiSettings settings = new UiSettings(this);
            if (settings.irDefaultEmitter().isEmpty()) {
                settings.setIrDefaultEmitter(Long.toString(uid));
            }
            Toast.makeText(this, R.string.ir_emitter_imported, Toast.LENGTH_SHORT).show();
            openEmittersAndFinish();
        } catch (RuntimeException e) {
            showError(R.string.ir_import_error_save_emitter, true);
        }
    }

    private void openEmittersAndFinish() {
        setResult(RESULT_OK);
        if (getCallingActivity() == null) {
            startActivity(new Intent(this, IrEmittersActivity.class));
        }
        finish();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        io.shutdownNow();
        super.onDestroy();
    }
}
