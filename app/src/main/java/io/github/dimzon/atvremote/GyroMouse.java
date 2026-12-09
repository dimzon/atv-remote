/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;

/**
 * Гиро-мышь: телефон как «воздушный пульт» — куда наклоняешь, туда едет курсор.
 *
 * <p>Математика чистая и JVM-тестируемая: вектор поворота Android — единичный кватернион
 * (x,y,z,w), который переводит координаты устройства в мировой базис (X восток, Y север,
 * Z вверх). «Куда указывает телефон» — направление задней камеры (0,0,-1): поворачиваем
 * его кватернионом и берём yaw = atan2(x, y), pitch = asin(z). Дельты углов между
 * сэмплами переводятся в доли экрана: полный экран по X — ~90° поворота, по Y — ~60°.
 *
 * <p>Сенсор — {@code TYPE_GAME_ROTATION_VECTOR} (не дрейфует от магнитометра), запасной —
 * {@code TYPE_ROTATION_VECTOR}, потом наклон по акселерометру. Мёртвая зона и сглаживание —
 * против дрожания; отправка курсора — не чаще раза в {@link #SEND_INTERVAL_MS}.
 */
public final class GyroMouse {
    /** Доля экрана за радиан поворота по горизонтали (π/2 → экран за 90°). */
    static final double SCREEN_PER_RADIAN_X = 2.0 / Math.PI;
    /** Доля экрана за радиан по вертикали (экран за ~60°). */
    static final double SCREEN_PER_RADIAN_Y = 3.0 / Math.PI;
    /** Мёртвая зона на сэмпл, радианы (~0.09°): ниже — считаем дрожанием. */
    static final double DEAD_ZONE_RAD = 0.0015;
    private static final long SEND_INTERVAL_MS = 45;
    /** Наклон по акселерометру: градусы наклона → доля экрана. */
    private static final double TILT_SCREEN_PER_RADIAN = 2.0 / Math.PI;

    /** Куда отдавать дельты курсора (доли экрана). */
    public interface Listener {
        void onMove(float dx, float dy);
    }

    private final SensorManager sensors;
    private final Listener listener;
    private Sensor sensor;
    private boolean tiltMode;
    private boolean enabled;
    /** Последние углы указателя; NaN — «ещё не было сэмпла». */
    private double lastYaw = Double.NaN;
    private double lastPitch = Double.NaN;
    private float lastTiltX = Float.NaN;
    private float lastTiltY = Float.NaN;
    private long lastSendAt;
    private float pendingX;
    private float pendingY;

    /** Состояние сенсоров: обработчик; сама логика — в статических методах ниже. */
    private final SensorEventListener handler = new SensorEventListener() {
        @Override
        public void onSensorChanged(SensorEvent event) {
            if (!enabled || event.values.length < 3) {
                return;
            }
            if (tiltMode) {
                tilt(event.values[0], event.values[1], event.values[2], event.timestamp);
            } else {
                rotation(event.values[0], event.values[1], event.values[2],
                        event.values.length > 3 ? event.values[3] : 0f);
            }
        }

        @Override
        public void onAccuracyChanged(Sensor sensor, int accuracy) {
        }
    };

    public GyroMouse(Context context, Listener listener) {
        this.sensors = (SensorManager) context.getSystemService(Context.SENSOR_SERVICE);
        this.listener = listener;
    }

    /** Есть ли у телефона подходящий сенсор (иначе чип «ГИРО» не показываем). */
    public boolean available() {
        return sensors != null && pickSensor() != null;
    }

    /** Включить: регистрируем сенсор; дельты пойдут в Listener. */
    public void enable() {
        if (enabled && sensor != null) {
            return;
        }
        Sensor chosen = sensors == null ? null : pickSensor();
        if (chosen == null) {
            return;
        }
        sensor = chosen;
        tiltMode = chosen.getType() == Sensor.TYPE_ACCELEROMETER;
        lastYaw = Double.NaN;
        lastPitch = Double.NaN;
        lastTiltX = Float.NaN;
        lastTiltY = Float.NaN;
        pendingX = 0f;
        pendingY = 0f;
        enabled = true;
        sensors.registerListener(handler, chosen, SensorManager.SENSOR_DELAY_GAME);
    }

    public void disable() {
        enabled = false;
        if (sensors != null) {
            sensors.unregisterListener(handler);
        }
    }

    public boolean enabled() {
        return enabled;
    }

