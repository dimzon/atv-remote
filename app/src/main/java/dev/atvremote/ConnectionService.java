/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package dev.atvremote;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;
import dev.atvremote.core.IdentityStore;
import dev.atvremote.core.LegacyTls;
import dev.atvremote.core.PacketCodec;
import dev.atvremote.core.PoloClient;
import dev.atvremote.core.ProtocolLog;
import dev.atvremote.core.RemoteClient;
import java.net.InetAddress;
import java.nio.ByteBuffer;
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
    private static final long RECONNECT_MAX_MS = 10000;
    private final IBinder binder = new LocalBinder();
    private final Set<Callback> callbacks = new CopyOnWriteArraySet<>();
    private final Handler handler = new Handler(Looper.getMainLooper());
    /** Сопряжение идёт на своём потоке: сессия ждёт код с экрана ТВ до двух минут. */
    private final ExecutorService pairingExecutor = Executors.newSingleThreadExecutor();
    private final ProtocolLog log = message -> {
        Log.d(TAG, message);
        ProtocolLogStore.get().log(message);
    };
    private final Runnable reconnectTask = this::openClient;
    private IdentityStore identity;
    private RemoteClient client;
    private Device current;
    private String state = "disconnected";
    private int reconnectAttempt;
    private volatile String pendingPin;
    private volatile CountDownLatch pinLatch;
    private volatile boolean pairingActive;
    private boolean interactive;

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
                .setContentText(state)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }

    private void updateNotification() {
        ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(1, notification());
    }

    /** Имя, которое ТВ показывает в диалоге сопряжения (как в оригинале: Manufacturer Model). */
    private String clientName() {
        return Build.MANUFACTURER + " " + Build.MODEL;
    }

    private void loadIdentity() {
        try {
            SharedPreferences prefs = getSharedPreferences("atv-identity", MODE_PRIVATE);
            String saved = prefs.getString("identity", null);
            if (saved != null) {
                identity = IdentityStore.restore(Base64.decode(saved, Base64.DEFAULT));
                return;
            }
            identity = IdentityStore.generate(clientName());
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

    /** Подключиться к ТВ (и переподключаться при обрывах, пока не выбран другой). */
    public void connect(Device device) {
        current = device;
        reconnectAttempt = 0;
        handler.post(this::openClient);
    }

    private void openClient() {
        closeClient();
        final Device device = current;
        if (device == null || identity == null) {
            return;
        }
        try {
            final RemoteClient[] me = new RemoteClient[1];
            RemoteClient created = new RemoteClient(InetAddress.getByName(device.host), device.port,
                    device.key(), identity, log, new RemoteClient.Listener() {
                // Колбэки закрытого/заменённого клиента игнорируем.
                private boolean stale() {
                    return me[0] != client;
                }

                @Override
                public void onConnected() {
                    handler.post(() -> {
                        if (stale()) {
                            return;
                        }
                        setState("configuring");
                        me[0].send(new PacketCodec().configureVirtualRemote(clientName()));
                    });
                }

                @Override
                public void onDisconnected(String reason) {
                    handler.post(() -> {
                        if (stale()) {
                            return;
                        }
                        client = null;
                        if (!"closed".equals(reason)) {
                            scheduleReconnect(reason);
                        }
                    });
                }

                @Override
                public void onPacket(PacketCodec.Packet packet) {
                    handler.post(() -> {
                        if (stale()) {
                            return;
                        }
                        if (packet.type == PacketCodec.MT_CONFIGURE_SUCCESS) {
                            reconnectAttempt = 0;
                            setState("connected");
                        } else if (packet.type == PacketCodec.MT_CONFIGURE_FAILURE) {
                            // 1 — размер вне 1..10000, 2 — inputMode вне 0..3, 4 — maxPointers вне 1..32
                            int reason = packet.payload.length >= 4
                                    ? ByteBuffer.wrap(packet.payload).getInt() : -1;
                            log.log("Configure failed, reason=" + reason);
                            setState("error: TV refused configuration (reason " + reason + ")");
                        }
                    });
                }

                @Override
                public void onPairingNeeded() {
                    handler.post(() -> {
                        if (stale()) {
                            return;
                        }
                        client = null;
                        setState("pairing");
                    });
                }

                @Override
                public void onError(String message) {
                    log.log("Error: " + message);
                }
            });
            me[0] = created;
            client = created;
            if (interactive) {
                created.setInteractive(true);
            }
            setState(reconnectAttempt == 0 ? "connecting" : "reconnecting");
            created.connectAsync();
        } catch (Exception e) {
            setState("error: " + e.getMessage());
            log.log("Connect failed: " + e);
        }
    }

    private void closeClient() {
        handler.removeCallbacks(reconnectTask);
        RemoteClient old = client;
        client = null;
        if (old != null) {
            old.close();
        }
    }

    private void scheduleReconnect(String reason) {
        if (current == null) {
            return;
        }
        if (!interactive) {
            // Экран пульта не на переднем плане: не будим радио циклом попыток —
            // соединение восстановит setInteractive(true) при возвращении к пульту.
            setState("connection lost: " + reason);
            return;
        }
        long delay = Math.min(1000L << Math.min(reconnectAttempt, 4), RECONNECT_MAX_MS);
        reconnectAttempt++;
        setState("reconnecting in " + (delay / 1000) + " s: " + reason);
        handler.postDelayed(reconnectTask, delay);
    }

    /** Ключ ТВ (host:port), к которому сейчас подключаемся; null — никто не выбран. */
    public String currentKey() {
        Device device = current;
        return device == null ? null : device.key();
    }

    public void disconnect() {
        current = null;
        handler.post(() -> {
            closeClient();
            setState("disconnected");
        });
    }

    /**
     * Экран пульта на переднем плане: ТВ начинает пинговать нас каждые ~5 с и включает свой IME.
     * Если соединение потеряно в фоне, возвращение на экран пульта подключает заново.
     */
    public void setInteractive(boolean value) {
        interactive = value;
        RemoteClient c = client;
        if (c == null) {
            if (value && current != null && !pairingActive) {
                handler.removeCallbacks(reconnectTask); // отложенное переподключение больше не нужно
                handler.post(this::openClient);
            }
        } else if (c.isConnected()) {
            c.setInteractive(value);
        }
    }

    /**
     * Сопряжение на порту+1. PIN вводится после того, как ТВ показал код:
     * первый вызов стартует сессию и ждёт код, submitPin() его доставляет.
     * Код на экране ТВ должен оставаться на экране до ввода: сервис ТВ отменяет сессию
     * (generic 400), как только диалог с кодом уходит с переднего плана.
     */
    public void pair(String initialPin) {
        final Device device = current;
        if (device == null) {
            return;
        }
        pairingActive = true;
        pendingPin = initialPin;
        pinLatch = new CountDownLatch(1);
        if (initialPin != null && !initialPin.isEmpty()) {
            pinLatch.countDown();
        }
        final CountDownLatch latch = pinLatch;
        handler.post(this::closeClient);
        setState("pairing...");
        pairingExecutor.execute(() -> {
            SSLSocket socket = null;
            try {
                socket = LegacyTls.connect(InetAddress.getByName(device.host), device.port + 1,
                        identity, true, device.key(), 15000, log);
                PoloClient polo = new PoloClient(socket, device.name, clientName(),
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
                identity.rememberServer(device.key(), polo.pair());
                saveIdentity();
                setState("paired, connecting");
                handler.post(this::openClient);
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

    /** Полное нажатие кнопки на ТВ: KEYEVENT DOWN, затем UP. */
    public void pressKey(int keyCode) {
        RemoteClient c = client;
        if (c != null && c.isConnected()) {
            c.pressKey(keyCode);
        }
    }

    /** Громкость телефона: DOWN и UP уходят на ТВ как есть (action 0/1, как в оригинале). */
    public void sendKeyEvent(int action, int keyCode) {
        RemoteClient c = client;
        if (c != null && c.isConnected()) {
            c.sendKeyEvent(action, keyCode);
        }
    }

    public void send(byte[] packet) {
        RemoteClient c = client;
        if (c != null && c.isConnected()) {
            c.send(packet);
        }
    }

    public String state() {
        return state;
    }

    public void register(Callback callback) {
        callbacks.add(callback);
        callback.onState(state);
    }

    public void unregister(Callback callback) {
        callbacks.remove(callback);
    }

    private void setState(String value) {
        handler.post(() -> {
            state = value;
            updateNotification();
            for (Callback callback : callbacks) {
                callback.onState(value);
            }
        });
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        RemoteClient c = client;
        client = null;
        if (c != null) {
            c.close();
        }
        pairingExecutor.shutdownNow();
        super.onDestroy();
    }
}
