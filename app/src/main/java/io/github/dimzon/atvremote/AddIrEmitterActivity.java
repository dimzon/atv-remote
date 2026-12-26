/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;
import io.github.dimzon.atvremote.core.ProtocolLog;
import io.github.dimzon.atvremote.core.tuya.TuyaDiscovery;
import io.github.dimzon.atvremote.core.tuya.TuyaOpenApiClient;
import io.github.dimzon.atvremote.ir.ConfiguredIrDriver;
import io.github.dimzon.atvremote.ir.IrConfigHost;
import io.github.dimzon.atvremote.ir.IrConfigUi;
import io.github.dimzon.atvremote.ir.IrDriverFactory;
import io.github.dimzon.atvremote.ir.IrDriverRegistry;
import io.github.dimzon.atvremote.ir.IrEmitterManager;
import io.github.dimzon.atvremote.ir.IrEmitterRecord;
import io.github.dimzon.atvremote.ir.IrEndpointCandidate;
import io.github.dimzon.atvremote.ir.tuya.TuyaDriverFactory;
import io.github.dimzon.atvremote.ir.tuya.TuyaIrConfig;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Мастер добавления ИК-излучателя:
 * - «Из аккаунта Tuya»: официальный OpenAPI с Access ID/Secret пользователя (не сохраняются);
 * - «Вручную (эксперт)»: прямой ввод IP/Dev ID/LocalKey через панель драйвера.
 */
public final class AddIrEmitterActivity extends Activity implements IrConfigHost {
    public static final String EXTRA_UID = "emitter_uid";
    private static final long NEW = -1L;
    private static final String[] REGIONS = {"eu", "us", "us-e", "eu-w", "cn", "in", "sg"};

