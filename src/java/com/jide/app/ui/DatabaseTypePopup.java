package com.jide.app.ui;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ListView;
import android.widget.PopupWindow;
import android.widget.TextView;
import com.jide.app.R;

final class DatabaseTypePopup {
    interface Listener { void select(String value); }
    private final Activity activity;
    private final boolean dark;
    private final int[] labels;
    private final String[] values;
    private final int selectedIndex;
    private final Listener listener;
    private final PopupWindow popup;
    private final FrameLayout viewport;
    private final ListView list;
    private final DatabaseTableScrollBar scrollbar;
    private final int rowHeight;
    private final ViewTreeObserver.OnGlobalLayoutListener layoutListener=this::position;
    private final View.OnAttachStateChangeListener attachListener=new View.OnAttachStateChangeListener(){
        public void onViewAttachedToWindow(View view){}
        public void onViewDetachedFromWindow(View view){dismiss();}
    };
    private View anchor;
    private ViewTreeObserver observer;
    private Runnable onDismiss;
    private boolean closed;
    private int[] lastPosition;

    DatabaseTypePopup(Activity activity,boolean dark,int[] labels,String[] values,String current,Listener listener){
        if(labels.length==0||labels.length!=values.length)throw new IllegalArgumentException("Invalid type candidates");
        this.activity=activity;this.dark=dark;this.labels=labels.clone();this.values=values.clone();this.listener=listener;
        int selected=-1;
        for(int i=0;i<values.length;i++)if(values[i].equalsIgnoreCase(current==null?"":current.trim())){selected=i;break;}
        selectedIndex=selected;rowHeight=dp(30);
        viewport=new FrameLayout(activity){
            @Override protected void onLayout(boolean changed,int l,int t,int r,int b){
                super.onLayout(changed,l,t,r,b);updateScrollbar();
            }
        };
        viewport.setPadding(dp(1),dp(8),dp(4),dp(8));
        list=new ListView(activity){
            @Override protected void onLayout(boolean changed,int l,int t,int r,int b){
                super.onLayout(changed,l,t,r,b);updateScrollbar();
            }
        };
        list.setPadding(0,0,0,0);list.setDividerHeight(0);list.setVerticalScrollBarEnabled(false);list.setOverScrollMode(View.OVER_SCROLL_NEVER);
        list.setAdapter(new TypesAdapter());
        FrameLayout.LayoutParams listSize=new FrameLayout.LayoutParams(-1,-1);listSize.rightMargin=dp(14);viewport.addView(list,listSize);
        scrollbar=new DatabaseTableScrollBar(activity,null);
        scrollbar.setVerticalThicknessDp(4);
        scrollbar.setColors(color(R.color.database_table_border,R.color.database_table_border_dark),
                color(R.color.database_table_muted,R.color.database_table_muted_dark),color(R.color.database_table_cell_focus,R.color.database_table_cell_focus_dark));
        viewport.addView(scrollbar,new FrameLayout.LayoutParams(dp(14),-1,Gravity.RIGHT));
        scrollbar.setListener(this::scrollTo);
        list.setOnScrollListener(new AbsListView.OnScrollListener(){
            public void onScrollStateChanged(AbsListView view,int state){}
            public void onScroll(AbsListView view,int first,int visible,int total){updateScrollbar();}
        });
        list.setOnItemClickListener((parent,view,position,id)->{
            if(closed)return;
            try{listener.select(this.values[position]);}finally{dismiss();}
        });
        popup=new PopupWindow(viewport,dp(180),dp(240),true);
        GradientDrawable background=new GradientDrawable();background.setCornerRadius(dp(8));
        background.setColor(color(R.color.database_table_surface,R.color.database_table_surface_dark));
        background.setStroke(dp(1),color(R.color.database_table_border,R.color.database_table_border_dark));
        popup.setBackgroundDrawable(background);popup.setElevation(dp(6));popup.setOutsideTouchable(true);
        popup.setInputMethodMode(PopupWindow.INPUT_METHOD_NEEDED);
        popup.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        popup.setAnimationStyle(R.style.MenuPopupAnimation);popup.setOnDismissListener(this::finishClose);
    }

