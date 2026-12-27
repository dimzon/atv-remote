/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.text.InputType;
import android.util.Base64;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import io.github.dimzon.atvremote.core.IdentityStore;
import io.github.dimzon.atvremote.core.ProtocolLog;
import io.github.dimzon.atvremote.core.RemoteTV;
import io.github.dimzon.atvremote.core.TvqaClient;
import io.github.dimzon.atvremote.ui.ProtocolHelpSheet;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Мастер добавления ТВ: адрес → проверка → выбор протокола → сопряжение/подключение. */
public final class AddTvActivity extends Activity {
    private static final String TAG = "AtvRemote";
    private static final int STEP_ADDRESS = 1;
    private static final int STEP_PROBE = 2;
    private static final int STEP_CHOOSE = 3;
    private static final int STEP_PAIR = 4;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ProtocolLog log = message -> {
        Log.i(TAG, message);
        ProtocolLogStore.get().log(message);
    };

    private EditText nameField;
    private EditText hostField;
    private EditText portField;
    private EditText pinField;
    private EditText pairingPortField;
    private TextView stepLabel;
    private TextView statusView;
    private TextView pairSummary;
    private TextView pairHint;
    private TextView pairStatus;
    private View stepAddress;
    private View stepProbe;
    private View stepChoose;
    private View stepPair;
    private LinearLayout candidatesContainer;
    private ProgressBar pairProgress;
    private Button advancedToggle;
    private Button btnCheck;
    private Button btnPairPrimary;
    private Button btnHelp;

