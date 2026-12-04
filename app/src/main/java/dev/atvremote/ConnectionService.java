/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package dev.atvremote;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.IBinder;
import android.util.Base64;
import android.util.Log;
import dev.atvremote.core.IdentityStore;
import dev.atvremote.core.LegacyTls;
import dev.atvremote.core.PacketCodec;
import dev.atvremote.core.PoloClient;
import dev.atvremote.core.ProtocolLog;
import dev.atvremote.core.RemoteClient;
import java.net.InetAddress;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLSocket;

/** Держит соединение с ТВ; UI только посылает команды и показывает состояние. */
public final class ConnectionService extends Service {
    public interface Callback {
        void onState(String state);
    }

    private static final String TAG = "AtvRemote";
    private static final String CHANNEL = "atv-remote";
    private final IBinder binder = new LocalBinder();
    private final Set<Callback> callbacks = new CopyOnWriteArraySet<>();
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final ProtocolLog log = message -> {
        Log.d(TAG, message);
        ProtocolLogStore.get().log(message);
    };
    private IdentityStore identity;
    private RemoteClient client;
    private Device current;
    private String state = "disconnected";
    private volatile String pendingPin;
    private volatile CountDownLatch pinLatch;
    private volatile boolean pairingActive;
    private int widthDip = 1920;
    private int heightDip = 1080;

    public final class LocalBinder extends android.os.Binder {
        public ConnectionService service() {
            return ConnectionService.this;
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
        startForeground(1, notification());
        loadIdentity();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (manager != null) {
                manager.createNotificationChannel(new NotificationChannel(
                        CHANNEL, "ATV Remote", NotificationManager.IMPORTANCE_LOW));
            }
        }
    }

    private Notification notification() {
        Intent open = new Intent(this, RemoteActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder = new Notification.Builder(this, CHANNEL);
        } else {
            builder = new Notification.Builder(this);
        }
        return builder.setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle("ATV Remote")
                .setContentText(stateText())
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }

    private void updateNotification() {
        ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(1, notification());
    }

    private void loadIdentity() {
        try {
            SharedPreferences prefs = getSharedPreferences("atv-identity", MODE_PRIVATE);
            String saved = prefs.getString("identity", null);
            if (saved != null) {
                identity = IdentityStore.restore(Base64.decode(saved, Base64.DEFAULT));
                return;
            }
            identity = IdentityStore.generate(Build.MANUFACTURER + " " + Build.MODEL);
            prefs.edit().putString("identity",
                    Base64.encodeToString(identity.serialize(), Base64.DEFAULT)).apply();
            log.log("Generated new client identity");
        } catch (Exception e) {
            log.log("Identity error: " + e);
        }
    }

    private void saveIdentity() {
        try {
            getSharedPreferences("atv-identity", MODE_PRIVATE).edit()
                    .putString("identity", Base64.encodeToString(identity.serialize(), Base64.DEFAULT)).apply();
        } catch (Exception e) {
            log.log("Failed to save identity: " + e);
        }
    }

    public void connect(Device device, int width, int height) {
        this.current = device;
        this.widthDip = width;
        this.heightDip = height;
        executor.execute(() -> {
            if (client != null) {
                client.close();
                client = null;
            }
            if (identity == null) {
                loadIdentity();
            }
            try {
                final InetAddress address = InetAddress.getByName(device.host);
                client = new RemoteClient(address, device.port, device.key(), identity, log,
                        new RemoteClient.Listener() {
                            @Override
                            public void onConnected() {
                                setState("connected");
                                client.send(new PacketCodec().configure(
                                        widthDip, heightDip, 8, 240,
                                        Build.MANUFACTURER + " " + Build.MODEL));
                            }

                            @Override
                            public void onDisconnected(String reason) {
                                setState("disconnected: " + reason);
                            }

                            @Override
                            public void onPacket(PacketCodec.Packet packet) {
                                if (packet.type == PacketCodec.MT_CONFIGURE_FAILURE) {
                                    log.log("Configure failed: " + packet.payload.length + " bytes");
                                }
                            }

                            @Override
                            public void onPairingNeeded() {
                                setState("pairing");
                            }

                            @Override
                            public void onError(String message) {
                                log.log("Error: " + message);
                            }
                        });
                setState("connecting");
                client.connectAsync();
            } catch (Exception e) {
                setState("error: " + e.getMessage());
                log.log("Connect failed: " + e);
            }
        });
    }

