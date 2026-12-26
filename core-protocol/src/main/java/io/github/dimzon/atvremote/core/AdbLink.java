/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import java.io.Closeable;
import java.io.IOException;

/**
 * Транспорт ADB независимо от того, поверх классического TCP (5555, RSA-AUTH)
 * или поверх TLS 1.3 (STLS, wireless debugging). Выше лежат RemoteTvAdb и
 * драйвер ИК-эмиттера — они пишут инжектору строки и не знают про шифрование канала.
 */
public interface AdbLink extends Closeable {
    @Override
    void close();

    String shell(String command) throws IOException;

    /** Открыть shell-сервис (например {@code shell:CLASSPATH=... app_process ...}). */
    default AdbStream openShell(String service) throws IOException {
        return openStream(service);
    }

    /** Открыть любой стрим-сервис ({@code shell:...}, {@code tcp:...}). */
    AdbStream openStream(String service) throws IOException;
}
