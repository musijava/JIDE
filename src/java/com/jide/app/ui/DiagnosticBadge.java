package com.jide.app.ui;

import com.jide.app.editor.DiagnosticColors;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import com.jide.app.R;

public final class DiagnosticBadge extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF bounds = new RectF();
    private final Path symbol = new Path();
    private int errors, warnings;
    private boolean checking, dark, failed;

    public DiagnosticBadge(Context context, AttributeSet attrs) {
        super(context, attrs);
        setClickable(true);
        setFocusable(true);
    }

    void update(int errors, int warnings, boolean checking, boolean dark, boolean failed) {
        boolean layoutChanged = this.errors != Math.max(0, errors)
                || this.warnings != Math.max(0, warnings) || this.failed != failed
                || this.checking != checking;
        this.errors = Math.max(0, errors);
        this.warnings = Math.max(0, warnings);
        this.checking = checking;
        this.dark = dark;
        this.failed = failed;
        // 检查中和失败保留状态入口，成功且零计数时隐藏。
        // The status entry stays visible while checking and after a failure, and hides when the
        // check succeeds with a zero count.
        setVisibility(this.errors > 0 || this.warnings > 0 || checking || failed ? VISIBLE : GONE);
        String description = getContext().getString(R.string.project_diagnostics_title,
                this.errors, this.warnings);
        setContentDescription(failed ? getContext().getString(R.string.diagnostics_failed) : checking ? getContext().getString(R.string.diagnostics_checking)
                + " · " + description : description);
        if (layoutChanged) requestLayout();
        invalidate();
    }

    private float dp(float value) {
        return value * getResources().getDisplayMetrics().density;
    }

    private void prepareText() {
        paint.setStyle(Paint.Style.FILL);
        paint.setTextAlign(Paint.Align.LEFT);
        paint.setTypeface(Typeface.DEFAULT_BOLD);
        paint.setTextSize(12f * getResources().getDisplayMetrics().scaledDensity);
        paint.setAlpha(255);
    }

    private String countLabel(int count) {
        return count > 999 ? "999+" : String.valueOf(count);
    }

    private float countWidth(int count) {
        return dp(16) + paint.measureText(countLabel(count));
    }

    private float contentWidth() {
        prepareText();
        float width = 0;
        if (errors > 0) width += countWidth(errors);
        if (warnings > 0) width += (width > 0 ? dp(12) : 0) + countWidth(warnings);
        if (failed) width += (width > 0 ? dp(12) : 0) + dp(14);
        // 首次检查：省略号加短进度线。
        // First check: an ellipsis plus a short progress line.
        if (width == 0) width = dp(14);
        return width;
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        setMeasuredDimension(resolveSize((int) Math.ceil(Math.max(dp(48), contentWidth() + dp(20))),
                widthSpec), resolveSize((int) Math.ceil(dp(36)), heightSpec));
    }

    @Override protected void drawableStateChanged() {
        super.drawableStateChanged();
        invalidate();
    }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setClassName(android.widget.Button.class.getName());
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float width = contentWidth();
        float x = (getWidth() - width) / 2f, cy = getHeight() / 2f;
        // 内容只占一条紧凑矩形；点击区域仍有 36dp 高，不遮挡大片代码。
        // The content occupies one compact rectangle, while the touch area stays 36dp high and
        // never covers a large block of code.
        bounds.set(0, cy - dp(13), getWidth(), cy + dp(13));
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(getResources().getColor(R.color.diagnostic_badge_bg_dark));
        // 两种主题下都让编辑器内容透出底色；计数本身保持不透明。
        // Let editor content show through the surface in both themes; counts stay opaque.
        paint.setAlpha(178);
        canvas.drawRoundRect(bounds, dp(4), dp(4), paint);
        paint.setAlpha(255);
        if (isPressed() || isFocused()) {
            paint.setColor(getResources().getColor(R.color.icon_ripple_dark));
            canvas.drawRoundRect(bounds, dp(4), dp(4), paint);
        }
        if (errors > 0) {
            drawCount(canvas, x, cy, errors, false);
            x += countWidth(errors);
        }
        if (warnings > 0) {
            if (errors > 0) x += dp(12);
            drawCount(canvas, x, cy, warnings, true);
            x += countWidth(warnings);
        }
        if (failed) {
            if (errors > 0 || warnings > 0) x += dp(12);
            drawRetry(canvas, x, cy);
        } else if (errors == 0 && warnings == 0) {
            prepareText();
            paint.setColor(getResources().getColor(R.color.diagnostics_text_dark));
            canvas.drawText("…", x, cy - (paint.ascent() + paint.descent()) / 2f, paint);
        }
        if (checking) {
            // 细线沿提示底部移动；结束后不继续调度动画帧。
            // The thin line moves along the bottom of the badge, and no further animation frame
            // is scheduled once it ends.
            float left = dp(8), right = getWidth() - dp(8), y = cy + dp(11);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(1.5f));
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setColor(getResources().getColor(R.color.symbol_usages_accent_dark));
            paint.setAlpha(50);
            canvas.drawLine(left, y, right, y, paint);
            paint.setAlpha(255);
            float fraction = (android.os.SystemClock.uptimeMillis() % 1200L) / 1200f;
            float position = (float) ((1d - Math.cos(fraction * Math.PI * 2d)) / 2d);
            float length = Math.min(dp(20), (right - left) * .45f);
            float start = left + position * (right - left - length);
            canvas.drawLine(start, y, start + length, y, paint);
            paint.setStrokeCap(Paint.Cap.BUTT);
            if (isShown()) postInvalidateOnAnimation();
        }
    }

    private void drawCount(Canvas canvas, float x, float cy, int count, boolean warning) {
        int color = warning ? DiagnosticColors.WARNING : DiagnosticColors.ERROR;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(color);
        if (warning) {
            symbol.reset();
            symbol.moveTo(x + dp(6.5f), cy - dp(6));
            symbol.lineTo(x + dp(13), cy + dp(5));
            symbol.lineTo(x, cy + dp(5));
            symbol.close();
            canvas.drawPath(symbol, paint);
            paint.setColor(getResources().getColor(R.color.window_bg_dark));
            paint.setStrokeWidth(dp(1.4f));
            paint.setStrokeCap(Paint.Cap.ROUND);
            canvas.drawLine(x + dp(6.5f), cy - dp(2.5f), x + dp(6.5f), cy + dp(.7f), paint);
            canvas.drawCircle(x + dp(6.5f), cy + dp(3), dp(.8f), paint);
        } else {
            bounds.set(x, cy - dp(6), x + dp(12), cy + dp(6));
            canvas.drawRoundRect(bounds, dp(2), dp(2), paint);
            paint.setColor(getResources().getColor(R.color.window_bg_dark));
            paint.setStrokeWidth(dp(1.4f));
            paint.setStrokeCap(Paint.Cap.ROUND);
            canvas.drawLine(x + dp(3.5f), cy - dp(2.5f), x + dp(8.5f), cy + dp(2.5f), paint);
            canvas.drawLine(x + dp(3.5f), cy + dp(2.5f), x + dp(8.5f), cy - dp(2.5f), paint);
        }
        paint.setStrokeCap(Paint.Cap.BUTT);
        prepareText();
        paint.setColor(color);
        canvas.drawText(countLabel(count), x + dp(16), cy - (paint.ascent() + paint.descent()) / 2f, paint);
    }

    private void drawRetry(Canvas canvas, float x, float cy) {
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(DiagnosticColors.ERROR);
        paint.setStrokeWidth(dp(1.5f));
        paint.setStrokeCap(Paint.Cap.ROUND);
        bounds.set(x + dp(1.5f), cy - dp(5), x + dp(11.5f), cy + dp(5));
        canvas.drawArc(bounds, 40, 285, false, paint);
        canvas.drawLine(x + dp(12), cy - dp(5), x + dp(12), cy - dp(1.5f), paint);
        canvas.drawLine(x + dp(12), cy - dp(1.5f), x + dp(8.5f), cy - dp(1.5f), paint);
        paint.setStrokeCap(Paint.Cap.BUTT);
    }
}
