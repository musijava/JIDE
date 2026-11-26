package com.jide.app.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.jide.app.R;

public final class DatabasePageSizeDialog {
    public interface Listener { void selected(int size, boolean makeDefault); }
    private DatabasePageSizeDialog(){}

    public static AlertDialog show(Activity activity,boolean dark,int current,Listener listener){
        Context context=AppDialogs.context(activity,dark);
        View content=LayoutInflater.from(context).inflate(R.layout.dialog_database_page_size,null,false);
        int text=color(activity,dark,R.color.database_table_text,R.color.database_table_text_dark);
        int muted=color(activity,dark,R.color.database_table_muted,R.color.database_table_muted_dark);
        int surface=color(activity,dark,R.color.database_table_surface,R.color.database_table_surface_dark);
        int border=color(activity,dark,R.color.database_table_border,R.color.database_table_border_dark);
        int accent=color(activity,dark,R.color.database_table_cell_focus,R.color.database_table_cell_focus_dark);
        ((TextView)content.findViewById(R.id.database_page_size_title)).setTextColor(text);
        ((TextView)content.findViewById(R.id.database_page_size_custom)).setTextColor(muted);
        TextView error=(TextView)content.findViewById(R.id.database_page_size_error);
        error.setTextColor(color(activity,dark,R.color.project_error_red,R.color.project_error_red_dark));
        EditText input=(EditText)content.findViewById(R.id.database_page_size_value);
        input.setTextColor(text);input.setBackgroundResource(dark?R.drawable.bg_app_dialog_input_dark:R.drawable.bg_app_dialog_input);
        input.setSaveEnabled(false);input.setText(String.valueOf(DatabasePageSizeSettings.restore(current)));
        CheckBox defaults=(CheckBox)content.findViewById(R.id.database_page_size_default);
        defaults.setTextColor(text);defaults.setButtonTintList(ColorStateList.valueOf(accent));
        LinearLayout presets=(LinearLayout)content.findViewById(R.id.database_page_size_presets);
        int[] sizes={50,100,200,500,1000};
        TextView[] choices=new TextView[sizes.length];
        Runnable update=()->{
            int value;try{value=DatabasePageSizeSettings.parse(input.getText().toString());}catch(IllegalArgumentException invalid){value=-1;}
            for(int i=0;i<choices.length;i++)if(choices[i]!=null){
                boolean selected=sizes[i]==value;
                choices[i].setTextColor(selected?accent:text);
                choices[i].setBackground(button(activity,selected?color(activity,dark,R.color.database_table_header,R.color.database_table_header_dark):surface,
                        selected?accent:border,dark));
            }
        };
        for(int i=0;i<sizes.length;i++){
            final int size=sizes[i];TextView choice=new TextView(context);choices[i]=choice;
            choice.setText(String.valueOf(size));choice.setTextSize(11);choice.setGravity(android.view.Gravity.CENTER);
            LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(0,dp(activity,30),1f);
            if(i>0)params.leftMargin=dp(activity,4);presets.addView(choice,params);
            choice.setOnClickListener(view->{input.setText(String.valueOf(size));input.setSelection(input.length());});
        }
        input.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){error.setVisibility(View.GONE);update.run();}
            public void afterTextChanged(Editable value){}
        });
        update.run();
        Button cancel=(Button)content.findViewById(R.id.database_page_size_cancel);
        Button apply=(Button)content.findViewById(R.id.database_page_size_apply);
        cancel.setTextColor(text);cancel.setBackground(button(activity,surface,border,dark));
        apply.setTextColor(0xffffffff);apply.setBackground(button(activity,accent,accent,dark));
        AlertDialog dialog=AppDialogs.builder(context).setView(content).create();
        boolean[] confirmed={false};
        Runnable confirm=()->{
            if(confirmed[0]||!dialog.isShowing()||activity.isFinishing()||activity.isDestroyed())return;
            int value;
            try{value=DatabasePageSizeSettings.parse(input.getText().toString());}
            catch(IllegalArgumentException invalid){error.setVisibility(View.VISIBLE);input.requestFocus();return;}
            confirmed[0]=true;apply.setEnabled(false);dialog.dismiss();listener.selected(value,defaults.isChecked());
        };
        cancel.setOnClickListener(view->dialog.dismiss());apply.setOnClickListener(view->confirm.run());
        input.setOnEditorActionListener((view,action,event)->{if(action!=EditorInfo.IME_ACTION_DONE)return false;confirm.run();return true;});
        AppDialogs.prepare(dialog,activity,dark,312);content.requestFocus();
        dialog.show();return dialog;
    }

    private static RippleDrawable button(Activity activity,int fill,int border,boolean dark){
        return new RippleDrawable(ColorStateList.valueOf(dark?0x28ffffff:0x18000000),shape(activity,fill,border,8),shape(activity,0xffffffff,0xffffffff,8));
    }
    private static GradientDrawable shape(Activity activity,int fill,int border,int radius){
        GradientDrawable result=new GradientDrawable();result.setColor(fill);result.setCornerRadius(dp(activity,radius));
        result.setStroke(Math.max(1,dp(activity,1)),border);return result;
    }
    private static int color(Activity activity,boolean dark,int light,int night){return activity.getResources().getColor(dark?night:light);}
    private static int dp(Activity activity,int value){return Math.round(value*activity.getResources().getDisplayMetrics().density);}
}
