/*
 * ATV Remote — собственный пульт для ТВ-боксов Android TV.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

/**
 * Один образец касания: время в мс и координаты всех указателей в пикселях экрана телефона
 * (density 1.0 — так посылает и оригинальный пульт). Жесты разбирает сам ТВ: свайп → D-pad,
 * тап → OK.
 */
public final class Touch {
    public final long time;
    public final float[] xs;
    public final float[] ys;

    public Touch(long time, float[] xs, float[] ys) {
        this.time = time;
        this.xs = xs;
        this.ys = ys;
    }
}
