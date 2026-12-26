/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import java.io.Closeable;
import java.io.IOException;

/** Долгоживущий стрим ADB (shell или tcp) с построчной записью и счётчиком ack. */
public interface AdbStream extends Closeable {
    void writeLine(String line) throws IOException;

    long ackCount();

    boolean awaitAck(long since, long timeoutMs);

    /** Накопленный вывод стрима текстом (для разбора ответов helper'а). */
    String capturedOutput();

    boolean isClosed();

    @Override
    void close();
}
