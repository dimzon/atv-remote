/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.bt;

import android.annotation.TargetApi;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHidDevice;
import android.bluetooth.BluetoothHidDeviceAppQosSettings;
import android.bluetooth.BluetoothHidDeviceAppSdpSettings;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import io.github.dimzon.atvremote.R;
import io.github.dimzon.atvremote.core.bt.BtHidTransport;
import io.github.dimzon.atvremote.core.bt.HidReportMap;
import io.github.dimzon.atvremote.core.bt.RfcommVoice;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;

/**
 * Android-реализация HID Device профиля (API 28+). Все операции с профилем — на главном
 * потоке (колбэки профиля тоже приходят туда через Executor). Экземпляр один на сервис:
 * профиль HID в системе регистрируется один раз и переиспользуется при переподключениях.
 */
@TargetApi(Build.VERSION_CODES.P)
public final class AndroidBtHidTransport {
    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final BluetoothAdapter adapter;

    private BluetoothHidDevice hidDevice;
    private boolean registered;
    private boolean attempting;
    private boolean connected;
    private BtHidTransport.Callback callback;
    private volatile Link owner;
    private boolean waitForBond;
    private volatile BluetoothDevice target;

    private final BluetoothProfile.ServiceListener serviceListener =
            new BluetoothProfile.ServiceListener() {
                @Override
                public void onServiceConnected(int profile, BluetoothProfile proxy) {
                    if (profile != BluetoothProfile.HID_DEVICE) {
                        return;
                    }
                    hidDevice = (BluetoothHidDevice) proxy;
                    if (target != null && callback != null) {
                        registerOrConnect();
                    }
                }

                @Override
                public void onServiceDisconnected(int profile) {
                    if (profile != BluetoothProfile.HID_DEVICE) {
                        return;
                    }
                    hidDevice = null;
                    target = null;
                    registered = false;
                    attempting = false;
                    boolean hadLink = connected;
                    connected = false;
                    BtHidTransport.Callback cb = callback;
                    callback = null;
                    if (hadLink && cb != null) {
                        cb.onDisconnected(context.getString(R.string.bt_err_service_lost));
                    } else if (cb != null) {
                        cb.onFailed(context.getString(R.string.bt_err_connect_failed));
                    }
                }
            };

    private final BluetoothHidDevice.Callback hidCallback = new BluetoothHidDevice.Callback() {
        @Override
        public void onAppStatusChanged(BluetoothDevice pluggedDevice, boolean isRegistered) {
            if (!isRegistered) {
                registered = false;
                return;
            }
            registered = true;
            if (target != null && callback != null) {
                startConnect();
            }
        }

        @Override
        public void onConnectionStateChanged(BluetoothDevice device, int state) {
            if (device == null || target == null
                    || !device.getAddress().equalsIgnoreCase(target.getAddress())) {
                return;
            }
            if (state == BluetoothProfile.STATE_CONNECTED) {
                attempting = false;
                if (!connected) {
                    connected = true;
                    BtHidTransport.Callback cb = callback;
                    if (cb != null) {
                        cb.onConnected();
                    }
                }
            } else if (state == BluetoothProfile.STATE_DISCONNECTED) {
                boolean wasTrying = attempting || connected;
                attempting = false;
                connected = false;
                if (wasTrying) {
                    BtHidTransport.Callback cb = callback;
                    if (cb != null) {
                        cb.onDisconnected(context.getString(R.string.bt_reason_disconnected));
                    }
                }
            }
        }
    };

    public AndroidBtHidTransport(Context context) {
        this.context = context.getApplicationContext();
        this.adapter = BluetoothSupport.adapter(this.context);
    }

    /** Старый RemoteTV закрывается асинхронно и не должен отключить нового владельца HID. */
    public BtHidTransport newLink(boolean pairing) {
        if (owner != null) detach();
        waitForBond = pairing;
        owner = new Link();
        return owner;
    }

    private final class Link implements BtHidTransport {
        @Override public boolean connect(String address, Callback cb) {
            String mac = address == null ? "" : address.trim().toUpperCase(Locale.ROOT);
            if (owner != this) return false;
            return main.post(() -> {
                if (owner == this) doConnect(mac, cb);
            });
        }

        @Override public void disconnect() {
            main.post(() -> {
                if (owner == this) detach();
            });
        }

        @Override public boolean sendReport(int reportId, byte[] data) {
            return owner == this && AndroidBtHidTransport.this.sendReport(reportId, data);
        }

        @Override public RfcommVoice.Socket voiceSocket() {
            BluetoothDevice peer = target;
            if (owner != this || peer == null || !BluetoothSupport.hasConnectPermission(context)) return null;
            try {
                if (peer.getBondState() != BluetoothDevice.BOND_BONDED) return null;
                BluetoothSocket socket = peer.createRfcommSocketToServiceRecord(RfcommVoice.SERVICE);
                return new RfcommVoice.Socket() {
                    @Override public void connect() throws IOException { socket.connect(); }
                    @Override public InputStream input() throws IOException { return socket.getInputStream(); }
                    @Override public OutputStream output() throws IOException { return socket.getOutputStream(); }
                    @Override public void close() throws IOException { socket.close(); }
                };
            } catch (IOException | SecurityException e) {
                return null;
            }
        }
    }

