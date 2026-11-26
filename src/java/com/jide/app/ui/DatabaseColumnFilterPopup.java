package com.jide.app.ui;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupWindow;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import com.jide.app.R;
import com.jide.app.database.DatabaseEngine;
import com.jide.app.database.DatabaseTableData;
import com.jide.app.database.DatabaseTableFilter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class DatabaseColumnFilterPopup {
    public interface Callback { void complete(DatabaseTableData.FilterValues result, Throwable failure); }
    public interface Listener {
        void load(String search, Callback callback);
        void apply(DatabaseTableFilter filter);
    }
    private final Activity activity;
    private final boolean dark;
    private final DatabaseEngine.Column column;
    private final Listener listener;
    private final PopupWindow popup;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final LinkedHashSet<String> selected=new LinkedHashSet<>();
    private final List<String> candidates=new ArrayList<>();
    private final EditText search,manual;
    private final CheckBox includeNull;
    private final ListView list;
    private final ValuesAdapter valuesAdapter=new ValuesAdapter();
    private Map<Long,Float> rowStarts;
    private final PopupContent content;
    private final ScrollView bodyScroll;
    private final FrameLayout valuesViewport;
    private final ProgressBar progress;
    private final boolean canClear;
    private final DatabaseTableScrollBar scrollbar;
    private final LinearLayout feedback,actions;
    private View anchor;
    private String statusMessage="";
    private final TextView title,type,note;
    private final Button apply,clear,retry;
    private final Button manualToggle;
    private final LinearLayout manualEntry;
    private boolean loading,closed;
    private String loadedSearch;
    private Runnable pending;
    private long requestGeneration;

    public DatabaseColumnFilterPopup(Activity activity,boolean dark,DatabaseEngine.Column column,
            DatabaseTableFilter current,Listener listener){
        this.activity=activity;this.dark=dark;this.column=column;this.listener=listener;
        canClear=current!=null&&(!current.values.isEmpty()||current.includeNull);
        if(current!=null)selected.addAll(current.values);
        content=new PopupContent();content.setOrientation(LinearLayout.VERTICAL);content.setPadding(0,dp(14),0,0);
        bodyScroll=new BodyScroll();bodyScroll.setFillViewport(false);bodyScroll.setVerticalScrollBarEnabled(false);
        LinearLayout body=new LinearLayout(context());body.setOrientation(LinearLayout.VERTICAL);bodyScroll.addView(body,new ScrollView.LayoutParams(-1,-2));
        content.addView(bodyScroll,new LinearLayout.LayoutParams(-1,-2));
        LinearLayout heading=new LinearLayout(context());heading.setGravity(Gravity.START);heading.setPadding(dp(12),0,dp(12),dp(4));
        title=text(column.name,15);title.setSingleLine(true);title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        heading.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        type=text(column.type,11);type.setTextColor(muted());type.setSingleLine(true);type.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams typeSize=new LinearLayout.LayoutParams(-2,-2);typeSize.leftMargin=dp(10);heading.addView(type,typeSize);
        body.addView(heading,new LinearLayout.LayoutParams(-1,-2));
        LinearLayout searchBox=new LinearLayout(context());searchBox.setGravity(Gravity.CENTER_VERTICAL);searchBox.setPadding(dp(8),0,dp(8),0);
        searchBox.setAddStatesFromChildren(true);searchBox.setBackgroundResource(dark?R.drawable.bg_app_dialog_input_dark:R.drawable.bg_app_dialog_input);
        ImageView searchIcon=new ImageView(context());searchIcon.setImageResource(R.drawable.ic_database_filter_search);searchIcon.setColorFilter(muted());
        searchBox.addView(searchIcon,new LinearLayout.LayoutParams(dp(14),dp(14)));
        search=input(R.string.database_column_search);search.setPadding(dp(8),dp(4),0,dp(4));searchBox.addView(search,new LinearLayout.LayoutParams(0,-2,1));
        LinearLayout.LayoutParams searchSize=new LinearLayout.LayoutParams(-1,-2);searchSize.setMargins(dp(8),dp(2),dp(8),dp(6));body.addView(searchBox,searchSize);
        divider(body);
        includeNull=choice();includeNull.setText("NULL");includeNull.setTextColor(muted());includeNull.setChecked(current!=null&&current.includeNull);
        list=new ValuesList();list.setDividerHeight(0);list.setPadding(dp(12),dp(3),dp(14),dp(3));list.setVerticalScrollBarEnabled(false);list.setNestedScrollingEnabled(false);list.setAdapter(valuesAdapter);
        valuesViewport=new FrameLayout(context()){
            @Override protected void onLayout(boolean changed,int l,int t,int r,int b){
                super.onLayout(changed,l,t,r,b);updateScrollbar();
            }
        };valuesViewport.addView(list,new FrameLayout.LayoutParams(-1,-1));
        scrollbar=new DatabaseTableScrollBar(context(),null);scrollbar.setColors(color(R.color.database_table_border,R.color.database_table_border_dark),muted(),accent());
        valuesViewport.addView(scrollbar,new FrameLayout.LayoutParams(dp(14),-1,Gravity.RIGHT));body.addView(valuesViewport,new LinearLayout.LayoutParams(-1,-2));
        progress=new ProgressBar(context());progress.setIndeterminate(true);
        progress.setIndeterminateDrawable(activity.getResources().getDrawable(R.drawable.database_table_loading_ring));
        progress.setIndeterminateTintList(ColorStateList.valueOf(muted()));progress.setVisibility(View.GONE);
        progress.setContentDescription(activity.getString(R.string.database_loading));
        valuesViewport.addView(progress,new FrameLayout.LayoutParams(dp(24),dp(24),Gravity.CENTER));
        scrollbar.setListener(this::scrollValues);
        list.setOnScrollListener(new AbsListView.OnScrollListener(){
            public void onScrollStateChanged(AbsListView view,int state){}
            public void onScroll(AbsListView view,int first,int visible,int total){updateScrollbar();}
        });
        list.setOnTouchListener((view,event)->{
            if(valuesRange()>0&&(event.getActionMasked()==MotionEvent.ACTION_DOWN||event.getActionMasked()==MotionEvent.ACTION_MOVE))
                bodyScroll.requestDisallowInterceptTouchEvent(true);
            return false;
        });
        divider(body);
        note=text("",11);
        manualEntry=new LinearLayout(context());manualEntry.setPadding(dp(8),0,dp(8),dp(4));manualEntry.setVisibility(View.GONE);manual=input(R.string.database_column_manual);
        manual.setBackgroundResource(dark?R.drawable.bg_app_dialog_input_dark:R.drawable.bg_app_dialog_input);manual.setPadding(dp(8),dp(4),dp(8),dp(4));
        manualEntry.addView(manual,new LinearLayout.LayoutParams(0,-2,1));
        Button add=button(R.string.database_column_add_value,()->{
            String value=manual.getText().toString();
            try{DatabaseTableData.parse(column,value,false);selected.add(value);manual.setText("");showNote(statusMessage);refresh();}
            catch(IllegalArgumentException invalid){showNote(invalid.getMessage());}
        });LinearLayout.LayoutParams addSize=new LinearLayout.LayoutParams(dp(48),dp(30));addSize.leftMargin=dp(6);manualEntry.addView(add,addSize);
        manualToggle=button(R.string.database_column_manual_toggle,this::toggleManual);
        manualToggle.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);manualToggle.setTextColor(accent());manualToggle.setPadding(dp(12),0,0,0);
        GradientDrawable toggleFill=new GradientDrawable();toggleFill.setColor(0x00000000);
        GradientDrawable toggleMask=new GradientDrawable();toggleMask.setColor(0xffffffff);
        manualToggle.setBackground(new RippleDrawable(ColorStateList.valueOf(dark?0x28ffffff:0x18000000),toggleFill,toggleMask));
        LinearLayout.LayoutParams toggleSize=new LinearLayout.LayoutParams(-1,dp(30));body.addView(manualToggle,toggleSize);body.addView(manualEntry);
        feedback=new LinearLayout(context());feedback.setGravity(Gravity.CENTER_VERTICAL);feedback.setPadding(dp(10),0,dp(8),0);
        note.setTextColor(muted());feedback.addView(note,new LinearLayout.LayoutParams(0,-2,1));
        retry=button(R.string.database_column_retry,()->{
            if(loading)return;loadedSearch=null;load();
        });retry.setVisibility(View.GONE);
        retry.setTextColor(accent());feedback.addView(retry,new LinearLayout.LayoutParams(dp(48),dp(28)));body.addView(feedback,new LinearLayout.LayoutParams(-1,-2));feedback.setVisibility(View.GONE);
        actions=new LinearLayout(context());actions.setGravity(Gravity.CENTER_VERTICAL);actions.setPadding(dp(8),dp(6),dp(8),dp(12));
        clear=button(R.string.database_column_clear,()->{if(loading||!canClear)return;listener.apply(null);close();});clear.setEnabled(canClear);
        apply=button(R.string.database_column_apply,()->{
            if(loading)return;
            try{DatabaseTableFilter filter=new DatabaseTableFilter(column.name,new ArrayList<>(selected),includeNull.isChecked());
                listener.apply(filter.values.isEmpty()&&!filter.includeNull?null:filter);close();}
            catch(IllegalArgumentException invalid){showNote(invalid.getMessage());}
        });
        clear.setTextColor(muted());apply.setTextColor(0xffffffff);apply.setBackground(actionBackground(accent()));
        actions.addView(clear,new LinearLayout.LayoutParams(-2,dp(30)));actions.addView(new View(context()),new LinearLayout.LayoutParams(0,1,1));
        actions.addView(apply,new LinearLayout.LayoutParams(-2,dp(30)));content.addView(actions);
        int width=Math.max(1,Math.min(dp(240),activity.getResources().getDisplayMetrics().widthPixels-dp(24)));
        popup=new PopupWindow(content,width,ViewGroup.LayoutParams.WRAP_CONTENT,true);
        GradientDrawable background=new GradientDrawable();background.setColor(color(R.color.database_table_surface,R.color.database_table_surface_dark));
        background.setCornerRadius(dp(8));background.setStroke(dp(1),color(R.color.database_table_border,R.color.database_table_border_dark));
        popup.setBackgroundDrawable(background);popup.setElevation(dp(6));popup.setOutsideTouchable(true);popup.setInputMethodMode(PopupWindow.INPUT_METHOD_NEEDED);
        popup.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        popup.setOnDismissListener(this::finishClose);
        search.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int a,int c,int f){}
            public void onTextChanged(CharSequence s,int a,int b,int c){
                if(closed)return;
                cancelRowAnimation();
                if(pending!=null)handler.removeCallbacks(pending);
                pending=()->{pending=null;load();};handler.postDelayed(pending,250);
            }
            public void afterTextChanged(Editable e){}
        });
        includeNull.setOnCheckedChangeListener((v,checked)->refresh());
        refresh();
    }
    private float anchorScale=1f;
    private int anchorOffset(){return dp(4)+Math.round(anchor.getHeight()*anchorScale)-anchor.getHeight();}
    public void setAnchorScale(float scale){anchorScale=Math.max(.7f,Math.min(1f,scale));}
    public void show(View anchor){if(closed)return;this.anchor=anchor;updatePopupWidth();popup.showAsDropDown(anchor,horizontalOffset(popup.getWidth()),anchorOffset(),Gravity.LEFT);load();}
    public void close(){finishClose();popup.dismiss();}
    private void finishClose(){cancelRowAnimation();scrollbar.setEnabled(false);closed=true;loading=false;progress.setVisibility(View.GONE);++requestGeneration;pending=null;handler.removeCallbacksAndMessages(null);}
    private void load(){
        if(closed||loading)return;
        final String query=search.getText().toString();if(query.equals(loadedSearch))return;
        if(pending!=null)handler.removeCallbacks(pending);pending=null;
        final long request=++requestGeneration;
        loadedSearch=null;loading=true;progress.setVisibility(View.VISIBLE);candidates.clear();refresh();apply.setEnabled(false);clear.setEnabled(false);retry.setVisibility(View.GONE);showStatus(activity.getString(R.string.database_loading));
        Callback completion=(value,failure)->completeLoad(request,query,value,failure);
        try{listener.load(query,completion);}catch(RuntimeException failure){completion.complete(null,failure);}
    }
    private void completeLoad(long request,String query,DatabaseTableData.FilterValues value,Throwable failure){
        if(closed||request!=requestGeneration||!loading)return;
        loading=false;progress.setVisibility(View.GONE);
        if(!query.equals(search.getText().toString())){load();return;}
        apply.setEnabled(true);clear.setEnabled(canClear);
        if(failure==null&&value==null)failure=new IllegalStateException("未返回字段候选值");
        if(failure==null){
            loadedSearch=query;candidates.clear();
            for(DatabaseTableData.Cell cell:value.values)if(cell.display!=null&&!cell.truncated&&cell.editable)candidates.add(cell.display);
            retry.setVisibility(View.GONE);showStatus("");refresh();
        }else{
            loadedSearch=null;retry.setVisibility(View.VISIBLE);showStatus(failure.getMessage()==null?failure.getClass().getSimpleName():failure.getMessage());updatePopupWidth();
        }
    }
    private void refresh(){
        refresh(null);
    }
    private void refresh(Map<Long,Float> starts){
        int first=list.getFirstVisiblePosition(),top=list.getChildCount()==0?0:list.getChildAt(0).getTop()-list.getPaddingTop();
        cancelRowAnimation();rowStarts=starts;
        valuesAdapter.update();valuesAdapter.notifyDataSetChanged();
        // 稳定 ID 用于标识动画; 视口保留原有像素偏移，
        // Stable IDs identify animations; the viewport retains its old pixel offset
        // 而不是让 AbsListView 同步到刚刚移到顶部的行。
        // rather than letting AbsListView sync to a row that has just moved to the top.
        if(starts!=null&&!starts.isEmpty())list.setSelectionFromTop(first,top);
        content.requestLayout();list.post(this::updateScrollbar);
        apply.setText(activity.getString(R.string.database_column_apply_count,selected.size()+(includeNull.isChecked()?1:0)));
        if(!loading)updatePopupWidth();
    }
    private void toggleManual(){
        boolean expand=manualEntry.getVisibility()!=View.VISIBLE;
        manualEntry.setVisibility(expand?View.VISIBLE:View.GONE);
        manualToggle.setText(expand?R.string.database_column_manual_cancel:R.string.database_column_manual_toggle);
        if(expand)manual.requestFocus();else{manual.setText("");showNote(statusMessage);}
        updatePopupWidth();
    }
    private void showStatus(String message){statusMessage=message;showNote(message);}
    private void showNote(String message){
        note.setText(message==null?"":message);
        feedback.setVisibility(note.getText().length()==0&&retry.getVisibility()!=View.VISIBLE?View.GONE:View.VISIBLE);
    }
    private int valuesRange(){return Math.max(0,list.getAdapter().getCount()*dp(30)+list.getPaddingTop()+list.getPaddingBottom()-list.getHeight());}
    private void updateScrollbar(){
        if(closed)return;
        int range=valuesRange(),offset=0;
        if(list.getChildCount()>0)offset=list.getFirstVisiblePosition()*dp(30)+list.getPaddingTop()-list.getChildAt(0).getTop();
        scrollbar.setPosition(offset,range);
        // 列表很短、没有滚动范围时，也让滚动条完成测量。
        // Keep the overlay measured even when a short list has no scroll range.
        scrollbar.setVisibility(range>0?View.VISIBLE:View.INVISIBLE);
    }
    private void scrollValues(float fraction){
        if(closed)return;
        int offset=Math.round(valuesRange()*Math.max(0f,Math.min(1f,fraction))),rowHeight=dp(30);
        list.smoothScrollBy(0,0);
        list.setSelectionFromTop(offset/rowHeight,-offset%rowHeight);
        // setSelectionFromTop 在 Android 上只请求后续布局。此时读取旧的
        // setSelectionFromTop requests a future layout on Android. Reading the old
        // 首个子项，会把正在拖动的滑块立刻弹回。
        // first child here would immediately snap the dragging thumb backwards.
        scrollbar.setPosition(offset,valuesRange());
    }
    private final class ValuesList extends ListView{
        ValuesList(){super(context());}
        @Override protected void onLayout(boolean changed,int l,int t,int r,int b){
            super.onLayout(changed,l,t,r,b);updateScrollbar();animateRows();
        }
    }
    private Map<Long,Float> captureRows(){
        Map<Long,Float> starts=new LinkedHashMap<>();
        for(int i=0;i<list.getChildCount();i++){
            View row=list.getChildAt(i);Object identity=row.getTag();
            if(identity instanceof Long)starts.put((Long)identity,row.getTop()+row.getTranslationY());
        }
        return starts;
    }
    private void cancelRowAnimation(){
        rowStarts=null;
        if(list==null)return;
        for(int i=0;i<list.getChildCount();i++){
            View row=list.getChildAt(i);row.animate().cancel();row.setTranslationY(0);row.setAlpha(1);
        }
    }
    private void animateRows(){
        Map<Long,Float> starts=rowStarts;rowStarts=null;
        if(closed||starts==null||starts.isEmpty())return;
        for(int i=0;i<list.getChildCount();i++){
            View row=list.getChildAt(i);Float before=starts.get(row.getTag());
            float distance=before==null?dp(6):before-row.getTop();
            if(Math.abs(distance)<.5f)continue;
            row.setTranslationY(distance);if(before==null)row.setAlpha(0);
            row.animate().translationY(0).alpha(1).setDuration(160).setInterpolator(new DecelerateInterpolator()).start();
        }
    }
    private final class BodyScroll extends ScrollView{
        BodyScroll(){super(context());}
        @Override public boolean onInterceptTouchEvent(MotionEvent event){
            return getChildCount()>0&&getChildAt(0).getHeight()>getHeight()-getPaddingTop()-getPaddingBottom()
                    &&super.onInterceptTouchEvent(event);
        }
    }
    /**
     * 短列表自然收缩、长列表滚动时，动作按钮始终可见。
     * Keep actions visible while a short value list shrinks naturally and a long one scrolls.
     */
    private final class PopupContent extends LinearLayout{
        PopupContent(){super(context());}
        @Override protected void onMeasure(int widthSpec,int heightSpec){
            if(valuesViewport==null||bodyScroll==null||actions==null){super.onMeasure(widthSpec,heightSpec);return;}
            valuesViewport.getLayoutParams().height=0;bodyScroll.getLayoutParams().height=ViewGroup.LayoutParams.WRAP_CONTENT;
            super.onMeasure(widthSpec,View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
            int chrome=getMeasuredHeight(),footer=actions.getMeasuredHeight()+getPaddingTop()+getPaddingBottom();
            int maximum=maximumHeight(heightSpec),bodyMaximum=Math.max(0,maximum-footer);
            int desired=list.getAdapter().getCount()*dp(30)+list.getPaddingTop()+list.getPaddingBottom();
            if(loading)desired=Math.max(desired,dp(60));
            int valuesHeight=Math.min(desired,Math.max(dp(36),maximum-chrome));
            valuesViewport.getLayoutParams().height=valuesHeight;
            bodyScroll.getLayoutParams().height=Math.min(bodyMaximum,Math.max(0,chrome-footer)+valuesHeight);
            super.onMeasure(widthSpec,View.MeasureSpec.makeMeasureSpec(maximum,View.MeasureSpec.AT_MOST));
        }
        private int maximumHeight(int heightSpec){
            int maximum=Math.min(dp(420),(int)(activity.getResources().getDisplayMetrics().heightPixels*.65f));
            int mode=View.MeasureSpec.getMode(heightSpec),size=View.MeasureSpec.getSize(heightSpec);
            if(mode!=View.MeasureSpec.UNSPECIFIED)maximum=Math.min(maximum,size);
            if(anchor!=null){
                maximum=Math.min(maximum,Math.max(0,popup.getMaxAvailableHeight(anchor,anchorOffset())));
                android.graphics.Rect visible=new android.graphics.Rect();anchor.getWindowVisibleDisplayFrame(visible);
                if(visible.height()>0){int[] position=new int[2];anchor.getLocationOnScreen(position);
                    int above=position[1]-visible.top-dp(4),below=visible.bottom-position[1]-Math.round(anchor.getHeight()*anchorScale)-dp(4);
                    maximum=Math.min(maximum,Math.max(0,Math.max(above,below)));
                }
            }
            return Math.max(0,maximum);
        }
    }
    private List<String> visible(){
        LinkedHashSet<String> all=new LinkedHashSet<>();all.addAll(selected);all.addAll(candidates);return new ArrayList<>(all);
    }
    private final class ValuesAdapter extends BaseAdapter{
        private final Map<String,Long> ids=new LinkedHashMap<>();
        private List<String> rows=new ArrayList<>();
        private long nextId=1;
        void update(){rows=visible();for(String value:rows)if(!ids.containsKey(value))ids.put(value,nextId++);}
        public boolean hasStableIds(){return true;}
        public int getViewTypeCount(){return 2;}
        public int getItemViewType(int p){return p==0?0:1;}
        public int getCount(){return rows.size()+1;}public Object getItem(int p){return p==0?null:rows.get(p-1);}public long getItemId(int p){return p==0?0:ids.get(rows.get(p-1));}
        public View getView(int p,View recycled,ViewGroup parent){
            if(p==0){includeNull.setTag(0L);return includeNull;}
            String value=rows.get(p-1);CheckBox row=recycled instanceof CheckBox&&recycled!=includeNull?(CheckBox)recycled:choice();
            row.setOnCheckedChangeListener(null);row.animate().cancel();row.setTranslationY(0);row.setAlpha(1);
            row.setTag(getItemId(p));
            row.setText(value.isEmpty()?activity.getString(R.string.database_column_empty_string):value);row.setChecked(selected.contains(value));
            row.setOnCheckedChangeListener((v,checked)->{
                if(closed||checked==selected.contains(value))return;
                Map<Long,Float> starts=captureRows();
                if(checked)selected.add(value);else selected.remove(value);refresh(starts);
            });
            return row;
        }
    }
    private CheckBox choice(){
        CheckBox row=new CheckBox(context());row.setTextSize(12);row.setSingleLine(true);row.setEllipsize(android.text.TextUtils.TruncateAt.END);
        row.setMinHeight(0);row.setMinimumHeight(0);row.setMinWidth(0);row.setMinimumWidth(0);
        row.setPadding(dp(7),0,dp(8),0);row.setCompoundDrawablePadding(dp(7));
        row.setTextColor(color(R.color.database_table_text,R.color.database_table_text_dark));
        CompactChoiceStyle.apply(row,dark);
        row.setBackground(new CandidateRipple(dark?0x28ffffff:0x18000000));
        row.setLayoutParams(new android.widget.AbsListView.LayoutParams(-1,dp(30)));return row;
    }
    /**
     * CompoundButton 在绘制时把普通背景热区收窄到它的小指示器。
     * CompoundButton narrows a normal background hotspot to its small indicator while drawing.
     */
    private static final class CandidateRipple extends RippleDrawable{
        CandidateRipple(int color){super(ColorStateList.valueOf(color),fill(0x00000000),fill(0xffffffff));}
        private static GradientDrawable fill(int color){GradientDrawable value=new GradientDrawable();value.setColor(color);return value;}
        @Override public void setHotspotBounds(int left,int top,int right,int bottom){
            android.graphics.Rect bounds=getBounds();super.setHotspotBounds(bounds.left,bounds.top,bounds.right,bounds.bottom);
        }
        @Override protected void onBoundsChange(android.graphics.Rect bounds){
            super.onBoundsChange(bounds);super.setHotspotBounds(bounds.left,bounds.top,bounds.right,bounds.bottom);
        }
    }
    private void updatePopupWidth(){
        if(popup==null||closed)return;
        int maximum=Math.max(1,Math.min(dp(360),availableWidth()-dp(24)));
        int desired=dp(240);
        desired=Math.max(desired,Math.min(dp(280),textWidth(title,column.name)+textWidth(type,column.type))+dp(30));
        desired=Math.max(desired,textWidth(search,activity.getString(R.string.database_column_search))+dp(48));
        desired=Math.max(desired,textWidth(clear,clear.getText().toString())+textWidth(apply,apply.getText().toString())+dp(72));
        desired=Math.max(desired,textWidth(manualToggle,manualToggle.getText().toString())+dp(36));
        for(String value:visible())desired=Math.max(desired,Math.min(dp(280),textWidth(includeNull,value.isEmpty()?activity.getString(R.string.database_column_empty_string):value))+dp(62));
        int width=Math.min(maximum,desired);
        if(popup.isShowing())popup.update(anchor,horizontalOffset(width),anchorOffset(),width,-1);
        else if(popup.getWidth()!=width)popup.setWidth(width);
    }
    private int availableWidth(){
        android.graphics.Rect frame=visibleFrame();return Math.max(1,frame.right-frame.left);
    }
    private android.graphics.Rect visibleFrame(){
        android.graphics.Rect frame=new android.graphics.Rect();
        if(anchor!=null)anchor.getWindowVisibleDisplayFrame(frame);
        if(frame.right<=frame.left){frame.left=0;frame.right=activity.getResources().getDisplayMetrics().widthPixels;}
        return frame;
    }
    private int horizontalOffset(int width){
        android.graphics.Rect frame=visibleFrame();int[] location=new int[2];anchor.getLocationOnScreen(location);
        int minimum=frame.left+dp(10),maximum=Math.max(minimum,frame.right-dp(10)-width);
        return Math.max(minimum,Math.min(maximum,location[0]))-location[0];
    }
    private static int textWidth(TextView view,String value){return (int)Math.ceil(view.getPaint().measureText(value==null?"":value));}
    private EditText input(int hint){EditText input=new EditText(context());input.setSingleLine(true);input.setSaveEnabled(false);input.setTextSize(12);input.setHint(hint);input.setMinHeight(dp(34));input.setMinimumHeight(dp(34));input.setPadding(dp(8),dp(4),dp(8),dp(4));input.setBackground(null);input.setTextColor(color(R.color.database_table_text,R.color.database_table_text_dark));input.setHintTextColor(muted());input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(DatabaseEngine.MAX_CELL_CHARS)});return input;}
    private Button button(int id,Runnable action){Button button=new Button(context());button.setStateListAnimator(null);button.setElevation(0f);button.setTranslationZ(0f);button.setText(id);button.setTextSize(12);button.setAllCaps(false);button.setMinHeight(0);button.setMinimumHeight(0);button.setMinWidth(0);button.setMinimumWidth(0);button.setPadding(dp(10),0,dp(10),0);button.setTextColor(color(R.color.database_table_text,R.color.database_table_text_dark));button.setBackground(actionBackground(0x00000000));button.setOnClickListener(v->{if(!closed)action.run();});return button;}
    private TextView text(String value,int size){TextView text=new TextView(context());text.setText(value);text.setTextSize(size);text.setTextColor(color(R.color.database_table_text,R.color.database_table_text_dark));text.setGravity(Gravity.CENTER_VERTICAL);return text;}
    private GradientDrawable shape(int fill,boolean border){GradientDrawable shape=new GradientDrawable();shape.setColor(fill);shape.setCornerRadius(dp(8));if(border)shape.setStroke(dp(1),color(R.color.database_table_border,R.color.database_table_border_dark));return shape;}
    private RippleDrawable actionBackground(int fill){return new RippleDrawable(ColorStateList.valueOf(dark?0x28ffffff:0x18000000),shape(fill,false),shape(0xffffffff,false));}
    private void divider(LinearLayout content){View line=new View(context());line.setBackgroundColor(color(R.color.database_table_border,R.color.database_table_border_dark));content.addView(line,new LinearLayout.LayoutParams(-1,dp(1)));}
    private int muted(){return color(R.color.database_table_muted,R.color.database_table_muted_dark);}
    private int accent(){return color(R.color.database_table_cell_focus,R.color.database_table_cell_focus_dark);}
    private Context context(){return new ContextThemeWrapper(activity,dark?R.style.AppThemeDark:R.style.AppTheme);}
    private int dp(int n){return (int)(n*activity.getResources().getDisplayMetrics().density+.5f);}
    private int color(int light,int night){return activity.getResources().getColor(dark?night:light);}
}
