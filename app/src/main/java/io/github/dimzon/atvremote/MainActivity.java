/*
 * ATV Remote — собственный пульт для ТВ-боксов Android TV.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.Manifest;
import android.app.AlertDialog;
import android.app.ListActivity;
import android.app.ProgressDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Base64;
import android.util.Log;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;
import io.github.dimzon.atvremote.core.CetusClient;
import io.github.dimzon.atvremote.core.DroidMoteClient;
import io.github.dimzon.atvremote.core.IdentityStore;
import io.github.dimzon.atvremote.core.ProtocolLog;
import io.github.dimzon.atvremote.core.RemoteTV;
import io.github.dimzon.atvremote.core.RemoteTvAdb;
import io.github.dimzon.atvremote.core.RemoteTvUgoos;
import io.github.dimzon.atvremote.core.TvqaClient;
import io.github.dimzon.atvremote.core.ZankClient;
import io.github.dimzon.atvremote.ir.IrEmitterManager;
import io.github.dimzon.atvremote.ir.IrTransport;
import io.github.dimzon.atvremote.ui.ActionSheet;
import io.github.dimzon.atvremote.ui.AddDeviceSheet;
import io.github.dimzon.atvremote.ui.DeviceListAdapter;
import io.github.dimzon.atvremote.ui.EmitterPickerSheet;
import io.github.dimzon.atvremote.ui.NoIrEmitterSheet;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

public final class MainActivity extends ListActivity {
    private static final String TAG = "AtvRemote";
    private static final int REQ_ADD_TV = 41;

    private DeviceRepository repository;
    private IrRemoteStore irStore;
    private UiSettings settings;
    private List<Object> rows = new ArrayList<>();
    private List<Device> devices = new ArrayList<>();
    private List<IrRemoteStore.Summary> irRemotes = new ArrayList<>();
    private DeviceListAdapter adapter;
    private TextView titleView;
    private EditText searchView;
    private View scanBox;
    private TextView scanStatus;
    private View scanBar;
    private View scanFill;
    private View emptyView;
    private Button emptyScan;
    private View emptyAddIp;
    private View emptyAddIr;
    private Button addButton;

    private NsdManager nsdManager;
    private io.github.dimzon.atvremote.adb.AdbMdnsDiscovery adbMdns;
    private final List<NsdManager.DiscoveryListener> discoveries = new ArrayList<>();
    private final ArrayDeque<NsdServiceInfo> resolveQueue = new ArrayDeque<>();
    private boolean resolving;
    private final ExecutorService workers = Executors.newFixedThreadPool(32);
    private ScanQueue scanQueue;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private String networkHash;
    private IdentityStore identity;
    private boolean chooser;
    private boolean scanning;
    private volatile boolean scanCancelled;
    private ConnectionService service;
    private boolean bound;
    private boolean autoResumeDone;
    private boolean initialized;
    private boolean skipNextResume;
    private final ServiceConnection serviceConnection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            service = ((ConnectionService.LocalBinder) binder).service();
            bound = true;
            refresh();
            maybeAutoResume();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            service = null;
        }
    };
    private final ProtocolLog log = message -> {
        Log.i(TAG, message);
        ProtocolLogStore.get().log(message);
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        settings = new UiSettings(this);
        irStore = new IrRemoteStore(this);
        chooser = getIntent().getBooleanExtra("chooser", false);

        // Пульт Bluetooth не требует поиска по сети при возобновлении.
        if (!chooser && settings.openLastRemote()
                && LastDeviceStore.KIND_TV.equals(LastDeviceStore.lastKind(this))) {
            String last = LastDeviceStore.get(this);
            if (last != null && RemoteTV.isBluetooth(last.substring(last.lastIndexOf(':') + 1))) {
                for (Device device : new DeviceRepository(this).forNetwork("")) {
                    if (device.isBluetooth() && last.equals(device.uiKey())) {
                        autoResumeDone = skipNextResume = true;
                        startConnectionService();
                        open(device);
                        return;
                    }
                }
            }
        }

        // Быстрый автостарт ИК-пульта: не поднимаем MainActivity UI/сеть/RSA-identity, пока
        // пользователь открывает последний ИК-пульт. Полная инициализация произойдёт в onResume
        // при возврате назад.
        if (!chooser && settings.openLastRemote()
                && LastDeviceStore.KIND_IR.equals(LastDeviceStore.lastKind(this))) {
            String irUid = LastDeviceStore.getIr(this);
            if (irUid != null && !irUid.isEmpty()) {
                for (IrRemoteStore.Summary s : irStore.list()) {
                    if (irUid.equals(s.uid)) {
                        autoResumeDone = true;
                        skipNextResume = true;
                        openIrRemote(s);
                        return;
                    }
                }
            }
        }
        initMain();
    }

    private void initMain() {
        if (initialized) {
            return;
        }
        initialized = true;
        setContentView(R.layout.activity_main);
        Insets.apply(this);
        repository = new DeviceRepository(this);
        if (settings == null) {
            settings = new UiSettings(this);
        }
        if (irStore == null) {
            irStore = new IrRemoteStore(this);
        }
        networkHash = NetworkKey.current(this);
        identity = loadIdentity();
        IrEmitterManager.get().init(this);

        titleView = findViewById(R.id.title);
        searchView = findViewById(R.id.search);
        scanBox = findViewById(R.id.scan_box);
        scanStatus = findViewById(R.id.scan_status);
        scanBar = findViewById(R.id.scan_bar);
        scanFill = findViewById(R.id.scan_fill);
        emptyView = findViewById(R.id.empty_state);
        emptyScan = findViewById(R.id.empty_scan);
        emptyAddIp = findViewById(R.id.empty_add_ip);
        emptyAddIr = findViewById(R.id.empty_add_ir);
        addButton = findViewById(R.id.add_device);

        View back = findViewById(R.id.back);
        titleView.setText(chooser ? R.string.chooser_title : R.string.devices_title);
        if (chooser) {
            back.setVisibility(View.VISIBLE);
            back.setOnClickListener(v -> finish());
            findViewById(R.id.settings).setVisibility(View.GONE);
        } else {
            findViewById(R.id.settings).setOnClickListener(
                    v -> startActivity(new Intent(this, SettingsActivity.class)));
        }

        adapter = new DeviceListAdapter(this, rows, new DeviceListAdapter.Listener() {
            @Override
            public void onDeviceClick(Device device) {
                open(device);
            }

            @Override
            public void onIrClick(IrRemoteStore.Summary summary) {
                openIrRemote(summary);
            }

            @Override
            public void onDeviceMenu(Device device) {
                showDeviceMenu(device);
            }

            @Override
            public void onIrMenu(IrRemoteStore.Summary summary) {
                showIrMenu(summary);
            }

            @Override
            public void onTvSectionAction() {
                toggleScan();
            }

            @Override
            public void onIrSectionAction() {
                openIrClick();
            }

            @Override
            public void onTvEmptyClick() {
                toggleScan();
            }

            @Override
            public void onIrEmptyClick() {
                openIrClick();
            }

            @Override
            public void onEmitterChipClick() {
                openEmitterChip();
            }
        });
        setListAdapter(adapter);
        getListView().setOnItemClickListener(null);

        searchView.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                refresh();
            }
        });

        emptyScan.setOnClickListener(v -> toggleScan());
        emptyAddIp.setOnClickListener(v -> openAddTv());
        emptyAddIr.setOnClickListener(v -> openIrClick());
        addButton.setOnClickListener(v -> AddDeviceSheet.show(this,
                this::toggleScan, this::openAddTv, this::openAddBt, this::openIrClick,
                this::openIrImport));

        scanQueue = new ScanQueue(new ScanQueue.Sink() {
            @Override
            public void scan(ScanQueue.Candidate candidate) {
                probeAndStore(candidate.host, candidate.port, candidate.name, candidate.source);
            }

            @Override
            public boolean isActiveEndpoint(String host, int port) {
                return MainActivity.this.isActiveEndpoint(host, port);
            }

            @Override
            public boolean isPairing() {
                return service != null && service.isPairing();
            }
        });
        scanQueue.start();
        bindService(startConnectionService(), serviceConnection, Context.BIND_AUTO_CREATE);
    }

    private Intent startConnectionService() {
        Intent serviceIntent = new Intent(this, ConnectionService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent);
        } else {
            startService(serviceIntent);
        }
        return serviceIntent;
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

    private void maybeAutoResume() {
        if (autoResumeDone) {
            return;
        }
        autoResumeDone = true;
        if (chooser || settings == null || !settings.openLastRemote()) {
            return;
        }
        if (LastDeviceStore.KIND_IR.equals(LastDeviceStore.lastKind(this))) {
            String irUid = LastDeviceStore.getIr(this);
            if (irUid != null && !irUid.isEmpty()) {
                for (IrRemoteStore.Summary s : irStore.list()) {
                    if (irUid.equals(s.uid)) {
                        openIrRemote(s);
                        return;
                    }
                }
            }
        }
        String lastKey = LastDeviceStore.get(this);
        if (lastKey == null || lastKey.isEmpty()) {
            return;
        }
        for (Device device : repository.forNetwork(networkHash)) {
            if (lastKey.equals(device.uiKey())) {
                open(device);
                return;
            }
        }
    }

    private void refresh() {
        devices = repository.forNetwork(networkHash);
        irRemotes = chooser ? new ArrayList<>() : irStore.list();

        String query = searchView == null ? "" : searchView.getText().toString().trim().toLowerCase(
                Locale.ROOT);
        boolean showSearch = searchView != null
                && (devices.size() + irRemotes.size() > 8 || !query.isEmpty());
        if (searchView != null) {
            searchView.setVisibility(showSearch ? View.VISIBLE : View.GONE);
        }

        List<Device> filteredDevices = filterDevices(devices, query);
        List<IrRemoteStore.Summary> filteredIr = filterIr(irRemotes, query);
        boolean reallyEmpty = devices.isEmpty() && irRemotes.isEmpty() && query.isEmpty();

        if (reallyEmpty) {
            rows.clear();
            adapter.setScanning(scanning);
            adapter.setCurrentKey(service == null ? null : service.currentUiKey());
            adapter.notifyDataSetChanged();
            emptyView.setVisibility(View.VISIBLE);
            getListView().setVisibility(View.GONE);
            addButton.setVisibility(View.GONE);
            emptyAddIp.setVisibility(chooser ? View.GONE : View.VISIBLE);
            emptyAddIr.setVisibility(chooser ? View.GONE : View.VISIBLE);
            emptyScan.setText(scanning ? R.string.stop : R.string.scan_find_tv);
            return;
        }

        emptyView.setVisibility(View.GONE);
        getListView().setVisibility(View.VISIBLE);
        addButton.setVisibility(chooser ? View.GONE : View.VISIBLE);

        rows.clear();
        if (!query.isEmpty() && filteredDevices.isEmpty() && filteredIr.isEmpty()) {
            rows.add(new DeviceListAdapter.EmptyRow(DeviceListAdapter.EmptyRow.RESULT));
        } else {
            rows.add(new DeviceListAdapter.Section(false));
            if (filteredDevices.isEmpty()) {
                rows.add(new DeviceListAdapter.EmptyRow(DeviceListAdapter.EmptyRow.TV));
            } else {
                rows.addAll(filteredDevices);
            }
            if (!chooser) {
                rows.add(new DeviceListAdapter.Section(true));
                if (filteredIr.isEmpty()) {
                    rows.add(new DeviceListAdapter.EmptyRow(DeviceListAdapter.EmptyRow.IR));
                } else {
                    rows.addAll(filteredIr);
                }
            }
        }
        adapter.setScanning(scanning);
        adapter.setCurrentKey(service == null ? null : service.currentUiKey());
        adapter.setEmitterLabel(buildEmitterChipLabel());
        adapter.notifyDataSetChanged();
    }

    private String buildEmitterChipLabel() {
        IrEmitterManager manager = IrEmitterManager.get();
        manager.init(this);
        List<IrTransport> transports = manager.transports();
        if (transports.isEmpty()) {
            return getString(R.string.ir_emitter_chip_add);
        }
        IrTransport active = manager.resolve();
        return getString(R.string.ir_emitter_chip_label, manager.displayName(active));
    }

    private void openEmitterChip() {
        IrEmitterManager manager = IrEmitterManager.get();
        manager.init(this);
        if (manager.transports().isEmpty()) {
            startActivity(new Intent(this, IrEmittersActivity.class));
            return;
        }
        EmitterPickerSheet.show(this, transport -> refresh());
    }

    private static List<Device> filterDevices(List<Device> source, String query) {
        List<Device> result = new ArrayList<>();
        for (Device d : source) {
            if (query.isEmpty()) {
                result.add(d);
                continue;
            }
            String haystack = ((d.name == null ? "" : d.name) + " "
                    + (d.host == null ? "" : d.host) + " " + d.port + " "
                    + ProtocolNames.label(d.protocol)).toLowerCase(Locale.ROOT);
            if (haystack.contains(query)) {
                result.add(d);
            }
        }
        return result;
    }

    private static List<IrRemoteStore.Summary> filterIr(List<IrRemoteStore.Summary> source,
                                                        String query) {
        List<IrRemoteStore.Summary> result = new ArrayList<>();
        for (IrRemoteStore.Summary s : source) {
            if (query.isEmpty()) {
                result.add(s);
                continue;
            }
            String haystack = ((s.name == null ? "" : s.name) + " "
                    + (s.deviceType == null ? "" : s.deviceType) + " "
                    + s.catalogRemoteId).toLowerCase(Locale.ROOT);
            if (haystack.contains(query)) {
                result.add(s);
            }
        }
        return result;
    }

    private void openIrRemote(IrRemoteStore.Summary summary) {
        Intent intent = new Intent(this, IrRemoteActivity.class);
        intent.putExtra("uid", summary.uid);
        startActivity(intent);
    }

    private void openAddTv() {
        startActivityForResult(new Intent(this, AddTvActivity.class), REQ_ADD_TV);
    }

    private void openAddBt() {
        startActivity(new Intent(this, AddBtActivity.class));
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
            refresh();
            open(device);
        }
    }

    private void showDeviceMenu(final Device device) {
        final boolean current = service != null
                && device.uiKey().equals(service.currentUiKey());
        final List<String> items = new ArrayList<>();
        items.add(getString(R.string.rename));
        if (current) {
            items.add(getString(R.string.disconnect));
        }
        items.add(getString(R.string.delete));
        final int deleteIndex = items.size() - 1;
        ActionSheet.show(this, device.name, items.toArray(new String[0]), index -> {
            if (index == 0) {
                showRenameDeviceDialog(device);
            } else if (index == deleteIndex) {
                confirmDeleteDevice(device);
            } else if (current && service != null) {
                service.disconnect();
                refresh();
            }
        });
    }

    private void showIrMenu(final IrRemoteStore.Summary summary) {
        ActionSheet.show(this, summary.name, new String[]{
                getString(R.string.ir_share_remote),
                getString(R.string.rename),
                getString(R.string.delete)
        }, index -> {
            if (index == 0) {
                shareIrRemote(summary);
            } else if (index == 1) {
                showRenameIrRemoteDialog(summary);
            } else {
                confirmDeleteIrRemote(summary);
            }
        });
    }

    private void shareIrRemote(final IrRemoteStore.Summary summary) {
        IrRemote remote = irStore.load(summary.uid);
        if (remote == null) {
            return;
        }
        IrLayout layout = irStore.loadLayout(summary.uid);
        if (layout != null) {
            layout.sanitize(remote.buttons.keySet());
        }
        List<IrPoolSignal> pool = irStore.loadPool(summary.uid);
        IrArchiveShare.shareRemote(this, remote, layout, pool);
    }

    private void openIrImport() {
        Intent intent = new Intent(this, IrImportActivity.class);
        intent.putExtra(IrImportActivity.EXTRA_PICK, true);
        startActivity(intent);
    }

    private void showRenameDeviceDialog(final Device device) {
        final EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setText(device.name);
        input.setSelection(input.getText().length());
        new AlertDialog.Builder(this)
                .setTitle(R.string.rename_remote_title)
                .setView(input)
                .setPositiveButton(R.string.save_name, (dialog, which) -> {
                    if (repository.rename(device, input.getText().toString())) {
                        refresh();
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void confirmDeleteDevice(final Device device) {
        new AlertDialog.Builder(this)
                .setTitle(R.string.delete_tv_title)
                .setMessage(getString(R.string.delete_tv_message, device.name))
                .setPositiveButton(R.string.delete, (dialog, which) -> {
                    boolean current = service != null
                            && device.uiKey().equals(service.currentUiKey());
                    if (current) {
                        service.disconnect();
                    }
                    repository.remove(device);
                    refresh();
                    Toast.makeText(this, getString(R.string.deleted_tv, device.name),
                            Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void showRenameIrRemoteDialog(final IrRemoteStore.Summary summary) {
        final EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setText(summary.name);
        input.setSelection(input.getText().length());
        new AlertDialog.Builder(this)
                .setTitle(R.string.rename_remote_title)
                .setView(input)
                .setPositiveButton(R.string.save_name, (dialog, which) -> {
                    String newName = input.getText().toString().trim();
                    if (!newName.isEmpty() && irStore.rename(summary.uid, newName)) {
                        refresh();
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void confirmDeleteIrRemote(final IrRemoteStore.Summary summary) {
        new AlertDialog.Builder(this)
                .setTitle(R.string.delete_tv_title)
                .setMessage(getString(R.string.delete_tv_message, summary.name))
                .setPositiveButton(R.string.delete, (dialog, which) -> {
                    irStore.remove(summary.uid);
                    refresh();
                    Toast.makeText(this, getString(R.string.deleted_tv, summary.name),
                            Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void openIrClick() {
        IrEmitterManager.get().init(this);
        if (IrEmitterManager.get().transports().isEmpty()) {
            NoIrEmitterSheet.show(this,
                    () -> startActivity(new Intent(this, IrEmittersActivity.class)));
            return;
        }
        openIrCatalog();
    }

    private void openIrCatalog() {
        startActivity(new Intent(this, IrCatalogActivity.class));
    }

    private void open(Device device) {
        Intent intent = new Intent(this, RemoteActivity.class);
        intent.putExtra("host", device.host);
        intent.putExtra("port", device.port);
        intent.putExtra("name", device.name);
        intent.putExtra("protocol", device.protocol);
        intent.putExtra("fingerprint", device.fingerprint);
        intent.putExtra("btProfile", device.btProfile);
        startActivity(intent);
        if (chooser) {
            finish();
        }
    }

    private void acceptFound(String host, int port, String name, String source) {
        scanQueue.enqueue(host, port, name, source);
    }

    private void probeRememberedAddresses() {
        for (Device device : repository.forNetwork(networkHash)) {
            if (device.isBluetooth()) {
                continue; // Bluetooth-устройства не прощупываются по сети
            }
            scanQueue.enqueue(device.host, device.port, device.name, "probe");
        }
    }

    private boolean isActiveEndpoint(String host, int port) {
        return service != null && (host + ":" + port).equals(service.currentKey());
    }

    private void probeAndStore(String host, int port, String name, String source) {
        ConnectionService svc = service;
        if (svc != null && svc.isPairing()) {
            return;
        }
        List<TvProber.Result> results;
        if (source != null && source.startsWith("mdns-adb")) {
            results = new java.util.ArrayList<>();
            TvProber.Result adb = TvProber.probeAdb(host, port, name, log);
            if (adb != null) {
                results.add(adb);
            }
        } else {
            results = TvProber.probeAll(host, port, identity, name, log);
        }
        for (TvProber.Result result : results) {
            log.log("probe " + host + ":" + port + " tv=" + result.tv
                    + " paired=" + result.paired + " proto=" + result.protocol);
            final int devicePort = result.port != 0 ? result.port : port;
            ui.post(() -> {
                if ("ugoos".equals(result.protocol)) {
                    repository.removeStale(host, "ugoos", result.fingerprint, networkHash);
                }
                Device found = repository.findByAddress(networkHash, host, devicePort);
                if (found == null) {
                    found = new Device(name, host, devicePort);
                }
                found.fingerprint = result.fingerprint;
                found.networkHash = networkHash;
                found.paired = result.paired || found.paired;
                found.protocol = result.protocol;
                found.source = source;
                found.lastSeen = System.currentTimeMillis();
                repository.upsert(found);
                refresh();
            });
        }
    }

    private void toggleScan() {
        if (scanning) {
            scanCancelled = true;
            return;
        }
        startScan();
    }

    private void startScan() {
        String subnet = NetworkKey.subnet(this);
        if (subnet == null) {
            Toast.makeText(this, R.string.no_wifi, Toast.LENGTH_SHORT).show();
            return;
        }
        if (scanning) {
            return;
        }
        scanning = true;
        scanCancelled = false;
        final String base = subnet.substring(0, subnet.lastIndexOf('.'));
        scanBox.setVisibility(View.VISIBLE);
        setFill(scanFill, scanBar, 0);
        scanStatus.setText(R.string.scanning);
        adapter.setScanning(true);
        adapter.notifyDataSetChanged();
        refresh();
        workers.execute(() -> {
            final AtomicInteger finished = new AtomicInteger();
            final java.util.concurrent.CountDownLatch probed =
                    new java.util.concurrent.CountDownLatch(254);
            for (int last = 1; last <= 254; last++) {
                final int hostLast = last;
                workers.execute(() -> {
                    String host = base + "." + hostLast;
                    if (!scanCancelled) {
                        boolean anyTcp = false;
                        if (!isActiveEndpoint(host, 6466) && isAlive(host, 6466)) {
                            scanQueue.enqueue(host, 6466, host, "scan");
                            anyTcp = true;
                        }
                        if (!isActiveEndpoint(host, RemoteTvAdb.DEFAULT_PORT)
                                && isAlive(host, RemoteTvAdb.DEFAULT_PORT)) {
                            scanQueue.enqueue(host, RemoteTvAdb.DEFAULT_PORT, host, "scan");
                            anyTcp = true;
                        }
                        if (!isActiveEndpoint(host, DroidMoteClient.PORT)
                                && isAlive(host, DroidMoteClient.PORT)) {
                            scanQueue.enqueue(host, DroidMoteClient.PORT, host, "scan");
                            anyTcp = true;
                        }
                        if (!isActiveEndpoint(host, TvqaClient.DEFAULT_PORT)
                                && isAlive(host, TvqaClient.DEFAULT_PORT)) {
                            scanQueue.enqueue(host, TvqaClient.DEFAULT_PORT, host, "scan");
                            anyTcp = true;
                        }
                        if (!isActiveEndpoint(host, TvqaClient.API_PORT)
                                && isAlive(host, TvqaClient.API_PORT)) {
                            scanQueue.enqueue(host, TvqaClient.API_PORT, host, "scan");
                            anyTcp = true;
                        }
                        if (!isActiveEndpoint(host, RemoteTvUgoos.TCP_PORT)
                                && isAlive(host, RemoteTvUgoos.TCP_PORT)) {
                            scanQueue.enqueue(host, RemoteTvUgoos.TCP_PORT, host, "scan");
                            anyTcp = true;
                        }
                        if (!anyTcp && !isActiveEndpoint(host, CetusClient.PORT)
                                && isCetusAlive(host)) {
                            scanQueue.enqueue(host, CetusClient.PORT, host, "scan");
                        } else if (!anyTcp && !isActiveEndpoint(host, ZankClient.PORT)
                                && isZankAlive(host)) {
                            scanQueue.enqueue(host, ZankClient.PORT, host, "scan");
                        }
                    }
                    int done = finished.incrementAndGet();
                    probed.countDown();
                    ui.post(() -> {
                        setFill(scanFill, scanBar, done);
                        scanStatus.setText(getString(R.string.scan_progress, done, 254,
                                repository.forNetwork(networkHash).size()));
                    });
                });
            }
            try {
                probed.await();
            } catch (InterruptedException ignored) {
            }
            long deadline = System.currentTimeMillis() + 180_000;
            while (!scanCancelled && !scanQueue.isIdle()
                    && System.currentTimeMillis() < deadline) {
                try {
                    Thread.sleep(250);
                } catch (InterruptedException e) {
                    break;
                }
                ui.post(() -> scanStatus.setText(getString(R.string.scan_progress, 254, 254,
                        repository.forNetwork(networkHash).size())));
            }
            ui.post(() -> {
                scanning = false;
                scanBox.setVisibility(View.GONE);
                adapter.setScanning(false);
                refresh();
            });
        });
    }

    private void setFill(View fill, View bar, int done) {
        int full = bar.getWidth() - bar.getPaddingLeft() - bar.getPaddingRight();
        fill.getLayoutParams().width = Math.max(0, full * done / 254);
        fill.requestLayout();
    }

    private static boolean isZankAlive(String host) {
        ZankClient client = null;
        try {
            client = new ZankClient(host);
            client.discover(250);
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            if (client != null) {
                client.close();
            }
        }
    }

    private static boolean isCetusAlive(String host) {
        CetusClient client = null;
        try {
            client = new CetusClient(host);
            client.discover(250);
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            if (client != null) {
                client.close();
            }
        }
    }

    private static boolean isAlive(String host, int port) {
        Socket socket = new Socket();
        try {
            socket.connect(new java.net.InetSocketAddress(host, port), 250);
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            try {
                socket.close();
            } catch (Exception ignored) {
            }
        }
    }

    private void startDiscovery() {
        if (!discoveries.isEmpty()) {
            return;
        }
        nsdManager = (NsdManager) getSystemService(Context.NSD_SERVICE);
        if (nsdManager == null) {
            return;
        }
        discover("_androidtvremote._tcp");
        discover("_androidtvremote2._tcp");
    }

    private void stopDiscovery() {
        if (adbMdns != null) {
            adbMdns.stop();
        }
        for (NsdManager.DiscoveryListener listener : discoveries) {
            try {
                if (nsdManager != null) {
                    nsdManager.stopServiceDiscovery(listener);
                }
            } catch (Exception ignored) {
            }
        }
        discoveries.clear();
        synchronized (resolveQueue) {
            resolveQueue.clear();
        }
    }

    private void enqueueResolve(NsdServiceInfo info) {
        synchronized (resolveQueue) {
            resolveQueue.addLast(info);
        }
        drainResolveQueue();
    }

    private void drainResolveQueue() {
        NsdServiceInfo info;
        synchronized (resolveQueue) {
            if (resolving || (info = resolveQueue.pollFirst()) == null) {
                return;
            }
            resolving = true;
        }
        nsdManager.resolveService(info, new NsdManager.ResolveListener() {
            @Override
            public void onServiceResolved(NsdServiceInfo resolved) {
                done(resolved);
            }

            @Override
            public void onResolveFailed(NsdServiceInfo failed, int errorCode) {
                log.log("mdns resolve failed: " + failed.getServiceName() + " code=" + errorCode);
                done(null);
            }

            private void done(NsdServiceInfo resolved) {
                if (resolved != null) {
                    InetAddress address = resolved.getHost();
                    log.log("mdns resolved " + resolved.getServiceName() + " -> "
                            + (address == null ? "no address" : address.getHostAddress())
                            + ":" + resolved.getPort());
                    if (address != null) {
                        acceptFound(address.getHostAddress(), resolved.getPort(),
                                resolved.getServiceName(), "mdns");
                    }
                }
                synchronized (resolveQueue) {
                    resolving = false;
                }
                drainResolveQueue();
            }
        });
    }

    private void discover(String serviceType) {
        NsdManager.DiscoveryListener listener = new NsdManager.DiscoveryListener() {
            @Override
            public void onDiscoveryStarted(String serviceType) {
            }

            @Override
            public void onServiceFound(NsdServiceInfo info) {
                enqueueResolve(info);
            }

            @Override
            public void onServiceLost(NsdServiceInfo info) {
            }

            @Override
            public void onDiscoveryStopped(String serviceType) {
            }

            @Override
            public void onStartDiscoveryFailed(String serviceType, int errorCode) {
            }

            @Override
            public void onStopDiscoveryFailed(String serviceType, int errorCode) {
            }
        };
        discoveries.add(listener);
        try {
            nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener);
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void onDestroy() {
        stopDiscovery();
        if (irStore != null) {
            irStore.close();
        }
        workers.shutdownNow();
        if (bound) {
            try {
                unbindService(serviceConnection);
            } catch (Exception ignored) {
            }
        }
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (skipNextResume) {
            skipNextResume = false;
            return;
        }
        if (!initialized) {
            initMain();
        }
        io.github.dimzon.atvremote.ui.FontMode.applyToDecor(this);
        if (scanQueue != null) {
            scanQueue.setActive(true);
        }
        startDiscovery();
        if (adbMdns == null) {
            adbMdns = new io.github.dimzon.atvremote.adb.AdbMdnsDiscovery(this,
                    new io.github.dimzon.atvremote.adb.AdbMdnsDiscovery.Listener() {
                        @Override
                        public void onConnectService(
                                io.github.dimzon.atvremote.adb.AdbMdnsDiscovery.Endpoint ep) {
                            scanQueue.enqueue(ep.host, ep.port, ep.name, "mdns-adb-tls");
                        }
                    });
        }
        adbMdns.start();
        probeRememberedAddresses();
        refresh();
    }

    @Override
    protected void onPause() {
        if (scanQueue != null) {
            scanQueue.setActive(false);
        }
        scanCancelled = true;
        stopDiscovery();
        super.onPause();
    }
}
