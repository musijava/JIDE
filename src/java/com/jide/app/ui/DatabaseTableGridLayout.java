package com.jide.app.ui;

import android.content.Context;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.widget.FrameLayout;
import com.jide.app.R;

public final class DatabaseTableGridLayout extends FrameLayout {
    public interface Listener {
        void onScale(float scale,float focusX,float focusY);
        default void onScaleBegin(){}
        default void onScaleBegin(float focusX,float focusY){onScaleBegin();}
        default void onScaleRebase(float focusX,float focusY){}
        default void onScaleEnd(){}
    }
    private final ScaleGestureDetector detector;
    private final ContextMenuTouchGuard menuTouch = new ContextMenuTouchGuard(this, this::cancelMenuTouch);
    private Listener listener;
    private float scale=1f;
    private boolean pinching;
    private boolean scaleScheduled;
    private float focusX,focusY,deliveredScale=1f;
    private float contentScale=1f;
    private final Runnable scaleFrame=this::deliverScale;

    public DatabaseTableGridLayout(Context context,AttributeSet attrs) {
        super(context,attrs);
        detector=new ScaleGestureDetector(context,new ScaleGestureDetector.SimpleOnScaleGestureListener(){
            @Override public boolean onScale(ScaleGestureDetector value) {
                float next=clamp(scale*value.getScaleFactor());
                if(next!=scale||focusX!=value.getFocusX()||focusY!=value.getFocusY()) {
                    scale=next;
                    focusX=value.getFocusX();focusY=value.getFocusY();
                    if(!scaleScheduled){scaleScheduled=true;postOnAnimation(scaleFrame);}
                }
                return true;
            }
        });
        detector.setQuickScaleEnabled(false);
    }

    public void setOnScaleChanged(Listener value){listener=value;}
    /**
     * 所有带共用一次原生 View 变换和一份未缩放的布局。
     * All bands share one native View transform and one unscaled layout.
     */
    public void applyGridScale(float value){
        contentScale=clamp(value);
        View content=findViewById(R.id.database_table_scaled_content);
        if(content!=null){
            content.setPivotX(0);content.setPivotY(0);
            content.setScaleX(contentScale);content.setScaleY(contentScale);
        }
        requestLayout();
    }
    @Override protected void onMeasure(int widthSpec,int heightSpec){
        super.onMeasure(widthSpec,heightSpec);
        View content=findViewById(R.id.database_table_scaled_content);
        if(content!=null){
            // 缩小时扩大逻辑视口。单元格与表头尺寸保持不变，
            // 原生 ListView 仍可正常回收。
            // Expand the logical viewport when shrinking. Cell and header sizes
            // remain unchanged, and native ListViews can still recycle normally.
            content.measure(MeasureSpec.makeMeasureSpec((int)Math.ceil(getMeasuredWidth()/contentScale),MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec((int)Math.ceil(getMeasuredHeight()/contentScale),MeasureSpec.EXACTLY));
        }
    }
    public float getGridScale(){return scale;}
    public void setGridScale(float value) {
        float next=clamp(value);
        if(next==scale&&!scaleScheduled)return;
        removeCallbacks(scaleFrame);scaleScheduled=false;
        scale=next;
        deliveredScale=scale;
        if(listener!=null)listener.onScale(scale,getWidth()/2f,getHeight()/2f);
    }
    private void deliverScale(){
        if(!scaleScheduled)return;
        scaleScheduled=false;deliveredScale=scale;
        if(listener!=null)listener.onScale(scale,focusX,focusY);
    }
    private static float clamp(float value){return Float.isNaN(value)?1f:Math.max(.7f,Math.min(1f,value));}

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if(menuTouch.consume(event))return true;
        int action=event.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN&&pinching)endPinch();
        if(!pinching&&event.getPointerCount()>=2&&action!=MotionEvent.ACTION_CANCEL&&action!=MotionEvent.ACTION_UP) {
            pinching=true;
            // 先取消收到 DOWN 的行或表头，再接管事件流。
            // 把所有权保持到最后一个 UP，可避免收尾的单指操作点到单元格
            // 或开始一次新的行滚动。
            // Cancel the row/header that received DOWN before taking the stream.
            // Keeping ownership through the last UP prevents a trailing single
            // finger from clicking a cell or starting a new row scroll.
            MotionEvent cancel=MotionEvent.obtain(event);cancel.setAction(MotionEvent.ACTION_CANCEL);
            super.dispatchTouchEvent(cancel);cancel.recycle();
            if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent(true);
            focusX=event.getX(0);focusY=event.getY(0);
            for(int i=1;i<event.getPointerCount();i++){focusX+=event.getX(i);focusY+=event.getY(i);}
            focusX/=event.getPointerCount();focusY/=event.getPointerCount();
            if(listener!=null)listener.onScaleBegin(focusX,focusY);
        } else if(pinching&&(action==MotionEvent.ACTION_POINTER_DOWN||action==MotionEvent.ACTION_POINTER_UP)){
            // 指针集合变化意味着中点不同。先冲刷旧变换，
            // 再重新取基准，不把这次跳变当成平移。
            // A changed pointer set has a different midpoint. Flush the old
            // transform, then rebase without interpreting that jump as a pan.
            removeCallbacks(scaleFrame);deliverScale();
            int count=0;focusX=focusY=0;
            for(int i=0;i<event.getPointerCount();i++){
                if(action==MotionEvent.ACTION_POINTER_UP&&i==event.getActionIndex())continue;
                focusX+=event.getX(i);focusY+=event.getY(i);count++;
            }
            if(count>1&&listener!=null)listener.onScaleRebase(focusX/count,focusY/count);
        }
        detector.onTouchEvent(event);
        if(pinching) {
            if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL)endPinch();
            return true;
        }
        return super.dispatchTouchEvent(event);
    }

    public void cancelTouchForMenu() { menuTouch.cancelForMenu(); }

    private void cancelMenuTouch(MotionEvent cancel) {
        detector.onTouchEvent(cancel);
        if(pinching)endPinch();
        super.dispatchTouchEvent(cancel);
    }
    private void endPinch() {
        removeCallbacks(scaleFrame);deliverScale();
        pinching=false;
        if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent(false);
        if(listener!=null)listener.onScaleEnd();
    }
    @Override protected void onDetachedFromWindow(){
        menuTouch.reset();
        removeCallbacks(scaleFrame);scaleScheduled=false;scale=deliveredScale;
        if(pinching)endPinch();
        super.onDetachedFromWindow();
    }
}
