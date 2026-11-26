package com.jide.app.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import com.jide.app.R;
import com.jide.app.database.DatabaseEngine;
import com.jide.app.database.DatabaseTableEdits;
import java.util.ArrayList;
import java.util.List;

final class DatabaseTableDialogs {
    interface SortListener { void apply(String name,boolean ascending); }
    static final class Entry {
        final DatabaseTableEdits.Kind kind;
        final String title,body;
        Entry(DatabaseTableEdits.Kind kind,String title,String body){this.kind=kind;this.title=title;this.body=body;}
    }
    private abstract static class Panel {
        final Activity activity;
        final boolean dark;
        final LinearLayout content;
        final AlertDialog dialog;
        boolean closed;
        Panel(Activity activity,boolean dark){this(activity,dark,false);}
        Panel(Activity activity,boolean dark,boolean standardActions){
            this.activity=activity;this.dark=dark;content=new LinearLayout(context());content.setOrientation(LinearLayout.VERTICAL);content.setPadding(0,dp(14),0,0);
            AlertDialog.Builder builder=AppDialogs.builder(context()).setView(content);
            if(standardActions){
                builder.setNegativeButton(activity.getString(R.string.database_table_cancel),(ignored,which)->finish(null));
                builder.setPositiveButton(activity.getString(R.string.database_r137_confirm),(ignored,which)->finish(this::confirm));
            }
            dialog=builder.create();dialog.setOnDismissListener(ignored->closed=true);
        }
        void confirm(){ }
        void show(){
            if(closed)return;AppDialogs.show(dialog,activity,dark,380);
        }
        void finish(Runnable action){if(closed)return;closed=true;dialog.dismiss();if(action!=null)action.run();}
        Context context(){return AppDialogs.context(activity,dark);}
        int dp(int n){return (int)(n*activity.getResources().getDisplayMetrics().density+.5f);}
        int color(int light,int night){return activity.getResources().getColor(dark?night:light);}
        int surface(){return color(R.color.database_table_surface,R.color.database_table_surface_dark);}
        int textColor(){return color(R.color.database_table_text,R.color.database_table_text_dark);}
        int muted(){return color(R.color.database_table_muted,R.color.database_table_muted_dark);}
        int accent(){return color(R.color.database_table_cell_focus,R.color.database_table_cell_focus_dark);}
        TextView text(String label,int size){TextView view=new TextView(context());view.setText(label);view.setTextSize(size);view.setTextColor(textColor());view.setGravity(Gravity.CENTER_VERTICAL);return view;}
        Button button(String label,Runnable action){Button button=new Button(context());button.setText(label);button.setTextSize(12);button.setAllCaps(false);button.setMinHeight(0);button.setMinimumHeight(0);button.setMinWidth(0);button.setMinimumWidth(0);button.setPadding(dp(10),0,dp(10),0);button.setTextColor(textColor());button.setBackground(ripple(0x00000000));button.setOnClickListener(v->{if(!closed)action.run();});return button;}
        GradientDrawable shape(int fill,boolean border){GradientDrawable shape=new GradientDrawable();shape.setColor(fill);shape.setCornerRadius(dp(8));if(border)shape.setStroke(dp(1),color(R.color.database_table_border,R.color.database_table_border_dark));return shape;}
        RippleDrawable ripple(int fill){return new RippleDrawable(ColorStateList.valueOf(dark?0x28ffffff:0x18000000),shape(fill,false),shape(0xffffffff,false));}
        void divider(){View line=new View(context());line.setBackgroundColor(color(R.color.database_table_border,R.color.database_table_border_dark));content.addView(line,new LinearLayout.LayoutParams(-1,dp(1)));}
        LinearLayout heading(String title){LinearLayout heading=new LinearLayout(context());heading.setGravity(Gravity.TOP);heading.setPadding(dp(12),0,dp(12),dp(4));TextView label=text(title,15);label.setSingleLine(true);label.setEllipsize(TextUtils.TruncateAt.END);heading.addView(label,new LinearLayout.LayoutParams(0,-2,1));content.addView(heading,new LinearLayout.LayoutParams(-1,-2));return heading;}
        LinearLayout footer(){divider();LinearLayout footer=new LinearLayout(context());footer.setGravity(Gravity.CENTER_VERTICAL);footer.setPadding(dp(12),dp(4),dp(12),dp(12));content.addView(footer,new LinearLayout.LayoutParams(-1,-2));return footer;}
        void footerButton(LinearLayout footer,Button button,boolean primary){
            button.setMinWidth(dp(64));button.setMinimumWidth(dp(64));button.setPadding(dp(12),0,dp(12),0);
            int fill=primary?accent():surface(),border=primary?accent():color(R.color.database_table_border,R.color.database_table_border_dark);
            GradientDrawable background=new GradientDrawable();background.setColor(fill);background.setCornerRadius(dp(8));background.setStroke(dp(1),border);
            GradientDrawable mask=new GradientDrawable();mask.setColor(0xffffffff);mask.setCornerRadius(dp(8));
            button.setTextColor(primary?0xffffffff:textColor());button.setBackground(new RippleDrawable(ColorStateList.valueOf(dark?0x28ffffff:0x18000000),background,mask));
            LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(-2,dp(32));if(footer.getChildCount()>0)size.leftMargin=dp(8);footer.addView(button,size);
        }
        ListView list(BaseAdapter adapter,int maxHeight){ListView list=new BoundedList(context(),Math.min(dp(maxHeight),(int)(activity.getResources().getDisplayMetrics().heightPixels*.45f)));list.setDividerHeight(0);list.setAdapter(adapter);content.addView(list,new LinearLayout.LayoutParams(-1,-2));return list;}
    }
    /**
     * 短列表按内容自适应；长列表或多行预览保持有界的滚动区域。
     * Short lists wrap their content; long or multiline previews keep a bounded scrolling area.
     */
    private static final class BoundedList extends ListView {
        final int maxHeight;
        BoundedList(Context context,int maxHeight){super(context);this.maxHeight=maxHeight;}
        @Override protected void onMeasure(int widthSpec,int heightSpec){
            int limit=maxHeight;
            if(View.MeasureSpec.getMode(heightSpec)!=View.MeasureSpec.UNSPECIFIED)limit=Math.min(limit,View.MeasureSpec.getSize(heightSpec));
            super.onMeasure(widthSpec,View.MeasureSpec.makeMeasureSpec(Math.max(1,limit),View.MeasureSpec.AT_MOST));
        }
    }
    static final class Sort extends Panel {
        final List<DatabaseEngine.Column> columns;
        final SortListener listener;
        final ListView list;
        final BaseAdapter adapter;
        String name;
        boolean ascending;
        Sort(Activity activity,boolean dark,List<DatabaseEngine.Column> columns,String name,boolean ascending,SortListener listener){
            super(activity,dark,true);this.columns=new ArrayList<>(columns);this.name=name;this.ascending=ascending;this.listener=listener;
            heading("ORDER BY").setPadding(dp(12),0,dp(12),dp(14));divider();
            adapter=new BaseAdapter(){
                public int getCount(){return Sort.this.columns.size()+1;}
                public Object getItem(int position){return position==0?null:Sort.this.columns.get(position-1);}
                public long getItemId(int position){return position;}
                public View getView(int position,View recycled,ViewGroup parent){
                    String field=position==0?null:Sort.this.columns.get(position-1).name;
                    boolean selected=field==null?Sort.this.name==null:field.equals(Sort.this.name);
                    LinearLayout row=new LinearLayout(context());row.setGravity(Gravity.CENTER_VERTICAL);row.setPadding(dp(6),0,dp(6),0);row.setLayoutParams(new AbsListView.LayoutParams(-1,dp(36)));
                    row.setBackground(rowRipple(selected?color(R.color.database_table_selected,R.color.database_table_selected_dark):0x00000000));
                    TextView label=text(field==null?activity.getString(R.string.database_table_no_sort):field,12);label.setSingleLine(true);label.setEllipsize(TextUtils.TruncateAt.END);label.setPadding(dp(6),0,dp(6),0);
                    row.addView(label,new LinearLayout.LayoutParams(0,-1,1));
                    row.setOnClickListener(v->choose(field,field==null||!field.equals(Sort.this.name)||Sort.this.ascending));
                    if(field!=null){
                        ImageButton up=direction(field,true,selected&&Sort.this.ascending);
                        ImageButton down=direction(field,false,selected&&!Sort.this.ascending);
                        row.addView(up,new LinearLayout.LayoutParams(dp(32),dp(32)));LinearLayout.LayoutParams downSize=new LinearLayout.LayoutParams(dp(32),dp(32));downSize.leftMargin=dp(4);row.addView(down,downSize);
                    }return row;
                }
            };
            list=list(adapter,288);divider();
        }
        @Override void show(){
            if(closed)return;AppDialogs.prepare(dialog,activity,dark,380);
            int panelId=activity.getResources().getIdentifier("buttonPanel","id","android");
            View actions=panelId==0?null:dialog.findViewById(panelId);
            // 垂直居中操作按钮时保留已测量的页脚高度。
            // Keep the measured footer height while centering the actions vertically.
            if(actions!=null)actions.setPadding(dp(12),dp(8),dp(12),dp(8));
            dialog.show();
        }
        @Override void confirm(){listener.apply(name,ascending);}
        private ImageButton direction(String field,boolean ascending,boolean selected){
            ImageButton action=new ImageButton(context());action.setImageResource(ascending?R.drawable.ic_database_table_sort_ascending:R.drawable.ic_database_table_sort_descending);
            action.setColorFilter(selected?0xffffffff:muted());
            action.setContentDescription(field+" "+activity.getString(ascending?R.string.database_r137_sort_ascending:R.string.database_r137_sort_descending));
            action.setOnClickListener(v->choose(field,ascending));IconButtonStyle.apply(action,dark);
            if(selected)action.setBackgroundResource(dark?R.drawable.bg_database_sort_direction_selected_dark:R.drawable.bg_database_sort_direction_selected);
            action.setPadding(dp(6),dp(6),dp(6),dp(6));return action;
        }
        private RippleDrawable rowRipple(int fill){
            GradientDrawable background=new GradientDrawable();background.setColor(fill);
            GradientDrawable mask=new GradientDrawable();mask.setColor(0xffffffff);
            return new RippleDrawable(ColorStateList.valueOf(dark?0x28ffffff:0x18000000),background,mask);
        }
        private void choose(String field,boolean direction){if(closed)return;name=field;ascending=field==null||direction;adapter.notifyDataSetChanged();}
    }
    static final class Pending extends Panel {
        final List<Object> rows=new ArrayList<>();
        final ListView list;
        final String copyText;
        Pending(Activity activity,boolean dark,List<Entry> entries,String copyText,Runnable revert,Runnable submit){
            super(activity,dark);this.copyText=copyText;
            LinearLayout heading=heading(activity.getString(R.string.database_r137_pending_title));
            heading.addView(button(activity.getString(R.string.database_r137_copy_all),this::copy),new LinearLayout.LayoutParams(-2,dp(30)));
            TextView notice=text(activity.getString(R.string.database_table_pending_notice),11);notice.setTextColor(muted());notice.setPadding(dp(12),0,dp(12),dp(6));content.addView(notice,new LinearLayout.LayoutParams(-1,-2));divider();
            for(DatabaseTableEdits.Kind kind:DatabaseTableEdits.Kind.values()){
                int count=0;for(Entry entry:entries)if(entry.kind==kind)count++;
                if(count>0){rows.add(kind.name()+"  "+count);for(Entry entry:entries)if(entry.kind==kind)rows.add(entry);}
            }
            if(rows.isEmpty())rows.add(activity.getString(R.string.database_table_pending_empty));
            list=list(new BaseAdapter(){
                public int getCount(){return rows.size();}public Object getItem(int position){return rows.get(position);}public long getItemId(int position){return position;}
                public View getView(int position,View recycled,ViewGroup parent){
                    Object value=rows.get(position);
                    if(value instanceof String){TextView group=text((String)value,11);group.setPadding(dp(12),0,dp(12),0);group.setBackgroundColor(color(R.color.database_table_toolbar,R.color.database_table_toolbar_dark));group.setLayoutParams(new AbsListView.LayoutParams(-1,dp(28)));return group;}
                    Entry entry=(Entry)value;LinearLayout card=new LinearLayout(context());card.setOrientation(LinearLayout.VERTICAL);card.setPadding(dp(12),dp(7),dp(12),dp(9));
                    TextView title=text(entry.title,11);title.setTextColor(muted());card.addView(title,new LinearLayout.LayoutParams(-1,-2));
                    TextView body=text(entry.body,12);body.setTypeface(Typeface.MONOSPACE);body.setTextIsSelectable(true);body.setPadding(0,dp(3),0,0);card.addView(body,new LinearLayout.LayoutParams(-1,-2));return card;
                }
            },360);list.setItemsCanFocus(true);
            LinearLayout footer=footer();
            Button undo=button(activity.getString(R.string.database_table_revert),()->finish(revert));undo.setEnabled(!entries.isEmpty());footerButton(footer,undo,false);
            Button commit=button(activity.getString(R.string.database_table_submit),()->finish(submit));commit.setEnabled(!entries.isEmpty());footerButton(footer,commit,true);
            footer.addView(new View(context()),new LinearLayout.LayoutParams(0,1,1));footerButton(footer,button(activity.getString(R.string.database_r137_close),()->finish(null)),false);
        }
        private void copy(){if(closed)return;ClipboardManager clipboard=(ClipboardManager)activity.getSystemService(Context.CLIPBOARD_SERVICE);if(clipboard!=null)clipboard.setPrimaryClip(ClipData.newPlainText(activity.getString(R.string.database_table_pending_preview),copyText));}
    }
}
