/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ir;

import android.content.Context;
import android.util.Log;
import io.github.dimzon.atvremote.IrEmitter;
import io.github.dimzon.atvremote.ProtocolLogStore;
import io.github.dimzon.atvremote.R;
import io.github.dimzon.atvremote.UiSettings;
import io.github.dimzon.atvremote.core.ProtocolLog;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * App-level реестр ИК-излучателей и их живых транспортов (аналог ProtocolLogStore).
 *
 * <p>Переиспользует сессии между экранами: экран ИК-пульта не закрывает TCP-соединение
 * сетевого хаба при onDestroy. Выбор: uiDefaultEmitter → встроенный телефон → первый
 * сетевой. При ошибке отправки выбранного излучателя подмена на другой не выполняется.
 */
public final class IrEmitterManager {
    private static final String TAG = "AtvRemote";
    private static final IrEmitterManager INSTANCE = new IrEmitterManager();

    private Context app;
    private IrEmitterStore store;
    private UiSettings settings;
    private final ProtocolLog log = message -> {
        Log.i(TAG, message);
        ProtocolLogStore.get().log(message);
    };
    private final Map<String, IrTransport> active = new LinkedHashMap<>();
    private final Map<String, ConfiguredIrDriver> drivers = new LinkedHashMap<>();
    private PhoneIrTransport phone;

    private IrEmitterManager() {
    }

    public static IrEmitterManager get() {
        return INSTANCE;
    }

    public synchronized void init(Context context) {
        if (app != null) {
            return;
        }
        app = context.getApplicationContext();
        IrDriverRegistry.init();
        store = new IrEmitterStore(app);
        settings = new UiSettings(app);
    }

    public IrEmitterStore store() {
        ensure();
        return store;
    }

    /** Контекст приложения (для драйверов, которым нужны SharedPreferences/identity). */
    public Context context() {
        ensure();
        return app;
    }

    public String displayName(IrTransport transport) {
        ensure();
        if (transport == null) {
            return "";
        }
        if ("phone".equals(transport.id())) {
            return app.getString(R.string.ir_emitter_phone);
        }
        return transport.displayName();
    }

    public String typeLabel(String type) {
        ensure();
        IrDriverFactory f = IrDriverRegistry.get(type);
        return f == null ? type : app.getString(f.labelRes());
    }

    public String summary(IrEmitterRecord record) {
        ensure();
        IrDriverFactory f = IrDriverRegistry.get(record.type);
        return f == null ? record.type : f.summary(record.json);
    }

    public synchronized List<IrTransport> transports() {
        ensure();
        List<IrTransport> out = new ArrayList<>();
        if (IrEmitter.isAvailable(app)) {
            out.add(phoneTransport());
        }
        for (IrEmitterRecord r : store.list()) {
            IrTransport t = open(r);
            if (t != null) {
                out.add(t);
            }
        }
        return out;
    }

    /** Активный излучатель по настройке по умолчанию (или авто). */
    public synchronized IrTransport resolve() {
        ensure();
        String pref = settings.irDefaultEmitter();
        if (pref == null || pref.isEmpty() || "phone".equals(pref)) {
            return resolveAuto();
        }
        if ("0".equals(pref)) {
            return phoneTransport();
        }
        try {
            long uid = Long.parseLong(pref);
            IrEmitterRecord r = store.get(uid);
            if (r != null) {
                IrTransport t = open(r);
                if (t != null) {
                    return t;
                }
            }
        } catch (NumberFormatException ignored) {
        }
        return resolveAuto();
    }

    private IrTransport resolveAuto() {
        if (IrEmitter.isAvailable(app)) {
            return phoneTransport();
        }
        for (IrEmitterRecord r : store.list()) {
            IrTransport t = open(r);
            if (t != null) {
                return t;
            }
        }
        return phoneTransport();
    }

