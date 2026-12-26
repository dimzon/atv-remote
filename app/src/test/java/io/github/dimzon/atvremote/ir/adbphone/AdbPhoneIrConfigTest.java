/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ir.adbphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import io.github.dimzon.atvremote.ir.IrDriverFactory;
import io.github.dimzon.atvremote.ir.IrDriverRegistry;
import org.junit.Test;

/** Конфиг и дедупликация драйвера «телефон с ИК по ADB». */
public class AdbPhoneIrConfigTest {
    @Test
    public void normalizeTrimsIpAndFixesPort() {
        AdbPhoneIrConfig c = AdbPhoneIrConfig.fromJson("{\"ip\":\" 192.168.1.50 \",\"port\":0}");
        assertEquals("192.168.1.50", c.ip);
        assertEquals(5555, c.port);
        assertTrue(c.isComplete());
        assertTrue(c.toJson().contains("\"ip\":\"192.168.1.50\""));
        assertFalse(AdbPhoneIrConfig.fromJson("{\"ip\":\"\",\"port\":5555}").isComplete());
    }

    @Test
    public void factoryNormalizesSummarizesAndDeduplicates() {
        IrDriverRegistry.init();
        IrDriverFactory factory = IrDriverRegistry.get(AdbPhoneDriverFactory.TYPE);
        assertNotNull(factory);
        String a = factory.normalizeJson("{\"ip\":\"192.168.1.50\",\"port\":34555}");
        String b = factory.normalizeJson("{\"ip\":\"192.168.1.50\",\"port\":5555}");
        assertEquals("192.168.1.50:34555 · ADB", factory.summary(a));
        assertTrue("same phone, different connect port", factory.sameDevice(a, b));
        assertFalse(factory.sameDevice(a, "{\"ip\":\"192.168.1.51\",\"port\":34555}"));
        assertTrue(factory.isComplete(a));
        assertFalse(factory.isComplete("{\"ip\":\"\",\"port\":5555}"));
    }
}
