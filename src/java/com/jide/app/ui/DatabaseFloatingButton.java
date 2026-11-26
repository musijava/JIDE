package com.jide.app.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.RippleDrawable;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewOutlineProvider;
import android.widget.ImageButton;
import com.jide.app.R;
import java.util.ArrayList;
import java.util.List;

public final class DatabaseFloatingButton extends ImageButton {
    public static final int TAB_BAR_SLOT_STEP_DP = 32;
    public static final int MAX_TAB_BAR_DOCKED = 2;

    public interface PositionListener {
        void onPositionChanged(boolean right, float fraction);
    }

    public interface DockListener {
        void onDockChanged(boolean tabBarDocked);
    }

    public interface PreviewListener {
        void onPreviewChanged(boolean reserved);
    }

    private final int touchSlop;
    private int pointer = -1;
    private boolean dragging, right = true, dragLayerRaised;
    private float savedDragTranslationZ;
    private ViewOutlineProvider savedDragOutline;
    private float fraction = .5f, downX, downY, originX, originY;
    private View observedParent;
    private DatabaseFloatingButtonShape surface, rippleMask;
    private int floatingIconColor, toolbarIconColor, displayedIconColor;
    private PositionListener positionListener;
    private DockListener dockListener;
    private PreviewListener previewListener;
    private boolean dockingEnabled, tabBarDocked, previewReserved;
    private boolean belowTabDocked;
    private boolean tabPeerReflow;
    private boolean toolbarEnabled, toolbarDocked, activeToolbar, previewToolbar;
    private float toolbarLeft, toolbarTop, toolbarRight, toolbarBottom, toolbarX, toolbarY;
    private DatabaseFloatingButton replacement;
    private boolean dualSlots, tabBarRight = true, activeReserved, activeRight = true, previewRight = true;
    private int tabBarOrder, activeOrder, previewOrder;
    private float leftDockX, rightDockX;
    private float bodyTop, captureTop, captureBottom, dockX, dockY;
    private Group pair;
    private float placedX=Float.NaN,placedY=Float.NaN;
    private int parentWidth=-1,parentHeight=-1,parentLeft,parentTopPadding,parentRight,parentBottom;
    private final View.OnLayoutChangeListener parentLayout = new View.OnLayoutChangeListener() {
        @Override public void onLayoutChange(View view, int l, int t, int r, int b,
                int oldL, int oldT, int oldR, int oldB) {
            // 形变过程中，图标内边距的更新会请求布局。
            // 父级几何未变时，不得打断同一段动画或手势。
            // Icon padding updates request layout during the morph. An unchanged
            // parent geometry must not interrupt that same animation or gesture.
            if (parentGeometryChanged(view)) updateBounds();
        }
    };

    public DatabaseFloatingButton(Context context, AttributeSet attrs) {
        super(context, attrs);
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        setClickable(true);
        setElevation(0f);
        setStateListAnimator(null);
        setScaleType(ScaleType.CENTER_INSIDE);
        setImageResource(R.drawable.ic_database_tool);
        animate().setUpdateListener(animation -> updateAttachment());
        setDarkTheme(false);
    }

    public void setPositionListener(PositionListener listener) {
        positionListener = listener;
    }

    public void setDockListener(DockListener listener) {
        dockListener = listener;
    }

    public void setPreviewListener(PreviewListener listener) {
        previewListener = listener;
        previewReserved = isTabBarReserved();
        previewRight = isTabBarReservedRight();
        previewOrder = getTabBarReservedOrder();
        previewToolbar = isToolbarReserved();
    }

    /**
     * 拖动预览会覆盖已保存的停靠模式，但不改动该偏好设置。
     * Drag previews override the saved dock mode without changing that preference.
     */
    public boolean isTabBarReserved() {
        if (pair != null && pair.replacedDuringPreview(this)) return false;
        if (pointer < 0 || !dragging) return tabBarDocked;
        if (activeToolbar || !dockingEnabled
                || !canDockTabBar() && (pair == null || !pair.validReplacement(this))) return false;
        if (dualSlots) return activeReserved;
        // 槽位中心取原生页签栏的中心，即使该栏比本视图矮。
        // The slot center is the native tab bar center, including bars shorter than this View.
        float tabTop = 2f * (dockY + getHeight() * .5f) - captureBottom;
        return getX() < dockX + getWidth() && getX() + getWidth() > dockX
                && getY() < captureBottom && getY() + getHeight() > tabTop;
    }

    public boolean isTabBarRight() { return tabBarRight; }
    public int getTabBarOrder() { return tabBarOrder; }
    public boolean isTabBarReservedRight() {
        return dualSlots && pointer >= 0 && dragging ? activeRight : tabBarRight;
    }
    public int getTabBarReservedOrder() {
        if (!dualSlots || pair == null || !pair.usable()) return 0;
        DatabaseFloatingButton other = pair.tabPeer(this, isTabBarReservedRight());
        if (!dockingEnabled || !isTabBarReserved() || other == null) return 0;
        if (pointer >= 0 && dragging) return activeOrder;
        if (other.pointer >= 0 && other.dragging) return 1 - other.activeOrder;
        if (tabBarOrder != other.tabBarOrder) return tabBarOrder < other.tabBarOrder ? 0 : 1;
        return pair.index(this) < pair.index(other) ? 0 : 1;
    }

    /**
     * 单独还原页签位置，与最近一次主体所在侧和纵向偏好分开处理。
     * Restores tab placement separately from the last body side and vertical preference.
     */
    public void restoreTabBarPlacement(boolean onRight, int order) {
        order = Math.max(0, Math.min(1, order));
        if (tabBarRight == onRight && tabBarOrder == order) {
            if (pointer >= 0) finishGesture(false, false);
            return;
        }
        finishGesture(false, false, false);
        tabBarRight = onRight;
        tabBarOrder = order;
        if (pair != null) pair.clearPin();
        place(false);
        if (dockListener != null) dockListener.onDockChanged(tabBarDocked);
        notifyPairPreviewChanged();
    }

    private void notifyPreviewChanged() {
        boolean reserved = isTabBarReserved(), side = isTabBarReservedRight();
        boolean toolbar = isToolbarReserved();
        int order = getTabBarReservedOrder();
        if (previewToolbar == toolbar && previewReserved == reserved && (!reserved || previewRight == side && previewOrder == order)) return;
        previewReserved = reserved;
        previewToolbar = toolbar;
        previewRight = side;
        previewOrder = order;
        if (previewListener != null) previewListener.onPreviewChanged(reserved);
    }

    private void notifyPairPreviewChanged() {
        if (pair == null) notifyPreviewChanged();
        else for (DatabaseFloatingButton entry : pair.members) entry.notifyPreviewChanged();
    }

    private boolean nearestTabRight() {
        return getX() + getWidth() * .5f >= (minimumX() + maximumX() + getWidth()) * .5f;
    }

    private int insertionOrder(boolean side) {
        if (pair == null || !pair.usable()) return 0;
        DatabaseFloatingButton other = pair.tabPeer(this, side);
        if (other == null) return 0;
        // 使用两个槽位的基准中点，绝不使用正在动画的同伴位置。
        // Use the canonical midpoint of the two slots, never an animating peer position.
        float boundary = (side ? rightDockX : leftDockX) + getWidth() * .5f
                + (side ? -.5f : .5f) * tabSlotStep();
        return side ? getX() + getWidth() * .5f >= boundary ? 0 : 1
                : getX() + getWidth() * .5f <= boundary ? 0 : 1;
    }

