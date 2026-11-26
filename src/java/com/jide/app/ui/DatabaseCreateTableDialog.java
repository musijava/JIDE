package com.jide.app.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.Paint;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import com.jide.app.R;
import com.jide.app.database.DatabaseEngine;
import com.jide.app.database.DatabaseTableDefinition;
import java.util.ArrayList;
import java.util.List;

public final class DatabaseCreateTableDialog {
    public interface Callback { void complete(DatabaseEngine.Table table,Throwable failure); }
    public interface Listener { void create(DatabaseTableDefinition definition,Callback callback);void onDismiss(); }
    private final Activity activity;
    private final boolean dark;
    private final String schema;
    private final Listener listener;
    private final AlertDialog dialog;
    private final EditText name;
    private final TextView status;
    private final ListView rows;
    private final LinearLayout heading,gridColumns;
    private final TextView columnsTitle;
    private final DatabaseResultScrollbars scrollbars;
    private final ImageButton add;
    private final int[] columnWidths=new int[6];
    private final int[] columnLabels={R.string.database_structure_name,R.string.database_structure_type,R.string.database_create_nullable,R.string.database_structure_default,R.string.database_create_primary,R.string.database_create_increment};
    private int selected=0;
    private final List<DatabaseTableDefinition.Field> fields=new ArrayList<>();
    private final List<AlertDialog> children=new ArrayList<>();
    private boolean closed,busy,unknownResult;
    private int revision;
    private long createRequest;

