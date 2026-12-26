/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ir.adbphone;

import android.content.Context;
import io.github.dimzon.atvremote.core.ProtocolLog;
import io.github.dimzon.atvremote.ir.ConfiguredIrDriver;
import io.github.dimzon.atvremote.ir.IrConfigHost;
import io.github.dimzon.atvremote.ir.IrConfigUi;
import io.github.dimzon.atvremote.ir.IrEmitterRecord;
import io.github.dimzon.atvremote.ir.IrEndpointCandidate;
import io.github.dimzon.atvremote.ir.IrTransport;

/** Настроенный драйвер «телефон с ИК по ADB» (продукт fromJson()). */
public final class ConfiguredAdbPhoneIrDriver implements ConfiguredIrDriver {
    private final AdbPhoneIrConfig config;

    public ConfiguredAdbPhoneIrDriver(AdbPhoneIrConfig config) {
        this.config = config == null ? AdbPhoneIrConfig.defaultConfig() : config;
    }

    @Override
    public String toJson() {
        return config.toJson();
    }

    @Override
    public IrConfigUi createConfigView(Context context, IrConfigHost host) {
        return new AdbPhoneConfigUi(context, host, config);
    }

    @Override
    public IrTransport openTransport(IrEmitterRecord record, ProtocolLog log) {
        return new AdbPhoneIrTransport(record, config, log);
    }

    @Override
    public String adoptEndpoint(IrEndpointCandidate candidate) {
        if (candidate == null || config.ip == null || config.ip.isEmpty()) {
            return null;
        }
        if (!candidate.hasHost() || !config.ip.equalsIgnoreCase(candidate.host)) {
            return null;
        }
        AdbPhoneIrConfig next = AdbPhoneIrConfig.fromJson(config.toJson());
        if (candidate.port > 0) {
            next.port = candidate.port;
        }
        return next.toJson();
    }
}
