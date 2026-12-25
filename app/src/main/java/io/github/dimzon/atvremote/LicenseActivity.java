/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.app.Activity;
import android.os.Bundle;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/** Полноэкранный текст лицензии GPL-3.0. */
public final class LicenseActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_license);
        Insets.apply(this);
        ((TextView) findViewById(R.id.top_title)).setText(R.string.license);
        findViewById(R.id.top_back).setOnClickListener(v -> finish());
        ((TextView) findViewById(R.id.license_text)).setText(readLicense());
    }

    private String readLicense() {
        try (InputStream in = getResources().openRawResource(R.raw.license)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) > 0) {
                out.write(buffer, 0, read);
            }
            return out.toString("UTF-8");
        } catch (Exception e) {
            return String.valueOf(e);
        }
    }
}
