/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ir.tuya;

import io.github.dimzon.atvremote.R;
import io.github.dimzon.atvremote.ir.ConfiguredIrDriver;
import io.github.dimzon.atvremote.ir.IrDriverFactory;

/** Фабрика драйвера Tuya LAN: type="tuya" в БД emitters. */
public final class TuyaDriverFactory implements IrDriverFactory {
    @Override
    public String type() {
        return "tuya";
    }

    @Override
    public int labelRes() {
        return R.string.ir_driver_tuya;
    }

    @Override
    public ConfiguredIrDriver fromJson(String json) {
        return new ConfiguredTuyaDriver(TuyaIrConfig.fromJson(json));
    }

    @Override
    public ConfiguredIrDriver createDefault() {
        return new ConfiguredTuyaDriver(TuyaIrConfig.defaultConfig());
    }

    @Override
    public String normalizeJson(String json) {
        return TuyaIrConfig.fromJson(json).toJson();
    }

    @Override
    public String summary(String json) {
        TuyaIrConfig c = TuyaIrConfig.fromJson(json);
        return c.ip + ":" + c.port + " · v" + c.version;
    }

    @Override
    public boolean isComplete(String json) {
        return TuyaIrConfig.fromJson(json).isComplete();
    }

    @Override
    public boolean sameDevice(String a, String b) {
        String da = TuyaIrConfig.fromJson(a).devId.trim();
        String db = TuyaIrConfig.fromJson(b).devId.trim();
        return !da.isEmpty() && da.equalsIgnoreCase(db);
    }
}
