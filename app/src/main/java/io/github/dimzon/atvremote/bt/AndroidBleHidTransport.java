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
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.os.SystemClock;
import android.util.Log;
import io.github.dimzon.atvremote.R;
import io.github.dimzon.atvremote.core.bt.AtvvProtocol;
import io.github.dimzon.atvremote.core.bt.BtHidTransport;
import io.github.dimzon.atvremote.core.bt.HidBinding;
import io.github.dimzon.atvremote.core.bt.HidReportMap;
import io.github.dimzon.atvremote.core.bt.HidUsages;
import io.github.dimzon.atvremote.core.bt.ImaAdpcmEncoder;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Locale;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * BLE-периферия: HID over GATT (клавиатура/мышь/consumer) + Google ATVV (голос).
 * Телефон рекламируется, Android TV (или другой BLE-хост) подключается как central
 * и после бондинга получает HID-репорты и голосовой поток в IMA ADPCM.
 */
public final class AndroidBleHidTransport implements BtHidTransport {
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
    private final ImaAdpcmEncoder encoder = new ImaAdpcmEncoder();
    private final Object notifyLock = new Object();
    private final Object audioLock = new Object();
    private final ArrayDeque<BooleanSupplier> servicesToAdd = new ArrayDeque<>();
    private final ArrayDeque<Notification> notifyQueue = new ArrayDeque<>();
    private final ArrayDeque<Notification> audioQueue = new ArrayDeque<>();
    private final byte[] pcmPending = new byte[AtvvProtocol.FRAME_PCM_BYTES];
    private final Runnable capsTimeout = this::releasePendingCaps;
    private int pcmPendingPos;
    private int pendingStopCode = -1;

    private Callback callback;
    private VoiceCallback voiceCallback;
    private String targetAddress = "";
    private BluetoothGattServer gattServer;
    private BluetoothLeAdvertiser advertiser;
    private BluetoothDevice connectedDevice;
    private volatile boolean connected;
    private volatile boolean ctlSubscribed;
    private volatile boolean audioSubscribed;
    private volatile boolean voiceActive;
    private volatile int mtu = 23;
    private boolean advertising;
    private boolean serverStarted;
    private boolean pendingCaps;
    private volatile boolean reportMapComplete;
    private BluetoothGatt priorityProbe;

    private BluetoothGattCharacteristic txChar;
    private BluetoothGattCharacteristic audioChar;
    private BluetoothGattCharacteristic ctlChar;
    private BluetoothGattCharacteristic reportKeyboard;
    private BluetoothGattCharacteristic reportConsumer;
    private BluetoothGattCharacteristic reportMouse;
    private BluetoothGattCharacteristic protocolModeChar;
    private byte[] hidInfoValue = new byte[]{0x11, 0x01, 0x00, 0x02};
    private byte[] protocolModeValue = new byte[]{0x01};

    public AndroidBleHidTransport(Context context) {
        this.context = context.getApplicationContext();
        BluetoothManager manager =
                (BluetoothManager) this.context.getSystemService(Context.BLUETOOTH_SERVICE);
        this.adapter = manager == null ? null : manager.getAdapter();
    }

    @Override
    public boolean supportsVoice() {
        return true;
    }

    @Override
    public void setVoiceCallback(VoiceCallback callback) {
        voiceCallback = callback;
    }

    @Override
    public boolean connect(String address, Callback callback) {
        final String mac = address == null ? "" : address.trim().toUpperCase(Locale.ROOT);
        main.post(() -> doConnect(mac, callback));
        return true;
    }

