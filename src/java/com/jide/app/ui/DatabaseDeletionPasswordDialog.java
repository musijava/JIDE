package com.jide.app.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.jide.app.R;
import java.sql.SQLException;

public final class DatabaseDeletionPasswordDialog {
    public interface Callback { void complete(Throwable failure); }
    public interface Listener { void verify(String password,Callback callback);void onDismiss(); }

    private final Activity activity;
    private final Listener listener;
    private final AlertDialog dialog;
    private final EditText password;
    private final TextView error;
    private boolean closed,busy;
    private long request;

    public DatabaseDeletionPasswordDialog(Activity activity,boolean dark,String sourceName,String target,Listener listener){
        this.activity=activity;this.listener=listener;
        Context context=AppDialogs.context(activity,dark);
        int foreground=color(activity,dark,R.color.database_table_text,R.color.database_table_text_dark);
        int muted=color(activity,dark,R.color.database_table_muted,R.color.database_table_muted_dark);
        LinearLayout content=new LinearLayout(context);content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(12),dp(4),dp(12),dp(4));
        TextView source=new TextView(context);source.setText(sourceName);source.setTextSize(12);source.setTextColor(muted);
        source.setVisibility(sourceName==null||sourceName.isEmpty()?View.GONE:View.VISIBLE);
        content.addView(source,new LinearLayout.LayoutParams(-1,-2));
        TextView object=new TextView(context);object.setText(target);object.setTextSize(12);object.setTextColor(foreground);
        object.setVisibility(target==null||target.isEmpty()?View.GONE:View.VISIBLE);
        LinearLayout.LayoutParams targetParams=new LinearLayout.LayoutParams(-1,-2);targetParams.topMargin=dp(4);
        content.addView(object,targetParams);
        password=new EditText(context);password.setText("");password.setHint(R.string.database_deletion_password_hint);
        password.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setSingleLine(true);password.setSaveEnabled(false);password.setTextSize(12);
        password.setTextColor(foreground);password.setHintTextColor(muted);password.setIncludeFontPadding(true);
        password.setMinHeight(dp(34));password.setMinimumHeight(dp(34));password.setPadding(dp(8),dp(4),dp(8),dp(4));
        password.setBackgroundResource(dark?R.drawable.bg_app_dialog_input_dark:R.drawable.bg_app_dialog_input);
        LinearLayout.LayoutParams inputParams=new LinearLayout.LayoutParams(-1,-2);inputParams.topMargin=dp(4);
        content.addView(password,inputParams);
        error=new TextView(context);error.setTextSize(12);error.setTextColor(muted);error.setPadding(0,dp(4),0,0);error.setVisibility(View.GONE);
        content.addView(error,new LinearLayout.LayoutParams(-1,-2));
        dialog=AppDialogs.builder(activity,dark).setTitle(R.string.database_deletion_password_title).setView(content)
                .setNegativeButton(R.string.database_deletion_password_cancel,null)
                .setPositiveButton(R.string.database_deletion_password_confirm,null).create();
        AppDialogs.prepare(dialog,activity,dark,440);
        dialog.setOnShowListener(ignored->{
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view->verify());
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(view->{if(!busy)dismiss();});
            controls();
        });
        dialog.setOnDismissListener(ignored->finishDismissal());
    }

    public void show(){
        if(closed)return;
        if(activity.isFinishing()||activity.isDestroyed()){dismiss();return;}
        if(!dialog.isShowing())dialog.show();
    }
    /**
     * 工作区失效时，即使是待处理的验证询问也可以关闭。
     * Workspace invalidation may close even a pending challenge.
     */
    public void dismiss(){
        if(closed)return;
        finishDismissal();dialog.dismiss();
    }
    private void finishDismissal(){
        if(closed)return;
        closed=true;busy=false;request++;password.setText("");listener.onDismiss();
    }
    private void verify(){
        if(closed||busy||!dialog.isShowing()||activity.isFinishing()||activity.isDestroyed())return;
        final long expected=++request;busy=true;error.setVisibility(View.GONE);controls();
        Callback completion=failure->activity.runOnUiThread(()->complete(expected,failure));
        try{listener.verify(password.getText().toString(),completion);}
        catch(RuntimeException failure){completion.complete(failure);}
    }
    private void complete(long expected,Throwable failure){
        if(closed||!busy||request!=expected)return;
        if(activity.isFinishing()||activity.isDestroyed()){dismiss();return;}
        busy=false;
        if(failure==null){dismiss();return;}
        boolean rejected=failure instanceof SQLException&&((SQLException)failure).getSQLState()!=null
                &&((SQLException)failure).getSQLState().startsWith("28");
        error.setText(rejected?R.string.database_deletion_password_rejected:R.string.database_deletion_password_failed);
        error.setVisibility(View.VISIBLE);controls();
    }
    private void controls(){
        password.setEnabled(!busy);dialog.setCancelable(!busy);dialog.setCanceledOnTouchOutside(!busy);
        Button confirm=dialog.getButton(AlertDialog.BUTTON_POSITIVE),cancel=dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        if(confirm!=null){confirm.setEnabled(!busy);confirm.setText(busy?R.string.database_deletion_password_verifying:R.string.database_deletion_password_confirm);}
        if(cancel!=null)cancel.setEnabled(!busy);
    }
    private int dp(int value){return Math.round(value*activity.getResources().getDisplayMetrics().density);}
    private static int color(Activity activity,boolean dark,int light,int night){return activity.getResources().getColor(dark?night:light);}
}
