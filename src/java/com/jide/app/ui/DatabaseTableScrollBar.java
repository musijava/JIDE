package com.jide.app.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

public final class DatabaseTableScrollBar extends View {
    public interface Listener {
        void onScrollTo(float fraction);
        default void onScrollStarted(){}
    }
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;
    private float verticalThicknessDp=10;
    private Listener listener;
    private int offset,range,trackColor=0x203F3F3F,thumbColor=0x995E6066,activeColor=0xFF3574F0;
    private int pointer=-1;
    private float grab;
    private boolean dragging,horizontal;
    private float pendingFraction=Float.NaN,dragFraction=Float.NaN;
    private boolean scrollScheduled;
    private final Runnable scrollFrame=()->{scrollScheduled=false;deliverScroll();};

    public DatabaseTableScrollBar(Context context,AttributeSet attrs) {
        super(context,attrs);
        density=getResources().getDisplayMetrics().density;
        setFocusable(false);
    }

    public void setListener(Listener value){listener=value;}
    public void setVerticalThicknessDp(float value){verticalThicknessDp=Math.max(1,value);invalidate();}
    public void setHorizontal(boolean value){if(horizontal!=value){finish();horizontal=value;invalidate();}}
    public void setColors(int track,int thumb){trackColor=track;thumbColor=thumb;invalidate();}
    public void setColors(int track,int thumb,int active){activeColor=active;setColors(track,thumb);}
    public void setPosition(int value,int maximum) {
        range=Math.max(0,maximum);offset=Math.max(0,Math.min(value,range));
        if(range==0||travel()<=0)finish();
        invalidate();
    }

    private float padding(){return horizontal?2*density:0;}
    private float length(){return horizontal?getWidth():getHeight();}
    private float crossLength(){return horizontal?getHeight():getWidth();}
    private float coordinate(MotionEvent event,int index){return horizontal?event.getX(index):event.getY(index);}
    private float thumbLength(){return Math.min((horizontal?48:56)*density,Math.max(0,length()-2*padding()));}
    private float travel(){return Math.max(0,length()-2*padding()-thumbLength());}
    private float thumbStart(){return padding()+(range==0?0:!horizontal&&dragging&&!Float.isNaN(dragFraction)
            ?travel()*dragFraction:travel()*offset/range);}

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if(range==0)return;
        if(!horizontal){
            float left=Math.max(0,getWidth()-verticalThicknessDp*density),start=thumbStart();
            paint.setColor(trackColor);
            canvas.drawRect(left,0,getWidth(),getHeight(),paint);
            paint.setColor(dragging?activeColor:thumbColor);
            canvas.drawRect(left,start,getWidth(),start+thumbLength(),paint);
            return;
        }
        float middle=Math.max(0,crossLength()-4*density);
        paint.setColor(trackColor);
        canvas.drawRect(padding(),middle-density/2,length()-padding(),middle+density/2,paint);
        float near=Math.max(0,crossLength()-6*density);
        float far=Math.max(near,crossLength()-2*density);
        float start=thumbStart(),radius=2*density;
        paint.setColor(dragging?activeColor:thumbColor);
        canvas.drawRoundRect(start,near,start+thumbLength(),far,radius,radius,paint);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        int action=event.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN) {
            if(!isEnabled()||range==0||travel()<=0)return false;
            dragging=true;pointer=event.getPointerId(0);
            float position=coordinate(event,0);
            float start=thumbStart();
            grab=position>=start&&position<=start+thumbLength()?position-start:thumbLength()/2;
            if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent(true);
            if(listener!=null)listener.onScrollStarted();
            move(position);return true;
        }
        if(!dragging)return false;
        if(range==0||travel()<=0){finish();return true;}
        if(action==MotionEvent.ACTION_MOVE) {
            int index=event.findPointerIndex(pointer);
            if(index>=0)move(coordinate(event,index));
            else finish();
        } else if(action==MotionEvent.ACTION_POINTER_UP&&event.getPointerId(event.getActionIndex())==pointer) {
            int next=event.getActionIndex()==0?1:0;
            if(next<event.getPointerCount()) {
                pointer=event.getPointerId(next);grab=coordinate(event,next)-thumbStart();
            } else finish();
        } else if(action==MotionEvent.ACTION_UP) {
            int index=event.findPointerIndex(pointer);
            if(!horizontal&&index>=0)move(coordinate(event,index));
            deliverScroll();
            finish();performClick();
        } else if(action==MotionEvent.ACTION_CANCEL)finish();
        return true;
    }

    private void move(float position) {
        float fraction=Math.max(0,Math.min(1,(position-grab-padding())/travel()));
        offset=Math.round(fraction*range);invalidate();
        if(horizontal){if(listener!=null)listener.onScrollTo(fraction);return;}
        dragFraction=fraction;pendingFraction=fraction;
        if(!scrollScheduled){scrollScheduled=true;postOnAnimation(scrollFrame);}
    }
    private void deliverScroll(){
        if(Float.isNaN(pendingFraction))return;
        float fraction=pendingFraction;pendingFraction=Float.NaN;
        if(listener!=null)listener.onScrollTo(fraction);
    }
    private void finish(){
        boolean owned=dragging||pointer>=0;dragging=false;pointer=-1;
        removeCallbacks(scrollFrame);scrollScheduled=false;pendingFraction=dragFraction=Float.NaN;
        if(owned)releaseParent();invalidate();
    }
    private void releaseParent(){if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent(false);}
    @Override public boolean performClick(){super.performClick();return true;}
    @Override public void setEnabled(boolean enabled){super.setEnabled(enabled);if(!enabled)finish();}
    @Override protected void onSizeChanged(int width,int height,int oldWidth,int oldHeight){super.onSizeChanged(width,height,oldWidth,oldHeight);if(travel()<=0)finish();}
    @Override protected void onDetachedFromWindow(){finish();super.onDetachedFromWindow();}
    @Override protected void onVisibilityChanged(View changed,int visibility){super.onVisibilityChanged(changed,visibility);if(visibility!=View.VISIBLE)finish();}
    @Override public void onWindowFocusChanged(boolean focused){super.onWindowFocusChanged(focused);if(!focused)finish();}
}
