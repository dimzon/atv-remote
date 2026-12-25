/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.TextView;

/** Настройки и служебные разделы (минимальный каркас для нового UI). */
public final class SettingsActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        Insets.apply(this);
        ((TextView) findViewById(R.id.top_title)).setText(R.string.settings_title);
        findViewById(R.id.top_back).setOnClickListener(v -> finish());

        String version = "";
        try {
            version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) {
        }
        ((TextView) findViewById(R.id.settings_version))
                .setText(getString(R.string.about_version, version));

        findViewById(R.id.row_ir_emitters).setOnClickListener(
                v -> startActivity(new Intent(this, IrEmittersActivity.class)));
        findViewById(R.id.row_log).setOnClickListener(
                v -> startActivity(new Intent(this, LogActivity.class)));
        findViewById(R.id.row_license).setOnClickListener(
                v -> startActivity(new Intent(this, LicenseActivity.class)));
    }
}
