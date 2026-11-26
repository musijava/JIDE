package com.jide.app.ui;

import android.app.AlertDialog;
import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.TextView;
import com.jide.app.R;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.WeakHashMap;

public final class AppDialogs {
    private AppDialogs() { }

    // 跟踪模态窗口宿主，同时不替换调用方设置的 show/dismiss 回调。
    // Modal window hosts are tracked without replacing a caller's show/dismiss callbacks.
    private static final WeakHashMap<View, ModalHost> MODAL_HOSTS = new WeakHashMap<>();
    private static final WeakHashMap<Activity, List<WeakReference<View>>> MODAL_ORDER = new WeakHashMap<>();

    private static void trackModal(Context context, View decor) {
        if (MODAL_HOSTS.containsKey(decor)) return;
        Activity owner = modalActivity(context);
        if (owner == null) return;
        ModalHost host = new ModalHost(owner);
        MODAL_HOSTS.put(decor, host);
        decor.addOnAttachStateChangeListener(host);
        if (decor.isAttachedToWindow()) host.onViewAttachedToWindow(decor);
    }

    /**
     * 挂在这里的弹层位于该模态遮罩层之上，不额外增加遮罩窗口。
     * A popup attached here is above that modal's dim layer, without adding another dim window.
     */
    static View toastHost(Activity owner) {
        List<WeakReference<View>> order = MODAL_ORDER.get(owner);
        if (order != null) {
            for (int index = order.size() - 1; index >= 0; index--) {
                View decor = order.get(index).get();
                if (decor == null || !decor.isAttachedToWindow()) { order.remove(index); continue; }
                if (decor.isShown() && decor.getWindowVisibility() == View.VISIBLE) return decor;
            }
            if (order.isEmpty()) MODAL_ORDER.remove(owner);
        }
        return owner.getWindow().getDecorView();
    }

    private static Activity modalActivity(Context context) {
        for (int depth = 0; context != null && depth < 32; depth++) {
            if (context instanceof Activity) return (Activity) context;
            if (!(context instanceof ContextWrapper)) return null;
            Context base = ((ContextWrapper) context).getBaseContext();
            if (base == context) return null;
            context = base;
        }
        return null;
    }

    private static final class ModalHost implements View.OnAttachStateChangeListener {
        final WeakReference<Activity> owner;
        ModalHost(Activity activity) { owner = new WeakReference<>(activity); }
        @Override public void onViewAttachedToWindow(View view) {
            Activity activity = owner.get();
            if (activity == null) return;
            List<WeakReference<View>> order = MODAL_ORDER.get(activity);
            if (order == null) { order = new ArrayList<>(); MODAL_ORDER.put(activity, order); }
            for (int index = order.size() - 1; index >= 0; index--)
                if (order.get(index).get() == null || order.get(index).get() == view) order.remove(index);
            order.add(new WeakReference<>(view));
            AppToast.onModalHostChanged(activity);
        }
        @Override public void onViewDetachedFromWindow(View view) {
            Activity activity = owner.get();
            if (activity == null) return;
            List<WeakReference<View>> order = MODAL_ORDER.get(activity);
            if (order != null) {
                for (int index = order.size() - 1; index >= 0; index--)
                    if (order.get(index).get() == null || order.get(index).get() == view) order.remove(index);
                if (order.isEmpty()) MODAL_ORDER.remove(activity);
            }
            AppToast.onModalHostChanged(activity);
        }
    }

    public static Context context(Context owner,boolean dark){
        return new ContextThemeWrapper(owner,dark?R.style.AppDialogThemeDark:R.style.AppDialogTheme);
    }
    public static AlertDialog.Builder builder(Context owner){return builder(owner,isDark(owner));}
    public static AlertDialog.Builder builder(Context owner,boolean dark){return new Builder(owner,dark);}

