/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ir.adbphone;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import io.github.dimzon.atvremote.R;
import io.github.dimzon.atvremote.adb.AdbMdnsDiscovery;
import io.github.dimzon.atvremote.core.ProtocolLog;
import io.github.dimzon.atvremote.core.adbir.AdbIrPhoneSession;
import io.github.dimzon.atvremote.core.tlsadb.AdbTlsIdentity;
import io.github.dimzon.atvremote.core.tlsadb.AdbTlsPairing;
import io.github.dimzon.atvremote.ir.IrConfigHost;
import io.github.dimzon.atvremote.ir.IrConfigPanel;
import io.github.dimzon.atvremote.ir.IrEndpointCandidate;
import io.github.dimzon.atvremote.ir.ProbeCallback;
import io.github.dimzon.atvremote.ui.ActionSheet;
import io.github.dimzon.atvremote.ui.AdbPairingExtras;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Панель настройки ИК-излучателя «телефон с ИК по ADB»:
 * IP/порт, поиск телефонов с беспроводной отладкой по mDNS, pairing по 6-значному коду.
 * Переиспользует {@link AdbMdnsDiscovery} и {@link AdbPairingExtras} (как мастер ТВ).
 */
public final class AdbPhoneConfigUi extends IrConfigPanel {
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final EditText ipInput;
    private final EditText portInput;
    private final EditText codeInput;
    private final EditText pairPortInput;
    private final Button findButton;
    private final Button pairButton;
    private final AdbMdnsDiscovery mdns;
    private final Map<String, AdbMdnsDiscovery.Endpoint> found = new LinkedHashMap<>();
    private volatile boolean busy;
    private boolean closed;
    private String name = "";

