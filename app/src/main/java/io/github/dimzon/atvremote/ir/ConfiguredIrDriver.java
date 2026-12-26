/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ir;

import android.content.Context;
import io.github.dimzon.atvremote.core.ProtocolLog;

/**
 * Настроенный экземпляр драйвера (промежуточная сущность между JSON и продуктами).
 * Производит сколько угодно полиморфных продуктов: панель настроек, транспорт,
 * при необходимости — обучение/диагностику.
 */
public interface ConfiguredIrDriver {
    String toJson();

    IrConfigUi createConfigView(Context context, IrConfigHost host);

    IrTransport openTransport(IrEmitterRecord record, ProtocolLog log);

    default IrLearner createLearner() {
        return null;
    }

    default IrLearner createLearner(ProtocolLog log) {
        return createLearner();
    }

    /**
     * Узнать в кандидате уже известное устройство и вернуть обновлённый JSON
     * (ip/port/version/...), либо null — это не наше устройство.
     *
     * <p>Если у кандидата нет deviceId, драйвер вправе проверить адрес сетевым
     * probe без отправки ИК. Такие вызовы должны идти не с main-потока.
     */
    default String adoptEndpoint(IrEndpointCandidate candidate) {
        return null;
    }
}
