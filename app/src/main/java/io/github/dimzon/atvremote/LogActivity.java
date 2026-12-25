/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.os.Bundle;
import android.widget.TextView;
import android.widget.Toast;

/** Полноэкранный лог протокола: копировать / очистить. */
public final class LogActivity extends Activity {
    private TextView logText;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_log);
        Insets.apply(this);
        ((TextView) findViewById(R.id.top_title)).setText(R.string.log_title);
        findViewById(R.id.top_back).setOnClickListener(v -> finish());
        logText = findViewById(R.id.log_text);
        refresh();

        findViewById(R.id.log_clear).setOnClickListener(v -> {
            ProtocolLogStore.get().clear();
            refresh();
        });
        findViewById(R.id.log_copy).setOnClickListener(v -> {
            ClipboardManager clipboard =
                    (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (clipboard == null) {
                return;
            }
            clipboard.setPrimaryClip(ClipData.newPlainText(
                    getString(R.string.log_title), ProtocolLogStore.get().snapshot()));
            Toast.makeText(this, R.string.log_copied, Toast.LENGTH_SHORT).show();
        });
    }

    private void refresh() {
        String snapshot = ProtocolLogStore.get().snapshot();
        if (snapshot == null || snapshot.trim().isEmpty()) {
            logText.setText(R.string.log_empty);
        } else {
            logText.setText(snapshot);
        }
    }
}
