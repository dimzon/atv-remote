/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.List;

/** Галерея шаблонов раскладки для нового/смены шаблона ИК-пульта. */
public final class IrLayoutGalleryActivity extends Activity {
    public static final String EXTRA_CURRENT_TEMPLATE = "current_template";
    public static final String EXTRA_TEMPLATE_ID = "template_id";
    private static final String PREFS = "atv-ui";
    private static final String PREF_TYPE = "ir_template_type";

    private IrLayouts layouts;
    private LinearLayout typeContainer;
    private LinearLayout list;
    private String selectedType = "TV";
    private String currentTemplate = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_ir_layout_gallery);
        Insets.apply(this);
        layouts = IrLayouts.get(this);
        ((TextView) findViewById(R.id.top_title)).setText(R.string.ir_gallery_title);
        findViewById(R.id.top_back).setOnClickListener(v -> finish());
        typeContainer = findViewById(R.id.ir_gallery_types);
        list = findViewById(R.id.ir_gallery_list);

        String current = getIntent().getStringExtra(EXTRA_CURRENT_TEMPLATE);
        currentTemplate = current == null ? "" : current;
        if (!pickTypeForTemplate(current)) {
            SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
            String saved = prefs.getString(PREF_TYPE, "TV");
            selectedType = layouts.types().contains(saved) ? saved : "TV";
            if (layouts.types().isEmpty()) {
                selectedType = "";
            }
        }
        renderTypes();
        renderVariants();
    }

    private boolean pickTypeForTemplate(String templateId) {
        if (templateId == null || templateId.isEmpty()) {
            return false;
        }
        for (String type : layouts.types()) {
            for (IrLayouts.Variant v : layouts.variants(type)) {
                if (templateId.equals(v.id)) {
                    selectedType = type;
                    return true;
                }
            }
        }
        return false;
    }

    private void renderTypes() {
        typeContainer.removeAllViews();
        for (final String type : layouts.types()) {
            TextView chip = new TextView(this);
            chip.setText(type);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            chip.setPadding(dp(12), dp(7), dp(12), dp(7));
            chip.setBackgroundResource(R.drawable.glass_outline_chip);
            boolean active = type.equals(selectedType);
            chip.setSelected(active);
            chip.setTextColor(getColor(active ? R.color.color_accent : R.color.color_text_primary));
            chip.setClickable(true);
            chip.setFocusable(true);
            chip.setOnClickListener(v -> {
                if (type.equals(selectedType)) {
                    return;
                }
                selectedType = type;
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                        .putString(PREF_TYPE, type).apply();
                renderTypes();
                renderVariants();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.setMarginEnd(dp(6));
            typeContainer.addView(chip, lp);
        }
    }

    private void renderVariants() {
        list.removeAllViews();
        List<IrLayouts.Variant> variants = layouts.variants(selectedType);
        for (final IrLayouts.Variant variant : variants) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackgroundResource(R.drawable.glass_outline_chip);
            card.setSelected(variant.id.equals(currentTemplate));
            card.setPadding(dp(12), dp(12), dp(12), dp(12));
            card.setClickable(true);
            card.setFocusable(true);

            TextView title = new TextView(this);
            title.setText(variant.id);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            title.setTextColor(getColor(R.color.color_text_primary));
            card.addView(title);

            TextView meta = new TextView(this);
            meta.setText(getString(R.string.ir_gallery_variant_meta,
                    variant.keys.size(), variant.rows.size()));
            meta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            meta.setTextColor(getColor(R.color.color_text_secondary));
            card.addView(meta);

            LinearLayout preview = new LinearLayout(this);
            preview.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            plp.topMargin = dp(10);
            card.addView(preview, plp);
            buildMini(variant, preview);

            card.setOnClickListener(v -> {
                Intent data = new Intent();
                data.putExtra(EXTRA_TEMPLATE_ID, variant.id);
                setResult(RESULT_OK, data);
                finish();
            });
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            clp.bottomMargin = dp(10);
            list.addView(card, clp);
        }
    }

    private void buildMini(IrLayouts.Variant variant, LinearLayout out) {
        for (List<IrLayouts.Slot> rowSlots : variant.rows) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setWeightSum(IrLayout.COLUMNS);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = dp(3);
            int used = 0;
            for (int i = 0; i < rowSlots.size() && used < IrLayout.COLUMNS; i++) {
                IrLayouts.Slot slot = rowSlots.get(i);
                int span = Math.max(1, Math.min(slot.span, IrLayout.COLUMNS - used));
                used += span;
                View cell = new View(this);
                boolean blank = slot.spacer || slot.key == null || slot.key.isEmpty();
                if (!blank) {
                    cell.setBackgroundResource(R.drawable.glass_outline_chip);
                }
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        0, dp(18), span);
                lp.setMarginStart(dp(1));
                lp.setMarginEnd(dp(1));
                row.addView(cell, lp);
            }
            if (used < IrLayout.COLUMNS) {
                row.addView(new View(this), new LinearLayout.LayoutParams(
                        0, dp(18), IrLayout.COLUMNS - used));
            }
            out.addView(row, rlp);
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
