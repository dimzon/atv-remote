/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.bt;

/** Одно нажатие клавиши: report ID + байты нажатия и отпускания. */
public final class HidBinding {
    private final int reportId;
    private final byte[] down;
    private final byte[] up;

    private HidBinding(int reportId, byte[] down, byte[] up) {
        this.reportId = reportId;
        this.down = down;
        this.up = up;
    }

    public static HidBinding keyboard(int modifier, int keyUsage) {
        return new HidBinding(HidReportMap.REPORT_ID_KEYBOARD,
                HidEncoder.keyboard(modifier, keyUsage),
                HidEncoder.KEYBOARD_NONE.clone());
    }

    public static HidBinding keyboard(int keyUsage) {
        return keyboard(0, keyUsage);
    }

    public static HidBinding consumer(int usage) {
        return new HidBinding(HidReportMap.REPORT_ID_CONSUMER,
                HidEncoder.consumer(usage),
                HidEncoder.CONSUMER_NONE.clone());
    }

    public int reportId() {
        return reportId;
    }

    public byte[] down() {
        return down.clone();
    }

    public byte[] up() {
        return up.clone();
    }
}
