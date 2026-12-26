/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ir.tuya;

import android.content.Context;
import io.github.dimzon.atvremote.core.ProtocolLog;
import io.github.dimzon.atvremote.ir.ConfiguredIrDriver;
import io.github.dimzon.atvremote.ir.IrConfigHost;
import io.github.dimzon.atvremote.ir.IrConfigUi;
import io.github.dimzon.atvremote.ir.IrEmitterRecord;
import io.github.dimzon.atvremote.ir.IrLearner;
import io.github.dimzon.atvremote.ir.IrTransport;

/** Настроенный экземпляр драйвера Tuya (продукт fromJson()). */
public final class ConfiguredTuyaDriver implements ConfiguredIrDriver {
    private final TuyaIrConfig config;
    private TuyaLanSession session;

    public ConfiguredTuyaDriver(TuyaIrConfig config) {
        this.config = config;
    }

    private synchronized TuyaLanSession session(ProtocolLog log) {
        if (session == null) {
            session = new TuyaLanSession(config, log);
        }
        return session;
    }

    @Override
    public String toJson() {
        return config.toJson();
    }

    @Override
    public IrConfigUi createConfigView(Context context, IrConfigHost host) {
        return new TuyaConfigUi(context, host, config);
    }

    @Override
    public IrTransport openTransport(IrEmitterRecord record, ProtocolLog log) {
        return new TuyaIrTransport(record, config, log, session(log));
    }

    @Override
    public IrLearner createLearner() {
        return createLearner(ProtocolLog.NOOP);
    }

    @Override
    public IrLearner createLearner(ProtocolLog log) {
        return new TuyaIrLearner(session(log));
    }
}
