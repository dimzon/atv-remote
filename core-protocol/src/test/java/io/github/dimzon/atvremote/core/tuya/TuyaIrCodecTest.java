/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.tuya;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.Test;

public class TuyaIrCodecTest {
    @Test
    public void identifiesOnlyNecRepeatsWithoutButtonData() {
        assertTrue(TuyaIrCodec.isNecRepeatOnly(TuyaIrCodec.rawBase64ToPulses("ySKrCFEC0Ps=")));
        assertTrue(TuyaIrCodec.isNecRepeatOnly(new int[]{9000, 2250, 560, 64000, 9000, 2250, 560}));
        assertFalse(TuyaIrCodec.isNecRepeatOnly(new int[]{9000, 4500, 560, 64000}));
        assertFalse(TuyaIrCodec.isNecRepeatOnly(new int[]{9000, 2250, 560, 560, 560, 1690, 560, 64000}));
        assertFalse(TuyaIrCodec.isNecRepeatOnly(new int[]{4500, 4500, 560, 40000}));
        assertThrows(IllegalArgumentException.class, () -> TuyaIrCodec.rawBase64ToPulses("AA=="));
    }

    @Test
    public void rawSendGolden() {
        int[] pulses = {9137, 4568, 555, 555, 555, 1690};
        String json = TuyaIrCodec.rawSendJson(pulses);
        JsonObject o = JsonParser.parseString(json).getAsJsonObject();
        assertEquals("send_ir", o.get("control").getAsString());
        assertEquals("", o.get("head").getAsString());
        assertEquals(0, o.get("type").getAsInt());
        assertEquals(300, o.get("delay").getAsInt());
        String key1 = o.get("key1").getAsString();
        assertTrue(key1.startsWith("1"));
        int[] decoded = TuyaIrCodec.rawBase64ToPulses(key1.substring(1));
        assertArrayEquals(pulses, decoded);
    }

    @Test
    public void oddPatternAndLongDurations() {
        int[] pulses = {100, 200, 300, 70000, 40000};
        String key1 = TuyaIrCodec.rawSendJson(pulses)
                .contains("key1") ? extractKey1(TuyaIrCodec.rawSendJson(pulses)) : null;
        int[] decoded = TuyaIrCodec.rawBase64ToPulses(key1.substring(1));
        assertEquals(6, decoded.length); // чётное: добавлена хвостовая пауза
        assertArrayEquals(new int[]{100, 200, 300, 65000, 40000, 40000}, decoded);
    }

    @Test
    public void wrapDp201() {
        JsonObject dps = TuyaIrCodec.wrapDp201("{\"control\":\"study\"}");
        assertEquals("{\"control\":\"study\"}", dps.get("201").getAsString());
    }

    @Test
    public void cloudHeadKeyGolden() {
        String head = "010ecb00000000000700150040015a005600ad062d0e74";
        int[] mute = TuyaIrCodec.headKeyToPulses(head, "01$^002020DF906F@&$%@*");
        assertEquals(72, mute.length);
        assertEquals(9137, mute[0]);
        assertEquals(4568, mute[1]);
        assertEquals(555, mute[2]);
        assertEquals(1690, mute[7]);
        int[] power = TuyaIrCodec.headKeyToPulses(head, "01$^002020DF10EF@&$%@*");
        assertEquals(72, power.length);
        assertEquals(9137, power[0]);
        // Кодируется в готовый raw-паттерн с ограничением хвоста
        String rawJson = TuyaIrCodec.rawSendJson(mute);
        assertTrue(rawJson.contains("\"control\":\"send_ir\""));
        assertTrue(rawJson.contains("\"key1\":\"1"));
    }

    private static String extractKey1(String json) {
        return JsonParser.parseString(json).getAsJsonObject().get("key1").getAsString();
    }
}
