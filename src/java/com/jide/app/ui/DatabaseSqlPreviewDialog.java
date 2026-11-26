package com.jide.app.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.Button;
import android.widget.ScrollView;
import android.widget.TextView;
import com.jide.app.R;
import com.jide.app.database.DatabaseSqlLanguage;
import com.jide.app.editor.EditorTheme;
import com.jide.app.lang.JavaHighlighter;

public final class DatabaseSqlPreviewDialog {
    private DatabaseSqlPreviewDialog(){}

    public interface AsyncAction { void execute(Execution execution); }

    public static final class Execution {
        private final AlertDialog dialog;
        private final Button apply,cancel;
        private final TextView notice;
        private final CharSequence executeLabel,executingLabel,originalNotice;
        private boolean running,enabled=true;
        private Execution(AlertDialog dialog,Button apply,Button cancel,TextView notice,
                CharSequence executeLabel,CharSequence executingLabel,CharSequence originalNotice){
            this.dialog=dialog;this.apply=apply;this.cancel=cancel;this.notice=notice;
            this.executeLabel=executeLabel;this.executingLabel=executingLabel;this.originalNotice=originalNotice;
        }
        private void begin(AsyncAction action){
            if(running||!enabled||!dialog.isShowing())return;
            running=true;apply.setText(executingLabel);apply.setEnabled(false);cancel.setEnabled(false);
            dialog.setCancelable(false);dialog.setCanceledOnTouchOutside(false);showNotice(originalNotice);
            try{action.execute(this);}catch(RuntimeException failure){
                finish(true,failure.getMessage()==null?failure.getClass().getSimpleName():failure.getMessage());
            }
        }
        public boolean isActive(){return running&&dialog.isShowing();}
        /**
         * 只关闭属于本次成功执行的复核对话框。
         * Close only the review that owns this successful execution.
         */
        public void succeed(){if(!isActive())return;running=false;enabled=false;dialog.dismiss();}
        public void finish(boolean retryAllowed){finish(retryAllowed,originalNotice);}
        public void finish(boolean retryAllowed,CharSequence message){
            if(!running)return;
            running=false;enabled=retryAllowed;
            if(!dialog.isShowing())return;
            apply.setText(executeLabel);apply.setEnabled(retryAllowed);cancel.setEnabled(true);
            dialog.setCancelable(true);dialog.setCanceledOnTouchOutside(true);showNotice(message);
        }
        private void showNotice(CharSequence message){
            notice.setText(message);notice.setVisibility(message==null||message.length()==0?View.GONE:View.VISIBLE);
        }
    }

