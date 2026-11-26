package com.jide.app.ui;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.os.Build;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.LinearLayout;
import android.widget.ListView;

import com.jide.app.R;

final class ProjectErrorsDialog extends Dialog {
    private final Activity mActivity;
    private final boolean mDarkTheme;
    private final View mHost;
    private final LinearLayout mPanel;
    private final View mHandle;
    private final View mContent;
    private final ListView mList;
    private final int mTouchSlop;
    private final int mMinFlingVelocity;
    private final int mMaxFlingVelocity;
    private final int mExpandDescription;
    private final int mCollapseDescription;
    private final boolean mHalfScreenMinimum;
    private int mCompactListHeight;
    private float mCollapsedOffset;
    private float mOpenDimAmount;
    private boolean mExpanded;
    private boolean mReady;
    private boolean mStarted;
    private boolean mEntering;
    private boolean mClosing;
    private boolean mCancelRequested;
    private boolean mFinishingClose;
    private boolean mTouchActive;
    private boolean mDragging;
    private boolean mGestureStartExpanded;
    private int mPointerId = -1;
    private float mDownY;
    private float mDownOffset;
    private VelocityTracker mVelocity;
    private ValueAnimator mAnimator;

    private final Runnable mEnsureInitialLayout = new Runnable() {
        @Override public void run() {
            if (mStarted && isShowing() && !mReady && mHost.getWidth() > 0
                    && mHost.getHeight() > 0) handleHostLayout(0);
        }
    };

    ProjectErrorsDialog(Activity activity, boolean darkTheme) {
        this(activity, darkTheme, R.string.project_errors_expand, R.string.project_errors_collapse, true);
    }

    /**
     * 用法列表共享同样的几何、手势与生命周期。
     * The usages list shares the same geometry, gestures and lifecycle.
     */
    ProjectErrorsDialog(Activity activity, boolean darkTheme,
            int expandDescription, int collapseDescription) {
        this(activity, darkTheme, expandDescription, collapseDescription, false);
    }

