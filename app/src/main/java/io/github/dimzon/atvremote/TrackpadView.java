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

    /** Режим мыши: сдвиг курсора в долях экрана (0.05 = 5%) и клик по тапу. */
    public interface MouseSender {
        void onMove(float dx, float dy);

        void onClick();

        /** Прокрутка колесом (двухпальцевый вертикальный свайп). */
        void onWheel(int steps);
    }

    private Sender sender;
    private KeySender keySender;
    private MouseSender mouseSender;
    private float downX;
    private float downY;
    private float lastX;
    private float lastY;
    private float movedPx;
    private boolean twoFinger;
    private boolean suppressClick;
    private float wheelLastY;
    private float wheelAccum;

    public TrackpadView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public void setSender(Sender sender) {
        this.sender = sender;
        this.keySender = null;
        this.mouseSender = null;
    }

    public void setKeySender(KeySender keySender) {
        this.keySender = keySender;
        this.sender = null;
        this.mouseSender = null;
    }

    /** Режим мыши: палец ведёт курсор, тап — клик. */
    public void setMouseSender(MouseSender mouseSender) {
        this.mouseSender = mouseSender;
        this.sender = null;
        this.keySender = null;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (mouseSender != null) {
            return mouse(event);
        }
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

    /** Режим мыши: движение пальца → дельты курсора в долях размера панели. */
    private boolean mouse(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                lastX = event.getX();
                lastY = event.getY();
                downX = lastX;
                downY = lastY;
                movedPx = 0;
                twoFinger = false;
                suppressClick = false;
                wheelAccum = 0;
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                if (event.getPointerCount() >= 2) {
                    twoFinger = true;
                    suppressClick = true;
                    wheelLastY = averageY(event);
                    wheelAccum = 0;
                }
                break;
            case MotionEvent.ACTION_MOVE:
                if (twoFinger && event.getPointerCount() >= 2) {
                    float y = averageY(event);
                    float dy = y - wheelLastY;
                    wheelLastY = y;
                    wheelAccum += dy;
                    float threshold = Math.max(24f, getHeight() / 16f);
                    while (Math.abs(wheelAccum) >= threshold) {
                        int direction = wheelAccum > 0 ? -1 : 1;
                        mouseSender.onWheel(direction);
                        wheelAccum -= direction * threshold;
                    }
                    return true;
                }
                if (twoFinger) {
                    return true;
                }
                float x = event.getX();
                float y = event.getY();
                float dx = x - lastX;
                float dy = y - lastY;
                lastX = x;
                lastY = y;
                movedPx += Math.abs(dx) + Math.abs(dy);
                if (dx != 0f || dy != 0f) {
                    float width = Math.max(1f, getWidth());
                    float height = Math.max(1f, getHeight());
                    mouseSender.onMove(dx / width, dy / height);
                }
                break;
            case MotionEvent.ACTION_POINTER_UP:
                if (event.getPointerCount() <= 2) {
                    twoFinger = false;
                    if (event.getPointerCount() == 2) {
                        int keep = event.getActionIndex() == 0 ? 1 : 0;
                        lastX = event.getX(keep);
                        lastY = event.getY(keep);
                    }
                }
                break;
            case MotionEvent.ACTION_UP:
                if (suppressClick) {
                    suppressClick = false;
                    break;
                }
                if (movedPx < TAP_SLOP_PX) {
                    mouseSender.onClick();
                }
                break;
            default:
                break;
        }
        return true;
    }

    private static float averageY(MotionEvent event) {
        int count = event.getPointerCount();
        float sum = 0f;
        for (int i = 0; i < count; i++) {
            sum += event.getY(i);
        }
        return count == 0 ? 0f : sum / count;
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
