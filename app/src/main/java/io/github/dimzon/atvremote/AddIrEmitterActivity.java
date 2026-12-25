/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.app.Activity;
import android.os.Bundle;
import android.widget.TextView;

/** Мастер подключения сетевого ИК-излучателя: пока мок-экран (TODO: Tuya и другие драйверы). */
public final class AddIrEmitterActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_add_ir_emitter);
        Insets.apply(this);
        ((TextView) findViewById(R.id.top_title)).setText(R.string.ir_emitters_add);
        findViewById(R.id.top_back).setOnClickListener(v -> finish());
    }
}