    private Sensor pickSensor() {
        Sensor game = sensors.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR);
        if (game != null) {
            return game;
        }
        Sensor rotation = sensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
        if (rotation != null) {
            return rotation;
        }
        return sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
    }

    private void rotation(float x, float y, float z, float w) {
        double[] angles = pointerAngles(new float[]{x, y, z, w == 0f ? 1f : w});
        if (angles == null) {
            return;
        }
        if (Double.isNaN(lastYaw)) {
            lastYaw = angles[0];
            lastPitch = angles[1];
            return;
        }
        double dYaw = wrap(angles[0] - lastYaw);
        double dPitch = angles[1] - lastPitch;
        lastYaw = angles[0];
        lastPitch = angles[1];
        enqueue(dYaw, -dPitch, SCREEN_PER_RADIAN_X, SCREEN_PER_RADIAN_Y);
    }

    /** Запасной режим: наклон телефона по гравитации (без гироскопа). */
    private void tilt(float ax, float ay, float az, long at) {
        float tiltX = (float) Math.atan2(ax, Math.sqrt(ay * ay + az * az));
        float tiltY = (float) Math.atan2(ay, Math.sqrt(ax * ax + az * az));
        if (Float.isNaN(lastTiltX)) {
            lastTiltX = tiltX;
            lastTiltY = tiltY;
            return;
        }
        float dX = tiltX - lastTiltX;
        float dY = tiltY - lastTiltY;
        lastTiltX = tiltX;
        lastTiltY = tiltY;
        enqueue(dX, -dY, TILT_SCREEN_PER_RADIAN, TILT_SCREEN_PER_RADIAN);
    }

    /** Дельты углов → доли экрана с мёртвой зоной и троттлингом отправки. */
    private void enqueue(double dAngX, double dAngY, double gainX, double gainY) {
        if (Math.abs(dAngX) < DEAD_ZONE_RAD && Math.abs(dAngY) < DEAD_ZONE_RAD) {
            return;
        }
        float dx = (float) (dAngX * gainX);
        float dy = (float) (dAngY * gainY);
        pendingX += dx;
        pendingY += dy;
        long now = System.currentTimeMillis();
        if (now - lastSendAt < SEND_INTERVAL_MS) {
            return;
        }
        if (Math.abs(pendingX) < 0.0005f && Math.abs(pendingY) < 0.0005f) {
            return;
        }
        lastSendAt = now;
        float outX = pendingX;
        float outY = pendingY;
        pendingX = 0f;
        pendingY = 0f;
        listener.onMove(outX, outY);
    }

    // ------------------------------------------------------------------ чистая математика

    /**
     * Направление «куда указывает телефон» (задняя камера, 0,0,-1) после поворота
     * кватернионом: yaw = atan2(x, y), pitch = asin(z). null — невалидный кватернион.
     */
    static double[] pointerAngles(float[] quaternion) {
        if (quaternion == null || quaternion.length < 4) {
            return null;
        }
        double norm = Math.sqrt(quaternion[0] * quaternion[0] + quaternion[1] * quaternion[1]
                + quaternion[2] * quaternion[2] + quaternion[3] * quaternion[3]);
        if (norm < 1e-6) {
            return null;
        }
        double x = quaternion[0] / norm;
        double y = quaternion[1] / norm;
        double z = quaternion[2] / norm;
        double w = quaternion[3] / norm;
        // Поворот вектора (0,0,-1) кватернионом: v' = q * v * q^*
        double vx = 0;
        double vy = 0;
        double vz = -1;
        // t = 2 * (q_vec × v)
        double tx = 2 * (y * vz - z * vy);
        double ty = 2 * (z * vx - x * vz);
        double tz = 2 * (x * vy - y * vx);
        double rx = vx + w * tx + (y * tz - z * ty);
        double ry = vy + w * ty + (z * tx - x * tz);
        double rz = vz + w * tz + (x * ty - y * tx);
        if (!Double.isFinite(rx) || !Double.isFinite(ry) || !Double.isFinite(rz)) {
            return null;
        }
        double yaw = Math.atan2(rx, ry);            // вокруг вертикали
        double pitch = Math.asin(Math.max(-1, Math.min(1, rz)));
        return new double[]{yaw, pitch};
    }

    /** Нормализовать разницу углов в (-π, π]. */
    static double wrap(double angle) {
        while (angle > Math.PI) {
            angle -= 2 * Math.PI;
        }
        while (angle <= -Math.PI) {
            angle += 2 * Math.PI;
        }
        return angle;
    }
}
