/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.content.Context;
import android.util.SparseArray;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.Scroller;

/**
 * Lightweight horizontal gallery pager for browsing candidate remotes:
 * the active page is centered with peeks of the neighbouring pages, drag
 * follows the finger, fling/snap animates between pages.
 */
public final class CandidatePager extends ViewGroup {
    public interface Listener {
        void onPageSelected(int index);
    }

    private final int sideInset;
    private final int gap;
    private final int touchSlop;
    private final int minFlingVelocity;
    private final Scroller scroller;
    private final SparseArray<View> pages = new SparseArray<>();

    private VelocityTracker velocityTracker;
    private Listener listener;
    private int count;
    private int currentPage;
    private int pageWidth;
    private int stride;
    private boolean needsScroll = true;
    private boolean dragging;
    private boolean unableToDrag;
    private int activePointerId = MotionEvent.INVALID_POINTER_ID;
    private float downX;
    private float downY;
    private float lastX;

    public CandidatePager(Context context) {
        super(context);
        float density = context.getResources().getDisplayMetrics().density;
        sideInset = Math.round(18 * density);
        gap = Math.round(6 * density);
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        minFlingVelocity = Math.max(
                ViewConfiguration.get(context).getScaledMinimumFlingVelocity(),
                Math.round(300 * density));
        scroller = new Scroller(context);
        setClipChildren(false);
        setClipToPadding(false);
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public void setPageCount(int count) {
        this.count = Math.max(0, count);
        if (currentPage >= this.count) {
            currentPage = Math.max(0, this.count - 1);
        }
        needsScroll = true;
        requestLayout();
    }

    @Override
    protected LayoutParams generateDefaultLayoutParams() {
        return new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT);
    }

    public void setPage(int index, View view) {
        View old = pages.get(index);
        if (old != null) {
            removeView(old);
        }
        pages.put(index, view);
        addView(view);
        requestLayout();
    }

    public boolean hasPage(int index) {
        return pages.get(index) != null;
    }

    public void removePage(int index) {
        View old = pages.get(index);
        if (old != null) {
            pages.remove(index);
            removeView(old);
            requestLayout();
        }
    }

    public void removeAllPages() {
        pages.clear();
        removeAllViews();
        requestLayout();
    }

    public void retainPages(int start, int end) {
        for (int i = 0; i < pages.size(); i++) {
            int index = pages.keyAt(i);
            if (index < start || index > end) {
                View old = pages.valueAt(i);
                pages.removeAt(i);
                removeView(old);
                i--;
                requestLayout();
            }
        }
    }

    public void setCurrentPage(int page) {
        currentPage = Math.max(0, Math.min(count - 1, page));
        needsScroll = true;
        requestLayout();
    }

    public int getCurrentPage() {
        return currentPage;
    }

    private int stride() {
        return stride;
    }

