/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.bt;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattServer;
import android.bluetooth.BluetoothGattServerCallback;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.BluetoothStatusCodes;
import android.bluetooth.le.AdvertiseCallback;
import android.bluetooth.le.AdvertiseData;
import android.bluetooth.le.AdvertiseSettings;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.os.SystemClock;
import android.util.Log;
import io.github.dimzon.atvremote.R;
import io.github.dimzon.atvremote.core.bt.AtvvProtocol;
import io.github.dimzon.atvremote.core.bt.AtvvStream;
import io.github.dimzon.atvremote.core.bt.BtHidTransport;
import io.github.dimzon.atvremote.core.bt.BtHidTransport.Callback;
import io.github.dimzon.atvremote.core.bt.BtHidTransport.VoiceCallback;
import io.github.dimzon.atvremote.core.bt.HidBinding;
import io.github.dimzon.atvremote.core.bt.HidEncoder;
import io.github.dimzon.atvremote.core.bt.HidReportMap;
import io.github.dimzon.atvremote.core.bt.HidUsages;
import io.github.dimzon.atvremote.core.bt.RfcommVoice;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Locale;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * Google ATVV поверх GATT. В режиме BLE здесь же передаём HID-репорты (HOGP);
 * в режиме BR/EDR ввод идёт отдельным профилем Classic HID.
 */
public final class AndroidBleHidTransport {
    private static final String TAG = "AtvBle";
    private static final UUID HID_SERVICE = UUID.fromString("00001812-0000-1000-8000-00805f9b34fb");
    private static final UUID HID_INFO = UUID.fromString("00002a4a-0000-1000-8000-00805f9b34fb");
    private static final UUID REPORT_MAP = UUID.fromString("00002a4b-0000-1000-8000-00805f9b34fb");
    private static final UUID HID_CONTROL_POINT = UUID.fromString("00002a4c-0000-1000-8000-00805f9b34fb");
    private static final UUID REPORT = UUID.fromString("00002a4d-0000-1000-8000-00805f9b34fb");
    private static final UUID PROTOCOL_MODE = UUID.fromString("00002a4e-0000-1000-8000-00805f9b34fb");
    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    private static final UUID REPORT_REFERENCE = UUID.fromString("00002908-0000-1000-8000-00805f9b34fb");
    private static final UUID DIS_SERVICE = UUID.fromString("0000180a-0000-1000-8000-00805f9b34fb");
    private static final UUID DIS_PNP_ID = UUID.fromString("00002a50-0000-1000-8000-00805f9b34fb");
    private static final UUID DIS_MANUFACTURER = UUID.fromString("00002a29-0000-1000-8000-00805f9b34fb");
    private static final UUID DIS_MODEL = UUID.fromString("00002a24-0000-1000-8000-00805f9b34fb");
    private static final UUID DIS_FIRMWARE = UUID.fromString("00002a26-0000-1000-8000-00805f9b34fb");

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final BluetoothAdapter adapter;
    private final AtvvStream stream = new AtvvStream(this::enqueueCtl, this::enqueueAudioFrame,
            this::launchAssistant);
    private final ArrayDeque<BooleanSupplier> servicesToAdd = new ArrayDeque<>();
    private final ArrayDeque<Notification> notifyQueue = new ArrayDeque<>();
    private final ArrayDeque<Notification> audioQueue = new ArrayDeque<>();
    private final Runnable capsTimeout = () -> {
        reportMapComplete = true;
        releasePendingCaps();
    };
    private final Runnable pump = this::pumpNotifications;
    private final Runnable registerDeviceInfo = this::addNextService;
    private final Runnable priorityRequest = this::requestHighPriorityConnection;
    private final Runnable notifyTimeout = () -> linkLost(R.string.bt_reason_disconnected);
    private final Runnable releaseAssist = () -> sendReport(HidReportMap.REPORT_ID_CONSUMER,
            HidBinding.consumer(HidUsages.CONSUMER_VOICE_COMMAND).up());

