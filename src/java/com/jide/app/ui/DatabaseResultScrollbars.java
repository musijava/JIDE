package com.jide.app.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.widget.AbsListView;
import android.widget.ListView;

public final class DatabaseResultScrollbars extends View {
    private static final int NONE=0,VERTICAL=1,HORIZONTAL=2;
    private static final long HOLD_MS=600,FADE_MS=240;
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Rect horizontalViewport=new Rect(),verticalViewport=new Rect(),dragHorizontal=new Rect(),dragVertical=new Rect();
    private final int[] location=new int[2];
    private DatabaseResultScrollView horizontal;
    private ListView rows;
    private ConsoleScrollbarGeometry horizontalGeometry,verticalGeometry;
    private DatabaseResultRowsGeometry rowGeometry;
    private int axis,pointer=-1,listState=AbsListView.OnScrollListener.SCROLL_STATE_IDLE;
    private int lastX,lastY,normalColor=0xFF7A8087,activeColor=0xFF3574F0;
    private float grab,visibility;
    private long lastActivity;
    private boolean initialized,closed,ownsGesture,horizontalTouch,suppressChanges,alwaysVisible,edgeAligned;

    public DatabaseResultScrollbars(Context context,AttributeSet attributes){
        super(context,attributes);setFocusable(false);setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    /**
     * 水平方向需要 12dp 右内边距；行列表需要 12dp 下内边距，两者都设 clipToPadding=false。
     * Horizontal needs 12dp right padding; rows need 12dp bottom padding, both clipToPadding=false.
     */
    public void bind(DatabaseResultScrollView horizontal,ListView rows){
        unbind();this.horizontal=horizontal;this.rows=rows;closed=false;
        if(horizontal!=null){horizontal.setScrollListener(horizontalListener);horizontal.addOnLayoutChangeListener(layoutChanged);horizontal.setHorizontalScrollBarEnabled(false);}
        if(rows!=null){rows.setOnScrollListener(rowListener);rows.addOnLayoutChangeListener(layoutChanged);rows.setVerticalScrollBarEnabled(false);}
        contentChanged();
    }
    public void setTheme(boolean dark){normalColor=dark?0xFFA4A8B0:0xFF7A8087;activeColor=dark?0xFF548AF7:0xFF3574F0;invalidate();}
    /**
     * 结构网格保留溢出方向的滚动条；SQL 结果只保留移动时可见的滚动条。
     * Structure grids keep their overflowing axes visible; SQL results retain movement-only bars.
     */
    public void setAlwaysVisible(boolean value){alwaysVisible=value;removeCallbacks(fade);if(!value)hide();else invalidate();}
    /**
     * 结构对话框把完整的圆角滑块紧贴其网格边缘放置。
     * Structure dialogs place the complete rounded thumb flush against their grid edge.
     */
    public void setEdgeAligned(boolean value){edgeAligned=value;invalidate();}
    public void contentChanged(){
        cancelDrag();ownsGesture=false;hide();initialized=false;horizontalTouch=false;listState=AbsListView.OnScrollListener.SCROLL_STATE_IDLE;
        removeCallbacks(remeasure);if(!closed)post(remeasure);
    }
    public void close(){closed=true;unbind();removeCallbacks(remeasure);hide();}
    public boolean isDragging(){return axis!=NONE;}

    private void unbind(){
        cancelDrag();ownsGesture=false;
        if(horizontal!=null){horizontal.setScrollListener(null);horizontal.removeOnLayoutChangeListener(layoutChanged);}
        if(rows!=null){rows.setOnScrollListener(null);rows.removeOnLayoutChangeListener(layoutChanged);}
        horizontal=null;rows=null;initialized=false;
    }
    private float dp(float value){return value*getResources().getDisplayMetrics().density;}
    private void hide(){visibility=0;removeCallbacks(fade);invalidate();}
    private boolean active(){return isDragging()||horizontalTouch||listState!=AbsListView.OnScrollListener.SCROLL_STATE_IDLE;}
    private void showMovement(){visibility=1;lastActivity=SystemClock.uptimeMillis();removeCallbacks(fade);invalidate();scheduleFade();}
    private void scheduleFade(){removeCallbacks(fade);if(!alwaysVisible&&!closed&&visibility>0&&!active())postDelayed(fade,HOLD_MS);}
    private final Runnable fade=new Runnable(){public void run(){
        if(closed||alwaysVisible||active())return;
        long elapsed=Math.max(0,SystemClock.uptimeMillis()-lastActivity-HOLD_MS);
        visibility=Math.max(0,1-elapsed/(float)FADE_MS);invalidate();
        if(visibility>0)postDelayed(this,16);
    }};
    private final Runnable remeasure=()->{if(!closed&&updateGeometry()){lastX=horizontalGeometry.scroll;lastY=verticalGeometry.scroll;initialized=true;invalidate();}};

    private boolean updateGeometry(){
        if(closed||horizontal==null||rows==null||!isShown()||!horizontal.isShown()||!rows.isShown())return false;
        getLocationOnScreen(location);int originX=location[0],originY=location[1];
        // getGlobalVisibleRect 使用根坐标，而屏幕坐标还包含对话框窗口的偏移。
        // 三个视图因此统一放在同一个坐标空间里比较。
        // getGlobalVisibleRect uses root coordinates, whereas screen locations also
        // include the dialog window's offset. Keep all three views in one space.
        horizontal.getLocationOnScreen(location);
        horizontalViewport.set(location[0]-originX,location[1]-originY,
                location[0]-originX+horizontal.getWidth(),location[1]-originY+horizontal.getHeight());
        if(!horizontalViewport.intersect(0,0,getWidth(),getHeight()))return false;
        rows.getLocationOnScreen(location);
        // 行在滚动内容内部横向移动。只有其垂直边界界定这条轨道，
        // 两个轴都锚定在视口上。
        // Rows move horizontally inside the scroll content. Only their vertical
        // bounds delimit this track; both axes stay anchored to the viewport.
        verticalViewport.set(horizontalViewport.left,location[1]-originY,
                horizontalViewport.right,location[1]-originY+rows.getHeight());
        if(!verticalViewport.intersect(horizontalViewport))return false;
        int viewport=Math.max(0,horizontal.getWidth()-horizontal.getPaddingLeft()-horizontal.getPaddingRight());
        int content=horizontal.getChildCount()==0?0:horizontal.getChildAt(0).getWidth();
        View first=rows.getChildCount()==0?null:rows.getChildAt(0);
        int rowHeight=first==null?Math.max(1,Math.round(dp(28))):Math.max(1,first.getHeight());
        rowGeometry=new DatabaseResultRowsGeometry(rows.getCount(),rowHeight,rows.getDividerHeight(),rows.getHeight(),
                rows.getPaddingTop(),rows.getPaddingBottom(),rows.getFirstVisiblePosition(),first==null?rows.getPaddingTop():first.getTop());
        float density=getResources().getDisplayMetrics().density,inset=dp(2),lane=Math.round(dp(12));
        horizontalGeometry=new ConsoleScrollbarGeometry(viewport,content,horizontal.getScrollX(),horizontalViewport.left+inset,horizontalViewport.right-lane-inset,density);
        verticalGeometry=new ConsoleScrollbarGeometry(rowGeometry.viewport,rowGeometry.content,rowGeometry.offset,verticalViewport.top+inset,verticalViewport.bottom-lane-inset,density);
        return true;
    }
    private void scrolled(){
        if(suppressChanges||!updateGeometry())return;
        int x=horizontalGeometry.scroll,y=verticalGeometry.scroll;
        if(initialized&&(x!=lastX||y!=lastY))showMovement();
        lastX=x;lastY=y;initialized=true;invalidate();
        if(!horizontalGeometry.visible()&&!verticalGeometry.visible())hide();
    }
    private final DatabaseResultScrollView.Listener horizontalListener=new DatabaseResultScrollView.Listener(){
        public void onHorizontalScroll(){scrolled();}
        public void onHorizontalTouch(boolean active){horizontalTouch=active;if(active)removeCallbacks(fade);else{lastActivity=SystemClock.uptimeMillis();scheduleFade();}}
    };
    private final AbsListView.OnScrollListener rowListener=new AbsListView.OnScrollListener(){
        public void onScrollStateChanged(AbsListView view,int state){listState=state;if(state!=SCROLL_STATE_IDLE)removeCallbacks(fade);else{lastActivity=SystemClock.uptimeMillis();scheduleFade();}}
        public void onScroll(AbsListView view,int first,int visible,int total){scrolled();}
    };
    private final View.OnLayoutChangeListener layoutChanged=(view,l,t,r,b,ol,ot,or,ob)->{
        if(isDragging()&&(!updateGeometry()||!horizontalViewport.equals(dragHorizontal)||!verticalViewport.equals(dragVertical)))cancelDrag();
        if(!initialized&&!closed)post(remeasure);invalidate();
    };

    @Override protected void onDraw(Canvas canvas){
        super.onDraw(canvas);if((!alwaysVisible&&visibility<=0)||!updateGeometry())return;
        float lane=Math.round(dp(12)),thickness=dp(6),radius=thickness/2;
        if(verticalGeometry.visible()&&horizontalViewport.width()>=lane){
            float left=edgeAligned?horizontalViewport.right-thickness:horizontalViewport.right-lane+(lane-thickness)/2;
            color(axis==VERTICAL?activeColor:normalColor);canvas.drawRoundRect(left,verticalGeometry.thumbStart,left+thickness,verticalGeometry.thumbEnd,radius,radius,paint);
        }
        if(horizontalGeometry.visible()&&horizontalViewport.height()>=lane){
            float top=edgeAligned?horizontalViewport.bottom-thickness:horizontalViewport.bottom-lane+(lane-thickness)/2;
            color(axis==HORIZONTAL?activeColor:normalColor);canvas.drawRoundRect(horizontalGeometry.thumbStart,top,horizontalGeometry.thumbEnd,top+thickness,radius,radius,paint);
        }
    }
    private void color(int value){paint.setColor(value);paint.setAlpha(Math.round((alwaysVisible?1:visibility)*((value>>>24)&255)));}

    @Override public boolean onTouchEvent(MotionEvent event){
        int action=event.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN){
            cancelDrag();ownsGesture=false;
            if((!alwaysVisible&&visibility<=0)||!updateGeometry())return false;
            float x=event.getX(),y=event.getY(),lane=Math.round(dp(12));
            if(horizontalViewport.width()>=lane&&x>=horizontalViewport.right-lane&&x<horizontalViewport.right&&verticalGeometry.hitsThumb(y,dp(4)))axis=VERTICAL;
            else if(horizontalViewport.height()>=lane&&y>=horizontalViewport.bottom-lane&&y<horizontalViewport.bottom&&horizontalGeometry.hitsThumb(x,dp(4)))axis=HORIZONTAL;
            else return false;
            ownsGesture=true;pointer=event.getPointerId(0);grab=axis==VERTICAL?y-verticalGeometry.thumbStart:x-horizontalGeometry.thumbStart;
            dragHorizontal.set(horizontalViewport);dragVertical.set(verticalViewport);
            suppressChanges=true;stopFling(horizontal,event);stopFling(rows,event);suppressChanges=false;
            horizontalTouch=false;listState=AbsListView.OnScrollListener.SCROLL_STATE_IDLE;
            if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent(true);
            showMovement();return true;
        }
        if(!ownsGesture)return false;
        if(action==MotionEvent.ACTION_POINTER_DOWN||action==MotionEvent.ACTION_POINTER_UP){cancelDrag();return true;}
        if((action==MotionEvent.ACTION_MOVE||action==MotionEvent.ACTION_UP)&&isDragging()){
            int index=event.findPointerIndex(pointer);
            if(index<0||!updateGeometry()||!horizontalViewport.equals(dragHorizontal)||!verticalViewport.equals(dragVertical))cancelDrag();
            else if(axis==HORIZONTAL&&horizontalGeometry.visible())horizontal.scrollTo(horizontalGeometry.scrollForDrag(event.getX(index),grab),horizontal.getScrollY());
            else if(axis==VERTICAL&&verticalGeometry.visible()){
                int target=verticalGeometry.scrollForDrag(event.getY(index),grab);
                rows.setSelectionFromTop(rowGeometry.rowForOffset(target),rowGeometry.topForOffset(target));
            }else cancelDrag();
            invalidate();
        }
        if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL){cancelDrag();ownsGesture=false;if(action==MotionEvent.ACTION_UP)performClick();}
        return true;
    }
    private void cancelDrag(){axis=NONE;pointer=-1;if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent(false);lastActivity=SystemClock.uptimeMillis();scheduleFade();invalidate();}
    private void stopFling(View view,MotionEvent source){
        MotionEvent event=MotionEvent.obtain(source);view.onTouchEvent(event);event.recycle();
        event=MotionEvent.obtain(source);event.setAction(MotionEvent.ACTION_CANCEL);view.onTouchEvent(event);event.recycle();
    }
    @Override public boolean performClick(){super.performClick();return true;}
    @Override protected void onAttachedToWindow(){super.onAttachedToWindow();if(!closed)contentChanged();}
    @Override protected void onDetachedFromWindow(){cancelDrag();ownsGesture=false;horizontalTouch=false;listState=0;removeCallbacks(remeasure);hide();super.onDetachedFromWindow();}
    @Override protected void onVisibilityChanged(View changed,int value){super.onVisibilityChanged(changed,value);if(value!=View.VISIBLE&&paint!=null){cancelDrag();ownsGesture=false;horizontalTouch=false;listState=0;hide();}}
    @Override public void onWindowFocusChanged(boolean focused){super.onWindowFocusChanged(focused);if(!focused){cancelDrag();ownsGesture=false;horizontalTouch=false;listState=0;hide();}}
}
