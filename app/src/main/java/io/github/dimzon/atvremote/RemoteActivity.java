/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.speech.RecognizerIntent;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;
import io.github.dimzon.atvremote.core.ImeInfo;
import io.github.dimzon.atvremote.core.RemoteKey;
import io.github.dimzon.atvremote.core.RemoteTV;
import io.github.dimzon.atvremote.ui.DeviceSwitcherSheet;
import io.github.dimzon.atvremote.ui.ProtocolInfoSheet;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class RemoteActivity extends Activity {
    private static final int REQUEST_MIC = 1;
    private static final int REQUEST_VOICE_RECOGNIZE = 2;
    private static final int REQ_ADD_TV = 3;
    private static final int REQUEST_NOTIF = 4;

    private ConnectionService service;
    private Device current;
    private DeviceRepository repository;
    private UiSettings settings;
    private ImageView protoIcon;
    private TextView titleView;
    private View statusBanner;
    private ProgressBar bannerProgress;
    private TextView bannerText;
    private TextView bannerAction1;
    private TextView bannerAction2;
    private View panelDpad;
    private View panelTrackpad;
    private View panelKeyboard;
    private View panelMedia;
    private LinearLayout pairingPanel;
    private EditText pinField;
    private EditText pairingPortField;
    private TextView pairProtocol;
    private TextView pairHintText;
    private TextView pairFormat;
    private TextView pairStatus;
    private ImageButton voiceButton;
    private EditText textField;
    private TextView imeCaption;
    private boolean resumed;
    private boolean pairVisible;
    private boolean pairSession;
    private boolean imeSession;
    private boolean mediaPlaying;
    private int imeActionId = 6;
    private boolean applying;
    private boolean voiceHolding;
    private boolean voicePermissionFromHold;
    private int currentTab;
    private int tabBeforeIme;
    private boolean mouseMode;
    private boolean gyroMode;
    private GyroMouse gyroMouse;
    private View mouseToggle;
    private View gyroToggle;
    private View trackpadModes;
    private Button modeDpad;
    private Button modeTrackpad;
    private Button modeKeyboard;
    private Button modeMedia;
    private TextView volumeHint;
    private boolean volumeHintShown;
    private final Runnable hideVolumeHint = () -> {
        if (volumeHint != null) {
            volumeHint.setVisibility(View.GONE);
        }
    };
    private RemoteTV.State lastState = RemoteTV.State.DISCONNECTED;
    private String lastStateText = "";

    private final ConnectionService.Callback serviceCallback = new ConnectionService.Callback() {
        @Override
        public void onState(RemoteTV.State state, String text) {
            lastState = state;
            lastStateText = text == null ? "" : text;
            RemoteTV tv = tv();
            updateCapabilities(tv);
            boolean pairing = state == RemoteTV.State.PAIRING_REQUIRED
                    || state == RemoteTV.State.PAIRING;
            if (pairing) {
                if (!pairVisible) {
                    configurePairOverlay();
                    pairingPanel.setVisibility(View.VISIBLE);
                    pinField.requestFocus();
                    pinField.post(() -> {
                        InputMethodManager imm = (InputMethodManager)
                                getSystemService(INPUT_METHOD_SERVICE);
                        if (imm != null) {
                            imm.showSoftInput(pinField, 0);
                        }
                    });
                    if (service != null && !service.isPairingActive()) {
                        service.pair("");
                    }
                }
                if (state == RemoteTV.State.PAIRING && !pairSession) {
                    pinField.setText("");
                }
                pairSession = state == RemoteTV.State.PAIRING;
                pairVisible = true;
                pairStatus.setVisibility(View.VISIBLE);
                pairStatus.setTextColor(getColor(R.color.color_text_secondary));
                if (state == RemoteTV.State.PAIRING_REQUIRED) {
                    pairStatus.setText(lastStateText.isEmpty()
                            ? getString(R.string.state_pairing_required) : lastStateText);
                } else {
                    pairStatus.setText(R.string.state_pairing);
                }
            } else {
                pairVisible = false;
                pairSession = false;
                pairingPanel.setVisibility(View.GONE);
            }
            if (state == RemoteTV.State.CONNECTED) {
                clearPin();
                maybeAskNotifications();
            }
            updateBanner();
        }

        @Override
        public void onVoiceStarted() {
            voiceButton.setImageResource(R.drawable.btn_mic_open);
        }

        @Override
        public void onVoiceStopped() {
            voiceButton.setImageResource(R.drawable.btn_mic_closed);
            setVoiceLevel(0);
        }

        @Override
        public void onVoiceFailed(String reason) {
            Toast.makeText(RemoteActivity.this, reason, Toast.LENGTH_LONG).show();
        }

        @Override
        public void onVoiceLevel(float level) {
            setVoiceLevel(level);
        }

        @Override
        public void onShowIme(ImeInfo info) {
            if (!imeSession) {
                tabBeforeIme = currentTab;
            }
            imeSession = true;
            imeActionId = info != null && info.actionId != 0 ? info.actionId : 6;
            String field = info == null ? null
                    : info.fieldName != null ? info.fieldName
                    : info.hintText != null ? info.hintText : info.packageName;
            imeCaption.setVisibility(field == null ? View.GONE : View.VISIBLE);
            if (field != null) {
                imeCaption.setText(getString(R.string.ime_active, field));
            }
            clearTextField();
            modeKeyboard.setVisibility(View.VISIBLE);
            showPanel(2);
        }

        @Override
        public void onHideIme() {
            imeSession = false;
            imeCaption.setVisibility(View.GONE);
            clearTextField();
            int target = tabBeforeIme == 2 ? 0 : tabBeforeIme;
            showPanel(target);
            updateCapabilities(tv());
        }
    };

    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            service = ((ConnectionService.LocalBinder) binder).service();
            if (current == null) {
                current = service.activeDevice();
            }
            service.register(serviceCallback);
            if (current != null && !current.uiKey().equals(service.targetUiKey())) {
                service.connect(current);
            }
            if (resumed) {
                service.setActive(true);
            }
            showHeader(current);
            updateCapabilities(tv());
            updateBanner();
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
        Insets.apply(this);
        repository = new DeviceRepository(this);
        settings = new UiSettings(this);
        lastStateText = getString(R.string.not_connected);
        String host = getIntent().getStringExtra("host");
        int port = getIntent().getIntExtra("port", 6466);
        String name = getIntent().getStringExtra("name");
        String protocol = getIntent().getStringExtra("protocol");
        if (host != null) {
            current = new Device(name == null ? host : name, host, port);
            if (protocol != null) {
                current.protocol = protocol;
            }
            String fingerprint = getIntent().getStringExtra("fingerprint");
            if (fingerprint != null) {
                current.fingerprint = fingerprint;
            }
            String btProfile = getIntent().getStringExtra("btProfile");
            if (btProfile != null && !btProfile.isEmpty()) {
                current.btProfile = btProfile;
            }
        } else if (!repository.forNetwork(NetworkKey.current(this)).isEmpty()) {
            current = repository.forNetwork(NetworkKey.current(this)).get(0);
        }

        titleView = findViewById(R.id.title);
        protoIcon = findViewById(R.id.proto_icon);
        showHeader(current);

        findViewById(R.id.back).setOnClickListener(v -> handleBack());
        findViewById(R.id.settings).setOnClickListener(
                v -> startActivity(new Intent(this, SettingsActivity.class)));
        findViewById(R.id.header_switch).setOnClickListener(v -> showSwitcher());

        statusBanner = findViewById(R.id.status_banner);
        bannerProgress = findViewById(R.id.banner_progress);
        bannerText = findViewById(R.id.banner_text);
        bannerAction1 = findViewById(R.id.banner_action1);
        bannerAction2 = findViewById(R.id.banner_action2);

        panelDpad = findViewById(R.id.dpad);
        panelTrackpad = findViewById(R.id.panel_trackpad);
        panelKeyboard = findViewById(R.id.panel_keyboard);
        panelMedia = findViewById(R.id.panel_media);
        modeDpad = findViewById(R.id.mode_dpad);
        modeTrackpad = findViewById(R.id.mode_trackpad);
        modeKeyboard = findViewById(R.id.mode_keyboard);
        modeMedia = findViewById(R.id.mode_media);
        volumeHint = findViewById(R.id.volume_hint);

        pairingPanel = findViewById(R.id.panel_pairing);
        pinField = findViewById(R.id.pin);
        pairingPortField = io.github.dimzon.atvremote.ui.AdbPairingExtras.attachPortField(
                pairingPanel, pinField, 10);
        pairingPortField.setVisibility(View.GONE);
        pairProtocol = findViewById(R.id.pair_protocol);
        pairHintText = findViewById(R.id.pair_hint_text);
        pairFormat = findViewById(R.id.pair_format);
        pairStatus = findViewById(R.id.pair_status);
        pinField.setImeOptions(EditorInfo.IME_ACTION_DONE);
        pinField.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                findViewById(R.id.pair).performClick();
                return true;
            }
            return false;
        });

        voiceButton = findViewById(R.id.btn_voice);
        trackpadModes = findViewById(R.id.trackpad_modes);
        mouseToggle = findViewById(R.id.mouse_toggle);
        mouseToggle.setOnClickListener(v -> {
            tapHaptic(v);
            toggleMouseMode();
        });
        gyroToggle = findViewById(R.id.gyro_toggle);
        gyroToggle.setOnClickListener(v -> {
            tapHaptic(v);
            toggleGyroMode();
        });
        gyroMouse = new GyroMouse(this, (dx, dy) -> {
            RemoteTV t = tv();
            if (t != null) {
                float scale = settings.gyroSensitivity();
                t.mouseMove(dx * scale, dy * scale);
            }
        });

        textField = findViewById(R.id.text);
        imeCaption = findViewById(R.id.ime_caption);
        textField.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (applying || !imeSession) {
                    return;
                }
                RemoteTV tv = tv();
                if (tv != null && tv.state() == RemoteTV.State.CONNECTED) {
                    tv.setComposingText(s.toString(), 1);
                }
            }
        });

        findViewById(R.id.pairing_cancel).setOnClickListener(v -> {
            if (service != null) {
                service.cancelPairing();
            }
            openDevices();
        });

        bindService(new Intent(this, ConnectionService.class), connection,
                Context.BIND_AUTO_CREATE);

        keyButton(R.id.btn_home, RemoteKey.HOME);
        keyButton(R.id.btn_back, RemoteKey.BACK);
        keyButton(R.id.btn_menu, RemoteKey.MENU);
        keyButton(R.id.btn_mute_quick, RemoteKey.MUTE);
        findViewById(R.id.btn_play).setOnClickListener(v -> {
            tapHaptic(v);
            togglePlayPause();
        });
        ((DpadView) findViewById(R.id.dpad)).setListener((action, keyCode) -> {
            RemoteTV tv = tv();
            if (tv == null) {
                return;
            }
            RemoteKey key = RemoteKey.fromAndroidCode(keyCode);
            if (key == null) {
                tv.sendKeyEvent(action, keyCode);
            } else if (action == RemoteTV.ACTION_DOWN) {
                if (settings.hapticsEnabled()) {
                    Haptics.tap(findViewById(R.id.dpad));
                }
                tv.pressAndHold(key);
            } else if (action == RemoteTV.ACTION_UP) {
                tv.releaseKey(key);
            }
        });

        voiceButton.setOnClickListener(v -> toggleVoice());
        voiceButton.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    voiceHolding = true;
                    v.setPressed(true);
                    v.setAlpha(0.75f);
                    startVoiceHold();
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    voiceHolding = false;
                    v.setPressed(false);
                    v.setAlpha(1f);
                    stopVoiceHold();
                    return true;
                default:
                    return false;
            }
        });

        modeDpad.setOnClickListener(v -> {
            tapHaptic(v);
            showPanel(0);
        });
        modeTrackpad.setOnClickListener(v -> {
            tapHaptic(v);
            showPanel(1);
        });
        modeKeyboard.setOnClickListener(v -> {
            tapHaptic(v);
            showPanel(2);
        });
        modeMedia.setOnClickListener(v -> {
            tapHaptic(v);
            showPanel(3);
        });

        Object[][] keys = {
                {R.id.m_prev, RemoteKey.MEDIA_PREVIOUS}, {R.id.m_rewind, RemoteKey.MEDIA_REWIND},
                {R.id.m_stop, RemoteKey.MEDIA_STOP},
                {R.id.m_ff, RemoteKey.MEDIA_FAST_FORWARD}, {R.id.m_next, RemoteKey.MEDIA_NEXT},
                {R.id.m_vol_up, RemoteKey.VOLUME_UP},
                {R.id.m_vol_down, RemoteKey.VOLUME_DOWN},
                {R.id.m_ch_up, RemoteKey.CHANNEL_UP}, {R.id.m_ch_down, RemoteKey.CHANNEL_DOWN},
                {R.id.btn_hw_power, RemoteKey.POWER}, {R.id.btn_hw_settings, RemoteKey.SETTINGS},
                {R.id.btn_hw_info, RemoteKey.INFO}, {R.id.btn_hw_input, RemoteKey.TV_INPUT},
                {R.id.num_1, RemoteKey.NUM_1}, {R.id.num_2, RemoteKey.NUM_2},
                {R.id.num_3, RemoteKey.NUM_3},
                {R.id.num_4, RemoteKey.NUM_4}, {R.id.num_5, RemoteKey.NUM_5},
                {R.id.num_6, RemoteKey.NUM_6},
                {R.id.num_7, RemoteKey.NUM_7}, {R.id.num_8, RemoteKey.NUM_8},
                {R.id.num_9, RemoteKey.NUM_9},
                {R.id.num_0, RemoteKey.NUM_0}
        };
        for (Object[] key : keys) {
            holdButton(findViewById((Integer) key[0]), (RemoteKey) key[1]);
        }
        findViewById(R.id.m_play).setOnClickListener(v -> {
            tapHaptic(v);
            togglePlayPause();
        });

        findViewById(R.id.send_text).setOnClickListener(v -> {
            String value = textField.getText().toString();
            RemoteTV tv = tv();
            if (!value.isEmpty() && tv != null) {
                tv.commitText(value, 1);
                clearTextField();
            }
        });
        findViewById(R.id.paste_text).setOnClickListener(v -> pasteIntoField());
        findViewById(R.id.enter).setOnClickListener(v -> {
            RemoteTV tv = tv();
            if (tv != null) {
                tv.performEditorAction(imeActionId);
            }
        });

        findViewById(R.id.pair).setOnClickListener(v -> onPairClicked());

        showPanel(mapStartTab(settings.startTab()));
    }

    private static int mapStartTab(int setting) {
        if (setting == 1) {
            return 1;
        }
        if (setting == 2) {
            return 3;
        }
        return 0;
    }

    private View trackpad() {
        return findViewById(R.id.trackpad_view);
    }

    private RemoteTV tv() {
        return service == null ? null : service.remote();
    }

    private void tapHaptic(View view) {
        if (settings.hapticsEnabled()) {
            Haptics.tap(view);
        }
    }

    private void maybeAskNotifications() {
        if (Build.VERSION.SDK_INT < 33) {
            return;
        }
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED) {
            return;
        }
        if (settings.notificationsAsked()) {
            return;
        }
        settings.setNotificationsAsked(true);
        new AlertDialog.Builder(this)
                .setTitle(R.string.notif_rationale_title)
                .setMessage(R.string.notif_rationale_text)
                .setPositiveButton(R.string.notif_allow, (d, w) ->
                        requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},
                                REQUEST_NOTIF))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void showHeader(Device device) {
        if (titleView != null) {
            titleView.setText(device == null ? getString(R.string.connection) : device.name);
        }
        if (protoIcon != null) {
            protoIcon.setImageResource(ProtocolIcon.of(
                    device == null ? null : device.protocol));
            protoIcon.setVisibility(device == null ? View.GONE : View.VISIBLE);
        }
    }

    private void showSwitcher() {
        List<Device> devices = repository.forNetwork(NetworkKey.current(this));
        String currentKey = service != null
                ? service.targetUiKey()
                : (current == null ? null : current.uiKey());
        DeviceSwitcherSheet.show(this, devices, currentKey, new DeviceSwitcherSheet.Listener() {
            @Override
            public void onPick(Device device) {
                connectTo(device);
            }

            @Override
            public void onAll() {
                Intent chooser = new Intent(RemoteActivity.this, MainActivity.class);
                chooser.putExtra("chooser", true);
                startActivity(chooser);
            }

            @Override
            public void onAdd() {
                Intent add = new Intent(RemoteActivity.this, AddTvActivity.class);
                startActivityForResult(add, REQ_ADD_TV);
            }

            @Override
            public void onAddBluetooth() {
                startActivity(new Intent(RemoteActivity.this, AddBtActivity.class));
            }

            @Override
            public void onInfo() {
                ProtocolInfoSheet.show(RemoteActivity.this,
                        current == null ? "" : current.protocol, tv());
            }
        });
    }

    private void connectTo(Device device) {
        if (device == null) {
            return;
        }
        boolean same = current != null && device.uiKey().equals(current.uiKey())
                && (!device.isBluetooth() || java.util.Objects.equals(device.btProfile, current.btProfile));
        current = device;
        showHeader(device);
        if (device.isBluetooth()) LastDeviceStore.set(this, device.uiKey());
        if (same && service != null && service.remote() != null
                && tv() != null && tv().state() == RemoteTV.State.CONNECTED) {
            return;
        }
        pairVisible = false;
        pairSession = false;
        pairingPanel.setVisibility(View.GONE);
        clearPin();
        if (service != null) {
            service.connect(device);
        }
    }

    private void updateBanner() {
        boolean pairing = lastState == RemoteTV.State.PAIRING_REQUIRED
                || lastState == RemoteTV.State.PAIRING;
        if (pairing || lastState == RemoteTV.State.CONNECTED) {
            statusBanner.setVisibility(View.GONE);
            return;
        }
        statusBanner.setVisibility(View.VISIBLE);
        boolean waitingBle = lastState == RemoteTV.State.CONNECTING && current != null
                && RemoteTV.BLE.equals(current.protocol);
        boolean waitingClassic = lastState == RemoteTV.State.CONNECTING && current != null
                && RemoteTV.BT_ATVV.equals(current.protocol);
        bannerText.setText(waitingClassic ? getString(R.string.bt_atvv_waiting)
                : waitingBle ? getString(R.string.ble_waiting) : lastStateText);
        bannerProgress.setVisibility(lastState == RemoteTV.State.CONNECTING
                || lastState == RemoteTV.State.RECONNECTING ? View.VISIBLE : View.GONE);
        bannerAction1.setVisibility(View.GONE);
        bannerAction2.setVisibility(View.GONE);
        bannerAction1.setOnClickListener(null);
        bannerAction2.setOnClickListener(null);
        int color = R.color.color_text_primary;
        if (lastState == RemoteTV.State.RECONNECTING || waitingBle || waitingClassic) {
            color = R.color.color_warning;
            bannerAction1.setVisibility(View.VISIBLE);
            bannerAction1.setText(R.string.action_switch_tv);
            bannerAction1.setOnClickListener(v -> showSwitcher());
            if (waitingClassic) {
                bannerAction2.setVisibility(View.VISIBLE);
                bannerAction2.setText(R.string.bt_visibility);
                bannerAction2.setOnClickListener(v -> {
                    try {
                        startActivity(new Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
                                .putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 300));
                    } catch (ActivityNotFoundException | SecurityException e) {
                        Toast.makeText(this, R.string.bt_err_unavailable, Toast.LENGTH_LONG).show();
                    }
                });
            }
        } else if (lastState == RemoteTV.State.CONNECTION_LOST
                || lastState == RemoteTV.State.FAILED) {
            color = R.color.color_danger;
            bannerAction1.setVisibility(View.VISIBLE);
            bannerAction1.setText(R.string.action_retry);
            bannerAction1.setOnClickListener(v -> retryConnection());
            bannerAction2.setVisibility(View.VISIBLE);
            bannerAction2.setText(R.string.action_switch_tv);
            bannerAction2.setOnClickListener(v -> showSwitcher());
        } else if (lastState == RemoteTV.State.DISCONNECTED) {
            color = R.color.color_text_secondary;
            bannerAction1.setVisibility(View.VISIBLE);
            bannerAction1.setText(R.string.connect);
            bannerAction1.setOnClickListener(v -> {
                if (current != null) {
                    connectTo(current);
                } else {
                    showSwitcher();
                }
            });
        }
        bannerText.setTextColor(getColor(color));
    }

    private void retryConnection() {
        if (service != null && current != null) {
            service.connect(current);
        } else {
            showSwitcher();
        }
    }

    private void updateCapabilities(RemoteTV tv) {
        boolean voice = tv != null && (tv.supportsVoice() || tv.supportsVoiceSearch());
        voiceButton.setVisibility(voice ? View.VISIBLE : View.GONE);
        boolean textAllowed = tv == null || tv.supportsText() || imeSession;
        modeKeyboard.setVisibility(textAllowed ? View.VISIBLE : View.GONE);
        if (currentTab == 2 && modeKeyboard.getVisibility() != View.VISIBLE) {
            showPanel(0);
        }
        wireTrackpad(tv);
        updateMouseToggle(tv);
    }

    private void wireTrackpad(RemoteTV tv) {
        if (tv == null) {
            return;
        }
        TrackpadView pad = (TrackpadView) trackpad();
        if (mouseMode && tv.supportsMouse()) {
            final float scale = settings.mouseSensitivity();
            pad.setMouseSender(new TrackpadView.MouseSender() {
                @Override
                public void onMove(float dx, float dy) {
                    if (gyroMode) {
                        return;
                    }
                    RemoteTV t = tv();
                    if (t != null) {
                        t.mouseMove(dx * scale, dy * scale);
                    }
                }

                @Override
                public void onClick() {
                    RemoteTV t = tv();
                    if (t != null) {
                        t.mouseClick();
                    }
                }

                @Override
                public void onWheel(int steps) {
                    RemoteTV t = tv();
                    if (t != null) {
                        t.mouseWheel(steps);
                    }
                }
            });
        } else if (tv.supportsTouchpad()) {
            pad.setSender((action, pointerIds, touches) -> {
                RemoteTV t = tv();
                if (t != null) {
                    t.motion(action, pointerIds, touches);
                }
            });
        } else {
            pad.setKeySender(keyCode -> {
                RemoteTV t = tv();
                if (t == null) {
                    return;
                }
                RemoteKey key = RemoteKey.fromAndroidCode(keyCode);
                if (key != null) {
                    t.pressKey(key);
                    t.releaseKey(key);
                } else {
                    t.sendKeyEvent(RemoteTV.ACTION_DOWN, keyCode);
                    t.sendKeyEvent(RemoteTV.ACTION_UP, keyCode);
                }
            });
        }
        updateMouseToggle(tv);
    }

    private void updateMouseToggle(RemoteTV tv) {
        if (mouseToggle == null) {
            return;
        }
        boolean show = tv != null && tv.supportsMouse() && currentTab == 1;
        if (trackpadModes != null) {
            trackpadModes.setVisibility(show ? View.VISIBLE : View.GONE);
        }
        mouseToggle.setVisibility(show ? View.VISIBLE : View.GONE);
        if (gyroToggle != null) {
            boolean showGyro = show && mouseMode && gyroMouse != null && gyroMouse.available();
            gyroToggle.setVisibility(showGyro ? View.VISIBLE : View.GONE);
        }
        mouseToggle.setSelected(mouseMode);
        if (gyroToggle != null) {
            gyroToggle.setSelected(gyroMode);
        }
    }

    private void toggleMouseMode() {
        mouseMode = !mouseMode;
        if (!mouseMode && gyroMode) {
            setGyro(false);
        }
        RemoteTV tv = tv();
        if (tv != null) {
            wireTrackpad(tv);
        }
    }

    private void toggleGyroMode() {
        if (!mouseMode) {
            return;
        }
        setGyro(!gyroMode);
        RemoteTV tv = tv();
        if (tv != null) {
            wireTrackpad(tv);
        }
    }

    private void setGyro(boolean on) {
        gyroMode = on;
        if (gyroMouse == null) {
            return;
        }
        if (on && resumed) {
            gyroMouse.enable();
        } else {
            gyroMouse.disable();
        }
        updateMouseToggle(tv());
    }

    private void showPanel(int index) {
        if (index == 2 && modeKeyboard.getVisibility() != View.VISIBLE) {
            index = 0;
        }
        currentTab = index;
        panelDpad.setVisibility(index == 0 ? View.VISIBLE : View.GONE);
        panelTrackpad.setVisibility(index == 1 ? View.VISIBLE : View.GONE);
        panelKeyboard.setVisibility(index == 2 ? View.VISIBLE : View.GONE);
        panelMedia.setVisibility(index == 3 ? View.VISIBLE : View.GONE);
        updateMouseToggle(tv());
        Button[] tabs = {modeDpad, modeTrackpad, modeKeyboard, modeMedia};
        for (int i = 0; i < tabs.length; i++) {
            tabs[i].setSelected(i == index);
            tabs[i].setTextColor(getColor(i == index
                    ? R.color.color_accent : R.color.color_text_primary));
        }
    }

    private void configurePairOverlay() {
        String protocol = current == null ? null : current.protocol;
        pairProtocol.setText(current == null ? "" : ProtocolNames.label(protocol));
        pairHintText.setText(R.string.pairing_hint);
        int formatRes = pinFormatRes(protocol);
        if (formatRes != 0) {
            pairFormat.setText(formatRes);
            pairFormat.setVisibility(View.VISIBLE);
        } else {
            pairFormat.setVisibility(View.GONE);
        }
        boolean tls = RemoteTV.ADB.equals(protocol) && current != null
                && current.port != io.github.dimzon.atvremote.core.RemoteTvAdb.DEFAULT_PORT;
        if (tls) {
            pairHintText.setText(R.string.adb_tls_pair_hint);
            pairFormat.setText(R.string.pin_hint_adb_tls);
            pairFormat.setVisibility(View.VISIBLE);
            pairingPortField.setVisibility(View.VISIBLE);
            io.github.dimzon.atvremote.ui.AdbPairingExtras.fillPairingPortIfEmpty(
                    pairingPortField, current.host);
        } else {
            pairingPortField.setVisibility(View.GONE);
        }
        configurePinInput(protocol);
        pairStatus.setVisibility(View.GONE);
        pinField.setText("");
    }

    private static int pinFormatRes(String protocol) {
        if (RemoteTV.V2.equals(protocol)) {
            return R.string.pin_hint_v2;
        }
        if (RemoteTV.UGOOS.equals(protocol)) {
            return R.string.pin_hint_ugoos;
        }
        if (RemoteTV.LEGACY.equals(protocol)) {
            return R.string.pin_hint_v1;
        }
        if (RemoteTV.ADB.equals(protocol)) {
            return R.string.pair_wait_adb;
        }
        return 0;
    }

    private void configurePinInput(String protocol) {
        if (RemoteTV.ADB.equals(protocol)) {
            boolean tls = current != null
                    && current.port != io.github.dimzon.atvremote.core.RemoteTvAdb.DEFAULT_PORT;
            io.github.dimzon.atvremote.ui.AdbPairingExtras.configurePinField(pinField, tls);
            return;
        }
        if (RemoteTV.V2.equals(protocol)) {
            // Код v2 — 6 hex-символов: буквы A–F легитимны, числовая клавиатура их не даст ввести.
            pinField.setInputType(InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
            pinField.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6)});
        } else if (RemoteTV.UGOOS.equals(protocol)) {
            pinField.setInputType(InputType.TYPE_CLASS_NUMBER);
            pinField.setFilters(new InputFilter[]{new InputFilter.LengthFilter(5)});
        } else {
            pinField.setInputType(InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
            pinField.setFilters(new InputFilter[]{new InputFilter.LengthFilter(4)});
        }
    }

    private void onPairClicked() {
        if (service == null) {
            return;
        }
        if (service.isPairingActive()) {
            String pin = pinField.getText().toString().trim();
            if (pin.isEmpty()) {
                return;
            }
            if (current != null && RemoteTV.ADB.equals(current.protocol)) {
                io.github.dimzon.atvremote.ui.AdbPairingExtras.fillPairingPortIfEmpty(
                        pairingPortField, current.host);
                service.setPairingPort(io.github.dimzon.atvremote.ui.AdbPairingExtras
                        .readPort(pairingPortField));
            }
            service.submitPin(pin);
            pairStatus.setVisibility(View.VISIBLE);
            pairStatus.setTextColor(getColor(R.color.color_text_secondary));
            pairStatus.setText(R.string.state_pairing);
        } else {
            service.pair("");
        }
    }

    private void clearPin() {
        pinField.setText("");
        InputMethodManager imm =
                (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(pinField.getWindowToken(), 0);
        }
    }

    private void clearTextField() {
        applying = true;
        textField.setText("");
        applying = false;
    }

    private void pasteIntoField() {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (clipboard == null || !clipboard.hasPrimaryClip()) {
            return;
        }
        ClipData clip = clipboard.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) {
            return;
        }
        CharSequence text = clip.getItemAt(0).coerceToText(this);
        if (text != null && text.length() > 0) {
            textField.append(text.toString());
        }
    }

    private void handleBack() {
        if (pairVisible && service != null) {
            service.cancelPairing();
        }
        openDevices();
    }

    private void openDevices() {
        if (isTaskRoot()) {
            startActivity(new Intent(this, MainActivity.class));
        }
        finish();
    }

    @Override
    public void onBackPressed() {
        handleBack();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        String host = intent.getStringExtra("host");
        if (host == null) {
            return;
        }
        int port = intent.getIntExtra("port", 6466);
        String name = intent.getStringExtra("name");
        Device device = new Device(name == null ? host : name, host, port);
        String protocol = intent.getStringExtra("protocol");
        if (protocol != null) {
            device.protocol = protocol;
        }
        String fingerprint = intent.getStringExtra("fingerprint");
        if (fingerprint != null) {
            device.fingerprint = fingerprint;
        }
        String profile = intent.getStringExtra("btProfile");
        if (profile != null && !profile.isEmpty()) device.btProfile = profile;
        connectTo(device);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_ADD_TV && resultCode == RESULT_OK && data != null) {
            Device device = new Device(data.getStringExtra("name"),
                    data.getStringExtra("host"), data.getIntExtra("port", 6466));
            device.protocol = data.getStringExtra("protocol");
            device.fingerprint = data.getStringExtra("fingerprint");
            if (device.name == null || device.name.isEmpty()) {
                device.name = device.host;
            }
            current = device;
            showHeader(device);
            pairVisible = false;
            pairSession = false;
            pairingPanel.setVisibility(View.GONE);
            clearPin();
            updateCapabilities(tv());
            updateBanner();
            return;
        }
        if (requestCode == REQUEST_VOICE_RECOGNIZE && resultCode == RESULT_OK && data != null) {
            ArrayList<String> results =
                    data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (results == null || results.isEmpty()) {
                return;
            }
            String text = results.get(0);
            if (text != null && !text.trim().isEmpty()) {
                deliverVoiceQuery(text.trim());
            }
        }
    }

    private void toggleVoice() {
        RemoteTV tv = tv();
        if (tv == null) {
            return;
        }
        if (!tv.supportsVoice() && tv.supportsVoiceSearch()) {
            startPhoneVoiceSearch();
            return;
        }
        if (tv.isVoiceActive()) {
            tv.stopVoiceSearch();
        } else if (tv.state() == RemoteTV.State.CONNECTED) {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                    == PackageManager.PERMISSION_GRANTED) {
                tv.startVoiceSearch();
            } else {
                voicePermissionFromHold = false;
                requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQUEST_MIC);
            }
        }
    }

    private void startVoiceHold() {
        RemoteTV tv = tv();
        if (tv == null || tv.state() != RemoteTV.State.CONNECTED || tv.isVoiceActive()) {
            return;
        }
        if (!tv.supportsVoice() && tv.supportsVoiceSearch()) {
            startPhoneVoiceSearch();
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED) {
            tv.startVoiceSearch();
        } else {
            voicePermissionFromHold = true;
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQUEST_MIC);
        }
    }

    private void stopVoiceHold() {
        RemoteTV tv = tv();
        // ACTION_UP может прийти раньше обработки startVoiceSearch() на потоке пульта.
        if (tv != null && tv.supportsVoice()) {
            tv.stopVoiceSearch();
        }
    }

    private static String voiceLanguageTag() {
        Locale def = Locale.getDefault();
        String country = def.getCountry();
        String language = def.getLanguage();
        boolean eastSlavicRegion = "RU".equals(country) || "BY".equals(country)
                || "UA".equals(country);
        boolean eastSlavicLanguage = "ru".equals(language) || "be".equals(language)
                || "uk".equals(language);
        if (eastSlavicRegion && !eastSlavicLanguage) {
            return "ru-RU";
        }
        return country.isEmpty() ? language : language + "-" + country;
    }

    private void startPhoneVoiceSearch() {
        RemoteTV tv = tv();
        if (tv == null || tv.state() != RemoteTV.State.CONNECTED) {
            return;
        }
        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        String languageTag = voiceLanguageTag();
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag);
        intent.putExtra("android.speech.extra.LANGUAGE_PREFERENCE", languageTag);
        intent.putExtra(RecognizerIntent.EXTRA_PROMPT, getString(R.string.voice_speak_prompt));
        try {
            startActivityForResult(intent, REQUEST_VOICE_RECOGNIZE);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.mic_unavailable, Toast.LENGTH_LONG).show();
        }
    }

    private void deliverVoiceQuery(String text) {
        RemoteTV tv = tv();
        if (tv == null || tv.state() != RemoteTV.State.CONNECTED) {
            return;
        }
        tv.launchAssistant();
        voiceButton.postDelayed(() -> {
            RemoteTV currentTv = tv();
            if (currentTv != null && currentTv.state() == RemoteTV.State.CONNECTED) {
                currentTv.commitText(text, 1);
                currentTv.performEditorAction(6);
            }
        }, 700);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        RemoteTV tv = tv();
        if (requestCode == REQUEST_MIC && tv != null
                && tv.state() == RemoteTV.State.CONNECTED) {
            boolean fromHold = voicePermissionFromHold;
            voicePermissionFromHold = false;
            if (grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                if (!fromHold || voiceHolding) {
                    tv.startVoiceSearch();
                }
            } else {
                voiceHolding = false;
                Toast.makeText(this, R.string.mic_denied, Toast.LENGTH_LONG).show();
            }
        }
    }

    private void setVoiceLevel(float level) {
        float scale = 1f + 0.25f * level;
        voiceButton.setScaleX(scale);
        voiceButton.setScaleY(scale);
    }

    private void keyButton(int id, RemoteKey key) {
        holdButton(findViewById(id), key);
    }

    private void holdButton(View button, RemoteKey key) {
        button.setOnTouchListener((v, event) -> {
            RemoteTV tv = tv();
            if (tv == null) {
                return false;
            }
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    tapHaptic(v);
                    tv.pressAndHold(key);
                    v.setPressed(true);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    tv.releaseKey(key);
                    v.setPressed(false);
                    return true;
                default:
                    return true;
            }
        });
    }

    private void togglePlayPause() {
        RemoteTV tv = tv();
        if (tv != null) {
            mediaPlaying = !mediaPlaying;
            RemoteKey key = mediaPlaying ? RemoteKey.MEDIA_PLAY : RemoteKey.MEDIA_PAUSE;
            tv.pressKey(key);
            tv.releaseKey(key);
        }
    }

    private void flashVolumeHint() {
        if (volumeHintShown || volumeHint == null) {
            return;
        }
        volumeHintShown = true;
        volumeHint.removeCallbacks(hideVolumeHint);
        volumeHint.setVisibility(View.VISIBLE);
        volumeHint.postDelayed(hideVolumeHint, 900);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        RemoteTV tv = tv();
        if (isVolumeKey(keyCode) && tv != null
                && tv.state() == RemoteTV.State.CONNECTED
                && settings.volumeKeysControlTv()) {
            if (event.getRepeatCount() == 0) {
                RemoteKey key = RemoteKey.fromAndroidCode(keyCode);
                if (key != null) {
                    tv.pressAndHold(key);
                    flashVolumeHint();
                }
            }
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        RemoteTV tv = tv();
        if (isVolumeKey(keyCode) && tv != null && settings.volumeKeysControlTv()) {
            RemoteKey key = RemoteKey.fromAndroidCode(keyCode);
            if (key != null) {
                tv.releaseKey(key);
            }
            return true;
        }
        return super.onKeyUp(keyCode, event);
    }

    private static boolean isVolumeKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_VOLUME_UP
                || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN;
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        io.github.dimzon.atvremote.ui.FontMode.applyToDecor(this);
        if (gyroMode && gyroMouse != null) {
            gyroMouse.enable();
        }
        if (current != null && !current.uiKey().equals(LastDeviceStore.get(this))) {
            LastDeviceStore.set(this, current.uiKey());
        }
        if (service != null) {
            service.setActive(true);
        }
    }

    @Override
    protected void onPause() {
        resumed = false;
        if (gyroMouse != null) {
            gyroMouse.disable();
        }
        if (service != null) {
            service.setActive(false);
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (gyroMouse != null) {
            gyroMouse.disable();
        }
        if (service != null) {
            service.unregister(serviceCallback);
        }
        unbindService(connection);
        super.onDestroy();
    }
}
