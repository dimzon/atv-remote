/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ir.adbphone;

import io.github.dimzon.atvremote.R;
import io.github.dimzon.atvremote.ir.ConfiguredIrDriver;
import io.github.dimzon.atvremote.ir.IrDriverFactory;

/** Фабрика драйвера ИК-излучателя «телефон с ИК по ADB»: type="adb_phone". */
public final class AdbPhoneDriverFactory implements IrDriverFactory {
    public static final String TYPE = "adb_phone";

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public int labelRes() {
        return R.string.ir_driver_adb_phone;
    }

    @Override
    public ConfiguredIrDriver fromJson(String json) {
        return new ConfiguredAdbPhoneIrDriver(AdbPhoneIrConfig.fromJson(json));
    }

    @Override
    public ConfiguredIrDriver createDefault() {
        return new ConfiguredAdbPhoneIrDriver(AdbPhoneIrConfig.defaultConfig());
    }

    @Override
    public String normalizeJson(String json) {
        return AdbPhoneIrConfig.fromJson(json).toJson();
    }

    @Override
    public String summary(String json) {
        AdbPhoneIrConfig c = AdbPhoneIrConfig.fromJson(json);
        return c.ip + ":" + c.port + " · ADB";
    }

    @Override
    public boolean isComplete(String json) {
        return AdbPhoneIrConfig.fromJson(json).isComplete();
    }

    @Override
    public boolean sameDevice(String a, String b) {
        AdbPhoneIrConfig ca = AdbPhoneIrConfig.fromJson(a);
        AdbPhoneIrConfig cb = AdbPhoneIrConfig.fromJson(b);
        return !ca.ip.isEmpty() && ca.ip.equalsIgnoreCase(cb.ip);
    }
}