    private void doConnect(String mac, BtHidTransport.Callback cb) {
        callback = cb;
        attempting = false;
        connected = false;
        target = null;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || adapter == null) {
            fail(context.getString(R.string.bt_err_unavailable));
            return;
        }
        if (!adapter.isEnabled()) {
            // Не терминальная ошибка: адаптер могут включить обратно, пусть ядро повторит.
            retry(context.getString(R.string.bt_err_bluetooth_off));
            return;
        }
        if (!BluetoothSupport.hasConnectPermission(context)) {
            fail(context.getString(R.string.bt_err_permission));
            return;
        }
        if (!BluetoothAdapter.checkBluetoothAddress(mac)) {
            fail(context.getString(R.string.bt_err_connect_failed));
            return;
        }
        BluetoothDevice device;
        try {
            device = adapter.getRemoteDevice(mac);
            if (!waitForBond && device.getBondState() != BluetoothDevice.BOND_BONDED) {
                fail(context.getString(R.string.bt_err_not_bonded));
                return;
            }
        } catch (SecurityException e) {
            fail(context.getString(R.string.bt_err_permission));
            return;
        } catch (IllegalArgumentException e) {
            fail(context.getString(R.string.bt_err_connect_failed));
            return;
        }
        target = device;
        if (hidDevice != null) {
            registerOrConnect();
            return;
        }
        boolean requested;
        try {
            requested = adapter.getProfileProxy(context, serviceListener,
                    BluetoothProfile.HID_DEVICE);
        } catch (SecurityException e) {
            requested = false;
        }
        if (!requested) {
            fail(context.getString(R.string.bt_err_connect_failed));
        }
    }

    private void registerOrConnect() {
        if (hidDevice == null) {
            return;
        }
        if (registered) {
            startConnect();
            return;
        }
        if (!BluetoothSupport.hasConnectPermission(context)) {
            fail(context.getString(R.string.bt_err_permission));
            return;
        }
        BluetoothHidDeviceAppSdpSettings sdp = new BluetoothHidDeviceAppSdpSettings(
                context.getString(R.string.app_name),
                "Bluetooth HID Device",
                "ATV Remote",
                BluetoothHidDevice.SUBCLASS2_UNCATEGORIZED,
                HidReportMap.DESCRIPTOR);
        BluetoothHidDeviceAppQosSettings qos = new BluetoothHidDeviceAppQosSettings(
                BluetoothHidDeviceAppQosSettings.SERVICE_BEST_EFFORT,
                800,
                9,
                0,
                10_000,
                BluetoothHidDeviceAppQosSettings.MAX);
        boolean ok;
        try {
            ok = hidDevice.registerApp(sdp, null, qos, runnable -> main.post(runnable),
                    hidCallback);
        } catch (SecurityException e) {
            ok = false;
        }
        if (!ok) {
            fail(context.getString(R.string.bt_err_connect_failed));
        }
    }

    private void startConnect() {
        BluetoothHidDevice device = hidDevice;
        BluetoothDevice dest = target;
        if (device == null || dest == null || callback == null) {
            return;
        }
        if (!BluetoothSupport.hasConnectPermission(context)) {
            fail(context.getString(R.string.bt_err_permission));
            return;
        }
        boolean ok;
        try {
            // Для ATVV SDP должен быть опубликован до первого запроса служб со стороны ТВ.
            if (waitForBond && dest.getBondState() != BluetoothDevice.BOND_BONDED) return;
            if (device.getConnectionState(dest) == BluetoothProfile.STATE_CONNECTED) {
                hidCallback.onConnectionStateChanged(dest, BluetoothProfile.STATE_CONNECTED);
                return;
            }
            ok = device.connect(dest);
        } catch (SecurityException e) {
            ok = false;
        }
        if (!ok) {
            fail(context.getString(R.string.bt_err_connect_failed));
            return;
        }
        attempting = true;
    }

    private void fail(String reason) {
        BtHidTransport.Callback cb = callback;
        callback = null;
        attempting = false;
        connected = false;
        target = null;
        if (cb != null) {
            cb.onFailed(reason);
        }
    }

    /** Оборвалось/временно недоступно: ядро запланирует переподключение с backoff. */
    private void retry(String reason) {
        BtHidTransport.Callback cb = callback;
        attempting = false;
        connected = false;
        target = null;
        if (cb != null) {
            cb.onDisconnected(reason);
        }
    }

    private void detach() {
        callback = null;
        attempting = false;
        connected = false;
        BluetoothHidDevice device = hidDevice;
        BluetoothDevice dest = target;
        target = null;
        if (device != null && dest != null && BluetoothSupport.hasConnectPermission(context)) {
            try {
                // Как в оригинале BtRemote: на части устройств одного disconnect мало.
                device.disconnect(dest);
                device.disconnect(dest);
            } catch (RuntimeException ignored) {
                // связь уже разорвана
            }
        }
    }

    private boolean sendReport(int reportId, byte[] data) {
        BluetoothHidDevice device = hidDevice;
        BluetoothDevice dest = target;
        if (device == null || dest == null || data == null) {
            return false;
        }
        if (!BluetoothSupport.hasConnectPermission(context)) {
            return false;
        }
        try {
            return device.sendReport(dest, reportId, data);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Освободить профиль при уничтожении сервиса. */
    public void release() {
        owner = null;
        detach();
        main.post(() -> {
            BluetoothHidDevice device = hidDevice;
            if (device != null) {
                try {
                    if (registered && BluetoothSupport.hasConnectPermission(context)) {
                        device.unregisterApp();
                    }
                    adapter.closeProfileProxy(BluetoothProfile.HID_DEVICE, device);
                } catch (RuntimeException ignored) {
                    // сервис уже мог умереть
                }
            }
            hidDevice = null;
            registered = false;
        });
    }
}
