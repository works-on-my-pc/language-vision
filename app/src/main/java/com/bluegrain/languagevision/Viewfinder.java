package com.bluegrain.languagevision;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

final class Viewfinder extends View {
    private static final int ACCENT = 0xffd7fa7b;
    private static final int OUTLINE = 0xff131714;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path brackets = new Path();
    private RectF box;
    private float aspect;

    Viewfinder(Context context) {
        super(context);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void focus(RectF bounds, float frameAspect) {
        if (box == null && bounds == null) return;
        box = bounds;
        aspect = frameAspect;
        postInvalidateOnAnimation();
    }

    private float dp(float value) {
        return value * getResources().getDisplayMetrics().density;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (box == null) return;
        float height = Math.max(getWidth() / aspect, getHeight());
        float width = height * aspect;
        float x = (getWidth() - width) / 2;
        float y = (getHeight() - height) / 2;
        float gutter = dp(6);
        float left = Math.max(gutter, x + box.left * width - gutter);
        float top = Math.max(gutter, y + box.top * height - gutter);
        float right = Math.min(getWidth() - gutter, x + box.right * width + gutter);
        float bottom = Math.min(getHeight() - gutter, y + box.bottom * height + gutter);
        if (right - left < dp(12) || bottom - top < dp(12)) return;

        float length = Math.min(dp(32), Math.min(right - left, bottom - top) * .32f);
        brackets.rewind();
        corner(left, top, length, length);
        corner(right, top, -length, length);
        corner(left, bottom, length, -length);
        corner(right, bottom, -length, -length);
        paint.setColor(OUTLINE);
        paint.setStrokeWidth(dp(7));
        canvas.drawPath(brackets, paint);
        paint.setColor(ACCENT);
        paint.setStrokeWidth(dp(3.5f));
        canvas.drawPath(brackets, paint);
    }

    private void corner(float x, float y, float width, float height) {
        brackets.moveTo(x, y + height);
        brackets.lineTo(x, y);
        brackets.lineTo(x + width, y);
    }
}
