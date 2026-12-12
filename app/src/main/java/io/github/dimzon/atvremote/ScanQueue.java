/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Общая очередь кандидатов на проверку. Источники (mDNS, запомненные адреса, скан подсети)
 * кладут host:port, один воркер проверяет их по одному — без параллельных TLS-подключений
 * к одному ТВ (на прошивке Ugoos пары connect/disconnect роняют сервис ТВ).
 *
 * <p>Дедупликация: эндпойнт не стоит в очереди дважды и не проверяется чаще, чем раз в
 * {@link #COOLDOWN_MS}. Активный эндпойнт (тот, к которому приложение подключено) не
 * проверяется вовсе. Очередь работает, только пока список ТВ на экране ({@link #setActive}).
 */
final class ScanQueue {
    interface Sink {
        /** Проверить кандидата; выполняется на потоке очереди. */
        void scan(Candidate candidate);

        /** Эндпойнт, к которому приложение сейчас подключено, — его не сканируем. */
        boolean isActiveEndpoint(String host, int port);

        /** Идёт сопряжение — сканирование на паузе, кандидаты ждут в очереди. */
        boolean isPairing();
    }

    static final class Candidate {
        final String host;
        final int port;
        final String name;
        final String source;

        Candidate(String host, int port, String name, String source) {
            this.host = host;
            this.port = port;
            this.name = name;
            this.source = source;
        }
    }

    /** Не проверять один и тот же эндпойнт чаще раза в минуту. */
    private static final long COOLDOWN_MS = 60_000;

    private final Sink sink;
    private final Object lock = new Object();
    /** Ключ — host:port; порядок вставки = порядок проверки. */
    private final LinkedHashMap<String, Candidate> pending = new LinkedHashMap<>();
    private final Map<String, Long> recent = new HashMap<>();
    private boolean active;
    /** Идёт проверка кандидата (очередь ещё не осушилась). */
    private boolean probing;

    ScanQueue(Sink sink) {
        this.sink = sink;
    }

    void start() {
        Thread worker = new Thread(this::loop, "atv-scan-queue");
        worker.setDaemon(true);
        worker.start();
    }

    /** Список на экране — можно проверять; ушёл с экрана — очередь очищается. */
    void setActive(boolean value) {
        synchronized (lock) {
            active = value;
            if (!value) {
                pending.clear();
            }
            lock.notifyAll();
        }
    }

    /** Очередь пуста и проверка не идёт: скан подсети ждёт этого, прежде чем сказать «готово» —
     *  иначе полоса завершается, а кандидаты ещё разбираются, и найденное выглядит отсутствующим. */
    boolean isIdle() {
        synchronized (lock) {
            return pending.isEmpty() && !probing;
        }
    }

    void enqueue(String host, int port, String name, String source) {
        if (host == null) {
            return;
        }
        synchronized (lock) {
            if (!active || sink.isActiveEndpoint(host, port)) {
                return;
            }
            String key = host + ":" + port;
            if (pending.containsKey(key)) {
                return;
            }
            Long last = recent.get(key);
            if (last != null && System.currentTimeMillis() - last < COOLDOWN_MS) {
                return;
            }
            pending.put(key, new Candidate(host, port, name, source));
            lock.notifyAll();
        }
    }

    private void loop() {
        while (true) {
            Candidate candidate;
            synchronized (lock) {
                while (!active || pending.isEmpty() || sink.isPairing()) {
                    try {
                        // Пока ждём конца сопряжения — просыпаемся раз в секунду.
                        lock.wait(1000);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                Iterator<Map.Entry<String, Candidate>> iterator = pending.entrySet().iterator();
                Map.Entry<String, Candidate> entry = iterator.next();
                iterator.remove();
                candidate = entry.getValue();
                if (sink.isActiveEndpoint(candidate.host, candidate.port)) {
                    continue; // пока стоял в очереди — стали активным эндпойнтом
                }
                recent.put(entry.getKey(), System.currentTimeMillis());
                probing = true;
            }
            try {
                sink.scan(candidate);
            } finally {
                synchronized (lock) {
                    probing = false;
                    lock.notifyAll();
                }
            }
        }
    }
}
