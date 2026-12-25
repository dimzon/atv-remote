/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.TextView;

/** Сетевые ИК-излучатели: пока минимальный мок-экран (TODO: реальная подсистема). */
public final class IrEmittersActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_ir_emitters);
        Insets.apply(this);
        ((TextView) findViewById(R.id.top_title)).setText(R.string.ir_emitters_title);
        findViewById(R.id.top_back).setOnClickListener(v -> finish());
        findViewById(R.id.ir_emitters_add).setOnClickListener(
                v -> startActivity(new Intent(this, AddIrEmitterActivity.class)));
    }
}