    /**
     * Сопряжение на порту+1. PIN вводится после того, как ТВ показал код:
     * первый вызов стартует сессию и ждёт код, submitPin() его доставляет.
     */
    public void pair(String initialPin) {
        if (current == null) {
            return;
        }
        pairingActive = true;
        pendingPin = initialPin;
        pinLatch = new CountDownLatch(1);
        if (initialPin != null && !initialPin.isEmpty()) {
            pinLatch.countDown();
        }
        final CountDownLatch latch = pinLatch;
        setState("pairing...");
        executor.execute(() -> {
            SSLSocket socket = null;
            try {
                socket = LegacyTls.connect(InetAddress.getByName(current.host), current.port + 1,
                        identity, true, current.key(), 15000, log);
                PoloClient polo = new PoloClient(socket, "_androidtvremote", "ATV Remote",
                        () -> {
                            try {
                                if (!latch.await(120, TimeUnit.SECONDS)) {
                                    return null;
                                }
                            } catch (InterruptedException e) {
                                return null;
                            }
                            return pendingPin;
                        }, log);
                identity.rememberServer(current.key(), polo.pair());
                saveIdentity();
                setState("paired, reconnecting");
                connect(current, widthDip, heightDip);
            } catch (Exception e) {
                log.log("Pairing failed: " + e);
                setState("pairing failed");
            } finally {
                pairingActive = false;
                if (socket != null) {
                    try {
                        socket.close();
                    } catch (Exception ignored) {
                    }
                }
            }
        });
    }

    public boolean isPairingActive() {
        return pairingActive;
    }

    /** Доставить код с экрана ТВ в уже запущенную сессию сопряжения. */
    public void submitPin(String pin) {
        pendingPin = pin;
        if (pinLatch != null) {
            pinLatch.countDown();
        }
    }

    public void disconnect() {
        executor.execute(() -> {
            if (client != null) {
                client.close();
                client = null;
            }
            setState("disconnected");
        });
    }

    /** Аппаратные кнопки громкости телефона перенаправляются на ТВ. */
    public void sendKeyEvent(int keyCode, int metaState) {
        if (client != null && client.isConnected()) {
            client.sendKeyEvent(keyCode, metaState);
        }
    }

    public void send(byte[] packet) {
        if (client != null && client.isConnected()) {
            client.send(packet);
        }
    }

    public void sendConfigure(int width, int height) {
        this.widthDip = width;
        this.heightDip = height;
        if (client != null && client.isConnected()) {
            client.send(new PacketCodec().configure(width, height, 8, 240,
                    Build.MANUFACTURER + " " + Build.MODEL));
        }
    }

    public String state() {
        return state;
    }

    public String stateText() {
        return "ATV Remote · " + state;
    }

    public String logText() {
        return ProtocolLogStore.get().snapshot();
    }

    public void clearLog() {
        ProtocolLogStore.get().clear();
    }

    public void register(Callback callback) {
        callbacks.add(callback);
        callback.onState(state);
    }

    public void unregister(Callback callback) {
        callbacks.remove(callback);
    }

    private void setState(String value) {
        state = value;
        updateNotification();
        for (Callback callback : callbacks) {
            callback.onState(value);
        }
    }

    @Override
    public void onDestroy() {
        if (client != null) {
            client.close();
        }
        executor.shutdownNow();
        super.onDestroy();
    }
}