    private void refreshTabPreview(boolean animatePeer) {
        if (pointer >= 0 && dragging) {
            activeToolbar = capturesToolbar();
            replacement = null;
            if (!dualSlots) { notifyPairPreviewChanged(); return; }
            activeRight = nearestTabRight();
            activeOrder = insertionOrder(activeRight);
            float edge = activeRight ? rightDockX : leftDockX;
            float slotLeft = edge, slotRight = edge + getWidth();
            if (pair != null && pair.usable()) {
                DatabaseFloatingButton other = pair.tabPeer(this, activeRight);
                if (other != null) {
                    if (activeRight) slotLeft -= tabSlotStep();
                    else slotRight += tabSlotStep();
                }
            }
            float tabTop = 2f * (dockY + getHeight() * .5f) - captureBottom;
            activeReserved = !activeToolbar && dockingEnabled && canDockTabBar() && getX() < slotRight && getX() + getWidth() > slotLeft
                    && getY() < captureBottom && getY() + getHeight() > tabTop;
            if (!activeToolbar && dockingEnabled && !canDockTabBar() && pair != null) {
                replacement = pair.replacementAt(this);
                if (replacement != null) {
                    activeRight = replacement.tabBarRight;
                    activeOrder = pair.savedTabOrder(replacement);
                    activeReserved = true;
                }
            }
        }
        if (pair != null && pair.usable()) pair.reflowTabPreview(animatePeer);
        notifyPairPreviewChanged();
    }

    private float tabSlotX() {
        if (!dualSlots) return dockX;
        boolean side = isTabBarReservedRight();
        int order = getTabBarReservedOrder();
        float step = tabSlotStep();
        return (side ? rightDockX : leftDockX) + (side ? -step : step) * order;
    }

    private float tabSlotStep() {
        float step = Math.min(Math.round(dp(TAB_BAR_SLOT_STEP_DP)), getWidth());
        if (pair != null && pair.usable()) for (DatabaseFloatingButton entry : pair.members)
            if (pair.eligible(entry)) step = Math.min(step, entry.getWidth());
        return step;
    }

    /**
     * 旧式固定槽位几何。边界未变时保留进行中的手势与动画。
     * Legacy fixed-slot geometry. Unchanged bounds preserve active gestures and animations.
     */
    public void setDockingBounds(float contentTop, float captureStart, float captureEnd,
            float anchorX, float anchorY, boolean enabled) {
        setDockingBoundsInternal(contentTop, captureStart, captureEnd, anchorX, anchorX, anchorY, enabled, false);
    }

    /**
     * 原生页签几何，左右边缘锚点可独立选择。
     * Native tab geometry with independently selectable left and right edge anchors.
     */
    public void setDockingBounds(float contentTop, float captureStart, float captureEnd,
            float leftAnchorX, float rightAnchorX, float anchorY, boolean enabled) {
        setDockingBoundsInternal(contentTop, captureStart, captureEnd,
                leftAnchorX, rightAnchorX, anchorY, enabled, true);
    }

    private void setDockingBoundsInternal(float contentTop, float captureStart, float captureEnd,
            float leftAnchorX, float rightAnchorX, float anchorY, boolean enabled, boolean flexible) {
        if (!finite(contentTop) || !finite(captureStart) || !finite(captureEnd)
                || !finite(leftAnchorX) || !finite(rightAnchorX) || !finite(anchorY)) return;
        enabled = enabled && captureEnd > captureStart;
        if (bodyTop == contentTop && captureTop == captureStart && captureBottom == captureEnd
                && leftDockX == leftAnchorX && rightDockX == rightAnchorX && dockY == anchorY
                && dockingEnabled == enabled && dualSlots == flexible) return;
        bodyTop = contentTop;
        captureTop = captureStart;
        captureBottom = captureEnd;
        leftDockX = leftAnchorX;
        rightDockX = rightAnchorX;
        dockX = leftAnchorX;
        dockY = anchorY;
        dualSlots = flexible;
        dockingEnabled = enabled;
        if (pair != null) pair.clearPin();
        updateBounds();
    }

    public boolean isTabBarDocked() { return tabBarDocked; }
    public int getTabBarDockedCount() { return pair == null ? tabBarDocked ? 1 : 0 : pair.dockedCount(null); }
    public boolean canDockTabBar() { return pair == null || pair.dockedCount(this) < MAX_TAB_BAR_DOCKED; }

    /**
     * 只有显式指定了工具栏目标的项，才可以接管它的矩形。
     * Only entries explicitly given a toolbar target may capture its rectangle.
     */
    public void setToolbarDockingBounds(float captureLeft, float captureTop, float captureRight,
            float captureBottom, float anchorX, float anchorY, boolean enabled) {
        if (!finite(captureLeft) || !finite(captureTop) || !finite(captureRight)
                || !finite(captureBottom) || !finite(anchorX) || !finite(anchorY)) return;
        enabled = enabled && captureRight > captureLeft && captureBottom > captureTop;
        if (toolbarLeft == captureLeft && toolbarTop == captureTop && toolbarRight == captureRight
                && toolbarBottom == captureBottom && toolbarX == anchorX && toolbarY == anchorY
                && toolbarEnabled == enabled) return;
        toolbarLeft = captureLeft; toolbarTop = captureTop;
        toolbarRight = captureRight; toolbarBottom = captureBottom;
        toolbarX = anchorX; toolbarY = anchorY; toolbarEnabled = enabled;
        if (pair != null) pair.clearPin();
        updateBounds();
    }

    public boolean isToolbarDocked() { return toolbarDocked; }
    public boolean isBelowTabDocked() { return belowTabDocked; }

    /**
     * 在还原普通主体与停靠偏好之后，再还原页签下方的固定边缘点。
     * Restore the fixed edge point below tabs after restoring ordinary body and dock preferences.
     */
    public void restoreBelowTabDocked(boolean docked) {
        if (pointer >= 0 || tabBarDocked || toolbarDocked || belowTabDocked == docked) return;
        belowTabDocked = docked;
        if (pair != null) pair.clearPin();
        place(false);
    }
    public boolean isToolbarReserved() {
        return pointer >= 0 && dragging ? activeToolbar : toolbarDocked;
    }

    /**
     * 该偏好在工具栏几何尚不可用的初始化阶段即可保留。
     * The preference survives initialization before toolbar geometry is available.
     */
    public void restoreToolbarDocked(boolean docked) {
        if (toolbarDocked == docked && (!docked || !tabBarDocked)) {
            if (pointer >= 0) finishGesture(false, false);
            return;
        }
        finishGesture(false, false, false);
        toolbarDocked = docked;
        if (docked) { tabBarDocked = false; belowTabDocked = false; }
        if (pair != null) pair.clearPin();
        place(false);
        if (dockListener != null) dockListener.onDockChanged(tabBarDocked);
        notifyPairPreviewChanged();
    }

    private boolean capturesToolbar() {
        float centerX = getX() + getWidth() * .5f, centerY = getY() + getHeight() * .5f;
        return toolbarEnabled && centerX >= toolbarLeft && centerX < toolbarRight
                && centerY >= toolbarTop && centerY < toolbarBottom;
    }

    /**
     * 还原停靠状态，与最近一次主体贴边偏好无关。
     * Restore docking independently of the last body edge preference.
     */
    public void restoreTabBarDocked(boolean docked) {
        docked = docked && canDockTabBar();
        if (tabBarDocked == docked && (!docked || !toolbarDocked)) {
            if (pointer >= 0) finishGesture(false, false);
            return;
        }
        finishGesture(false, false, false);
        tabBarDocked = docked;
        if (docked) { toolbarDocked = false; belowTabDocked = false; }
        if (pair != null) pair.clearPin();
        place(false);
        if (dockListener != null) dockListener.onDockChanged(tabBarDocked);
        notifyPairPreviewChanged();
    }

    /**
     * 一次调用把两个项互相关联；静止的一项在被拖动时让位给另一项。
     * One call links both entries; a resting entry yields to the other entry when dragged.
     */
    public void setPeer(DatabaseFloatingButton other) {
        if(other==this)throw new IllegalArgumentException("A floating entry cannot be its own peer");
        if(pair!=null)pair.unlink();
        if(other==null){place(false);return;}
        bindGroup(this, other);
    }

