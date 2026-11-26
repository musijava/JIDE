package com.jide.app.ui;

import android.content.Context;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.HorizontalScrollView;

public final class DatabaseGridScrollView extends HorizontalScrollView {
    private static final int UNDECIDED=0, HORIZONTAL=1, VERTICAL=2;
    private final int touchSlop;
    private float downX,downY;
    private int axis,activePointer=-1;
    private Runnable gestureStarted;
    private Runnable horizontalScrollChanged;
    private HorizontalLink horizontalLink;
    private boolean layingOut;
    private long unlinkedScrollRevision;

    public DatabaseGridScrollView(Context context,AttributeSet attrs) {
        super(context,attrs);
        touchSlop=ViewConfiguration.get(context).getScaledTouchSlop();
        setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        setFocusable(false);
        setFocusableInTouchMode(false);
        // 两段必须具有相同的边界。表头的 overfling 无法由主体的钳制 scrollTo 镜像，否则两段就会分离。
        // Both bands must have the same bounds. A header overfling cannot be
        // mirrored by the body's clamped scrollTo and otherwise separates them.
        setOverScrollMode(View.OVER_SCROLL_NEVER);
    }

    public void setOnGestureStarted(Runnable callback){gestureStarted=callback;}
    public void setOnHorizontalScrollChanged(Runnable callback){horizontalScrollChanged=callback;}
    public long getHorizontalScrollRevision(){return horizontalLink==null?unlinkedScrollRevision:horizontalLink.revision;}

    /**
     * 与对端共享同一个水平位置和同一个原生动画所有者。
     * Share one horizontal position and one native animation owner with a peer.
     */
    public void linkHorizontalScroll(DatabaseGridScrollView peer) {
        if(peer==null||peer==this)throw new IllegalArgumentException("A different scroll peer is required");
        if(horizontalLink!=null||peer.horizontalLink!=null) {
            if(horizontalLink!=null&&horizontalLink==peer.horizontalLink)return;
            throw new IllegalStateException("Horizontal scroll container already linked");
        }
        horizontalLink=peer.horizontalLink=new HorizontalLink(this,peer);
        horizontalLink.scheduleLayout();
    }

    /**
     * 更改列之后恢复水平位置，同时不在任一段留下旧的 fling。
     * Restore after changing columns without leaving an old fling in either band.
     */
    public void restoreHorizontalScroll(int x) {
        if(horizontalLink==null) {
            stopHorizontalAnimation();
            scrollTo(x,0);
        } else horizontalLink.restore(this,x);
    }

    private void stopHorizontalAnimation() {
        // HorizontalScrollView 不暴露它的 OverScroller。零速度的 fling 会在当前位置替换旧动画；
        // 一次 compute 就能结束它，既不合成触摸事件，也不改变行的点击状态。
        // HorizontalScrollView does not expose its OverScroller. A zero-velocity
        // fling replaces the old animation at its current position; one compute
        // finishes it without synthesizing a touch or changing row click state.
        if(getChildCount()!=0) {
            super.fling(0);
            super.computeScroll();
        }
    }

    private int horizontalRange() {
        if(getChildCount()==0)return 0;
        int viewport=Math.max(0,getWidth()-getPaddingLeft()-getPaddingRight());
        return Math.max(0,getChildAt(0).getWidth()-viewport);
    }

    @Override public void computeScroll() {
        // View 在记录每个子视图的 display list 时调用它。
        // 在这里推进主体，对已经在本帧绘制过的表头来说已经太晚。
        // View calls this while recording each child's display list. Advancing
        // the body here is too late for a header already drawn in this frame.
        if(horizontalLink==null)super.computeScroll();
    }

    private void computeLinkedScroll(){super.computeScroll();}

    @Override protected void onAttachedToWindow(){
        super.onAttachedToWindow();
        if(horizontalLink!=null)horizontalLink.observe();
    }

    @Override protected void onDetachedFromWindow(){
        if(horizontalLink!=null)horizontalLink.pause();
        super.onDetachedFromWindow();
    }

    @Override protected void onLayout(boolean changed,int left,int top,int right,int bottom) {
        layingOut=true;
        try {super.onLayout(changed,left,top,right,bottom);}
        finally {layingOut=false;}
        if(horizontalLink!=null)horizontalLink.scheduleLayout();
    }

