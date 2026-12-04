/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package dev.atvremote;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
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

    private final Paint backgroundPaint = paint(0xFF2B2B2B);
    private final Paint cutoutPaint;
    private final Paint buttonPaint = paint(0xFF4A4A4A);
    private final Paint buttonHitPaint = paint(0xFF7B7B7B);
    private final Paint centerPaint = paint(0xFF616161);
    private final Paint centerHitPaint = paint(0xFF9E9E9E);
    private final Paint chevronPaint;

    private final float chevronLength;
    private final float maxDiameter;
    private final float selectDiameterRatio = 0.42f;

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
        cutoutPaint = paint(0xFF2B2B2B, 2f * density);
        chevronPaint = paint(0xFFFFFFFF, 2f * density);
        chevronLength = 26f * density;
        maxDiameter = 220f * density;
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
        float half = chevronPaint.getStrokeWidth() / 3f;
        RectF rect = new RectF(0f, 0f, width, height);

        canvas.drawCircle(cx, cy, outer, backgroundPaint);
        // right (-45..45), bottom (45..135), left (135..225), top (225..315)
        drawSector(canvas, rect, -45f, BUTTON_RIGHT);
        chevronRight(canvas, cx, cy, arm, half);
        drawSector(canvas, rect, 45f, BUTTON_DOWN);
        chevronDown(canvas, cx, cy, arm, half);
        drawSector(canvas, rect, 135f, BUTTON_LEFT);
        chevronLeft(canvas, cx, cy, arm, half);
        drawSector(canvas, rect, 225f, BUTTON_UP);
        chevronUp(canvas, cx, cy, arm, half);

        // разделители секторов — строго внутри круга
        float d = outer / 1.4142f;
        canvas.drawLine(cx - d, cy - d, cx + d, cy + d, cutoutPaint);
        canvas.drawLine(cx + d, cy - d, cx - d, cy + d, cutoutPaint);

        float centerRadius = outer / 2.4f;
        canvas.drawCircle(cx, cy, centerRadius, backgroundPaint);
        canvas.drawCircle(cx, cy, centerRadius - cutoutPaint.getStrokeWidth(),
                currentButton == BUTTON_CENTER ? centerHitPaint : centerPaint);
    }

    private void drawSector(Canvas canvas, RectF rect, float startAngle, int button) {
        canvas.drawArc(rect, startAngle, 90f, true,
                currentButton == button ? buttonHitPaint : buttonPaint);
    }

    private void chevronRight(Canvas c, float cx, float cy, float arm, float half) {
        c.drawLine(cx + arm - chevronLength, cy - chevronLength - half, cx + arm, cy - half, chevronPaint);
        c.drawLine(cx + arm - chevronLength, cy + chevronLength + half, cx + arm, cy + half, chevronPaint);
    }

    private void chevronDown(Canvas c, float cx, float cy, float arm, float half) {
        c.drawLine(cx - chevronLength + half, cy + arm - chevronLength, cx + half, cy + arm, chevronPaint);
        c.drawLine(cx + chevronLength - half, cy + arm - chevronLength, cx - half, cy + arm, chevronPaint);
    }

    private void chevronLeft(Canvas c, float cx, float cy, float arm, float half) {
        c.drawLine(cx - arm + chevronLength, cy - chevronLength - half, cx - arm, cy - half, chevronPaint);
        c.drawLine(cx - arm + chevronLength, cy + chevronLength + half, cx - arm, cy + half, chevronPaint);
    }

    private void chevronUp(Canvas c, float cx, float cy, float arm, float half) {
        c.drawLine(cx - chevronLength + half, cy - arm + chevronLength, cx + half, cy - arm, chevronPaint);
        c.drawLine(cx + chevronLength - half, cy - arm + chevronLength, cx - half, cy - arm, chevronPaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_MOVE:
            case MotionEvent.ACTION_POINTER_DOWN:
                processButton(getButton(event.getX(event.getActionIndex()),
                        event.getY(event.getActionIndex())));
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
            case MotionEvent.ACTION_CANCEL:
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
