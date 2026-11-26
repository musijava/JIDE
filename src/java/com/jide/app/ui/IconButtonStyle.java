package com.jide.app.ui;

import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toolbar;
import com.jide.app.R;

public final class IconButtonStyle {
    private IconButtonStyle() { }

    public static void apply(View view, boolean dark) {
        if (view == null) return;
        Drawable old = view.getBackground();
        float density=view.getResources().getDisplayMetrics().density;
        if (old instanceof CircleRipple && ((CircleRipple) old).dark == dark
                && ((CircleRipple) old).density == density) return;
        int left=view.getPaddingLeft(),top=view.getPaddingTop();
        int right=view.getPaddingRight(),bottom=view.getPaddingBottom();
        int color=view.getResources().getColor(dark?R.color.icon_ripple_dark:R.color.icon_ripple);
        view.setBackground(new CircleRipple(color,dark,density));
        view.setPadding(left,top,right,bottom);
    }

    public static void applyTree(View root, boolean dark) {
        // 固定的 Tab 是快捷键，保留该栏自带的矩形涟漪。
        // The fixed Tab is a shortcut key and keeps the bar's own rectangular ripple.
        if (root == null || root.getId() == R.id.quick_key_tab) return;
        if (root instanceof ImageButton || root instanceof ImageView && root.isClickable()
                || isToolbarIcon(root)) apply(root,dark);
        if (root instanceof ViewGroup) {
            ViewGroup group=(ViewGroup)root;
            for(int i=0;i<group.getChildCount();i++) applyTree(group.getChildAt(i),dark);
        }
    }

    /**
     * 原生工具栏的 action 视图在菜单/主题设置之后才延迟创建。
     * Native toolbar action views are created lazily, after menu/theme setup.
     */
    public static void bindToolbar(Toolbar toolbar, boolean dark) {
        if (toolbar == null) return;
        Object existing=toolbar.getTag(R.id.icon_button_style_toolbar_binding);
        ToolbarBinding binding;
        if(existing instanceof ToolbarBinding) binding=(ToolbarBinding)existing;
        else {
            binding=new ToolbarBinding(toolbar);
            toolbar.setTag(R.id.icon_button_style_toolbar_binding,binding);
            toolbar.addOnLayoutChangeListener(binding);
        }
        binding.dark=dark;
        applyTree(toolbar,dark);
        toolbar.post(binding);
    }

    private static boolean isToolbarIcon(View view) {
        if (!(view instanceof TextView) || !view.isClickable()
                || !view.getClass().getName().endsWith("ActionMenuItemView")) return false;
        TextView text=(TextView)view;
        if (text.length()!=0) return false;
        for(Drawable icon:text.getCompoundDrawables()) if(icon!=null) return true;
        return false;
    }

    private static final class ToolbarBinding implements View.OnLayoutChangeListener,Runnable {
        final Toolbar toolbar;boolean dark;
        ToolbarBinding(Toolbar toolbar){this.toolbar=toolbar;}
        public void run(){applyTree(toolbar,dark);}
        public void onLayoutChange(View view,int l,int t,int r,int b,int ol,int ot,int or,int ob){run();}
    }

    private static final class CircleRipple extends RippleDrawable {
        final boolean dark;final float density;
        CircleRipple(int color,boolean dark,float density){
            super(new ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled},new int[]{}},
                    new int[]{0,color}),null,new CircleMask(density));this.dark=dark;this.density=density;
        }
    }

    /**
     * 在保留完整矩形触摸区域的同时，让反馈保持紧凑的圆形。
     * Keep feedback compact and circular while retaining the full rectangular touch target.
     */
    private static final class CircleMask extends Drawable {
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);final float density;
        CircleMask(float density){this.density=density;paint.setColor(0xFFFFFFFF);}
        private int diameter(Rect bounds){return Math.max(0,Math.round(Math.min(32f*density,Math.min(bounds.width(),bounds.height())-4f*density)));}
        public void draw(Canvas canvas){Rect b=getBounds();canvas.drawCircle(b.exactCenterX(),b.exactCenterY(),diameter(b)/2f,paint);}
        public void setAlpha(int alpha){paint.setAlpha(alpha);invalidateSelf();}
        public void setColorFilter(ColorFilter filter){paint.setColorFilter(filter);invalidateSelf();}
        public int getOpacity(){return PixelFormat.TRANSLUCENT;}
        public void getOutline(Outline outline){Rect b=getBounds();int size=diameter(b);int x=Math.round(b.exactCenterX()-size/2f),y=Math.round(b.exactCenterY()-size/2f);outline.setOval(x,y,x+size,y+size);}
    }
}
