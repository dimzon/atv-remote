/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.adb;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Handler;
import android.os.Looper;
import java.net.InetAddress;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.HashMap;

/**
 * Переиспользуемый mDNS-поиск устройств wireless debugging (Android 11+):
 * - {@code _adb-tls-connect._tcp} — порты подключения по STLS (модель из TXT name);
 * - {@code _adb-tls-pairing._tcp} — временные порты сопряжения (живут, пока на экране код).
 *
 * <p>Используют список устройств (MainActivity), мастер добавления ТВ (AddTvActivity)
 * и драйвер ИК-излучателя «телефон с ИК по ADB». Колбэки приходят на главный поток.
 */
public final class AdbMdnsDiscovery {
    public static final String CONNECT_TYPE = "_adb-tls-connect._tcp";
    public static final String PAIRING_TYPE = "_adb-tls-pairing._tcp";

    public static final class Endpoint {
        public final String host;
        public final int port;
        public final String name;
        public final boolean pairing;

        Endpoint(String host, int port, String name, boolean pairing) {
            this.host = host;
            this.port = port;
            this.name = name == null || name.isEmpty() ? host : name;
            this.pairing = pairing;
        }
    }

    public interface Listener {
        /** Найден (или обновлён) эндпойнт подключения. */
        default void onConnectService(Endpoint endpoint) {
        }

        /** Найден (или обновлён) эндпойнт сопряжения (открыто окно кода). */
        default void onPairingService(Endpoint endpoint) {
        }

        default void onServicesChanged() {
        }
    }

    private final Context context;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Listener listener;
    private NsdManager nsd;
    private final List<NsdManager.DiscoveryListener> listeners = new ArrayList<>();
    private final ArrayDeque<NsdServiceInfo> resolveQueue = new ArrayDeque<>();
    private boolean resolving;
    private boolean running;
    private String resolvingType;

    /** Кэш последних разрешённых эндпойнтов по ключу host:port (в памяти процесса). */
    private static final Map<String, Endpoint> LAST_CONNECT = new HashMap<>();
    private static final Map<String, Endpoint> LAST_PAIRING = new HashMap<>();

    public AdbMdnsDiscovery(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    public void start() {
        if (running) {
            return;
        }
        nsd = (NsdManager) context.getSystemService(Context.NSD_SERVICE);
        if (nsd == null) {
            return;
        }
        running = true;
        startDiscovery(CONNECT_TYPE);
        startDiscovery(PAIRING_TYPE);
    }

    public void stop() {
        running = false;
        for (NsdManager.DiscoveryListener l : listeners) {
            try {
                if (nsd != null) {
                    nsd.stopServiceDiscovery(l);
                }
            } catch (Exception ignored) {
            }
        }
        listeners.clear();
        synchronized (resolveQueue) {
            resolveQueue.clear();
        }
    }

    private void startDiscovery(String serviceType) {
        NsdManager.DiscoveryListener l = new NsdManager.DiscoveryListener() {
            @Override public void onDiscoveryStarted(String type) { }

            @Override public void onServiceFound(NsdServiceInfo info) {
                synchronized (resolveQueue) {
                    resolveQueue.offer(info);
                    drainResolveQueue();
                }
            }

            @Override public void onServiceLost(NsdServiceInfo info) {
                synchronized (LAST_CONNECT) {
                    LAST_CONNECT.remove(info.getServiceName());
                }
                synchronized (LAST_PAIRING) {
                    LAST_PAIRING.remove(info.getServiceName());
                }
                ui.post(() -> {
                    if (listener != null) {
                        listener.onServicesChanged();
                    }
                });
            }

            @Override public void onDiscoveryStopped(String type) { }
            @Override public void onStartDiscoveryFailed(String type, int error) { }
            @Override public void onStopDiscoveryFailed(String type, int error) { }
        };
        listeners.add(l);
        try {
            nsd.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, l);
        } catch (Exception ignored) {
        }
    }

    private void drainResolveQueue() {
        final NsdServiceInfo info;
        synchronized (resolveQueue) {
            if (resolving || resolveQueue.isEmpty() || !running || nsd == null) {
                return;
            }
            info = resolveQueue.poll();
            resolving = true;
            resolvingType = info.getServiceType();
        }
        try {
            nsd.resolveService(info, new NsdManager.ResolveListener() {
                @Override public void onResolveFailed(NsdServiceInfo failed, int errorCode) {
                    finishResolve(null, resolvingType);
                }

                @Override public void onServiceResolved(NsdServiceInfo resolved) {
                    String type = resolved.getServiceType();
                    finishResolve(resolved, type != null ? type : resolvingType);
                }
            });
        } catch (Exception e) {
            finishResolve(null, resolvingType);
        }
    }

    private void finishResolve(NsdServiceInfo resolved, String serviceType) {
        synchronized (resolveQueue) {
            resolving = false;
        }
        if (resolved != null) {
            InetAddress addr = resolved.getHost();
            String serviceName = resolved.getServiceName();
            if (addr != null) {
                String host = addr.getHostAddress();
                int port = resolved.getPort();
                String model = txtModel(resolved);
                boolean pairing = serviceType != null && serviceType.contains("pairing");
                Endpoint ep = new Endpoint(host, port, model, pairing);
                if (pairing) {
                    synchronized (LAST_PAIRING) {
                        LAST_PAIRING.put(ep.host + ":" + ep.port, ep);
                    }
                    if (listener != null) {
                        ui.post(() -> {
                            listener.onPairingService(ep);
                            listener.onServicesChanged();
                        });
                    }
                } else {
                    synchronized (LAST_CONNECT) {
                        LAST_CONNECT.put(ep.host + ":" + ep.port, ep);
                    }
                    if (listener != null) {
                        ui.post(() -> {
                            listener.onConnectService(ep);
                            listener.onServicesChanged();
                        });
                    }
                }
            }
        }
        synchronized (resolveQueue) {
            drainResolveQueue();
        }
    }

    private static String txtModel(NsdServiceInfo info) {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 21) {
                Map<String, byte[]> attrs = info.getAttributes();
                if (attrs != null && attrs.containsKey("name")) {
                    return new String(attrs.get("name"), java.nio.charset.StandardCharsets.UTF_8);
                }
            }
        } catch (Exception ignored) {
        }
        return info.getServiceName();
    }

    /** Все последние разрешённые эндпойнты сопряжения (для подстановки в UI). */
    public static List<Endpoint> recentPairingEndpoints() {
        synchronized (LAST_PAIRING) {
            return new ArrayList<>(LAST_PAIRING.values());
        }
    }

    /** Последний подходящий порт сопряжения для host (0, если окно кода не открыто). */
    public static int findPairingPort(String host) {
        synchronized (LAST_PAIRING) {
            if (host != null) {
                for (Endpoint ep : LAST_PAIRING.values()) {
                    if (host.equals(ep.host)) {
                        return ep.port;
                    }
                }
            }
            for (Endpoint ep : LAST_PAIRING.values()) {
                return ep.port;
            }
            return 0;
        }
    }

    /** Последний порт подключения STLS для host (0, если неизвестен). */
    public static int findConnectPort(String host) {
        synchronized (LAST_CONNECT) {
            for (Endpoint ep : LAST_CONNECT.values()) {
                if (host != null && host.equals(ep.host)) {
                    return ep.port;
                }
            }
            return 0;
        }
    }
}
