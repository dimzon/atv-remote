/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import org.junit.Test;

public class IrSignalHashIndexTest {
    @Test
    public void shapeHashMatchesAcrossCarrierAndJitterAndRepeatTail() {
        // Сигнал LG Tuya (38 кГц, 72 элемента с NEC-повтором и хвостом 40000 мкс)
        int[] tuya = {
                9137, 4568,
                555, 555, 555, 555, 555, 1690, 555, 555,
                555, 555, 555, 555, 555, 555, 555, 555,
                555, 1690, 555, 1690, 555, 555, 555, 1690,
                555, 1690, 555, 1690, 555, 1690, 555, 1690,
                555, 555, 555, 555, 555, 555, 555, 555,
                555, 1690, 555, 555, 555, 555, 555, 555,
                555, 1690, 555, 1690, 555, 1690, 555, 1690,
                555, 555, 555, 1690, 555, 1690, 555, 1690,
                555, 41748,
                9137, 2271, 555, 40000
        };
        // Аналог из каталога (37.94 кГц, джиттер длительностей, хвост 96033 мкс)
        int[] catalog = {
                9005, 4526,
                539, 596, 539, 596, 539, 1704, 539, 595,
                539, 596, 538, 596, 539, 596, 539, 596,
                539, 1704, 539, 1704, 539, 596, 539, 1704,
                539, 1704, 539, 1704, 539, 1703, 539, 1704,
                539, 596, 538, 596, 539, 596, 539, 596,
                539, 1704, 538, 596, 539, 596, 539, 596,
                538, 1704, 539, 1703, 539, 1704, 539, 1703,
                539, 596, 539, 1704, 539, 1704, 539, 1704,
                539, 40029,
                9005, 2284, 539, 96033
        };
        // Без хвостового повтора (68 элементов)
        int[] noRepeat = Arrays.copyOf(catalog, 67);
        noRepeat = Arrays.copyOf(noRepeat, 68);
        noRepeat[67] = 45000;

        long hTuya = IrSignalHashIndex.shapeHash(38000, tuya);
        long hCat = IrSignalHashIndex.shapeHash(37940, catalog);
        long hNoRep = IrSignalHashIndex.shapeHash(37700, noRepeat);

        assertNotEquals(0L, hTuya);
        assertEquals(hTuya, hCat);
        assertEquals(hTuya, hNoRep);
        // Та же форма, но другой диапазон несущей — не совпадение.
        assertNotEquals(hTuya, IrSignalHashIndex.shapeHash(36000, tuya));
        assertNotEquals(hTuya, IrSignalHashIndex.shapeHash(40000, tuya));
        assertNotEquals(hTuya, IrSignalHashIndex.shapeHash(56000, tuya));
        assertNotEquals(hTuya, IrSignalHashIndex.shapeHash(460000, tuya));
    }

    @Test
    public void shapeHashDistinguishesDifferentButtonCodes() {
        int[] btn0 = new int[68];
        int[] btn1 = new int[68];
        btn0[0] = btn1[0] = 9000;
        btn0[1] = btn1[1] = 4500;
        for (int i = 2; i < 66; i += 2) {
            btn0[i] = btn1[i] = 560;
            btn0[i + 1] = 560;
            btn1[i + 1] = (i == 2) ? 1690 : 560;
        }
        btn0[66] = btn1[66] = 560;
        btn0[67] = btn1[67] = 40000;

        assertNotNull(IrSignalHashIndex.normalizeShape(btn0));
        assertNotEquals(IrSignalHashIndex.shapeHash(38000, btn0),
                IrSignalHashIndex.shapeHash(38000, btn1));
        assertTrue(IrSignalHashIndex.shapeHash(38000, btn0) != 0L);
    }

    @Test
    public void lowerQuartileKeepsMultiLevelBodyDistinct() {
        // Реальные коды из каталога MIT (Cisco/Arris, 36 кГц): отличаются одним
        // импульсом 610 vs 776 мкс. При unit=медиана (610) оба схлопывались в 1,1,1…
        int[] codeA = {693, 443, 776, 610, 443, 776, 443, 443, 443, 443, 776, 610,
                776, 443, 443, 443, 610, 92412};
        int[] codeB = {693, 443, 776, 610, 443, 776, 443, 443, 443, 443, 776, 610,
                776, 443, 443, 443, 776, 92412};
        long ha = IrSignalHashIndex.shapeHash(36045, codeA);
        long hb = IrSignalHashIndex.shapeHash(36045, codeB);
        assertNotEquals(0L, ha);
        assertNotEquals(0L, hb);
        assertNotEquals(ha, hb);
    }

    @Test
    public void shortWeirdPulsesDoNotCollapseToZeroShape() {
        int[] a = {26, 289, 26, 105, 26, 105, 26, 210, 26, 105, 26, 105, 26, 210, 26, 105};
        int[] b = {26, 105, 26, 289, 26, 105, 26, 210, 26, 105, 26, 105, 26, 210, 26, 105};
        long ha = IrSignalHashIndex.shapeHash(38000, a);
        long hb = IrSignalHashIndex.shapeHash(38000, b);
        assertNotEquals(0L, ha);
        assertNotEquals(0L, hb);
        assertNotEquals(ha, hb);
    }
}