    private void doConnect(String mac, Callback cb) {
        callback = cb;
        targetAddress = mac;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP || adapter == null) {
            fail(context.getString(R.string.bt_err_unavailable));
            return;
        }
        if (!adapter.isEnabled()) {
            fail(context.getString(R.string.bt_err_bluetooth_off));
            return;
        }
        if (!BluetoothSupport.hasConnectPermission(context)
                || !BluetoothSupport.hasAdvertisePermission(context)) {
            fail(context.getString(R.string.bt_err_permission));
            return;
        }
        if (connected && connectedDevice != null) {
            if (targetMatches(connectedDevice.getAddress())) {
                Callback old = callback;
                if (old != null) {
                    old.onConnected();
                }
                return;
            }
        }
        if (gattServer == null) {
            if (!startGattServer()) {
                return;
            }
        } else if (!advertising) {
            startAdvertising();
        }
    }

    private boolean targetMatches(String address) {
        // Central может использовать тот же публичный адрес, что и classic-интерфейс ТВ,
        // но не обязан: в BLE-связке важен сам факт подключения к нашему GATT-серверу.
        return true;
    }

    private boolean startGattServer() {
        BluetoothManager manager =
                (BluetoothManager) context.getSystemService(Context.BLUETOOTH_SERVICE);
        if (manager == null) {
            fail(context.getString(R.string.bt_err_unavailable));
            return false;
        }
        BluetoothGattServer server;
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
            Log.i(TAG, "all GATT services added");
            if (!connected) {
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
        return report;
    }

    private BooleanSupplier buildAtvvService() {
        return () -> {
            try {
                BluetoothGattService service = new BluetoothGattService(
                        AtvvProtocol.SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY);

                txChar = new BluetoothGattCharacteristic(
                        AtvvProtocol.CHAR_TX_UUID,
                        BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE
                                | BluetoothGattCharacteristic.PROPERTY_WRITE,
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
        if (advertising || adapter == null || !adapter.isEnabled()) {
            return advertising;
        }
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
            advertising = true;
            advertiser.startAdvertising(settings, data, scanResponse, advertiseCallback);
            return true;
        } catch (RuntimeException e) {
            advertising = false;
            fail(context.getString(R.string.bt_err_connect_failed));
            return false;
        }
    }

    private void stopAdvertising() {
        advertising = false;
        BluetoothLeAdvertiser adv = advertiser;
        if (adv != null) {
            try {
                adv.stopAdvertising(advertiseCallback);
            } catch (RuntimeException ignored) {
            }
        }
    }

    private final AdvertiseCallback advertiseCallback = new AdvertiseCallback() {
        @Override
        public void onStartSuccess(AdvertiseSettings settingsInEffect) {
            Log.i(TAG, "advertising started");
        }

        @Override
        public void onStartFailure(int errorCode) {
            Log.w(TAG, "advertising failed: " + errorCode);
            if (errorCode == AdvertiseCallback.ADVERTISE_FAILED_ALREADY_STARTED) {
                // Стек сам перезапустил рекламу после разрыва — это не ошибка.
                advertising = true;
                return;
            }
            advertising = false;
            if (callback != null && !connected) {
                // Не роняем терминально: телефон мог не успеть поднять рекламу.
                callback.onFailed(context.getString(R.string.bt_err_connect_failed));
            }
        }
    };

    private final BluetoothGattServerCallback gattCallback = new BluetoothGattServerCallback() {
        @Override
        public void onServiceAdded(int status, BluetoothGattService service) {
            Log.i(TAG, "onServiceAdded status=" + status + " uuid=" + service.getUuid());
            main.post(() -> {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    fail(context.getString(R.string.bt_err_connect_failed));
                    return;
                }
                addNextService();
            });
        }

        @Override
        public void onConnectionStateChange(BluetoothDevice device, int status, int newState) {
            Log.i(TAG, "onConnectionStateChange device=" + (device == null ? "null"
                    : device.getAddress()) + " status=" + status + " state=" + newState);
            main.post(() -> handleConnectionState(device, status, newState));
        }

        @Override
        public void onMtuChanged(BluetoothDevice device, int newMtu) {
            Log.i(TAG, "mtu=" + newMtu + " device=" + (device == null ? "null" : device.getAddress()));
            if (device != null && targetMatches(device.getAddress())) {
                mtu = newMtu;
            }
        }

        @Override
        public void onCharacteristicReadRequest(BluetoothDevice device, int requestId,
                                                int offset, BluetoothGattCharacteristic ch) {
            if (gattServer == null) {
                return;
            }
            byte[] value = valueForRead(ch);
            Log.i(TAG, "read " + (ch == null ? "null" : ch.getUuid()) + " offset=" + offset
                    + " full=" + (value == null ? -1 : value.length));
            if (value == null) {
                sendResponse(device, requestId, BluetoothGatt.GATT_FAILURE, 0, null);
                return;
            }
            if (offset > value.length) {
                sendResponse(device, requestId, BluetoothGatt.GATT_INVALID_OFFSET, offset, null);
                return;
            }
            int max = Math.max(1, mtu - 1);
            int end = Math.min(value.length, offset + max);
            byte[] part = Arrays.copyOfRange(value, offset, end);
            Log.i(TAG, "read resp offset=" + offset + " len=" + part.length + " mtu=" + mtu
                    + (end >= value.length ? " final" : ""));
            boolean ok = sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, part);
            if (ok && ch != null && REPORT_MAP.equals(ch.getUuid()) && end >= value.length) {
                // Не даём параллельному ATVV-клиенту поднять MTU посреди long-read карты HID.
                main.post(() -> {
                    reportMapComplete = true;
                    releasePendingCaps();
                });
            }
        }

        @Override
        public void onDescriptorReadRequest(BluetoothDevice device, int requestId, int offset,
                                            BluetoothGattDescriptor descriptor) {
            byte[] value = descriptor.getValue();
            Log.i(TAG, "descriptor read " + (descriptor == null ? "null" : descriptor.getUuid())
                    + " offset=" + offset + " full=" + (value == null ? -1 : value.length));
            if (gattServer == null || value == null) {
                sendResponse(device, requestId, BluetoothGatt.GATT_FAILURE, 0, null);
                return;
            }
            if (offset > value.length) {
                sendResponse(device, requestId, BluetoothGatt.GATT_INVALID_OFFSET, offset, null);
                return;
            }
            int max = Math.max(1, mtu - 1);
            int end = Math.min(value.length, offset + max);
            sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset,
                    Arrays.copyOfRange(value, offset, end));
        }

        @Override
        public void onDescriptorWriteRequest(BluetoothDevice device, int requestId,
                                             BluetoothGattDescriptor descriptor,
                                             boolean preparedWrite, boolean responseNeeded,
                                             int offset, byte[] value) {
            if (responseNeeded) {
                sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null);
            }
            if (descriptor == null || value == null) {
                return;
            }
            final boolean enabled = Arrays.equals(value, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                    || Arrays.equals(value, BluetoothGattDescriptor.ENABLE_INDICATION_VALUE);
            final UUID chUuid = descriptor.getCharacteristic() == null ? null
                    : descriptor.getCharacteristic().getUuid();
            Log.i(TAG, "descriptor write " + descriptor.getUuid() + " ch=" + chUuid
                    + " enabled=" + enabled);
            main.post(() -> {
                if (CCCD.equals(descriptor.getUuid())) {
                    descriptor.setValue(value);
                    if (AtvvProtocol.CHAR_CTL_UUID.equals(chUuid)) {
                        ctlSubscribed = enabled;
                    } else if (AtvvProtocol.CHAR_AUDIO_UUID.equals(chUuid)) {
                        audioSubscribed = enabled;
                        if (!enabled && voiceActive) {
                            stopVoiceByHost();
                        }
                    }
                }
            });
        }

        @Override
        public void onCharacteristicWriteRequest(BluetoothDevice device, int requestId,
                                                 BluetoothGattCharacteristic ch,
                                                 boolean preparedWrite, boolean responseNeeded,
                                                 int offset, byte[] value) {
            if (responseNeeded && gattServer != null) {
                sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null);
            }
            if (value == null) {
                return;
            }
            final byte[] copy = value.clone();
            main.post(() -> handleCharacteristicWrite(ch, copy));
        }

        @Override
        public void onNotificationSent(BluetoothDevice device, int status) {
            main.post(() -> {
                synchronized (notifyLock) {
                    if (notificationsInFlight > 0) {
                        notificationsInFlight--;
                    }
                }
                pumpNotifications();
            });
        }
    };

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
        if (newState == BluetoothProfile.STATE_CONNECTED) {
            if (device == null) {
                return;
            }
            Log.i(TAG, "GATT connected from " + device.getAddress() + " target=" + targetAddress
                    + " bond=" + device.getBondState());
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
            connectedDevice = device;
            connected = true;
            advertising = false;
            mtu = 23;
            pendingCaps = false;
            reportMapComplete = false;
            closePriorityProbe();
            main.removeCallbacks(capsTimeout);
            resetVoiceState();
            Callback cb = callback;
            if (cb != null) {
                cb.onConnected();
            }
            preferFastPhy(device);
            main.postDelayed(this::requestHighPriorityConnection, 200L);
        } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
            connected = false;
            connectedDevice = null;
            ctlSubscribed = false;
            audioSubscribed = false;
            pendingCaps = false;
            reportMapComplete = false;
            closePriorityProbe();
            main.removeCallbacks(capsTimeout);
            synchronized (notifyLock) {
                notifyQueue.clear();
                audioQueue.clear();
                notificationsInFlight = 0;
            }
            boolean wasVoice = voiceActive;
            resetVoiceState();
            VoiceCallback vc = voiceCallback;
            if (wasVoice && vc != null) {
                vc.onVoiceClosed();
            }
            Callback cb = callback;
            if (cb != null) {
                cb.onDisconnected(context.getString(R.string.bt_reason_disconnected));
            }
        }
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
        if (reportMapComplete) {
            releasePendingCaps();
        } else {
            // HID-хосту нужно дочитать Report Map при MTU 23; смена MTU на 137
            // посреди long-read обрезает дескриптор на стороне хоста.
            main.postDelayed(capsTimeout, 2500L);
        }
    }

    private void releasePendingCaps() {
        if (!pendingCaps) {
            return;
        }
        pendingCaps = false;
        main.removeCallbacks(capsTimeout);
        enqueueCtl(AtvvProtocol.capsResponseV04());
    }

    private void onMicOpen(int codec) {
        if (!connected || !ctlSubscribed || !audioSubscribed) {
            return;
        }
        synchronized (audioLock) {
            voiceActive = true;
            encoder.reset();
            pcmPendingPos = 0;
        }
        clearPendingAudio();
        clearStopSchedule();
        preferFastPhy(connectedDevice);
        requestHighPriorityConnection();
        enqueueCtl(AtvvProtocol.audioStart(AtvvProtocol.CODEC_ADPCM_8K, 0));
        // Стартовая «подушка» тишины в очереди ТВ: даём буферу AudioTrack запас,
        // чтобы джиттер BLE/планировщика ТВ не вызывал underrun.
        byte[] silence = new byte[AtvvProtocol.FRAME_PCM_BYTES];
        for (int i = 0; i < VOICE_LEAD_FRAMES; i++) {
            enqueueAudioFrame(encoder.encodeFrame(silence, 0));
        }
        VoiceCallback vc = voiceCallback;
        if (vc != null) {
            vc.onVoiceOpened();
        }
    }

    private void onMicClose(boolean notifyHost) {
        boolean wasActive;
        synchronized (audioLock) {
            wasActive = voiceActive;
            voiceActive = false;
            pcmPendingPos = 0;
        }
        boolean hadPending;
        synchronized (notifyLock) {
            hadPending = pendingStopCode >= 0;
        }
        clearPendingAudio();
        if (notifyHost && (wasActive || hadPending)) {
            enqueueCtl(AtvvProtocol.audioStop(0));
        }
        if (wasActive) {
            VoiceCallback vc = voiceCallback;
            if (vc != null) {
                vc.onVoiceClosed();
            }
        }
    }

    private void stopVoiceByHost() {
        // Central отписался от AUDIO: сессию закрываем, как при MIC_CLOSE.
        onMicClose(false);
    }

    private void resetVoiceState() {
        synchronized (audioLock) {
            voiceActive = false;
            pcmPendingPos = 0;
            encoder.reset();
        }
        synchronized (notifyLock) {
            pendingStopCode = -1;
        }
    }

    @Override
    public boolean requestVoice() {
        if (!connected || !ctlSubscribed) {
            return false;
        }
        main.post(() -> {
            if (connected && ctlSubscribed) {
                enqueueCtl(AtvvProtocol.startSearch());
                // ATVV START_SEARCH только готовит аудиомост на ТВ; ассистента
                // открывает обычная HID-кнопка Voice Command.
                final HidBinding assist = HidBinding.consumer(HidUsages.CONSUMER_VOICE_COMMAND);
                sendReport(HidReportMap.REPORT_ID_CONSUMER, assist.down());
                main.postDelayed(() -> sendReport(HidReportMap.REPORT_ID_CONSUMER, assist.up()), 60L);
            }
        });
        return true;
    }

    @Override
    public boolean sendVoicePcm(byte[] pcm) {
        if (pcm == null || pcm.length == 0) {
            return true;
        }
        synchronized (audioLock) {
            if (!voiceActive || !connected) {
                return false;
            }
            int src = 0;
            while (src < pcm.length) {
                int room = pcmPending.length - pcmPendingPos;
                int take = Math.min(room, pcm.length - src);
                System.arraycopy(pcm, src, pcmPending, pcmPendingPos, take);
                pcmPendingPos += take;
                src += take;
                if (pcmPendingPos == pcmPending.length) {
                    byte[] frame = encoder.encodeFrame(pcmPending, 0);
                    pcmPendingPos = 0;
                    enqueueAudioFrame(frame);
                }
            }
        }
        return true;
    }

    @Override
    public void finishVoice() {
        boolean wasActive;
        synchronized (audioLock) {
            wasActive = voiceActive;
            if (wasActive) {
                voiceActive = false;
                if (pcmPendingPos > 0) {
                    byte[] tail = new byte[pcmPending.length];
                    System.arraycopy(pcmPending, 0, tail, 0, pcmPendingPos);
                    pcmPendingPos = 0;
                    enqueueAudioFrame(encoder.encodeFrame(tail, 0));
                }
            }
        }
        if (wasActive) {
            // Дожидаемся отправки очереди аудио (при отставании на ~300 мс хвост
            // фразы ещё в очереди), и только затем шлём stop: иначе теряется конец.
            synchronized (notifyLock) {
                pendingStopCode = 0x80;
            }
            main.post(this::pumpNotifications);
        }
    }

    /**
     * Просит высокий приоритет BLE-соединения (короткий connection interval 15-18.75 мс).
     * Публичного API для peripheral-роли нет, поэтому создаём временный GATT-клиент к тому же
     * адресу и вызываем {@link BluetoothGatt#requestConnectionPriority(int)}: нативный слой
     * Android применяет параметры к существующему ACL по адресу устройства.
     */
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

    private void requestHighPriorityConnection() {
        final BluetoothDevice dev = connectedDevice;
        if (!connected || dev == null) {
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
                    if (newState == BluetoothProfile.STATE_DISCONNECTED && g == priorityProbe) {
                        priorityProbe = null;
                        closeQuietly(g);
                    }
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
                if (!connected || connectedDevice != dev) {
                    closePriorityProbe();
                    return;
                }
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

    private void clearPendingAudio() {
        synchronized (notifyLock) {
            audioQueue.clear();
            pendingStopCode = -1;
        }
    }

    @Override
    public void disconnect() {
        main.post(() -> {
            callback = null;
            stopAdvertising();
            closePriorityProbe();
            BluetoothGattServer server = gattServer;
            if (server != null) {
                BluetoothDevice dev = connectedDevice;
                if (dev != null) {
                    try {
                        server.cancelConnection(dev);
                    } catch (RuntimeException ignored) {
                    }
                }
                try {
                    server.clearServices();
                    server.close();
                } catch (RuntimeException ignored) {
                }
            }
            gattServer = null;
            connected = false;
            connectedDevice = null;
            serverStarted = false;
            ctlSubscribed = false;
            audioSubscribed = false;
            synchronized (notifyLock) {
                notifyQueue.clear();
                audioQueue.clear();
                notificationsInFlight = 0;
            }
            resetVoiceState();
        });
    }

    @Override
    public boolean sendReport(int reportId, byte[] data) {
        if (data == null || !connected) {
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
        enqueueNotify(ch, data.clone());
        return true;
    }

    private void enqueueCtl(byte[] value) {
        BluetoothGattCharacteristic ch = ctlChar;
        if (ch != null && connected && ctlSubscribed) {
            enqueueNotify(ch, value.clone());
        }
    }

    private void enqueueAudioFrame(byte[] frame) {
        BluetoothGattCharacteristic ch = audioChar;
        if (ch == null || !connected || !audioSubscribed) {
            return;
        }
        int max = Math.max(20, mtu - 3);
        if (max >= frame.length) {
            enqueueAudioNotify(ch, frame);
            return;
        }
        int offset = 0;
        while (offset < frame.length) {
            int len = Math.min(max, frame.length - offset);
            enqueueAudioNotify(ch, Arrays.copyOfRange(frame, offset, offset + len));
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
    /** Сколько кадров тишины (по 32 мс) отдать ТВ в начале сессии как запас буфера. */
    private static final int VOICE_LEAD_FRAMES = 12;
    private static final long AUDIO_FRAME_MS = 32L;
    /** Запас на доставку stop-контрола: приходит чуть раньше конца последнего кадра. */
    private static final long STOP_DELIVERY_MARGIN_MS = 20L;
    /** Задержка от отправки первого аудио-уведомления до старта его проигрывания на ТВ. */
    private static final long PLAYBACK_START_MARGIN_MS = 25L;
    private int notificationsInFlight;
    private int notifyFailures;
    private long firstAudioSentAt;
    private int audioNotificationsSent;
    private boolean stopScheduled;
    private final Runnable stopTick = () -> {
        synchronized (notifyLock) {
            stopScheduled = false;
        }
        pumpNotifications();
    };

    private void clearStopSchedule() {
        synchronized (notifyLock) {
            firstAudioSentAt = 0L;
            audioNotificationsSent = 0;
            stopScheduled = false;
        }
    }

    private void enqueueNotify(BluetoothGattCharacteristic ch, byte[] value) {
        if (!connected || connectedDevice == null) {
            return;
        }
        synchronized (notifyLock) {
            notifyQueue.add(new Notification(ch, value));
        }
        main.post(this::pumpNotifications);
    }

    private void enqueueAudioNotify(BluetoothGattCharacteristic ch, byte[] value) {
        if (!connected || connectedDevice == null) {
            return;
        }
        synchronized (notifyLock) {
            audioQueue.add(new Notification(ch, value));
        }
        main.post(this::pumpNotifications);
    }

    @SuppressLint("MissingPermission")
    private void pumpNotifications() {
        BluetoothGattServer server = gattServer;
        BluetoothDevice device = connectedDevice;
        if (server == null || device == null || !connected) {
            synchronized (notifyLock) {
                notifyQueue.clear();
                audioQueue.clear();
                notificationsInFlight = 0;
                pendingStopCode = -1;
            }
            return;
        }
        while (true) {
            Notification n;
            synchronized (notifyLock) {
                if (notificationsInFlight >= NOTIFY_WINDOW) {
                    return;
                }
                if (pendingStopCode >= 0 && audioQueue.isEmpty() && notificationsInFlight == 0
                        && !stopScheduled) {
                    long now = SystemClock.uptimeMillis();
                    long playbackEnd = firstAudioSentAt > 0L && audioNotificationsSent > 0
                            ? firstAudioSentAt + PLAYBACK_START_MARGIN_MS
                                    + audioNotificationsSent * AUDIO_FRAME_MS
                            : 0L;
                    long delay = playbackEnd - STOP_DELIVERY_MARGIN_MS - now;
                    if (delay > 0L) {
                        stopScheduled = true;
                        main.postDelayed(stopTick, delay);
                        return;
                    }
                    int code = pendingStopCode;
                    pendingStopCode = -1;
                    BluetoothGattCharacteristic ch = ctlChar;
                    if (ch != null && ctlSubscribed && connected) {
                        notifyQueue.add(new Notification(ch, AtvvProtocol.audioStop(code)));
                    }
                }
                n = notifyQueue.poll();
                if (n == null) {
                    n = audioQueue.poll();
                }
                if (n == null) {
                    return;
                }
                notificationsInFlight++;
            }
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
                synchronized (notifyLock) {
                    if (notificationsInFlight > 0) {
                        notificationsInFlight--;
                    }
                    if (connected) {
                        if (n.characteristic == audioChar) {
                            audioQueue.addFirst(n);
                        } else {
                            notifyQueue.addFirst(n);
                        }
                    }
                }
                if (notifyFailures < 5) {
                    notifyFailures++;
                    Log.w(TAG, "notify failed char=" + n.characteristic.getUuid()
                            + " len=" + n.value.length + " mtu=" + mtu);
                }
                if (connected) {
                    main.postDelayed(this::pumpNotifications, 15L);
                }
                return;
            }
            notifyFailures = 0;
            if (n.characteristic == audioChar) {
                synchronized (notifyLock) {
                    if (firstAudioSentAt == 0L) {
                        firstAudioSentAt = SystemClock.uptimeMillis();
                    }
                    audioNotificationsSent++;
                }
            }
        }
    }

    private void fail(String reason) {
        Callback cb = callback;
        callback = null;
        connected = false;
        connectedDevice = null;
        stopAdvertising();
        closePriorityProbe();
        BluetoothGattServer server = gattServer;
        gattServer = null;
        if (server != null) {
            try {
                server.clearServices();
                server.close();
            } catch (RuntimeException ignored) {
            }
        }
        if (cb != null) {
            cb.onFailed(reason);
        }
    }
}
