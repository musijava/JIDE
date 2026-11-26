package com.jide.app.ui;

import android.content.Context;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.widget.HorizontalScrollView;

public final class DatabaseResultScrollView extends HorizontalScrollView {
    public interface Listener {
        void onHorizontalScroll();
        void onHorizontalTouch(boolean active);
    }
    private Listener listener;
    private int pendingScrollX=-1;

    public DatabaseResultScrollView(Context context,AttributeSet attributes){super(context,attributes);}
    public void setScrollListener(Listener value){listener=value;}

    int horizontalPosition(){return pendingScrollX>=0?pendingScrollX:getScrollX();}
    /**
     * 在替换内容取得宽度之后调用，而不是针对上一个页签。
     * Apply after the replacement content has its width, not against the previous tab.
     */
    void restoreHorizontalPosition(int position){
        long now=android.os.SystemClock.uptimeMillis();
        MotionEvent event=MotionEvent.obtain(now,now,MotionEvent.ACTION_DOWN,0f,0f,0);
        onTouchEvent(event);event.setAction(MotionEvent.ACTION_CANCEL);onTouchEvent(event);event.recycle();
        pendingScrollX=Math.max(0,position);requestLayout();
    }
    @Override protected void onLayout(boolean changed,int left,int top,int right,int bottom){
        super.onLayout(changed,left,top,right,bottom);
        if(pendingScrollX>=0){
            int position=pendingScrollX;pendingScrollX=-1;scrollTo(position,getScrollY());
        }
    }

    @Override protected void onScrollChanged(int x,int y,int oldX,int oldY){
        super.onScrollChanged(x,y,oldX,oldY);
        if(listener!=null&&x!=oldX)listener.onHorizontalScroll();
    }
    @Override public boolean dispatchTouchEvent(MotionEvent event){
        int action=event.getActionMasked();
        if(listener!=null&&action==MotionEvent.ACTION_DOWN)listener.onHorizontalTouch(true);
        boolean handled=super.dispatchTouchEvent(event);
        if(listener!=null&&(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL))listener.onHorizontalTouch(false);
        return handled;
    }
    @Override protected void onDetachedFromWindow(){
        if(listener!=null)listener.onHorizontalTouch(false);
        super.onDetachedFromWindow();
    }
}
