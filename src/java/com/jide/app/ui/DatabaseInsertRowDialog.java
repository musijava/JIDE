package com.jide.app.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.AttributeSet;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.jide.app.R;
import com.jide.app.database.DatabaseEngine;
import com.jide.app.database.DatabaseTableData;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class DatabaseInsertRowDialog {
    public interface Listener { void stage(Map<String,String> values,Set<String> nullColumns); }
    private enum Mode { AUTO, DEFAULT, NULL, VALUE }
    private final Activity activity;
    private final boolean dark;
    private final Context context;
    private final AlertDialog dialog;
    private final TextView error;
    private final Button stage;
    private final List<Field> fields=new ArrayList<>();
    private final Listener listener;
    private boolean confirmed;

    public DatabaseInsertRowDialog(Activity activity,boolean dark,List<DatabaseEngine.Column> columns,Listener listener){
        this(activity,dark,columns,null,null,listener);
    }
    public DatabaseInsertRowDialog(Activity activity,boolean dark,List<DatabaseEngine.Column> columns,
            Map<String,String> initialValues,Set<String> initialNullColumns,Listener listener){
        this.activity=activity;this.dark=dark;this.listener=listener;
        context=AppDialogs.context(activity,dark);
        View content=LayoutInflater.from(context).inflate(R.layout.dialog_database_insert_row,null,false);
        TextView title=(TextView)content.findViewById(R.id.database_insert_title);title.setTextColor(text());
        if(initialValues!=null)title.setText(R.string.database_insert_edit_title);
        content.findViewById(R.id.database_insert_divider).setBackgroundColor(border());
        error=(TextView)content.findViewById(R.id.database_insert_error);
        error.setTextColor(color(R.color.project_error_red,R.color.project_error_red_dark));
        LinearLayout list=(LinearLayout)content.findViewById(R.id.database_insert_fields);
        for(DatabaseEngine.Column column:columns){
            Field field=new Field(column);fields.add(field);list.addView(field.row,new LinearLayout.LayoutParams(-1,-2));
            if(column.editable&&initialNullColumns!=null&&initialNullColumns.contains(column.name)&&column.nullable)field.select(Mode.NULL);
            else if(column.editable&&initialValues!=null&&initialValues.containsKey(column.name)){
                String value=initialValues.get(column.name);
                if(value==null&&column.nullable)field.select(Mode.NULL);
                else{field.input.setText(value==null?"":value);field.select(Mode.VALUE);}
            }
            field.omitted=initialValues!=null&&!initialValues.containsKey(column.name)
                    &&(initialNullColumns==null||!initialNullColumns.contains(column.name));
            field.modified=false;
        }
        FieldsScrollView scroll=(FieldsScrollView)content.findViewById(R.id.database_insert_scroll);
        scroll.maximumHeight=Math.max(dp(80),activity.getResources().getDisplayMetrics().heightPixels-dp(180));
        DatabaseTableScrollBar scrollbar=(DatabaseTableScrollBar)content.findViewById(R.id.database_insert_scrollbar);
        scrollbar.setColors(border(),muted(),accent());
        scroll.bindScrollBar(scrollbar,columns.size()>5,dp(14));
        Button cancel=(Button)content.findViewById(R.id.database_insert_cancel);cancel.setTextColor(text());cancel.setBackground(button(surface(),border()));
        stage=(Button)content.findViewById(R.id.database_insert_stage);stage.setTextColor(0xffffffff);stage.setBackground(button(accent(),accent()));
        dialog=AppDialogs.builder(context).setView(content).create();
        cancel.setOnClickListener(v->dialog.dismiss());stage.setOnClickListener(v->confirm());
        AppDialogs.prepare(dialog,activity,dark,600);content.requestFocus();
    }
    public void show(){if(!activity.isFinishing()&&!activity.isDestroyed())dialog.show();}
    public void close(){dialog.dismiss();}

    private void confirm(){
        if(confirmed||!dialog.isShowing()||activity.isFinishing()||activity.isDestroyed())return;
        Map<String,String> values=new LinkedHashMap<>();Set<String> nullColumns=new LinkedHashSet<>();
        try{
            for(Field field:fields){
                DatabaseEngine.Column column=field.column;
                if(!column.editable){if(column.requiredForInsert)throw new IllegalArgumentException(column.name+"："+column.readOnlyReason);continue;}
                if(field.omitted&&!field.modified)continue;
                if(column.requiredForInsert&&field.mode==Mode.VALUE&&!field.valueChosen&&field.input.length()==0){field.input.requestFocus();throw new IllegalArgumentException(activity.getString(R.string.database_insert_required_error,column.name));}
                if(field.mode==Mode.VALUE){String value=field.input.getText().toString();DatabaseTableData.parse(column,value,false);values.put(column.name,value);}
                else if(field.mode==Mode.NULL){DatabaseTableData.parse(column,null,true);nullColumns.add(column.name);}
            }
            listener.stage(values,nullColumns);confirmed=true;stage.setEnabled(false);dialog.dismiss();
        }catch(IllegalArgumentException invalid){error.setText(invalid.getMessage()==null?invalid.toString():invalid.getMessage());error.setVisibility(View.VISIBLE);}
    }
    public static final class FieldsViewport extends FrameLayout {
        public FieldsViewport(Context context,AttributeSet attributes){super(context,attributes);}
        @Override protected void onMeasure(int widthSpec,int heightSpec){
            View scroll=getChildAt(0);
            measureChildWithMargins(scroll,widthSpec,0,heightSpec,0);
            FrameLayout.LayoutParams params=(FrameLayout.LayoutParams)scroll.getLayoutParams();
            int width=scroll.getMeasuredWidth()+getPaddingLeft()+getPaddingRight()+params.leftMargin+params.rightMargin;
            int height=scroll.getMeasuredHeight()+getPaddingTop()+getPaddingBottom()+params.topMargin+params.bottomMargin;
            setMeasuredDimension(resolveSize(width,widthSpec),resolveSize(height,heightSpec));
            for(int i=1;i<getChildCount();i++){
                View overlay=getChildAt(i);if(overlay.getVisibility()==View.GONE)continue;
                measureChildWithMargins(overlay,MeasureSpec.makeMeasureSpec(getMeasuredWidth(),MeasureSpec.EXACTLY),0,
                        MeasureSpec.makeMeasureSpec(getMeasuredHeight(),MeasureSpec.EXACTLY),0);
            }
        }
    }
    public static final class FieldsScrollView extends ScrollView {
        private int maximumHeight=Integer.MAX_VALUE;
        private DatabaseTableScrollBar scrollbar;
        private boolean scrollableFields;
        public FieldsScrollView(Context context,AttributeSet attributes){super(context,attributes);}
        void bindScrollBar(DatabaseTableScrollBar bar,boolean scrollable,int railWidth){
            scrollbar=bar;scrollableFields=scrollable;setVerticalScrollBarEnabled(false);
            FrameLayout.LayoutParams params=(FrameLayout.LayoutParams)getLayoutParams();
            params.setMarginEnd(scrollable?railWidth:0);setLayoutParams(params);
            scrollbar.setVisibility(scrollable?View.INVISIBLE:View.GONE);
            scrollbar.setListener(fraction->{
                // 在滑块接管该滚动位置前先停止原生 fling。
                // Stop a native fling before the thumb takes ownership of this scroll position.
                smoothScrollBy(0,0);scrollTo(0,Math.round(fraction*scrollRange()));syncScrollBar();
            });
        }
        private int scrollRange(){return getChildCount()==0?0:Math.max(0,getChildAt(0).getHeight()-(getHeight()-getPaddingTop()-getPaddingBottom()));}
        private void syncScrollBar(){
            if(scrollbar==null)return;
            int range=scrollableFields?scrollRange():0;
            scrollbar.setPosition(getScrollY(),range);
            int visibility=scrollableFields?(range>0?View.VISIBLE:View.INVISIBLE):View.GONE;
            if(scrollbar.getVisibility()!=visibility)scrollbar.setVisibility(visibility);
        }
        @Override protected void onLayout(boolean changed,int left,int top,int right,int bottom){super.onLayout(changed,left,top,right,bottom);syncScrollBar();}
        @Override protected void onScrollChanged(int x,int y,int oldX,int oldY){super.onScrollChanged(x,y,oldX,oldY);syncScrollBar();}
        @Override protected void onMeasure(int widthSpec,int heightSpec){
            super.onMeasure(widthSpec,heightSpec);
            if(getChildCount()==0||!(getChildAt(0) instanceof LinearLayout))return;
            LinearLayout list=(LinearLayout)getChildAt(0);
            int height=getPaddingTop()+getPaddingBottom()+list.getPaddingTop()+list.getPaddingBottom();
            for(int i=0;i<Math.min(5,list.getChildCount());i++){
                View row=list.getChildAt(i);height+=row.getMeasuredHeight();
                if(row.getLayoutParams() instanceof LinearLayout.LayoutParams){LinearLayout.LayoutParams params=(LinearLayout.LayoutParams)row.getLayoutParams();height+=params.topMargin+params.bottomMargin;}
            }
            int limit=Math.min(maximumHeight,height);
            if(MeasureSpec.getMode(heightSpec)!=MeasureSpec.UNSPECIFIED)limit=Math.min(limit,MeasureSpec.getSize(heightSpec));
            if(getMeasuredHeight()>limit)super.onMeasure(widthSpec,MeasureSpec.makeMeasureSpec(limit,MeasureSpec.AT_MOST));
        }
    }
    private final class Field {
        final DatabaseEngine.Column column;
        final LinearLayout row;
        final EditText input;
        final TextView defaultChoice,nullChoice,valueChoice,valuePreview;
        Mode mode;
        boolean valueChosen,omitted,modified;
        Field(DatabaseEngine.Column column){
            this.column=column;mode=column.hasDefault?Mode.DEFAULT:column.autoIncrement||column.generated?Mode.AUTO:column.nullable?Mode.NULL:Mode.VALUE;
            row=new LinearLayout(context);row.setOrientation(LinearLayout.VERTICAL);row.setPadding(0,dp(2),0,dp(5));
            LinearLayout heading=new LinearLayout(context);heading.setGravity(Gravity.CENTER_VERTICAL);
            TextView name=label(column.name+(column.requiredForInsert?" *":""),12);name.setTypeface(Typeface.MONOSPACE,Typeface.BOLD);name.setSingleLine(true);name.setEllipsize(TextUtils.TruncateAt.END);
            heading.addView(name,new LinearLayout.LayoutParams(0,dp(22),1));
            TextView type=label(column.type+(column.primaryKey?" · PK":""),11);type.setTextColor(muted());type.setSingleLine(true);type.setEllipsize(TextUtils.TruncateAt.END);type.setMaxWidth(dp(150));type.setPadding(dp(8),0,0,0);heading.addView(type,new LinearLayout.LayoutParams(-2,dp(22)));row.addView(heading);
            TextView metadata=label(metadata(column),10);metadata.setTextColor(column.requiredForInsert?accent():muted());metadata.setSingleLine(true);metadata.setEllipsize(TextUtils.TruncateAt.END);row.addView(metadata,new LinearLayout.LayoutParams(-1,dp(18)));
            LinearLayout editor=new LinearLayout(context);editor.setGravity(Gravity.CENTER_VERTICAL);editor.setMinimumHeight(dp(34));
            defaultChoice=choice(column.hasDefault?"DEFAULT":activity.getString(R.string.database_insert_auto_choice),()->select(column.hasDefault?Mode.DEFAULT:Mode.AUTO));nullChoice=choice("NULL",()->select(Mode.NULL));valueChoice=choice(activity.getString(R.string.database_insert_value),()->select(Mode.VALUE));
            defaultChoice.setVisibility(column.editable&&(column.hasDefault||column.autoIncrement)?View.VISIBLE:View.GONE);nullChoice.setVisibility(column.editable&&column.nullable?View.VISIBLE:View.GONE);valueChoice.setVisibility(column.editable?View.VISIBLE:View.GONE);
            boolean hasChoice=false;
            for(TextView choice:new TextView[]{defaultChoice,nullChoice,valueChoice}){
                LinearLayout.LayoutParams choiceParams=new LinearLayout.LayoutParams(choice==defaultChoice?dp(column.hasDefault?60:42):choice==nullChoice?dp(42):dp(32),dp(28));
                if(choice.getVisibility()==View.VISIBLE){if(hasChoice)choiceParams.leftMargin=dp(6);hasChoice=true;}
                editor.addView(choice,choiceParams);
            }
            input=new EditText(context);input.setTextSize(12);input.setTextColor(text());input.setHintTextColor(muted());input.setSingleLine(true);input.setSaveEnabled(false);input.setTypeface(Typeface.MONOSPACE);input.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);input.setPadding(dp(8),dp(4),dp(8),dp(4));input.setIncludeFontPadding(true);input.setGravity(Gravity.CENTER_VERTICAL|Gravity.START);input.setMinHeight(dp(34));input.setMinimumHeight(dp(34));
            input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(DatabaseEngine.MAX_CELL_CHARS)});input.setContentDescription(activity.getString(R.string.database_insert_input,column.name));
            LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(0,-2,1);params.leftMargin=dp(6);editor.addView(input,params);
            valuePreview=label("",12);valuePreview.setSingleLine(true);valuePreview.setEllipsize(TextUtils.TruncateAt.END);valuePreview.setTextColor(muted());valuePreview.setPadding(dp(8),dp(4),dp(8),dp(4));valuePreview.setIncludeFontPadding(true);valuePreview.setMinHeight(dp(34));valuePreview.setBackground(shape(surface(),border(),3));LinearLayout.LayoutParams previewParams=new LinearLayout.LayoutParams(0,-2,1);previewParams.leftMargin=dp(6);editor.addView(valuePreview,previewParams);LinearLayout.LayoutParams editorParams=new LinearLayout.LayoutParams(-1,-2);editorParams.topMargin=dp(4);row.addView(editor,editorParams);
            input.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int start,int count,int after){}public void onTextChanged(CharSequence s,int start,int before,int count){if(column.editable){mode=Mode.VALUE;valueChosen=true;modified=true;update();clearError();}}public void afterTextChanged(Editable value){}});
            View line=new View(context);line.setBackgroundColor(border());LinearLayout.LayoutParams divider=new LinearLayout.LayoutParams(-1,Math.max(1,dp(1)));divider.topMargin=dp(7);row.addView(line,divider);update();
        }
        void select(Mode value){
            if(!column.editable||value==Mode.NULL&&!column.nullable||value==Mode.DEFAULT&&!column.hasDefault||value==Mode.AUTO&&(!column.autoIncrement||column.hasDefault))return;
            mode=value;modified=true;if(value==Mode.VALUE)valueChosen=true;update();clearError();if(value==Mode.VALUE)input.requestFocus();
        }
        void update(){
            for(TextView choice:new TextView[]{defaultChoice,nullChoice,valueChoice}){boolean selected=choice==defaultChoice&&(mode==Mode.DEFAULT||mode==Mode.AUTO)||choice==nullChoice&&mode==Mode.NULL||choice==valueChoice&&mode==Mode.VALUE;choice.setTextColor(selected?accent():muted());choice.setBackground(button(selected?color(R.color.database_table_header,R.color.database_table_header_dark):surface(),selected?accent():border()));}
            boolean editable=column.editable&&mode==Mode.VALUE;input.setEnabled(editable);input.setVisibility(editable?View.VISIBLE:View.GONE);input.setBackgroundResource(dark?R.drawable.bg_app_dialog_input_dark:R.drawable.bg_app_dialog_input);valuePreview.setVisibility(editable?View.GONE:View.VISIBLE);
            input.setHint(column.requiredForInsert?activity.getString(R.string.database_insert_required):activity.getString(R.string.database_insert_input,column.name));
            valuePreview.setText(!column.editable?activity.getString(column.generated?R.string.database_insert_generated:R.string.database_insert_preview):mode==Mode.NULL?"NULL":column.hasDefault?(column.defaultValue.isEmpty()?"\"\"":column.defaultValue):column.autoIncrement?"AUTO_INCREMENT":"DEFAULT");
        }
    }
    private String metadata(DatabaseEngine.Column column){
        String nullable=activity.getString(!column.nullabilityKnown?R.string.database_insert_unknown_null:column.nullable?R.string.database_insert_nullable:R.string.database_insert_not_null);
        String value=column.generated?activity.getString(R.string.database_insert_generated):column.autoIncrement?activity.getString(R.string.database_insert_auto):column.hasDefault?activity.getString(R.string.database_insert_default,column.defaultValue.isEmpty()?activity.getString(R.string.database_insert_empty_default):column.defaultValue):activity.getString(R.string.database_insert_no_default);
        return nullable+" · "+value+(column.requiredForInsert?" · "+activity.getString(R.string.database_insert_required):"");
    }
    private void clearError(){error.setVisibility(View.GONE);}
    private TextView label(String value,int size){TextView view=new TextView(context);view.setText(value);view.setTextSize(size);view.setGravity(Gravity.CENTER_VERTICAL);view.setTextColor(text());return view;}
    private TextView choice(String value,Runnable selected){TextView view=label(value,10);view.setGravity(Gravity.CENTER);view.setOnClickListener(v->selected.run());return view;}
    private RippleDrawable button(int fill,int stroke){return new RippleDrawable(ColorStateList.valueOf(dark?0x28ffffff:0x18000000),shape(fill,stroke,8),shape(0xffffffff,0xffffffff,8));}
    private GradientDrawable shape(int fill,int stroke,int radius){GradientDrawable result=new GradientDrawable();result.setColor(fill);result.setCornerRadius(dp(radius));result.setStroke(Math.max(1,dp(1)),stroke);return result;}
    private int text(){return color(R.color.database_table_text,R.color.database_table_text_dark);}
    private int muted(){return color(R.color.database_table_muted,R.color.database_table_muted_dark);}
    private int surface(){return color(R.color.database_table_surface,R.color.database_table_surface_dark);}
    private int border(){return color(R.color.database_table_border,R.color.database_table_border_dark);}
    private int accent(){return color(R.color.database_table_cell_focus,R.color.database_table_cell_focus_dark);}
    private int color(int light,int night){return activity.getResources().getColor(dark?night:light);}
    private int dp(int value){return Math.round(value*activity.getResources().getDisplayMetrics().density);}
}
