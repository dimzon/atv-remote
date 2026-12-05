/*
 * ATV Remote — собственный пульт для ТВ-боксов Android TV.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package dev.atvremote;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.ListActivity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import dev.atvremote.core.IdentityStore;
import dev.atvremote.core.ProtocolLog;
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
    private ArrayAdapter<Device> adapter;
    private List<Device> devices = new ArrayList<>();
    private NsdManager nsdManager;
    private final List<NsdManager.DiscoveryListener> discoveries = new ArrayList<>();
    private final ArrayDeque<NsdServiceInfo> resolveQueue = new ArrayDeque<>();
    private boolean resolving;
    private final ExecutorService workers = Executors.newFixedThreadPool(32);
    private final Handler ui = new Handler(Looper.getMainLooper());
    private String networkHash;
    private IdentityStore identity;
    private final ProtocolLog log = message -> {
        Log.d(TAG, message);
        ProtocolLogStore.get().log(message);
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        repository = new DeviceRepository(this);
        networkHash = NetworkKey.current(this);
        identity = loadIdentity();
        refresh();

        findViewById(R.id.add).setOnClickListener(v -> showAddDialog());
        findViewById(R.id.scan).setOnClickListener(v -> showScanDialog());
        findViewById(R.id.log).setOnClickListener(v -> showLog());
        getListView().setOnItemClickListener((parent, view, position, id) -> open(devices.get(position)));
        getListView().setOnItemLongClickListener((parent, view, position, id) -> {
            Device device = devices.get(position);
            repository.remove(device);
            refresh();
            Toast.makeText(this, "Удалено: " + device.name, Toast.LENGTH_SHORT).show();
            return true;
        });

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
        startDiscovery();
        probeRememberedAddresses();
        Intent service = new Intent(this, ConnectionService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(service);
        } else {
            startService(service);
        }
    }

    private IdentityStore loadIdentity() {
        try {
            android.content.SharedPreferences prefs =
                    getSharedPreferences("atv-identity", MODE_PRIVATE);
            String saved = prefs.getString("identity", null);
            if (saved != null) {
                return IdentityStore.restore(Base64.decode(saved, Base64.DEFAULT));
            }
            IdentityStore created = IdentityStore.generate("ATV Remote");
            prefs.edit().putString("identity",
                    Base64.encodeToString(created.serialize(), Base64.DEFAULT)).apply();
            return created;
        } catch (Exception e) {
            log.log("Identity error: " + e);
            try {
                return IdentityStore.generate("ATV Remote");
            } catch (Exception impossible) {
                throw new IllegalStateException(impossible);
            }
        }
    }

    private void refresh() {
        devices = repository.forNetwork(networkHash);
        adapter = new ArrayAdapter<Device>(this, android.R.layout.simple_list_item_2,
                android.R.id.text1, devices) {
            @Override
            public View getView(int position, View convertView, android.view.ViewGroup parent) {
                View view = super.getView(position, convertView, parent);
                Device d = devices.get(position);
                ((TextView) view.findViewById(android.R.id.text1)).setText(d.name);
                ((TextView) view.findViewById(android.R.id.text2)).setText(
                        d.host + ":" + d.port + " · " + d.protocol
                                + (d.paired ? "" : " · не сопряжён"));
                return view;
            }
        };
        setListAdapter(adapter);
    }

    private void open(Device device) {
        Intent intent = new Intent(this, RemoteActivity.class);
        intent.putExtra("host", device.host);
        intent.putExtra("port", device.port);
        intent.putExtra("name", device.name);
        intent.putExtra("protocol", device.protocol);
        startActivity(intent);
    }

    /** Найденный адрес проверяем перед тем, как положить в список. */
    private void acceptFound(String host, int port, String name, String source) {
        workers.execute(() -> {
            TvProber.Result result = TvProber.probe(host, port, identity, name, log);
            log.log("probe " + host + ":" + port + " tv=" + result.tv + " paired=" + result.paired);
            if (!result.tv) {
                return;
            }
            ui.post(() -> {
                Device found = repository.findByAddress(networkHash, host, port);
                if (found == null) {
                    found = new Device(name, host, port);
                }
                found.fingerprint = result.fingerprint;
                found.networkHash = networkHash;
                found.paired = result.paired;
                found.protocol = result.protocol;
                found.source = source;
                found.lastSeen = System.currentTimeMillis();
                repository.upsert(found);
                refresh();
            });
        });
    }

    /** Раз в запуск проверяем последние известные адреса текущей сети. */
    private void probeRememberedAddresses() {
        List<Device> known = new ArrayList<>(repository.forNetwork(networkHash));
        for (Device device : known) {
            workers.execute(() -> {
                TvProber.Result result = TvProber.probe(device.host, device.port, identity,
                        device.name, log);
                if (!result.tv) {
                    return;
                }
                ui.post(() -> {
                    if (!device.fingerprint.isEmpty()
                            && !device.fingerprint.equals(result.fingerprint)) {
                        // По старому адресу теперь другой ТВ — оставляем старую запись и
                        // добавляем кандидата, не переиспользуя чужое сопряжение.
                        Device other = new Device(device.name, device.host, device.port);
                        other.fingerprint = result.fingerprint;
                        other.networkHash = networkHash;
                        other.paired = result.paired;
                        other.protocol = result.protocol;
                        other.source = "probe";
                        other.lastSeen = System.currentTimeMillis();
                        repository.upsert(other);
                    } else {
                        device.lastSeen = System.currentTimeMillis();
                        device.fingerprint = result.fingerprint;
                        device.protocol = result.protocol;
                        device.paired = result.paired || device.paired;
                        repository.upsert(device);
                    }
                    refresh();
                });
            });
        }
    }

    private void showAddDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (12 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad, pad, pad);
        EditText name = new EditText(this);
        name.setHint(R.string.device_name);
        EditText host = new EditText(this);
        host.setHint(R.string.device_ip);
        EditText port = new EditText(this);
        port.setHint(R.string.device_port);
        port.setText("6466");
        TextView error = new TextView(this);
        error.setVisibility(View.GONE);
        error.setTextColor(0xFFFF8A80);
        box.addView(error);
        box.addView(name);
        box.addView(host);
        box.addView(port);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.add_tv)
                .setView(box)
                .setPositiveButton("OK", null)
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        dialog.show();
        Button ok = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        ok.setOnClickListener(v -> {
            String h = host.getText().toString().trim();
            String p = port.getText().toString().trim();
            if (h.isEmpty()) {
                error.setText(R.string.enter_ip);
                error.setVisibility(View.VISIBLE);
                return;
            }
            final int number;
            try {
                number = p.isEmpty() ? 6466 : Integer.parseInt(p);
            } catch (NumberFormatException e) {
                error.setText(R.string.bad_port);
                error.setVisibility(View.VISIBLE);
                return;
            }
            String n = name.getText().toString().trim();
            log.log("manual probe " + h + ":" + number);
            error.setText(R.string.checking_tv);
            error.setVisibility(View.VISIBLE);
            ok.setEnabled(false);
            workers.execute(() -> {
                TvProber.Result result = TvProber.probe(h, number, identity, n, log);
                ui.post(() -> {
                    ok.setEnabled(true);
                    if (!result.tv) {
                        error.setText(R.string.tv_not_found);
                        error.setVisibility(View.VISIBLE);
                        return; // диалог остаётся открытым — можно исправить/включить ТВ
                    }
                    dialog.dismiss();
                    if (!result.paired) {
                        Device candidate = new Device(n.isEmpty() ? h : n, h, number);
                        candidate.protocol = result.protocol;
                        open(candidate); // сопряжение в пульте
                        return;
                    }
                    Device found = new Device(n.isEmpty() ? h : n, h, number);
                    found.fingerprint = result.fingerprint;
                    found.networkHash = networkHash;
                    found.paired = true;
                    found.protocol = result.protocol;
                    found.source = "manual";
                    found.lastSeen = System.currentTimeMillis();
                    repository.upsert(found);
                    refresh();
                });
            });
        });
    }

    /** Принудительное сканирование подсети с прогрессом и возможностью прервать. */
    private void showScanDialog() {
        String subnet = NetworkKey.subnet(this);
        if (subnet == null) {
            Toast.makeText(this, R.string.no_wifi, Toast.LENGTH_SHORT).show();
            return;
        }
        String base = subnet.substring(0, subnet.lastIndexOf('.'));
        TextView status = new TextView(this);
        status.setText(R.string.scanning);
        ProgressBar progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(254);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (12 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad, pad, pad);
        box.addView(status);
        box.addView(progress);
        AtomicBoolean cancelled = new AtomicBoolean(false);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.scan_network)
                .setView(box)
                .setNegativeButton(R.string.stop, (d, which) -> cancelled.set(true))
                .setCancelable(false)
                .create();
        dialog.show();
        workers.execute(() -> {
            final int[] done = {0};
            for (int last = 1; last <= 254 && !cancelled.get(); last++) {
                String host = base + "." + last;
                if (isAlive(host, 6466)) {
                    acceptFound(host, 6466, host, "scan");
                }
                done[0] = last;
                ui.post(() -> {
                    progress.setProgress(done[0]);
                    status.setText(getString(R.string.scan_progress, done[0], 254,
                            repository.forNetwork(networkHash).size()));
                });
            }
            ui.post(() -> {
                if (dialog.isShowing()) {
                    dialog.dismiss();
                }
                refresh();
            });
        });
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

    private void startDiscovery() {
        nsdManager = (NsdManager) getSystemService(Context.NSD_SERVICE);
        if (nsdManager == null) {
            return;
        }
        // Старый (v1) и новый (v2) протоколы анонсируются разными service type.
        discover("_androidtvremote._tcp");
        discover("_androidtvremote2._tcp");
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
        if (nsdManager != null) {
            for (NsdManager.DiscoveryListener listener : discoveries) {
                try {
                    nsdManager.stopServiceDiscovery(listener);
                } catch (Exception ignored) {
                }
            }
        }
        workers.shutdownNow();
        super.onDestroy();
    }

}
