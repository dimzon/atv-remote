/*
 * ATV Remote — собственный пульт для ТВ-боксов Android TV.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Матрица capability-флагов протоколов, по которым UI скрывает/показывает функции. */
public class RemoteTvCapabilitiesTest {
    private static final class SilentListener implements RemoteTV.Listener {
        @Override public void onState(RemoteTV.State state, String detail) { }
        @Override public void onIdentityChanged() { }
        @Override public void onVoiceStarted() { }
        @Override public void onVoiceStopped() { }
        @Override public void onVoiceFailed(String reason) { }
    }

    private static RemoteTV create(String protocol) throws Exception {
        return RemoteTV.create(protocol, "127.0.0.1", 6466, "test",
                IdentityStore.generate("test"), ProtocolLog.NOOP, new SilentListener());
    }

    @Test
    public void textCapabilityMatrix() throws Exception {
        assertTrue(create(RemoteTV.LEGACY).supportsText());
        assertTrue(create(RemoteTV.V2).supportsText());
        assertTrue(create(RemoteTV.UGOOS).supportsText());
        assertFalse(create(RemoteTV.CETUS).supportsText());
        assertFalse(create(RemoteTV.ZANK).supportsText());
        assertTrue(create(RemoteTV.ADB).supportsText());
        assertTrue(create(RemoteTV.DROIDMOTE).supportsText());
        assertTrue(create(RemoteTV.TVQA).supportsText());
    }
}