    public static AlertDialog show(Activity activity,boolean dark,CharSequence title,String sql,
            CharSequence notice,CharSequence executeLabel,Runnable execute){
        return show(activity,dark,title,sql,notice,executeLabel,execute,null,null);
    }
    public static AlertDialog showAsync(Activity activity,boolean dark,CharSequence title,String sql,
            CharSequence notice,CharSequence executeLabel,CharSequence executingLabel,AsyncAction execute){
        return show(activity,dark,title,sql,notice,executeLabel,null,executingLabel,execute);
    }
    private static AlertDialog show(Activity activity,boolean dark,CharSequence title,String sql,
            CharSequence notice,CharSequence executeLabel,Runnable execute,CharSequence executingLabel,AsyncAction async){
        Context context=AppDialogs.context(activity,dark);
        View content=LayoutInflater.from(context).inflate(R.layout.dialog_database_sql_preview,null,false);
        int foreground=color(activity,dark,R.color.database_table_text,R.color.database_table_text_dark);
        int muted=color(activity,dark,R.color.database_table_muted,R.color.database_table_muted_dark);
        int surface=color(activity,dark,R.color.database_table_surface,R.color.database_table_surface_dark);
        int border=color(activity,dark,R.color.database_table_border,R.color.database_table_border_dark);
        int accent=color(activity,dark,R.color.database_table_cell_focus,R.color.database_table_cell_focus_dark);
        TextView heading=(TextView)content.findViewById(R.id.database_sql_preview_title);
        heading.setText(title);heading.setTextColor(foreground);
        TextView explanation=(TextView)content.findViewById(R.id.database_sql_preview_notice);
        explanation.setText(notice);explanation.setTextColor(muted);
        explanation.setVisibility(notice==null||notice.length()==0?View.GONE:View.VISIBLE);
        content.findViewById(R.id.database_sql_preview_code).setBackground(shape(activity,
                color(activity,dark,R.color.database_table_number,R.color.database_table_number_dark),border,3));
        content.findViewById(R.id.database_sql_preview_code_heading).setBackgroundColor(
                color(activity,dark,R.color.database_table_header,R.color.database_table_header_dark));
        content.findViewById(R.id.database_sql_preview_code_line).setBackgroundColor(border);
        ((TextView)content.findViewById(R.id.database_sql_preview_language)).setTextColor(muted);
        TextView text=(TextView)content.findViewById(R.id.database_sql_preview_text);
        text.setTextColor(foreground);text.setText(highlight(sql,dark));
        ScrollView scroll=(ScrollView)content.findViewById(R.id.database_sql_preview_scroll);
        int width=Math.max(1,Math.min(activity.getResources().getDisplayMetrics().widthPixels-dp(activity,24),dp(activity,680)));
        // 按实际对话框宽度测量换行后的 SQL；短计划不会留出过高的空框。
        // Measure the wrapped SQL at the actual dialog width; short plans do not leave a tall empty box.
        text.measure(View.MeasureSpec.makeMeasureSpec(Math.max(1,width-dp(activity,24)),View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
        scroll.getLayoutParams().height=Math.min(Math.max(dp(activity,48),text.getMeasuredHeight()),
                Math.max(dp(activity,64),Math.min(dp(activity,280),activity.getResources().getDisplayMetrics().heightPixels*2/5)));
        TextView copy=(TextView)content.findViewById(R.id.database_sql_preview_copy);copy.setTextColor(accent);
        copy.setOnClickListener(v->{ClipboardManager clipboard=(ClipboardManager)activity.getSystemService(Context.CLIPBOARD_SERVICE);
            if(clipboard!=null)clipboard.setPrimaryClip(ClipData.newPlainText(title,sql));});
        Button cancel=(Button)content.findViewById(R.id.database_sql_preview_cancel);
        Button apply=(Button)content.findViewById(R.id.database_sql_preview_execute);
        cancel.setTextColor(foreground);cancel.setBackground(buttonBackground(activity,surface,border,dark));
        apply.setText(executeLabel);apply.setTextColor(0xffffffff);apply.setBackground(buttonBackground(activity,accent,accent,dark));
        AlertDialog dialog=AppDialogs.builder(context).setView(content).create();
        if(async==null){
            final boolean[] confirmed={false};
            cancel.setOnClickListener(v->dialog.dismiss());
            apply.setOnClickListener(v->{if(confirmed[0]||!dialog.isShowing())return;confirmed[0]=true;apply.setEnabled(false);dialog.dismiss();execute.run();});
        }else{
            Execution execution=new Execution(dialog,apply,cancel,explanation,executeLabel,executingLabel,notice);
            cancel.setOnClickListener(v->{if(!execution.running)dialog.dismiss();});
            apply.setOnClickListener(v->execution.begin(async));
        }
        AppDialogs.prepare(dialog,activity,dark,680);
        dialog.show();return dialog;
    }

    static CharSequence highlight(String sql,boolean dark){
        SpannableString result=new SpannableString(sql);
        EditorTheme theme=dark?EditorTheme.dark():EditorTheme.light();
        int state=DatabaseSqlLanguage.NORMAL,offset=0,spans=0;
        while(offset<sql.length()&&spans<10000){
            int end=sql.indexOf('\n',offset);if(end<0)end=sql.length();
            JavaHighlighter.LineTokens line=DatabaseSqlLanguage.highlightLine(sql.subSequence(offset,end),state,null);
            for(int i=0;i<line.count&&spans<10000;i++){
                JavaHighlighter.Token token=line.tokens[i];int color;
                switch(token.type){
                    case JavaHighlighter.T_KEYWORD:color=theme.keywordColor;break;
                    case JavaHighlighter.T_NUMBER:color=theme.numberColor;break;
                    case JavaHighlighter.T_STRING:color=theme.stringColor;break;
                    case JavaHighlighter.T_COMMENT:color=theme.commentColor;break;
                    default:continue;
                }
                result.setSpan(new ForegroundColorSpan(color),offset+token.start,offset+token.end,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);spans++;
            }
            state=line.endState;offset=end+1;
        }
        return result;
    }
    private static RippleDrawable buttonBackground(Activity activity,int fill,int border,boolean dark){
        return new RippleDrawable(ColorStateList.valueOf(dark?0x28ffffff:0x18000000),shape(activity,fill,border,8),shape(activity,0xffffffff,0xffffffff,8));
    }
    private static GradientDrawable shape(Activity activity,int fill,int border,int radius){
        GradientDrawable background=new GradientDrawable();background.setColor(fill);
        background.setCornerRadius(dp(activity,radius));background.setStroke(dp(activity,1),border);return background;
    }
    private static int color(Activity activity,boolean dark,int light,int night){return activity.getResources().getColor(dark?night:light);}
    private static int dp(Activity activity,int value){return Math.round(value*activity.getResources().getDisplayMetrics().density);}
}
