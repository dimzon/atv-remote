/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.os.Build;
import android.speech.RecognizerIntent;
import android.os.Bundle;
import android.os.IBinder;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import io.github.dimzon.atvremote.core.ImeInfo;
import java.io.File;
import java.util.ArrayList;
import java.util.Locale;
import io.github.dimzon.atvremote.core.RemoteKey;
import io.github.dimzon.atvremote.core.RemoteTV;

public final class RemoteActivity extends Activity {
    private static final int REQUEST_MIC = 1;
    private static final int REQUEST_VOICE_RECOGNIZE = 2;

    private ConnectionService service;
    private Device current;
    private DeviceRepository repository;
    private TextView statusView;
    private TextView titleView;
    private ImageView protoIcon;
    private TextView imeCaption;
    private View panelDpad;
    private View panelMedia;
    private View panelTrackpad;
    private View panelKeyboard;
    private LinearLayout pairingPanel;
    private EditText pinField;
    private ImageButton voiceButton;
    private EditText textField;
    private boolean resumed;
    /** Экран сопряжения уже показан (чтобы не дёргать клавиатуру на каждом тике состояния). */
    private boolean pairVisible;
    /** Идёт сессия сопряжения (PAIRING) — код с ТВ можно отправлять. */
    private boolean pairSession;
    /** ТВ сам просит ввод (SHOWIME): текст поля зеркалится на ТВ живьём. */
    private boolean imeSession;
    /** Оригинал чередует MEDIA_PLAY / MEDIA_PAUSE. */
    private boolean mediaPlaying;
    /** Действие редактора, которое ТВ просит выполнить кнопкой Enter. */
    private int imeActionId = 6; // IME_ACTION_DONE
    /** Защита от эха: программные изменения поля не улетают на ТВ. */
    private boolean applying;
    /** Палец держит микрофон: касание = push-to-talk, отпускание = стоп. */
    private boolean voiceHolding;
    /** Разрешение на микрофон запрошено именно из push-to-talk. */
    private boolean voicePermissionFromHold;
    /** Активная вкладка пульта: 0 dpad, 1 трекпад, 2 клавиатура, 3 «пульт». */
    private int currentTab;
    /** Вкладка, с которой пользователя выдернул SHOWIME; в неё возвращаем после HIDE_IME. */
    private int tabBeforeIme;
    /** Трекпад в режиме мыши (курсор) вместо жестов — только у supportsMouse()-протоколов. */
    private boolean mouseMode;
    /** Гиро-мышь: курсор двигается наклоном/поворотом телефона. */
    private boolean gyroMode;
    private GyroMouse gyroMouse;
    /** Чипы «МЫШЬ» и «ГИРО» на панели трекпада. */
    private View mouseToggle;
    private View gyroToggle;
    private View trackpadModes;
    /** Обновлятор: защита от повторного нажатия, пока идёт проверка или скачивание. */
    private boolean updateBusy;
    /** Обновлятор: диалог прогресса скачивания; закрывается и в onDestroy. */
    private ProgressDialog updateProgress;
    /** Обновлятор: статусы сессии PackageInstaller (PENDING_USER_ACTION → системный диалог). */
    private BroadcastReceiver updateReceiver;

