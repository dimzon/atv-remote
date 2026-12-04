/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package dev.atvremote;

import android.Manifest;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.IBinder;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;
import dev.atvremote.core.ImeInfo;
import dev.atvremote.core.RemoteTV;

public final class RemoteActivity extends Activity {
    private static final int REQUEST_MIC = 1;

    private ConnectionService service;
    private Device current;
    private DeviceRepository repository;
    private TextView statusView;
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
    /** ТВ сам просит ввод (SHOWIME): текст поля зеркалится на ТВ живьём. */
    private boolean imeSession;
    /** Оригинал чередует MEDIA_PLAY / MEDIA_PAUSE. */
    private boolean mediaPlaying;
    /** Действие редактора, которое ТВ просит выполнить кнопкой Enter. */
    private int imeActionId = 6; // IME_ACTION_DONE
    /** Защита от эха: программные изменения поля не улетают на ТВ. */
    private boolean applying;

    /** Все колбэки сервиса приходят на главном потоке. */
    private final ConnectionService.Callback serviceCallback = new ConnectionService.Callback() {
        @Override
        public void onState(RemoteTV.State state, String text) {
            statusView.setText(text);
            pairingPanel.setVisibility(state == RemoteTV.State.PAIRING_REQUIRED
                    || state == RemoteTV.State.PAIRING ? View.VISIBLE : View.GONE);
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
            showPanel(0);
        }
    };

    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            service = ((ConnectionService.LocalBinder) binder).service();
            service.register(serviceCallback);
            // Сервис переживает Activity (поворот экрана): переподключаемся только к другому ТВ.
            if (current != null && !current.key().equals(service.currentKey())) {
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
        repository = new DeviceRepository(this);
        String host = getIntent().getStringExtra("host");
        int port = getIntent().getIntExtra("port", 6466);
        String name = getIntent().getStringExtra("name");
        if (host != null) {
            current = new Device(name == null ? host : name, host, port);
        } else if (!repository.forNetwork(NetworkKey.current(RemoteActivity.this)).isEmpty()) {
            current = repository.forNetwork(NetworkKey.current(RemoteActivity.this)).get(0);
        }

        statusView = findViewById(R.id.status);
        imeCaption = findViewById(R.id.ime_caption);
        panelDpad = findViewById(R.id.dpad);
        panelMedia = findViewById(R.id.panel_media);
        panelTrackpad = findViewById(R.id.panel_trackpad);
        panelKeyboard = findViewById(R.id.panel_keyboard);
        pairingPanel = findViewById(R.id.panel_pairing);
        pinField = findViewById(R.id.pin);
        voiceButton = findViewById(R.id.btn_voice);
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
        trackpad().setSender((action, pointerIds, touches) -> {
            RemoteTV tv = tv();
            if (tv != null) {
                tv.motion(action, pointerIds, touches);
            }
        });

        Spinner spinner = findViewById(R.id.devices);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, deviceNames());
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        // Выбираем текущий ТВ до подписки onItemSelected, иначе его первый вызов переключил бы нас на первый в списке.
        if (current != null) {
            java.util.List<Device> devices = repository.forNetwork(NetworkKey.current(RemoteActivity.this));
            for (int i = 0; i < devices.size(); i++) {
                if (devices.get(i).key().equals(current.key())) {
                    spinner.setSelection(i, false);
                    break;
                }
            }
        }
        spinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id) {
                Device device = repository.forNetwork(NetworkKey.current(RemoteActivity.this)).get(position);
                if (current != null && device.key().equals(current.key())) {
                    return;
                }
                current = device;
                if (service != null) {
                    service.connect(current);
                }
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> parent) {
            }
        });

        bindService(new Intent(this, ConnectionService.class), connection, Context.BIND_AUTO_CREATE);

        findViewById(R.id.back_to_list).setOnClickListener(v -> finish());
        keyButton(R.id.btn_home, KeyEvent.KEYCODE_HOME);
        keyButton(R.id.btn_back, KeyEvent.KEYCODE_BACK);
        // Как в оригинале: кнопка чередует MEDIA_PLAY (126) и MEDIA_PAUSE (127).
        findViewById(R.id.btn_play).setOnClickListener(v -> togglePlayPause());
        // D-pad как в оригинале: четыре сектора круга и круглая кнопка OK.
        ((DpadView) findViewById(R.id.dpad)).setListener((action, keyCode) -> {
            RemoteTV tv = tv();
            if (tv != null) {
                tv.sendKeyEvent(action, keyCode);
            }
        });
        voiceButton.setOnClickListener(v -> toggleVoice());

        findViewById(R.id.mode_dpad).setOnClickListener(v -> showPanel(0));
        findViewById(R.id.mode_trackpad).setOnClickListener(v -> showPanel(1));
        findViewById(R.id.mode_keyboard).setOnClickListener(v -> showPanel(2));
        findViewById(R.id.mode_media).setOnClickListener(v -> showPanel(3));
        showPanel(0);

        // Медиакнопки: коды из белого списка Google (сервер KEYEVENT не фильтрует, кроме 177).
        int[][] keys = {
                {R.id.m_prev, 88}, {R.id.m_rewind, 89}, {R.id.m_stop, 86},
                {R.id.m_ff, 90}, {R.id.m_next, 87},
                {R.id.m_mute, 91}, {R.id.m_ch_up, 166}, {R.id.m_ch_down, 167}
        };
        for (int[] key : keys) {
            View button = findViewById(key[0]);
            button.setOnClickListener(v -> sendKey(key[1]));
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
                service.pair(pin); // стартуем сессию; код можно ввести чуть позже
            }
        });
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
     * Кнопка микрофона, как в оригинале: нажатие начинает голосовой поиск, повторное —
     * останавливает. Разрешение на микрофон запрашивается при первом использовании.
     */
    private void toggleVoice() {
        RemoteTV tv = tv();
        if (tv == null) {
            return;
        }
        if (tv.isVoiceActive()) {
            tv.stopVoiceSearch();
        } else if (tv.state() == RemoteTV.State.CONNECTED) {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                tv.startVoiceSearch();
            } else {
                requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQUEST_MIC);
            }
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        RemoteTV tv = tv();
        if (requestCode == REQUEST_MIC && tv != null && tv.state() == RemoteTV.State.CONNECTED) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                tv.startVoiceSearch();
            } else {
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

    private void keyButton(int id, int keyCode) {
        View button = findViewById(id);
        button.setOnClickListener(v -> {
            RemoteTV tv = tv();
            if (tv != null) {
                tv.pressKey(keyCode);
            }
        });
    }

    private void showPanel(int index) {
        panelDpad.setVisibility(index == 0 ? View.VISIBLE : View.GONE);
        panelTrackpad.setVisibility(index == 1 ? View.VISIBLE : View.GONE);
        panelKeyboard.setVisibility(index == 2 ? View.VISIBLE : View.GONE);
        panelMedia.setVisibility(index == 3 ? View.VISIBLE : View.GONE);
    }

    private void sendKey(int keyCode) {
        RemoteTV tv = tv();
        if (tv != null) {
            tv.pressKey(keyCode);
        }
    }

    /** Оригинал чередует MEDIA_PLAY (126) и MEDIA_PAUSE (127). */
    private void togglePlayPause() {
        RemoteTV tv = tv();
        if (tv != null) {
            mediaPlaying = !mediaPlaying;
            tv.pressKey(mediaPlaying ? 126 : 127);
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
            tv.sendKeyEvent(RemoteTV.ACTION_DOWN, keyCode);
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        RemoteTV tv = tv();
        if (isVolumeKey(keyCode) && tv != null && tv.state() == RemoteTV.State.CONNECTED) {
            tv.sendKeyEvent(RemoteTV.ACTION_UP, keyCode);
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
        // Экран пульта активен: ТВ включает свой IME для ввода с телефона и начинает
        // проверять связь пингами каждые ~5 с (заодно это наш индикатор «ТВ жив»).
        if (service != null) {
            service.setActive(true);
        }
    }

    @Override
    protected void onPause() {
        resumed = false;
        if (service != null) {
            service.setActive(false);
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (service != null) {
            service.unregister(serviceCallback);
        }
        unbindService(connection);
        super.onDestroy();
    }
}
