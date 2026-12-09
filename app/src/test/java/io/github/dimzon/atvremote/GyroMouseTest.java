/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Математика гиро-мыши без Android: вектор поворота (кватернион устройство→мир) →
 * направление указателя (yaw/pitch). Мир: X восток, Y север, Z вверх; указатель —
 * задняя камера (0,0,-1) в координатах устройства.
 *
 * <p>Базовая ориентация «держу телефон как пульт, камера смотрит на север горизонтально»:
 * поворот вокруг X на +90° (device Y → world Z, device Z → world -Y).
 */
public class GyroMouseTest {
    private static final double EPS = 1e-3;
    /** Телефон-пульт: камера горизонтально на север. */
    private static final float[] BASE = axisAngle(1, 0, 0, Math.toRadians(90));

    @Test
    public void pointingNorthHorizontallyHasZeroAngles() {
        double[] angles = GyroMouse.pointerAngles(BASE);
        assertTrue(angles != null);
        assertEquals(0, angles[0], EPS); // yaw
        assertEquals(0, angles[1], EPS); // pitch
    }

    @Test
    public void yawRightTurnsPointerEast() {
        // Поворот вокруг мировой вертикали (Z) на -30° = вправо (север → восток).
        float[] q = multiply(axisAngle(0, 0, 1, Math.toRadians(-30)), BASE);
        double[] angles = GyroMouse.pointerAngles(q);
        assertTrue(angles != null);
        assertEquals(Math.toRadians(30), angles[0], EPS);
        assertEquals(0, angles[1], EPS);
    }

    @Test
    public void pitchUpRaisesPointer() {
        // Наклон указателя вверх на 20° — поворот вокруг восточной оси (X).
        float[] q = multiply(axisAngle(1, 0, 0, Math.toRadians(20)), BASE);
        double[] angles = GyroMouse.pointerAngles(q);
        assertTrue(angles != null);
        assertEquals(0, angles[0], EPS);
        assertEquals(Math.toRadians(20), angles[1], EPS);
    }

    @Test
    public void flatOnBackPointsDown() {
        double[] angles = GyroMouse.pointerAngles(new float[]{0f, 0f, 0f, 1f});
        assertTrue(angles != null);
        assertEquals(0, angles[0], EPS);
        assertEquals(-Math.PI / 2, angles[1], EPS);
    }

    @Test
    public void wrapNormalizesAcrossPiBoundary() {
        assertEquals(0, GyroMouse.wrap(2 * Math.PI), 1e-9);
        assertEquals(Math.PI - 0.1, GyroMouse.wrap(-Math.PI - 0.1), 1e-9);
        assertEquals(0.3, GyroMouse.wrap(2 * Math.PI + 0.3), 1e-9);
    }

    @Test
    public void invalidQuaternionRejected() {
        assertNull(GyroMouse.pointerAngles(null));
        assertNull(GyroMouse.pointerAngles(new float[]{0f, 0f, 0f, 0f}));
    }

    // ------------------------------------------------------------------ кватернионы для тестов

    private static float[] axisAngle(float x, float y, float z, double angle) {
        double s = Math.sin(angle / 2);
        return new float[]{(float) (x * s), (float) (y * s), (float) (z * s),
                (float) Math.cos(angle / 2)};
    }

    /** a ⊗ b (сначала b, потом a). */
    private static float[] multiply(float[] a, float[] b) {
        return new float[]{
                a[3] * b[0] + a[0] * b[3] + a[1] * b[2] - a[2] * b[1],
                a[3] * b[1] - a[0] * b[2] + a[1] * b[3] + a[2] * b[0],
                a[3] * b[2] + a[0] * b[1] - a[1] * b[0] + a[2] * b[3],
                a[3] * b[3] - a[0] * b[0] - a[1] * b[1] - a[2] * b[2]};
    }
}
