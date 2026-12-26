/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.dimzon.atvremote.ir.IrEndpointCandidate;
import io.github.dimzon.atvremote.ir.tuya.ConfiguredTuyaDriver;
import io.github.dimzon.atvremote.ir.tuya.TuyaIrConfig;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

public final class IrEndpointAdoptTest {
    private static final String JSON = "{\"v\":1,\"ip\":\"192.168.1.209\","
            + "\"port\":6668,\"version\":\"3.5\",\"devId\":\"dev-abc\","
            + "\"localKey\":\"0123456789abcdef\"}";

    @Test
    public void adoptsSameDevIdAndUpdatesEndpoint() {
        ConfiguredTuyaDriver driver = new ConfiguredTuyaDriver(TuyaIrConfig.fromJson(JSON));
        String updated = driver.adoptEndpoint(new IrEndpointCandidate(
                "DEV-ABC", "192.168.1.210", 6669, "3.3", ""));
        assertNotNull(updated);
        JsonObject o = JsonParser.parseString(updated).getAsJsonObject();
        assertEquals("192.168.1.210", o.get("ip").getAsString());
        assertEquals(6669, o.get("port").getAsInt());
        assertEquals("3.3", o.get("version").getAsString());
        assertEquals("dev-abc", o.get("devId").getAsString());
        assertEquals("0123456789abcdef", o.get("localKey").getAsString());
    }

    @Test
    public void rejectsDifferentDevId() {
        ConfiguredTuyaDriver driver = new ConfiguredTuyaDriver(TuyaIrConfig.fromJson(JSON));
        assertNull(driver.adoptEndpoint(new IrEndpointCandidate(
                "dev-other", "192.168.1.210", 6668, "3.5", "")));
    }

    @Test
    public void cloudCandidateUpdatesKeyAndVersionButKeepsIpWhenMissing() {
        ConfiguredTuyaDriver driver = new ConfiguredTuyaDriver(TuyaIrConfig.fromJson(JSON));
        String updated = driver.adoptEndpoint(new IrEndpointCandidate(
                "dev-abc", "", 0, "3.3", "fedcba9876543210"));
        assertNotNull(updated);
        JsonObject o = JsonParser.parseString(updated).getAsJsonObject();
        assertEquals("192.168.1.209", o.get("ip").getAsString());
        assertEquals(6668, o.get("port").getAsInt());
        assertEquals("3.3", o.get("version").getAsString());
        assertEquals("fedcba9876543210", o.get("localKey").getAsString());
    }
}
