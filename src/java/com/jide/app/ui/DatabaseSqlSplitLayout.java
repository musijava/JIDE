package com.jide.app.ui;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Rect;
import android.os.Build;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.animation.DecelerateInterpolator;
import com.jide.app.R;

public final class DatabaseSqlSplitLayout extends ViewGroup {
    private float fraction=.4f,downY;
    private int downTop,expandedHeight,splitTop,screenWidth,screenHeight,baseBottom=-1;
    private boolean resultMinimumPending,dragging;
    private ValueAnimator resultAnimator;
    public DatabaseSqlSplitLayout(Context context,AttributeSet attrs){super(context,attrs);setClipChildren(true);}
    private int dp(int value){return Math.round(value*getResources().getDisplayMetrics().density);}
    private DatabaseImeStableLayout stableViewport(){
        android.view.ViewParent parent=getParent();
        while(parent!=null){if(parent instanceof DatabaseImeStableLayout)return(DatabaseImeStableLayout)parent;parent=parent.getParent();}
        return null;
    }
    private int topWithin(View ancestor){
        int top=getTop();android.view.ViewParent parent=getParent();
        while(parent instanceof View&&parent!=ancestor){top+=((View)parent).getTop();parent=parent.getParent();}
        return Math.max(0,top);
    }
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
    @Override public WindowInsets onApplyWindowInsets(WindowInsets insets){
        requestLayout();return super.onApplyWindowInsets(insets);
    }
    /**
     * 纯几何计算, 宿主回归测试也会使用。IME 只负责裁切, 不重新分配比例。
     * Pure geometry also used by host regression. IME clips, it does not repartition.
     */
    static int[] geometry(int visible,int previous,int occlusion,int divider,int minimum,float fraction){
        int expanded=DatabaseImeStableLayout.expandedHeight(visible,previous,occlusion);
        expanded=Math.max(divider,expanded);int available=Math.max(0,expanded-divider);
        int floor=Math.min(minimum,available);
        int top=Math.max(0,Math.min(available-floor,Math.round(available*fraction)));
        return new int[]{expanded,top,Math.min(top,Math.max(0,visible)),Math.max(0,available-top)};
    }
    /**
     * 新的查询结果会一次性得到空间; 后续拖动分隔条的手势可以把它缩小。
     * New query results get room once; subsequent splitter gestures may make them smaller.
     */
    public void ensureResultMinimumHeight(){
        cancelResultAnimation();
        resultMinimumPending=!dragging;
        if(resultMinimumPending){if(getHeight()>0&&expandedHeight>0)animateResultMinimum();else requestLayout();}
    }
    private void cancelResultAnimation(){
        ValueAnimator previous=resultAnimator;resultAnimator=null;
        if(previous!=null)previous.cancel();
    }
    private void animateResultMinimum(){
        if(!resultMinimumPending||dragging)return;
        View split=findViewById(R.id.database_sql_splitter);
        int available=Math.max(0,expandedHeight-split.getMeasuredHeight());
        if(available<=0)return;
        resultMinimumPending=false;
        int minimum=Math.min(available,Math.round(getResources().getDisplayMetrics().heightPixels*.5f));
        int target=Math.max(0,available-minimum);
        if(splitTop<=target)return;
        ValueAnimator animation=ValueAnimator.ofInt(splitTop,target);resultAnimator=animation;
        animation.setDuration(180);animation.setInterpolator(new DecelerateInterpolator());
        animation.addUpdateListener(value->{
            if(resultAnimator!=value)return;
            fraction=(float)(Integer)value.getAnimatedValue()/available;requestLayout();
        });
        animation.addListener(new AnimatorListenerAdapter(){
            @Override public void onAnimationEnd(Animator value){if(resultAnimator==value)resultAnimator=null;}
        });
        animation.start();
    }
    @Override protected void onFinishInflate(){
        super.onFinishInflate();View handle=findViewById(R.id.database_sql_splitter);
        handle.setOnTouchListener((view,event)->{
            switch(event.getActionMasked()){
                case MotionEvent.ACTION_DOWN:
                    dragging=true;resultMinimumPending=false;cancelResultAnimation();
                    downY=event.getRawY();downTop=splitTop;getParent().requestDisallowInterceptTouchEvent(true);view.setPressed(true);return true;
                case MotionEvent.ACTION_MOVE:
                    int available=Math.max(1,expandedHeight-view.getMeasuredHeight());
                    int minimum=Math.min(dp(72),available);
                    int top=Math.max(0,Math.min(available-minimum,downTop+Math.round(event.getRawY()-downY)));
                    fraction=(float)top/available;requestLayout();return true;
                case MotionEvent.ACTION_UP:
                    view.performClick();
                case MotionEvent.ACTION_CANCEL:
                    dragging=false;
                    view.setPressed(false);getParent().requestDisallowInterceptTouchEvent(false);return true;
                default:return true;
            }
        });
    }
    @Override protected void onMeasure(int widthSpec,int heightSpec){
        int width=MeasureSpec.getSize(widthSpec),height=MeasureSpec.getSize(heightSpec);
        int sw=getResources().getDisplayMetrics().widthPixels,sh=getResources().getDisplayMetrics().heightPixels;
        boolean configurationChanged=sw!=screenWidth||sh!=screenHeight;
        int previousHeight=expandedHeight;
        if(configurationChanged){screenWidth=sw;screenHeight=sh;expandedHeight=0;baseBottom=-1;}
        View editor=findViewById(R.id.database_sql_editor_area),split=findViewById(R.id.database_sql_splitter),result=findViewById(R.id.database_sql_result_area);
        split.measure(MeasureSpec.makeMeasureSpec(width,MeasureSpec.EXACTLY),MeasureSpec.makeMeasureSpec(dp(16),MeasureSpec.EXACTLY));
        DatabaseImeStableLayout stable=stableViewport();
        // 稳定文档把页脚留在了 IME 下方, 因此它的 hiddenHeight
        // 里也包含那段页脚, 而这段页脚不应再缩短本编辑器。
        // The stable document leaves its footer below the IME. Its hiddenHeight
        // therefore includes that footer, which must not also shorten this editor.
        int visible=stable==null?height:Math.min(height,Math.max(0,stable.visibleHeight()-topWithin(stable)));
        int hidden=stable==null?keyboardOcclusion():Math.max(0,height-visible);
        int[] sizes=geometry(visible,stable==null?expandedHeight:height,hidden,split.getMeasuredHeight(),dp(72),fraction);
        if(resultAnimator!=null&&(configurationChanged||previousHeight!=sizes[0])){
            resultMinimumPending=true;cancelResultAnimation();
        }
        expandedHeight=sizes[0];splitTop=sizes[1];
        editor.measure(MeasureSpec.makeMeasureSpec(width,MeasureSpec.EXACTLY),MeasureSpec.makeMeasureSpec(sizes[2],MeasureSpec.EXACTLY));
        result.measure(MeasureSpec.makeMeasureSpec(width,MeasureSpec.EXACTLY),MeasureSpec.makeMeasureSpec(sizes[3],MeasureSpec.EXACTLY));
        setMeasuredDimension(width,height);
    }
    @Override protected void onLayout(boolean changed,int left,int top,int right,int bottom){
        View editor=findViewById(R.id.database_sql_editor_area),split=findViewById(R.id.database_sql_splitter),result=findViewById(R.id.database_sql_result_area);
        editor.layout(0,0,getWidth(),editor.getMeasuredHeight());
        split.layout(0,splitTop,getWidth(),splitTop+split.getMeasuredHeight());
        result.layout(0,split.getBottom(),getWidth(),split.getBottom()+result.getMeasuredHeight());
        if(resultMinimumPending)animateResultMinimum();
    }
    @Override protected void onDetachedFromWindow(){
        resultMinimumPending=false;dragging=false;cancelResultAnimation();super.onDetachedFromWindow();
    }
}
