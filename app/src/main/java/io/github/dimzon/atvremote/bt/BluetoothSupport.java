/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.bt;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Доступ к Bluetooth-адаптеру для UI: поддержка, разрешения, список сопряжённых. */
public final class BluetoothSupport {
    private BluetoothSupport() {
    }

    public static final class Bonded {
        public final String name;
        public final String address;

        Bonded(String name, String address) {
            this.name = name;
            this.address = address;
        }

        public String displayName() {
            return name == null || name.trim().isEmpty() ? address : name;
        }
    }

    public static BluetoothAdapter adapter(Context context) {
        BluetoothManager manager =
                (BluetoothManager) context.getApplicationContext()
                        .getSystemService(Context.BLUETOOTH_SERVICE);
        return manager == null ? null : manager.getAdapter();
    }

    /** HID Device API появился в Android 9 (API 28). */
    public static boolean isSupported(Context context) {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && adapter(context) != null;
    }

    public static boolean isEnabled(Context context) {
        BluetoothAdapter adapter = adapter(context);
        return adapter != null && adapter.isEnabled();
    }

    public static boolean hasConnectPermission(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return true;
        }
        return context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                == PackageManager.PERMISSION_GRANTED;
    }

    public static boolean hasAdvertisePermission(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return true;
        }
        return context.checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE)
                == PackageManager.PERMISSION_GRANTED;
    }

    /** Сопряжённые устройства; пустой список без разрешения/адаптера. */
    public static List<Bonded> bondedDevices(Context context) {
        List<Bonded> result = new ArrayList<>();
        BluetoothAdapter adapter = adapter(context);
        if (adapter == null || !hasConnectPermission(context)) {
            return result;
        }
        try {
            for (BluetoothDevice device : adapter.getBondedDevices()) {
                if (device == null || device.getAddress() == null) {
                    continue;
                }
                String name = null;
                try {
                    name = device.getName();
                } catch (SecurityException ignored) {
                    // имя недоступно без разрешения — покажем MAC
                }
                result.add(new Bonded(name,
                        device.getAddress().toUpperCase(Locale.ROOT)));
            }
        } catch (SecurityException ignored) {
            return result;
        }
        Collections.sort(result, (a, b) ->
                a.displayName().compareToIgnoreCase(b.displayName()));
        return result;
    }
}
