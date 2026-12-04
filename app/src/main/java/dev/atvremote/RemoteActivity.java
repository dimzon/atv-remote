/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package dev.atvremote;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.IBinder;
import android.util.DisplayMetrics;
import android.view.KeyEvent;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import dev.atvremote.core.PacketCodec;

public final class RemoteActivity extends Activity {
    private ConnectionService service;
    private Device current;
    private DeviceRepository repository;
    private TrackpadView trackpad;
    private TextView statusView;
    private View panelDpad;
    private View panelTrackpad;
    private View panelKeyboard;
    private LinearLayout pairingPanel;
    private ConnectionService.Callback serviceCallback;

    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            service = ((ConnectionService.LocalBinder) binder).service();
            serviceCallback = state -> runOnUiThread(() -> {
                statusView.setText(state);
                pairingPanel.setVisibility(state.startsWith("pairing")
                        ? View.VISIBLE : View.GONE);
            });
            service.register(serviceCallback);
            if (current != null) {
                DisplayMetrics metrics = getResources().getDisplayMetrics();
                service.connect(current, Math.round(metrics.widthPixels / metrics.density),
                        Math.round(metrics.heightPixels / metrics.density));
            }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            service = null;
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_remote);
        repository = new DeviceRepository(this);
        String host = getIntent().getStringExtra("host");
        int port = getIntent().getIntExtra("port", 6466);
        String name = getIntent().getStringExtra("name");
        if (host != null) {
            current = new Device(name == null ? host : name, host, port);
        } else if (!repository.all().isEmpty()) {
            current = repository.all().get(0);
        }

        statusView = findViewById(R.id.status);
        panelDpad = findViewById(R.id.panel_dpad);
        panelTrackpad = findViewById(R.id.panel_trackpad);
        panelKeyboard = findViewById(R.id.panel_keyboard);
        pairingPanel = findViewById(R.id.panel_pairing);
        trackpad = findViewById(R.id.panel_trackpad);
        trackpad.setSender(packet -> {
            if (service != null) {
                service.send(packet);
            }
        });

        Spinner spinner = findViewById(R.id.devices);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, deviceNames());
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        spinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id) {
                Device device = repository.all().get(position);
                if (current != null && device.key().equals(current.key())) {
                    return;
                }
                current = device;
                if (service != null) {
                    DisplayMetrics metrics = getResources().getDisplayMetrics();
                    service.connect(current, Math.round(metrics.widthPixels / metrics.density),
                            Math.round(metrics.heightPixels / metrics.density));
                }
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> parent) {
            }
        });

        bindService(new Intent(this, ConnectionService.class), connection, Context.BIND_AUTO_CREATE);

        findViewById(R.id.back_to_list).setOnClickListener(v -> finish());
        findViewById(R.id.btn_log).setOnClickListener(v -> showLog());
        keyButton(R.id.btn_home, KeyEvent.KEYCODE_HOME);
        keyButton(R.id.btn_back, KeyEvent.KEYCODE_BACK);
        keyButton(R.id.btn_play, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);
        keyButton(R.id.d_up, KeyEvent.KEYCODE_DPAD_UP);
        keyButton(R.id.d_down, KeyEvent.KEYCODE_DPAD_DOWN);
        keyButton(R.id.d_left, KeyEvent.KEYCODE_DPAD_LEFT);
        keyButton(R.id.d_right, KeyEvent.KEYCODE_DPAD_RIGHT);
        keyButton(R.id.d_ok, KeyEvent.KEYCODE_ENTER);

        findViewById(R.id.mode_dpad).setOnClickListener(v -> showPanel(0));
        findViewById(R.id.mode_trackpad).setOnClickListener(v -> showPanel(1));
        findViewById(R.id.mode_keyboard).setOnClickListener(v -> showPanel(2));
        showPanel(0);

        EditText text = findViewById(R.id.text);
        findViewById(R.id.send_text).setOnClickListener(v -> {
            String value = text.getText().toString();
            if (!value.isEmpty() && service != null) {
                service.send(new PacketCodec().commitText(value, 1));
                text.setText("");
            }
        });
        findViewById(R.id.enter).setOnClickListener(v -> {
            if (service != null) {
                service.send(new PacketCodec().performEditorAction(6)); // IME_ACTION_DONE
            }
        });

        findViewById(R.id.pair).setOnClickListener(v -> {
            String pin = ((EditText) findViewById(R.id.pin)).getText().toString().trim();
            if (service == null) {
                return;
            }
            if (service.isPairingActive()) {
                service.submitPin(pin); // сессия уже ждёт код с ТВ
            } else {
                service.pair(pin); // стартуем сессию; код можно ввести чуть позже
            }
        });
    }

    private String[] deviceNames() {
        java.util.List<Device> devices = repository.all();
        String[] names = new String[devices.size()];
        for (int i = 0; i < devices.size(); i++) {
            names[i] = devices.get(i).name;
        }
        return names;
    }

    private void keyButton(int id, int keyCode) {
        ((Button) findViewById(id)).setOnClickListener(v -> {
            if (service != null) {
                service.sendKeyEvent(keyCode, 0);
            }
        });
    }

    private void showPanel(int index) {
        panelDpad.setVisibility(index == 0 ? View.VISIBLE : View.GONE);
        panelTrackpad.setVisibility(index == 1 ? View.VISIBLE : View.GONE);
        panelKeyboard.setVisibility(index == 2 ? View.VISIBLE : View.GONE);
    }

    /** Фишка оригинала: аппаратные кнопки громкости телефона управляют ТВ. */
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        if ((code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN)
                && service != null && service.state().equals("connected")) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                service.sendKeyEvent(code, event.getMetaState());
            }
            return true; // громкость телефона не меняем
        }
        return super.dispatchKeyEvent(event);
    }

    private void showLog() {
        TextView text = new TextView(this);
        text.setTextSize(11);
        text.setText(ProtocolLogStore.get().snapshot());
        ScrollView scroll = new ScrollView(this);
        scroll.addView(text);
        new AlertDialog.Builder(this)
                .setTitle(R.string.log)
                .setView(scroll)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    @Override
    protected void onDestroy() {
        if (service != null && serviceCallback != null) {
            service.unregister(serviceCallback);
        }
        unbindService(connection);
        super.onDestroy();
    }
}