    private ProjectErrorsDialog(Activity activity, boolean darkTheme,
            int expandDescription, int collapseDescription, boolean halfScreenMinimum) {
        super(activity, darkTheme ? R.style.ProjectErrorsDialogThemeDark : R.style.ProjectErrorsDialogTheme);
        mActivity = activity;
        mDarkTheme = darkTheme;
        mExpandDescription = expandDescription;
        mCollapseDescription = collapseDescription;
        mHalfScreenMinimum = halfScreenMinimum;
        configureSystemBars(getWindow());
        setContentView(R.layout.dialog_project_errors);
        mHost = findViewById(R.id.project_errors_host);
        mPanel = (LinearLayout) findViewById(R.id.project_errors_panel);
        mHandle = findViewById(R.id.project_errors_drag_handle);
        mContent = findViewById(R.id.project_errors_content);
        mList = (ListView) findViewById(R.id.project_errors_list);
        mPanel.setBackgroundResource(darkTheme
                ? R.drawable.bg_project_error_sheet_dark : R.drawable.bg_project_error_sheet);
        mPanel.setVisibility(View.INVISIBLE);
        ViewConfiguration config = ViewConfiguration.get(activity);
        mTouchSlop = config.getScaledTouchSlop();
        mMinFlingVelocity = Math.max(config.getScaledMinimumFlingVelocity(), dp(400));
        mMaxFlingVelocity = config.getScaledMaximumFlingVelocity();
        mCompactListHeight = dp(320);
        mHost.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { cancel(); }
        });
        mHandle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { settle(!mExpanded); }
        });
        mHandle.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent event) {
                return handleTouch(v, event);
            }
        });
        mHost.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int left, int top, int right, int bottom,
                    int oldLeft, int oldTop, int oldRight, int oldBottom) {
                if (!mStarted || !isShowing() || right <= left || bottom <= top) return;
                if (!mReady || right - left != oldRight - oldLeft
                        || bottom - top != oldBottom - oldTop) handleHostLayout(oldBottom - oldTop);
            }
        });
        updateHandleDescription();
    }

    @Override protected void onStart() {
        super.onStart();
        mStarted = true;
        mReady = false;
        mClosing = false;
        mCancelRequested = false;
        mPanel.setVisibility(View.INVISIBLE);
        Window window = getWindow();
        if (window != null) {
            // 窗口固定占满系统栏之间的区域；拖动绝不调用 Window.setLayout。
            // The window always fills the area between the system bars;
            // dragging never calls Window.setLayout.
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            window.getDecorView().setPadding(0, 0, 0, 0);
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND
                    | WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            if (mOpenDimAmount == 0f) mOpenDimAmount = window.getAttributes().dimAmount;
            window.setDimAmount(0f);
            configureSystemBars(window);
        }
        // 复用的对话框可能已经有最终宿主边界，不会再产生新的布局事件。
        // A reused dialog may already have final host bounds and produce no new layout event.
        mHost.post(mEnsureInitialLayout);
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        // Decor 的附着与输入法收起都可能从窗口主题恢复外观。
        // Decor attachment and IME dismissal may restore appearance from the window theme.
        if (hasFocus && isShowing()) configureSystemBars(getWindow());
    }

    private void configureSystemBars(Window window) {
        if (window == null) return;
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        Window source = mActivity.getWindow();
        window.setStatusBarColor(source.getStatusBarColor());
        // 宿主在运行时会切换其内容主题；它的导航栏可能仍是浅色的。
        // The host switches its content theme at runtime; its navigation bar may still be light.
        // 较旧的 Android 版本无法绘制深色导航图标，因此保留其浅色主题的栏。
        // Older Android versions cannot draw dark navigation icons, so retain their light-theme bar.
        int navigationColor = !mDarkTheme && Build.VERSION.SDK_INT < 26
                ? source.getNavigationBarColor() : mActivity.getResources().getColor(mDarkTheme
                ? R.color.database_table_surface_dark : R.color.database_table_surface);
        window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION);
        window.setNavigationBarColor(navigationColor);
        int iconFlags = source.getDecorView().getSystemUiVisibility() & View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        if (Build.VERSION.SDK_INT >= 26 && !mDarkTheme) iconFlags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        window.getDecorView().setSystemUiVisibility(iconFlags);
        if (Build.VERSION.SDK_INT >= 28) window.setNavigationBarDividerColor(navigationColor);
        if (Build.VERSION.SDK_INT >= 29) window.setNavigationBarContrastEnforced(false);
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController controller = window.getInsetsController();
            if (controller != null) controller.setSystemBarsAppearance(mDarkTheme ? 0
                    : WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
        }
    }

    /**
     * 文件行自行绘制连续的块边缘；共享内容没有外框。
     * File rows draw their own continuous block edge; the shared content has no frame.
     */
    void setDiagnosticContentStyle() {
        mContent.setBackground(null);
        mContent.setPadding(0, 0, 0, 0);
        if (mReady && !mTouchActive && mAnimator == null) applySettledLayout();
    }

    /**
     * 内容变化只记录紧凑高度，拖动/吸附期间不触发布局。
     * A content change only records the compact height; dragging/snapping never triggers layout.
     */
    void setCompactListHeight(int height) {
        int nextHeight = Math.max(0, height);
        if (mCompactListHeight == nextHeight) return;
        mCompactListHeight = nextHeight;
        if (!mReady || mTouchActive || mAnimator != null || mClosing) return;
        if (mExpanded) {
            applySettledLayout();
            return;
        }
        // 移动面板期间保持整个视口，然后在停稳的边缘处裁剪。
        // Keep a full viewport while moving the panel, then trim it at the settled edge.
        // 文件折叠先完成；内容变化绝不按帧请求窗口布局。
        // File folding completes first; content changes never request window layout per frame.
        updateGeometry();
        setContentViewport(true);
        animateTo(mCollapsedOffset, false);
    }

    private int dp(int value) {
        return Math.round(value * getContext().getResources().getDisplayMetrics().density);
    }

    private int contentSpace() {
        int width = Math.max(0, mHost.getWidth() - mPanel.getPaddingLeft() - mPanel.getPaddingRight());
        mHandle.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        return Math.max(0, mHost.getHeight() - mPanel.getPaddingTop()
                - mPanel.getPaddingBottom() - mHandle.getMeasuredHeight());
    }

    private int compactContentHeight() {
        int space = contentSpace();
        int desiredHeight;
        if (mList.getVisibility() == View.VISIBLE) {
            desiredHeight = mCompactListHeight + mContent.getPaddingTop() + mContent.getPaddingBottom();
        } else {
            int width = Math.max(0, mHost.getWidth() - mPanel.getPaddingLeft() - mPanel.getPaddingRight());
            mContent.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            desiredHeight = mContent.getMeasuredHeight();
        }
        // 把标题、拖动柄和面板内边距计入半屏面板的高度。
        // Count the title, drag handle and panel padding as part of the half-screen sheet.
        int chrome = mHost.getHeight() - space;
        int minimum = mHalfScreenMinimum ? Math.max(0, (mHost.getHeight() + 1) / 2 - chrome) : 0;
        return Math.min(space, Math.max(minimum, desiredHeight));
    }

    private void updateGeometry() {
        mCollapsedOffset = Math.max(0, contentSpace() - compactContentHeight());
    }

    private void setContentViewport(boolean full) {
        LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) mContent.getLayoutParams();
        int height = full ? 0 : compactContentHeight();
        float weight = full ? 1f : 0f;
        if (params.height != height || params.weight != weight) {
            params.height = height;
            params.weight = weight;
            mContent.setLayoutParams(params);
        }
    }

    private void setOffset(float offset) {
        float position = BottomSheetMotion.clampOffset(offset, mHost.getHeight());
        mPanel.setTranslationY(position);
        Window window = getWindow();
        if (window != null) window.setDimAmount(mOpenDimAmount
                * BottomSheetMotion.visibleFraction(position, mCollapsedOffset, mHost.getHeight()));
    }

    private void applySettledLayout() {
        updateGeometry();
        setContentViewport(mExpanded);
        setOffset(mExpanded ? 0f : mCollapsedOffset);
        updateHandleDescription();
    }

    private void handleHostLayout(int oldHeight) {
        if (!mReady) {
            mReady = true;
            mEntering = true;
            updateGeometry();
            setContentViewport(true);
            setOffset(mHost.getHeight());
            mPanel.setVisibility(View.VISIBLE);
            animateTo(mExpanded ? 0f : mCollapsedOffset, false);
            return;
        }
        float fraction = oldHeight > 0 ? mPanel.getTranslationY() / oldHeight : 0f;
        boolean animating = mAnimator != null;
        cancelAnimation();
        endTouch();
        updateGeometry();
        if (animating) {
            setContentViewport(true);
            setOffset(fraction * mHost.getHeight());
            animateTo(mClosing ? mHost.getHeight() : mExpanded ? 0f : mCollapsedOffset, mClosing);
        } else applySettledLayout();
    }

    private void updateHandleDescription() {
        mHandle.setContentDescription(getContext().getString(mExpanded
                ? mCollapseDescription : mExpandDescription));
    }

    private void cancelAnimation() {
        if (mAnimator == null) return;
        ValueAnimator animator = mAnimator;
        mAnimator = null;
        animator.removeAllListeners();
        animator.removeAllUpdateListeners();
        animator.cancel();
    }

    private void animateTo(float target, final boolean closing) {
        cancelAnimation();
        float start = BottomSheetMotion.clampOffset(mPanel.getTranslationY(), mHost.getHeight());
        if (Math.abs(start - target) < 1f) {
            mEntering = false;
            if (closing) finishDismiss();
            else applySettledLayout();
            return;
        }
        final ValueAnimator animator = ValueAnimator.ofFloat(start, target);
        mAnimator = animator;
        animator.setDuration(closing ? 200 : mEntering ? 260 : 220);
        animator.setInterpolator(new DecelerateInterpolator());
        animator.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator animation) {
                if (mStarted && mAnimator == animator) setOffset((Float) animation.getAnimatedValue());
            }
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                if (mAnimator != animator || !mStarted) return;
                mAnimator = null;
                mEntering = false;
                if (closing) finishDismiss();
                else applySettledLayout();
            }
        });
        animator.start();
    }

    private void settle(boolean expanded) {
        if (!mReady || mClosing || !mStarted) return;
        mEntering = false;
        mExpanded = expanded;
        updateHandleDescription();
        setContentViewport(true);
        animateTo(expanded ? 0f : mCollapsedOffset, false);
    }

    @Override public void dismiss() {
        if (mFinishingClose) super.dismiss();
        else requestClose(false);
    }

    @Override public void cancel() {
        requestClose(true);
    }

    /**
     * Activity 销毁/替换会在没有未完成动画的情况下移除窗口。
     * Activity destruction/replacement removes the window without an outstanding animator.
     */
    void dismissImmediately() {
        mCancelRequested = false;
        finishDismiss();
    }

    private void requestClose(boolean cancelled) {
        if (mFinishingClose) return;
        mCancelRequested |= cancelled;
        if (!mStarted || !mReady || !isShowing() || mActivity.isFinishing() || mActivity.isDestroyed()) {
            finishDismiss();
            return;
        }
        if (mClosing) return;
        mClosing = true;
        mEntering = false;
        disposeDiagnosticAnimation();
        endTouch();
        setContentViewport(true);
        animateTo(mHost.getHeight(), true);
    }

    private void disposeDiagnosticAnimation() {
        if (mList.getAdapter() instanceof FileDiagnosticsAdapter)
            ((FileDiagnosticsAdapter) mList.getAdapter()).dispose();
    }

    private void finishDismiss() {
        disposeDiagnosticAnimation();
        cancelAnimation();
        endTouch();
        mHost.removeCallbacks(mEnsureInitialLayout);
        mFinishingClose = true;
        try {
            if (mCancelRequested) super.cancel();
            else super.dismiss();
        } finally {
            mFinishingClose = false;
            mCancelRequested = false;
        }
    }

    /**
     * handle 的局部坐标随面板移动；速度计算统一使用屏幕坐标。
     * The handle's local coordinates move with the panel; velocity uses screen coordinates throughout.
     */
    private void trackVelocity(MotionEvent event) {
        if (mVelocity == null) return;
        MotionEvent raw = MotionEvent.obtain(event);
        raw.offsetLocation(event.getRawX() - event.getX(), event.getRawY() - event.getY());
        mVelocity.addMovement(raw);
        raw.recycle();
    }

    private float rawY(MotionEvent event, int index) {
        return event.getY(index) + event.getRawY() - event.getY();
    }

    private boolean handleTouch(View view, MotionEvent event) {
        if (!mReady || mClosing || !mStarted) return true;
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            cancelAnimation();
            mEntering = false;
            endTouch();
            mTouchActive = true;
            mGestureStartExpanded = mExpanded;
            mPointerId = event.getPointerId(0);
            mDownY = event.getRawY();
            mDownOffset = mPanel.getTranslationY();
            mVelocity = VelocityTracker.obtain();
        }
        if (!mTouchActive) return true;
        trackVelocity(event);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_MOVE: {
                int index = event.findPointerIndex(mPointerId);
                if (index < 0) break;
                float delta = rawY(event, index) - mDownY;
                if (!mDragging && Math.abs(delta) > mTouchSlop) {
                    mDragging = true;
                    setContentViewport(true);
                }
                if (mDragging) setOffset(mDownOffset + delta);
                break;
            }
            case MotionEvent.ACTION_POINTER_UP: {
                int lifted = event.getActionIndex();
                if (event.getPointerId(lifted) != mPointerId) break;
                int remaining = lifted == 0 ? 1 : 0;
                mPointerId = event.getPointerId(remaining);
                mDownY = rawY(event, remaining);
                mDownOffset = mPanel.getTranslationY();
                mVelocity.clear();
                trackVelocity(event);
                break;
            }
            case MotionEvent.ACTION_UP: {
                boolean dragged = mDragging;
                mVelocity.computeCurrentVelocity(1000, mMaxFlingVelocity);
                float velocity = mVelocity.getYVelocity(mPointerId);
                int target = BottomSheetMotion.releaseTarget(mPanel.getTranslationY(),
                        mCollapsedOffset, mHost.getHeight(), velocity, mMinFlingVelocity);
                endTouch();
                if (!dragged) view.performClick();
                else if (target == BottomSheetMotion.HIDDEN) cancel();
                else settle(target == BottomSheetMotion.EXPANDED);
                break;
            }
            case MotionEvent.ACTION_CANCEL:
                boolean restoreExpanded = mGestureStartExpanded;
                endTouch();
                settle(restoreExpanded);
                break;
            default:
                break;
        }
        return true;
    }

    private void endTouch() {
        mTouchActive = false;
        mDragging = false;
        mPointerId = -1;
        if (mVelocity != null) {
            mVelocity.recycle();
            mVelocity = null;
        }
    }

    @Override protected void onStop() {
        mStarted = false;
        mReady = false;
        mEntering = false;
        mClosing = false;
        mHost.removeCallbacks(mEnsureInitialLayout);
        cancelAnimation();
        endTouch();
        super.onStop();
    }
}
