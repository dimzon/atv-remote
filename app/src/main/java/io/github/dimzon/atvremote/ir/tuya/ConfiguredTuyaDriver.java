/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ir.tuya;

import android.content.Context;
import io.github.dimzon.atvremote.core.ProtocolLog;
import io.github.dimzon.atvremote.core.tuya.TuyaLanClient;
import io.github.dimzon.atvremote.ir.ConfiguredIrDriver;
import io.github.dimzon.atvremote.ir.IrConfigHost;
import io.github.dimzon.atvremote.ir.IrConfigUi;
import io.github.dimzon.atvremote.ir.IrEmitterRecord;
import io.github.dimzon.atvremote.ir.IrEndpointCandidate;
import io.github.dimzon.atvremote.ir.IrLearner;
import io.github.dimzon.atvremote.ir.IrTransport;
import java.io.IOException;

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

    @Override
    public String adoptEndpoint(IrEndpointCandidate candidate) {
        if (candidate == null || !config.isComplete()) {
            return null;
        }
        if (candidate.hasDeviceId()) {
            if (!candidate.deviceId.equalsIgnoreCase(config.devId.trim())) {
                return null;
            }
            return updatedJson(candidate, true);
        }
        if (!candidate.hasHost()) {
            return null;
        }
        int port = candidate.port > 0 ? candidate.port : config.port;
        if (!probeAt(candidate.host, port)) {
            return null;
        }
        return updatedJson(candidate, false);
    }

    private String updatedJson(IrEndpointCandidate candidate, boolean takeVersion) {
        TuyaIrConfig next = TuyaIrConfig.fromJson(config.toJson());
        if (candidate.hasHost()) {
            next.ip = candidate.host;
        }
        if (candidate.port > 0) {
            next.port = candidate.port;
        }
        if (takeVersion && ("3.3".equals(candidate.version) || "3.5".equals(candidate.version))) {
            next.version = candidate.version;
        }
        if (candidate.hasLocalKey()) {
            next.localKey = candidate.localKey;
        }
        return next.toJson();
    }

    private boolean probeAt(String host, int port) {
        TuyaLanClient.Version v = "3.3".equals(config.version)
                ? TuyaLanClient.Version.V3_3 : TuyaLanClient.Version.V3_5;
        try (TuyaLanClient client = new TuyaLanClient(host, port, config.devId,
                config.localKey, v, ProtocolLog.NOOP)) {
            client.setTimeouts(1500, 1500, 1500);
            client.probe();
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }
}
