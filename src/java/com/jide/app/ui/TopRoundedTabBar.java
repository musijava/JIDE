package com.jide.app.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.widget.LinearLayout;
import com.jide.app.R;

public final class TopRoundedTabBar extends LinearLayout {
    private final Path clipPath = new Path();
    private final RectF clipBounds = new RectF();
    private final float[] cornerRadii = new float[8];
    private final float cornerRadius;

    public TopRoundedTabBar(Context context) {
        this(context, null);
    }

    public TopRoundedTabBar(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public TopRoundedTabBar(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        cornerRadius = getResources().getDimension(R.dimen.tab_bar_top_corner_radius);
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        clipPath.reset();
        if (width <= 0 || height <= 0) return;
        float radius = Math.min(cornerRadius, Math.min(width / 2f, height));
        for (int i = 0; i < 4; i++) cornerRadii[i] = radius;
        clipBounds.set(0f, 0f, width, height);
        clipPath.addRoundRect(clipBounds, cornerRadii, Path.Direction.CW);
    }

    @Override public void draw(Canvas canvas) {
        int save = canvas.save();
        try {
            canvas.clipPath(clipPath);
            super.draw(canvas);
        } finally {
            canvas.restoreToCount(save);
        }
    }
}
