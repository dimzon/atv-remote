/*
 * ATV Remote — собственный пульт для ТВ-боксов Android TV.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.Manifest;
import android.app.Activity;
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
import android.util.Base64;
import android.util.Log;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import io.github.dimzon.atvremote.core.CetusClient;
import io.github.dimzon.atvremote.core.DroidMoteClient;
import io.github.dimzon.atvremote.core.TvqaClient;
import io.github.dimzon.atvremote.core.IdentityStore;
import io.github.dimzon.atvremote.core.RemoteTvAdb;
import io.github.dimzon.atvremote.core.RemoteTvUgoos;
import io.github.dimzon.atvremote.core.ZankClient;
import io.github.dimzon.atvremote.core.ProtocolLog;
import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class MainActivity extends ListActivity {
    private static final String TAG = "AtvRemote";

    private DeviceRepository repository;
    private IrRemoteStore irStore;
    private ArrayAdapter<Object> adapter;
    private List<Object> items = new ArrayList<>();
    private NsdManager nsdManager;
    private final List<NsdManager.DiscoveryListener> discoveries = new ArrayList<>();
    private final ArrayDeque<NsdServiceInfo> resolveQueue = new ArrayDeque<>();
    private boolean resolving;
    private final ExecutorService workers = Executors.newFixedThreadPool(32);
    /** Общая очередь кандидатов на проверку (mDNS/запомненные/скан) — по одному, с дедупом. */
    private ScanQueue scanQueue;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private String networkHash;
    private IdentityStore identity;
    /** «Подключение» открыто поверх пульта (из меню): отмена ничего не меняет. */
    private boolean chooser;
    private boolean scanning;
    private volatile boolean scanCancelled;
    /** Сервис нужен, чтобы показать в списке, к какому ТВ мы сейчас подключены. */
    private ConnectionService service;
    private boolean bound;
    private final ServiceConnection serviceConnection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            service = ((ConnectionService.LocalBinder) binder).service();
            bound = true;
            refresh();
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
        setContentView(R.layout.activity_main);
        Insets.apply(this);
        repository = new DeviceRepository(this);
        irStore = new IrRemoteStore(this);
        networkHash = NetworkKey.current(this);
        identity = loadIdentity();
        refresh();

        chooser = getIntent().getBooleanExtra("chooser", false);
        Button cancel = findViewById(R.id.chooser_cancel);
        cancel.setVisibility(chooser ? View.VISIBLE : View.GONE);
        cancel.setOnClickListener(v -> finish());
        findViewById(R.id.settings).setOnClickListener(
                v -> startActivity(new Intent(this, SettingsActivity.class)));

        findViewById(R.id.add).setOnClickListener(v -> showAddDialog());
        // Одна кнопка: пока идёт скан — «Прервать», иначе «Сканировать».
        findViewById(R.id.scan).setOnClickListener(v -> {
            if (scanning) {
                scanCancelled = true;
            } else {
                startScan();
            }
        });
        findViewById(R.id.log).setOnClickListener(v -> showLog());
        findViewById(R.id.add_ir).setOnClickListener(v -> openIrCatalog());
        getListView().setOnItemClickListener((parent, view, position, id) -> {
            Object item = items.get(position);
            if (item instanceof Device) {
                open((Device) item);
            } else if (item instanceof IrRemoteStore.Summary) {
                openIrRemote((IrRemoteStore.Summary) item);
            }
        });
        getListView().setOnItemLongClickListener((parent, view, position, id) -> {
            Object item = items.get(position);
            if (item instanceof IrRemoteStore.Summary) {
                final IrRemoteStore.Summary summary = (IrRemoteStore.Summary) item;
                new AlertDialog.Builder(this)
                        .setTitle(summary.name)
                        .setItems(new String[]{
                                getString(R.string.rename),
                                getString(R.string.delete)
                        }, (dialog, which) -> {
                            if (which == 0) {
                                showRenameIrRemoteDialog(summary);
                            } else {
                                confirmDeleteItem(summary);
                            }
                        })
                        .setNegativeButton(R.string.cancel, null)
                        .show();
                return true;
            }
            if (!(item instanceof Device)) {
                return false;
            }
            confirmDeleteItem(item);
            return true;
        });

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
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
        Intent serviceIntent = new Intent(this, ConnectionService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent);
        } else {
            startService(serviceIntent);
        }
        bindService(serviceIntent, serviceConnection, Context.BIND_AUTO_CREATE);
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

    private static String protocolLabel(String protocol) {
        if ("ugoos".equals(protocol)) {
            return "Ugoos";
        }
        if ("cetus".equals(protocol)) {
            return "CetusPlay";
        }
        if ("zank".equals(protocol)) {
            return "Zank";
        }
        if ("adb".equals(protocol)) {
            return "ADB";
        }
        if ("droidmote".equals(protocol)) {
            return "DroidMote";
        }
        if ("tvqa".equals(protocol)) {
            return "tvQA";
        }
        return protocol == null ? "" : protocol;
    }

    private void refresh() {
        List<Device> net = repository.forNetwork(networkHash);
        List<IrRemoteStore.Summary> ir = chooser ? new ArrayList<>() : irStore.list();
        items = new ArrayList<>();
        items.addAll(net);
        items.addAll(ir);
        adapter = new ArrayAdapter<Object>(this, R.layout.item_tv, items) {
            @Override
            public View getView(int position, View convertView, android.view.ViewGroup parent) {
                View view = convertView != null ? convertView
                        : getLayoutInflater().inflate(R.layout.item_tv, parent, false);
                Object item = items.get(position);
                TextView name = view.findViewById(R.id.tv_name);
                TextView state = view.findViewById(R.id.tv_state);
                ImageView icon = view.findViewById(R.id.tv_icon);
                View badge = view.findViewById(R.id.tv_badge);
                if (item instanceof Device) {
                    Device d = (Device) item;
                    name.setText(d.name);
                    state.setText(d.host + ":" + d.port + " · " + protocolLabel(d.protocol)
                            + (d.paired ? "" : getString(R.string.not_paired)));
                    // Иконка сразу показывает протокол (см. ProtocolIcon — общий с шапкой пульта).
                    icon.setImageResource(ProtocolIcon.of(d.protocol));
                    boolean current = service != null && d.uiKey().equals(service.currentUiKey());
                    badge.setVisibility(current ? View.VISIBLE : View.GONE);
                } else {
                    IrRemoteStore.Summary s = (IrRemoteStore.Summary) item;
                    name.setText(s.name);
                    String stateText = getString(R.string.ir_badge) + " · " + s.deviceType;
                    if (s.catalogRemoteId > 0) {
                        stateText += " · " + getString(R.string.ir_remote_id, s.catalogRemoteId);
                    }
                    state.setText(stateText);
                    icon.setImageResource(R.drawable.ic_power);
                    badge.setVisibility(View.GONE);
                }
                return view;
            }
        };
        setListAdapter(adapter);
    }

    private void openIrRemote(IrRemoteStore.Summary summary) {
        Intent intent = new Intent(this, IrRemoteActivity.class);
        intent.putExtra("uid", summary.uid);
        startActivity(intent);
    }

    private void showRenameIrRemoteDialog(final IrRemoteStore.Summary summary) {
        final android.widget.EditText input = new android.widget.EditText(this);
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

    private void confirmDeleteItem(final Object item) {
        final String name = item instanceof Device
                ? ((Device) item).name
                : ((IrRemoteStore.Summary) item).name;
        new AlertDialog.Builder(this)
                .setTitle(R.string.delete_tv_title)
                .setMessage(getString(R.string.delete_tv_message, name))
                .setPositiveButton(R.string.delete, (dialog, which) -> {
                    if (item instanceof Device) {
                        repository.remove((Device) item);
                    } else {
                        irStore.remove(((IrRemoteStore.Summary) item).uid);
                    }
                    refresh();
                    Toast.makeText(this, getString(R.string.deleted_tv, name),
                            Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void openIrCatalog() {
        if (!IrEmitter.isAvailable(this)) {
            new AlertDialog.Builder(this)
                    .setTitle(R.string.ir_catalog_title)
                    .setMessage(R.string.ir_no_emitter)
                    .setPositiveButton(android.R.string.ok, null)
                    .show();
            return;
        }
        if (IrCatalogUnpacker.isCached(this)) {
            startActivity(new Intent(this, IrCatalogActivity.class));
            return;
        }
        final ProgressDialog dialog = new ProgressDialog(this);
        dialog.setMessage(getString(R.string.ir_catalog_preparing));
        dialog.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        dialog.setIndeterminate(false);
        dialog.setMax(1000);
        dialog.setCancelable(false);
        dialog.show();
        new Thread(() -> {
            try {
                IrCatalogUnpacker.ensureCatalog(this, (written, total) ->
                        runOnUiThread(() -> {
                            if (!isFinishing() && !isDestroyed() && total > 0) {
                                dialog.setProgress((int) (written * 1000 / total));
                            }
                        }));
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    dialog.dismiss();
                    startActivity(new Intent(this, IrCatalogActivity.class));
                });
            } catch (IOException e) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    dialog.dismiss();
                    new AlertDialog.Builder(this)
                            .setTitle(R.string.ir_catalog_title)
                            .setMessage(getString(R.string.ir_catalog_load_failed,
                                    String.valueOf(e.getMessage())))
                            .setPositiveButton(android.R.string.ok, null)
                            .show();
                });
            }
        }, "ir-unpack").start();
    }

    private void open(Device device) {
        Intent intent = new Intent(this, RemoteActivity.class);
        intent.putExtra("host", device.host);
        intent.putExtra("port", device.port);
        intent.putExtra("name", device.name);
        intent.putExtra("protocol", device.protocol);
        intent.putExtra("fingerprint", device.fingerprint);
        startActivity(intent);
        if (chooser) {
            finish(); // выбрали ТВ — «Подключение» закрылось, поверх пульт
        }
    }

    /** Кандидат от источника (mDNS/скан) — в общую очередь; проверка идёт по одному. */
    private void acceptFound(String host, int port, String name, String source) {
        scanQueue.enqueue(host, port, name, source);
    }

    /** Запомненные адреса — в ту же очередь (активный эндпойнт очередь пропустит). */
    private void probeRememberedAddresses() {
        for (Device device : repository.forNetwork(networkHash)) {
            scanQueue.enqueue(device.host, device.port, device.name, "probe");
        }
    }

    /** Эндпойнт, к которому приложение сейчас подключено (или подключается). */
    private boolean isActiveEndpoint(String host, int port) {
        return service != null && (host + ":" + port).equals(service.currentKey());
    }

    /** Проверка кандидата на потоке очереди: все протоколы, затем обновление репозитория. */
    private void probeAndStore(String host, int port, String name, String source) {
        // Пока идёт сопряжение — пробы молчим: TLS-проба в бокс с живой Polo-сессией
        // убивает её (сервер сопряжения не переживает второго клиента), и «код исчезает
        // с экрана», а секрет уходит в мёртвую сессию.
        ConnectionService svc = service;
        if (svc != null && svc.isPairing()) {
            return;
        }
        List<TvProber.Result> results = TvProber.probeAll(host, port, identity, name, log);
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

    /** «Добавить ТВ»: адрес → проверка → сопряжение в одном диалоге (AddDeviceFlow). */
    private void showAddDialog() {
        new AddDeviceFlow(this, new AddDeviceFlow.Host() {
            @Override
            public ConnectionService service() {
                return service;
            }

            @Override
            public DeviceRepository repository() {
                return repository;
            }

            @Override
            public IdentityStore identity() {
                return identity;
            }

            @Override
            public String networkHash() {
                return networkHash;
            }

            @Override
            public ProtocolLog log() {
                return log;
            }

            @Override
            public void onFinished() {
                refresh();
            }
        }).show();
    }

    /** Принудительное сканирование подсети с прогрессом и возможностью прервать. */
    /** Сканирование подсети прямо в «Подключении»: полоса прогресса, счётчик, прервать. */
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
        final View box = findViewById(R.id.scan_box);
        final Button scanButton = findViewById(R.id.scan);
        final View bar = findViewById(R.id.scan_bar);
        final View fill = findViewById(R.id.scan_fill);
        final TextView status = findViewById(R.id.scan_status);
        box.setVisibility(View.VISIBLE);
        scanButton.setText(R.string.stop);
        setFill(fill, bar, 0);
        status.setText(R.string.scanning);
        workers.execute(() -> {
            // Префильтр — параллельно по хостам (пул на 32 потока): последовательно 254 хоста
            // с таймаутами на мёртвых адресах тянулись минутами, а очередь проб отставала
            // от полосы так, что найденное выглядело отсутствующим.
            java.util.concurrent.atomic.AtomicInteger finished =
                    new java.util.concurrent.atomic.AtomicInteger();
            java.util.concurrent.CountDownLatch probed = new java.util.concurrent.CountDownLatch(254);
            for (int last = 1; last <= 254; last++) {
                final int hostLast = last;
                workers.execute(() -> {
                    String host = base + "." + hostLast;
                    if (!scanCancelled) {
                        // TCP-порты проверяем независимо: бокс держит сразу несколько протоколов
                        // (6466 у него открыт — не значит, что нет adbd на 5555 или Kryonet на 54555).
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
                        if (!anyTcp && !isActiveEndpoint(host, CetusClient.PORT) && isCetusAlive(host)) {
                            // CetusPlay живёт только в UDP: TCP-порты у такого бокса закрыты.
                            scanQueue.enqueue(host, CetusClient.PORT, host, "scan");
                        } else if (!anyTcp && !isActiveEndpoint(host, ZankClient.PORT)
                                && isZankAlive(host)) {
                            scanQueue.enqueue(host, ZankClient.PORT, host, "scan");
                        }
                    }
                    int done = finished.incrementAndGet();
                    probed.countDown();
                    ui.post(() -> {
                        setFill(fill, bar, done);
                        status.setText(getString(R.string.scan_progress, done, 254,
                                repository.forNetwork(networkHash).size()));
                    });
                });
            }
            try {
                probed.await();
            } catch (InterruptedException ignored) {
            }
            // Цикл по IP завершён, но очередь ещё разбирает кандидатов: «готово» показываем
            // только когда она осушится (или по отмене/таймауту), иначе результат запаздывает.
            long deadline = System.currentTimeMillis() + 180_000;
            while (!scanCancelled && !scanQueue.isIdle() && System.currentTimeMillis() < deadline) {
                try {
                    Thread.sleep(250);
                } catch (InterruptedException e) {
                    break;
                }
                ui.post(() -> status.setText(getString(R.string.scan_progress, 254, 254,
                        repository.forNetwork(networkHash).size())));
            }
            ui.post(() -> {
                scanning = false;
                scanButton.setText(R.string.scan_network);
                box.setVisibility(View.GONE);
                refresh();
            });
        });
    }

    /** Белая заливка тонкой полосы прогресса: ширина = доля от ширины полосы. */
    private void setFill(View fill, View bar, int done) {
        int full = bar.getWidth() - bar.getPaddingLeft() - bar.getPaddingRight();
        fill.getLayoutParams().width = Math.max(0, full * done / 254);
        fill.requestLayout();
    }

    /** Zank: приёмник отвечает на `getName` именем `Brand Model`. */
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

    /** CetusPlay: тихий UDP-discovery; сервер отвечает 2080, если он установлен на боксе. */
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

    private void showLog() {
        TextView text = new TextView(this);
        text.setTextSize(11);
        text.setText(ProtocolLogStore.get().snapshot());
        ScrollView scroll = new ScrollView(this);
        scroll.addView(text);
        new AlertDialog.Builder(this)
                .setTitle(R.string.log_title)
                .setView(scroll)
                .setNeutralButton(R.string.clear_log, (d, w) -> ProtocolLogStore.get().clear())
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    /** mDNS-обнаружение живёт, только пока список ТВ на экране. */
    private void startDiscovery() {
        if (!discoveries.isEmpty()) {
            return;
        }
        nsdManager = (NsdManager) getSystemService(Context.NSD_SERVICE);
        if (nsdManager == null) {
            return;
        }
        // Старый (v1) и новый (v2) протоколы анонсируются разными service type.
        discover("_androidtvremote._tcp");
        discover("_androidtvremote2._tcp");
    }

    private void stopDiscovery() {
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

    /** NSD разрешает один resolve одновременно — найденные сервисы встают в очередь. */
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
                        // getHostAddress() сохраняет зону IPv6 link-local — она нужна для подключения.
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
        // Обнаружение и проверка адресов — только пока список ТВ на экране.
        scanQueue.setActive(true);
        startDiscovery();
        probeRememberedAddresses();
        refresh(); // вернулись с пульта — метка «текущий» должна быть актуальной
    }

    @Override
    protected void onPause() {
        scanQueue.setActive(false);
        scanCancelled = true; // подсеть в фоне не сканируем
        stopDiscovery();
        super.onPause();
    }
}