    private IdentityStore identity;
    private DeviceRepository repository;
    private String networkHash;
    private ConnectionService service;
    private boolean bound;
    private boolean callbackRegistered;
    private boolean pendingConnect;
    private boolean connecting;
    private boolean pairStarted;
    private boolean session;
    private int step = STEP_ADDRESS;
    private int probeGeneration;
    private String probeHost;
    private int probePort;
    private String probeName;
    private List<TvProber.Result> probeResults = new ArrayList<>();
    private Device candidate;
    private String candidateProtocol;

    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            service = ((ConnectionService.LocalBinder) binder).service();
            bound = true;
            if (pendingConnect) {
                pendingConnect = false;
                startConnection();
            }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            service = null;
        }
    };

    private final ConnectionService.Callback callback = new ConnectionService.Callback() {
        @Override
        public void onState(RemoteTV.State state, String text) {
            if (!connecting) {
                return;
            }
            switch (state) {
                case CONNECTING:
                    pairProgress.setVisibility(View.VISIBLE);
                    break;
                case PAIRING_REQUIRED:
                    showPairField(text);
                    if (!pairStarted) {
                        pairStarted = true;
                        if (service != null && !service.isPairingActive()) {
                            service.pair("");
                        }
                    }
                    break;
                case PAIRING:
                    showPairField(text);
                    if (!session) {
                        session = true;
                        pinField.setText("");
                    }
                    break;
                case CONNECTED:
                    finishWithResult();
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

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_add_tv);
        Insets.apply(this);
        repository = new DeviceRepository(this);
        networkHash = NetworkKey.current(this);
        identity = loadIdentity();

        ((TextView) findViewById(R.id.top_title)).setText(R.string.add_tv);
        findViewById(R.id.top_back).setOnClickListener(v -> handleBack());

        nameField = findViewById(R.id.add_name);
        hostField = findViewById(R.id.add_host);
        portField = findViewById(R.id.add_port);
        pinField = findViewById(R.id.add_pin);
        stepLabel = findViewById(R.id.step_label);
        statusView = findViewById(R.id.add_status);
        pairSummary = findViewById(R.id.pair_summary);
        pairHint = findViewById(R.id.pair_hint);
        pairStatus = findViewById(R.id.pair_status);
        stepAddress = findViewById(R.id.step_address);
        stepProbe = findViewById(R.id.step_probe);
        stepChoose = findViewById(R.id.step_choose);
        stepPair = findViewById(R.id.step_pair);
        pairingPortField = io.github.dimzon.atvremote.ui.AdbPairingExtras.attachPortField(
                (android.widget.LinearLayout) stepPair, pinField, 10);
        pairingPortField.setVisibility(View.GONE);
        candidatesContainer = findViewById(R.id.candidates_container);
        pairProgress = findViewById(R.id.pair_progress);
        advancedToggle = findViewById(R.id.advanced_toggle);
        btnCheck = findViewById(R.id.btn_check);
        btnPairPrimary = findViewById(R.id.btn_pair_primary);
        btnHelp = findViewById(R.id.btn_help);

        advancedToggle.setOnClickListener(v -> portField.setVisibility(
                portField.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
        btnCheck.setOnClickListener(v -> onCheck());
        findViewById(R.id.btn_probe_cancel).setOnClickListener(v -> {
            probeGeneration++;
            showStep(STEP_ADDRESS);
        });
        btnPairPrimary.setOnClickListener(v -> onPairPrimary());
        btnHelp.setOnClickListener(v -> ProtocolHelpSheet.show(this,
                ProtocolNames.label(candidateProtocol)));
        pinField.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                onPairPrimary();
                return true;
            }
            return false;
        });

        showStep(STEP_ADDRESS);
        bindService(new Intent(this, ConnectionService.class), connection,
                Context.BIND_AUTO_CREATE);
    }

    private IdentityStore loadIdentity() {
        try {
            android.content.SharedPreferences prefs =
                    getSharedPreferences("atv-identity", MODE_PRIVATE);
            String saved = prefs.getString("identity", null);
            if (saved != null) {
                return IdentityStore.restore(Base64.decode(saved, Base64.DEFAULT));
            }
            IdentityStore created = IdentityStore.generate(getString(R.string.app_name));
            prefs.edit().putString("identity",
                    Base64.encodeToString(created.serialize(), Base64.DEFAULT)).apply();
            return created;
        } catch (Exception e) {
            log.log("Identity error: " + e);
            try {
                return IdentityStore.generate(getString(R.string.app_name));
            } catch (Exception impossible) {
                throw new IllegalStateException(impossible);
            }
        }
    }

    private void showStep(int value) {
        step = value;
        stepAddress.setVisibility(value == STEP_ADDRESS ? View.VISIBLE : View.GONE);
        stepProbe.setVisibility(value == STEP_PROBE ? View.VISIBLE : View.GONE);
        stepChoose.setVisibility(value == STEP_CHOOSE ? View.VISIBLE : View.GONE);
        stepPair.setVisibility(value == STEP_PAIR ? View.VISIBLE : View.GONE);
        int label;
        if (value == STEP_PROBE) {
            label = R.string.add_tv_step_probe;
        } else if (value == STEP_CHOOSE) {
            label = R.string.add_tv_step_choose;
        } else if (value == STEP_PAIR) {
            label = R.string.add_tv_step_pair;
        } else {
            label = R.string.add_tv_step_address;
        }
        stepLabel.setText(label);
    }

    private void showAddressError(String message) {
        showStep(STEP_ADDRESS);
        statusView.setText(message);
        statusView.setVisibility(View.VISIBLE);
    }

    private void onCheck() {
        if (step != STEP_ADDRESS) {
            return;
        }
        statusView.setVisibility(View.GONE);
        String hostText = hostField.getText().toString().trim();
        if (hostText.isEmpty()) {
            showAddressError(getString(R.string.enter_ip));
            return;
        }
        int port = 0;
        String portText = portField.getText().toString().trim();
        if (!portText.isEmpty()) {
            try {
                port = Integer.parseInt(portText);
            } catch (NumberFormatException e) {
                showAddressError(getString(R.string.bad_port));
                return;
            }
        }
        if (port == 0) {
            int colon = hostText.indexOf(':');
            if (colon > 0 && colon == hostText.lastIndexOf(':')
                    && colon < hostText.length() - 1) {
                try {
                    port = Integer.parseInt(hostText.substring(colon + 1));
                    hostText = hostText.substring(0, colon);
                } catch (NumberFormatException ignored) {
                }
            }
        }
        final String h = hostText;
        final int p = port;
        final String name = nameField.getText().toString().trim();
        probeHost = h;
        probePort = p;
        probeName = name;
        showStep(STEP_PROBE);
        final int gen = ++probeGeneration;
        worker.execute(() -> {
            List<TvProber.Result> results = TvProber.probeAll(h,
                    p == 0 ? 6466 : p, identity, name, log);
            if (p == 0) {
                boolean hasTvqa = false;
                for (TvProber.Result r : results) {
                    if (RemoteTV.TVQA.equals(r.protocol)) {
                        hasTvqa = true;
                        break;
                    }
                }
                if (!hasTvqa) {
                    TvProber.Result tvqa = TvProber.probeTvqa(h, 0, name, log);
                    if (tvqa != null) {
                        results.add(tvqa);
                    }
                }
            } else if (p != io.github.dimzon.atvremote.core.RemoteTvAdb.DEFAULT_PORT) {
                // Явный нестандартный порт (STLS wireless debugging и т.п.) — проверяем ADB и его.
                boolean hasAdb = false;
                for (TvProber.Result r : results) {
                    if (RemoteTV.ADB.equals(r.protocol)) {
                        hasAdb = true;
                        break;
                    }
                }
                if (!hasAdb) {
                    TvProber.Result adb = TvProber.probeAdb(h, p, name, log);
                    if (adb != null) {
                        results.add(adb);
                    }
                }
            }
            ui.post(() -> {
                if (gen != probeGeneration || isFinishing() || isDestroyed()) {
                    return;
                }
                onProbed(h, p, name, results);
            });
        });
    }

    private void onProbed(String host, int explicitPort, String name,
                          List<TvProber.Result> results) {
        List<TvProber.Result> candidates = new ArrayList<>();
        if (explicitPort != 0) {
            for (TvProber.Result r : results) {
                if (r.port == explicitPort || r.port == 0) {
                    candidates.add(r);
                }
            }
        } else {
            candidates.addAll(results);
        }
        if (candidates.isEmpty()) {
            showAddressError(getString(R.string.tv_not_found));
            return;
        }
        // Сначала уже сопряжённые, потом Ugoos, затем остальные.
        candidates.sort((a, b) -> {
            if (a.paired != b.paired) {
                return a.paired ? -1 : 1;
            }
            boolean ua = "ugoos".equals(a.protocol);
            boolean ub = "ugoos".equals(b.protocol);
            if (ua != ub) {
                return ua ? -1 : 1;
            }
            return 0;
        });
        probeResults = candidates;
        if (candidates.size() == 1) {
            showCandidate(buildDevice(host, explicitPort, name, candidates.get(0)));
            return;
        }
        showCandidates(host, explicitPort, name);
    }

    private Device buildDevice(String host, int explicitPort, String typedName,
                               TvProber.Result result) {
        int port = result.port != 0 ? result.port : (explicitPort == 0 ? 6466 : explicitPort);
        String display = typedName;
        if (display == null || display.isEmpty()) {
            Device existing = repository.findByAddress(networkHash, host, port);
            if (existing != null && existing.name != null && !existing.name.isEmpty()) {
                display = existing.name;
            } else if (result.name != null && !result.name.isEmpty()) {
                display = result.name;
            } else {
                display = host;
            }
        }
        Device device = new Device(display, host, port);
        device.protocol = result.protocol;
        device.fingerprint = result.fingerprint;
        device.paired = result.paired;
        device.networkHash = networkHash;
        return device;
    }

    private void showCandidates(String host, int explicitPort, String typedName) {
        showStep(STEP_CHOOSE);
        candidatesContainer.removeAllViews();
        for (TvProber.Result result : probeResults) {
            final TvProber.Result item = result;
            int port = result.port != 0 ? result.port
                    : (explicitPort == 0 ? 6466 : explicitPort);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(12), dp(12), dp(12), dp(12));
            row.setMinimumHeight(dp(64));
            row.setBackgroundResource(R.drawable.glass_outline_capsule);
            row.setClickable(true);
            row.setFocusable(true);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            rowLp.bottomMargin = dp(8);
            row.setLayoutParams(rowLp);

            LinearLayout text = new LinearLayout(this);
            text.setOrientation(LinearLayout.VERTICAL);
            text.setLayoutParams(new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            TextView title = new TextView(this);
            title.setText(ProtocolNames.label(result.protocol) + " · " + host + ":" + port);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            title.setTextColor(getColor(R.color.color_text_primary));
            text.addView(title);
            TextView sub = new TextView(this);
            sub.setText(result.paired ? R.string.tv_already_paired : R.string.pairing_title);
            sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            sub.setTextColor(getColor(R.color.color_text_secondary));
            sub.setPadding(0, dp(2), 0, 0);
            text.addView(sub);
            row.addView(text);

            TextView help = new TextView(this);
            help.setText("?");
            help.setContentDescription(getString(R.string.protocol_help_action));
            help.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
            help.setTextColor(getColor(R.color.color_accent));
            help.setGravity(Gravity.CENTER);
            help.setMinWidth(dp(48));
            help.setMinHeight(dp(48));
            help.setClickable(true);
            help.setFocusable(true);
            help.setOnClickListener(v -> ProtocolHelpSheet.show(this,
                    ProtocolNames.label(item.protocol)));
            row.addView(help);

            row.setOnClickListener(v -> showCandidate(buildDevice(host, explicitPort, typedName, item)));
            candidatesContainer.addView(row);
        }
    }

    private void showCandidate(Device device) {
        candidate = device;
        candidateProtocol = device.protocol;
        showStep(STEP_PAIR);
        pairSummary.setText(device.name + " · " + ProtocolNames.label(device.protocol)
                + "\n" + device.host + ":" + device.port);
        pairHint.setText(device.paired ? R.string.tv_already_paired : pairHintFor(device.protocol));
        pairingPortField.setVisibility(View.GONE);
        pairStatus.setVisibility(View.GONE);
        pinField.setText("");
        pinField.setVisibility(View.GONE);
        pairProgress.setVisibility(View.GONE);
        if (device.paired) {
            btnPairPrimary.setVisibility(View.VISIBLE);
            btnPairPrimary.setText(R.string.connect);
            btnPairPrimary.setEnabled(true);
        } else {
            btnPairPrimary.setVisibility(View.GONE);
            startConnection();
        }
    }

    /** ADB на порту != 5555 (например порт STLS из mDNS) — вероятно wireless debugging по TLS. */
    private boolean looksLikeAdbTls() {
        return RemoteTV.ADB.equals(candidateProtocol)
                && candidate != null
                && candidate.port != io.github.dimzon.atvremote.core.RemoteTvAdb.DEFAULT_PORT;
    }

    private int pairHintFor(String protocol) {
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
            return looksLikeAdbTls() ? R.string.adb_tls_pair_hint : R.string.pair_wait_adb;
        }
        return R.string.state_connecting;
    }

    private void applyPinInput(String protocol) {
        String hint = getString(pairHintFor(protocol));
        if (RemoteTV.ADB.equals(protocol)) {
            io.github.dimzon.atvremote.ui.AdbPairingExtras.configurePinField(
                    pinField, looksLikeAdbTls());
            pinField.setHint(hint);
            return;
        }
        // Визуальная подсказка уже в pair_hint; поле получает подходящий inputType/длину.
        if (RemoteTV.V2.equals(protocol)) {
            // Код v2 — 6 hex-символов: буквы A–F легитимны, числовая клавиатура их не даст ввести.
            pinField.setInputType(InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
            pinField.setFilters(new android.text.InputFilter[]{
                    new android.text.InputFilter.LengthFilter(6)});
        } else if (RemoteTV.UGOOS.equals(protocol)) {
            pinField.setInputType(InputType.TYPE_CLASS_NUMBER);
            pinField.setFilters(new android.text.InputFilter[]{
                    new android.text.InputFilter.LengthFilter(5)});
        } else {
            pinField.setInputType(InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
            pinField.setFilters(new android.text.InputFilter[]{
                    new android.text.InputFilter.LengthFilter(4)});
        }
        pinField.setHint(hint);
    }

    private void showPairField(String text) {
        if (candidateProtocol != null) {
            applyPinInput(candidateProtocol);
        }
        pairProgress.setVisibility(View.VISIBLE);
        if (looksLikeAdbTls()) {
            pairingPortField.setVisibility(View.VISIBLE);
            io.github.dimzon.atvremote.ui.AdbPairingExtras.fillPairingPortIfEmpty(
                    pairingPortField, candidate.host);
            pairHint.setText(R.string.adb_tls_pair_hint);
        } else {
            pairingPortField.setVisibility(View.GONE);
        }
        pinField.setVisibility(View.VISIBLE);
        btnPairPrimary.setVisibility(View.VISIBLE);
        btnPairPrimary.setText(R.string.pair);
        btnPairPrimary.setEnabled(true);
        pairStatus.setVisibility(View.VISIBLE);
        pairStatus.setTextColor(getColor(R.color.color_text_secondary));
        pairStatus.setText(text == null || text.isEmpty()
                ? getString(R.string.state_pairing_required) : text);
        if (!pinField.hasFocus()) {
            pinField.requestFocus();
            pinField.post(() -> {
                InputMethodManager imm =
                        (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                if (imm != null) {
                    imm.showSoftInput(pinField, 0);
                }
            });
        }
    }

    private void startConnection() {
        if (candidate == null) {
            return;
        }
        if (service == null) {
            pendingConnect = true;
            return;
        }
        if (!callbackRegistered) {
            service.register(callback);
            callbackRegistered = true;
        }
        connecting = true;
        pairStarted = false;
        session = false;
        pairStatus.setVisibility(View.GONE);
        pinField.setVisibility(View.GONE);
        pinField.setText("");
        pairingPortField.setVisibility(View.GONE);
        btnPairPrimary.setVisibility(View.GONE);
        pairProgress.setVisibility(View.VISIBLE);
        service.connect(candidate);
    }

    private void onPairPrimary() {
        if (candidate == null) {
            return;
        }
        if (service == null) {
            startConnection();
            return;
        }
        boolean pinVisible = pinField.getVisibility() == View.VISIBLE;
        if (pinVisible && service.isPairingActive()) {
            String pin = pinField.getText().toString().trim();
            if (pin.isEmpty()) {
                return;
            }
            if (RemoteTV.ADB.equals(candidateProtocol)) {
                io.github.dimzon.atvremote.ui.AdbPairingExtras.fillPairingPortIfEmpty(
                        pairingPortField, candidate.host);
                service.setPairingPort(io.github.dimzon.atvremote.ui.AdbPairingExtras
                        .readPort(pairingPortField));
            }
            service.submitPin(pin);
            pairStatus.setVisibility(View.VISIBLE);
            pairStatus.setTextColor(getColor(R.color.color_text_secondary));
            pairStatus.setText(R.string.state_pairing);
        } else if (pinVisible) {
            service.pair("");
            pairStatus.setVisibility(View.VISIBLE);
            pairStatus.setTextColor(getColor(R.color.color_text_secondary));
            pairStatus.setText(R.string.state_pairing);
        } else {
            startConnection();
        }
    }

    private void fail(String text) {
        connecting = false;
        session = false;
        pairStarted = false;
        cancelServiceAttempt();
        pairProgress.setVisibility(View.GONE);
        pinField.setVisibility(View.GONE);
        pairStatus.setVisibility(View.VISIBLE);
        pairStatus.setTextColor(getColor(R.color.color_danger));
        pairStatus.setText(text == null || text.isEmpty()
                ? getString(R.string.tv_not_found) : text);
        btnPairPrimary.setVisibility(View.VISIBLE);
        btnPairPrimary.setText(R.string.action_retry);
        btnPairPrimary.setEnabled(true);
    }

    private void cancelServiceAttempt() {
        if (service != null) {
            service.cancelPairing();
            if (callbackRegistered) {
                service.unregister(callback);
                callbackRegistered = false;
            }
        }
    }

    private void finishWithResult() {
        connecting = false;
        if (service != null && callbackRegistered) {
            service.unregister(callback);
            callbackRegistered = false;
        }
        Intent data = new Intent();
        if (candidate != null) {
            data.putExtra("host", candidate.host);
            data.putExtra("port", candidate.port);
            data.putExtra("name", candidate.name);
            data.putExtra("protocol", candidate.protocol);
            data.putExtra("fingerprint", candidate.fingerprint);
        }
        setResult(RESULT_OK, data);
        finish();
    }

    private void handleBack() {
        if (step == STEP_PAIR) {
            cancelServiceAttempt();
            connecting = false;
            pendingConnect = false;
            if (probeResults.size() > 1) {
                showCandidates(probeHost, probePort, probeName);
            } else {
                showStep(STEP_ADDRESS);
            }
        } else if (step == STEP_CHOOSE) {
            showStep(STEP_ADDRESS);
        } else if (step == STEP_PROBE) {
            probeGeneration++;
            showStep(STEP_ADDRESS);
        } else {
            finish();
        }
    }

    @Override
    public void onBackPressed() {
        handleBack();
    }

    @Override
    protected void onDestroy() {
        if (connecting) {
            cancelServiceAttempt();
        }
        worker.shutdownNow();
        if (bound) {
            try {
                unbindService(connection);
            } catch (Exception ignored) {
            }
        }
        super.onDestroy();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
