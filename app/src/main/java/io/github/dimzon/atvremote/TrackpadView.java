/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.content.Context;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import io.github.dimzon.atvremote.core.Touch;

/**
 * Трекпад с двумя режимами — их выбирает RemoteActivity по возможностям ТВ.
 *
 * <p>Режим «сырые жесты» ({@link #setSender}): MotionEvent уходят на ТВ, как в оригинале
 * (MotionEventUtils) — координаты в пикселях (density 1.0), полный action с индексом
 * указателя, история жеста. Разбор жестов (свайп → D-pad, тап → OK) делает сам ТВ.
 *
 * <p>Режим «жест → клавиша» ({@link #setKeySender}): для протоколов без motion-сообщений
 * (v2) жест разбираем локально — один взмах = один шаг D-pad, тап = OK; на провод уходит
 * обычное нажатие клавиши.
 */
public final class TrackpadView extends View {
    private static final int MAX_TOUCHES = 240;
    /** Порог тапа в пикселях — как у Cetus/Ugoos/Zank (24). */
    private static final int TAP_SLOP_PX = 24;

    public interface Sender {
        void send(int action, int[] pointerIds, Touch... touches);
    }

    /** Клавиша, в которую превратился жест: свайп — D-pad, тап — OK. */
    public interface KeySender {
        void onKey(int keyCode);
    }

    private Sender sender;
    private KeySender keySender;
    private float downX;
    private float downY;

    public TrackpadView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public void setSender(Sender sender) {
        this.sender = sender;
        this.keySender = null;
    }

    public void setKeySender(KeySender keySender) {
        this.keySender = keySender;
        this.sender = null;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (keySender != null) {
            return gesture(event);
        }
        if (sender == null) {
            return true;
        }
        int count = event.getPointerCount();
        int[] ids = new int[count];
        for (int i = 0; i < count; i++) {
            ids[i] = event.getPointerId(i);
        }
        int history = Math.min(event.getHistorySize(), MAX_TOUCHES - 1);
        Touch[] touches = new Touch[history + 1];
        for (int h = 0; h < history; h++) {
            touches[h] = sample(event, event.getHistoricalEventTime(h), h);
        }
        touches[history] = sample(event, event.getEventTime(), -1);
        sender.send(event.getAction(), ids, touches);
        return true;
    }

    /** Локальный разбор жеста: один шаг на взмах, тап — OK. */
    private boolean gesture(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = event.getX();
                downY = event.getY();
                break;
            case MotionEvent.ACTION_UP:
                float dx = event.getX() - downX;
                float dy = event.getY() - downY;
                if (Math.abs(dx) < TAP_SLOP_PX && Math.abs(dy) < TAP_SLOP_PX) {
                    keySender.onKey(23); // KEYCODE_DPAD_CENTER — тап
                } else if (Math.abs(dx) > Math.abs(dy)) {
                    keySender.onKey(dx > 0 ? 22 : 21); // DPAD_RIGHT / DPAD_LEFT
                } else {
                    keySender.onKey(dy > 0 ? 20 : 19); // DPAD_DOWN / DPAD_UP
                }
                break;
            default:
                break; // промежуточные движения ждём до отпускания
        }
        return true;
    }

    /** h >= 0 — исторический образец жеста, h = -1 — текущий. */
    private static Touch sample(MotionEvent event, long time, int h) {
        int count = event.getPointerCount();
        float[] xs = new float[count];
        float[] ys = new float[count];
        for (int i = 0; i < count; i++) {
            xs[i] = h < 0 ? event.getX(i) : event.getHistoricalX(i, h);
            ys[i] = h < 0 ? event.getY(i) : event.getHistoricalY(i, h);
        }
        return new Touch(time, xs, ys);
    }
}
