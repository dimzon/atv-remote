/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package dev.atvremote;

import android.content.Context;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import dev.atvremote.core.PacketCodec;

/**
 * Трекпад: сырые MotionEvent уходят в MT_MOTIONEVENT, как в оригинале (MotionEventUtils) —
 * координаты в пикселях (density 1.0), полный action с индексом указателя, история жеста.
 * Разбор жестов (свайп → D-pad, тап → OK) делает ТВ в режиме INPUT_MODE_VIRTUAL_REMOTE.
 */
public final class TrackpadView extends View {
    private static final int MAX_TOUCHES = 240;

    public interface Sender {
        void send(byte[] packet);
    }

    private final PacketCodec codec = new PacketCodec();
    private Sender sender;

    public TrackpadView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public void setSender(Sender sender) {
        this.sender = sender;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (sender == null) {
            return true;
        }
        int count = event.getPointerCount();
        int[] ids = new int[count];
        for (int i = 0; i < count; i++) {
            ids[i] = event.getPointerId(i);
        }
        int history = Math.min(event.getHistorySize(), MAX_TOUCHES - 1);
        PacketCodec.Touch[] touches = new PacketCodec.Touch[history + 1];
        for (int h = 0; h < history; h++) {
            touches[h] = sample(event, event.getHistoricalEventTime(h), h);
        }
        touches[history] = sample(event, event.getEventTime(), -1);
        sender.send(codec.motionEvent(event.getAction(), ids, touches));
        return true;
    }

    /** h >= 0 — исторический образец жеста, h = -1 — текущий. */
    private static PacketCodec.Touch sample(MotionEvent event, long time, int h) {
        int count = event.getPointerCount();
        float[] xs = new float[count];
        float[] ys = new float[count];
        for (int i = 0; i < count; i++) {
            xs[i] = h < 0 ? event.getX(i) : event.getHistoricalX(i, h);
            ys[i] = h < 0 ? event.getY(i) : event.getHistoricalY(i, h);
        }
        return new PacketCodec.Touch(time, xs, ys);
    }
}