    public AdbPhoneConfigUi(Context context, IrConfigHost host, AdbPhoneIrConfig config) {
        super(context, host);
        int pad = context.getResources().getDimensionPixelSize(R.dimen.screen_padding);
        setPadding(pad, pad / 2, pad, pad);

        addHint(context, R.string.ir_adb_phone_hint);

        addFieldLabel(context, R.string.ir_adb_phone_ip);
        ipInput = addInput(config.ip, InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_URI, R.string.ir_tuya_ip_hint);

        addFieldLabel(context, R.string.ir_adb_phone_port);
        portInput = addInput(String.valueOf(config.port), InputType.TYPE_CLASS_NUMBER, 0);

        findButton = new Button(context);
        findButton.setBackground(context.getDrawable(R.drawable.glass_outline_chip));
        findButton.setTextColor(context.getColor(R.color.color_text_primary));
        findButton.setAllCaps(false);
        findButton.setText(R.string.ir_adb_phone_find);
        findButton.setOnClickListener(v -> onFindClicked());
        LinearLayout.LayoutParams findLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        findLp.topMargin = pad / 2;
        addView(findButton, findLp);

        addFieldLabel(context, R.string.ir_adb_pair_section);
        codeInput = addInput("", InputType.TYPE_CLASS_NUMBER, R.string.pin_hint_adb_tls);
        codeInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6)});
        pairPortInput = AdbPairingExtras.attachPortField(this, codeInput, 0);
        pairPortInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        pairPortInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(5)});
        pairPortInput.setHint(R.string.adb_tls_pair_port_hint);

        pairButton = new Button(context);
        pairButton.setBackground(context.getDrawable(R.drawable.glass_outline_chip));
        pairButton.setTextColor(context.getColor(R.color.color_text_primary));
        pairButton.setAllCaps(false);
        pairButton.setText(R.string.ir_adb_pair_btn);
        pairButton.setOnClickListener(v -> onPairClicked());
        LinearLayout.LayoutParams pairLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        pairLp.topMargin = pad / 2;
        addView(pairButton, pairLp);

        mdns = new AdbMdnsDiscovery(context, new AdbMdnsDiscovery.Listener() {
            @Override
            public void onConnectService(AdbMdnsDiscovery.Endpoint ep) {
                synchronized (found) {
                    found.put(ep.host + ":" + ep.port, ep);
                }
            }

            @Override
            public void onPairingService(AdbMdnsDiscovery.Endpoint ep) {
                ui.post(() -> {
                    if (closed) {
                        return;
                    }
                    String ip = ipInput.getText().toString().trim();
                    if (!ip.isEmpty() && !ip.equals(ep.host)) {
                        return;
                    }
                    if (ip.isEmpty()) {
                        ipInput.setText(ep.host);
                    }
                    String current = pairPortInput.getText().toString().trim();
                    if (current.isEmpty()) {
                        pairPortInput.setText(String.valueOf(ep.port));
                        host.showStatus(getContext().getString(
                                R.string.ir_adb_pair_port_found, ep.port), false);
                    }
                });
            }
        });
        mdns.start();
    }

    private void addHint(Context c, int res) {
        TextView t = new TextView(c);
        t.setText(res);
        t.setTextSize(12.5f);
        t.setLineSpacing(0, 1.15f);
        t.setTextColor(c.getColor(R.color.color_text_secondary));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = 6;
        addView(t, lp);
    }

    private void addFieldLabel(Context c, int res) {
        TextView t = new TextView(c);
        t.setText(res);
        t.setTextSize(12f);
        t.setTextColor(c.getColor(R.color.color_text_secondary));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        p.topMargin = 8;
        addView(t, p);
    }

    private EditText addInput(String value, int inputType, int hintRes) {
        EditText e = new EditText(getContext());
        e.setText(value == null ? "" : value);
        e.setInputType(inputType);
        if (hintRes != 0) {
            e.setHint(hintRes);
        }
        e.setTextColor(getContext().getColor(R.color.color_text_primary));
        e.setHintTextColor(getContext().getColor(R.color.color_text_secondary));
        e.setSingleLine(true);
        e.setBackground(getContext().getDrawable(R.drawable.glass_outline_chip));
        e.setPadding(12, 10, 12, 10);
        addView(e, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return e;
    }

    private AdbPhoneIrConfig configFromFields() {
        AdbPhoneIrConfig c = new AdbPhoneIrConfig();
        c.v = 1;
        c.ip = ipInput.getText().toString().trim();
        try {
            c.port = Integer.parseInt(portInput.getText().toString().trim());
        } catch (NumberFormatException ignored) {
            c.port = AdbPhoneIrConfig.DEFAULT_PORT;
        }
        return AdbPhoneIrConfig.fromJson(c.toJson());
    }

    private void onFindClicked() {
        if (busy || closed) {
            return;
        }
        host.showStatus(getContext().getString(R.string.ir_adb_finding), false);
        ui.postDelayed(this::showFound, 2800);
    }

    private void showFound() {
        if (closed) {
            return;
        }
        List<AdbMdnsDiscovery.Endpoint> list;
        synchronized (found) {
            list = new ArrayList<>(found.values());
        }
        if (list.isEmpty()) {
            host.showStatus(getContext().getString(R.string.ir_adb_found_none), true);
            return;
        }
        String[] labels = new String[list.size()];
        for (int i = 0; i < list.size(); i++) {
            AdbMdnsDiscovery.Endpoint ep = list.get(i);
            labels[i] = ep.name + " · " + ep.host + ":" + ep.port;
        }
        host.showStatus("", false);
        if (getContext() instanceof Activity) {
            ActionSheet.show((Activity) getContext(),
                    getContext().getString(R.string.ir_adb_found_title), labels, which -> {
                        if (which < 0 || which >= list.size()) {
                            return;
                        }
                        AdbMdnsDiscovery.Endpoint ep = list.get(which);
                        ipInput.setText(ep.host);
                        portInput.setText(String.valueOf(ep.port));
                        AdbPairingExtras.fillPairingPortIfEmpty(pairPortInput, ep.host);
                        host.showStatus("", false);
                    });
        }
    }

    private void onPairClicked() {
        if (busy || closed) {
            return;
        }
        final String ip = ipInput.getText().toString().trim();
        int pairPort = AdbPairingExtras.readPort(pairPortInput);
        if (pairPort == 0) {
            AdbPairingExtras.fillPairingPortIfEmpty(pairPortInput, ip);
            pairPort = AdbPairingExtras.readPort(pairPortInput);
        }
        final String code = codeInput.getText().toString().trim();
        if (ip.isEmpty() || pairPort == 0 || !code.matches("\\d{6}")) {
            host.showStatus(getContext().getString(R.string.ir_adb_pair_code_bad), true);
            return;
        }
        final io.github.dimzon.atvremote.core.IdentityStore identity = host.identity();
        if (identity == null) {
            host.showStatus("identity unavailable", true);
            return;
        }
        final int portForPair = pairPort;
        busy = true;
        setControlsEnabled(false);
        host.setBusy(true);
        host.showStatus(getContext().getString(R.string.ir_adb_pairing), false);
        new Thread(() -> {
            boolean paired = false;
            String detail = null;
            try {
                AdbTlsPairing.Result r = AdbTlsPairing.pair(ip, portForPair, code,
                        AdbTlsIdentity.from(identity), "atv-remote");
                paired = r.ok;
                detail = r.detail;
            } catch (Exception e) {
                detail = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            }
            final boolean ok = paired;
            final String reason = detail;
            ui.post(() -> {
                busy = false;
                setControlsEnabled(true);
                host.setBusy(false);
                if (closed) {
                    return;
                }
                if (ok) {
                    host.showStatus(getContext().getString(R.string.ir_adb_pair_ok), false);
                } else {
                    host.showStatus(getContext().getString(R.string.ir_adb_pair_fail,
                            reason == null ? "" : reason), true);
                }
            });
        }, "adb-phone-pair").start();
    }

    private void setControlsEnabled(boolean enabled) {
        findButton.setEnabled(enabled);
        pairButton.setEnabled(enabled);
    }

    @Override
    public void load(String json, String name) {
        AdbPhoneIrConfig c = AdbPhoneIrConfig.fromJson(json);
        ipInput.setText(c.ip);
        portInput.setText(String.valueOf(c.port));
        this.name = name == null ? "" : name;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public String configJson() {
        return configFromFields().toJson();
    }

    @Override
    public String validate() {
        return configFromFields().isComplete() ? null
                : getContext().getString(R.string.ir_adb_invalid_config);
    }

    @Override
    public IrEndpointCandidate endpointCandidate() {
        AdbPhoneIrConfig c = configFromFields();
        if (c.ip.isEmpty()) {
            return null;
        }
        return new IrEndpointCandidate("", c.ip, c.port, "", "");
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
        final AdbPhoneIrConfig c = configFromFields();
        final io.github.dimzon.atvremote.core.IdentityStore identity = host.identity();
        if (identity == null) {
            callback.onResult(false, "identity unavailable");
            return;
        }
        busy = true;
        host.setBusy(true);
        new Thread(() -> {
            String detail = null;
            boolean ok = false;
            try (AdbIrPhoneSession session = new AdbIrPhoneSession(
                    c.ip, c.port, identity, ProtocolLog.NOOP)) {
                detail = session.probe();
                ok = detail == null;
            } catch (RuntimeException e) {
                detail = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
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
        }, "adb-phone-probe").start();
    }

    @Override
    public boolean isBusy() {
        return busy;
    }

    @Override
    public void close() {
        closed = true;
        ui.removeCallbacksAndMessages(null);
        mdns.stop();
    }
}
