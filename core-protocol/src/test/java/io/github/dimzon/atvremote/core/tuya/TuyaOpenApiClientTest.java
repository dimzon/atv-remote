/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.tuya;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import org.junit.Test;

public class TuyaOpenApiClientTest {
    @Test
    public void signatureGolden() throws IOException {
        String sts = TuyaOpenApiClient.stringToSign(
                "GET", null, "", "/v1.0/token?grant_type=1");
        assertEquals("GET\n"
                + "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
                + "\n\n/v1.0/token?grant_type=1", sts);
        assertEquals("9395388990DFD1BB561D3F448D93A5C6BF5F5871F28164A6CCE41871BA1E86B6",
                TuyaOpenApiClient.sign("test_secret", "test_client_id", null, 1700000000000L, sts));
    }

    @Test
    public void regionHosts() {
        assertEquals("openapi.tuyaeu.com", new TuyaOpenApiClient("a", "b", "eu", null).host());
        assertEquals("openapi.tuyaus.com", new TuyaOpenApiClient("a", "b", "us", null).host());
        assertEquals("openapi.tuyacn.com", new TuyaOpenApiClient("a", "b", "cn", null).host());
        assertEquals("openapi-sg.iotbing.com", new TuyaOpenApiClient("a", "b", "sg", null).host());
        assertEquals("openapi.tuyaeu.com", new TuyaOpenApiClient("a", "b", "unknown", null).host());
        assertTrue(new TuyaOpenApiClient("a", "b", "EU", null).host().equals("openapi.tuyaeu.com"));
    }
}
