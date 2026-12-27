/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.bt;

/**
 * Относительная мышь HID: накопление дробных сдвигов, разбиение больших сдвигов на
 * репорты в пределах ±127 и клики левой кнопкой. Состояние кнопок входит в каждый репорт.
 */
public final class HidMouse {
    public interface Sink {
        boolean send(int reportId, byte[] data);
    }

    public static final int BUTTON_LEFT = 0x01;
    public static final int BUTTON_RIGHT = 0x02;
    public static final int BUTTON_MIDDLE = 0x04;

    private final Sink sink;
    private float pendingX;
    private float pendingY;
    private int buttons;

    public HidMouse(Sink sink) {
        if (sink == null) {
            throw new IllegalArgumentException("sink == null");
        }
        this.sink = sink;
    }

    public int buttons() {
        return buttons;
    }

    /** Сдвиг в отсчётах мыши (не в долях экрана). Возвращает false, если репорт не дошёл. */
    public boolean move(float dx, float dy) {
        pendingX += dx;
        pendingY += dy;
        return flushMovement();
    }

    private boolean flushMovement() {
        int totalX = Math.round(pendingX);
        int totalY = Math.round(pendingY);
        if (totalX == 0 && totalY == 0) {
            return true;
        }
        int sentX = 0;
        int sentY = 0;
        while (sentX != totalX || sentY != totalY) {
            int stepX = HidEncoder.clampAxis(totalX - sentX);
            int stepY = HidEncoder.clampAxis(totalY - sentY);
            if (!sink.send(HidReportMap.REPORT_ID_MOUSE,
                    HidEncoder.mouse(buttons, stepX, stepY, 0))) {
                pendingX = 0f;
                pendingY = 0f;
                return false;
            }
            sentX += stepX;
            sentY += stepY;
        }
        pendingX -= sentX;
        pendingY -= sentY;
        return true;
    }

    /** Колесо: +1 — вверх, -1 — вниз; большие значения режутся на репорты. */
    public boolean wheel(int steps) {
        int remaining = steps;
        while (remaining != 0) {
            int step = HidEncoder.clampAxis(remaining);
            if (!sink.send(HidReportMap.REPORT_ID_MOUSE,
                    HidEncoder.mouse(buttons, 0, 0, step))) {
                return false;
            }
            remaining -= step;
        }
        return true;
    }

    /** Левый клик: пресс и отпускание с текущим положением кнопок. */
    public boolean clickLeft() {
        int pressed = buttons | BUTTON_LEFT;
        if (!sink.send(HidReportMap.REPORT_ID_MOUSE,
                HidEncoder.mouse(pressed, 0, 0, 0))) {
            return false;
        }
        buttons = pressed;
        int released = buttons & ~BUTTON_LEFT;
        boolean ok = sink.send(HidReportMap.REPORT_ID_MOUSE,
                HidEncoder.mouse(released, 0, 0, 0));
        buttons = released;
        return ok;
    }
}
