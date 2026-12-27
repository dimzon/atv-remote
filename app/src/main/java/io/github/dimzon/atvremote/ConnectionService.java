/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;
import io.github.dimzon.atvremote.bt.AndroidBleHidTransport;
import io.github.dimzon.atvremote.bt.AndroidBtHidTransport;
import io.github.dimzon.atvremote.core.IdentityStore;
import io.github.dimzon.atvremote.core.ProtocolLog;
import io.github.dimzon.atvremote.core.RemoteTV;
import io.github.dimzon.atvremote.core.bt.BtHidTransport;
import io.github.dimzon.atvremote.core.bt.BtProfile;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * Держит {@link RemoteTV} выбранного телевизора. Логика протокола и соединения — в core-protocol;
 * здесь только то, что требует Android: foreground-уведомление, хранение identity, главный поток
 * и микрофон. UI берёт телевизор через {@link #remote()} и вызывает его методы.
 */
public final class ConnectionService extends Service {
    public interface Callback {
        /** Состояние и готовый для показа текст. */
        void onState(RemoteTV.State state, String text);

        /** ТВ открыл микрофон — слушаем. */
        void onVoiceStarted();

        /** Микрофон закрыт. */
        void onVoiceStopped();

        /** Голосовой поиск не удался. */
        void onVoiceFailed(String reason);

        /** Громкость микрофона 0..1 во время прослушивания. */
        void onVoiceLevel(float level);

        /** ТВ просит ввод: на нём активировалось поле ввода (info может быть null). */
        void onShowIme(io.github.dimzon.atvremote.core.ImeInfo info);

        /** Поле ввода на ТВ закрылось. */
        void onHideIme();
    }

    private static final String TAG = "AtvRemote";
    private static final String CHANNEL = "atv-remote";
    public static final String ACTION_DISCONNECT =
            "io.github.dimzon.atvremote.action.DISCONNECT";
    /** Сопряжение ждёт код с экрана ТВ не дольше двух минут. */
    private static final long PIN_TIMEOUT_SECONDS = 120;

    private final IBinder binder = new LocalBinder();
    private final Set<Callback> callbacks = new CopyOnWriteArraySet<>();
    /** recorder трогается только на главном потоке. */
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ProtocolLog log = message -> {
        Log.i(TAG, message);
        ProtocolLogStore.get().log(message);
    };
    // Колбэки записи идут с потока записи: звук уходит ТВ сразу, а UI — через главный поток.
    private final VoiceRecorder recorder = new VoiceRecorder(log, new VoiceRecorder.Listener() {
        @Override
        public void onPacket(byte[] pcm, float level) {
            RemoteTV tv = remote;
            if (tv != null) {
                tv.sendVoice(pcm);
                handler.post(() -> {
                    if (remote == tv && tv.isVoiceActive()) {
                        for (Callback callback : callbacks) {
                            callback.onVoiceLevel(level);
                        }
                    }
                });
            }
        }

        @Override
        public void onRecordStop() {
            // микрофон закончил сам (ошибка) — аккуратно закрываем голосовой поиск
            RemoteTV tv = remote;
            if (tv != null) {
                tv.stopVoiceSearch();
            }
        }

        @Override
        public void onRecordFailed() {
            RemoteTV tv = remote;
            if (tv != null) {
                tv.stopVoiceSearch();
                handler.post(() -> {
                    if (remote == tv) {
                        for (Callback callback : callbacks) {
                            callback.onVoiceFailed(getString(R.string.mic_unavailable));
                        }
                    }
                });
            }
        }
    });
    private IdentityStore identity;
    /** HID-транспорт (только API 28+); null на старых Android. */
    private BtHidTransport btTransport;
    /** BLE HID (HOGP) + ATVV транспорт для Android TV. */
    private AndroidBleHidTransport bleTransport;
    private io.github.dimzon.atvremote.adb.AdbMdnsDiscovery adbMdns;
    /** Порт сопряжения, введённый пользователем явно (0 — брать из mDNS). */
    private volatile int preferredPairingPort;
    /** Меняется на главном потоке, а читается и потоком записи. */
    private volatile RemoteTV remote;
    /** Активное устройство («текущее», галочка в списке). Становится активным только после
     *  успешного CONNECTED — сначала сопряжение, потом подключение, потом активация. */
    private Device current;
    /** Кандидат: подключаемся/сопрягаемся с ним, но активным он станет лишь по CONNECTED. */
    private Device candidate;
    /** Активное устройство на время попытки кандидата: вернуть при отмене/провале. */
    private Device previous;
    private boolean active;
    private RemoteTV.State state = RemoteTV.State.DISCONNECTED;
    private String stateText;

    public final class LocalBinder extends android.os.Binder {
        public ConnectionService service() {
            return ConnectionService.this;
        }
    }

    /** Снимок текущей сессии для UI (без раскрытия внутренних полей сервиса). */
    public SessionSnapshot snapshot() {
        Device device = current;
        boolean paired = device != null && device.paired;
        return new SessionSnapshot(device, state, stateText, reconnectInSecondsOf(), paired);
    }

    private int reconnectInSecondsOf() {
        RemoteTV tv = remote;
        return tv == null ? 0 : tv.reconnectInSeconds();
    }

    /** Телевизор, выбранный сейчас; null — никакой. */
    public RemoteTV remote() {
        return remote;
    }

    /** Активное устройство (становится им только после CONNECTED); null — никакого. */
    public Device activeDevice() {
        return current;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        stateText = getString(R.string.not_connected);
        createChannel();
        startForeground(1, notification());
        loadIdentity();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            btTransport = new AndroidBtHidTransport(this);
        }
        bleTransport = new AndroidBleHidTransport(this);
        adbMdns = new io.github.dimzon.atvremote.adb.AdbMdnsDiscovery(this,
                new io.github.dimzon.atvremote.adb.AdbMdnsDiscovery.Listener() { });
        adbMdns.start();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_DISCONNECT.equals(intent.getAction())) {
            disconnect();
        }
        return START_STICKY;
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (manager != null) {
                manager.createNotificationChannel(new NotificationChannel(
                        CHANNEL, getString(R.string.app_name), NotificationManager.IMPORTANCE_LOW));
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
        String titleText = getString(R.string.app_name);
        if (current != null && current.name != null && !current.name.isEmpty()) {
            titleText = titleText + " · " + current.name;
        }
        builder.setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle(titleText)
                .setContentText(stateText)
                .setContentIntent(pi)
                .setOngoing(true);
        if (current != null) {
            Intent disconnectIntent = new Intent(this, ConnectionService.class);
            disconnectIntent.setAction(ACTION_DISCONNECT);
            PendingIntent disconnectPi = PendingIntent.getService(this, 2, disconnectIntent,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            builder.addAction(android.R.drawable.ic_menu_close_clear_cancel,
                    getString(R.string.disconnect), disconnectPi);
        }
        Intent devicesIntent = new Intent(this, MainActivity.class);
        PendingIntent devicesPi = PendingIntent.getActivity(this, 3, devicesIntent,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        builder.addAction(android.R.drawable.ic_menu_manage,
                getString(R.string.devices_title), devicesPi);
        return builder.build();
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

    /**
     * Подключиться к устройству (и переподключаться при обрывах). Устройство НЕ становится
     * активным сразу: оно кандидат (при необходимости сначала сопрягаемся), активным его
     * сделает CONNECTED; прежнее активное на это время сохраняется в {@link #previous}.
     */
    public void connect(Device device) {
        if (device == null) {
            return;
        }
        previous = current;
        candidate = device;
        handler.post(() -> {
            if (candidate == device) openRemote(device);
        });
    }

    private void openRemote(Device device) {
        recorder.stop();
        RemoteTV old = remote;
        remote = null;
        if (old != null) {
            old.close();
        }
        if (device == null || identity == null) {
            publish(RemoteTV.State.DISCONNECTED, "", 0);
            return;
        }
        final RemoteTV[] me = new RemoteTV[1];
        String protocol = device.protocol == null || device.protocol.isEmpty()
                ? RemoteTV.LEGACY : device.protocol;
        boolean isBle = RemoteTV.BLE.equals(protocol);
        BtHidTransport transport = isBle ? bleTransport.newLink() : btTransport;
        if ((RemoteTV.BT.equals(protocol) || isBle) && transport == null) {
            publish(RemoteTV.State.FAILED, getString(R.string.bt_unsupported), 0);
            return;
        }
        BtProfile btProfile = BtProfile.fromId(device.btProfile);
        RemoteTV created = RemoteTV.create(protocol, device.host, device.port, clientName(),
                identity, log, new RemoteTV.Listener() {
                    /** Колбэки ТВ идут с его потока; от заменённого телевизора — пропускаем. */
                    private void ui(Runnable action) {
                        handler.post(() -> {
                            if (remote == me[0]) {
                                action.run();
                            }
                        });
                    }

                    @Override
                    public void onState(RemoteTV.State state, String detail) {
                        final int seconds = me[0].reconnectInSeconds();
                        ui(() -> {
                            if (state == RemoteTV.State.CONNECTED) {
                                promoteCandidate(); // сопряжение+подключение удались — кандидат активен
                            }
                            publish(state, detail, seconds);
                            if (state == RemoteTV.State.CONNECTED) {
                                rememberDevice();
                            } else if (state == RemoteTV.State.FAILED) {
                                abandonCandidate(); // терминальный отказ: вернуть прежнее активное
                            }
                        });
                    }

                    @Override
                    public void onIdentityChanged() {
                        ui(ConnectionService.this::saveIdentity);
                    }

                    @Override
                    public void onVoiceStarted() {
                        ui(ConnectionService.this::startMicrophone);
                    }

                    @Override
                    public void onVoiceStopped() {
                        ui(() -> {
                            recorder.stop();
                            for (Callback callback : callbacks) {
                                callback.onVoiceStopped();
                            }
                        });
                    }

                    @Override
                    public void onVoiceFailed(String reason) {
                        ui(() -> {
                            for (Callback callback : callbacks) {
                                callback.onVoiceFailed(isBle ? getString(R.string.ble_voice_unavailable) : reason);
                            }
                        });
                    }

                    @Override
                    public void onShowIme(io.github.dimzon.atvremote.core.ImeInfo info) {
                        ui(() -> {
                            for (Callback callback : callbacks) {
                                callback.onShowIme(info);
                            }
                        });
                    }

                    @Override
                    public void onHideIme() {
                        ui(() -> {
                            for (Callback callback : callbacks) {
                                callback.onHideIme();
                            }
                        });
                    }
                }, transport, btProfile);
        me[0] = created;
        remote = created;
        if (active) {
            created.setActive(true);
        }
        created.connect();
    }

    /** Успешное подключение = сопряжение есть: обновляем адрес в базе текущей сети. */
    private void rememberDevice() {
        Device device = current;
        if (device == null) {
            return;
        }
        if (RemoteTV.BT.equals(device.protocol) || RemoteTV.BLE.equals(device.protocol)) {
            // Bluetooth-устройство привязано к MAC, а не к Wi-Fi сети.
            device.networkHash = "";
            if (device.btProfile == null || device.btProfile.isEmpty()) {
                device.btProfile = "android_tv";
            }
            device.paired = true;
            device.lastSeen = System.currentTimeMillis();
            device.source = "bt";
            new DeviceRepository(this).upsert(device);
            LastDeviceStore.set(this, device.uiKey());
            return;
        }
        if (identity == null) {
            return;
        }
        // У ugoos, Cetus, Zank, ADB, DroidMote и tvQA нет TLS-сертификата: fingerprint из пробы.
        if ((!"ugoos".equals(device.protocol) && !"cetus".equals(device.protocol)
                && !"zank".equals(device.protocol) && !"adb".equals(device.protocol)
                && !"droidmote".equals(device.protocol) && !"tvqa".equals(device.protocol))
                || device.fingerprint == null || device.fingerprint.isEmpty()) {
            device.fingerprint = identity.fingerprintFor(device.key());
        }
        device.networkHash = NetworkKey.current(this);
        device.protocol = current.protocol == null || current.protocol.isEmpty()
                ? "v1" : current.protocol;
        device.paired = true;
        device.lastSeen = System.currentTimeMillis();
        device.source = "pair";
        new DeviceRepository(this).upsert(device);
        LastDeviceStore.set(this, device.uiKey());
    }

    /** Ключ ТВ (host:port), к которому сейчас подключаемся; null — nobody не выбран. */
    public String currentKey() {
        Device device = current;
        return device == null ? null : device.key();
    }

    /** Ключ с протоколом — для галочки «текущий ТВ»: v1 и v2 делят host:port. */
    public String currentUiKey() {
        Device device = current;
        return device == null ? null : device.uiKey();
    }

    /** Ключ устройства, с которым сервис сейчас работает (кандидат или активное): экран пульта
     *  по нему решает, не перезапускать ли уже идущее подключение/сопряжение. */
    public String targetUiKey() {
        Device device = candidate != null ? candidate : current;
        return device == null ? null : device.uiKey();
    }

    /** Кандидат успешно сопряжён и подключён: становится активным, прежнее активное забыто. */
    private void promoteCandidate() {
        if (candidate != null) {
            current = candidate;
            candidate = null;
            previous = null;
        }
    }

    /** Попытка с кандидатом отменена/провалена: кандидат снят, прежнее активное возвращаем
     *  (переподключением); если активного не было — просто закрываем связь. Идемпотентно. */
    private void abandonCandidate() {
        if (candidate == null) {
            return;
        }
        candidate = null;
        current = previous;
        previous = null;
        handler.post(this::restoreRemote);
    }

    private void restoreRemote() {
        if (candidate != null) {
            return; // уже стартовала новая попытка — восстановление не нужно
        }
        Device device = current;
        if (device != null && identity != null) {
            openRemote(device);
            return;
        }
        RemoteTV old = remote;
        remote = null;
        if (old != null) {
            old.close();
        }
        publish(RemoteTV.State.DISCONNECTED, "", 0);
    }

    public void disconnect() {
        current = null;
        candidate = null;
        previous = null;
        handler.post(() -> {
            recorder.stop();
            RemoteTV old = remote;
            remote = null;
            if (old != null) {
                old.disconnect();
            }
            publish(RemoteTV.State.DISCONNECTED, "", 0);
        });
    }

    /**
     * Экран пульта на переднем плане. Активному пульту соединение держат (ТВ включает свой IME
     * и чаще пингует), неактивному — не будят сеть; вернувшись на экран, пульт подключится снова.
     */
    public void setActive(boolean value) {
        active = value;
        RemoteTV tv = remote;
        if (tv != null) {
            tv.setActive(value);
        }
    }

    /**
     * Сопряжение. PIN вводится после того, как ТВ показал код: первый вызов стартует сессию
     * и ждёт код, submitPin() его доставляет. Владеет кодом ядро ({@link RemoteTV#submitPairingPin}),
     * так что доставка не зависит от того, сколько раз сессия перезапускалась. Код на экране ТВ
     * должен оставаться на экране до ввода: сервис ТВ отменяет сессию (generic 400), как только
     * диалог уходит с переднего плана.
     */
    public void pair(String initialPin) {
        RemoteTV tv = remote;
        if (tv == null) {
            return;
        }
        Device target = candidate != null ? candidate : current;
        boolean adb = target != null && RemoteTV.ADB.equals(target.protocol);
        RemoteTV.PinSupplier pinSupplier = (initialPin != null && !initialPin.isEmpty())
                ? () -> initialPin : () -> tv.awaitPairingPin(PIN_TIMEOUT_SECONDS * 1000);
        if (adb) {
            String host = target.host;
            tv.startPairing(pinSupplier, () -> {
                int explicit = preferredPairingPort;
                if (explicit > 0) {
                    return explicit;
                }
                return io.github.dimzon.atvremote.adb.AdbMdnsDiscovery.findPairingPort(host);
            });
            return;
        }
        if (initialPin != null && !initialPin.isEmpty()) {
            tv.startPairing(() -> initialPin);
        } else {
            tv.startPairing(() -> tv.awaitPairingPin(PIN_TIMEOUT_SECONDS * 1000));
        }
    }

    /** Задать явный pairing-порт (0 — сбросить и искать по mDNS). */
    public void setPairingPort(int port) {
        preferredPairingPort = Math.max(0, port);
    }

    /** Доставить код с экрана ТВ в уже запущенную сессию сопряжения. */
    public void submitPin(String pin) {
        RemoteTV tv = remote;
        if (tv != null) {
            tv.submitPairingPin(pin);
        }
    }

    public boolean isPairingActive() {
        RemoteTV tv = remote;
        return tv != null && tv.state() == RemoteTV.State.PAIRING;
    }

    /** Сопряжение идёт или вот-вот начнётся: в это время ничего не сканируем. */
    public boolean isPairing() {
        RemoteTV tv = remote;
        return tv != null && (tv.state() == RemoteTV.State.PAIRING
                || tv.state() == RemoteTV.State.PAIRING_REQUIRED);
    }

    /** Отмена сопряжения кандидата: прерываем сессию и возвращаем прежнее активное устройство
     *  (кандидат активным так и не стал — сначала сопряжение, потом подключение, потом активное). */
    public void cancelPairing() {
        if (candidate == null) {
            return;
        }
        RemoteTV tv = remote;
        if (tv != null) {
            tv.disconnect();
        }
        abandonCandidate();
    }

    public void register(Callback callback) {
        callbacks.add(callback);
        callback.onState(state, stateText);
    }

    public void unregister(Callback callback) {
        callbacks.remove(callback);
    }

    /** ТВ открыл наш микрофон: включаем запись и шлём ему звук, пока он не закроет его сам. */
    private void startMicrophone() {
        RemoteTV tv = remote;
        if (tv == null) {
            return;
        }
        boolean granted = checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
        if (!granted || !recorder.start(tv.voiceFormat())) {
            tv.stopVoiceSearch();
            for (Callback callback : callbacks) {
                callback.onVoiceFailed(getString(R.string.mic_unavailable));
            }
            return;
        }
        for (Callback callback : callbacks) {
            callback.onVoiceStarted();
        }
    }

    private void publish(RemoteTV.State value, String detail, int reconnectInSeconds) {
        state = value;
        stateText = textOf(value, detail, reconnectInSeconds);
        updateNotification();
        for (Callback callback : callbacks) {
            callback.onState(value, stateText);
        }
    }

    private String textOf(RemoteTV.State value, String detail, int reconnectInSeconds) {
        switch (value) {
            case CONNECTING:
                return getString(R.string.state_connecting);
            case PAIRING_REQUIRED:
                return getString(R.string.state_pairing_required);
            case PAIRING:
                return getString(R.string.state_pairing);
            case CONNECTED:
                return getString(R.string.state_connected);
            case RECONNECTING:
                return getString(R.string.state_reconnecting, reconnectInSeconds, detail);
            case CONNECTION_LOST:
                return getString(R.string.state_connection_lost, detail);
            case FAILED:
                return getString(R.string.state_failed, detail);
            default:
                return getString(R.string.not_connected);
        }
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (adbMdns != null) {
            adbMdns.stop();
        }
        recorder.stop();
        RemoteTV tv = remote;
        remote = null;
        if (tv != null) {
            tv.close();
        }
        releaseBtTransport();
        if (bleTransport != null) {
            bleTransport.release();
        }
        super.onDestroy();
    }

    private void releaseBtTransport() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            BtHidTransport transport = btTransport;
            if (transport instanceof AndroidBtHidTransport) {
                ((AndroidBtHidTransport) transport).release();
            }
        }
        btTransport = null;
    }
}