    private final Handler ui = new Handler(Looper.getMainLooper());
    private IrEmitterManager manager;
    private IrDriverFactory factory;
    private ConfiguredIrDriver configured;
    private IrConfigUi uiPanel;
    private RadioGroup modeGroup;
    private RadioButton modeCloud;
    private RadioButton modeExpert;
    private LinearLayout cloudPanel;
    private LinearLayout expertPanel;
    private EditText accessIdInput;
    private EditText accessSecretInput;
    private Spinner regionSpinner;
    private Button loadButton;
    private ListView cloudList;
    private EditText nameInput;
    private Spinner typeSpinner;
    private TextView typeLabel;
    private final List<IrDriverFactory> driverTypes = new ArrayList<>();
    private boolean suppressTypeEvent;
    private io.github.dimzon.atvremote.core.IdentityStore identity;
    private TextView status;
    private Button checkButton;
    private Button saveButton;
    private FrameLayout configHost;
    private final List<TuyaOpenApiClient.Device> cloudDevices = new ArrayList<>();
    private ArrayAdapter<String> cloudAdapter;
    private long editUid = NEW;
    private boolean busy;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_add_ir_emitter);
        Insets.apply(this);
        manager = IrEmitterManager.get();
        manager.init(this);
        identity = io.github.dimzon.atvremote.ir.IdentityFiles.load(this);
        ((TextView) findViewById(R.id.top_title)).setText(R.string.ir_emitter_add_title);
        findViewById(R.id.top_back).setOnClickListener(v -> finish());

        modeGroup = findViewById(R.id.ir_emitter_mode);
        modeCloud = findViewById(R.id.ir_emitter_mode_cloud);
        modeExpert = findViewById(R.id.ir_emitter_mode_expert);
        cloudPanel = findViewById(R.id.ir_emitter_cloud_panel);
        expertPanel = findViewById(R.id.ir_emitter_expert_panel);
        accessIdInput = findViewById(R.id.ir_emitter_access_id);
        accessSecretInput = findViewById(R.id.ir_emitter_access_secret);
        regionSpinner = findViewById(R.id.ir_emitter_region);
        loadButton = findViewById(R.id.ir_emitter_load);
        cloudList = findViewById(R.id.ir_emitter_cloud_list);
        nameInput = findViewById(R.id.ir_emitter_name);
        typeSpinner = findViewById(R.id.ir_emitter_type);
        typeLabel = findViewById(R.id.ir_emitter_type_label);
        status = findViewById(R.id.ir_emitter_status);
        checkButton = findViewById(R.id.ir_emitter_check);
        saveButton = findViewById(R.id.ir_emitter_save);
        configHost = findViewById(R.id.ir_emitter_config_host);

        regionSpinner.setAdapter(new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_dropdown_item, REGIONS));
        cloudAdapter = new ArrayAdapter<>(this,
                android.R.layout.simple_list_item_1, new ArrayList<String>());
        cloudList.setAdapter(cloudAdapter);

        editUid = getIntent().getLongExtra(EXTRA_UID, NEW);
        if (editUid != NEW) {
            forceExpertMode();
            typeSpinner.setVisibility(View.GONE);
            typeLabel.setVisibility(View.GONE);
            IrEmitterRecord record = manager.store().get(editUid);
            if (record == null) {
                finish();
                return;
            }
            ((TextView) findViewById(R.id.top_title)).setText(R.string.ir_emitter_edit_title);
            factory = IrDriverRegistry.get(record.type);
            if (factory == null) {
                showStatus(getString(R.string.ir_emitter_no_drivers), true);
                setButtonsEnabled(false);
                return;
            }
            configured = factory.fromJson(record.json);
            showPanel(configured, record.name);
        } else {
            initTypeSpinner();
            modeGroup.setOnCheckedChangeListener((group, checked) ->
                    setMode(checked == R.id.ir_emitter_mode_cloud));
            setMode(true);
        }

        loadButton.setOnClickListener(v -> loadCloudDevices());
        cloudList.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < cloudDevices.size()) {
                selectCloudDevice(cloudDevices.get(position));
            }
        });
        checkButton.setOnClickListener(v -> runProbe());
        saveButton.setOnClickListener(v -> save());
    }

    private void forceExpertMode() {
        modeGroup.setVisibility(View.GONE);
        cloudPanel.setVisibility(View.GONE);
        expertPanel.setVisibility(View.VISIBLE);
    }

    private void initTypeSpinner() {
        driverTypes.clear();
        driverTypes.addAll(IrDriverRegistry.all());
        List<String> labels = new ArrayList<>();
        for (IrDriverFactory f : driverTypes) {
            labels.add(getString(f.labelRes()));
        }
        typeSpinner.setAdapter(new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_dropdown_item, labels));
        typeSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (suppressTypeEvent || editUid != NEW || position < 0
                        || position >= driverTypes.size()) {
                    return;
                }
                IrDriverFactory next = driverTypes.get(position);
                if (factory != null && next.type().equals(factory.type())) {
                    return;
                }
                factory = next;
                configured = next.createDefault();
                showPanel(configured, nameInput.getText().toString());
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
    }

    private void selectDriverType(String type) {
        suppressTypeEvent = true;
        for (int i = 0; i < driverTypes.size(); i++) {
            if (driverTypes.get(i).type().equals(type)) {
                typeSpinner.setSelection(i, false);
                break;
            }
        }
        suppressTypeEvent = false;
    }

    private IrDriverFactory selectedDriverFactory() {
        int pos = typeSpinner.getSelectedItemPosition();
        if (pos >= 0 && pos < driverTypes.size()) {
            return driverTypes.get(pos);
        }
        return driverTypes.isEmpty() ? null : driverTypes.get(0);
    }

    private void setMode(boolean cloud) {
        cloudPanel.setVisibility(cloud ? View.VISIBLE : View.GONE);
        expertPanel.setVisibility(cloud ? View.GONE : View.VISIBLE);
        checkButton.setVisibility(cloud ? View.GONE : View.VISIBLE);
        saveButton.setVisibility(cloud ? View.GONE : View.VISIBLE);
        showStatus("", false);
        if (!cloud && uiPanel == null && editUid == NEW) {
            IrDriverFactory selected = selectedDriverFactory();
            factory = selected != null ? selected : new TuyaDriverFactory();
            configured = factory.createDefault();
            showPanel(configured, nameInput.getText().toString());
        }
    }

    private void showPanel(ConfiguredIrDriver driver, String name) {
        if (uiPanel != null) {
            uiPanel.close();
        }
        configHost.removeAllViews();
        uiPanel = driver.createConfigView(this, this);
        uiPanel.load(driver.toJson(), name);
        configHost.addView(uiPanel.view());
        nameInput.setText(name == null ? "" : name);
        showStatus("", false);
    }

    private void loadCloudDevices() {
        if (busy) {
            return;
        }
        final String aid = accessIdInput.getText().toString().trim();
        final String secret = accessSecretInput.getText().toString().trim();
        if (aid.isEmpty() || secret.isEmpty()) {
            showStatus(getString(R.string.ir_emitter_credentials_required), true);
            return;
        }
        // Секрет проекта не остаётся в поле/Accessibility-дампе дольше, чем нужно.
        accessSecretInput.setText("");
        final String region = (String) regionSpinner.getSelectedItem();
        setBusy(true);
        showStatus(getString(R.string.ir_emitter_loading), false);
        new Thread(() -> {
            List<TuyaOpenApiClient.Device> loaded = null;
            Map<String, TuyaDiscovery.Device> local = new HashMap<>();
            String error = null;
            try {
                for (TuyaDiscovery.Device d : TuyaDiscovery.discover(1600, ProtocolLog.NOOP)) {
                    local.put(d.devId, d);
                }
                try (TuyaOpenApiClient api = new TuyaOpenApiClient(
                        aid, secret, region, ProtocolLog.NOOP)) {
                    loaded = api.listDevices();
                }
            } catch (Exception e) {
                error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            }
            final List<TuyaOpenApiClient.Device> result = loaded;
            final String err = error;
            ui.post(() -> {
                setBusy(false);
                if (err != null) {
                    showStatus(getString(R.string.ir_emitter_cloud_error, err), true);
                    return;
                }
                cloudDevices.clear();
                if (result != null) {
                    for (TuyaOpenApiClient.Device d : result) {
                        TuyaDiscovery.Device lan = local.get(d.id);
                        if (lan != null) {
                            d.ip = lan.ip;
                            d.version = lan.version;
                        }
                        cloudDevices.add(d);
                    }
                }
                List<String> labels = new ArrayList<>();
                for (TuyaOpenApiClient.Device d : cloudDevices) {
                    labels.add(d.name + " · " + d.id
                            + (d.online ? " · online" : "")
                            + (d.localKey.length() == 16 ? "" : " · no key"));
                }
                cloudAdapter.clear();
                cloudAdapter.addAll(labels);
                cloudAdapter.notifyDataSetChanged();
                cloudList.setVisibility(cloudDevices.isEmpty() ? View.GONE : View.VISIBLE);
                showStatus(getString(cloudDevices.isEmpty()
                        ? R.string.ir_emitter_cloud_empty : R.string.ir_emitter_cloud_select),
                        cloudDevices.isEmpty());
            });
        }, "tuya-openapi-load").start();
    }

    private void selectCloudDevice(TuyaOpenApiClient.Device d) {
        if (d.localKey.length() != 16) {
            showStatus(getString(R.string.ir_emitter_no_local_key), true);
            return;
        }
        TuyaIrConfig c = new TuyaIrConfig();
        c.v = 1;
        c.ip = d.ip;
        c.port = 6668;
        c.version = d.version == null || d.version.isEmpty()
                ? "3.5" : d.version;
        c.devId = d.id;
        c.localKey = d.localKey;
        if (editUid == NEW) {
            IrEmitterRecord adopted = manager.adoptExisting("tuya",
                    new IrEndpointCandidate(d.id, d.ip, c.port, d.version, d.localKey),
                    editUid);
            if (adopted != null) {
                onExistingEmitterUpdated(adopted);
                return;
            }
        }
        factory = new TuyaDriverFactory();
        selectDriverType("tuya");
        configured = factory.fromJson(c.toJson());
        cloudPanel.setVisibility(View.GONE);
        expertPanel.setVisibility(View.VISIBLE);
        checkButton.setVisibility(View.VISIBLE);
        saveButton.setVisibility(View.VISIBLE);
        showPanel(configured, d.name);
        if (uiPanel instanceof io.github.dimzon.atvremote.ir.tuya.TuyaConfigUi) {
            io.github.dimzon.atvremote.ir.tuya.TuyaConfigUi tui =
                    (io.github.dimzon.atvremote.ir.tuya.TuyaConfigUi) uiPanel;
            tui.setDiscoveryVisible(false);
            tui.setAdvancedOpen(c.ip == null || c.ip.isEmpty());
        }
        if (c.ip == null || c.ip.isEmpty()) {
            showStatus(getString(R.string.ir_tuya_cloud_no_ip, d.name), true);
        } else {
            showStatus(getString(R.string.ir_tuya_cloud_selected, d.name, c.ip, c.version), false);
        }
    }

    @Override
    public void setBusy(boolean value) {
        busy = value;
        setButtonsEnabled(!value);
        loadButton.setEnabled(!value);
        modeGroup.setEnabled(!value);
    }

    private void setButtonsEnabled(boolean enabled) {
        checkButton.setEnabled(enabled);
        saveButton.setEnabled(enabled);
    }

    @Override
    public void showStatus(String text, boolean error) {
        status.setText(text == null ? "" : text);
        status.setTextColor(getColor(error ? R.color.color_danger : R.color.color_success));
    }

    @Override
    public void finishWithResult() {
        setResult(RESULT_OK);
        finish();
    }

    @Override
    public long editingUid() {
        return editUid == NEW ? -1L : editUid;
    }

    @Override
    public io.github.dimzon.atvremote.core.IdentityStore identity() {
        return identity;
    }

    @Override
    public void onExistingEmitterUpdated(IrEmitterRecord record) {
        Toast.makeText(this,
                getString(R.string.ir_emitter_existing_updated,
                        record == null ? "" : record.name),
                Toast.LENGTH_SHORT).show();
        finishWithResult();
    }

    private void tryAdoptExisting(Runnable onNoMatch) {
        if (editUid != NEW || uiPanel == null || factory == null) {
            onNoMatch.run();
            return;
        }
        final IrEndpointCandidate candidate = uiPanel.endpointCandidate();
        if (candidate == null) {
            onNoMatch.run();
            return;
        }
        final String type = factory.type();
        setBusy(true);
        showStatus(getString(R.string.ir_emitter_status_checking), false);
        new Thread(() -> {
            IrEmitterRecord adopted = null;
            try {
                adopted = manager.adoptExisting(type, candidate, editUid);
            } catch (RuntimeException ignored) {
            }
            final IrEmitterRecord result = adopted;
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                setBusy(false);
                if (result != null) {
                    onExistingEmitterUpdated(result);
                } else {
                    onNoMatch.run();
                }
            });
        }, "ir-adopt-existing").start();
    }

    private void runProbe() {
        if (uiPanel == null || uiPanel.isBusy() || busy) {
            return;
        }
        tryAdoptExisting(this::doProbe);
    }

    private void doProbe() {
        if (uiPanel == null || uiPanel.isBusy()) {
            return;
        }
        String err = uiPanel.validate();
        if (err != null) {
            showStatus(err, true);
            return;
        }
        showStatus(getString(R.string.ir_emitter_status_checking), false);
        uiPanel.probe((ok, detail) -> showStatus(ok
                ? getString(R.string.ir_emitter_probe_ok)
                : getString(R.string.ir_emitter_probe_fail,
                        detail == null ? "" : detail), !ok));
    }

    private void save() {
        if (uiPanel == null || factory == null || uiPanel.isBusy() || busy) {
            return;
        }
        tryAdoptExisting(this::doSave);
    }

    private void doSave() {
        if (uiPanel == null || factory == null || uiPanel.isBusy()) {
            return;
        }
        String name = nameInput.getText().toString().trim();
        if (name.isEmpty()) {
            name = getString(factory.labelRes());
        }
        String err = uiPanel.validate();
        if (err != null) {
            showStatus(err, true);
            return;
        }
        uiPanel.load(uiPanel.configJson(), name);
        String json = factory.normalizeJson(uiPanel.configJson());

        long uid = editUid;
        if (uid == NEW) {
            for (IrEmitterRecord existing : manager.store().list()) {
                if (factory.type().equals(existing.type)
                        && factory.sameDevice(json, existing.json)) {
                    uid = existing.uid;
                    break;
                }
            }
        }
        if (uid == NEW) {
            uid = manager.store().insert(name, factory.type(), json);
        } else {
            manager.store().update(uid, name, factory.type(), json);
        }
        manager.invalidate(uid);
        UiSettings settings = new UiSettings(this);
        if (settings.irDefaultEmitter().isEmpty()) {
            settings.setIrDefaultEmitter(Long.toString(uid));
        }
        Toast.makeText(this, R.string.ir_emitter_saved, Toast.LENGTH_SHORT).show();
        finishWithResult();
    }

    @Override
    protected void onDestroy() {
        if (uiPanel != null) {
            uiPanel.close();
        }
        accessSecretInput.setText("");
        super.onDestroy();
    }
}
