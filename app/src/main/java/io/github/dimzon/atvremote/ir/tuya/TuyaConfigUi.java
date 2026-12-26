/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ir.tuya;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import io.github.dimzon.atvremote.R;
import io.github.dimzon.atvremote.core.ProtocolLog;
import io.github.dimzon.atvremote.core.tuya.TuyaDiscovery;
import io.github.dimzon.atvremote.core.tuya.TuyaLanClient;
import io.github.dimzon.atvremote.ir.IrConfigHost;
import io.github.dimzon.atvremote.ir.IrConfigPanel;
import io.github.dimzon.atvremote.ir.IrEmitterManager;
import io.github.dimzon.atvremote.ir.IrEmitterRecord;
import io.github.dimzon.atvremote.ir.IrEndpointCandidate;
import io.github.dimzon.atvremote.ir.ProbeCallback;
import io.github.dimzon.atvremote.ui.ActionSheet;
import java.io.IOException;
import java.util.List;

/**
 * Собственная панель настроек Tuya (LinearLayout + IrConfigUi).
 * Умеет находить хабы в LAN и подставлять ip/devId/version, не требуя ручного ввода devId.
 */
public final class TuyaConfigUi extends IrConfigPanel {
    private static final ProtocolLog DISCOVERY_LOG = msg -> {
    };

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final EditText ipInput;
    private final EditText portInput;
    private final EditText devIdInput;
    private final EditText localKeyInput;
    private final RadioGroup versionGroup;
    private final LinearLayout advancedBox;
    private final Button advancedToggle;
    private final Button findButton;
    private volatile boolean busy;
    private boolean closed;
    private boolean advancedOpen;
    private String name = "";

    public TuyaConfigUi(Context context, IrConfigHost host, TuyaIrConfig config) {
        super(context, host);
        int pad = context.getResources().getDimensionPixelSize(R.dimen.screen_padding);
        setPadding(pad, pad / 2, pad, pad);

        findButton = new Button(context);
        findButton.setBackground(context.getDrawable(R.drawable.glass_outline_chip));
        findButton.setTextColor(context.getColor(R.color.color_text_primary));
        findButton.setAllCaps(false);
        findButton.setText(R.string.ir_tuya_find);
        findButton.setOnClickListener(v -> startDiscovery());
        LinearLayout.LayoutParams btnParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        btnParams.bottomMargin = pad / 2;
        addView(findButton, btnParams);

        addFieldLabel(context, R.string.ir_tuya_ip);
        ipInput = addInput(context, config.ip, InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_URI, R.string.ir_tuya_ip_hint);

        addFieldLabel(context, R.string.ir_tuya_dev_id);
        devIdInput = addInput(context, config.devId, InputType.TYPE_CLASS_TEXT, 0);

        addFieldLabel(context, R.string.ir_tuya_local_key);
        localKeyInput = addInput(context, config.localKey,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, 0);

        advancedToggle = new Button(context);
        advancedToggle.setBackground(context.getDrawable(R.drawable.glass_outline_chip));
        advancedToggle.setTextColor(context.getColor(R.color.color_text_secondary));
        advancedToggle.setAllCaps(false);
        advancedToggle.setText(R.string.ir_tuya_advanced);
        LinearLayout.LayoutParams advBtnParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        advBtnParams.topMargin = pad / 2;
        addView(advancedToggle, advBtnParams);

        advancedBox = new LinearLayout(context);
        advancedBox.setOrientation(VERTICAL);
        advancedBox.setVisibility(View.GONE);

        LinearLayout row = new LinearLayout(context);
        row.setOrientation(HORIZONTAL);
        LinearLayout.LayoutParams col = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        LinearLayout.LayoutParams portCol = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 2f);
        portCol.setMarginEnd(pad / 2);

        LinearLayout portWrap = new LinearLayout(context);
        portWrap.setOrientation(VERTICAL);
        portWrap.setLayoutParams(portCol);
        addFieldLabel(portWrap, context, R.string.ir_tuya_port);
        portInput = addInput(portWrap, context, String.valueOf(config.port),
                InputType.TYPE_CLASS_NUMBER, 0);
        row.addView(portWrap);