    /**
     * 成员顺序可确定地消解非法的还原停靠模式与相同的槽位排序。
     * Member order resolves invalid restored dock modes and equal slot ranks deterministically.
     */
    public static void bindGroup(DatabaseFloatingButton... entries) {
        if (entries == null || entries.length < 2 || entries.length > 3)
            throw new IllegalArgumentException("A floating group needs two or three entries");
        List<DatabaseFloatingButton> members = new ArrayList<>();
        for (DatabaseFloatingButton entry : entries) {
            if (entry == null || members.contains(entry)) throw new IllegalArgumentException("Floating entries must be distinct");
            members.add(entry);
        }
        for (DatabaseFloatingButton entry : members) if (entry.pair != null) entry.pair.unlink();
        Group group = new Group(entries.clone());
        int docked = 0;
        for (DatabaseFloatingButton entry : group.members) {
            entry.finishGesture(false, false, false);
            entry.pair = group;
            if (entry.tabBarDocked && ++docked > MAX_TAB_BAR_DOCKED) {
                entry.tabBarDocked = false;
                if (entry.dockListener != null) entry.dockListener.onDockChanged(false);
            }
        }
        group.members[0].place(false);
        group.members[0].notifyPairPreviewChanged();
    }

    /**
     * 父级尺寸变化(含输入法)只改变显示坐标，不改变这份已保存的偏好。
     * Parent resizing (including IME) changes displayed coordinates, never this saved preference.
     */
    public void restorePosition(boolean onRight, float verticalFraction) {
        finishGesture(false, false);
        belowTabDocked = false;
        right = onRight;
        if(pair!=null)pair.clearPin();
        fraction = Float.isNaN(verticalFraction) || Float.isInfinite(verticalFraction)
                ? .5f : clamp(verticalFraction, 0f, 1f);
        place(false);
    }

    public void setDarkTheme(boolean dark) {
        surface = new DatabaseFloatingButtonShape(getResources().getDisplayMetrics().density,
                getResources().getColor(dark ? R.color.database_workspace_bg_dark
                        : R.color.database_workspace_bg),
                getResources().getColor(dark ? R.color.database_workspace_border_dark
                        : R.color.database_workspace_border), false);
        rippleMask = new DatabaseFloatingButtonShape(getResources().getDisplayMetrics().density,
                0xFFFFFFFF, 0, true);
        setBackground(new RippleDrawable(ColorStateList.valueOf(getResources().getColor(dark
                ? R.color.icon_ripple_dark : R.color.icon_ripple)), surface, rippleMask));
        int padding = Math.round(dp(10));
        setPadding(padding, padding, padding, padding);
        int iconColor = getResources().getColor(dark
                ? R.color.database_workspace_text_dark : R.color.database_workspace_text);
        // 在两种主题下都只淡化共用的入口图标。
        // Soften only the shared entry icons in both themes.
        floatingIconColor = (iconColor & 0x00FFFFFF) | 0xBF000000;
        // 停靠到工具栏时，文件入口使用与工具栏标题相同的颜色。
        // The file entry uses the same color as the Toolbar title when docked there.
        toolbarIconColor = getResources().getColor(dark ? R.color.icon_dark : R.color.icon_light);
        updateAttachment();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (getParent() instanceof View) {
            observedParent = (View) getParent();
            observedParent.addOnLayoutChangeListener(parentLayout);
        }
        updateBounds();
    }

    @Override protected void onDetachedFromWindow() {
        finishGesture(false, false);
        if (observedParent != null) observedParent.removeOnLayoutChangeListener(parentLayout);
        observedParent = null;
        super.onDetachedFromWindow();
    }

    @Override protected void onVisibilityChanged(View changed, int visibility) {
        super.onVisibilityChanged(changed, visibility);
        if (visibility != VISIBLE) finishGesture(false, false);
        else updateBounds();
        if (dualSlots && pair != null) {
            pair.reflowTabPreview(true);
            notifyPairPreviewChanged();
        }
    }

    @Override public void onWindowFocusChanged(boolean hasWindowFocus) {
        super.onWindowFocusChanged(hasWindowFocus);
        if (!hasWindowFocus) finishGesture(false, false);
    }

