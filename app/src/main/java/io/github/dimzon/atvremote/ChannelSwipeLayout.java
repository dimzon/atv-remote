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

    /** Optional visual feedback for the mini-remote channel buttons. */
    interface FeedbackListener {
        /** Direction being swiped right now: +1 up, -1 down, 0 none. */
        void onChannelPreview(int direction);

        void onChannelEnd();
    }

    private final int touchSlop;
    private final int stepPx;
    private Listener listener;
    private FeedbackListener feedback;
    private float downX;
    private float downY;
    private boolean swiping;
    private boolean fired;
    private int previewDir;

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

    void setFeedbackListener(FeedbackListener feedback) {
        this.feedback = feedback;
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = ev.getX();
                downY = ev.getY();
                swiping = false;
                fired = false;
                previewDir = 0;
                // Keep an enclosing ScrollView from stealing vertical swipes, but
                // don't block a gallery/mode pager's horizontal page switching.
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
                if (Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy)) {
                    // Horizontal gesture belongs to the parent pager, not vertical ScrollView/ChannelSwipeLayout.
                    releaseScrollingParent();
                    return false;
                }
                if (Math.abs(dy) > touchSlop && Math.abs(dy) > Math.abs(dx)) {
                    swiping = true;
                    updatePreview(dy);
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
                finishGesture();
                return false;
            case MotionEvent.ACTION_CANCEL:
                finishGesture();
                return false;
            default:
                return false;
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = ev.getX();
                downY = ev.getY();
                return true;
            case MotionEvent.ACTION_MOVE:
                float mdx = ev.getX() - downX;
                float mdy = ev.getY() - downY;
                if (!swiping && !fired && Math.abs(mdx) > touchSlop && Math.abs(mdx) > Math.abs(mdy)) {
                    releaseScrollingParent();
                    return false;
                }
                if (!fired) {
                    updatePreview(mdy);
                    maybeFire(mdy);
                }
                return true;
            case MotionEvent.ACTION_UP:
                if (!fired) {
                    maybeFire(ev.getY() - downY);
                }
                finishGesture();
                return true;
            case MotionEvent.ACTION_CANCEL:
                finishGesture();
                return true;
            default:
                return true;
        }
    }

    private void updatePreview(float dy) {
        int dir = 0;
        if (Math.abs(dy) > touchSlop) {
            dir = dy < 0 ? 1 : -1;
        }
        if (dir != previewDir) {
            previewDir = dir;
            if (feedback != null) {
                feedback.onChannelPreview(dir);
            }
        }
    }

    private void finishGesture() {
        swiping = false;
        if (previewDir != 0) {
            previewDir = 0;
            if (feedback != null) {
                feedback.onChannelPreview(0);
            }
        }
        if (feedback != null) {
            feedback.onChannelEnd();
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

    private void releaseScrollingParent() {
        ViewParent p = getParent();
        while (p != null) {
            p.requestDisallowInterceptTouchEvent(false);
            p = p.getParent();
        }
    }

    private void maybeFire(float dy) {
        if (fired || Math.abs(dy) < stepPx) {
            return;
        }
        fired = true;
        if (previewDir != 0) {
            previewDir = 0;
            if (feedback != null) {
                feedback.onChannelPreview(0);
            }
        }
        if (listener != null) {
            listener.onChannelSwipe(dy < 0 ? 1 : -1);
        }
    }
}
