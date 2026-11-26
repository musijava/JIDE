package com.jide.app.ui;

import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.RadioButton;
import com.jide.app.R;

public final class CompactChoiceStyle {
    private CompactChoiceStyle() { }

    public static void apply(CompoundButton button,boolean dark){
        boolean radio=button instanceof RadioButton;
        button.setButtonTintList(null);
        button.setButtonDrawable(radio?(dark?R.drawable.bg_compact_radio_control_dark:R.drawable.bg_compact_radio_control)
                :(dark?R.drawable.bg_compact_checkbox_control_dark:R.drawable.bg_compact_checkbox_control));
        button.setMinHeight(0);button.setMinimumHeight(0);
        // 指示器自带受边界约束的圆形水波纹。若另配背景水波纹，会落在 CompoundButton
        // 狭窄的热点上并使用对角半径，在视图边缘被裁切。
        // The indicator owns a bounded circular ripple. A separate background ripple uses
        // CompoundButton's narrow hotspot with a diagonal radius and clips at the view edge.
        button.setBackgroundResource(0);
    }
    static void applyTree(View view,boolean dark){
        if(view instanceof CheckBox||view instanceof RadioButton)apply((CompoundButton)view,dark);
        if(view instanceof ViewGroup){ViewGroup group=(ViewGroup)view;for(int i=0;i<group.getChildCount();i++)applyTree(group.getChildAt(i),dark);}
    }
}