    public synchronized IrTransport byId(String id) {
        ensure();
        if ("phone".equals(id) || "0".equals(id)) {
            return phoneTransport();
        }
        if (id == null) {
            return null;
        }
        try {
            IrEmitterRecord r = store.get(Long.parseLong(id));
            return r == null ? null : open(r);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Поиск излучателя, поддерживающего обучение (или null). */
    public synchronized IrTransport firstLearnerTransport() {
        ensure();
        for (IrTransport t : transports()) {
            if (t.supportsLearning() && learnerFor(t.id()) != null) {
                return t;
            }
        }
        return null;
    }

    /** Имя драйвера или телефонного передатчика. */
    public String capabilitySummary(IrTransport transport) {
        ensure();
        if (transport == null) {
            return "";
        }
        return app.getString(transport.supportsLearning()
                ? R.string.ir_emitter_cap_learn : R.string.ir_emitter_cap_send);
    }

    /** Обучатель выбранного излучателя или null, если драйвер не умеет учить. */
    public synchronized IrLearner learnerFor(String emitterId) {
        ensure();
        if (emitterId == null || emitterId.isEmpty()
                || "phone".equals(emitterId) || "0".equals(emitterId)) {
            return null;
        }
        final long uid;
        try {
            uid = Long.parseLong(emitterId);
        } catch (NumberFormatException e) {
            return null;
        }
        IrEmitterRecord record = store.get(uid);
        if (record == null) {
            return null;
        }
        ConfiguredIrDriver driver = driver(record);
        if (driver == null) {
            return null;
        }
        try {
            return driver.createLearner(log);
        } catch (RuntimeException e) {
            Log.w(TAG, "ir learner init failed: uid=" + uid + " type=" + record.type, e);
            return null;
        }
    }

    public synchronized void invalidate(long uid) {
        if (app == null) {
            return;
        }
        resetRuntime(uid);
        String pref = settings.irDefaultEmitter();
        if (Long.toString(uid).equals(pref)) {
            settings.setIrDefaultEmitter("");
        }
    }

    private void resetRuntime(long uid) {
        String key = Long.toString(uid);
        drivers.remove(key);
        IrTransport old = active.remove(key);
        if (old != null) {
            old.close();
        }
    }

    /**
     * Найти среди сохранённых излучателей того же типа уже известное устройство,
     * обновить его JSON в БД и сбросить рантайм-кэш. UID и имя сохраняются.
     *
     * <p>Если у кандидата нет deviceId, драйвер может проверить адрес сетевым
     * probe без отправки ИК — вызывать не с main-потока.
     */
    public synchronized IrEmitterRecord adoptExisting(String type, IrEndpointCandidate candidate,
                                                      long excludeUid) {
        ensure();
        if (type == null || candidate == null) {
            return null;
        }
        for (IrEmitterRecord record : store.list()) {
            if (record == null || record.uid == excludeUid || !type.equals(record.type)) {
                continue;
            }
            ConfiguredIrDriver driver = driver(record);
            if (driver == null) {
                continue;
            }
            String updated;
            try {
                updated = driver.adoptEndpoint(candidate);
            } catch (RuntimeException e) {
                Log.w(TAG, "ir emitter adopt failed: uid=" + record.uid + " type=" + record.type, e);
                continue;
            }
            if (updated == null || updated.trim().isEmpty()) {
                continue;
            }
            if (updated.equals(record.json)) {
                return record;
            }
            if (!store.update(record.uid, record.name, record.type, updated)) {
                continue;
            }
            resetRuntime(record.uid);
            return new IrEmitterRecord(record.uid, record.name, record.type, updated);
        }
        return null;
    }

    public synchronized IrEmitterRecord adoptExisting(String type, IrEndpointCandidate candidate) {
        return adoptExisting(type, candidate, -1L);
    }

    /** Пересоздать транспорт (после редактирования конфига). */
    public synchronized IrTransport reopen(IrEmitterRecord record) {
        invalidate(record.uid);
        return open(record);
    }

    private IrTransport phoneTransport() {
        if (phone == null) {
            phone = new PhoneIrTransport(app);
            active.put("phone", phone);
        }
        return phone;
    }

    private ConfiguredIrDriver driver(IrEmitterRecord record) {
        String key = record.transportId();
        ConfiguredIrDriver cached = drivers.get(key);
        if (cached != null) {
            return cached;
        }
        IrDriverFactory factory = IrDriverRegistry.get(record.type);
        if (factory == null) {
            return null;
        }
        try {
            ConfiguredIrDriver driver = factory.fromJson(record.json);
            drivers.put(key, driver);
            return driver;
        } catch (RuntimeException e) {
            Log.w(TAG, "ir emitter init failed: uid=" + record.uid + " type=" + record.type, e);
            return null;
        }
    }

    private IrTransport open(IrEmitterRecord record) {
        String key = record.transportId();
        IrTransport cached = active.get(key);
        if (cached != null) {
            return cached;
        }
        ConfiguredIrDriver driver = driver(record);
        if (driver == null) {
            return null;
        }
        try {
            IrTransport t = driver.openTransport(record, log);
            active.put(key, t);
            return t;
        } catch (RuntimeException e) {
            Log.w(TAG, "ir emitter init failed: uid=" + record.uid + " type=" + record.type, e);
            return null;
        }
    }

    private void ensure() {
        if (app == null) {
            throw new IllegalStateException("IrEmitterManager.init(context) not called");
        }
    }
}