        LinearLayout verWrap = new LinearLayout(context);
        verWrap.setOrientation(VERTICAL);
        verWrap.setLayoutParams(col);
        addFieldLabel(verWrap, context, R.string.ir_tuya_version);
        versionGroup = new RadioGroup(context);
        versionGroup.setOrientation(HORIZONTAL);
        addRadio(versionGroup, "3.5", "3.5".equals(config.version));
        addRadio(versionGroup, "3.3", "3.3".equals(config.version));
        verWrap.addView(versionGroup);
        row.addView(verWrap);
        advancedBox.addView(row);
        addView(advancedBox);

        advancedToggle.setOnClickListener(v -> setAdvancedOpen(!advancedOpen));
    }

    public void setDiscoveryVisible(boolean visible) {
        findButton.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    public void setAdvancedOpen(boolean open) {
        advancedOpen = open;
        advancedBox.setVisibility(open ? View.VISIBLE : View.GONE);
    }

    private void addFieldLabel(Context c, int res) {
        addFieldLabel(this, c, res);
    }

    private static void addFieldLabel(LinearLayout parent, Context c, int res) {
        TextView t = new TextView(c);
        t.setText(res);
        t.setTextSize(12f);
        t.setTextColor(c.getColor(R.color.color_text_secondary));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        p.topMargin = 8;
        parent.addView(t, p);
    }

    private EditText addInput(Context c, String value, int inputType, int hintRes) {
        return addInput(this, c, value, inputType, hintRes);
    }

    private static EditText addInput(LinearLayout parent, Context c, String value,
                                     int inputType, int hintRes) {
        EditText e = new EditText(c);
        e.setText(value == null ? "" : value);
        e.setInputType(inputType);
        if (hintRes != 0) {
            e.setHint(hintRes);
        }
        e.setTextColor(c.getColor(R.color.color_text_primary));
        e.setHintTextColor(c.getColor(R.color.color_text_secondary));
        e.setSingleLine(true);
        e.setBackground(c.getDrawable(R.drawable.glass_outline_chip));
        e.setPadding(12, 10, 12, 10);
        parent.addView(e, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return e;
    }

    private static void addRadio(RadioGroup group, String value, boolean checked) {
        RadioButton b = new RadioButton(group.getContext());
        b.setText(value);
        b.setId(value.equals("3.3") ? 2 : 1);
        b.setChecked(checked);
        b.setTextColor(group.getContext().getColor(R.color.color_text_primary));
        group.addView(b);
    }

    private void startDiscovery() {
        if (busy || closed) {
            return;
        }
        busy = true;
        findButton.setEnabled(false);
        host.setBusy(true);
        host.showStatus(getContext().getString(R.string.ir_tuya_finding), false);
        new Thread(() -> {
            List<TuyaDiscovery.Device> found = TuyaDiscovery.discover(2600, DISCOVERY_LOG);
            ui.post(() -> {
                busy = false;
                findButton.setEnabled(true);
                host.setBusy(false);
                if (closed) {
                    return;
                }
                if (found.isEmpty()) {
                    host.showStatus(getContext().getString(R.string.ir_tuya_found_none), true);
                    return;
                }
                host.showStatus("", false);
                String[] labels = new String[found.size()];
                for (int i = 0; i < found.size(); i++) {
                    TuyaDiscovery.Device d = found.get(i);
                    labels[i] = d.ip + " · v" + d.version + " · " + d.devId;
                }
                if (getContext() instanceof Activity) {
                    ActionSheet.show((Activity) getContext(),
                            getContext().getString(R.string.ir_tuya_found_title),
                            labels, which -> {
                                TuyaDiscovery.Device d = found.get(which);
                                ipInput.setText(d.ip);
                                devIdInput.setText(d.devId);
                                if ("3.3".equals(d.version) || "3.5".equals(d.version)) {
                                    versionGroup.check("3.3".equals(d.version) ? 2 : 1);
                                }
                                host.showStatus("", false);
                                if (host.editingUid() < 0) {
                                    adoptDiscovered(d);
                                }
                            });
                }
            });
        }, "tuya-discovery").start();
    }

    private void adoptDiscovered(TuyaDiscovery.Device d) {
        if (busy || closed) {
            return;
        }
        int port;
        try {
            port = Integer.parseInt(portInput.getText().toString().trim());
        } catch (NumberFormatException ignored) {
            port = 6668;
        }
        final IrEndpointCandidate candidate = new IrEndpointCandidate(
                d.devId, d.ip, port, d.version, "");
        final long excludedUid = host.editingUid();
        busy = true;
        findButton.setEnabled(false);
        host.setBusy(true);
        host.showStatus(getContext().getString(R.string.ir_emitter_status_checking), false);
        new Thread(() -> {
            IrEmitterRecord adopted = null;
            try {
                adopted = IrEmitterManager.get().adoptExisting("tuya", candidate, excludedUid);
            } catch (RuntimeException ignored) {
            }
            final IrEmitterRecord result = adopted;
            ui.post(() -> {
                busy = false;
                findButton.setEnabled(true);
                host.setBusy(false);
                if (closed) {
                    return;
                }
                if (result != null) {
                    host.onExistingEmitterUpdated(result);
                } else {
                    host.showStatus("", false);
                }
            });
        }, "tuya-adopt").start();
    }

    @Override
    public IrEndpointCandidate endpointCandidate() {
        String ip = ipInput.getText().toString().trim();
        if (ip.isEmpty()) {
            return null;
        }
        String devId = devIdInput.getText().toString().trim();
        String key = localKeyInput.getText().toString().trim();
        int port;
        try {
            port = Integer.parseInt(portInput.getText().toString().trim());
        } catch (NumberFormatException ignored) {
            port = 6668;
        }
        return new IrEndpointCandidate(devId, ip, port, "",
                key.length() == 16 ? key : "");
    }

    @Override
    public void load(String json, String name) {
        TuyaIrConfig c = TuyaIrConfig.fromJson(json);
        ipInput.setText(c.ip);
        portInput.setText(String.valueOf(c.port));
        devIdInput.setText(c.devId);
        localKeyInput.setText(c.localKey);
        versionGroup.check("3.3".equals(c.version) ? 2 : 1);
        this.name = name == null ? "" : name;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public String configJson() {
        TuyaIrConfig c = new TuyaIrConfig();
        c.v = 1;
        c.ip = ipInput.getText().toString().trim();
        try {
            c.port = Integer.parseInt(portInput.getText().toString().trim());
        } catch (NumberFormatException ignored) {
            c.port = 6668;
        }
        c.version = versionGroup.getCheckedRadioButtonId() == 2 ? "3.3" : "3.5";
        c.devId = devIdInput.getText().toString().trim();
        c.localKey = localKeyInput.getText().toString().trim();
        return c.toJson();
    }

    @Override
    public String validate() {
        TuyaIrConfig c = TuyaIrConfig.fromJson(configJson());
        return c.isComplete() ? null : getContext().getString(R.string.ir_tuya_invalid_config);
    }

    @Override
    public void probe(ProbeCallback callback) {
        if (busy || closed) {
            return;
        }
        String err = validate();
        if (err != null) {
            callback.onResult(false, err);
            return;
        }
        TuyaIrConfig c = TuyaIrConfig.fromJson(configJson());
        busy = true;
        host.setBusy(true);
        new Thread(() -> {
            String detail = null;
            boolean ok = false;
            try (TuyaLanClient client = new TuyaLanClient(c.ip, c.port, c.devId, c.localKey,
                    "3.3".equals(c.version) ? TuyaLanClient.Version.V3_3
                            : TuyaLanClient.Version.V3_5, DISCOVERY_LOG)) {
                client.probe();
                ok = true;
            } catch (IOException | RuntimeException e) {
                detail = e.getMessage();
            }
            final boolean result = ok;
            final String reason = detail;
            ui.post(() -> {
                busy = false;
                host.setBusy(false);
                if (!closed) {
                    callback.onResult(result, reason);
                }
            });
        }, "tuya-probe").start();
    }

    @Override
    public boolean isBusy() {
        return busy;
    }

    @Override
    public void close() {
        closed = true;
    }
}
