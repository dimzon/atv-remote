/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package dev.atvremote;

import android.Manifest;
import android.app.AlertDialog;
import android.app.ListActivity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;

public final class MainActivity extends ListActivity {
    private DeviceRepository repository;
    private ArrayAdapter<Device> adapter;
    private List<Device> devices = new ArrayList<>();
    private NsdManager nsdManager;
    private NsdManager.DiscoveryListener discovery;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        repository = new DeviceRepository(this);
        refresh();

        ((Button) findViewById(R.id.add)).setOnClickListener(v -> showAddDialog());
        ((Button) findViewById(R.id.log)).setOnClickListener(v -> showLog());
        getListView().setOnItemClickListener((parent, view, position, id) -> {
            Device device = devices.get(position);
            Intent intent = new Intent(this, RemoteActivity.class);
            intent.putExtra("host", device.host);
            intent.putExtra("port", device.port);
            intent.putExtra("name", device.name);
            startActivity(intent);
        });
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
        Intent service = new Intent(this, ConnectionService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(service);
        } else {
            startService(service);
        }
    }

    @Override
    protected void onDestroy() {
        stopDiscovery();
        super.onDestroy();
    }

    private void refresh() {
        devices = repository.all();
        adapter = new ArrayAdapter<Device>(this, android.R.layout.simple_list_item_2,
                android.R.id.text1, devices) {
            @Override
            public View getView(int position, View convertView, android.view.ViewGroup parent) {
                View view = super.getView(position, convertView, parent);
                Device d = devices.get(position);
                ((TextView) view.findViewById(android.R.id.text1)).setText(d.name);
                ((TextView) view.findViewById(android.R.id.text2)).setText(d.host + ":" + d.port);
                return view;
            }
        };
        setListAdapter(adapter);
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
        box.addView(name);
        box.addView(host);
        box.addView(port);
        new AlertDialog.Builder(this)
                .setTitle(R.string.add_tv)
                .setView(box)
                .setPositiveButton("OK", (dialog, which) -> {
                    String h = host.getText().toString().trim();
                    if (h.isEmpty()) {
                        Toast.makeText(this, "Введи IP", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    int p;
                    try {
                        p = Integer.parseInt(port.getText().toString().trim());
                    } catch (NumberFormatException e) {
                        p = 6466;
                    }
                    String n = name.getText().toString().trim();
                    repository.addOrUpdate(new Device(n.isEmpty() ? h : n, h, p));
                    refresh();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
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
        discovery = new NsdManager.DiscoveryListener() {
            @Override
            public void onDiscoveryStarted(String serviceType) {
            }

            @Override
            public void onServiceFound(NsdServiceInfo info) {
                nsdManager.resolveService(info, new NsdManager.ResolveListener() {
                    @Override
                    public void onServiceResolved(NsdServiceInfo resolved) {
                        InetAddress address = resolved.getHost();
                        if (address == null) {
                            return;
                        }
                        String host = address.getHostAddress();
                        Device known = null;
                        for (Device d : devices) {
                            if (d.host.equals(host) && d.port == resolved.getPort()) {
                                known = d;
                                break;
                            }
                        }
                        if (known == null) {
                            repository.addOrUpdate(new Device(resolved.getServiceName(), host,
                                    resolved.getPort()));
                            runOnUiThread(MainActivity.this::refresh);
                        }
                    }

                    @Override
                    public void onResolveFailed(NsdServiceInfo info, int errorCode) {
                    }
                });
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
        try {
            nsdManager.discoverServices("_androidtvremote._tcp", NsdManager.PROTOCOL_DNS_SD, discovery);
        } catch (Exception ignored) {
        }
    }

    private void stopDiscovery() {
        if (nsdManager != null && discovery != null) {
            try {
                nsdManager.stopServiceDiscovery(discovery);
            } catch (Exception ignored) {
            }
        }
    }
}
