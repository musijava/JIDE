package com.jide.app.ui;

import android.content.Context;
import android.graphics.Rect;
import android.os.Build;
import android.util.AttributeSet;
import android.view.View;
import android.view.WindowInsets;
import android.widget.FrameLayout;

public final class DatabaseImeStableLayout extends FrameLayout {
    private int expandedHeight, hiddenHeight, screenWidth, screenHeight, baseBottom=-1;

    public DatabaseImeStableLayout(Context context,AttributeSet attrs){
        super(context,attrs);setClipChildren(true);setClipToPadding(true);
    }
    /**
     * 在子视图之前就已经量过，嵌套的拆分视图因此不会重复补偿。
     * Already measured before children, so nested split views can avoid compensating twice.
     */
    public int hiddenHeight(){return hiddenHeight;}
    /**
     * 当前的裁剪边界，在后代仍在测量时即可读取。
     * Current clipping boundary, available while descendants are still being measured.
     */
    public int visibleHeight(){return Math.max(0,expandedHeight-hiddenHeight);}
    private int dp(int value){return Math.round(value*getResources().getDisplayMetrics().density);}
    private int keyboardOcclusion(){
        WindowInsets insets=Build.VERSION.SDK_INT>=23?getRootWindowInsets():null;
        if(Build.VERSION.SDK_INT>=30&&insets!=null){
            if(!insets.isVisible(WindowInsets.Type.ime()))return 0;
            return Math.max(0,insets.getInsets(WindowInsets.Type.ime()).bottom-insets.getInsets(WindowInsets.Type.systemBars()).bottom);
        }
        Rect frame=new Rect();getWindowVisibleDisplayFrame(frame);
        if(frame.height()<=0||frame.bottom<=0)return 0;
        int bottom=Math.max(0,getResources().getDisplayMetrics().heightPixels-frame.bottom);
        if(baseBottom<0)baseBottom=bottom<dp(100)?bottom:dp(24);
        if(bottom<dp(100)){baseBottom=bottom;return 0;}
        return Math.max(0,bottom-baseBottom);
    }
    static int expandedHeight(int visible,int previous,int occlusion){
        // 对话框可能让 Activity 在输入法后面不被缩放。
        // 此时保持已知的完整高度，而不是给已经是完整高度的文档再加输入法高度。
        // A dialog can leave its activity unresized behind IME. Keep a known full
        // height rather than adding IME height to an already full document.
        return occlusion<=0?visible:previous>0?Math.max(previous,visible):visible+occlusion;
    }
    @Override public WindowInsets onApplyWindowInsets(WindowInsets insets){
        requestLayout();return super.onApplyWindowInsets(insets);
    }
    @Override protected void onMeasure(int widthSpec,int heightSpec){
        int width=MeasureSpec.getSize(widthSpec),visible=MeasureSpec.getSize(heightSpec);
        int sw=getResources().getDisplayMetrics().widthPixels,sh=getResources().getDisplayMetrics().heightPixels;
        if(sw!=screenWidth||sh!=screenHeight){screenWidth=sw;screenHeight=sh;expandedHeight=0;baseBottom=-1;}
        expandedHeight=Math.max(0,expandedHeight(visible,expandedHeight,keyboardOcclusion()));
        hiddenHeight=Math.max(0,expandedHeight-visible);
        int childWidth=Math.max(0,width-getPaddingLeft()-getPaddingRight());
        int childHeight=Math.max(0,expandedHeight-getPaddingTop()-getPaddingBottom());
        for(int i=0;i<getChildCount();i++){
            View child=getChildAt(i);if(child.getVisibility()==View.GONE)continue;
            child.measure(MeasureSpec.makeMeasureSpec(childWidth,MeasureSpec.EXACTLY),MeasureSpec.makeMeasureSpec(childHeight,MeasureSpec.EXACTLY));
        }
        setMeasuredDimension(width,visible);
    }
    @Override protected void onLayout(boolean changed,int left,int top,int right,int bottom){
        for(int i=0;i<getChildCount();i++){
            View child=getChildAt(i);if(child.getVisibility()==View.GONE)continue;
            child.layout(getPaddingLeft(),getPaddingTop(),getPaddingLeft()+child.getMeasuredWidth(),getPaddingTop()+child.getMeasuredHeight());
        }
    }
}
