/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import io.github.dimzon.atvremote.core.RemoteTV;

/** Снимок активной сессии ConnectionService для UI (один источник истины). */
public final class SessionSnapshot {
    public final Device device;
    public final RemoteTV.State state;
    public final String stateText;
    public final int reconnectInSeconds;
    public final boolean paired;

    public SessionSnapshot(Device device, RemoteTV.State state, String stateText,
                           int reconnectInSeconds, boolean paired) {
        this.device = device;
        this.state = state;
        this.stateText = stateText == null ? "" : stateText;
        this.reconnectInSeconds = reconnectInSeconds;
        this.paired = paired;
    }
}
