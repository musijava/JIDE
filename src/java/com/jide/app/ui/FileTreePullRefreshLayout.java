package com.jide.app.ui;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ScrollView;

import com.jide.app.R;

public final class FileTreePullRefreshLayout extends FrameLayout {
    public interface OnRefreshListener { void onRefresh(); }

    private final float mDensity;
    private final float mThreshold;
    private final FileTreePullGesture mGesture;
    private final ContextMenuTouchGuard mMenuTouch = new ContextMenuTouchGuard(this, this::cancelMenuTouch);
    private final Paint mArcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF mArc = new RectF();
    private ScrollView mScroll;
    private OnRefreshListener mListener;
    private ValueAnimator mAnimation;
    private int mPointerId = -1;
    private float mOffset;
    private boolean mEnabled;
    private boolean mRefreshing;
    private long mRefreshStarted;
    private int mAccentColor = 0xff4b8bf5;
    private int mTrackColor = 0xffc6cbd3;
    private int mTextColor = 0xff5e6570;

    public FileTreePullRefreshLayout(Context context) { this(context, null); }

    public FileTreePullRefreshLayout(Context context, AttributeSet attrs) {
        super(context, attrs);
        mDensity = context.getResources().getDisplayMetrics().density;
        mThreshold = 56f * mDensity;
        mGesture = new FileTreePullGesture(
                ViewConfiguration.get(context).getScaledTouchSlop(), mThreshold);
        mArcPaint.setStyle(Paint.Style.STROKE);
        mArcPaint.setStrokeCap(Paint.Cap.ROUND);
        mArcPaint.setStrokeWidth(2f * mDensity);
        mTextPaint.setTextSize(12f * context.getResources().getDisplayMetrics().scaledDensity);
        setWillNotDraw(false);
        setClickable(true);
        setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    public void bind(ScrollView scroll, OnRefreshListener listener) {
        cancelRefresh();
        mScroll = scroll;
        mListener = listener;
    }

    public void setRefreshEnabled(boolean enabled) {
        mEnabled = enabled;
        if (!enabled) cancelRefresh();
    }

    public void setColors(int text, int track, int accent) {
        mTextColor = text;
        mTrackColor = track;
        mAccentColor = accent;
        invalidate();
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        return mMenuTouch.consume(event) || super.dispatchTouchEvent(event);
    }

    public void cancelTouchForMenu() { mMenuTouch.cancelForMenu(); }

    private void cancelMenuTouch(MotionEvent cancel) {
        cancelGesture();
        super.dispatchTouchEvent(cancel);
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                begin(event);
                return false;
            case MotionEvent.ACTION_MOVE:
                update(event);
                return mGesture.owns();
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_POINTER_UP:
            case MotionEvent.ACTION_CANCEL:
                boolean owned = mGesture.owns();
                cancelGesture();
                return owned;
            case MotionEvent.ACTION_UP:
                if (mGesture.owns()) return true;
                mGesture.cancel();
                mPointerId = -1;
                return false;
            default:
                return mGesture.owns();
        }
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (mPointerId < 0) begin(event);
                return true;
            case MotionEvent.ACTION_MOVE:
                update(event);
                return true;
            case MotionEvent.ACTION_UP:
                update(event);
                boolean refresh = mGesture.release();
                mPointerId = -1;
                if (refresh) requestRefresh();
                else if (!mRefreshing) animateOffset(0f, 200, null);
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_POINTER_UP:
            case MotionEvent.ACTION_CANCEL:
                cancelGesture();
                return true;
            default:
                return true;
        }
    }

    private void begin(MotionEvent event) {
        mGesture.cancel();
        mPointerId = -1;
        if (event.getPointerCount() != 1) return;
        if (!mRefreshing) {
            stopAnimation();
            setOffset(0f);
        }
        mPointerId = event.getPointerId(0);
        mGesture.begin(event.getX(), event.getY(), atTop(), mEnabled, mRefreshing);
    }

    private void update(MotionEvent event) {
        if (event.getPointerCount() != 1) { cancelGesture(); return; }
        int index = event.findPointerIndex(mPointerId);
        if (index < 0) { cancelGesture(); return; }
        mGesture.move(event.getX(index), event.getY(index), atTop());
        if (mGesture.owns()) setOffset(mGesture.offset());
    }

    private boolean atTop() {
        return mScroll != null && mScroll.getScrollY() == 0 && !mScroll.canScrollVertically(-1);
    }

    private void cancelGesture() {
        boolean owned = mGesture.owns();
        mGesture.cancel();
        mPointerId = -1;
        if (owned && !mRefreshing) animateOffset(0f, 200, null);
    }

    /**
     * 标题栏按钮也用它；同时发起的请求共用一次刷新。
     * Also used by the header button; simultaneous requests share one refresh.
     */
    public void requestRefresh() {
        if (!mEnabled || mRefreshing || mListener == null) return;
        mGesture.cancel();
        mPointerId = -1;
        mRefreshing = true;
        mRefreshStarted = SystemClock.uptimeMillis();
        animateOffset(mThreshold, 180, new Runnable() {
            @Override public void run() {
                // 在展开的那一帧之后执行，使同步的磁盘/树操作有可见的反馈。
                // Run after the reveal frame so synchronous disk/tree work has visible feedback.
                post(mRunRefresh);
            }
        });
    }

    private final Runnable mRunRefresh = new Runnable() {
        @Override public void run() {
            if (!mRefreshing || !mEnabled || !isShown()) { cancelRefresh(); return; }
            try {
                if (mListener != null) mListener.onRefresh();
            } finally {
                if (mRefreshing) postDelayed(mFinishRefresh,
                        Math.max(0L, 360L - (SystemClock.uptimeMillis() - mRefreshStarted)));
            }
        }
    };

    private final Runnable mFinishRefresh = new Runnable() {
        @Override public void run() {
            mRefreshing = false;
            animateOffset(0f, 220, null);
        }
    };

    /**
     * 根目录变化、隐藏和分离之后，都不得再刷新旧工程。
     * Root changes, hiding, and detach must not refresh an old project later.
     */
    public void cancelRefresh() {
        removeCallbacks(mRunRefresh);
        removeCallbacks(mFinishRefresh);
        stopAnimation();
        mRefreshing = false;
        mGesture.cancel();
        mPointerId = -1;
        setOffset(0f);
    }

    private void animateOffset(float target, long duration, final Runnable end) {
        stopAnimation();
        if (Math.abs(mOffset - target) < .5f) {
            setOffset(target);
            if (end != null) end.run();
            return;
        }
        final ValueAnimator animator = ValueAnimator.ofFloat(mOffset, target);
        mAnimation = animator;
        animator.setDuration(duration);
        animator.setInterpolator(new DecelerateInterpolator());
        animator.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator value) {
                if (mAnimation == animator) setOffset((Float) value.getAnimatedValue());
            }
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator value) {
                if (mAnimation != animator) return;
                mAnimation = null;
                if (end != null) end.run();
            }
        });
        animator.start();
    }

    private void stopAnimation() {
        ValueAnimator animation = mAnimation;
        mAnimation = null;
        if (animation != null) animation.cancel();
    }

    private void setOffset(float offset) {
        mOffset = Math.max(0f, offset);
        if (mScroll != null) mScroll.setTranslationY(mOffset);
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (mOffset < 2f * mDensity) return;
        String label = getContext().getString(mRefreshing ? R.string.tree_refreshing
                : mGesture.ready() ? R.string.tree_release_refresh : R.string.tree_pull_refresh);
        boolean showText = getWidth() > 96f * mDensity;
        float textWidth = showText ? mTextPaint.measureText(label) : 0f;
        float radius = 7f * mDensity;
        float start = (getWidth() - textWidth - (showText ? 26f : 14f) * mDensity) / 2f;
        float centerY = Math.min(mOffset / 2f, 28f * mDensity);
        mArc.set(start, centerY - radius, start + radius * 2f, centerY + radius);
        int alpha = (int) (255f * Math.min(1f, mOffset / (24f * mDensity)));
        mArcPaint.setColor(mTrackColor);
        mArcPaint.setAlpha(alpha);
        canvas.drawArc(mArc, 0f, 360f, false, mArcPaint);
        mArcPaint.setColor(mAccentColor);
        mArcPaint.setAlpha(alpha);
        float rotation = mRefreshing ? (SystemClock.uptimeMillis() % 900L) * .4f : -90f;
        float sweep = mRefreshing ? 100f : Math.max(12f, Math.min(340f, mOffset / mThreshold * 340f));
        canvas.drawArc(mArc, rotation, sweep, false, mArcPaint);
        if (showText) {
            mTextPaint.setColor(mTextColor);
            mTextPaint.setAlpha(alpha);
            canvas.drawText(label, start + 26f * mDensity,
                    centerY - (mTextPaint.ascent() + mTextPaint.descent()) / 2f, mTextPaint);
        }
        if (mRefreshing && isShown()) postInvalidateOnAnimation();
    }

    @Override protected void onDetachedFromWindow() {
        mMenuTouch.reset();
        cancelRefresh();
        super.onDetachedFromWindow();
    }

    @Override protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        // View 在构造期间就调用此回调，此时手势字段尚未赋值。
        // View invokes this hook during construction before the gesture field is assigned.
        if (mGesture != null && visibility != View.VISIBLE) cancelRefresh();
    }
}
