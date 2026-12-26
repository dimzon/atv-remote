/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ir;

import android.view.View;

/**
 * Контракт панели настроек драйвера (аналог WinForms UserControl + I_...).
 * Хост работает только с View и JSON-строкой, не зная внутренний тип конфига.
 */
public interface IrConfigUi {
    View view();

    void load(String json, String name);

    String name();

    String configJson();

    /** null — локально валидно; иначе текст ошибки для пользователя. */
    String validate();

    /** Проверка связи своим протоколом; null — драйвер её не поддерживает. */
    void probe(ProbeCallback callback);

    /**
     * Кандидат endpoint по текущим полям панели для узнавания уже сохранённого
     * излучателя. null — панель этого не умеет.
     */
    default IrEndpointCandidate endpointCandidate() {
        return null;
    }

    boolean isBusy();

    /** Остановить discovery/таймеры/потоки панели. */
    void close();
}
