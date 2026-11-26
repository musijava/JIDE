package com.jide.app.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import com.jide.app.R;

final class DatabaseExportProgressDialog {
    private final AlertDialog dialog;

    private DatabaseExportProgressDialog(Activity activity,boolean dark,int message,Runnable cancel){
        Context context=AppDialogs.context(activity,dark);
        LinearLayout content=new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);content.setGravity(Gravity.CENTER_HORIZONTAL);
        content.setPadding(dp(activity,12),dp(activity,14),dp(activity,12),dp(activity,4));
        content.setMinimumHeight(dp(activity,80));
        int color=activity.getResources().getColor(dark?R.color.database_table_text_dark:R.color.database_table_text);
        ProgressBar ring=new ProgressBar(context);ring.setIndeterminate(true);
        ring.setIndeterminateTintList(ColorStateList.valueOf(color));
        content.addView(ring,new LinearLayout.LayoutParams(dp(activity,24),dp(activity,24)));
        TextView text=new TextView(context);text.setText(message);text.setTextSize(12);text.setTextColor(color);
        text.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams label=new LinearLayout.LayoutParams(-1,-2);label.topMargin=dp(activity,8);
        content.addView(text,label);
        dialog=AppDialogs.builder(activity,dark).setTitle(R.string.database_export).setView(content)
                .setNegativeButton(R.string.database_cancel,(owner,which)->cancel.run()).create();
        dialog.setCancelable(true);dialog.setCanceledOnTouchOutside(false);
        dialog.setOnCancelListener(owner->cancel.run());
        AppDialogs.prepare(dialog,activity,dark,360);dialog.show();
    }

    static DatabaseExportProgressDialog show(Activity activity,boolean dark,int message,Runnable cancel){
        return new DatabaseExportProgressDialog(activity,dark,message,cancel);
    }

    void close(){dialog.setOnCancelListener(null);dialog.dismiss();}

    private static int dp(Activity activity,int value){return Math.round(value*activity.getResources().getDisplayMetrics().density);}
}