    /**
     * 在 show 之前调用; 重复调用可切换专用宽度，无需重复安装回调。
     * Call before show; repeat calls may choose a specialized width without reinstalling callbacks.
     */
    public static void prepare(AlertDialog dialog,Context owner,boolean dark,int maximumWidthDp){
        prepare(dialog,owner,dark,maximumWidthDp,false);
    }
    /**
     * 表结构编辑器保留其更宽的编辑区域。
     * The table structure editor retains its wider editing area.
     */
    public static void prepareOriginalWidth(AlertDialog dialog,Context owner,boolean dark,int maximumWidthDp){
        prepare(dialog,owner,dark,maximumWidthDp,true);
    }
    private static void prepare(AlertDialog dialog,Context owner,boolean dark,int maximumWidthDp,boolean originalWidth){
        dialog.create();
        Window window=dialog.getWindow();if(window==null)return;
        int windowWidth=originalWidth?originalWidth(owner,maximumWidthDp):width(owner,maximumWidthDp);
        int surface=color(owner,dark,R.color.database_table_surface,R.color.database_table_surface_dark);
        int border=color(owner,dark,R.color.database_table_border,R.color.database_table_border_dark);
        window.setBackgroundDrawable(shape(owner,surface,border,8));
        View decor=window.getDecorView();int edge=Math.max(1,dp(owner,1));
        trackModal(owner,decor);
        decor.setPadding(edge,edge,edge,edge);decor.setClipToOutline(true);
        // 铺满边缘的自定义内容可能覆盖窗口背景的描边。
        // Full-bleed custom content may paint over the window background stroke.
        if(decor instanceof FrameLayout)((FrameLayout)decor).setForeground(shape(owner,Color.TRANSPARENT,border,8));
        compactChrome(dialog,owner,dark,Math.max(1,windowWidth-edge*2));
        CompactChoiceStyle.applyTree(decor,dark);
        WindowManager.LayoutParams params=window.getAttributes();
        params.width=windowWidth;params.height=ViewGroup.LayoutParams.WRAP_CONTENT;
        params.windowAnimations=R.style.AppDialogWindowAnimation;
        params.softInputMode=WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE|WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN;
        params.dimAmount=.28f;window.setAttributes(params);
    }
    public static void show(AlertDialog dialog,Context owner,boolean dark,int maximumWidthDp){
        prepare(dialog,owner,dark,maximumWidthDp);dialog.show();
    }
    public static int width(Context owner,int maximumWidthDp){
        return Math.max(1,Math.round(originalWidth(owner,maximumWidthDp)*.9f));
    }
    private static int originalWidth(Context owner,int maximumWidthDp){
        return Math.max(1,Math.min(dp(owner,maximumWidthDp),owner.getResources().getDisplayMetrics().widthPixels-dp(owner,24)));
    }
    public static boolean isDark(Context owner){
        TypedValue value=new TypedValue();
        if(!owner.getTheme().resolveAttribute(android.R.attr.colorBackground,value,true))return false;
        int color=value.resourceId==0?value.data:owner.getResources().getColor(value.resourceId);
        return Color.red(color)*299+Color.green(color)*587+Color.blue(color)*114<128000;
    }
    public static class Builder extends AlertDialog.Builder {
        final Context owner;final boolean dark;private View customView;
        public Builder(Context owner,boolean dark){super(context(owner,dark));this.owner=owner;this.dark=dark;}
        @Override public AlertDialog.Builder setView(View view){customView=view;super.setView(view);return this;}
        @Override public AlertDialog create(){AlertDialog dialog=super.create();if(customView!=null)dialog.setView(customView,0,0,0,0);prepare(dialog,owner,dark,560);return dialog;}
        @Override public AlertDialog show(){AlertDialog dialog=create();dialog.show();return dialog;}
    }
    private static void compactChrome(AlertDialog dialog,Context owner,boolean dark,int contentWidth){
        TextView title=text(dialog,owner,"alertTitle");
        if(title!=null){title.setTextSize(15);title.setMinHeight(0);title.setMinimumHeight(0);title.setPadding(0,0,0,0);clearMargins(title);title.setTextColor(color(owner,dark,R.color.database_table_text,R.color.database_table_text_dark));}
        View titleTemplate=find(dialog,owner,"title_template");
        // 自定义标题布局自带内边距; 原生窗口装饰不得再叠加一份。
        // Custom title layouts supply their own insets; native chrome must not add them twice.
        boolean nativeTitle=title!=null&&(titleTemplate==null||titleTemplate.getVisibility()!=View.GONE);
        View top=find(dialog,owner,"topPanel");if(top!=null){top.setPadding(nativeTitle?dp(owner,12):0,nativeTitle?dp(owner,14):0,nativeTitle?dp(owner,12):0,nativeTitle?dp(owner,4):0);top.setMinimumHeight(0);clearMargins(top);}
        if(titleTemplate!=null){titleTemplate.setPadding(0,0,0,0);titleTemplate.setMinimumHeight(0);clearMargins(titleTemplate);}
        // Material 会在我们自设的标题/内容内边距之上再加一个 8dp 标题间隔。
        // Material adds an 8dp title spacer on top of our own title/content insets.
        View titleSpacer=find(dialog,owner,"titleDividerNoCustom");if(titleSpacer!=null)titleSpacer.setVisibility(View.GONE);
        View content=find(dialog,owner,"contentPanel");if(content!=null){content.setPadding(0,0,0,0);clearHorizontalMargins(content);}
        View scroll=find(dialog,owner,"scrollView");if(scroll!=null){scroll.setPadding(dp(owner,12),dp(owner,4),dp(owner,12),dp(owner,8));clearHorizontalMargins(scroll);}
        TextView message=(TextView)dialog.findViewById(android.R.id.message);
        if(message!=null){message.setTextSize(12);message.setPadding(0,0,0,0);clearHorizontalMargins(message);message.setTextColor(color(owner,dark,R.color.database_table_text,R.color.database_table_text_dark));}
        View panel=find(dialog,owner,"buttonPanel");if(panel!=null){
            panel.setPadding(dp(owner,12),dp(owner,4),dp(owner,12),dp(owner,12));panel.setMinimumHeight(0);clearMargins(panel);
            // Material 在 buttonPanel 的 ScrollView 里放了一个自带内边距的 ButtonBarLayout。
            // Material puts a padded ButtonBarLayout inside the buttonPanel ScrollView.
            // 内边距只由 panel 提供一份; 保留原生叠放，不再叠加第二份。
            // The panel owns the single inset; keep native stacking, not a second one.
            if(panel instanceof ViewGroup){ViewGroup group=(ViewGroup)panel;for(int i=0;i<group.getChildCount();i++)compactButtonContainers(group.getChildAt(i));}
        }
        // 原生按钮栏按"中性、否定、肯定"的顺序排列动作。
        // Native button bars place neutral, negative and positive actions in that order.
        Button firstButton=null;for(int which:new int[]{AlertDialog.BUTTON_NEUTRAL,AlertDialog.BUTTON_NEGATIVE,AlertDialog.BUTTON_POSITIVE}){
            Button candidate=dialog.getButton(which);if(candidate!=null&&candidate.getVisibility()!=View.GONE){firstButton=candidate;break;}
        }
        for(int which:new int[]{AlertDialog.BUTTON_NEGATIVE,AlertDialog.BUTTON_NEUTRAL,AlertDialog.BUTTON_POSITIVE}){
            Button button=dialog.getButton(which);if(button==null)continue;
            boolean primary=which==AlertDialog.BUTTON_POSITIVE;
            int accent=color(owner,dark,R.color.database_table_cell_focus,R.color.database_table_cell_focus_dark);
            int fill=primary?accent:color(owner,dark,R.color.database_table_surface,R.color.database_table_surface_dark);
            int border=primary?accent:color(owner,dark,R.color.database_table_border,R.color.database_table_border_dark);
            button.setAllCaps(false);button.setTextSize(12);button.setMinHeight(0);button.setMinimumHeight(0);
            button.setMinWidth(dp(owner,64));button.setMinimumWidth(dp(owner,64));button.setPadding(dp(owner,12),0,dp(owner,12),0);
            int normal=primary?Color.WHITE:color(owner,dark,R.color.database_table_text,R.color.database_table_text_dark);
            button.setTextColor(new ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled},new int[0]},new int[]{(normal&0x00ffffff)|0x66000000,normal}));
            button.setBackground(new RippleDrawable(ColorStateList.valueOf(dark?0x28ffffff:0x18000000),shape(owner,fill,border,8),shape(owner,Color.WHITE,Color.WHITE,8)));
            ViewGroup.LayoutParams params=button.getLayoutParams();if(params!=null){params.height=dp(owner,32);
                if(params instanceof ViewGroup.MarginLayoutParams){ViewGroup.MarginLayoutParams margin=(ViewGroup.MarginLayoutParams)params;int gap=button==firstButton?0:dp(owner,8);margin.leftMargin=gap;margin.rightMargin=0;margin.topMargin=0;margin.bottomMargin=0;margin.setMarginStart(gap);margin.setMarginEnd(0);}
                button.setLayoutParams(params);
            }
        }
        if(panel!=null&&firstButton!=null){
            // AlertDialogLayout 只为这一最小高度预留，其余高度交给列表。
            // AlertDialogLayout reserves just this minimum; the list takes the remaining height.
            // 按最终宽度测量，使预留高度涵盖 panel 内边距与叠放后的按钮。
            // Measure at the final width so the reserve covers padding and stacked actions.
            panel.measure(View.MeasureSpec.makeMeasureSpec(contentWidth,View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
            panel.setMinimumHeight(Math.max(dp(owner,48),panel.getMeasuredHeight()));
        }
    }
    private static boolean compactButtonContainers(View view){
        if(view instanceof Button)return true;
        if(!(view instanceof ViewGroup))return false;
        ViewGroup group=(ViewGroup)view;boolean hasButton=false;
        for(int i=0;i<group.getChildCount();i++)hasButton|=compactButtonContainers(group.getChildAt(i));
        if(hasButton){view.setPadding(0,0,0,0);view.setMinimumHeight(0);clearMargins(view);}
        return hasButton;
    }
    private static void clearMargins(View view){
        clearHorizontalMargins(view);ViewGroup.LayoutParams params=view.getLayoutParams();
        if(params instanceof ViewGroup.MarginLayoutParams){ViewGroup.MarginLayoutParams margin=(ViewGroup.MarginLayoutParams)params;margin.topMargin=0;margin.bottomMargin=0;view.setLayoutParams(margin);}
    }
    private static void clearHorizontalMargins(View view){
        ViewGroup.LayoutParams params=view.getLayoutParams();
        if(params instanceof ViewGroup.MarginLayoutParams){
            ViewGroup.MarginLayoutParams margin=(ViewGroup.MarginLayoutParams)params;
            margin.leftMargin=0;margin.rightMargin=0;margin.setMarginStart(0);margin.setMarginEnd(0);view.setLayoutParams(margin);
        }
    }
    private static View find(AlertDialog dialog,Context owner,String name){int id=owner.getResources().getIdentifier(name,"id","android");return id==0?null:dialog.findViewById(id);}
    private static TextView text(AlertDialog dialog,Context owner,String name){View value=find(dialog,owner,name);return value instanceof TextView?(TextView)value:null;}
    private static GradientDrawable shape(Context owner,int fill,int border,int radius){GradientDrawable result=new GradientDrawable();result.setColor(fill);result.setCornerRadius(dp(owner,radius));result.setStroke(Math.max(1,dp(owner,1)),border);return result;}
    private static int color(Context owner,boolean dark,int light,int night){return owner.getResources().getColor(dark?night:light);}
    private static int dp(Context owner,int value){return Math.round(value*owner.getResources().getDisplayMetrics().density);}
}
