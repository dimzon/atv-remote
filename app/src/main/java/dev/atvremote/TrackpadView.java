/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package dev.atvremote;

import android.content.Context;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import dev.atvremote.core.PacketCodec;

/** Трекпад: жесты превращаются в MT_MOTIONEVENT (координаты в dip). */
public final class TrackpadView extends View {
    public interface Sender {
        void send(byte[] packet);
    }

    private final PacketCodec codec = new PacketCodec();
    private Sender sender;
    private float density = 1f;

    public TrackpadView(Context context, AttributeSet attrs) {
        super(context, attrs);
        density = getResources().getDisplayMetrics().density;
    }

    public void setSender(Sender sender) {
        this.sender = sender;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (sender == null) {
            return true;
        }
        int action = event.getActionMasked();
        int count = event.getPointerCount();
        int[] ids = new int[count];
        float[] xs = new float[count];
        float[] ys = new float[count];
        for (int i = 0; i < count; i++) {
            ids[i] = event.getPointerId(i);
            xs[i] = event.getX(i) / density;
            ys[i] = event.getY(i) / density;
        }
        PacketCodec.Touch touch = new PacketCodec.Touch(event.getEventTime(), xs, ys);
        sender.send(codec.motionEvent(action, ids, new PacketCodec.Touch[]{touch}));
        return true;
    }
}