    @Override public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        if (!enabled && pointer >= 0) finishGesture(false, false);
        if (pair == null) return;
        pair.reflowTabPreview(true);
        notifyPairPreviewChanged();
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        updateBounds();
    }

    private boolean parentGeometryChanged(View view) {
        return parentWidth!=view.getWidth()||parentHeight!=view.getHeight()
                ||parentLeft!=view.getPaddingLeft()||parentTopPadding!=view.getPaddingTop()
                ||parentRight!=view.getPaddingRight()||parentBottom!=view.getPaddingBottom();
    }

    private void updateBounds() {
        if (getParent() instanceof View) {
            View view=(View)getParent();
            parentWidth=view.getWidth();parentHeight=view.getHeight();
            parentLeft=view.getPaddingLeft();parentTopPadding=view.getPaddingTop();
            parentRight=view.getPaddingRight();parentBottom=view.getPaddingBottom();
        }
        animate().cancel();
        if (pointer >= 0) {
            setX(clamp(getX(), minimumX(), maximumX()));
            setY(clamp(getY(), dragMinimumY(), maximumY()));
            updateAttachment();
        } else place(false);
        refreshTabPreview(false);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            if (!isEnabled() || !isShown() || !hasBounds()) return false;
            if (pair != null && pair.hasOtherGesture(this)) return false;
            if (yieldOverlappingTabDown(event)) return false;
            clearGesture();
            tabPeerReflow = false;
            pointer = event.getPointerId(0);
            downX = rawX(event, 0);
            downY = rawY(event, 0);
            originX = getX();
            originY = getY();
            setPressed(true);
            getParent().requestDisallowInterceptTouchEvent(true);
            notifyPreviewChanged();
            return true;
        }
        if (pointer < 0) return false;
        if (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP) {
            int index = event.findPointerIndex(pointer);
            if (index < 0) {
                finishGesture(true, true);
                return true;
            }
            move(event, index);
            if (action == MotionEvent.ACTION_UP) {
                boolean clicked = !dragging;
                finishGesture(true, true);
                if (clicked) performClick();
            }
        } else if (action == MotionEvent.ACTION_POINTER_UP) {
            int lifted = event.getActionIndex();
            if (event.getPointerId(lifted) == pointer) {
                move(event, lifted);
                int next = lifted == 0 ? 1 : 0;
                if (next < event.getPointerCount()) {
                    pointer = event.getPointerId(next);
                    downX = rawX(event, next);
                    downY = rawY(event, next);
                    originX = getX();
                    originY = getY();
                } else finishGesture(true, true);
            }
        } else if (action == MotionEvent.ACTION_CANCEL) {
            // 页签位置预览是事务性的；普通主体取消时仍保持原有语义。
            // Tab placement previews are transactional; ordinary body cancellation keeps its old semantics.
            finishGesture(!toolbarDocked && !belowTabDocked && !activeToolbar && replacement == null
                    && (pair == null || !pair.hasReplacementPreview(this))
                    && (!dualSlots || !tabBarDocked && !overlapsCapture(getY())), true);
        }
        return true;
    }

    /**
     * 这块共用的命中区更靠近父级中心时，父级可以先让另一个项接手。
     * The parent can try the sibling when this shared hit area is nearer its center.
     */
    private boolean yieldOverlappingTabDown(MotionEvent event) {
        if (!dualSlots || pair == null || !pair.usable() || !stableTabSlot()) return false;
        // MotionEvent 坐标是局部的；两个 View 共用这个父级坐标空间。
        // MotionEvent coordinates are local; both Views share this parent coordinate space.
        float x = getX() + event.getX(), y = getY() + event.getY();
        for (DatabaseFloatingButton other : pair.members) {
            if (other == this || !other.dualSlots || !other.isEnabled() || !other.isShown() || !other.stableTabSlot()
                    || tabBarRight != other.tabBarRight) continue;
            if (!(x >= getX() && x < getX() + getWidth() && y >= getY() && y < getY() + getHeight()
                    && x >= other.getX() && x < other.getX() + other.getWidth()
                    && y >= other.getY() && y < other.getY() + other.getHeight())) continue;
            float dx = x - getX() - getWidth() * .5f, dy = y - getY() - getHeight() * .5f;
            float ox = x - other.getX() - other.getWidth() * .5f;
            float oy = y - other.getY() - other.getHeight() * .5f;
            float ownDistance = dx * dx + dy * dy, otherDistance = ox * ox + oy * oy;
            if (otherDistance < ownDistance || otherDistance == ownDistance && pair.index(other) < pair.index(this)) return true;
        }
        return false;
    }

    private boolean stableTabSlot() {
        return pointer < 0 && !dragging && tabBarPlaced()
                && Math.abs(getX() - placedX) < .01f && Math.abs(getY() - placedY) < .01f;
    }

    private void move(MotionEvent event, int index) {
        float dx = rawX(event, index) - downX, dy = rawY(event, index) - downY;
        if (Float.isNaN(dx) || Float.isNaN(dy) || Float.isInfinite(dx) || Float.isInfinite(dy)) return;
        if (!dragging && dx * dx + dy * dy > (float) touchSlop * touchSlop) {
            dragging = true;
            raiseDragLayer();
            setPressed(false);
        }
        if (dragging) {
            setX(clamp(originX + dx, minimumX(), maximumX()));
            setY(clamp(originY + dy, dragMinimumY(), maximumY()));
            refreshTabPreview(true);
            updateAttachment();
        }
    }

    private void finishGesture(boolean save, boolean animated) {
        finishGesture(save, animated, true);
    }

    private void finishGesture(boolean save, boolean animated, boolean notifyPreview) {
        boolean changed = pointer >= 0 && dragging && save && hasBounds();
        boolean previousDock = tabBarDocked, previousToolbar = toolbarDocked, previousSide = tabBarRight;
        int previousOrder = tabBarOrder;
        DatabaseFloatingButton[] peers = pair == null ? new DatabaseFloatingButton[0] : pair.members;
        int[] peerOrders = new int[peers.length];
        boolean[] peerModes = new boolean[peers.length];
        for (int i = 0; i < peers.length; i++) {
            peerOrders[i] = peers[i].tabBarOrder; peerModes[i] = peers[i].tabBarDocked;
        }
        DatabaseFloatingButton displaced = changed && pair != null && pair.validReplacement(this) ? replacement : null;
        boolean rejectedDock = changed && !activeToolbar && dockingEnabled && overlapsCapture(getY())
                && !canDockTabBar() && displaced == null;
        if (rejectedDock) changed = false;
        if (changed) {
            belowTabDocked = false;
            toolbarDocked = activeToolbar;
            tabBarDocked = !toolbarDocked && dockingEnabled && (displaced != null || overlapsCapture(getY()));
            if (displaced != null) {
                displaced.tabBarDocked = false;
                displaced.belowTabDocked = true;
                displaced.right = displaced.tabBarRight;
                displaced.fraction = 0f;
            }
            if (dualSlots && tabBarDocked) {
                tabBarRight = displaced == null ? nearestTabRight() : activeRight;
                tabBarOrder = displaced == null ? insertionOrder(tabBarRight) : activeOrder;
                for (DatabaseFloatingButton other : peers) if (other != this && other.tabBarDocked
                        && other.tabBarRight == tabBarRight) other.tabBarOrder = 1 - tabBarOrder;
            }
            if (dualSlots) for (DatabaseFloatingButton other : peers) if (other != this && other.tabBarDocked
                    && (!tabBarDocked || other.tabBarRight != tabBarRight)
                    && !pair.hasSavedTabPeer(other)) other.tabBarOrder = 0;
        }
        clearGesture();
        if (changed && !tabBarDocked && !toolbarDocked) {
            right = getX() - minimumX() >= (maximumX() - minimumX()) * .5f;
            float range = maximumY() - minimumY();
            if (range > 0f) fraction = clamp((getY() - minimumY()) / range, 0f, 1f);
        }
        if(changed&&pair!=null){pair.pinStationary(this);pair.displaced=displaced;}
        place(animated);
        if(changed&&!tabBarDocked&&!toolbarDocked&&pair!=null)saveResolvedBodyPosition();
        if (displaced != null) displaced.saveResolvedBodyPosition();
        if (pair != null) pair.displaced = null;
        if (changed && !toolbarDocked && (!dualSlots || !tabBarDocked) && positionListener != null)
            positionListener.onPositionChanged(right, fraction);
        if (displaced != null && displaced.positionListener != null)
            displaced.positionListener.onPositionChanged(displaced.right, displaced.fraction);
        if ((previousDock != tabBarDocked || previousToolbar != toolbarDocked
                || dualSlots && (previousSide != tabBarRight || previousOrder != tabBarOrder))
                && dockListener != null) dockListener.onDockChanged(tabBarDocked);
        for (int i = 0; i < peers.length; i++) if (peers[i] != this
                && (peerOrders[i] != peers[i].tabBarOrder || peerModes[i] != peers[i].tabBarDocked)
                && peers[i].dockListener != null) peers[i].dockListener.onDockChanged(peers[i].tabBarDocked);
        if (dualSlots && pair != null && pair.usable()) pair.reflowTabPreview(animated);
        if (notifyPreview) notifyPairPreviewChanged();
    }

    private void raiseDragLayer() {
        if (dragLayerRaised) return;
        savedDragTranslationZ = getTranslationZ();
        savedDragOutline = getOutlineProvider();
        float highest = getZ();
        if (pair != null) for (DatabaseFloatingButton other : pair.members)
            if (other.getParent() == getParent()) highest = Math.max(highest, other.getZ());
        // 只调整绘制顺序；表面本身已经绘制了匹配的阴影。
        // Reorder drawing only; the surface already paints its own matching shadow.
        setOutlineProvider(null);
        setTranslationZ(highest + dp(1) - getElevation());
        dragLayerRaised = true;
    }

    private void restoreDragLayer() {
        if (!dragLayerRaised) return;
        setTranslationZ(savedDragTranslationZ);
        setOutlineProvider(savedDragOutline);
        savedDragOutline = null;
        dragLayerRaised = false;
    }

    private void clearGesture() {
        animate().cancel();
        restoreDragLayer();
        if (pair != null) pair.clearReplacementPreview(this);
        pointer = -1;
        dragging = false;
        activeToolbar = false;
        replacement = null;
        setPressed(false);
        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
    }

    private boolean tabBarPlaced() { return tabBarDocked && dockingEnabled; }
    private boolean toolbarPlaced() { return toolbarDocked && toolbarEnabled; }
    private boolean belowTabPlaced() { return belowTabDocked && dockingEnabled; }
    private boolean fixedDockPlaced() { return tabBarPlaced() || toolbarPlaced() || belowTabPlaced(); }
    private float belowTabY() { return clamp(captureBottom, parentTop(), maximumY()); }
    private void saveResolvedBodyPosition() {
        if (maximumX() > minimumX()) right = placedX - minimumX() >= (maximumX() - minimumX()) * .5f;
        float range = maximumY() - minimumY();
        if (range > 0f) fraction = clamp((placedY - minimumY()) / range, 0f, 1f);
    }
    private boolean overlapsCapture(float y) {
        return y < captureBottom && y + getHeight() > captureTop;
    }
    private float preferredX(){return toolbarPlaced()?clamp(toolbarX,minimumX(),maximumX()):tabBarPlaced()?clamp(tabSlotX(),minimumX(),maximumX()):right?maximumX():minimumX();}
    private float preferredY(){return toolbarPlaced()?clamp(toolbarY,dragMinimumY(),maximumY()):tabBarPlaced()?clamp(dockY,dragMinimumY(),maximumY()):belowTabPlaced()?belowTabY():minimumY()+(maximumY()-minimumY())*fraction;}
    private void place(boolean animated) {
        if (!hasBounds()) return;
        if(pair!=null&&pair.usable()){pair.place(this,animated);return;}
        placeAt(preferredX(),preferredY(),animated,true);
    }
    private void placeAt(float x,float y,boolean animated,boolean force){
        x=clamp(x,minimumX(),maximumX());y=clamp(y,fixedDockPlaced()?dragMinimumY():minimumY(),maximumY());
        if(!force&&placedX==x&&placedY==y)return;
        placedX=x;placedY=y;
        animate().cancel();
        // 吸附动画全过程中，两个端点都留在同一组边界内。
        // Both endpoints remain inside the same bounds throughout the snap animation.
        setX(clamp(getX(),minimumX(),maximumX()));
        setY(clamp(getY(),dragMinimumY(),maximumY()));
        updateAttachment();
        if(animated&&isShown())animate().x(x).y(y).setDuration(180L).start();
        else{setX(x);setY(y);updateAttachment();}
    }
    /**
     * 尺寸变化使用一个稳定的锚点；拖动结束后则以静止的同伴作为锚点。
     * Resizes use one stable anchor, while a completed drag makes its stationary peer the anchor.
     */
    private static final class Group{
        final DatabaseFloatingButton[] members;
        final DatabaseFloatingButton first,second;
        DatabaseFloatingButton anchor;
        DatabaseFloatingButton displaced;
        DatabaseFloatingButton previewOwner, previewDisplaced;
        final float[] previewHitX, previewHitY;
        final boolean[] returningFromPreview;
        long previewHitGeometry;
        final float[] bodyX,bodyY;
        boolean bodyPinned;
        long pinnedGeometry;
        float pinnedX=Float.NaN,pinnedY=Float.NaN,releaseX,releaseY;int pinnedWidth,pinnedHeight;
        DatabaseFloatingButton releasing;boolean pinnedRight;
        int pinnedButtonWidth,pinnedButtonHeight,pinnedLeft,pinnedTop,pinnedRightPadding,pinnedBottom;
        Group(DatabaseFloatingButton[] members){this.members=members;first=members[0];second=members[1];anchor=first;bodyX=new float[members.length];bodyY=new float[members.length];previewHitX=new float[members.length];previewHitY=new float[members.length];returningFromPreview=new boolean[members.length];}
        DatabaseFloatingButton other(DatabaseFloatingButton button){return button==first?second:first;}
        int index(DatabaseFloatingButton entry){for(int i=0;i<members.length;i++)if(members[i]==entry)return i;return -1;}
        int dockedCount(DatabaseFloatingButton except){int count=0;for(DatabaseFloatingButton entry:members)if(entry!=except&&entry.tabBarDocked)count++;return count;}
        boolean hasSavedTabPeer(DatabaseFloatingButton entry){
            for(DatabaseFloatingButton other:members)if(other!=entry&&other.tabBarDocked
                    &&other.tabBarRight==entry.tabBarRight)return true;
            return false;
        }
        boolean hasOtherGesture(DatabaseFloatingButton except){for(DatabaseFloatingButton entry:members)if(entry!=except&&entry.pointer>=0)return true;return false;}
        boolean eligible(DatabaseFloatingButton entry){return entry.getParent()==first.getParent()&&entry.hasBounds()&&entry.getVisibility()==VISIBLE;}
        boolean replacedDuringPreview(DatabaseFloatingButton entry){
            for(DatabaseFloatingButton moving:members)if(moving.replacement==entry&&validReplacement(moving))return true;
            return false;
        }
        boolean validReplacement(DatabaseFloatingButton moving){
            DatabaseFloatingButton target=moving.replacement;
            return moving.pointer>=0&&moving.dragging&&moving.dockingEnabled&&!moving.activeToolbar
                    &&target!=null&&eligible(target)&&target.isShown()&&target.isEnabled()
                    &&target.pointer<0&&target.tabBarPlaced()
                    &&(previewOwner!=moving||previewHitGeometry==hitGeometry());
        }
        int savedTabOrder(DatabaseFloatingButton entry){
            for(DatabaseFloatingButton other:members)if(other!=entry&&eligible(other)&&other.tabBarPlaced()
                    &&other.tabBarRight==entry.tabBarRight)
                return entry.tabBarOrder!=other.tabBarOrder?entry.tabBarOrder<other.tabBarOrder?0:1:index(entry)<index(other)?0:1;
            return 0;
        }
        float savedTabX(DatabaseFloatingButton entry){
            float x=(entry.tabBarRight?entry.rightDockX:entry.leftDockX)
                    +(entry.tabBarRight?-1f:1f)*entry.tabSlotStep()*savedTabOrder(entry);
            return clamp(x,entry.minimumX(),entry.maximumX());
        }
        DatabaseFloatingButton replacementAt(DatabaseFloatingButton moving){
            long currentGeometry=hitGeometry();
            if(previewHitGeometry!=currentGeometry){previewDisplaced=null;previewHitGeometry=currentGeometry;}
            float cx=moving.getX()+moving.getWidth()*.5f,cy=moving.getY()+moving.getHeight()*.5f;
            DatabaseFloatingButton best=null;float overlap=-1f,distance=Float.POSITIVE_INFINITY,hitX=0f,hitY=0f;
            for(DatabaseFloatingButton entry:members){
                boolean movedByPreview=previewOwner==moving&&previewDisplaced==entry;
                if(entry==moving||!eligible(entry)||!entry.isShown()||!entry.isEnabled()
                        ||!entry.tabBarPlaced()||entry.pointer>=0)continue;
                // 按项当前可见的位置判定命中，包括正在吸附中的位置。
                // 一旦它让位，就保留该命中矩形，直到本次拖动离开或提交。
                // Hit the entry where it is visible, including an in-flight snap. Once it
                // yields, retain that hit rectangle until this drag leaves or is committed.
                int member=index(entry);
                // 从这个预览返回的目标属于它已保存的页签槽位。
                // 跟随其实时返回路径会让附近的手指再次把它拉下来。
                // A target returning from this preview belongs to its saved tab slot.
                // Following its live return path would let a nearby finger pull it down again.
                boolean returning=previewOwner==moving&&returningFromPreview[member];
                float x=movedByPreview?previewHitX[member]:returning?savedTabX(entry):entry.getX();
                float y=movedByPreview?previewHitY[member]:returning?clamp(entry.dockY,entry.dragMinimumY(),entry.maximumY()):entry.getY();
                float tabTop=2f*(entry.dockY+entry.getHeight()*.5f)-entry.captureBottom;
                if(!movedByPreview&&(y>=entry.captureBottom||y+entry.getHeight()<=tabTop))continue;
                float width=Math.min(moving.getX()+moving.getWidth(),x+entry.getWidth())-Math.max(moving.getX(),x);
                float height=Math.min(moving.getY()+moving.getHeight(),y+entry.getHeight())-Math.max(moving.getY(),y);
                if(width<=0f||height<=0f)continue;
                float area=width*height;
                float dx=cx-x-entry.getWidth()*.5f,dy=cy-y-entry.getHeight()*.5f,d=dx*dx+dy*dy;
                if(area>overlap||area==overlap&&(d<distance||d==distance
                        &&previewOwner==moving&&entry==previewDisplaced)){
                    overlap=area;distance=d;best=entry;hitX=x;hitY=y;
                }
            }
            if(best!=null){int member=index(best);previewHitX[member]=hitX;previewHitY[member]=hitY;}
            return best;
        }
        private DatabaseFloatingButton replacementPreview(){
            for(DatabaseFloatingButton entry:members)if(validReplacement(entry))return entry.replacement;
            return null;
        }
        void clearReplacementPreview(DatabaseFloatingButton owner){
            if(previewOwner!=owner)return;
            previewOwner=null;previewDisplaced=null;
            for(int i=0;i<returningFromPreview.length;i++)returningFromPreview[i]=false;
        }
        boolean hasReplacementPreview(DatabaseFloatingButton owner){
            return previewOwner==owner;
        }
        private long hitGeometry(){
            long value=geometry();
            for(DatabaseFloatingButton entry:members){
                value=value*31+Float.floatToIntBits(entry.bodyTop);
                value=value*31+Float.floatToIntBits(entry.captureTop);
                value=value*31+Float.floatToIntBits(entry.captureBottom);
                value=value*31+Float.floatToIntBits(entry.leftDockX);
                value=value*31+Float.floatToIntBits(entry.rightDockX);
                value=value*31+Float.floatToIntBits(entry.dockY);
                value=value*31+(entry.dockingEnabled?1:0);
            }
            return value;
        }
        DatabaseFloatingButton tabPeer(DatabaseFloatingButton entry,boolean side){
            for(DatabaseFloatingButton other:members)if(other!=entry&&eligible(other)&&other.dockingEnabled
                    &&other.isTabBarReserved()&&other.isTabBarReservedRight()==side)return other;
            return null;
        }
        void unlink(){
            for(DatabaseFloatingButton entry:members){entry.restoreDragLayer();entry.pair=null;}
            for(DatabaseFloatingButton entry:members){if(entry.pointer<0)entry.place(false);entry.notifyPreviewChanged();}
        }
        void clearPin(){pinnedX=pinnedY=Float.NaN;releasing=null;bodyPinned=false;}
        void pinStationary(DatabaseFloatingButton moving){
            if(members.length>2){
                bodyPinned=true;pinnedGeometry=geometry();releasing=moving;
                for(int i=0;i<members.length;i++){bodyX[i]=members[i].placedX;bodyY[i]=members[i].placedY;}
                return;
            }
            anchor=other(moving);pinnedX=anchor.placedX;pinnedY=anchor.placedY;
            pinnedRight=anchor.maximumX()>anchor.minimumX()?anchor.placedX-anchor.minimumX()>=(anchor.maximumX()-anchor.minimumX())*.5f:anchor.right;
            releasing=moving;releaseX=moving.getX();releaseY=moving.getY();
            if(anchor.getParent() instanceof View){
                View parent=(View)anchor.getParent();pinnedWidth=parent.getWidth();pinnedHeight=parent.getHeight();
                pinnedButtonWidth=anchor.getWidth();pinnedButtonHeight=anchor.getHeight();
                pinnedLeft=parent.getPaddingLeft();pinnedTop=parent.getPaddingTop();pinnedRightPadding=parent.getPaddingRight();pinnedBottom=parent.getPaddingBottom();
            }
        }
        boolean usable(){int count=0;for(DatabaseFloatingButton entry:members)if(eligible(entry))count++;return count>1;}
        void reflowTabPreview(boolean animated) {
            DatabaseFloatingButton current=replacementPreview();
            if(current!=null||previewDisplaced!=null){
                if(previewDisplaced!=null&&previewDisplaced!=current)
                    returningFromPreview[index(previewDisplaced)]=true;
                if(current!=null){
                    for(DatabaseFloatingButton entry:members)if(entry.replacement==current){
                        previewOwner=entry;
                        break;
                    }
                }
                previewDisplaced=current;
                // 预览把目标固定在其自身的边缘与页签底部，且不改变偏好。
                // Preview fixes the target to its own edge and the tab bottom without changing preferences.
                placeGroup(null,animated);
                return;
            }
            for (DatabaseFloatingButton entry : members) {
                if (entry.dualSlots && eligible(entry) && entry.pointer < 0 && entry.tabBarPlaced()
                        && !replacedDuringPreview(entry)) {
                    if (hasOtherGesture(entry) && Math.abs(entry.getY() - entry.preferredY()) < .5f)
                        entry.tabPeerReflow = true;
                    entry.placeAt(entry.preferredX(), entry.preferredY(), animated, false);
                }
            }
        }

        void place(DatabaseFloatingButton requested,boolean animated){
            if(members.length>2){placeGroup(requested,animated);return;}
            DatabaseFloatingButton fixed=anchor,moving=other(fixed);
            View parent=(View)fixed.getParent();
            if(parent.getWidth()!=pinnedWidth||parent.getHeight()!=pinnedHeight
                    ||fixed.getWidth()!=pinnedButtonWidth||fixed.getHeight()!=pinnedButtonHeight
                    ||parent.getPaddingLeft()!=pinnedLeft||parent.getPaddingTop()!=pinnedTop
                    ||parent.getPaddingRight()!=pinnedRightPadding||parent.getPaddingBottom()!=pinnedBottom)clearPin();
            if(first.fixedDockPlaced()||second.fixedDockPlaced()){
                placeWithTabBar(requested,animated);
                return;
            }
            float fixedX=fixed.pointer>=0?clamp(fixed.getX(),fixed.minimumX(),fixed.maximumX()):Float.isNaN(pinnedX)?fixed.preferredX():pinnedRight?fixed.maximumX():fixed.minimumX();
            float fixedY=clamp(fixed.pointer>=0?fixed.getY():Float.isNaN(pinnedY)?fixed.preferredY():pinnedY,fixed.minimumY(),fixed.maximumY());
            float x=moving.preferredX(),y=moving.preferredY();
            if(moving.pointer<0){
                float wantedX=requested==releasing?releaseX:x,wantedY=requested==releasing?releaseY:y;
                Candidate best=null;
                // 把两条合法边缘都与实际释放点比较。
                // 先试偏好的一侧，距离相同时保持用户选择的边。
                // Compare both legal edges against the actual release point. Try the
                // preferred edge first so equal distances keep the user's chosen side.
                for(int side=0;side<2;side++){
                    float candidateX=side==0?x:moving.right?moving.minimumX():moving.maximumX();
                    float candidateY=overlapX(moving,candidateX,fixed,fixedX)?nearestY(moving,y,fixed,fixedY):y;
                    if(!Float.isNaN(candidateY)){
                        Candidate candidate=new Candidate(candidateX,candidateY,fixedY,distance(candidateX,candidateY,wantedX,wantedY));
                        if(best==null||candidate.cost<best.cost)best=candidate;
                    }
                }
                if(best==null&&fixed.pointer<0){
                    // 窄而矮的主体可能需要两项都先偏移再叠放。
                    // 尽量减小两者位移平方和，同时保持偏好。
                    // Narrow, short bodies may need both entries to shift before they
                    // stack. Minimize their combined squared displacement, preserving preferences.
                    for(int side=0;side<2;side++){
                        float candidateX=side==0?x:moving.right?moving.minimumX():moving.maximumX();
                        float minAbove=moving.minimumY()+moving.getHeight(),maxAbove=fixed.maximumY();
                        if(minAbove<=maxAbove){
                            float fy=clamp((fixedY+wantedY+moving.getHeight())*.5f,minAbove,maxAbove),my=fy-moving.getHeight();
                            Candidate candidate=new Candidate(candidateX,my,fy,distance(candidateX,my,wantedX,wantedY)+(fy-fixedY)*(fy-fixedY));
                            if(best==null||candidate.cost<best.cost)best=candidate;
                        }
                        float minBelow=fixed.minimumY(),maxBelow=moving.maximumY()-fixed.getHeight();
                        if(minBelow<=maxBelow){
                            float fy=clamp((fixedY+wantedY-fixed.getHeight())*.5f,minBelow,maxBelow),my=fy+fixed.getHeight();
                            Candidate candidate=new Candidate(candidateX,my,fy,distance(candidateX,my,wantedX,wantedY)+(fy-fixedY)*(fy-fixedY));
                            if(best==null||candidate.cost<best.cost)best=candidate;
                        }
                    }
                }
                if(best!=null){x=best.x;y=best.y;fixedY=best.fixedY;}
            }
            releasing=null;
            if(fixed.pointer<0)fixed.placeAt(fixedX,fixedY,animated&&requested==fixed,requested==fixed);
            if(moving.pointer<0)moving.placeAt(x,y,animated&&requested==moving,requested==moving);
        }
        /**
         * 页签栏槽位不参与主体碰撞的让位处理。
         * Tab bar slots never yield to body collision resolution.
         */
        private void placeWithTabBar(DatabaseFloatingButton requested,boolean animated){
            DatabaseFloatingButton fixed=first.fixedDockPlaced()?first:second,moving=other(fixed);
            float fx=fixed.preferredX(),fy=fixed.preferredY();
            float x=moving.preferredX(),y=moving.preferredY();
            if(!moving.fixedDockPlaced()&&moving.pointer<0){
                if(moving==anchor&&!Float.isNaN(pinnedY)){
                    x=pinnedRight?moving.maximumX():moving.minimumX();
                    y=clamp(pinnedY,moving.minimumY(),moving.maximumY());
                }
                // 该分支可能在释放页签栏项的同时解析未被触碰的主体同伴。
                // 只有被拖动的主体项拥有释放坐标。
                // This branch may resolve the untouched body peer while the tab bar
                // entry is being released. Only the dragged body entry owns release coordinates.
                boolean releasedMoving=requested==moving&&requested==releasing;
                float wantedX=releasedMoving?releaseX:x,wantedY=releasedMoving?releaseY:y;
                Candidate best=null;
                for(int side=0;side<2;side++){
                    float cx=side==0?x:moving.right?moving.minimumX():moving.maximumX();
                    float cy=overlapX(moving,cx,fixed,fx)?nearestY(moving,y,fixed,fy):y;
                    if(!Float.isNaN(cy)){
                        Candidate candidate=new Candidate(cx,cy,fy,distance(cx,cy,wantedX,wantedY));
                        if(best==null||candidate.cost<best.cost)best=candidate;
                    }
                }
                if(best!=null){x=best.x;y=best.y;}
            }
            releasing=null;
            if(fixed.pointer<0)fixed.placeAt(fx,fy,animated&&(requested==fixed||fixed.dualSlots),requested==fixed);
            if(moving.pointer<0)moving.placeAt(x,y,animated&&(requested==moving||moving.dualSlots&&moving.fixedDockPlaced()),requested==moving);
        }
        private void placeGroup(DatabaseFloatingButton requested,boolean animated){
            if(bodyPinned&&pinnedGeometry!=geometry())clearPin();
            List<DatabaseFloatingButton> visible=new ArrayList<>();
            for(DatabaseFloatingButton entry:members)if(eligible(entry))visible.add(entry);
            DatabaseFloatingButton preview=replacementPreview();
            LayoutSearch search=new LayoutSearch(visible,preview);
            search.solve(0,0d);
            for(int i=0;i<visible.size();i++){
                DatabaseFloatingButton entry=visible.get(i);
                if(entry.pointer<0)entry.placeAt(search.found?search.bestX[i]:search.targetX[i],
                        search.found?search.bestY[i]:search.targetY[i],animated,entry==requested);
                // 在点击与无关的布局回调之间保留已解析的静止位置。
                // Keep the resolved rest positions through taps and unrelated layout callbacks.
                if(bodyPinned&&preview==null&&entry.pointer<0){int member=index(entry);bodyX[member]=entry.placedX;bodyY[member]=entry.placedY;}
            }
            releasing=null;
        }
        private long geometry(){
            if(!(first.getParent() instanceof View))return 0;
            View parent=(View)first.getParent();
            long value=parent.getWidth();value=value*31+parent.getHeight();
            value=value*31+parent.getPaddingLeft();value=value*31+parent.getPaddingTop();
            value=value*31+parent.getPaddingRight();value=value*31+parent.getPaddingBottom();
            for(DatabaseFloatingButton entry:members){value=value*31+entry.getWidth();value=value*31+entry.getHeight();value=value*31+entry.getVisibility();}
            return value;
        }
        /**
         * 最多三项: 比较合法的贴边与叠放组合，且不改变各项的偏好。
         * At most three entries: compare legal edge/stack arrangements without changing their preferences.
         */
        private final class LayoutSearch{
            final List<DatabaseFloatingButton> entries;
            final DatabaseFloatingButton preview;
            final float[] targetX,targetY,x,y,bestX,bestY,weight;
            final List<Float> heights=new ArrayList<>();
            boolean found;double bestCost=Double.POSITIVE_INFINITY;
            LayoutSearch(List<DatabaseFloatingButton> entries,DatabaseFloatingButton preview){
                this.entries=entries;this.preview=preview;int count=entries.size();
                targetX=new float[count];targetY=new float[count];x=new float[count];y=new float[count];bestX=new float[count];bestY=new float[count];weight=new float[count];
                for(int i=0;i<count;i++){
                    DatabaseFloatingButton entry=entries.get(i);int member=index(entry);
                    boolean pinned=bodyPinned&&entry!=releasing&&entry!=displaced&&entry!=preview&&!entry.fixedDockPlaced()&&finite(bodyX[member])&&finite(bodyY[member]);
                    targetX[i]=entry==preview?(entry.tabBarRight?entry.maximumX():entry.minimumX()):entry.pointer>=0?entry.getX():pinned?bodyX[member]:entry.preferredX();
                    targetY[i]=entry==preview?entry.belowTabY():entry.pointer>=0?entry.getY():pinned?clamp(bodyY[member],entry.minimumY(),entry.maximumY()):entry.preferredY();
                    weight[i]=pinned?1000f:1f;
                    heights.add((float)entry.getHeight());
                }
            }
            void solve(int at,double cost){
                if(cost>=bestCost)return;
                if(at==entries.size()){
                    found=true;bestCost=cost;System.arraycopy(x,0,bestX,0,x.length);System.arraycopy(y,0,bestY,0,y.length);return;
                }
                DatabaseFloatingButton entry=entries.get(at);
                if(entry.pointer>=0||entry.fixedDockPlaced()||entry==preview){
                    x[at]=targetX[at];y[at]=targetY[at];
                    if(available(at))solve(at+1,cost);
                    return;
                }
                List<Float> candidates=new ArrayList<>();
                addY(candidates,targetY[at],entry);addY(candidates,entry.minimumY(),entry);addY(candidates,entry.maximumY(),entry);
                addOffsets(candidates,entry.minimumY(),0,entry);addOffsets(candidates,entry.maximumY(),0,entry);
                for(float base:targetY)addOffsets(candidates,base,0,entry);
                for(int side=0;side<2;side++){
                    x[at]=side==0?(targetX[at]-entry.minimumX()>=(entry.maximumX()-entry.minimumX())*.5f?entry.maximumX():entry.minimumX())
                            :(targetX[at]-entry.minimumX()>=(entry.maximumX()-entry.minimumX())*.5f?entry.minimumX():entry.maximumX());
                    for(float candidate:candidates){
                        y[at]=candidate;
                        if(available(at))solve(at+1,cost+weight[at]*distance(x[at],y[at],targetX[at],targetY[at]));
                    }
                }
            }
            void addOffsets(List<Float> candidates,float value,int at,DatabaseFloatingButton entry){
                if(at==heights.size()){addY(candidates,value,entry);return;}
                addOffsets(candidates,value,at+1,entry);addOffsets(candidates,value-heights.get(at),at+1,entry);addOffsets(candidates,value+heights.get(at),at+1,entry);
            }
            void addY(List<Float> candidates,float value,DatabaseFloatingButton entry){
                value=clamp(value,entry.minimumY(),entry.maximumY());if(!candidates.contains(value))candidates.add(value);
            }
            boolean fixedSlot(DatabaseFloatingButton entry){
                return entry==preview||entry.fixedDockPlaced()
                        ||entry.pointer>=0&&entry.dragging&&(entry.isTabBarReserved()||entry.activeToolbar);
            }
            boolean available(int at){
                DatabaseFloatingButton entry=entries.get(at);
                for(int i=0;i<at;i++){
                    DatabaseFloatingButton other=entries.get(i);
                    if(fixedSlot(entry)&&fixedSlot(other))continue;
                    if(overlapX(entry,x[at],other,x[i])&&y[at]<y[i]+other.getHeight()&&y[at]+entry.getHeight()>y[i])return false;
                }
                return true;
            }
        }
        private static final class Candidate{
            final float x,y,fixedY,cost;
            Candidate(float x,float y,float fixedY,float cost){this.x=x;this.y=y;this.fixedY=fixedY;this.cost=cost;}
        }
        private static float distance(float x,float y,float targetX,float targetY){float dx=x-targetX,dy=y-targetY;return dx*dx+dy*dy;}
        private static boolean overlapX(DatabaseFloatingButton a,float ax,DatabaseFloatingButton b,float bx){
            return ax<bx+b.getWidth()&&ax+a.getWidth()>bx;
        }
        private static float nearestY(DatabaseFloatingButton moving,float wanted,DatabaseFloatingButton fixed,float fixedY){
            if(wanted>=fixedY+fixed.getHeight()||wanted+moving.getHeight()<=fixedY)return wanted;
            float above=fixedY-moving.getHeight(),below=fixedY+fixed.getHeight();
            boolean canAbove=above>=moving.minimumY(),canBelow=below<=moving.maximumY();
            if(canAbove&&canBelow)return wanted-above<=below-wanted?above:below;
            if(canAbove)return above;if(canBelow)return below;return Float.NaN;
        }
    }

    /**
     * 显示位置决定主体附着，以及页签槽位的渐隐与圆形遮罩。
     * The displayed position drives body attachment and the tab slot fade/circular mask.
     */
    private void updateAttachment() {
        if (surface == null || rippleMask == null) return;
        float left = 0f, attachedRight = 0f, imageShift = 0f, tabProgress = 0f, tabRadius = 0f;
        float toolbarProgress = 0f;
        if (hasBounds()) {
            // 跨越顶部边界时渐隐，而不是突然丢掉主体轮廓。
            // Fade across the top boundary instead of abruptly losing the body outline.
            float bodyBlend = belowTabPlaced() || pair != null && pair.replacedDuringPreview(this)
                    ? 1f : edgeBlend(minimumY() - getY());
            left = edgeBlend(getX() - minimumX()) * bodyBlend;
            attachedRight = edgeBlend(maximumX() - getX()) * bodyBlend;
            if (left > 0f && attachedRight > 0f) {
                if (left > attachedRight || left == attachedRight && !right) attachedRight = 0f;
                else left = 0f;
            }
            imageShift = attachedRight - left;
            if (dockingEnabled) {
                float slotX = tabSlotX();
                float dx = getX() - clamp(slotX, minimumX(), maximumX());
                float dy = getY() - clamp(dockY, dragMinimumY(), maximumY());
                float slotCenterY = clamp(dockY, dragMinimumY(), maximumY()) + getHeight() * .5f;
                tabRadius = Math.min(dp(12), Math.min(Math.min(getWidth(), getHeight()) * .5f,
                        Math.max(0f, captureBottom - slotCenterY)));
                // 空的页签栏仍会接收释放，但还没有可见的槽位。
                // An empty tab bar still captures releases, but has no visible slot yet.
                float slotBlend = tabRadius > 0f
                        ? edgeBlend((float) Math.sqrt(dx * dx + dy * dy)) : 0f;
                // 在页签行内重排已有的同伴时，横向移动全程都要保持它的页签外观；
                // 进出该行仍会渐隐。
                // Reordering an existing peer inside the tab row must keep its tab surface
                // throughout the horizontal motion; entering/leaving the row still fades.
                if (tabRadius > 0f && tabPeerReflow && tabBarPlaced() && pointer < 0 && isTabBarReserved()
                        && Math.abs(dy) < .5f) slotBlend = 1f;
                tabProgress = slotBlend;
                // 固定槽位可以与侧壁保持内缩。它的外侧圆角仍随形变，
                // 而图标始终居中在原来的页签栏入口位置。
                // A fixed slot may be inset from the wall. Its outer corners still flow,
                // while the icon remains centered at the original tab bar entry position.
                if (slotX - minimumX() < (maximumX() - minimumX()) * .5f)
                    left = Math.max(left, slotBlend);
                else attachedRight = Math.max(attachedRight, slotBlend);
                if (left > 0f && attachedRight > 0f) {
                    if (left > attachedRight || left == attachedRight && !right) attachedRight = 0f;
                    else left = 0f;
                }
            }
            if (toolbarEnabled) {
                float dx = getX() - clamp(toolbarX, minimumX(), maximumX());
                float dy = getY() - clamp(toolbarY, dragMinimumY(), maximumY());
                toolbarProgress = edgeBlend((float) Math.sqrt(dx * dx + dy * dy));
                if (toolbarProgress > tabProgress) {
                    tabProgress = toolbarProgress;
                    tabRadius = Math.min(dp(20), Math.min(getWidth(), getHeight()) * .5f);
                }
            }
        }
        // 工具栏项从 20dp 长到 24dp，同时不改变它的拖动边界。
        // The toolbar entry grows from 20dp to 24dp without changing its drag bounds.
        int padding = Math.round(dp(10) - dp(2) * toolbarProgress), shift = Math.round(dp(4) * imageShift);
        shift = Math.max(-padding, Math.min(padding, shift));
        if (getPaddingLeft() != padding + shift || getPaddingRight() != padding - shift
                || getPaddingTop() != padding || getPaddingBottom() != padding)
            setPadding(padding + shift, padding, padding - shift, padding);
        int iconColor = blendColor(floatingIconColor, toolbarIconColor, toolbarProgress);
        if (displayedIconColor != iconColor) {
            displayedIconColor = iconColor;
            setImageTintList(ColorStateList.valueOf(iconColor));
        }
        surface.setAttachment(left, attachedRight, imageShift);
        rippleMask.setAttachment(left, attachedRight, imageShift);
        surface.setTabProgress(tabProgress, tabRadius);
        rippleMask.setTabProgress(tabProgress, tabRadius);
    }

    private float edgeBlend(float distance) {
        float proximity = clamp(1f - distance / dp(12), 0f, 1f);
        return proximity * proximity * (3f - 2f * proximity);
    }

    private static int blendColor(int from, int to, float progress) {
        if (progress <= 0f) return from;
        if (progress >= 1f) return to;
        return Color.argb(
                Math.round(Color.alpha(from) + (Color.alpha(to) - Color.alpha(from)) * progress),
                Math.round(Color.red(from) + (Color.red(to) - Color.red(from)) * progress),
                Math.round(Color.green(from) + (Color.green(to) - Color.green(from)) * progress),
                Math.round(Color.blue(from) + (Color.blue(to) - Color.blue(from)) * progress));
    }

    @Override public boolean performClick() {
        super.performClick();
        return true;
    }

    private boolean hasBounds() {
        return getParent() instanceof View && getWidth() > 0 && getHeight() > 0
                && ((View) getParent()).getWidth() > 0 && ((View) getParent()).getHeight() > 0;
    }

    private float minimumX() { return getParent() instanceof View ? ((View) getParent()).getPaddingLeft() : 0; }
    private float parentTop() { return getParent() instanceof View ? ((View) getParent()).getPaddingTop() : 0; }
    private float minimumY() { return Math.max(parentTop(), bodyTop); }
    private float dragMinimumY() {
        float top = dockingEnabled ? Math.max(parentTop(),captureTop) : minimumY();
        return toolbarEnabled ? Math.min(top, Math.max(parentTop(),toolbarTop)) : top;
    }
    private float maximumX() {
        return getParent() instanceof View ? Math.max(minimumX(), ((View) getParent()).getWidth()
                - ((View) getParent()).getPaddingRight() - getWidth()) : 0;
    }
    private float maximumY() {
        return getParent() instanceof View ? Math.max(minimumY(), ((View) getParent()).getHeight()
                - ((View) getParent()).getPaddingBottom() - getHeight()) : 0;
    }
    private static boolean finite(float value) { return !Float.isNaN(value) && !Float.isInfinite(value); }
    private static float rawX(MotionEvent event, int index) { return event.getX(index) + event.getRawX() - event.getX(); }
    private static float rawY(MotionEvent event, int index) { return event.getY(index) + event.getRawY() - event.getY(); }
    private static float clamp(float value, float min, float max) { return Math.max(min, Math.min(max, value)); }
    private float dp(int value) { return value * getResources().getDisplayMetrics().density; }
}
