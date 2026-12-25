/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import io.github.dimzon.atvremote.core.IdentityStore;
import io.github.dimzon.atvremote.core.ProtocolLog;
import io.github.dimzon.atvremote.core.RemoteTV;
import io.github.dimzon.atvremote.core.TvqaClient;

/**
 * Диалог «Добавить ТВ» — весь флоу в одном окне: адрес → проверка → сопряжение.
 *
 * <p>Порт можно не указывать: проверяются стандартные порты Google (6466; сопряжение 6467)
 * и Ugoos (54555). Диалог закрывается только по успешному сопряжению или явной отмене;
 * при ошибке поля снова доступны — попыток можно делать сколько угодно. В список устройство
 * попадает только после успеха (это делает сервис в rememberDevice при CONNECTED).
 */
final class AddDeviceFlow {
    interface Host {
        ConnectionService service();

        DeviceRepository repository();

        IdentityStore identity();

        String networkHash();

        ProtocolLog log();

        /** Список ТВ нужно обновить (успех или отмена). */
        void onFinished();
    }

    private final Activity activity;
    private final Host host;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();

    private AlertDialog dialog;
    private EditText nameField;
    private EditText hostField;
    private EditText portField;
    private EditText pinField;
    private TextView status;
    private Button action;

    private ConnectionService service;
    private Device candidate;
    /** Мы запустили соединение в сервисе (и должны его отменить при отмене). */
    private boolean connecting;
    /** Идёт сессия сопряжения (PAIRING) — код можно отправлять. */
    private boolean session;
    /** Авто-старт сессии сопряжения делаем один раз на попытку. */
    private boolean pairStarted;

    private final ConnectionService.Callback callback = new ConnectionService.Callback() {
        @Override
        public void onState(RemoteTV.State state, String text) {
            if (!connecting) {
                return; // реплей прошлого состояния сервиса — не наша попытка
            }
            switch (state) {
                case CONNECTING:
                    setStatus(activity.getString(R.string.state_connecting));
                    break;
                case PAIRING_REQUIRED:
                    showPairing();
                    if (!pairStarted) {
                        pairStarted = true;
                        if (service != null && !service.isPairingActive()) {
                            service.pair(""); // ТВ покажет код
                        }
                    }
                    break;
                case PAIRING:
                    showPairing();
                    if (!session) {
                        session = true;
                        pinField.setText("");
                    }
                    break;
                case CONNECTED:
                    finish();
                    break;
                case RECONNECTING:
                case CONNECTION_LOST:
                case FAILED:
                    fail(text);
                    break;
                default:
                    break;
            }
        }

        @Override
        public void onVoiceStarted() {
        }

        @Override
        public void onVoiceStopped() {
        }

        @Override
        public void onVoiceFailed(String reason) {
        }

        @Override
        public void onVoiceLevel(float level) {
        }

        @Override
        public void onShowIme(io.github.dimzon.atvremote.core.ImeInfo info) {
        }

        @Override
        public void onHideIme() {
        }
    };

    AddDeviceFlow(Activity activity, Host host) {
        this.activity = activity;
        this.host = host;
    }

