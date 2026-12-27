/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Чистая app-логика Bluetooth-устройств (без Android API). */
public class BtAppLogicTest {

    @Test
    public void deviceDetectsBluetoothProtocol() {
        Device bt = new Device("TV box", "AA:BB:CC:DD:EE:FF", 0);
        bt.protocol = "bt";
        assertTrue(bt.isBluetooth());
        assertEquals("AA:BB:CC:DD:EE:FF:0:bt", bt.uiKey());
        assertEquals("android_tv", bt.btProfile);

        Device network = new Device("TV", "192.168.1.21", 6466);
        assertFalse(network.isBluetooth());
    }

    @Test
    public void protocolLabelForBluetooth() {
        assertEquals("Bluetooth", ProtocolNames.label("bt"));
        assertEquals("", ProtocolNames.label(null));
    }
}