    /** Все колбэки сервиса приходят на главном потоке. */
    private final ConnectionService.Callback serviceCallback = new ConnectionService.Callback() {
        @Override
        public void onState(RemoteTV.State state, String text) {
            statusView.setText(text);
            RemoteTV tv = tv();
            if (tv != null) {
                // У Cetus/Ugoos/Zank нет голосового канала.
                voiceButton.setVisibility(tv.supportsVoice() || tv.supportsVoiceSearch()
                        ? View.VISIBLE : View.GONE);
                // Трекпад виден всем: где ТВ разбирает жесты сам (supportsTouchpad) — шлём
                // сырые motion, иначе (v2) — трекпад локальный: жест → клавиша.
                wireTrackpad(tv);
            }
            boolean pairing = state == RemoteTV.State.PAIRING_REQUIRED
                    || state == RemoteTV.State.PAIRING;
            pairingPanel.setVisibility(pairing ? View.VISIBLE : View.GONE);
            if (pairing && !pairVisible) {
                showDrawer(false);
                pinField.requestFocus();
                pinField.post(() -> {
                    android.view.inputmethod.InputMethodManager imm =
                            (android.view.inputmethod.InputMethodManager)
                                    getSystemService(INPUT_METHOD_SERVICE);
                    if (imm != null) {
                        imm.showSoftInput(pinField, 0);
                    }
                });
                // Как в оригинале: сессия стартует сама, ТВ сразу показывает код.
                if (service != null && !service.isPairingActive()) {
                    service.pair("");
                }
            }
            if (state == RemoteTV.State.PAIRING && !pairSession) {
                pinField.setText(""); // новый код на ТВ — чистое поле
            }
            pairSession = state == RemoteTV.State.PAIRING;
            pairVisible = pairing;
            if (state == RemoteTV.State.CONNECTED) {
                clearPin(); // код больше не нужен: поле чистим, клавиатуру прячем
            }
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
            // ТВ открыл поле ввода: показываем клавиатуру и зеркалим её текст на ТВ.
            // Запоминаем вкладку, чтобы при закрытии поля вернуть пользователя туда,
            // откуда он был выдёрнут (иначе свайп по трекпаду «сам» переключал страницы).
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
            showPanel(2);
        }

        @Override
        public void onHideIme() {
            imeSession = false;
            imeCaption.setVisibility(View.GONE);
            clearTextField();
            showPanel(tabBeforeIme); // вернуть на вкладку до IME, а не безусловно на D-pad
        }
    };

    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            service = ((ConnectionService.LocalBinder) binder).service();
            service.register(serviceCallback);
            // Сервис переживает Activity (поворот экрана): переподключаемся только к другому ТВ.
            // Цель сервиса — кандидат или активное (target): идущее сопряжение не перезапускаем.
            if (current != null && !current.uiKey().equals(service.targetUiKey())) {
                service.connect(current);
            }
            if (resumed) {
                service.setActive(true); // при первом запуске onResume был ещё без сервиса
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
        Insets.apply(this);
        repository = new DeviceRepository(this);
        String host = getIntent().getStringExtra("host");
        int port = getIntent().getIntExtra("port", 6466);
        String name = getIntent().getStringExtra("name");
        String protocol = getIntent().getStringExtra("protocol");
        if (host != null) {
            current = new Device(name == null ? host : name, host, port);
            if (protocol != null) {
                current.protocol = protocol; // ugoos/v2: протокол приходит из строки списка
            }
            String fingerprint = getIntent().getStringExtra("fingerprint");
            if (fingerprint != null) {
                current.fingerprint = fingerprint;
            }
        } else if (!repository.forNetwork(NetworkKey.current(RemoteActivity.this)).isEmpty()) {
            current = repository.forNetwork(NetworkKey.current(RemoteActivity.this)).get(0);
        }
        titleView = findViewById(R.id.title);
        protoIcon = findViewById(R.id.proto_icon);
        showHeader(current);

        statusView = findViewById(R.id.status);
        imeCaption = findViewById(R.id.ime_caption);
        panelDpad = findViewById(R.id.dpad);
        panelMedia = findViewById(R.id.panel_media);
        panelTrackpad = findViewById(R.id.panel_trackpad);
        panelKeyboard = findViewById(R.id.panel_keyboard);
        pairingPanel = findViewById(R.id.panel_pairing);
        pinField = findViewById(R.id.pin);
        // Клавиатура закрывает кнопки карточки: ОК доступен и как IME-действие.
        pinField.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        pinField.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) {
                findViewById(R.id.pair).performClick();
                return true;
            }
            return false;
        });
        voiceButton = findViewById(R.id.btn_voice);
        trackpadModes = findViewById(R.id.trackpad_modes);
        mouseToggle = findViewById(R.id.mouse_toggle);
        mouseToggle.setOnClickListener(v -> toggleMouseMode());
        gyroToggle = findViewById(R.id.gyro_toggle);
        gyroToggle.setOnClickListener(v -> toggleGyroMode());
        gyroMouse = new GyroMouse(this, (dx, dy) -> {
            RemoteTV t = tv();
            if (t != null) {
                t.mouseMove(dx, dy);
            }
        });
        textField = findViewById(R.id.text);
        // Живой ввод: каждое изменение поля (набор, backspace телефона) уходит на ТВ composing-текстом.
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

        // Гамбургер-меню как в оригинале: Подключение / О программе / Лицензия.
        findViewById(R.id.menu).setOnClickListener(v -> showDrawer(true));
        findViewById(R.id.drawer_scrim).setOnClickListener(v -> showDrawer(false));
        findViewById(R.id.nav_connection).setOnClickListener(v -> {
            showDrawer(false);
            Intent chooser = new Intent(this, MainActivity.class);
            chooser.putExtra("chooser", true);
            startActivity(chooser);
        });
        findViewById(R.id.nav_about).setOnClickListener(v -> {
            showDrawer(false);
            showAbout();
        });
        findViewById(R.id.nav_license).setOnClickListener(v -> {
            showDrawer(false);
            showLicense();
        });
        findViewById(R.id.pairing_cancel).setOnClickListener(v -> {
            if (service != null) {
                service.cancelPairing();
            }
            finish(); // отмена сопряжения: возвращаемся к списку, ничего не переключив
        });

        // Обновлятор: сюда PackageInstaller присылает статус сессии установки.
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
                    Toast.makeText(RemoteActivity.this,
                            getString(R.string.update_failed, message == null ? "?" : message),
                            Toast.LENGTH_SHORT).show();
                }
            }
        };
        IntentFilter updateFilter = new IntentFilter(UpdateChecker.statusAction(this));
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(updateReceiver, updateFilter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(updateReceiver, updateFilter);
        }

        bindService(new Intent(this, ConnectionService.class), connection, Context.BIND_AUTO_CREATE);
        keyButton(R.id.btn_home, RemoteKey.HOME);
        keyButton(R.id.btn_back, RemoteKey.BACK);
        keyButton(R.id.btn_menu, RemoteKey.MENU);
        keyButton(R.id.btn_mute_quick, RemoteKey.MUTE);
        // Как в оригинале: кнопка чередует MEDIA_PLAY (126) и MEDIA_PAUSE (127).
        findViewById(R.id.btn_play).setOnClickListener(v -> togglePlayPause());
        // D-pad как в оригинале: четыре сектора круга и круглая кнопка OK.
        ((DpadView) findViewById(R.id.dpad)).setListener((action, keyCode) -> {
            RemoteTV tv = tv();
            if (tv == null) {
                return;
            }
            // Удержание сектора = pressAndHold с репитом в ядре. DpadView при
            // переезде между секторами уже шлёт UP(старый)+DOWN(новый) — подхватываем как есть.
            RemoteKey key = RemoteKey.fromAndroidCode(keyCode);
            if (key == null) {
                tv.sendKeyEvent(action, keyCode);
            } else if (action == RemoteTV.ACTION_DOWN) {
                tv.pressAndHold(key);
            } else if (action == RemoteTV.ACTION_UP) {
                tv.releaseKey(key);
            }
        });
        voiceButton.setOnClickListener(v -> toggleVoice());
        // Телефон: удержание = push-to-talk, как на физическом пульте. Клик оставлен
        // для DPAD/accessibility (на TV-приставке удержание стиком не различить).
        voiceButton.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    voiceHolding = true;
                    v.setPressed(true);
                    v.setAlpha(0.75f); // видно, что кнопка удерживается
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

        findViewById(R.id.mode_dpad).setOnClickListener(v -> showPanel(0));
        findViewById(R.id.mode_trackpad).setOnClickListener(v -> showPanel(1));
        findViewById(R.id.mode_keyboard).setOnClickListener(v -> showPanel(2));
        findViewById(R.id.mode_media).setOnClickListener(v -> showPanel(3));
        showPanel(0);

        // Медиакнопки и «аппаратные» клавиши: коды из белого списка Google (сервер KEYEVENT
        // не фильтрует, кроме 177). Mute — в круглой кнопке справа от микрофона.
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
        findViewById(R.id.m_play).setOnClickListener(v -> togglePlayPause());

        EditText text = textField;
        findViewById(R.id.send_text).setOnClickListener(v -> {
            String value = text.getText().toString();
            RemoteTV tv = tv();
            if (!value.isEmpty() && tv != null) {
                tv.commitText(value, 1); // завершает composing и ставит текст целиком
                clearTextField();
            }
        });
        findViewById(R.id.enter).setOnClickListener(v -> {
            RemoteTV tv = tv();
            if (tv != null) {
                tv.performEditorAction(imeActionId);
            }
        });

        findViewById(R.id.pair).setOnClickListener(v -> {
            String pin = pinField.getText().toString().trim();
            if (service == null) {
                return;
            }
            if (service.isPairingActive()) {
                service.submitPin(pin); // сессия уже ждёт код с ТВ
            } else {
                // Сессия стартует с пустым кодом: ТВ покажет НОВЫЙ код, его и вводим.
                service.pair("");
            }
        });
    }

    /** Выдвижное меню слева и затемнение под ним. */
    private void showDrawer(boolean show) {
        findViewById(R.id.drawer).setVisibility(show ? View.VISIBLE : View.GONE);
        findViewById(R.id.drawer_scrim).setVisibility(show ? View.VISIBLE : View.GONE);
    }

    /**
     * Шапка пульта: имя текущего ТВ и знак его протокола.
     * Без устройства (current == null) остаётся только заголовок «Подключение».
     */
    private void showHeader(Device device) {
        if (titleView != null) {
            titleView.setText(device == null ? getString(R.string.connection) : device.name);
        }
        if (protoIcon != null) {
            protoIcon.setImageResource(ProtocolIcon.of(device == null ? null : device.protocol));
            protoIcon.setVisibility(device == null ? View.GONE : View.VISIBLE);
        }
    }

    /** Выбор другого ТВ из «Подключения» (singleTask: сюда приходит новый intent). */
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
        showHeader(device);
        if (current != null && current.uiKey().equals(device.uiKey())) {
            return;
        }
        current = device;
        if (service != null) {
            service.connect(current);
        }
    }

    private void showAbout() {
        String version = "";
        try {
            version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) {
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.about)
                .setMessage(getString(R.string.about_text) + "\n\n"
                        + getString(R.string.about_version, version))
                .setNeutralButton(R.string.check_version, (d, w) -> checkForUpdates())
                .setNegativeButton(R.string.update, (d, w) -> checkForUpdates())
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    /**
     * Трекпад = нативные жесты или жесты→клавиши; мышь — отдельный режим (курсор),
     * включается чипом «МЫШЬ» и только у протоколов с supportsMouse().
     */
    private void wireTrackpad(RemoteTV tv) {
        if (tv == null) {
            return;
        }
        if (mouseMode && tv.supportsMouse()) {
            trackpad().setMouseSender(new TrackpadView.MouseSender() {
                @Override
                public void onMove(float dx, float dy) {
                    if (gyroMode) {
                        return; // в режиме гиро курсор ведёт сенсор, палец только кликает
                    }
                    RemoteTV t = tv();
                    if (t != null) {
                        t.mouseMove(dx, dy);
                    }
                }

                @Override
                public void onClick() {
                    RemoteTV t = tv();
                    if (t != null) {
                        t.mouseClick();
                    }
                }
            });
        } else if (tv.supportsTouchpad()) {
            trackpad().setSender((action, pointerIds, touches) -> {
                RemoteTV t = tv();
                if (t != null) {
                    t.motion(action, pointerIds, touches);
                }
            });
        } else {
            trackpad().setKeySender(keyCode -> {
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
        mouseToggle.setAlpha(mouseMode ? 1f : 0.55f);
        if (gyroToggle != null) {
            boolean showGyro = show && mouseMode && gyroMouse != null && gyroMouse.available();
            gyroToggle.setVisibility(showGyro ? View.VISIBLE : View.GONE);
            gyroToggle.setAlpha(gyroMode ? 1f : 0.55f);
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
    }

    private void showLicense() {
        String text;
        try (java.io.InputStream in = getResources().openRawResource(R.raw.license)) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) > 0) {
                out.write(buffer, 0, read);
            }
            text = out.toString("UTF-8");
        } catch (Exception e) {
            text = e.toString();
        }
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(10);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        view.setPadding(pad, pad, pad, pad);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(view);
        new AlertDialog.Builder(this)
                .setTitle(R.string.license)
                .setView(scroll)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    /** Очистить поле ввода, не запуская зеркалирование. */
    private void clearTextField() {
        applying = true;
        textField.setText("");
        applying = false;
    }

    /** После успешного сопряжения: пустое поле кода и убранная клавиатура. */
    private void clearPin() {
        pinField.setText("");
        android.view.inputmethod.InputMethodManager imm =
                (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(pinField.getWindowToken(), 0);
        }
    }

    private TrackpadView trackpad() {
        return findViewById(R.id.panel_trackpad);
    }

    private RemoteTV tv() {
        return service == null ? null : service.remote();
    }

    /**
     * Клик (DPAD/accessibility): переключатель, как раньше. На телефоне касание
     * перехватывает {@link #startVoiceHold()}/{@link #stopVoiceHold()}.
     */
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
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                tv.startVoiceSearch();
            } else {
                voicePermissionFromHold = false;
                requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQUEST_MIC);
            }
        }
    }

    /** Палец на кнопке: начинаем сессию и держим её, пока палец не отпустят. */
    private void startVoiceHold() {
        RemoteTV tv = tv();
        if (tv == null || tv.state() != RemoteTV.State.CONNECTED || tv.isVoiceActive()) {
            return;
        }
        if (!tv.supportsVoice() && tv.supportsVoiceSearch()) {
            startPhoneVoiceSearch();
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            tv.startVoiceSearch();
        } else {
            voicePermissionFromHold = true;
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQUEST_MIC);
        }
    }

    /**
     * Язык распознавания: локаль телефона; но на аппаратах региона RU/BY/UA
     * с английской локалью (частый случай) спрашиваем по-русски, иначе запрос
     * уходит английским вразрез с ожиданиями.
     */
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
        // BCP47-дефис: Google тег с подчёркиванием (ru_RU) не принимает и молча отстаёт на системный.
        return country.isEmpty() ? language : language + "-" + country;
    }

    /**
     * Голосовой поиск без PCM-канала (ADB): распознаёт системный распознаватель
     * на телефоне (UI Google), распознанный текст уходит на ТВ запросом ассистенту.
     */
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
        // UI распознавателя на ряде прошивок смотрит именно preference-экстру.
        intent.putExtra("android.speech.extra.LANGUAGE_PREFERENCE", languageTag);
        intent.putExtra(RecognizerIntent.EXTRA_PROMPT, getString(R.string.voice_speak_prompt));
        try {
            startActivityForResult(intent, REQUEST_VOICE_RECOGNIZE);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.mic_unavailable, Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_VOICE_RECOGNIZE || resultCode != RESULT_OK || data == null) {
            return;
        }
        ArrayList<String> results = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
        if (results == null || results.isEmpty()) {
            return;
        }
        String text = results.get(0);
        if (text != null && !text.trim().isEmpty()) {
            deliverVoiceQuery(text.trim());
        }
    }

    /** Распознанный запрос: открываем ассистента на ТВ и кладём текст в его поле. */
    private void deliverVoiceQuery(String text) {
        RemoteTV tv = tv();
        if (tv == null || tv.state() != RemoteTV.State.CONNECTED) {
            return;
        }
        tv.launchAssistant();
        // Полю ассистента нужно время появиться, иначе текст уйдёт в предыдущее окно.
        voiceButton.postDelayed(() -> {
            RemoteTV current = tv();
            if (current != null && current.state() == RemoteTV.State.CONNECTED) {
                current.commitText(text, 1);
                current.performEditorAction(6);
            }
        }, 700);
    }

    /** Палец отпущен/жест отменён: закрываем микрофон и отдаём фразу на распознавание. */
    private void stopVoiceHold() {
        RemoteTV tv = tv();
        if (tv != null && tv.isVoiceActive()) {
            tv.stopVoiceSearch();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        RemoteTV tv = tv();
        if (requestCode == REQUEST_MIC && tv != null && tv.state() == RemoteTV.State.CONNECTED) {
            boolean fromHold = voicePermissionFromHold;
            voicePermissionFromHold = false;
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                // Если это был push-to-talk и палец уже отпустили — не начинаем зря.
                if (!fromHold || voiceHolding) {
                    tv.startVoiceSearch();
                }
            } else {
                voiceHolding = false;
                Toast.makeText(this, R.string.mic_denied, Toast.LENGTH_LONG).show();
            }
        }
    }

    /** Иконка «дышит» громкостью микрофона, пока ТВ слушает. */
    private void setVoiceLevel(float level) {
        float scale = 1f + 0.25f * level;
        voiceButton.setScaleX(scale);
        voiceButton.setScaleY(scale);
    }

    private String[] deviceNames() {
        java.util.List<Device> devices = repository.forNetwork(NetworkKey.current(RemoteActivity.this));
        String[] names = new String[devices.size()];
        for (int i = 0; i < devices.size(); i++) {
            names[i] = devices.get(i).name;
        }
        return names;
    }

    private void keyButton(int id, RemoteKey key) {
        holdButton(findViewById(id), key);
    }

    /** Кнопка с удержанием как у настоящего пульта: DOWN при касании, автоповтор в ядре
     *  ({@link RemoteTV#pressAndHold}), UP при отпускании. Касание потребляем всегда — клика нет. */
    private void holdButton(View button, RemoteKey key) {
        button.setOnTouchListener((v, event) -> {
            RemoteTV tv = tv();
            if (tv == null) {
                return false;
            }
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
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

    private void showPanel(int index) {
        currentTab = index;
        panelDpad.setVisibility(index == 0 ? View.VISIBLE : View.GONE);
        panelTrackpad.setVisibility(index == 1 ? View.VISIBLE : View.GONE);
        updateMouseToggle(tv());
        panelKeyboard.setVisibility(index == 2 ? View.VISIBLE : View.GONE);
        panelMedia.setVisibility(index == 3 ? View.VISIBLE : View.GONE);
        // Активный таб — светлее (state_selected в glass_outline_chip).
        int[] tabs = {R.id.mode_dpad, R.id.mode_trackpad, R.id.mode_keyboard, R.id.mode_media};
        for (int i = 0; i < tabs.length; i++) {
            findViewById(tabs[i]).setSelected(i == index);
        }
    }

    /** Оригинал чередует MEDIA_PLAY (126) и MEDIA_PAUSE (127). */
    private void togglePlayPause() {
        RemoteTV tv = tv();
        if (tv != null) {
            mediaPlaying = !mediaPlaying;
            RemoteKey key = mediaPlaying ? RemoteKey.MEDIA_PLAY : RemoteKey.MEDIA_PAUSE;
            tv.pressKey(key);
            tv.releaseKey(key);
        }
    }

    /**
     * Фишка оригинала (CoreRemoteActivity.onKeyDown/onKeyUp): аппаратные кнопки громкости
     * телефона управляют ТВ. DOWN и UP пересылаются отдельно, громкость телефона не меняется.
     */
    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        RemoteTV tv = tv();
        if (isVolumeKey(keyCode) && tv != null && tv.state() == RemoteTV.State.CONNECTED) {
            // Телефонный репит не форвардим: ядро само повторяет с темпом протокола
            // (у ADB — по фактической скорости бокса), без очереди и дрейфа после отпускания.
            if (event.getRepeatCount() == 0) {
                RemoteKey key = RemoteKey.fromAndroidCode(keyCode);
                if (key != null) {
                    tv.pressAndHold(key);
                }
            }
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        RemoteTV tv = tv();
        if (isVolumeKey(keyCode) && tv != null && tv.state() == RemoteTV.State.CONNECTED) {
            RemoteKey key = RemoteKey.fromAndroidCode(keyCode);
            if (key != null) {
                tv.releaseKey(key);
            }
            return true;
        }
        return super.onKeyUp(keyCode, event);
    }

    private static boolean isVolumeKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN;
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        if (gyroMode && gyroMouse != null) {
            gyroMouse.enable();
        }
        // Экран пульта активен: ТВ включает свой IME для ввода с телефона и начинает
        // проверять связь пингами каждые ~5 с (заодно это наш индикатор «ТВ жив»).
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
        if (updateReceiver != null) {
            try {
                unregisterReceiver(updateReceiver);
            } catch (IllegalArgumentException ignored) {
                // уже разрегистрирован
            }
        }
        if (updateProgress != null) {
            updateProgress.dismiss();
            updateProgress = null;
        }
        if (service != null) {
            service.unregister(serviceCallback);
        }
        unbindService(connection);
        super.onDestroy();
    }

    private String currentVersion() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * Обновлятор: проверить GitHub Releases, предложить свежую версию, скачать и отдать
     * в PackageInstaller. Обе кнопки «О программе» (проверить/обновить) идут этим путём.
     */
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
            runOnUiThread(() -> {
                updateBusy = false;
                if (isFinishing()) {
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
        @SuppressWarnings("deprecation")
        ProgressDialog progress = new ProgressDialog(this);
        updateProgress = progress;
        progress.setTitle(R.string.update_downloading);
        progress.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        progress.setMax(100);
        progress.setCanceledOnTouchOutside(false);
        progress.show();
        new Thread(() -> {
            File ready = null;
            String failure = null;
            try {
                ready = UpdateChecker.download(this, info, percent -> runOnUiThread(() -> {
                    ProgressDialog p = updateProgress;
                    if (p != null) {
                        p.setProgress(percent);
                    }
                }));
            } catch (Exception e) {
                failure = String.valueOf(e.getMessage());
            }
            final File apk = ready;
            final String problem = failure;
            runOnUiThread(() -> {
                updateBusy = false;
                if (updateProgress != null) {
                    updateProgress.dismiss();
                    updateProgress = null;
                }
                if (isFinishing()) {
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
}
