/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package dev.atvremote;

import android.content.Context;
import android.content.SharedPreferences;
import com.google.gson.Gson;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Список ТВ в SharedPreferences (Gson-модель Device снабжена @Keep/@SerializedName). */
public final class DeviceRepository {
    private static final String PREFS = "atv-devices";
    private static final String KEY = "devices";
    private final SharedPreferences prefs;
    private final Gson gson = new Gson();

    public DeviceRepository(Context context) {
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public List<Device> all() {
        String json = prefs.getString(KEY, null);
        if (json == null) {
            return new ArrayList<>();
        }
        try {
            Device[] devices = gson.fromJson(json, Device[].class);
            return devices == null ? new ArrayList<>() : new ArrayList<>(Arrays.asList(devices));
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    public void addOrUpdate(Device device) {
        List<Device> devices = all();
        devices.removeIf(d -> d.key().equals(device.key()));
        devices.add(device);
        prefs.edit().putString(KEY, gson.toJson(devices.toArray(new Device[0]))).apply();
    }

    public void remove(Device device) {
        List<Device> devices = all();
        devices.removeIf(d -> d.key().equals(device.key()));
        prefs.edit().putString(KEY, gson.toJson(devices.toArray(new Device[0]))).apply();
    }
}