    private int maxScroll() {
        return Math.max(0, (count - 1) * stride);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = getDefaultSize(getSuggestedMinimumWidth(), widthMeasureSpec);
        int height = getDefaultSize(getSuggestedMinimumHeight(), heightMeasureSpec);
        pageWidth = Math.max(0, width - 2 * sideInset);
        stride = pageWidth + gap;
        int childWidthSpec = MeasureSpec.makeMeasureSpec(pageWidth, MeasureSpec.EXACTLY);
        int childHeightSpec = MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY);
        for (int i = 0; i < pages.size(); i++) {
            pages.valueAt(i).measure(childWidthSpec, childHeightSpec);
        }
        setMeasuredDimension(width, height);
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int height = b - t;
        if (pageWidth <= 0) {
            pageWidth = Math.max(0, (r - l) - 2 * sideInset);
            stride = pageWidth + gap;
        }
        for (int i = 0; i < pages.size(); i++) {
            int index = pages.keyAt(i);
            View child = pages.valueAt(i);
            int left = sideInset + index * stride;
            child.layout(left, 0, left + pageWidth, height);
        }
        if (needsScroll) {
            needsScroll = false;
            scrollTo(currentPage * stride, 0);
        } else {
            int max = maxScroll();
            if (getScrollX() > max) {
                scrollTo(max, 0);
            }
        }
        updateTransforms();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        needsScroll = true;
        if (!scroller.isFinished()) {
            scroller.abortAnimation();
        }
    }

    @Override
    protected void onScrollChanged(int l, int t, int oldl, int oldt) {
        super.onScrollChanged(l, t, oldl, oldt);
        updateTransforms();
    }

    private void updateTransforms() {
        if (stride <= 0 || pageWidth <= 0) {
            return;
        }
        float viewportCenter = getScrollX() + getWidth() / 2f;
        for (int i = 0; i < pages.size(); i++) {
            int index = pages.keyAt(i);
            View child = pages.valueAt(i);
            float pageCenter = sideInset + index * stride + pageWidth / 2f;
            float dist = Math.min(1.2f, Math.abs(pageCenter - viewportCenter) / stride);
            float scale = 1f - 0.06f * Math.min(1f, dist);
            float alpha = 1f - 0.32f * Math.min(1f, dist);
            child.setScaleX(scale);
            child.setScaleY(scale);
            child.setAlpha(alpha);
        }
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        if (count <= 1) {
            return false;
        }
        ensureTracker();
        velocityTracker.addMovement(ev);
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = lastX = ev.getX();
                downY = ev.getY();
                activePointerId = ev.getPointerId(0);
                dragging = false;
                unableToDrag = false;
                if (!scroller.isFinished()) {
                    scroller.abortAnimation();
                }
                break;
            case MotionEvent.ACTION_MOVE: {
                int pointerIndex = ev.findPointerIndex(activePointerId);
                if (pointerIndex < 0) {
                    break;
                }
                float x = ev.getX(pointerIndex);
                float y = ev.getY(pointerIndex);
                float dx = x - downX;
                float dy = y - downY;
                if (!dragging && !unableToDrag) {
                    if (Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy)) {
                        dragging = true;
                        lastX = x;
                        return true;
                    }
                    if (Math.abs(dy) > touchSlop && Math.abs(dy) > Math.abs(dx)) {
                        unableToDrag = true;
                    }
                }
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                activePointerId = MotionEvent.INVALID_POINTER_ID;
                break;
            default:
                break;
        }
        return dragging;
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (count <= 1 || stride <= 0) {
            return super.onTouchEvent(ev);
        }
        ensureTracker();
        velocityTracker.addMovement(ev);
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (!scroller.isFinished()) {
                    scroller.abortAnimation();
                }
                downX = lastX = ev.getX();
                downY = ev.getY();
                activePointerId = ev.getPointerId(0);
                dragging = false;
                unableToDrag = false;
                return true;
            case MotionEvent.ACTION_MOVE: {
                int pointerIndex = ev.findPointerIndex(activePointerId);
                if (pointerIndex < 0) {
                    return true;
                }
                float x = ev.getX(pointerIndex);
                float y = ev.getY(pointerIndex);
                if (!dragging) {
                    float dx = x - downX;
                    float dy = y - downY;
                    if (Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy)) {
                        dragging = true;
                    }
                }
                if (dragging) {
                    int dx = Math.round(lastX - x);
                    lastX = x;
                    int target = getScrollX() + dx;
                    if (target < 0) {
                        target = 0;
                    } else if (target > maxScroll()) {
                        target = maxScroll();
                    }
                    scrollTo(target, 0);
                }
                break;
            }
            case MotionEvent.ACTION_POINTER_UP: {
                int pointerIndex = ev.getActionIndex();
                int pointerId = ev.getPointerId(pointerIndex);
                if (pointerId == activePointerId) {
                    int newIndex = pointerIndex == 0 ? 1 : 0;
                    if (newIndex < ev.getPointerCount()) {
                        lastX = ev.getX(newIndex);
                        downX = lastX;
                        downY = ev.getY(newIndex);
                        activePointerId = ev.getPointerId(newIndex);
                    }
                }
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (dragging) {
                    float pagePos = getScrollX() / (float) stride;
                    int target;
                    velocityTracker.computeCurrentVelocity(1000);
                    float vx = velocityTracker.getXVelocity(activePointerId);
                    if (Math.abs(vx) > minFlingVelocity) {
                        if (vx < 0) {
                            target = (int) Math.floor(pagePos) + 1;
                        } else {
                            target = (int) Math.ceil(pagePos) - 1;
                        }
                    } else {
                        target = Math.round(pagePos);
                    }
                    settleToPage(target);
                }
                dragging = false;
                activePointerId = MotionEvent.INVALID_POINTER_ID;
                break;
            }
            default:
                break;
        }
        return true;
    }

    private void settleToPage(int target) {
        target = Math.max(0, Math.min(count - 1, target));
        boolean changed = target != currentPage;
        currentPage = target;
        if (changed && listener != null) {
            listener.onPageSelected(target);
        }
        int targetX = target * stride;
        if (!scroller.isFinished()) {
            scroller.abortAnimation();
        }
        int currentX = getScrollX();
        if (currentX != targetX) {
            int dx = targetX - currentX;
            int duration = Math.min(300,
                    Math.max(120, 120 + Math.abs(dx) * 180 / Math.max(1, stride)));
            scroller.startScroll(currentX, 0, dx, 0, duration);
            postInvalidateOnAnimation();
        }
    }

    @Override
    public void computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollTo(scroller.getCurrX(), 0);
            postInvalidateOnAnimation();
        }
    }

    private void ensureTracker() {
        if (velocityTracker == null) {
            velocityTracker = VelocityTracker.obtain();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        if (velocityTracker != null) {
            velocityTracker.recycle();
            velocityTracker = null;
        }
        super.onDetachedFromWindow();
    }
}
