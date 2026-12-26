/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

/**
 * D-pad как в оригинальном пульте: круг поделён на четыре сектора, в центре — круглая кнопка OK.
 * Геометрия и обработка касаний перенесены из reference-декомпила (DpadView), без AndroidX.
 * При переезде пальца с сектора на сектор уходит UP previous + DOWN new — как в оригинале.
 */
public final class DpadView extends View {
    /** Плотность экрана (все размеры заданы в dp). */
    private static float density;

    public interface Listener {
        /** action — KeyEvent.ACTION_DOWN/ACTION_UP, keyCode — android.view.KeyEvent.KEYCODE_*. */
        void onKey(int action, int keyCode);
    }

    private static final int BUTTON_NONE = 0;
    private static final int BUTTON_UP = 1;
    private static final int BUTTON_DOWN = 2;
    private static final int BUTTON_LEFT = 3;
    private static final int BUTTON_RIGHT = 4;
    private static final int BUTTON_CENTER = 5;

    private final Paint backgroundPaint = paint(0xFF37474F);
    private final Paint cutoutPaint;
    private final Paint buttonPaint = paint(0xFF546E7A);
    private final Paint buttonHitPaint = paint(0xFF90A4AE);
    private final Paint centerPaint = paint(0xFF90A4AE);
    private final Paint centerHitPaint = paint(0xFFCFD8DC);
    private final Paint chevronPaint;
    /** Светлая рамка каждого сектора — как обводка у стеклянных кнопок. */
    private final Paint borderPaint;
    /** Лепесток-стекло: заливка как у круглой кнопки микрофона. */
    private final Paint petalPaint = paint(0x0DFFFFFF);
    private final Paint petalHitPaint = paint(0x29FFFFFF);

    private final float chevronLength;
    private final float maxDiameter;
    private final float selectDiameterRatio = 0.4f;

    private Listener listener;
    private int currentButton = BUTTON_NONE;
    private float diameter;
    private float centerX;
    private float centerY;
    private float radius;
    private float selectRadius;

    public DpadView(Context context, AttributeSet attrs) {
        super(context, attrs);
        density = context.getResources().getDisplayMetrics().density;
        cutoutPaint = paint(0xFF37474F, 4f * density);
        chevronPaint = paint(0xFFFFFFFF, 6f * density);
        borderPaint = paint(0x80FFFFFF, 1f * density);
        borderPaint.setStyle(Paint.Style.STROKE);
        // Круглые стыки: две линии шеврона сходятся в одной точке без «дырки» на острие.
        chevronPaint.setStrokeCap(Paint.Cap.ROUND);
        chevronPaint.setStrokeJoin(Paint.Join.ROUND);
        chevronLength = 16f * density;
        maxDiameter = 455f * density;
        setContentDescription("D-pad");
    }

    private static Paint paint(int color) {
        Paint p = new Paint();
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
        p.setAntiAlias(true);
        return p;
    }

    private static Paint paint(int color, float strokeWidth) {
        Paint p = paint(color);
        p.setStrokeWidth(strokeWidth);
        return p;
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int size = (int) Math.min(maxDiameter,
                Math.min(getDefaultSize((int) (220f * density), widthSpec),
                        getDefaultSize((int) (220f * density), heightSpec)));
        setMeasuredDimension(size, size);
        diameter = size;
        radius = diameter / 2f;
        centerX = radius;
        centerY = radius;
        selectRadius = selectDiameterRatio * diameter / 2f;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float width = getWidth();
        float height = getHeight();
        float outer = Math.min(width, height) / 2f;
        float cx = width / 2f;
        float cy = height / 2f;
        float arm = outer * 3f / 4f;
        RectF rect = new RectF(0f, 0f, width, height);

        float centerRadius = outer / 2.4f;

        // «Как знак радиации»: один лепесток-стекло, размноженный поворотом на 90°.
        // Кольцевой зазор вокруг центра, параллельные зазоры между лепестками,
        // рамка по всему контуру (включая внешнюю дугу).
        float gap = 8f * density;
        float r1 = centerRadius + gap / 2f;
        float r2 = outer - borderPaint.getStrokeWidth();
        float c = gap / 2f * 1.41421356f;
        float ix = (c + (float) Math.sqrt(2f * r1 * r1 - c * c)) / 2f;
        float iy = c - ix;
        float ox = (c + (float) Math.sqrt(2f * r2 * r2 - c * c)) / 2f;
        float oy = c - ox;
        Path piece = new Path();
        piece.moveTo(ix, iy);
        piece.lineTo(ox, oy);
        RectF outerArc = new RectF(-r2, -r2, r2, r2);
        float outerStart = (float) Math.toDegrees(Math.atan2(oy, ox));
        piece.arcTo(outerArc, outerStart, -2f * outerStart, false);
        piece.lineTo(ix, -iy);
        RectF innerArc = new RectF(-r1, -r1, r1, r1);
        float innerStart = (float) Math.toDegrees(Math.atan2(-iy, ix));
        piece.arcTo(innerArc, innerStart, -2f * innerStart, false);
        piece.close();

        int[] order = {BUTTON_RIGHT, BUTTON_DOWN, BUTTON_LEFT, BUTTON_UP};
        for (int i = 0; i < 4; i++) {
            canvas.save();
            canvas.rotate(90f * i, cx, cy);
            canvas.translate(cx, cy);
            canvas.drawPath(piece, currentButton == order[i] ? petalHitPaint : petalPaint);
            canvas.drawPath(piece, borderPaint);
            canvas.restore();
        }

        chevronRight(canvas, cx, cy, arm);
        chevronDown(canvas, cx, cy, arm);
        chevronLeft(canvas, cx, cy, arm);
        chevronUp(canvas, cx, cy, arm);

        canvas.drawCircle(cx, cy, centerRadius, backgroundPaint);
        canvas.drawCircle(cx, cy, centerRadius - cutoutPaint.getStrokeWidth(),
                currentButton == BUTTON_CENTER ? centerHitPaint : centerPaint);
        canvas.drawCircle(cx, cy, centerRadius - cutoutPaint.getStrokeWidth(), borderPaint);
    }