    void show() {
        View view = activity.getLayoutInflater().inflate(R.layout.dialog_add_device, null);
        nameField = view.findViewById(R.id.add_name);
        hostField = view.findViewById(R.id.add_host);
        portField = view.findViewById(R.id.add_port);
        pinField = view.findViewById(R.id.add_pin);
        status = view.findViewById(R.id.add_status);

        dialog = new AlertDialog.Builder(activity)
                .setTitle(R.string.add_tv)
                .setView(view)
                .setPositiveButton(R.string.connect, null)
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        dialog.show();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        action = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        action.setOnClickListener(v -> onAction());
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v -> cancel());
        pinField.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                submit();
                return true;
            }
            return false;
        });
        service = host.service();
    }

    private void onAction() {
        if (pinField.getVisibility() == View.VISIBLE) {
            submit();
        } else {
            connect();
        }
    }

    /** Проверка адреса: пустой порт — стандартные порты Google и Ugoos. */
    private void connect() {
        if (service == null) {
            Toast.makeText(activity, R.string.not_connected, Toast.LENGTH_SHORT).show();
            return;
        }
        String hostText = hostField.getText().toString().trim();
        if (hostText.isEmpty()) {
            setStatus(activity.getString(R.string.enter_ip));
            return;
        }
        int port = 0;
        String portText = portField.getText().toString().trim();
        if (!portText.isEmpty()) {
            try {
                port = Integer.parseInt(portText);
            } catch (NumberFormatException e) {
                setStatus(activity.getString(R.string.bad_port));
                return;
            }
        }
        // «host:port» в поле адреса (порт отдельно не задан): режем числовой суффикс.
        if (port == 0) {
            int colon = hostText.indexOf(':');
            if (colon > 0 && colon == hostText.lastIndexOf(':') && colon < hostText.length() - 1) {
                try {
                    port = Integer.parseInt(hostText.substring(colon + 1));
                    hostText = hostText.substring(0, colon);
                } catch (NumberFormatException ignored) {
                    // не порт — IPv6-литерал целиком в поле адреса, оставляем как есть
                }
            }
        }
        final String h = hostText;
        final int p = port;
        final String name = nameField.getText().toString().trim();
        setAddressEnabled(false);
        action.setEnabled(false);
        setStatus(activity.getString(R.string.checking_tv));
        worker.execute(() -> {
            List<TvProber.Result> results = TvProber.probeAll(h, p == 0 ? 6466 : p,
                    host.identity(), name, host.log());
            if (p == 0) {
                boolean hasTvqa = false;
                for (TvProber.Result r : results) {
                    if (RemoteTV.TVQA.equals(r.protocol)) {
                        hasTvqa = true;
                        break;
                    }
                }
                if (!hasTvqa) {
                    // port<=0: пробует оба порта — 15000 (3.7/легаси) и 7878 (HTTP API 3.10).
                    TvProber.Result tvqa = TvProber.probeTvqa(h, 0, name, host.log());
                    if (tvqa != null) {
                        results.add(tvqa);
                    }
                }
            }
            ui.post(() -> onProbed(h, p, name, results));
        });
    }

    private void onProbed(String h, int explicitPort, String name, List<TvProber.Result> results) {
        if (results.isEmpty()) {
            failProbe(R.string.tv_not_found);
            return;
        }
        TvProber.Result chosen = null;
        if (explicitPort != 0) {
            for (TvProber.Result result : results) {
                if (result.port == explicitPort) {
                    chosen = result; // порт указан явно — берём именно его
                    break;
                }
            }
        }
        if (explicitPort != 0 && chosen == null) {
            failProbe(R.string.tv_not_found); // явный порт не ответил — чужой протокол не подставляем
            return;
        }
        if (chosen == null) {
            for (TvProber.Result result : results) {
                if ("ugoos".equals(result.protocol)) {
                    chosen = result; // авто: родной протокол бокса в приоритете
                    break;
                }
            }
        }
        if (chosen == null) {
            chosen = results.get(0);
        }
        String display = name;
        if (display.isEmpty()) {
            // Сохраняем уже известное имя (mDNS/прошлое добавление), затем модель, затем адрес.
            Device existing = host.repository().findByAddress(host.networkHash(), h, chosen.port);
            if (existing != null && existing.name != null && !existing.name.isEmpty()) {
                display = existing.name;
            } else if (chosen.name != null && !chosen.name.isEmpty()) {
                display = chosen.name;
            } else {
                display = h;
            }
        }
        Device device = new Device(display, h, chosen.port);
        device.protocol = chosen.protocol;
        device.fingerprint = chosen.fingerprint;
        candidate = device;
        if (chosen.paired) {
            // Уже знаем этот ТВ (сертификат/ключ есть): просто добавляем в список.
            device.networkHash = host.networkHash();
            device.paired = true;
            device.source = "manual";
            device.lastSeen = System.currentTimeMillis();
            host.repository().upsert(device);
            finish();
            return;
        }
        service.register(callback);
        connecting = true;
        service.connect(candidate);
        setStatus(activity.getString(R.string.state_pairing));
    }

    /** Показать поле кода и кнопку «Сопрячь» (один раз на попытку). */
    private void showPairing() {
        if (pinField.getVisibility() == View.VISIBLE) {
            return;
        }
        pinField.setVisibility(View.VISIBLE);
        action.setText(R.string.pair);
        action.setEnabled(true); // connect() кнопку выключил — без этого «Сопрячь» мёртвая
        setStatus(activity.getString(R.string.state_pairing_required));
        pinField.requestFocus();
        pinField.post(() -> {
            InputMethodManager imm =
                    (InputMethodManager) activity.getSystemService(Activity.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.showSoftInput(pinField, 0);
            }
        });
    }

    private void submit() {
        String pin = pinField.getText().toString().trim();
        if (service == null) {
            return;
        }
        if (service.isPairingActive()) {
            service.submitPin(pin);
        } else {
            // Сессия ещё не идёт (например, после ошибки): стартуем новую — ТВ покажет код.
            service.pair("");
        }
        setStatus(activity.getString(R.string.state_pairing));
    }

    private void failProbe(int message) {
        action.setEnabled(true);
        action.setText(R.string.connect);
        pinField.setVisibility(View.GONE);
        setAddressEnabled(true);
        setStatus(activity.getString(message));
    }

    private void fail(String text) {
        if (!connecting) {
            return;
        }
        connecting = false;
        session = false;
        pairStarted = false;
        if (service != null) {
            service.cancelPairing(); // кандидат отменён — прежнее активное устройство восстановится
            service.unregister(callback);
        }
        action.setEnabled(true);
        action.setText(R.string.connect);
        pinField.setVisibility(View.GONE);
        setAddressEnabled(true);
        setStatus(text == null || text.isEmpty()
                ? activity.getString(R.string.tv_not_found) : text);
    }

    private void finish() {
        connecting = false;
        if (service != null) {
            service.unregister(callback);
        }
        worker.shutdownNow();
        if (dialog != null && dialog.isShowing()) {
            dialog.dismiss();
        }
        host.onFinished();
    }

    private void cancel() {
        if (connecting && service != null) {
            service.cancelPairing(); // кандидат отменён — прежнее активное устройство восстановится
        }
        connecting = false;
        if (service != null) {
            service.unregister(callback);
        }
        worker.shutdownNow();
        if (dialog != null && dialog.isShowing()) {
            dialog.dismiss();
        }
        host.onFinished(); // в список ничего не попало
    }

    private void setAddressEnabled(boolean enabled) {
        nameField.setEnabled(enabled);
        hostField.setEnabled(enabled);
        portField.setEnabled(enabled);
    }

    private void setStatus(String text) {
        status.setText(text);
        status.setVisibility(View.VISIBLE);
    }
}
