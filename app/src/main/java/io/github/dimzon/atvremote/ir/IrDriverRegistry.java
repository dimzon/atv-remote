/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ir;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Реестр фабрик драйверов по ключу emitters.type. */
public final class IrDriverRegistry {
    private static final Map<String, IrDriverFactory> FACTORIES = new LinkedHashMap<>();

    private IrDriverRegistry() {
    }

    public static void register(IrDriverFactory factory) {
        FACTORIES.put(factory.type(), factory);
    }

    public static IrDriverFactory get(String type) {
        return FACTORIES.get(type);
    }

    public static List<IrDriverFactory> all() {
        return Collections.unmodifiableList(new ArrayList<>(FACTORIES.values()));
    }

    /** Инициализация драйверов. Вызывается один раз при старте приложения. */
    public static void init() {
        synchronized (FACTORIES) {
            if (FACTORIES.isEmpty()) {
                register(new io.github.dimzon.atvremote.ir.tuya.TuyaDriverFactory());
                register(new io.github.dimzon.atvremote.ir.adbphone.AdbPhoneDriverFactory());
                // Дальше: register(new BroadlinkDriverFactory()); register(new HttpDriverFactory()); ...
            }
        }
    }
}
