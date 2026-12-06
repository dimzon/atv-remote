/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import java.util.ArrayList;
import java.util.List;

/** Кольцевой буфер трейса протокола (замена мок-серверу при отладке на боксе). */
public final class ProtocolLogStore {
    private static final int LIMIT = 300;
    private static final ProtocolLogStore INSTANCE = new ProtocolLogStore();
    private final List<String> lines = new ArrayList<>();

    private ProtocolLogStore() {
    }

    public static ProtocolLogStore get() {
        return INSTANCE;
    }

    public synchronized void log(String message) {
        lines.add(message);
        if (lines.size() > LIMIT) {
            lines.remove(0);
        }
    }

    public synchronized String snapshot() {
        StringBuilder sb = new StringBuilder();
        for (String line : lines) {
            sb.append(line).append('\n');
        }
        return sb.toString();
    }

    public synchronized void clear() {
        lines.clear();
    }
}