    @Override protected void onScrollChanged(int x,int y,int oldX,int oldY) {
        super.onScrollChanged(x,y,oldX,oldY);
        if(horizontalLink!=null&&!layingOut)horizontalLink.changed(this);
        else if(horizontalLink==null&&!layingOut&&x!=oldX)unlinkedScrollRevision++;
        // ViewTreeObserver 由整个已附加的视图树共享。
        // 同步之前，本地回调会确定真正移动的是哪个 scroller。
        // ViewTreeObserver is shared by the whole attached view tree. A local
        // callback identifies which scroller actually moved before synchronizing.
        if(x!=oldX&&horizontalScrollChanged!=null)horizontalScrollChanged.run();
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        int action=event.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN) {
            axis=UNDECIDED;activePointer=event.getPointerId(0);
            downX=event.getX();downY=event.getY();
            super.requestDisallowInterceptTouchEvent(false);
            if(horizontalLink!=null)horizontalLink.begin(this);
            if(gestureStarted!=null)gestureStarted.run();
        } else if(action==MotionEvent.ACTION_POINTER_UP&&event.getPointerId(event.getActionIndex())==activePointer) {
            int index=event.getActionIndex()==0?1:0;
            if(index<event.getPointerCount()) {
                activePointer=event.getPointerId(index);downX=event.getX(index);downY=event.getY(index);
            } else activePointer=-1;
        }
        boolean handled=super.dispatchTouchEvent(event);
        if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL) {
            axis=UNDECIDED;activePointer=-1;
            super.requestDisallowInterceptTouchEvent(false);
        }
        return handled;
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        int action=event.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN) {
            if(super.onInterceptTouchEvent(event)) {
                // 原生容器会在其旧的水平 fling 仍在运行时抢走 DOWN。
                // 先停止它并重置原生跟踪，再把 DOWN 交给行，
                // 这样新手势仍能变成垂直拖动或单元格点击。
                // The native container grabs DOWN while its old horizontal fling is
                // running. Stop it and reset native tracking, then give rows DOWN so
                // the new gesture can still become a vertical drag or a cell tap.
                super.onTouchEvent(event);
                super.onInterceptTouchEvent(event);
            }
            return false;
        }
        if(action==MotionEvent.ACTION_MOVE) {
            int pointer=event.findPointerIndex(activePointer);
            if(pointer<0)return false;
            if(axis==UNDECIDED) {
                float dx=Math.abs(event.getX(pointer)-downX),dy=Math.abs(event.getY(pointer)-downY);
                if(Math.max(dx,dy)<=touchSlop)return false;
                axis=dx>dy?HORIZONTAL:VERTICAL;
            }
            if(axis==VERTICAL)return false;
        }
        return super.onInterceptTouchEvent(event);
    }

    @Override public void requestDisallowInterceptTouchEvent(boolean disallow) {
        // 可点击的行可以在 DOWN 时请求这样做。
        // 在轴向确定之前继续接收 MOVE，这样水平拖动就能取消单元格并到达本 scroller。
        // A clickable row can request this on DOWN. Keep receiving MOVE until its axis
        // is known, so a horizontal drag can cancel the cell and reach this scroller.
        if(disallow&&axis!=VERTICAL) {
            if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent(true);
            return;
        }
        super.requestDisallowInterceptTouchEvent(disallow);
    }

    @Override protected void measureChild(View child,int parentWidthSpec,int parentHeightSpec) {
        measureTableChild(child,parentWidthSpec,0,parentHeightSpec,0);
    }

    @Override protected void measureChildWithMargins(View child,int parentWidthSpec,int widthUsed,
            int parentHeightSpec,int heightUsed) {
        measureTableChild(child,parentWidthSpec,widthUsed,parentHeightSpec,heightUsed);
    }

    private void measureTableChild(View child,int parentWidthSpec,int widthUsed,int parentHeightSpec,int heightUsed) {
        ViewGroup.LayoutParams size=child.getLayoutParams();
        int vertical=getPaddingTop()+getPaddingBottom()+heightUsed;
        int horizontal=getPaddingLeft()+getPaddingRight()+widthUsed;
        if(size instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams margins=(ViewGroup.MarginLayoutParams)size;
            vertical+=margins.topMargin+margins.bottomMargin;
            horizontal+=margins.leftMargin+margins.rightMargin;
        }
        // adapter 已经提供了列宽之和。否则平台 HSV 的 UNSPECIFIED 子宽度会让 ListView 测量并回收第 0 行。
        // The adapter already supplies the sum of column widths. The platform HSV's
        // UNSPECIFIED child width otherwise makes ListView measure/recycle row zero.
        int width=size.width>0?View.MeasureSpec.makeMeasureSpec(size.width,View.MeasureSpec.EXACTLY)
                :View.MeasureSpec.makeMeasureSpec(Math.max(0,View.MeasureSpec.getSize(parentWidthSpec)-horizontal),View.MeasureSpec.UNSPECIFIED);
        int height=ViewGroup.getChildMeasureSpec(parentHeightSpec,vertical,size.height);
        child.measure(width,height);
    }

    /**
     * 本地回调是同步的；这道保护同样覆盖校正回调。
     * Local callbacks are synchronous; the guard covers correction callbacks too.
     */
    private static final class HorizontalLink implements ViewTreeObserver.OnPreDrawListener {
        final DatabaseGridScrollView first,second;
        DatabaseGridScrollView owner;
        int position;
        long revision;
        boolean synchronizing,layoutPending;
        ViewTreeObserver observer;

        HorizontalLink(DatabaseGridScrollView first,DatabaseGridScrollView second) {
            this.first=first;this.second=second;owner=first;position=first.getScrollX();
        }

        private DatabaseGridScrollView peer(DatabaseGridScrollView view){return view==first?second:first;}
        private int clamp(int x){return Math.max(0,Math.min(x,Math.min(first.horizontalRange(),second.horizontalRange())));}

        void begin(DatabaseGridScrollView view) {
            synchronizing=true;
            try {first.stopHorizontalAnimation();second.stopHorizontalAnimation();}
            finally {synchronizing=false;}
            owner=view;
            align(position);
        }

        void changed(DatabaseGridScrollView view) {
            if(synchronizing)return;
            if(view==owner) {
                int requested=view.getScrollX();
                int accepted=clamp(requested);
                if(requested!=accepted) {
                    synchronizing=true;
                    try {view.stopHorizontalAnimation();}
                    finally {synchronizing=false;}
                }
                align(accepted);
            } else {
                // 跟随方中的焦点/布局回调或旧动画不能成为水平移动的新来源。
                // A focus/layout callback or an old animation in the follower
                // cannot become a new source of horizontal movement.
                synchronizing=true;
                try {view.scrollTo(position,0);}
                finally {synchronizing=false;}
            }
        }

        private void align(int requested) {
            int accepted=clamp(requested);
            if(position!=accepted)revision++;
            position=accepted;
            synchronizing=true;
            try {owner.scrollTo(position,0);peer(owner).scrollTo(position,0);}
            finally {synchronizing=false;}
        }

        void restore(DatabaseGridScrollView view,int x) {
            begin(view);
            align(x);
        }

        void scheduleLayout() {
            layoutPending=true;
            observe();
        }

        void observe(){
            // 先等两段共享同一个已附加的视图树。
            // 在浮动的 observer 上注册，可能会在 Android 合并它时重复回调。
            // Wait for both bands to share an attached tree. Registering on a
            // floating observer can duplicate the callback when Android merges it.
            if(!first.isAttachedToWindow()||!second.isAttachedToWindow())return;
            ViewTreeObserver current=first.getViewTreeObserver();
            if(observer==current&&observer.isAlive())return;
            if(observer!=null&&observer.isAlive())observer.removeOnPreDrawListener(this);
            observer=current;
            observer.addOnPreDrawListener(this);
        }

        void pause(){
            if(observer!=null&&observer.isAlive())observer.removeOnPreDrawListener(this);
            observer=null;
            synchronizing=true;
            try {first.stopHorizontalAnimation();second.stopHorizontalAnimation();}
            finally {synchronizing=false;}
            layoutPending=true;
        }

        @Override public boolean onPreDraw(){
            if(observer==null)return true;
            // 布局与动画都已稳定，但两段都还没有绘制。
            // Layout and animations have settled, but neither band has drawn.
            // 两段共用这一个原生步骤，与子视图的绘制顺序无关。
            // Both use this one native step, independent of child drawing order.
            if(layoutPending){layoutPending=false;align(position);}
            owner.computeLinkedScroll();
            return true;
        }
    }
}