    void setOnDismissListener(Runnable listener){onDismiss=listener;}
    boolean isShowing(){return !closed&&popup.isShowing();}
    void show(View view){
        if(closed||anchor!=null)return;
        anchor=view;
        int[] placement=placement();lastPosition=placement;
        popup.setWidth(placement[2]);popup.setHeight(placement[3]);
        if(Build.VERSION.SDK_INT>=23)popup.setIsLaidOutInScreen(true);
        observer=anchor.getViewTreeObserver();observer.addOnGlobalLayoutListener(layoutListener);
        anchor.addOnAttachStateChangeListener(attachListener);
        try{popup.showAtLocation(anchor,Gravity.TOP|Gravity.LEFT,placement[0],placement[1]);}
        catch(RuntimeException failure){finishClose();throw failure;}
        if(selectedIndex>=0)list.setSelectionFromTop(Math.max(0,selectedIndex-2),0);
    }
    void dismiss(){popup.dismiss();finishClose();}
    private void finishClose(){
        if(closed)return;closed=true;scrollbar.setEnabled(false);
        if(observer!=null&&observer.isAlive())observer.removeOnGlobalLayoutListener(layoutListener);
        if(anchor!=null)anchor.removeOnAttachStateChangeListener(attachListener);
        observer=null;anchor=null;
        if(onDismiss!=null)onDismiss.run();
    }
    private void position(){
        if(closed||anchor==null||!popup.isShowing())return;
        int[] placement=placement();
        if(java.util.Arrays.equals(placement,lastPosition))return;
        lastPosition=placement;popup.update(placement[0],placement[1],placement[2],placement[3]);
    }
    private int[] placement(){
        Rect visible=new Rect();anchor.getWindowVisibleDisplayFrame(visible);
        if(visible.right<=visible.left){visible.left=0;visible.right=activity.getResources().getDisplayMetrics().widthPixels;}
        if(visible.bottom<=visible.top){visible.top=0;visible.bottom=activity.getResources().getDisplayMetrics().heightPixels;}
        int[] screen=new int[2];anchor.getLocationOnScreen(screen);
        int[] result=placement(visible,screen[0],screen[1],anchor.getWidth(),anchor.getHeight(),
                dp(180),Math.min(dp(240),values.length*rowHeight+dp(16)),dp(8),dp(4));
        if(Build.VERSION.SDK_INT<23){
            int[] inWindow=new int[2];anchor.getLocationInWindow(inWindow);
            result[0]-=screen[0]-inWindow[0];result[1]-=screen[1]-inWindow[1];
        }
        return result;
    }
    /**
     * 屏幕坐标，限制在当前可见区域(含输入法)之内。
     * Screen coordinates, bounded to the current visible frame including the IME.
     */
    static int[] placement(Rect frame,int x,int y,int anchorWidth,int anchorHeight,int desiredWidth,int desiredHeight,int margin,int gap){
        int left=frame.left+margin,right=Math.max(left+1,frame.right-margin);
        int top=frame.top+margin,bottom=Math.max(top+1,frame.bottom-margin);
        int width=Math.max(1,Math.min(Math.max(desiredWidth,anchorWidth),right-left));
        int below=Math.max(0,bottom-Math.max(top,y+anchorHeight+gap));
        int above=Math.max(0,Math.min(bottom,y-gap)-top);
        boolean showBelow=below>=desiredHeight||below>=above;
        int height=Math.max(1,Math.min(desiredHeight,showBelow?below:above));
        int px=Math.max(left,Math.min(x+anchorWidth-width,right-width));
        int py=showBelow?Math.max(top,y+anchorHeight+gap):Math.min(bottom,y-gap)-height;
        return new int[]{px,Math.max(top,Math.min(py,bottom-height)),width,height};
    }
    private int range(){return Math.max(0,values.length*rowHeight-list.getHeight());}
    private void updateScrollbar(){
        if(closed||scrollbar==null)return;
        int maximum=range(),offset=0;
        if(list.getChildCount()>0)offset=list.getFirstVisiblePosition()*rowHeight-list.getChildAt(0).getTop();
        scrollbar.setPosition(offset,maximum);scrollbar.setVisibility(maximum>0?View.VISIBLE:View.INVISIBLE);
    }
    private void scrollTo(float fraction){
        if(closed)return;
        int maximum=range(),offset=Math.round(maximum*Math.max(0f,Math.min(1f,fraction)));
        list.smoothScrollBy(0,0);list.setSelectionFromTop(offset/rowHeight,-offset%rowHeight);
        // 布局是延后的：保留拖拽目标，直到 ListView 发布新的子项。
        // Layout is deferred: retain the drag target until ListView publishes its new children.
        scrollbar.setPosition(offset,maximum);
    }
    private final class TypesAdapter extends BaseAdapter{
        public int getCount(){return values.length;}
        public Object getItem(int position){return values[position];}
        public long getItemId(int position){return position;}
        public View getView(int position,View convert,ViewGroup parent){
            TextView row=convert instanceof TextView?(TextView)convert:new TextView(activity);
            row.setText(labels[position]);row.setTextSize(12);row.setGravity(Gravity.CENTER_VERTICAL);
            row.setSingleLine(true);row.setEllipsize(android.text.TextUtils.TruncateAt.END);row.setPadding(dp(12),0,dp(8),0);
            row.setTextColor(color(R.color.database_table_text,R.color.database_table_text_dark));
            row.setSelected(position==selectedIndex);
            GradientDrawable fill=new GradientDrawable();fill.setColor(position==selectedIndex?(dark?0x403574F0:0x203574F0):0x00000000);
            GradientDrawable mask=new GradientDrawable();mask.setColor(0xffffffff);
            row.setBackground(new RippleDrawable(ColorStateList.valueOf(dark?0x28ffffff:0x18000000),fill,mask));
            row.setLayoutParams(new AbsListView.LayoutParams(-1,rowHeight));return row;
        }
    }
    private int color(int light,int night){return activity.getResources().getColor(dark?night:light);}
    private int dp(int value){return Math.round(value*activity.getResources().getDisplayMetrics().density);}
}
