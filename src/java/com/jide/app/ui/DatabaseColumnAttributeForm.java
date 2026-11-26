package com.jide.app.ui;

import android.app.Activity;
import android.content.Context;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.jide.app.R;
import com.jide.app.database.DatabaseTableStructure;
import java.util.ArrayList;

final class DatabaseColumnAttributeForm {
    private final Activity activity;
    private final boolean dark;
    final DatabaseTableStructure opened;
    final EditText defaults,onUpdate,comment,charset,collation;
    private String suffix;
    final CheckBox autoIncrement,nullable;
    final TextView problem;
    boolean updating;
    final java.util.Map<String,String> pendingProblems=new java.util.LinkedHashMap<>();
    final java.util.Map<String,String> pendingValues=new java.util.LinkedHashMap<>();
    DatabaseColumnAttributeForm(Activity activity,boolean dark,LinearLayout box,DatabaseTableStructure opened,String initial){
        this(activity,dark,box,opened,initial,null);
    }
    DatabaseColumnAttributeForm(Activity activity,boolean dark,LinearLayout box,DatabaseTableStructure opened,String initial,CheckBox extraFlag){
        this.activity=activity;this.dark=dark;this.opened=opened;this.suffix=initial;
        defaults=input(box,R.string.database_structure_default,"");
        defaults.setHint(R.string.database_structure_default_expression_hint);
        onUpdate=input(box,R.string.database_structure_on_update,"");
        onUpdate.setHint(R.string.database_structure_on_update_hint);
        comment=input(box,R.string.database_structure_comment,"");
        charset=input(box,R.string.database_structure_charset,"");
        collation=input(box,R.string.database_structure_collation,"");
        LinearLayout flags=new LinearLayout(context());flags.setGravity(Gravity.CENTER_VERTICAL);
        autoIncrement=new CheckBox(context());autoIncrement.setText(R.string.database_structure_auto_increment);
        nullable=new CheckBox(context());nullable.setText(R.string.database_structure_nullable);
        flags.addView(autoIncrement,extraFlag==null?new LinearLayout.LayoutParams(0,-2,1):new LinearLayout.LayoutParams(-2,-2));
        LinearLayout.LayoutParams nullableParams=new LinearLayout.LayoutParams(-2,-2);nullableParams.leftMargin=dp(12);
        flags.addView(nullable,nullableParams);
        LinearLayout.LayoutParams flagsParams=new LinearLayout.LayoutParams(-1,-2);flagsParams.topMargin=dp(8);
        if(extraFlag==null)box.addView(flags,flagsParams);
        else{
            LinearLayout.LayoutParams extraParams=new LinearLayout.LayoutParams(-2,-2);extraParams.leftMargin=dp(12);
            flags.addView(extraFlag,extraParams);
            HorizontalScrollView options=new HorizontalScrollView(context());options.setFillViewport(true);
            options.addView(flags,new FrameLayout.LayoutParams(-2,-2));box.addView(options,flagsParams);
        }
        problem=text("",12);box.addView(problem);
        syncCommon();
        watch(defaults,()->update("DEFAULT",defaults.getText().toString()));
        watch(onUpdate,()->update("ON UPDATE",onUpdate.getText().toString()));
        watch(comment,()->update("COMMENT",comment.getText().toString()));
        watch(charset,()->update("CHARACTER SET",charset.getText().toString().trim()));
        watch(collation,()->update("COLLATE",collation.getText().toString().trim()));
        autoIncrement.setOnCheckedChangeListener((button,checked)->update("AUTO_INCREMENT",Boolean.toString(checked)));
        nullable.setOnCheckedChangeListener((button,checked)->update("NULLABLE",Boolean.toString(checked)));
    }
    void watch(EditText input,Runnable action){input.addTextChangedListener(new TextWatcher(){
        public void beforeTextChanged(CharSequence s,int start,int count,int after){}
        public void onTextChanged(CharSequence s,int start,int before,int count){}
        public void afterTextChanged(Editable value){if(!updating)action.run();}
    });}
    void update(String property,String value){
        if(updating)return;
        pendingValues.put(property,value);applyPending();
    }
    void applyPending(){
        // 依赖型的编辑可能在另一个控件变化后才变合法, 例如
        // DEFAULT NULL -> 取消勾选 nullable -> DEFAULT 0。只重试显式的草稿值。
        // A dependent edit can become valid after another control changes, e.g.
        // DEFAULT NULL -> uncheck nullable -> DEFAULT 0. Retry only explicit drafts.
        boolean progress;
        do{
            progress=false;
            for(String property:new ArrayList<>(pendingValues.keySet())){
                try{
                    suffix=opened.columnAttributes(suffix).with(property,pendingValues.get(property));
                    pendingValues.remove(property);pendingProblems.remove(property);progress=true;
                }catch(IllegalArgumentException invalid){pendingProblems.put(property,error(invalid));}
            }
        }while(progress&&!pendingValues.isEmpty());
        showProblem();
    }
    void syncCommon(){
        try{
            DatabaseTableStructure.ColumnAttributes value=opened.columnAttributes(suffix);
            updating=true;
            defaults.setText(value.defaultExpression);onUpdate.setText(value.onUpdate);comment.setText(value.comment);
            charset.setText(value.characterSet);collation.setText(value.collation);
            nullable.setChecked(value.nullable);autoIncrement.setChecked(value.autoIncrement);
            problem.setText("");
        }catch(IllegalArgumentException invalid){problem.setText(error(invalid));}
        finally{updating=false;}
    }
    void showProblem(){problem.setText(pendingProblems.isEmpty()?"":pendingProblems.values().iterator().next());}
    String value(){
        applyPending();
        if(!pendingProblems.isEmpty())throw new IllegalArgumentException(pendingProblems.values().iterator().next());
        return opened.columnAttributes(suffix).sql;
    }
    private EditText input(LinearLayout box,int label,String value){
        LinearLayout line=new LinearLayout(context());line.setGravity(Gravity.CENTER_VERTICAL);line.setMinimumHeight(dp(36));
        TextView title=text(activity.getString(label),12);title.setMinHeight(dp(32));line.addView(title,new LinearLayout.LayoutParams(dp(70),-2));
        EditText input=new EditText(context());input.setSingleLine(true);input.setSaveEnabled(false);input.setText(value);input.setTextSize(12);
        input.setIncludeFontPadding(true);input.setGravity(Gravity.CENTER_VERTICAL|Gravity.START);input.setPadding(dp(8),dp(4),dp(8),dp(4));input.setMinHeight(dp(34));input.setMinimumHeight(dp(34));
        line.addView(input,new LinearLayout.LayoutParams(0,-2,1));
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);params.topMargin=box.getChildCount()==0?0:dp(8);
        box.addView(line,params);return input;
    }
    private TextView text(String value,int size){TextView t=new TextView(context());t.setText(value);t.setTextSize(size);t.setGravity(Gravity.CENTER_VERTICAL);return t;}
    private Context context(){return AppDialogs.context(activity,dark);}
    private int dp(int n){return (int)(n*activity.getResources().getDisplayMetrics().density+.5f);}
    private static String error(Throwable t){return t.getMessage()==null?t.getClass().getSimpleName():t.getMessage();}
}
