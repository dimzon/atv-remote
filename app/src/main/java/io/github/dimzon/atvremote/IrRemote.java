/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import java.util.LinkedHashMap;
import java.util.Map;

/** Self-contained saved IR remote snapshot. */
public final class IrRemote {
    public final String uid;
    public final String name;
    public final String brand;
    public final String model;
    public final String deviceType;
    public final Map<String, IrSignal> buttons;

    public IrRemote(String uid, String name, String brand, String model,
                    String deviceType, Map<String, IrSignal> buttons) {
        this.uid = uid;
        this.name = name == null ? "" : name;
        this.brand = brand == null ? "" : brand;
        this.model = model == null ? "" : model;
        this.deviceType = deviceType == null ? "" : deviceType;
        this.buttons = buttons == null ? new LinkedHashMap<>() : new LinkedHashMap<>(buttons);
    }

    public boolean has(String key) {
        return buttons.containsKey(key);
    }

    public IrSignal signal(String key) {
        return buttons.get(key);
    }

    public boolean hasPowerAction() {
        return has("power") || (has("power_on") && has("power_off"));
    }

    public boolean hasChannelPair() {
        return has("ch_up") && has("ch_down");
    }

    public boolean hasVolumePair() {
        return has("vol_up") && has("vol_down");
    }

    public boolean canShowMini() {
        return hasPowerAction() && hasChannelPair();
    }
}