    private volatile Link owner;
    private Callback callback;
    private String targetAddress = "";
    private ServerCallback gattCallback;
    private BluetoothGattServer gattServer;
    private BluetoothLeAdvertiser advertiser;
    private volatile BluetoothDevice connectedDevice;
    // Только живой GATT этого сервера: при переключении HID служба Google держит BR/EDR.
    private BluetoothDevice parkedClassic;
    private boolean ctlSubscribed;
    private boolean audioSubscribed;
    private boolean cccdWritten;
    private boolean capsSent;
    private volatile boolean voiceReady;
    private int mtu = 23;
    private boolean serverStarted;
    private boolean retainedLink;
    private boolean watchingAdapter;
    private boolean ready;
    private boolean pendingCaps;
    private boolean reportMapComplete;
    private BluetoothGatt priorityProbe;
    private final BroadcastReceiver adapterState = new BroadcastReceiver() {
        @Override public void onReceive(Context ignored, Intent intent) {
            if (BluetoothDevice.ACTION_BOND_STATE_CHANGED.equals(intent.getAction())) {
                BluetoothDevice device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                if (device != null && targetMatches(device.getAddress()) && isClassic()
                        && intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1) == BluetoothDevice.BOND_BONDED
                        && serverStarted && !ready) {
                    owner.startHid();
                }
                return;
            }
            int state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1);
            if (state == BluetoothAdapter.STATE_TURNING_OFF || state == BluetoothAdapter.STATE_OFF) {
                linkLost(R.string.bt_err_bluetooth_off);
                closeServer();
            }
        }
    };

    private BluetoothGattCharacteristic txChar;
    private BluetoothGattCharacteristic audioChar;
    private BluetoothGattCharacteristic ctlChar;
    private BluetoothGattCharacteristic reportKeyboard;
    private BluetoothGattCharacteristic reportConsumer;
    private BluetoothGattCharacteristic reportMouse;
    private BluetoothGattCharacteristic protocolModeChar;
    private final byte[] hidInfoValue = new byte[]{0x11, 0x01, 0x00, 0x02};
    private byte[] protocolModeValue = new byte[]{0x01};

    public AndroidBleHidTransport(Context context) {
        this.context = context.getApplicationContext();
        BluetoothManager manager =
                (BluetoothManager) this.context.getSystemService(Context.BLUETOOTH_SERVICE);
        this.adapter = manager == null ? null : manager.getAdapter();
    }

    /** Один сервер на сервис, отдельный владелец для каждого RemoteTV. Старый close() асинхронен. */
    public BtHidTransport newLink(BtHidTransport classic) {
        if (owner != null) detach();
        owner = new Link(classic);
        return owner;
    }

    private boolean isClassic() {
        return owner != null && owner.classic != null;
    }

    private final class Link implements BtHidTransport {
        private final BtHidTransport classic;
        private VoiceCallback voiceCallback;

        Link(BtHidTransport classic) {
            this.classic = classic;
        }

        private void startHid() {
            Callback current = callback;
            classic.connect(targetAddress, new Callback() {
                @Override public void onConnected() {
                    if (owner != Link.this || current != callback || ready) return;
                    ready = true;
                    current.onConnected();
                }

                @Override public void onDisconnected(String reason) {
                    if (owner != Link.this || current != callback) return;
                    ready = false;
                    onMicClose(false);
                    current.onDisconnected(reason);
                }

                @Override public void onFailed(String reason) {
                    if (owner == Link.this && current == callback) fail(reason);
                }
            });
        }

        @Override public boolean supportsVoice() { return true; }

        @Override public RfcommVoice.Socket voiceSocket() {
            return owner == this && classic != null ? classic.voiceSocket() : null;
        }

        @Override public void setVoiceCallback(VoiceCallback cb) { voiceCallback = cb; }

        @Override public boolean connect(String address, Callback cb) {
            String mac = address == null ? "" : address.trim().toUpperCase(Locale.ROOT);
            if (!BluetoothAdapter.checkBluetoothAddress(mac) || owner != this) return false;
            main.post(() -> {
                if (owner == this) doConnect(mac, cb);
            });
            return true;
        }

        @Override public void disconnect() {
            main.post(() -> {
                if (owner == this) detach();
            });
        }

        private boolean onLink(Runnable action) {
            BluetoothDevice peer = connectedDevice;
            if (owner != this || peer == null) return false;
            return main.post(() -> {
                if (owner == this && connectedDevice == peer) action.run();
            });
        }

        @Override public boolean sendReport(int reportId, byte[] data) {
            if (data == null) return false;
            if (classic != null) return owner == this && classic.sendReport(reportId, data);
            byte[] copy = data.clone();
            return onLink(() -> AndroidBleHidTransport.this.sendReport(reportId, copy));
        }

        @Override public boolean requestVoice() {
            return voiceReady && onLink(() -> {
                if (!voiceReady) {
                    if (voiceCallback != null) voiceCallback.onVoiceClosed();
                    return;
                }
                stream.request();
            });
        }

        @Override public boolean sendVoicePcm(byte[] pcm) {
            return pcm != null && onLink(() -> stream.write(pcm));
        }

        @Override public void finishVoice() {
            onLink(() -> {
                stream.finish();
                pumpNotifications();
            });
        }
    }

    public void release() {
        detach();
        owner = null;
        closeServer();
        if (watchingAdapter) {
            context.unregisterReceiver(adapterState);
            watchingAdapter = false;
        }
    }

    private void doConnect(String mac, Callback cb) {
        callback = cb;
        targetAddress = mac;
        if (adapter == null) {
            fail(context.getString(R.string.bt_err_unavailable));
            return;
        }
        if (!BluetoothSupport.hasConnectPermission(context)
                || !BluetoothSupport.hasAdvertisePermission(context)) {
            fail(context.getString(R.string.bt_err_permission));
            return;
        }
        if (!adapter.isEnabled()) {
            linkLost(R.string.bt_err_bluetooth_off);
            closeServer();
            return;
        }
        if (isClassic() && serverStarted) {
            if (parkedClassic != null && targetMatches(parkedClassic.getAddress())) {
                attachClassic(parkedClassic);
                parkedClassic = null;
                if (isBonded()) {
                    restoreSubscriptions();
                    capsSent = true;
                    updateVoiceReady();
                }
            }
            owner.startHid();
            return;
        }
        if (connectedDevice != null && targetMatches(connectedDevice.getAddress())) {
            if (ready) cb.onConnected();
            return;
        }
        if (gattServer == null) {
            if (!startGattServer()) {
                return;
            }
        } else if (serverStarted && advertiseCallback == null) {
            startAdvertising();
        }
    }

    private boolean targetMatches(String address) {
        return callback != null && targetAddress.equalsIgnoreCase(address);
    }

    private boolean startGattServer() {
        BluetoothManager manager =
                (BluetoothManager) context.getSystemService(Context.BLUETOOTH_SERVICE);
        if (manager == null) {
            fail(context.getString(R.string.bt_err_unavailable));
            return false;
        }
        BluetoothGattServer server;
        gattCallback = new ServerCallback();
        try {
            server = manager.openGattServer(context, gattCallback);
        } catch (SecurityException e) {
            fail(context.getString(R.string.bt_err_permission));
            return false;
        }
        if (server == null) {
            fail(context.getString(R.string.bt_err_connect_failed));
            return false;
        }
        gattServer = server;
        if (!watchingAdapter) {
            IntentFilter filter = new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED);
            filter.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(adapterState, filter, Context.RECEIVER_EXPORTED);
            } else {
                context.registerReceiver(adapterState, filter);
            }
            watchingAdapter = true;
        }
        Log.i(TAG, "openGattServer ok");
        serverStarted = false;
        servicesToAdd.clear();
        servicesToAdd.add(buildHidService());
        servicesToAdd.add(buildAtvvService());
        servicesToAdd.add(buildDeviceInfoService());
        addNextService();
        return true;
    }

    private void addNextService() {
        BluetoothGattServer server = gattServer;
        if (server == null) {
            return;
        }
        BooleanSupplier next = servicesToAdd.poll();
        if (next == null) {
            serverStarted = true;
            Log.i(TAG, "GATT ready, ATVV TX handle=" + txChar.getInstanceId());
            if (isClassic() && callback != null) owner.startHid();
            if (connectedDevice != null) {
                markReady();
                releasePendingCaps();
            } else if (callback != null && !isClassic()) {
                startAdvertising();
            }
            return;
        }
        if (!next.getAsBoolean()) {
            Log.w(TAG, "addService returned false");
            fail(context.getString(R.string.bt_err_connect_failed));
        }
    }

    private BooleanSupplier buildHidService() {
        return () -> {
            try {
                BluetoothGattService service =
                        new BluetoothGattService(HID_SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY);

                BluetoothGattCharacteristic info = new BluetoothGattCharacteristic(
                        HID_INFO,
                        BluetoothGattCharacteristic.PROPERTY_READ,
                        BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED);
                info.setValue(hidInfoValue);
                service.addCharacteristic(info);

                BluetoothGattCharacteristic map = new BluetoothGattCharacteristic(
                        REPORT_MAP,
                        BluetoothGattCharacteristic.PROPERTY_READ,
                        BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED);
                map.setValue(HidReportMap.DESCRIPTOR);
                service.addCharacteristic(map);

                BluetoothGattCharacteristic control = new BluetoothGattCharacteristic(
                        HID_CONTROL_POINT,
                        BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
                        BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED);
                service.addCharacteristic(control);

                protocolModeChar = new BluetoothGattCharacteristic(
                        PROTOCOL_MODE,
                        BluetoothGattCharacteristic.PROPERTY_READ
                                | BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
                        BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED
                                | BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED);
                protocolModeChar.setValue(protocolModeValue);
                service.addCharacteristic(protocolModeChar);

                reportKeyboard = buildReportChar(HidReportMap.REPORT_ID_KEYBOARD);
                reportConsumer = buildReportChar(HidReportMap.REPORT_ID_CONSUMER);
                reportMouse = buildReportChar(HidReportMap.REPORT_ID_MOUSE);
                service.addCharacteristic(reportKeyboard);
                service.addCharacteristic(reportConsumer);
                service.addCharacteristic(reportMouse);

                return gattServer.addService(service);
            } catch (SecurityException e) {
                return false;
            }
        };
    }

    private BluetoothGattCharacteristic buildReportChar(int reportId) {
        BluetoothGattCharacteristic report = new BluetoothGattCharacteristic(
                REPORT,
                BluetoothGattCharacteristic.PROPERTY_READ
                        | BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED);
        report.addDescriptor(new BluetoothGattDescriptor(CCCD,
                BluetoothGattDescriptor.PERMISSION_READ_ENCRYPTED
                        | BluetoothGattDescriptor.PERMISSION_WRITE_ENCRYPTED));
        BluetoothGattDescriptor ref = new BluetoothGattDescriptor(REPORT_REFERENCE,
                BluetoothGattDescriptor.PERMISSION_READ_ENCRYPTED);
        ref.setValue(new byte[]{(byte) reportId, 0x01});
        report.addDescriptor(ref);
        report.setValue(reportId == HidReportMap.REPORT_ID_MOUSE ? HidEncoder.MOUSE_NONE.clone()
                : HidEncoder.KEYBOARD_NONE.clone());
        return report;
    }

    private BooleanSupplier buildAtvvService() {
        return () -> {
            try {
                BluetoothGattService service = new BluetoothGattService(
                        AtvvProtocol.SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY);

                txChar = new BluetoothGattCharacteristic(
                        AtvvProtocol.CHAR_TX_UUID,
                        // Google TV: подтверждаемый Write Request, включая повторную настройку CCCD.
                        BluetoothGattCharacteristic.PROPERTY_WRITE,
                        BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED);
                service.addCharacteristic(txChar);

                audioChar = new BluetoothGattCharacteristic(
                        AtvvProtocol.CHAR_AUDIO_UUID,
                        BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                        BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED);
                audioChar.addDescriptor(new BluetoothGattDescriptor(CCCD,
                        BluetoothGattDescriptor.PERMISSION_READ_ENCRYPTED
                                | BluetoothGattDescriptor.PERMISSION_WRITE_ENCRYPTED));
                service.addCharacteristic(audioChar);

                ctlChar = new BluetoothGattCharacteristic(
                        AtvvProtocol.CHAR_CTL_UUID,
                        BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                        BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED);
                ctlChar.addDescriptor(new BluetoothGattDescriptor(CCCD,
                        BluetoothGattDescriptor.PERMISSION_READ_ENCRYPTED
                                | BluetoothGattDescriptor.PERMISSION_WRITE_ENCRYPTED));
                service.addCharacteristic(ctlChar);

                return gattServer.addService(service);
            } catch (SecurityException e) {
                return false;
            }
        };
    }

    private BooleanSupplier buildDeviceInfoService() {
        return () -> {
            try {
                BluetoothGattService service = new BluetoothGattService(
                        DIS_SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY);
                addReadOnly(service, DIS_PNP_ID,
                        new byte[]{(byte) 0x02, 0x6B, 0x1D, 0x01, 0x00, 0x00, 0x01});
                addReadOnly(service, DIS_MANUFACTURER, "ATV Remote".getBytes());
                addReadOnly(service, DIS_MODEL, "BLE HID ATVV".getBytes());
                addReadOnly(service, DIS_FIRMWARE, "1.0".getBytes());
                return gattServer.addService(service);
            } catch (SecurityException e) {
                return false;
            }
        };
    }

    private static void addReadOnly(BluetoothGattService service, UUID uuid, byte[] value) {
        BluetoothGattCharacteristic ch = new BluetoothGattCharacteristic(
                uuid,
                BluetoothGattCharacteristic.PROPERTY_READ,
                BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED);
        ch.setValue(value);
        service.addCharacteristic(ch);
    }

    private boolean startAdvertising() {
        if (advertiseCallback != null) return true;
        try {
            advertiser = adapter.getBluetoothLeAdvertiser();
        } catch (SecurityException e) {
            advertiser = null;
        }
        if (advertiser == null) {
            fail(context.getString(R.string.bt_err_unavailable));
            return false;
        }
        AdvertiseSettings settings = new AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                .setConnectable(true)
                .setTimeout(0)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
                .build();
        AdvertiseData data = new AdvertiseData.Builder()
                .setIncludeDeviceName(false)
                .addServiceUuid(new ParcelUuid(HID_SERVICE))
                .addServiceUuid(new ParcelUuid(AtvvProtocol.SERVICE_UUID))
                .build();
        AdvertiseData scanResponse = new AdvertiseData.Builder()
                .setIncludeDeviceName(true)
                .build();
        try {
            advertiseCallback = new Advertising();
            advertiser.startAdvertising(settings, data, scanResponse, advertiseCallback);
            return true;
        } catch (RuntimeException e) {
            Log.w(TAG, "advertising failed", e);
            fail(context.getString(R.string.bt_err_connect_failed));
            return false;
        }
    }

    private void stopAdvertising() {
        BluetoothLeAdvertiser adv = advertiser;
        AdvertiseCallback previous = advertiseCallback;
        advertiser = null;
        advertiseCallback = null;
        if (adv != null && previous != null) {
            try {
                adv.stopAdvertising(previous);
            } catch (RuntimeException ignored) {
            }
        }
    }

    private AdvertiseCallback advertiseCallback;

    private final class Advertising extends AdvertiseCallback {
        @Override
        public void onStartSuccess(AdvertiseSettings settingsInEffect) {
            if (this == advertiseCallback) Log.i(TAG, "advertising for " + targetAddress);
        }

        @Override
        public void onStartFailure(int errorCode) {
            if (this != advertiseCallback) return;
            Log.w(TAG, "advertising failed: " + errorCode);
            if (errorCode == AdvertiseCallback.ADVERTISE_FAILED_ALREADY_STARTED) {
                // Стек сам перезапустил рекламу после разрыва — это не ошибка.
                return;
            }
            if (callback != null && connectedDevice == null) {
                fail(context.getString(R.string.bt_err_connect_failed));
            }
        }
    }

    private final class ServerCallback extends BluetoothGattServerCallback {
        // Один порядок для подключения, MTU, CCCD, ATVV и подтверждений отправки.
        private void dispatch(Runnable task) {
            main.post(() -> {
                if (this == gattCallback && gattServer != null) task.run();
            });
        }

        private boolean accepts(BluetoothDevice device, int requestId, boolean responseNeeded) {
            if (device != null && device.equals(connectedDevice)) return true;
            if (responseNeeded) {
                sendResponse(device, requestId, BluetoothGatt.GATT_INSUFFICIENT_AUTHORIZATION, 0, null);
            }
            return false;
        }

        @Override
        public void onServiceAdded(int status, BluetoothGattService service) {
            dispatch(() -> {
                Log.i(TAG, "service=" + service.getUuid() + " status=" + status);
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    fail(context.getString(R.string.bt_err_connect_failed));
                    return;
                }
                // На оставшемся от старого процесса ACL Android TV 9 начинает discovery
                // уже после HID и пропускает Service Changed, пока читает таблицу.
                // Публикуем DIS отдельно после первого прохода (на стенде ~0,5 с),
                // чтобы при следующем проходе и HID, и ATVV уже были доступны.
                if (retainedLink && AtvvProtocol.SERVICE_UUID.equals(service.getUuid())) {
                    main.postDelayed(registerDeviceInfo, 1200L);
                } else {
                    addNextService();
                }
            });
        }

        @Override
        public void onConnectionStateChange(BluetoothDevice device, int status, int newState) {
            Log.i(TAG, "onConnectionStateChange device=" + (device == null ? "null"
                    : device.getAddress()) + " status=" + status + " state=" + newState);
            dispatch(() -> handleConnectionState(device, status, newState));
        }

        @Override
        public void onMtuChanged(BluetoothDevice device, int newMtu) {
            dispatch(() -> {
                if (device != null && device.equals(connectedDevice)) {
                    mtu = newMtu;
                    Log.i(TAG, "mtu=" + mtu);
                }
            });
        }

        @Override
        public void onCharacteristicReadRequest(BluetoothDevice device, int requestId,
                                                int offset, BluetoothGattCharacteristic ch) {
            dispatch(() -> {
                if (!accepts(device, requestId, true)) return;
                if (read(device, requestId, offset, valueForRead(ch)) && REPORT_MAP.equals(ch.getUuid())) {
                    Log.i(TAG, "HID report map complete: " + HidReportMap.DESCRIPTOR.length);
                    reportMapComplete = true;
                    releasePendingCaps();
                }
            });
        }

        @Override
        public void onDescriptorReadRequest(BluetoothDevice device, int requestId, int offset,
                                            BluetoothGattDescriptor descriptor) {
            dispatch(() -> {
                if (!accepts(device, requestId, true)) return;
                byte[] value = descriptor.getValue();
                if (value == null && CCCD.equals(descriptor.getUuid())) {
                    value = BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE;
                }
                read(device, requestId, offset, value);
            });
        }

        private boolean read(BluetoothDevice device, int requestId, int offset, byte[] value) {
            if (value == null) {
                sendResponse(device, requestId, BluetoothGatt.GATT_FAILURE, 0, null);
                return false;
            }
            if (offset < 0 || offset > value.length) {
                sendResponse(device, requestId, BluetoothGatt.GATT_INVALID_OFFSET, offset, null);
                return false;
            }
            int end = Math.min(value.length, offset + mtu - 1);
            return sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset,
                    Arrays.copyOfRange(value, offset, end)) && end == value.length;
        }

        @Override
        public void onDescriptorWriteRequest(BluetoothDevice device, int requestId,
                                             BluetoothGattDescriptor descriptor,
                                             boolean preparedWrite, boolean responseNeeded,
                                             int offset, byte[] value) {
            dispatch(() -> {
                if (!accepts(device, requestId, responseNeeded)) return;
                boolean enabled = Arrays.equals(value, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                boolean valid = !preparedWrite && offset == 0 && CCCD.equals(descriptor.getUuid())
                        && (enabled || Arrays.equals(value, BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE));
                if (responseNeeded && !sendResponse(device, requestId, valid ? BluetoothGatt.GATT_SUCCESS
                        : BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, 0, null)) return;
                if (!valid) return;
                descriptor.setValue(value);
                BluetoothGattCharacteristic ch = descriptor.getCharacteristic();
                if (enabled && REPORT.equals(ch.getUuid())) markReady();
                if (ch == ctlChar || ch == audioChar) {
                    cccdWritten = true;
                    if (ch == ctlChar) ctlSubscribed = enabled;
                    else audioSubscribed = enabled;
                    Log.i(TAG, "CCCD ctl=" + ctlSubscribed + " audio=" + audioSubscribed);
                    if (!enabled) onMicClose(ctlSubscribed);
                    updateVoiceReady();
                    releasePendingCaps();
                }
            });
        }

        @Override
        public void onCharacteristicWriteRequest(BluetoothDevice device, int requestId,
                                                 BluetoothGattCharacteristic ch,
                                                 boolean preparedWrite, boolean responseNeeded,
                                                 int offset, byte[] value) {
            dispatch(() -> {
                if (!accepts(device, requestId, responseNeeded)) return;
                boolean valid = !preparedWrite && offset == 0 && value != null && value.length > 0
                        && (ch == txChar || ch == protocolModeChar || HID_CONTROL_POINT.equals(ch.getUuid()));
                if (responseNeeded && !sendResponse(device, requestId, valid ? BluetoothGatt.GATT_SUCCESS
                        : BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, 0, null)) return;
                if (valid) {
                    Log.i(TAG, "write handle=" + ch.getInstanceId() + " response=" + responseNeeded);
                    handleCharacteristicWrite(ch, value);
                }
            });
        }

        @Override
        public void onNotificationSent(BluetoothDevice device, int status) {
            dispatch(() -> {
                if (device == null || !device.equals(connectedDevice) || notificationsInFlight == 0) return;
                notificationsInFlight--;
                main.removeCallbacks(notifyTimeout);
                if (notificationsInFlight > 0) main.postDelayed(notifyTimeout, 3000L);
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    Log.w(TAG, "notify status=" + status);
                    if (stream.active() || stream.pending() || stream.draining()) onMicClose(true);
                }
                pumpNotifications();
            });
        }
    }

    private byte[] valueForRead(BluetoothGattCharacteristic ch) {
        UUID uuid = ch.getUuid();
        if (HID_INFO.equals(uuid)) {
            return hidInfoValue;
        }
        if (REPORT_MAP.equals(uuid)) {
            return HidReportMap.DESCRIPTOR;
        }
        if (PROTOCOL_MODE.equals(uuid)) {
            return protocolModeValue;
        }
        if (REPORT.equals(uuid)) {
            byte[] value = ch.getValue();
            return value == null ? new byte[]{0, 0} : value;
        }
        return ch.getValue();
    }

    private boolean sendResponse(BluetoothDevice device, int requestId, int status, int offset,
                                 byte[] value) {
        BluetoothGattServer server = gattServer;
        if (server == null) {
            return false;
        }
        try {
            return server.sendResponse(device, requestId, status, offset, value);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private void handleConnectionState(BluetoothDevice device, int status, int newState) {
        if (device == null) return;
        if (device.equals(parkedClassic)) parkedClassic = null;
        if (newState == BluetoothProfile.STATE_CONNECTED) {
            if (status != BluetoothGatt.GATT_SUCCESS || device.equals(connectedDevice)) return;
            Log.i(TAG, "GATT connected from " + device.getAddress() + " target=" + targetAddress);
            if (!targetMatches(device.getAddress())) {
                // Не наша цель: не даём чужому central подключиться к пульту.
                BluetoothGattServer server = gattServer;
                if (server != null) {
                    try {
                        server.cancelConnection(device);
                    } catch (RuntimeException ignored) {
                    }
                }
                return;
            }
            stopAdvertising();
            if (isClassic()) {
                attachClassic(device);
                return;
            }
            connectedDevice = device;
            // После перезапуска процесса Android может передать ещё живой ACL сразу
            // при openGattServer, до первого onServiceAdded. Удерживаем его, пока ТВ
            // перечитывает таблицу после Service Changed. Не открываем второй ACL.
            if (!serverStarted) {
                retainedLink = true;
                Log.i(TAG, "Retaining existing BLE link during service registration");
                requestHighPriorityConnection();
            } else {
                main.postDelayed(priorityRequest, 200L);
            }
            preferFastPhy(device);
            markReady();
        } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
            if (!device.equals(connectedDevice) && (connectedDevice != null
                    || !targetMatches(device.getAddress()))) return;
            if (isClassic()) {
                if (connectedDevice != null) {
                    onMicClose(false);
                    resetGatt();
                }
                return;
            }
            linkLost(connectedDevice == null ? R.string.ble_link_failed : R.string.bt_reason_disconnected);
        }
    }

    private void attachClassic(BluetoothDevice device) {
        // ATT на BR/EDR получает MTU при настройке L2CAP, без LE Exchange MTU
        // и onMtuChanged. На Android TV 9 это 517; достаточно одного кадра.
        connectedDevice = device;
        mtu = AtvvProtocol.FRAME_SIZE + 3;
        reportMapComplete = true;
    }

    private void markReady() {
        if (!isClassic() && serverStarted && !ready && callback != null && isBonded()) {
            ready = true;
            callback.onConnected();
        }
    }

    private void linkLost(int reason) {
        Callback cb = callback;
        Log.i(TAG, "link lost for " + targetAddress + ", GATT connected=" + (connectedDevice != null));
        detach();
        if (cb != null) cb.onDisconnected(context.getString(reason));
    }

    private void handleCharacteristicWrite(BluetoothGattCharacteristic ch, byte[] value) {
        if (ch == null) {
            return;
        }
        Log.i(TAG, "write " + ch.getUuid() + " len=" + value.length
                + (value.length > 0 ? " op=0x" + Integer.toHexString(value[0] & 0xFF) : ""));
        if (ch == txChar) {
            handleHostCommand(value);
        } else if (ch == protocolModeChar && value.length > 0) {
            protocolModeValue = new byte[]{value[0]};
        } else if (HID_CONTROL_POINT.equals(ch.getUuid())) {
            // HID Control Point (suspend/resume) — no response needed
        }
    }

    private void handleHostCommand(byte[] data) {
        AtvvProtocol.HostCommand cmd = AtvvProtocol.parseHostCommand(data);
        switch (cmd.type) {
            case GET_CAPS:
                requestCapsResponse();
                break;
            case MIC_OPEN:
                onMicOpen(cmd.codec);
                break;
            case MIC_CLOSE:
                onMicClose(true);
                break;
            case MIC_EXTEND:
                // Держим сессию активной; таймаутов на нашей стороне нет.
                break;
            default:
                break;
        }
    }

    private void requestCapsResponse() {
        pendingCaps = true;
        main.removeCallbacks(capsTimeout);
        // Старый кэш ТВ мог пропустить CCCD. Зашифрованный GET_CAPS приходит и в этом режиме.
        if (!cccdWritten && isBonded()) restoreSubscriptions();
        // При восстановлении живого ACL хост уже согласовал MTU и может не повторить
        // обмен. Не меняем MTU посреди long-read карты при первичном сопряжении.
        if (retainedLink && !reportMapComplete) {
            reportMapComplete = true;
            restoreMtu();
        }
        // При повторном подключении HID может не запрашивать Report Map вовсе.
        if (!reportMapComplete) main.postDelayed(capsTimeout, 2500L);
        releasePendingCaps();
    }

    private void releasePendingCaps() {
        if (!serverStarted || !pendingCaps || !ctlSubscribed || !reportMapComplete) return;
        pendingCaps = false;
        main.removeCallbacks(capsTimeout);
        enqueueCtl(AtvvProtocol.capsResponseV04());
        capsSent = true;
        updateVoiceReady();
    }

    private void updateVoiceReady() {
        voiceReady = capsSent && ctlSubscribed && audioSubscribed && connectedDevice != null;
        if (voiceReady) markReady();
    }

    private void restoreSubscriptions() {
        ctlSubscribed = audioSubscribed = true;
        ctlChar.getDescriptor(CCCD).setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
        audioChar.getDescriptor(CCCD).setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
    }

    private void launchAssistant() {
        // START_SEARCH готовит аудиомост, HID Voice Command открывает ассистента.
        if (isClassic()) pumpNotifications();
        sendReport(HidReportMap.REPORT_ID_CONSUMER,
                HidBinding.consumer(HidUsages.CONSUMER_VOICE_COMMAND).down());
        main.postDelayed(releaseAssist, 60L);
    }

    private boolean isBonded() {
        try {
            return connectedDevice != null && connectedDevice.getBondState() == BluetoothDevice.BOND_BONDED;
        } catch (SecurityException e) {
            return false;
        }
    }

    private void onMicOpen(int codec) {
        if (!voiceReady || !isBonded()) {
            onMicClose(true);
            return;
        }
        boolean requested = stream.pending();
        if (stream.open(codec)) {
            if (!isClassic()) {
                preferFastPhy(connectedDevice);
                requestHighPriorityConnection();
            }
            if (owner.voiceCallback != null) owner.voiceCallback.onVoiceOpened();
        } else if (requested && owner.voiceCallback != null) {
            owner.voiceCallback.onVoiceClosed();
        }
    }

    private void onMicClose(boolean notifyHost) {
        boolean wasActive = stream.pending() || stream.active() || stream.queued();
        main.removeCallbacks(stopTick);
        audioQueue.clear();
        if (stream.queued() && (!ctlSubscribed || !audioSubscribed)) stream.finish();
        if (notifyHost) stream.hostClosed();
        else stream.reset();
        if (wasActive && !stream.pending() && owner != null && owner.voiceCallback != null) {
            owner.voiceCallback.onVoiceClosed();
        }
    }

    private void preferFastPhy(BluetoothDevice device) {
        BluetoothGattServer server = gattServer;
        if (server == null || device == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return;
        }
        try {
            server.setPreferredPhy(device, BluetoothDevice.PHY_LE_2M_MASK,
                    BluetoothDevice.PHY_LE_2M_MASK, BluetoothDevice.PHY_OPTION_NO_PREFERRED);
            Log.i(TAG, "preferred PHY 2M requested");
        } catch (Throwable t) {
            Log.w(TAG, "preferred PHY failed: " + t);
        }
    }

    private void restoreMtu() {
        if (priorityProbe == null || mtu >= AtvvProtocol.FRAME_SIZE + 3) return;
        try {
            priorityProbe.requestMtu(AtvvProtocol.FRAME_SIZE + 3);
        } catch (RuntimeException e) {
            Log.w(TAG, "Cannot refresh negotiated MTU", e);
        }
    }

    /** GATT-клиент использует тот же ACL; держим до разрыва, иначе Android закрывает связь. */
    private void requestHighPriorityConnection() {
        final BluetoothDevice dev = connectedDevice;
        if (dev == null) {
            return;
        }
        BluetoothGatt existing = priorityProbe;
        if (existing != null) {
            requestFastInterval(existing);
            return;
        }
        try {
            BluetoothGatt gatt = dev.connectGatt(context, true, new BluetoothGattCallback() {
                @Override
                public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
                    main.post(() -> {
                        if (newState == BluetoothProfile.STATE_DISCONNECTED && g == priorityProbe) {
                            closePriorityProbe();
                        } else if (newState == BluetoothProfile.STATE_CONNECTED && g == priorityProbe
                                && retainedLink && serverStarted && capsSent) {
                            restoreMtu();
                        }
                    });
                }

                @Override
                public void onMtuChanged(BluetoothGatt g, int negotiated, int status) {
                    main.post(() -> {
                        if (g != priorityProbe || status != BluetoothGatt.GATT_SUCCESS || negotiated < 23) return;
                        mtu = negotiated;
                        Log.i(TAG, "Negotiated MTU from shared ACL=" + mtu);
                    });
                }
            }, BluetoothDevice.TRANSPORT_LE);
            if (gatt == null) {
                Log.w(TAG, "priority probe: null gatt");
                return;
            }
            priorityProbe = gatt;
            final int[] tries = {0};
            final Runnable[] attempt = new Runnable[1];
            attempt[0] = () -> {
                if (connectedDevice != dev || priorityProbe != gatt) return;
                boolean ok = requestFastInterval(gatt);
                if (ok) {
                    Log.i(TAG, "fast interval requested try=" + tries[0]);
                } else if (++tries[0] < 20) {
                    main.postDelayed(attempt[0], 100L);
                } else {
                    Log.w(TAG, "fast interval request failed");
                }
            };
            main.postDelayed(attempt[0], 120L);
        } catch (Throwable t) {
            Log.w(TAG, "priority probe failed: " + t, t);
        }
    }

    private boolean requestFastInterval(BluetoothGatt gatt) {
        boolean sent = false;
        try {
            Object result = HiddenApi.invoke(BluetoothGatt.class, gatt,
                    "requestLeConnectionUpdate", 6, 6, 0, 200, 0, 0);
            sent = Boolean.TRUE.equals(result);
            Log.i(TAG, "requestLeConnectionUpdate(6..6) ok=" + sent);
        } catch (Throwable t) {
            Throwable cause = t.getCause() != null ? t.getCause() : t;
            Log.w(TAG, "requestLeConnectionUpdate failed: " + cause, cause);
        }
        if (!sent) {
            try {
                sent = gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH);
                Log.i(TAG, "requestConnectionPriority(HIGH) ok=" + sent);
            } catch (Throwable t) {
                Log.w(TAG, "requestConnectionPriority failed: " + t);
            }
        }
        return sent;
    }

    private void closePriorityProbe() {
        BluetoothGatt probe = priorityProbe;
        priorityProbe = null;
        if (probe != null) {
            closeQuietly(probe);
        }
    }

    private static void closeQuietly(BluetoothGatt gatt) {
        try {
            gatt.close();
        } catch (RuntimeException ignored) {
        }
    }

    private void resetGatt() {
        connectedDevice = null;
        retainedLink = false;
        voiceReady = false;
        ctlSubscribed = audioSubscribed = cccdWritten = false;
        capsSent = pendingCaps = reportMapComplete = false;
        mtu = 23;
        main.removeCallbacks(capsTimeout);
        main.removeCallbacks(priorityRequest);
        main.removeCallbacks(releaseAssist);
        main.removeCallbacks(stopTick);
        main.removeCallbacks(pump);
        main.removeCallbacks(notifyTimeout);
        closePriorityProbe();
        stream.reset();
        notifyQueue.clear();
        audioQueue.clear();
        notifyFailures = notificationsInFlight = 0;
        protocolModeValue = new byte[]{1};
        for (BluetoothGattCharacteristic ch : new BluetoothGattCharacteristic[]{
                ctlChar, audioChar, reportKeyboard, reportConsumer, reportMouse}) {
            if (ch != null) ch.getDescriptor(CCCD).setValue(BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE);
        }
        if (reportKeyboard != null) reportKeyboard.setValue(HidEncoder.KEYBOARD_NONE.clone());
        if (reportConsumer != null) reportConsumer.setValue(HidEncoder.CONSUMER_NONE.clone());
        if (reportMouse != null) reportMouse.setValue(HidEncoder.MOUSE_NONE.clone());
    }

    /** Меняем центральное устройство, не инвалидируя таблицу GATT в кэше ТВ. */
    private void detach() {
        callback = null;
        ready = false;
        if (isClassic()) owner.classic.disconnect();
        stopAdvertising();
        BluetoothDevice dev = connectedDevice;
        if (isClassic() && voiceReady) {
            parkedClassic = dev;
            dev = null;
        }
        resetGatt();
        if (gattServer != null && dev != null) {
            try {
                gattServer.cancelConnection(dev);
            } catch (RuntimeException ignored) { }
        }
    }

    private boolean sendReport(int reportId, byte[] data) {
        if (isClassic()) return owner.classic.sendReport(reportId, data);
        if (data == null || connectedDevice == null) {
            return false;
        }
        BluetoothGattCharacteristic ch;
        if (reportId == HidReportMap.REPORT_ID_KEYBOARD) {
            ch = reportKeyboard;
        } else if (reportId == HidReportMap.REPORT_ID_CONSUMER) {
            ch = reportConsumer;
        } else if (reportId == HidReportMap.REPORT_ID_MOUSE) {
            ch = reportMouse;
        } else {
            return false;
        }
        if (ch == null) {
            return false;
        }
        ch.setValue(data);
        enqueueNotify(ch, data);
        return true;
    }

    private void enqueueCtl(byte[] value) {
        BluetoothGattCharacteristic ch = ctlChar;
        if (ch != null && connectedDevice != null && ctlSubscribed) {
            Log.i(TAG, "CTL op=0x" + Integer.toHexString(value[0] & 0xff));
            enqueueNotify(ch, value);
        }
    }

    private void enqueueAudioFrame(byte[] frame) {
        BluetoothGattCharacteristic ch = audioChar;
        if (ch == null || connectedDevice == null || !audioSubscribed) {
            return;
        }
        int max = Math.max(20, mtu - 3);
        if (max >= frame.length) {
            enqueueNotify(ch, frame);
            return;
        }
        int offset = 0;
        while (offset < frame.length) {
            int len = Math.min(max, frame.length - offset);
            enqueueNotify(ch, Arrays.copyOfRange(frame, offset, offset + len));
            offset += len;
        }
    }

    private static final class Notification {
        final BluetoothGattCharacteristic characteristic;
        final byte[] value;

        Notification(BluetoothGattCharacteristic characteristic, byte[] value) {
            this.characteristic = characteristic;
            this.value = value;
        }
    }

    private static final int NOTIFY_WINDOW = 4;
    private int notificationsInFlight;
    private int notifyFailures;
    private final Runnable stopTick = this::pumpNotifications;

    private void enqueueNotify(BluetoothGattCharacteristic ch, byte[] value) {
        if (connectedDevice == null) return;
        ArrayDeque<Notification> queue = ch == audioChar ? audioQueue : notifyQueue;
        queue.add(new Notification(ch, value));
        if (queue.size() == 1) main.post(pump);
    }

    @SuppressLint("MissingPermission")
    private void pumpNotifications() {
        BluetoothGattServer server = gattServer;
        BluetoothDevice device = connectedDevice;
        if (server == null || device == null) return;
        while (notificationsInFlight < NOTIFY_WINDOW) {
            if (stream.draining() && audioQueue.isEmpty() && notificationsInFlight == 0) {
                main.removeCallbacks(stopTick);
                long delay = stream.drained(SystemClock.uptimeMillis());
                if (delay > 0) main.postDelayed(stopTick, delay);
            }
            ArrayDeque<Notification> queue = notifyQueue.isEmpty() ? audioQueue : notifyQueue;
            Notification n = queue.peek();
            if (n == null) return;
            boolean ok;
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    int status = server.notifyCharacteristicChanged(device, n.characteristic,
                            false, n.value);
                    ok = status == BluetoothStatusCodes.SUCCESS;
                } else {
                    n.characteristic.setValue(n.value);
                    ok = server.notifyCharacteristicChanged(device, n.characteristic, false);
                }
            } catch (RuntimeException e) {
                ok = false;
            }
            if (!ok) {
                if (++notifyFailures == 1) {
                    Log.w(TAG, "notify failed char=" + n.characteristic.getUuid()
                            + " len=" + n.value.length + " mtu=" + mtu);
                }
                if (notifyFailures >= 20) {
                    linkLost(R.string.bt_reason_disconnected);
                } else {
                    main.removeCallbacks(pump);
                    main.postDelayed(pump, 15L);
                }
                return;
            }
            queue.remove();
            if (notificationsInFlight++ == 0) main.postDelayed(notifyTimeout, 3000L);
            notifyFailures = 0;
            if (n.characteristic == audioChar) {
                stream.audioSent(SystemClock.uptimeMillis());
            }
        }
    }

    private void fail(String reason) {
        Callback cb = callback;
        detach();
        if (!serverStarted || !BluetoothSupport.hasConnectPermission(context) || !adapter.isEnabled()) {
            closeServer();
        }
        if (cb != null) cb.onFailed(reason);
    }

    private void closeServer() {
        main.removeCallbacks(registerDeviceInfo);
        parkedClassic = null;
        BluetoothGattServer server = gattServer;
        gattServer = null;
        gattCallback = null;
        serverStarted = false;
        servicesToAdd.clear();
        if (server != null) {
            try {
                server.close();
            } catch (RuntimeException ignored) {
            }
        }
    }
}
