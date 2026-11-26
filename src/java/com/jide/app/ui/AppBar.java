package com.jide.app.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import com.jide.app.R;

public final class AppBar extends LinearLayout {
    private final Paint stripPaint = new Paint();
    private final Paint dividerPaint = new Paint();
    private View findPanel;

    public AppBar(Context context) {
        this(context, null);
    }

    public AppBar(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public AppBar(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        setWillNotDraw(false);
        setDarkTheme(false);
    }

    public void setDarkTheme(boolean dark) {
        stripPaint.setColor(getResources().getColor(dark
                ? R.color.ide_tab_strip_dark : R.color.ide_tab_strip));
        dividerPaint.setColor(getResources().getColor(dark
                ? R.color.ide_appbar_divider_dark : R.color.ide_appbar_divider));
        invalidate();
    }

    @Override protected void onFinishInflate() {
        super.onFinishInflate();
        findPanel = findViewById(R.id.find_wrap);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (findPanel == null || findPanel.getVisibility() != VISIBLE) return;
        ViewGroup.LayoutParams params = findPanel.getLayoutParams();
        if (!(params instanceof ViewGroup.MarginLayoutParams)) return;
        ViewGroup.MarginLayoutParams margins = (ViewGroup.MarginLayoutParams) params;
        int top = Math.max(0, findPanel.getTop() - margins.topMargin);
        int bottom = Math.min(getHeight(), findPanel.getBottom() + margins.bottomMargin);
        if (bottom > top) canvas.drawRect(0, top, getWidth(), bottom, stripPaint);
    }

    @Override protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        if (getWidth() <= 0 || getHeight() <= 0) return;
        // 复用原标签分隔条的底色与半透明着色，只占一个物理像素。
        // Reuse the tab divider's strip base and translucent tint at one physical pixel.
        float top = getHeight() - 1f;
        canvas.drawRect(0, top, getWidth(), getHeight(), stripPaint);
        canvas.drawRect(0, top, getWidth(), getHeight(), dividerPaint);
    }
}
