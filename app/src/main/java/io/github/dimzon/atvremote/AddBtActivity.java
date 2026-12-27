/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioGroup;
import android.widget.TextView;
import io.github.dimzon.atvremote.bt.BluetoothSupport;
import io.github.dimzon.atvremote.core.RemoteTV;
import io.github.dimzon.atvremote.core.bt.BtProfile;
import java.util.List;
import java.util.Locale;

/** Добавление Bluetooth HID-устройства: включить BT, спарить, выбрать цель и профиль. */
public final class AddBtActivity extends Activity {
    private static final int REQ_ENABLE = 41;
    private static final int REQ_DISCOVERABLE = 42;
    private static final int REQ_PERMISSIONS = 43;
    private static final int DISCOVERABLE_SECONDS = 300;

    private DeviceRepository repository;
    private TextView statusView;
    private TextView emptyView;
    private LinearLayout devicesContainer;
    private View btnEnable;
    private Button btnDiscoverable;
    private View btnRefresh;
    private RadioGroup profileGroup;
    private RadioGroup modeGroup;
    private boolean permissionAsked;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_add_bt);
        repository = new DeviceRepository(this);

        findViewById(R.id.top_back).setOnClickListener(v -> finish());
        ((TextView) findViewById(R.id.top_title)).setText(R.string.add_bt_remote);
        statusView = findViewById(R.id.bt_status);
        emptyView = findViewById(R.id.bt_empty);
        devicesContainer = findViewById(R.id.bt_devices_container);
        btnEnable = findViewById(R.id.btn_bt_enable);
        btnDiscoverable = findViewById(R.id.btn_bt_discoverable);
        btnRefresh = findViewById(R.id.btn_bt_refresh);
        profileGroup = findViewById(R.id.bt_profile_group);
        profileGroup.check(R.id.bt_profile_tv);
        modeGroup = findViewById(R.id.bt_mode_group);
        modeGroup.check(R.id.bt_mode_classic);
        modeGroup.setOnCheckedChangeListener((group, id) -> refresh());

        btnEnable.setOnClickListener(v -> requestEnable());
        btnDiscoverable.setOnClickListener(v -> requestDiscoverable());
        btnRefresh.setOnClickListener(v -> refresh());

        if (!BluetoothSupport.isSupported(this)) {
            statusView.setText(R.string.bt_unsupported);
            statusView.setVisibility(View.VISIBLE);
            btnEnable.setVisibility(View.GONE);
            btnDiscoverable.setVisibility(View.GONE);
            btnRefresh.setVisibility(View.GONE);
            profileGroup.setVisibility(View.GONE);
            modeGroup.setVisibility(View.GONE);
            emptyView.setVisibility(View.GONE);
            devicesContainer.setVisibility(View.GONE);
            return;
        }
        refresh();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!BluetoothSupport.isSupported(this)) {
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                && (!BluetoothSupport.hasConnectPermission(this) || !BluetoothSupport.hasAdvertisePermission(this))
                && !permissionAsked) {
            permissionAsked = true;
            requestPermissions(new String[]{
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_ADVERTISE
            }, REQ_PERMISSIONS);
            return;
        }
        refresh();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && BluetoothSupport.isSupported(this)) {
            refresh();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PERMISSIONS) {
            refresh();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_DISCOVERABLE && resultCode > 0) {
            statusView.setText(R.string.bt_discoverable_started);
            statusView.setTextColor(getColor(R.color.color_text_secondary));
            statusView.setVisibility(View.VISIBLE);
        }
        refresh();
    }

    private void requestEnable() {
        try {
            startActivityForResult(
                    new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), REQ_ENABLE);
        } catch (RuntimeException e) {
            statusView.setText(R.string.bt_err_unavailable);
            statusView.setVisibility(View.VISIBLE);
        }
    }

    private void requestDiscoverable() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                && !BluetoothSupport.hasAdvertisePermission(this)) {
            requestPermissions(new String[]{
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_ADVERTISE
            }, REQ_PERMISSIONS);
            return;
        }
        if (modeGroup.getCheckedRadioButtonId() != R.id.bt_mode_classic) {
            // Для первого сопряжения ATVV сервер должен быть готов до поиска на ТВ.
            EditText input = new EditText(this);
            input.setHint("AA:BB:CC:DD:EE:FF");
            input.setSingleLine();
            android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(this)
                    .setTitle(R.string.ble_address).setView(input)
                    .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.connect, null).show();
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                String address = input.getText().toString().trim().replace('-', ':').toUpperCase(Locale.ROOT);
                if (!BluetoothAdapter.checkBluetoothAddress(address)) {
                    input.setError(input.getHint());
                    return;
                }
                dialog.dismiss();
                pick(address, address, false);
            });
            return;
        }
        try {
            Intent intent = new Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE);
            intent.putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION,
                    DISCOVERABLE_SECONDS);
            startActivityForResult(intent, REQ_DISCOVERABLE);
        } catch (RuntimeException e) {
            statusView.setText(R.string.bt_err_unavailable);
            statusView.setVisibility(View.VISIBLE);
        }
    }

    private void refresh() {
        if (!BluetoothSupport.isSupported(this)) {
            return;
        }
        devicesContainer.removeAllViews();
        int mode = modeGroup.getCheckedRadioButtonId();
        boolean voice = mode != R.id.bt_mode_classic;
        btnDiscoverable.setText(voice ? R.string.ble_address : R.string.btn_bt_discoverable);
        ((TextView) findViewById(R.id.bt_hint)).setText(mode == R.id.bt_mode_atvv ? R.string.bt_atvv_hint
                : voice ? R.string.ble_hint : R.string.bt_discoverable_hint);
        if (!BluetoothSupport.isEnabled(this)) {
            statusView.setText(R.string.bt_disabled);
            statusView.setTextColor(getColor(R.color.color_danger));
            statusView.setVisibility(View.VISIBLE);
            btnEnable.setVisibility(View.VISIBLE);
            btnDiscoverable.setVisibility(View.GONE);
            btnRefresh.setVisibility(View.GONE);
            emptyView.setVisibility(View.GONE);
            return;
        }
        if (!BluetoothSupport.hasConnectPermission(this)) {
            statusView.setText(R.string.bt_permission_needed);
            statusView.setTextColor(getColor(R.color.color_danger));
            statusView.setVisibility(View.VISIBLE);
            btnEnable.setVisibility(View.GONE);
            btnDiscoverable.setVisibility(View.GONE);
            btnRefresh.setVisibility(View.GONE);
            emptyView.setVisibility(View.GONE);
            return;
        }
        btnEnable.setVisibility(View.GONE);
        btnDiscoverable.setVisibility(View.VISIBLE);
        btnRefresh.setVisibility(View.VISIBLE);

        List<BluetoothSupport.Bonded> bonded = BluetoothSupport.bondedDevices(this);
        if (bonded.isEmpty()) {
            statusView.setText(R.string.bt_ready);
            statusView.setTextColor(getColor(R.color.color_text_secondary));
            statusView.setVisibility(View.VISIBLE);
            emptyView.setVisibility(voice ? View.GONE : View.VISIBLE);
            if (voice) statusView.setVisibility(View.GONE);
            return;
        }
        statusView.setText(R.string.bt_ready);
        statusView.setTextColor(getColor(R.color.color_text_secondary));
        statusView.setVisibility(View.VISIBLE);
        emptyView.setVisibility(View.GONE);
        for (BluetoothSupport.Bonded device : bonded) {
            devicesContainer.addView(buildRow(device));
        }
    }

    private View buildRow(final BluetoothSupport.Bonded device) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(12), dp(12), dp(12));
        row.setMinimumHeight(dp(64));
        row.setBackgroundResource(R.drawable.glass_outline_capsule);
        row.setClickable(true);
        row.setFocusable(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        row.setLayoutParams(lp);

        LinearLayout text = new LinearLayout(this);
        text.setOrientation(LinearLayout.VERTICAL);
        text.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView title = new TextView(this);
        title.setText(device.displayName());
        title.setTextSize(15);
        title.setTextColor(getColor(R.color.color_text_primary));
        text.addView(title);
        TextView sub = new TextView(this);
        sub.setText(device.address);
        sub.setTextSize(12.5f);
        sub.setTextColor(getColor(R.color.color_text_secondary));
        sub.setPadding(0, dp(2), 0, 0);
        text.addView(sub);
        row.addView(text);
        row.setOnClickListener(v -> pick(device.address, device.displayName(), true));
        return row;
    }

    private void pick(String mac, String displayName, boolean bonded) {
        String profileId = profileGroup.getCheckedRadioButtonId() == R.id.bt_profile_universal
                ? BtProfile.UNIVERSAL.id : BtProfile.ANDROID_TV.id;
        int mode = modeGroup.getCheckedRadioButtonId();
        String protocol = mode == R.id.bt_mode_atvv ? RemoteTV.BT_ATVV
                : mode == R.id.bt_mode_ble ? RemoteTV.BLE : RemoteTV.BT;
        Device existing = repository.findBluetooth(protocol, mac);
        String name = existing != null && existing.name != null && !existing.name.isEmpty()
                ? existing.name : displayName;
        Device device = existing != null ? existing : new Device(name, mac, 0);
        device.name = name;
        device.protocol = protocol;
        device.fingerprint = Device.bluetoothFingerprint(protocol, mac);
        device.networkHash = "";
        device.btProfile = profileId;
        device.paired = bonded || device.paired;
        device.source = "bt";
        device.lastSeen = System.currentTimeMillis();
        if (bonded) repository.upsert(device);

        Intent intent = new Intent(this, RemoteActivity.class);
        intent.putExtra("host", device.host);
        intent.putExtra("port", 0);
        intent.putExtra("name", device.name);
        intent.putExtra("protocol", protocol);
        intent.putExtra("fingerprint", device.fingerprint);
        intent.putExtra("btProfile", device.btProfile);
        startActivity(intent);
        finish();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
