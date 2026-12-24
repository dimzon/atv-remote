/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.content.Context;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.ViewParent;
import android.widget.LinearLayout;
import android.widget.ScrollView;

/**
 * Mini-remote container: a vertical swipe switches the channel
 * (up = CH+, down = CH−). Taps on child buttons keep working; a swipe that
 * starts on a button cancels its click and sends the channel key instead.
 */
final class ChannelSwipeLayout extends LinearLayout {
    interface Listener {
        /** Direction: +1 for a swipe up (CH+), -1 for a swipe down (CH−). */
        void onChannelSwipe(int direction);
    }

    private final int touchSlop;
    private final int stepPx;
    private Listener listener;
    private float downX;
    private float downY;
    private boolean swiping;
    private boolean fired;

    ChannelSwipeLayout(Context context, int stepDp) {
        super(context);
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        stepPx = Math.max(1, Math.round(
                stepDp * context.getResources().getDisplayMetrics().density));
        setClickable(true);
    }

    void setSwipeListener(Listener listener) {
        this.listener = listener;
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = ev.getX();
                downY = ev.getY();
                swiping = false;
                fired = false;
                // Keep an enclosing ScrollView from stealing vertical swipes, but
                // don't block a gallery pager's horizontal page switching.
                if (hasScrollingParent() && getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                return false;
            case MotionEvent.ACTION_MOVE:
                if (swiping) {
                    return true;
                }
                float dx = ev.getX() - downX;
                float dy = ev.getY() - downY;
                if (Math.abs(dy) > touchSlop && Math.abs(dy) > Math.abs(dx)) {
                    swiping = true;
                    maybeFire(dy);
                    return true;
                }
                return false;
            case MotionEvent.ACTION_UP:
                if (!swiping) {
                    float ux = ev.getX() - downX;
                    float uy = ev.getY() - downY;
                    if (Math.abs(uy) >= stepPx && Math.abs(uy) > Math.abs(ux)) {
                        swiping = true;
                        maybeFire(uy);
                        return true;
                    }
                }
                swiping = false;
                return false;
            case MotionEvent.ACTION_CANCEL:
                swiping = false;
                return false;
            default:
                return false;
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_MOVE:
                if (!fired) {
                    maybeFire(ev.getY() - downY);
                }
                return true;
            case MotionEvent.ACTION_UP:
                if (!fired) {
                    maybeFire(ev.getY() - downY);
                }
                swiping = false;
                return true;
            case MotionEvent.ACTION_CANCEL:
                swiping = false;
                return true;
            default:
                return true;
        }
    }

    private boolean hasScrollingParent() {
        ViewParent p = getParent();
        while (p != null) {
            if (p instanceof ScrollView) {
                return true;
            }
            p = p.getParent();
        }
        return false;
    }

    private void maybeFire(float dy) {
        if (fired || Math.abs(dy) < stepPx) {
            return;
        }
        fired = true;
        if (listener != null) {
            listener.onChannelSwipe(dy < 0 ? 1 : -1);
        }
    }
}
