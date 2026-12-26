/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInstaller;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.util.Locale;

/** Настройки: пульт, мышь/гиро, ИК, диагностика, «О программе» и обновление. */
public final class SettingsActivity extends Activity {
    private interface BoolSetter {
        void set(boolean value);
    }

    private interface FloatSetter {
        void set(float value);
    }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private UiSettings settings;
    private LinearLayout container;
    private TextView startTabValue;
    private TextView fontValue;
    private TextView updateSubtitle;

    private boolean updateBusy;
    private AlertDialog updateDialog;
    private ProgressBar updateProgressBar;
    private BroadcastReceiver updateReceiver;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        Insets.apply(this);
        settings = new UiSettings(this);
        ((TextView) findViewById(R.id.top_title)).setText(R.string.settings_title);
        findViewById(R.id.top_back).setOnClickListener(v -> finish());
        container = findViewById(R.id.settings_container);
        buildUi();

        updateReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1);
                if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    Intent confirm = Build.VERSION.SDK_INT >= 33
                            ? intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class)
                            : intent.getParcelableExtra(Intent.EXTRA_INTENT);
                    if (confirm != null) {
                        confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        startActivity(confirm);
                    }
                } else if (status != PackageInstaller.STATUS_SUCCESS) {
                    String message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
                    Toast.makeText(SettingsActivity.this,
                            getString(R.string.update_failed, message == null ? "?" : message),
                            Toast.LENGTH_SHORT).show();
                }
            }
        };
        IntentFilter filter = new IntentFilter(UpdateChecker.statusAction(this));
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(updateReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(updateReceiver, filter);
        }
    }

    private void buildUi() {
        container.removeAllViews();

        section(R.string.settings_section_remote);
        switchRow(R.string.settings_haptics, 0, settings.hapticsEnabled(),
                settings::setHapticsEnabled);
        switchRow(R.string.settings_volume_keys, R.string.settings_volume_keys_hint,
                settings.volumeKeysControlTv(), settings::setVolumeKeysControlTv);
        startTabValue = valueRow(R.string.settings_start_tab, startTabLabel(), this::pickStartTab);
        fontValue = valueRow(R.string.settings_font, fontLabel(), this::pickFontMode);
        switchRow(R.string.settings_open_last, 0, settings.openLastRemote(),
                settings::setOpenLastRemote);

        section(R.string.settings_section_mouse);
        seekRow(R.string.settings_mouse_sensitivity, settings.mouseSensitivity(),
                settings::setMouseSensitivity);
        seekRow(R.string.settings_gyro_sensitivity, settings.gyroSensitivity(),
                settings::setGyroSensitivity);

        section(R.string.settings_section_ir);
        clickRow(R.string.ir_emitters_title, R.string.settings_ir_emitters_hint,
                () -> startActivity(new Intent(this, IrEmittersActivity.class)));
        switchRow(R.string.settings_ir_vibrate, 0, settings.irVibrate(),
                settings::setIrVibrate);

        section(R.string.settings_section_diagnostics);
        clickRow(R.string.log_title, 0,
                () -> startActivity(new Intent(this, LogActivity.class)));

        section(R.string.about);
        versionBlock();
        clickRow(R.string.settings_check_updates, 0, this::checkForUpdates);
        clickRow(R.string.license, 0,
                () -> startActivity(new Intent(this, LicenseActivity.class)));
    }

    private void section(int titleRes) {
        TextView view = new TextView(this);
        view.setText(titleRes);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        view.setTypeface(Typeface.DEFAULT_BOLD);
        view.setLetterSpacing(0.04f);
        view.setTextColor(getColor(R.color.color_text_secondary));
        view.setPadding(0, dp(20), 0, dp(4));
        container.addView(view);
    }

    private LinearLayout rowBase() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(56));
        row.setPadding(0, dp(8), 0, dp(8));
        row.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return row;
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (fontValue != null) {
            fontValue.setText(fontLabel());
        }
        int mode = io.github.dimzon.atvremote.ui.FontMode.get(this);
        if (mode == io.github.dimzon.atvremote.ui.FontMode.SYSTEM) {
            io.github.dimzon.atvremote.ui.FontMode.resetToSystem(getWindow().getDecorView());
        } else {
            io.github.dimzon.atvremote.ui.FontMode.applyToDecor(this);
        }
    }

    private LinearLayout textColumn(int titleRes, int subtitleRes) {
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView title = new TextView(this);
        title.setText(titleRes);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(getColor(R.color.color_text_primary));
        column.addView(title);
        if (subtitleRes != 0) {
            TextView sub = new TextView(this);
            sub.setText(subtitleRes);
            sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            sub.setTextColor(getColor(R.color.color_text_secondary));
            sub.setPadding(0, dp(2), 0, 0);
            column.addView(sub);
        }
        return column;
    }

    private void switchRow(int titleRes, int subtitleRes, boolean initial, BoolSetter setter) {
        LinearLayout row = rowBase();
        row.addView(textColumn(titleRes, subtitleRes));
        Switch toggle = new Switch(this);
        toggle.setChecked(initial);
        toggle.setOnCheckedChangeListener((button, checked) -> setter.set(checked));
        row.addView(toggle);
        container.addView(row);
    }

    private void clickRow(int titleRes, int subtitleRes, Runnable action) {
        LinearLayout row = rowBase();
        row.setClickable(true);
        row.setFocusable(true);
        row.setBackgroundResource(selectableBackground());
        row.addView(textColumn(titleRes, subtitleRes));
        row.addView(chevron());
        row.setOnClickListener(v -> action.run());
        container.addView(row);
    }

    private TextView valueRow(int titleRes, String value, Runnable action) {
        LinearLayout row = rowBase();
        row.setClickable(true);
        row.setFocusable(true);
        row.setBackgroundResource(selectableBackground());
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView title = new TextView(this);
        title.setText(titleRes);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(getColor(R.color.color_text_primary));
        column.addView(title);
        TextView valueView = new TextView(this);
        valueView.setText(value);
        valueView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        valueView.setTextColor(getColor(R.color.color_text_secondary));
        valueView.setPadding(0, dp(2), 0, 0);
        column.addView(valueView);
        row.addView(column);
        row.addView(chevron());
        row.setOnClickListener(v -> action.run());
        container.addView(row);
        return valueView;
    }

    private void seekRow(int titleRes, float initial, FloatSetter setter) {
        LinearLayout wrapper = new LinearLayout(this);
        wrapper.setOrientation(LinearLayout.VERTICAL);
        wrapper.setPadding(0, dp(8), 0, dp(8));
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        TextView title = new TextView(this);
        title.setText(titleRes);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(getColor(R.color.color_text_primary));
        title.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        top.addView(title);
        TextView value = new TextView(this);
        value.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        value.setTextColor(getColor(R.color.color_text_secondary));
        value.setText(scaleLabel(initial));
        top.addView(value);
        wrapper.addView(top);

        SeekBar bar = new SeekBar(this);
        bar.setMax(15);
        bar.setProgress(Math.max(0, Math.min(15, Math.round(initial * 10f) - 5)));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                float scaled = (progress + 5) / 10f;
                value.setText(scaleLabel(scaled));
                if (fromUser) {
                    setter.set(scaled);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });
        wrapper.addView(bar);
        container.addView(wrapper);
    }

    private void versionBlock() {
        LinearLayout block = new LinearLayout(this);
        block.setOrientation(LinearLayout.VERTICAL);
        block.setPadding(0, dp(8), 0, dp(8));
        String version = "";
        try {
            version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) {
        }
        TextView versionView = new TextView(this);
        versionView.setText(getString(R.string.about_version, version));
        versionView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        versionView.setTypeface(Typeface.DEFAULT_BOLD);
        versionView.setTextColor(getColor(R.color.color_text_primary));
        block.addView(versionView);
        TextView about = new TextView(this);
        about.setText(R.string.about_text);
        about.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        about.setLineSpacing(0, 1.15f);
        about.setTextColor(getColor(R.color.color_text_secondary));
        about.setPadding(0, dp(4), 0, 0);
        block.addView(about);
        container.addView(block);
    }

    private ImageView chevron() {
        ImageView chevron = new ImageView(this);
        chevron.setImageResource(R.drawable.ic_chevron_right);
        chevron.setImageTintList(android.content.res.ColorStateList.valueOf(
                getColor(R.color.color_text_secondary)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(20), dp(20));
        lp.setMarginStart(dp(8));
        chevron.setLayoutParams(lp);
        return chevron;
    }

    private int selectableBackground() {
        TypedValue value = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, value, true);
        return value.resourceId;
    }

    private String startTabLabel() {
        return getString(startTabLabelRes(settings.startTab()));
    }

    private static int startTabLabelRes(int tab) {
        if (tab == 1) {
            return R.string.trackpad;
        }
        if (tab == 2) {
            return R.string.hw;
        }
        return R.string.dpad;
    }

    private String fontLabel() {
        return getString(fontLabelRes(io.github.dimzon.atvremote.ui.FontMode.get(this)));
    }

    private static int fontLabelRes(int mode) {
        if (mode == io.github.dimzon.atvremote.ui.FontMode.PLAY) {
            return R.string.settings_font_play;
        }
        if (mode == io.github.dimzon.atvremote.ui.FontMode.PT_SANS_NARROW) {
            return R.string.settings_font_pt_sans_narrow;
        }
        return R.string.settings_font_system;
    }

    private void pickFontMode() {
        final String[] items = new String[]{
                getString(R.string.settings_font_system),
                getString(R.string.settings_font_play),
                getString(R.string.settings_font_pt_sans_narrow)
        };
        io.github.dimzon.atvremote.ui.ActionSheet.show(this,
                getString(R.string.settings_font), items, which -> {
                    io.github.dimzon.atvremote.ui.FontMode.set(this, which);
                    if (fontValue != null) {
                        fontValue.setText(fontLabelRes(which));
                    }
                    if (which == io.github.dimzon.atvremote.ui.FontMode.SYSTEM) {
                        io.github.dimzon.atvremote.ui.FontMode.resetToSystem(
                                getWindow().getDecorView());
                    } else {
                        io.github.dimzon.atvremote.ui.FontMode.applyToDecor(this);
                    }
                });
    }

    private void pickStartTab() {
        final String[] items = new String[]{
                getString(R.string.dpad),
                getString(R.string.trackpad),
                getString(R.string.hw)
        };
        io.github.dimzon.atvremote.ui.ActionSheet.show(this,
                getString(R.string.settings_start_tab), items, which -> {
                    settings.setStartTab(which);
                    if (startTabValue != null) {
                        startTabValue.setText(startTabLabelRes(which));
                    }
                });
    }

    private String scaleLabel(float value) {
        return getString(R.string.settings_scale_format,
                String.format(Locale.US, "%.1f", value));
    }

    private String currentVersion() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "";
        }
    }

    private void checkForUpdates() {
        if (updateBusy) {
            return;
        }
        updateBusy = true;
        String version = currentVersion();
        new Thread(() -> {
            UpdateChecker.UpdateInfo found = null;
            String failure = null;
            try {
                found = UpdateChecker.check(version);
            } catch (Exception e) {
                failure = String.valueOf(e.getMessage());
            }
            final UpdateChecker.UpdateInfo info = found;
            final String problem = failure;
            ui.post(() -> {
                updateBusy = false;
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                if (problem != null) {
                    Toast.makeText(this, getString(R.string.update_failed, problem),
                            Toast.LENGTH_SHORT).show();
                } else if (info == null) {
                    Toast.makeText(this, R.string.update_up_to_date, Toast.LENGTH_SHORT).show();
                } else {
                    long mb = (info.sizeBytes + 1048575) / 1048576;
                    new AlertDialog.Builder(this)
                            .setTitle(R.string.update)
                            .setMessage(getString(R.string.update_available,
                                    info.versionName, (int) mb))
                            .setPositiveButton(R.string.update,
                                    (d, w) -> downloadUpdate(info))
                            .setNegativeButton(R.string.cancel, null)
                            .show();
                }
            });
        }, "atv-update").start();
    }

    private void downloadUpdate(final UpdateChecker.UpdateInfo info) {
        if (updateBusy) {
            return;
        }
        updateBusy = true;
        int pad = dp(20);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad, pad, pad);
        TextView message = new TextView(this);
        message.setText(R.string.settings_downloading);
        message.setTextColor(getColor(R.color.color_text_primary));
        box.addView(message);
        ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        box.addView(bar);
        updateProgressBar = bar;
        updateDialog = new AlertDialog.Builder(this)
                .setView(box)
                .setCancelable(false)
                .create();
        updateDialog.show();
        new Thread(() -> {
            java.io.File ready = null;
            String failure = null;
            try {
                ready = UpdateChecker.download(this, info, percent -> ui.post(() -> {
                    if (updateProgressBar != null) {
                        updateProgressBar.setProgress(percent);
                    }
                }));
            } catch (Exception e) {
                failure = String.valueOf(e.getMessage());
            }
            final java.io.File apk = ready;
            final String problem = failure;
            ui.post(() -> {
                updateBusy = false;
                if (updateDialog != null) {
                    updateDialog.dismiss();
                    updateDialog = null;
                    updateProgressBar = null;
                }
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                if (problem != null || apk == null) {
                    Toast.makeText(this, getString(R.string.update_failed,
                            problem == null ? "?" : problem), Toast.LENGTH_SHORT).show();
                } else {
                    try {
                        UpdateChecker.install(this, apk, UpdateChecker.statusAction(this));
                    } catch (Exception e) {
                        Toast.makeText(this, getString(R.string.update_failed,
                                String.valueOf(e.getMessage())), Toast.LENGTH_SHORT).show();
                    }
                }
            });
        }, "atv-download").start();
    }

    @Override
    protected void onDestroy() {
        if (updateReceiver != null) {
            try {
                unregisterReceiver(updateReceiver);
            } catch (IllegalArgumentException ignored) {
            }
        }
        if (updateDialog != null) {
            updateDialog.dismiss();
            updateDialog = null;
        }
        super.onDestroy();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