    public DatabaseCreateTableDialog(Activity activity,boolean dark,String schema,Listener listener){
        this.activity=activity;this.dark=dark;this.schema=schema;this.listener=listener;
        LinearLayout content=new LinearLayout(context());content.setOrientation(LinearLayout.VERTICAL);content.setPadding(dp(12),dp(4),dp(12),dp(4));content.setBackgroundColor(color(R.color.database_table_surface,R.color.database_table_surface_dark));
        TextView owner=text(schema,11,false);owner.setTextColor(color(R.color.database_table_muted,R.color.database_table_muted_dark));content.addView(owner,new LinearLayout.LayoutParams(-1,dp(22)));
        name=input(content,R.string.database_table_create_name,"");
        LinearLayout tools=new LinearLayout(context());tools.setGravity(Gravity.CENTER_VERTICAL);tools.setPadding(0,dp(6),0,dp(2));
        columnsTitle=text("",12,true);tools.addView(columnsTitle,new LinearLayout.LayoutParams(0,dp(32),1));
        add=action(tools,R.drawable.ic_database_table_add,R.string.database_structure_add);
        content.addView(tools);
        FrameLayout grid=new FrameLayout(context());grid.setBackground(border(color(R.color.database_table_surface,R.color.database_table_surface_dark)));
        DatabaseResultScrollView scroll=new DatabaseResultScrollView(context(),null);scroll.setFillViewport(true);scroll.setPadding(0,0,dp(12),0);scroll.setClipToPadding(false);
        gridColumns=new LinearLayout(context());gridColumns.setOrientation(LinearLayout.VERTICAL);
        heading=new LinearLayout(context());heading.setBackgroundColor(color(R.color.database_table_toolbar,R.color.database_table_toolbar_dark));
        for(int label:columnLabels){TextView cell=text(activity.getString(label),11,true);cell.setPadding(dp(8),0,dp(8),0);heading.addView(cell,new LinearLayout.LayoutParams(dp(80),dp(26)));}
        gridColumns.addView(heading,new LinearLayout.LayoutParams(-1,dp(26)));
        rows=new ListView(context());rows.setDivider(new ColorDrawable(color(R.color.database_table_border,R.color.database_table_border_dark)));rows.setDividerHeight(dp(1));rows.setPadding(0,0,0,dp(12));rows.setClipToPadding(false);rows.setAdapter(new FieldsAdapter());
        gridColumns.addView(rows,new LinearLayout.LayoutParams(-1,0,1));scroll.addView(gridColumns,new ViewGroup.LayoutParams(-2,-1));grid.addView(scroll,new FrameLayout.LayoutParams(-1,-1));
        scrollbars=new DatabaseResultScrollbars(context(),null);scrollbars.setAlwaysVisible(true);scrollbars.setTheme(dark);scrollbars.bind(scroll,rows);grid.addView(scrollbars,new FrameLayout.LayoutParams(-1,-1));
        content.addView(grid,new LinearLayout.LayoutParams(-1,Math.min(dp(216),activity.getResources().getDisplayMetrics().heightPixels/3)));
        status=text(activity.getString(R.string.database_create_edit_hint),11,false);status.setPadding(0,dp(6),0,dp(2));content.addView(status);
        dialog=AppDialogs.builder(context()).setTitle(R.string.database_table_create).setView(content).setNegativeButton(R.string.database_cancel,null).setPositiveButton(R.string.database_structure_preview,null).create();
        AppDialogs.prepare(dialog,activity,dark,600);
        fields.add(new DatabaseTableDefinition.Field("id","bigint",false,"",true,true));
        add.setOnClickListener(v->edit(-1));
        name.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){}
            public void afterTextChanged(Editable value){controls();}
        });
        IconButtonStyle.applyTree(content,dark);render();
        dialog.setOnShowListener(d->{
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->preview());
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v->dialog.dismiss());
            controls();
        });
        dialog.setOnDismissListener(d->{if(closed)return;closed=true;scrollbars.close();dismissChildren();listener.onDismiss();});
    }
    public void show(){dialog.show();}
    public void close(){if(closed)return;closed=true;scrollbars.close();dismissChildren();dialog.dismiss();listener.onDismiss();}
    private void dismissChildren(){for(AlertDialog child:children)child.dismiss();children.clear();}
    private void controls(){
        dialog.setCancelable(!busy);dialog.setCanceledOnTouchOutside(false);name.setEnabled(!busy&&!unknownResult);add.setEnabled(!busy&&!unknownResult);
        rows.setEnabled(!busy&&!unknownResult);add.setAlpha(add.isEnabled()?1f:ToolbarTheme.DISABLED_ALPHA);
        if(dialog.getButton(AlertDialog.BUTTON_POSITIVE)!=null){dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(canPreview());dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(!busy);}
    }
    private void render(){
        Paint paint=new Paint(text("",12,false).getPaint());paint.setTypeface(Typeface.MONOSPACE);int width=0;
        for(int i=0;i<columnWidths.length;i++){
            float measured=paint.measureText(activity.getString(columnLabels[i]));
            for(DatabaseTableDefinition.Field field:fields)measured=Math.max(measured,paint.measureText(cells(field)[i]));
            columnWidths[i]=Math.max(dp(i<2?96:i==3?100:48),Math.min(dp(320),(int)Math.ceil(measured)+dp(18)));width+=columnWidths[i];
            heading.getChildAt(i).getLayoutParams().width=columnWidths[i];
        }
        gridColumns.getLayoutParams().width=width;gridColumns.requestLayout();
        columnsTitle.setText(activity.getString(R.string.database_create_columns_count,fields.size()));
        ((BaseAdapter)rows.getAdapter()).notifyDataSetChanged();scrollbars.contentChanged();
    }
    private String[] cells(DatabaseTableDefinition.Field field){return new String[]{field.name,field.type,field.nullable?"✓":"—",field.defaultExpression==null||field.defaultExpression.isEmpty()?"—":field.defaultExpression,field.primaryKey?"PK":"—",field.autoIncrement?"✓":"—"};}
    private final class FieldsAdapter extends BaseAdapter{
        public int getCount(){return fields.size();}public Object getItem(int position){return fields.get(position);}public long getItemId(int position){return position;}
        public View getView(int position,View recycled,ViewGroup parent){
            LinearLayout row=recycled==null?new LinearLayout(context()):(LinearLayout)recycled;
            if(recycled==null)for(int i=0;i<6;i++){TextView cell=text("",12,false);cell.setTypeface(Typeface.MONOSPACE);cell.setSingleLine(true);cell.setEllipsize(android.text.TextUtils.TruncateAt.END);cell.setPadding(dp(8),0,dp(8),0);row.addView(cell,new LinearLayout.LayoutParams(columnWidths[i],dp(30)));}
            DatabaseTableDefinition.Field original=fields.get(position);
            row.setBackgroundResource(dark?R.drawable.bg_tree_row_dark:R.drawable.bg_tree_row);row.setSelected(position==selected);String[] values=cells(original);
            for(int i=0;i<6;i++){TextView cell=(TextView)row.getChildAt(i);cell.setText(values[i]);cell.getLayoutParams().width=columnWidths[i];}
            row.setOnClickListener(v->{if(closed||busy||unknownResult||position>=fields.size()||fields.get(position)!=original)return;selected=position;render();controls();edit(position);});return row;
        }
    }
    private void edit(int index){
        if(closed||busy||unknownResult||index < -1||index>=fields.size())return;
        final int openedRevision=revision;final DatabaseTableDefinition.Field original=index<0?null:fields.get(index);
        LinearLayout form=new LinearLayout(context());form.setOrientation(LinearLayout.VERTICAL);form.setPadding(dp(12),dp(4),dp(12),dp(4));
        EditText fieldName=input(form,R.string.database_structure_name,original==null?"":original.name);
        EditText type=input(form,R.string.database_structure_type,original==null?"varchar(255)":original.type);
        CheckBox primary=new CheckBox(context());primary.setText(R.string.database_create_primary);primary.setChecked(original!=null&&original.primaryKey);
        DatabaseColumnAttributeForm attributes=new DatabaseColumnAttributeForm(activity,dark,form,DatabaseTableDefinition.attributeContext(),original==null?" NULL":original.attributes,primary);
        TextView error=attributes.problem;error.setTextColor(color(R.color.project_error_red,R.color.project_error_red_dark));
        ScrollView scroll=new ScrollView(context());scroll.addView(form);
        AlertDialog child=AppDialogs.builder(context()).setTitle(index<0?R.string.database_structure_add:R.string.database_structure_edit_field).setView(scroll)
                .setNegativeButton(R.string.database_cancel,null).setNeutralButton(index<0?R.string.database_cancel:R.string.database_structure_drop_field,null).setPositiveButton(android.R.string.ok,null).create();
        children.add(child);child.setOnShowListener(d->{
            if(index<0)child.getButton(AlertDialog.BUTTON_NEUTRAL).setVisibility(View.GONE);
            else child.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->{if(!current(index,original,openedRevision))return;fields.remove(index);revision++;selected=Math.min(selected,fields.size()-1);render();controls();child.dismiss();});
            child.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
                if(!current(index,original,openedRevision))return;
                try{
                    DatabaseTableDefinition.Field value=new DatabaseTableDefinition.Field(fieldName.getText().toString(),type.getText().toString(),attributes.value(),primary.isChecked());
                    List<DatabaseTableDefinition.Field> candidate=new ArrayList<>(fields);
                    if(index<0)candidate.add(value);else candidate.set(index,value);
                    new DatabaseTableDefinition(schema,"preview",candidate).sql();
                    if(index<0){fields.add(value);selected=fields.size()-1;}else{fields.set(index,value);selected=index;}revision++;render();controls();child.dismiss();
                }catch(IllegalArgumentException invalid){error.setText(invalid.getMessage());}
            });
        });child.show();
    }
    private boolean current(int index,DatabaseTableDefinition.Field field,int version){return !closed&&!busy&&!unknownResult&&revision==version&&(index<0||index<fields.size()&&fields.get(index)==field);}
    private boolean canPreview(){return !closed&&!busy&&!unknownResult&&!fields.isEmpty()&&!name.getText().toString().trim().isEmpty();}
    private void preview(){
        if(!canPreview())return;
        try{
            final DatabaseTableDefinition definition=new DatabaseTableDefinition(schema,name.getText().toString(),new ArrayList<>(fields));
            final int version=revision;final String tableName=name.getText().toString();
            AlertDialog preview=DatabaseSqlPreviewDialog.showAsync(activity,dark,activity.getString(R.string.database_table_create),definition.sql(),activity.getString(R.string.database_table_create_notice),activity.getString(R.string.database_table_create_execute),activity.getString(R.string.database_ddl_executing),execution->{
                if(closed||busy||unknownResult||revision!=version||!tableName.equals(name.getText().toString())){execution.finish(false);return;}
                final long request=++createRequest;
                busy=true;controls();status.setText(R.string.database_table_creating);
                Callback completion=(table,failure)->{
                    if(closed||!busy||createRequest!=request)return;busy=false;
                    if(failure==null){close();return;}
                    unknownResult=failure instanceof java.sql.SQLException&&"08007".equals(((java.sql.SQLException)failure).getSQLState());
                    String message=failure.getMessage()==null?failure.toString():failure.getMessage();
                    status.setText(message);controls();execution.finish(!unknownResult,message);
                };
                try{listener.create(definition,completion);}catch(RuntimeException failure){completion.complete(null,failure);}
            });children.add(preview);
        }catch(IllegalArgumentException invalid){status.setText(invalid.getMessage());}
    }
    private EditText input(LinearLayout box,int label,String value){
        LinearLayout line=new LinearLayout(context());line.setGravity(Gravity.CENTER_VERTICAL);line.setMinimumHeight(dp(38));
        TextView title=text(activity.getString(label),12,false);title.setMinHeight(dp(32));line.addView(title,new LinearLayout.LayoutParams(dp(70),-2));
        EditText input=new EditText(context());input.setSingleLine(true);input.setTextSize(12);input.setTypeface(Typeface.MONOSPACE);input.setTextColor(color(R.color.database_table_text,R.color.database_table_text_dark));input.setPadding(dp(8),dp(4),dp(8),dp(4));input.setIncludeFontPadding(true);input.setGravity(Gravity.CENTER_VERTICAL|Gravity.START);input.setMinHeight(dp(34));input.setMinimumHeight(dp(34));input.setBackgroundResource(dark?R.drawable.bg_app_dialog_input_dark:R.drawable.bg_app_dialog_input);input.setText(value);line.addView(input,new LinearLayout.LayoutParams(0,-2,1));
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);params.topMargin=box.getChildCount()==0?0:dp(8);box.addView(line,params);return input;
    }
    private ImageButton action(LinearLayout parent,int image,int label){ImageButton button=new ImageButton(context());button.setImageResource(image);button.setImageTintList(android.content.res.ColorStateList.valueOf(color(R.color.database_table_text,R.color.database_table_text_dark)));button.setContentDescription(activity.getString(label));button.setPadding(dp(7),dp(7),dp(7),dp(7));parent.addView(button,new LinearLayout.LayoutParams(dp(30),dp(30)));return button;}
    private GradientDrawable border(int background){GradientDrawable border=new GradientDrawable();border.setColor(background);border.setCornerRadius(dp(4));border.setStroke(dp(1),color(R.color.database_table_border,R.color.database_table_border_dark));return border;}
    private TextView text(String value,int size,boolean bold){TextView text=new TextView(context());text.setText(value);text.setTextSize(size);text.setGravity(Gravity.CENTER_VERTICAL);text.setTextColor(color(R.color.database_table_text,R.color.database_table_text_dark));if(bold)text.setTypeface(null,Typeface.BOLD);return text;}
    private Context context(){return AppDialogs.context(activity,dark);}
    private int color(int light,int night){return activity.getResources().getColor(dark?night:light);}
    private int dp(int value){return Math.round(value*activity.getResources().getDisplayMetrics().density);}
}