    private void chevronRight(Canvas c, float cx, float cy, float arm) {
        c.drawLine(cx + arm - chevronLength, cy - chevronLength, cx + arm, cy, chevronPaint);
        c.drawLine(cx + arm - chevronLength, cy + chevronLength, cx + arm, cy, chevronPaint);
    }

    private void chevronDown(Canvas c, float cx, float cy, float arm) {
        c.drawLine(cx - chevronLength, cy + arm - chevronLength, cx, cy + arm, chevronPaint);
        c.drawLine(cx + chevronLength, cy + arm - chevronLength, cx, cy + arm, chevronPaint);
    }

    private void chevronLeft(Canvas c, float cx, float cy, float arm) {
        c.drawLine(cx - arm + chevronLength, cy - chevronLength, cx - arm, cy, chevronPaint);
        c.drawLine(cx - arm + chevronLength, cy + chevronLength, cx - arm, cy, chevronPaint);
    }

    private void chevronUp(Canvas c, float cx, float cy, float arm) {
        c.drawLine(cx - chevronLength, cy - arm + chevronLength, cx, cy - arm, chevronPaint);
        c.drawLine(cx + chevronLength, cy - arm + chevronLength, cx, cy - arm, chevronPaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                int hit = getButton(event.getX(event.getActionIndex()),
                        event.getY(event.getActionIndex()));
                if (hit != BUTTON_NONE && getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                processButton(hit);
                return true;
            case MotionEvent.ACTION_MOVE:
            case MotionEvent.ACTION_POINTER_DOWN:
                processButton(getButton(event.getX(event.getActionIndex()),
                        event.getY(event.getActionIndex())));
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
            case MotionEvent.ACTION_CANCEL:
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(false);
                }
                processButton(BUTTON_NONE);
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }

    private void processButton(int button) {
        if (currentButton == button) {
            return;
        }
        if (currentButton != BUTTON_CENTER || button == BUTTON_NONE) {
            sendKey(MotionEvent.ACTION_UP, keyCode(currentButton));
            sendKey(MotionEvent.ACTION_DOWN, keyCode(button));
        } else {
            sendKey(MotionEvent.ACTION_DOWN, keyCode(button));
            sendKey(MotionEvent.ACTION_UP, keyCode(currentButton));
        }
        currentButton = button;
        invalidate();
    }

    private void sendKey(int action, int keyCode) {
        if (keyCode != 0 && listener != null) {
            listener.onKey(action, keyCode);
        }
    }

    private static int keyCode(int button) {
        switch (button) {
            case BUTTON_UP:
                return 19; // KEYCODE_DPAD_UP
            case BUTTON_DOWN:
                return 20;
            case BUTTON_LEFT:
                return 21;
            case BUTTON_RIGHT:
                return 22;
            case BUTTON_CENTER:
                return 23; // KEYCODE_DPAD_CENTER — как в оригинале
            default:
                return 0;
        }
    }

    private int getButton(float x, float y) {
        if (!inCircle(x, y, centerX, centerY, radius)) {
            return BUTTON_NONE;
        }
        if (inCircle(x, y, centerX, centerY, selectRadius)) {
            return BUTTON_CENTER;
        }
        if (x < centerX && inTriangle(x, y, 0f, 0f, centerX, centerY, 0f, diameter)) {
            return BUTTON_LEFT;
        }
        if (x > centerX && inTriangle(x, y, diameter, 0f, centerX, centerY, diameter, diameter)) {
            return BUTTON_RIGHT;
        }
        return y < centerY ? BUTTON_UP : BUTTON_DOWN;
    }

    private static boolean inCircle(float x, float y, float cx, float cy, float r) {
        float dx = cx - x;
        float dy = cy - y;
        return dx * dx + dy * dy <= r * r;
    }

    /** Проверка попадания в треугольник (GeometricUtils из оригинала). */
    private static boolean inTriangle(float px, float py, float ax, float ay,
                                      float bx, float by, float cx, float cy) {
        boolean b1 = side(px, py, ax, ay, bx, by) < 0f;
        boolean b2 = side(px, py, bx, by, cx, cy) < 0f;
        boolean b3 = side(px, py, cx, cy, ax, ay) < 0f;
        return b1 == b2 && b2 == b3;
    }

    private static float side(float px, float py, float ax, float ay, float bx, float by) {
        return (px - bx) * (ay - by) - (ax - bx) * (py - by);
    }
}
