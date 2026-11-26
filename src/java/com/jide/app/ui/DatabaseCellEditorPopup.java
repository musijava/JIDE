package com.jide.app.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.Layout;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.jide.app.R;
import com.jide.app.database.DatabaseEngine;
import com.jide.app.database.DatabaseTableData;
import java.sql.Types;
import java.util.Locale;

public final class DatabaseCellEditorPopup {
    public interface Listener { void stage(String text, boolean sqlNull); }
    public interface Revealer { View reveal(View anchor,int expandedHeight); }
    private final Activity activity;
    private final boolean dark,booleanColumn;
    private final DatabaseEngine.Column column;
    private final Listener listener;
    private final LinearLayout content;
    private final Dialog popup;
    private final EditText input;
    private final CheckBox nullValue;
    private final LinearLayout footer;
    private AlertDialog invalidDialog;
    private final ViewTreeObserver.OnGlobalLayoutListener layoutListener=this::reposition;
    private final ViewTreeObserver.OnScrollChangedListener scrollListener=this::reposition;
    private final Runnable keyboardRequest=this::showKeyboard;
    private View anchor;
    private float anchorScale=1f;
    private ViewTreeObserver observer;
    private boolean closed,enterPressed,shown,revealing,finishing,expansionStarted,keyboardPending;
    private String booleanText;
    private boolean booleanNull;
    private ValueAnimator expansion;
    private Revealer revealer;
    private Runnable onClosed;
    private int x=Integer.MIN_VALUE,y,width,height,availableHeight=Integer.MAX_VALUE,desiredInputHeight,desiredFooterHeight;

    public DatabaseCellEditorPopup(Activity activity,boolean dark,DatabaseEngine.Column column,Object value,Listener listener){
        this.activity=activity;this.dark=dark;this.column=column;this.listener=listener;booleanColumn=isBoolean(column);
        content=new LinearLayout(context());content.setOrientation(LinearLayout.VERTICAL);content.setPadding(0,0,0,0);
        if(booleanColumn){
            input=null;nullValue=null;footer=null;
            booleanText=value==null?"":value.toString();booleanNull=value==null;
            String original=value==null?null:value.toString();
            addChoice("TRUE",true,false,"1".equals(original)||"true".equalsIgnoreCase(original));
            addChoice("FALSE",false,false,"0".equals(original)||"false".equalsIgnoreCase(original));
            if(column.nullable)addChoice("NULL",false,true,value==null);
        }else{
            input=new CellInput(context());input.setTextSize(13);input.setTypeface(Typeface.MONOSPACE);input.setGravity(Gravity.TOP|Gravity.START);
            input.setSingleLine(false);input.setSaveEnabled(false);input.setLongClickable(true);input.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            input.setImeOptions(EditorInfo.IME_ACTION_DONE);input.setText(value==null?"":value.toString());input.setPadding(dp(4),dp(2),dp(4),dp(2));
            input.setTextColor(color(R.color.database_table_text,R.color.database_table_text_dark));input.setBackground(null);input.setMinHeight(0);input.setMinimumHeight(0);
            input.setMinLines(1);input.setMaxLines(3);
            input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(DatabaseEngine.MAX_CELL_CHARS)});
            input.setContentDescription(activity.getString(R.string.database_cell_editor,column.name));
            content.addView(input,new LinearLayout.LayoutParams(-1,dp(30)));
            footer=new LinearLayout(context());footer.setGravity(Gravity.CENTER_VERTICAL);
            nullValue=new CheckBox(context());nullValue.setText("NULL");nullValue.setTextSize(10);nullValue.setSingleLine(false);nullValue.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);nullValue.setPadding(0,0,dp(2),0);nullValue.setMinHeight(0);nullValue.setMinimumHeight(0);
            nullValue.setTextColor(color(R.color.database_table_muted,R.color.database_table_muted_dark));CompactChoiceStyle.apply(nullValue,dark);
            // 共用状态与涟漪绘制，这里用 18dp 指示器和 12dp 内部标记。
            // Keep the shared state/ripple drawing, with an 18dp indicator and 12dp inner mark here.
            Drawable mark=activity.getResources().getDrawable(dark?R.drawable.bg_compact_checkbox_control_dark:R.drawable.bg_compact_checkbox_control).mutate();
            nullValue.setButtonDrawable(new InsetDrawable(mark,0){
                private final Rect glyphBounds=new Rect();
                @Override public int getIntrinsicWidth(){return dp(18);}
                @Override public int getIntrinsicHeight(){return dp(18);}
                @Override public void draw(Canvas canvas){
                    // CompoundButton 会把标记在行内居中；这里改为相对可见的 NULL 字形居中，
                    // 而不是相对字体的空白区域居中。
                    // CompoundButton centers its mark in the row; center it on
                    // the visible NULL glyphs instead of the font's empty space.
                    nullValue.getPaint().getTextBounds("NULL",0,4,glyphBounds);
                    float center=nullValue.getBaseline()+glyphBounds.exactCenterY();
                    Layout textLayout=nullValue.getLayout();
                    if(textLayout!=null&&textLayout.getLineCount()>1)
                        center+=(textLayout.getLineBaseline(textLayout.getLineCount()-1)-textLayout.getLineBaseline(0))/2f;
                    int saved=canvas.save();
                    canvas.translate(0,center-getBounds().exactCenterY());
                    super.draw(canvas);canvas.restoreToCount(saved);
                }
            });
            boolean initialNull=column.nullable&&value==null;
            nullValue.setChecked(initialNull);nullValue.setEnabled(column.nullable);nullValue.setVisibility(column.nullable?View.VISIBLE:View.GONE);input.setEnabled(!initialNull);
            nullValue.setOnCheckedChangeListener((button,checked)->{input.setEnabled(!checked);if(checked)cancelKeyboardRequest();else requestKeyboard();});
            nullValue.setOnKeyListener(this::key);
            LinearLayout.LayoutParams nullLayout=new LinearLayout.LayoutParams(-1,-2);nullLayout.leftMargin=dp(6);footer.addView(nullValue,nullLayout);
            footer.setVisibility(column.nullable?View.VISIBLE:View.GONE);content.addView(footer,new LinearLayout.LayoutParams(-1,-2));
            input.setOnEditorActionListener((view,action,event)->{
                if(action==EditorInfo.IME_ACTION_DONE){finish();return true;}return false;
            });
            input.setOnKeyListener(this::key);
            input.addTextChangedListener(new TextWatcher(){
                @Override public void beforeTextChanged(CharSequence text,int start,int count,int after){}
                @Override public void onTextChanged(CharSequence text,int start,int before,int count){}
                @Override public void afterTextChanged(Editable text){if(anchor!=null)reposition();}
            });
        }
        content.setFocusableInTouchMode(true);content.setOnKeyListener(this::key);
        // PopupWindow 默认使用 TYPE_APPLICATION_PANEL。Android Editor 在子窗口中会禁用原生
        // 光标与选择手柄，即使内容是 EditText 也一样。
        // 普通 Dialog 拥有应用 Window 及其原生 action mode。
        // PopupWindow defaults to TYPE_APPLICATION_PANEL. Android Editor disables
        // native cursor/selection handles in subwindows, even for an EditText.
        // A normal Dialog owns an application Window and its native action mode.
        popup=new Dialog(context()){
            @Override public void cancel(){DatabaseCellEditorPopup.this.finish();}
            @Override public void onBackPressed(){DatabaseCellEditorPopup.this.finish();}
            @Override public boolean dispatchTouchEvent(MotionEvent event){
                View decor=getWindow().getDecorView();
                if(event.getActionMasked()==MotionEvent.ACTION_OUTSIDE
                        ||event.getActionMasked()==MotionEvent.ACTION_DOWN
                        &&(event.getX()<0||event.getY()<0||event.getX()>=decor.getWidth()||event.getY()>=decor.getHeight())){
                    DatabaseCellEditorPopup.this.finish();return true;
                }
                return super.dispatchTouchEvent(event);
            }
        };popup.requestWindowFeature(Window.FEATURE_NO_TITLE);popup.setContentView(content);
        popup.setCanceledOnTouchOutside(true);
        GradientDrawable background=shape(color(R.color.database_table_surface,R.color.database_table_surface_dark));background.setStroke(dp(1),accent());
        Window window=popup.getWindow();window.setBackgroundDrawable(background);window.setElevation(0);
        WindowManager.LayoutParams initial=window.getAttributes();initial.windowAnimations=0;window.setAttributes(initial);
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND|WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
        if(booleanColumn)window.addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
        // 让 activity 收到原始的窗口外 DOWN/MOVE/UP 序列。
        // 它的分发闸门会在表格处理 DOWN 之前结束编辑。
        // Let the activity receive the original outside DOWN/MOVE/UP sequence.
        // Its dispatch gate finishes editing before the table handles DOWN.
        window.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN|WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL|WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH);
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                |(input!=null&&input.isEnabled()?WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE:0));
        window.setGravity(Gravity.TOP|Gravity.LEFT);popup.setOnDismissListener(ignored->finishClose());
    }
    public void setRevealer(Revealer revealer){this.revealer=revealer;}
    public void setAnchorScale(float scale){anchorScale=Math.max(.7f,Math.min(1f,scale));}
    private int anchorWidth(){return Math.max(1,Math.round(anchor.getWidth()*anchorScale));}
    private int anchorHeight(){return Math.max(1,Math.round(anchor.getHeight()*anchorScale));}
    public void setAvailableHeight(int height){availableHeight=Math.max(1,height);}
    public void setOnClosed(Runnable onClosed){this.onClosed=onClosed;}
    /**
     * 让首个可编辑行沿用原单元格的字体、内边距与基线。
     * Keep the first editable line in the original cell's font, padding and baseline.
     */
    public void setCellStyle(TextView cell){
        if(input==null||cell==null)return;
        input.setTextSize(TypedValue.COMPLEX_UNIT_PX,cell.getTextSize()*anchorScale);input.setTypeface(cell.getTypeface());
        input.setIncludeFontPadding(cell.getIncludeFontPadding());input.setLetterSpacing(cell.getLetterSpacing());
        input.setGravity((cell.getGravity()&~Gravity.VERTICAL_GRAVITY_MASK)|Gravity.TOP);
        Paint.FontMetricsInt metrics=input.getPaint().getFontMetricsInt();
        int baseline=Math.round(cell.getBaseline()*anchorScale),top=baseline<0?Math.round(cell.getPaddingTop()*anchorScale):Math.max(0,baseline+(cell.getIncludeFontPadding()?metrics.top:metrics.ascent));
        input.setPadding(Math.round(cell.getPaddingLeft()*anchorScale),top,Math.round(cell.getPaddingRight()*anchorScale),Math.round(cell.getPaddingBottom()*anchorScale));
    }
    /**
     * 表格会提供新的单元格背景，使编辑器边界不会改动源单元格。
     * The table supplies a new cell drawable so editor bounds never mutate the source cell.
     */
    public void setCellBackground(Drawable background){if(background!=null)popup.getWindow().setBackgroundDrawable(background);}
    public void show(View anchor){
        if(closed)return;this.anchor=anchor;
        if(anchor instanceof TextView)setCellStyle((TextView)anchor);
        observer=anchor.getViewTreeObserver();observer.addOnGlobalLayoutListener(layoutListener);observer.addOnScrollChangedListener(scrollListener);
        reposition();
    }
    private void showOnce(){
        if(shown)return;
        if(input!=null&&input.isEnabled()){requestKeyboard();input.selectAll();}
        else content.requestFocus();
        popup.show();shown=true;expand();
    }
    private void requestKeyboard(){
        if(closed||invalidDialog!=null||input==null||!input.isEnabled())return;
        keyboardPending=true;input.requestFocus();queueKeyboardRequest();
    }
    private void queueKeyboardRequest(){
        if(closed||!keyboardPending)return;
        input.removeCallbacks(keyboardRequest);input.post(keyboardRequest);
    }
    private void cancelKeyboardRequest(){
        keyboardPending=false;if(input!=null)input.removeCallbacks(keyboardRequest);
    }
    private void showKeyboard(){
        // 投递的回调可能在 Dialog 首次获得窗口焦点或输入连接之前运行。
        // 保持请求挂起，让这些就绪回调完成它。
        // A posted callback may run before Dialog's first window focus or input connection.
        // Keep the request pending so those readiness callbacks can complete it.
        if(closed||!shown||!keyboardPending||!input.isEnabled()||!input.isFocused()||!input.hasWindowFocus())return;
        InputMethodManager keyboard=(InputMethodManager)activity.getSystemService(Context.INPUT_METHOD_SERVICE);
        if(keyboard!=null&&keyboard.showSoftInput(input,InputMethodManager.SHOW_IMPLICIT))keyboardPending=false;
    }
    /**
     * 用户结束：输入非法时保持编辑器可用以便修正。
     * User finish: invalid input keeps the editor available for correction.
     */
    public boolean finish(){
        if(closed||finishing)return true;
        return complete(input==null?booleanText:input.getText().toString(),input==null?booleanNull:nullValue.isChecked());
    }
    public boolean isOpen(){return !closed;}
    /**
     * 环境失效与销毁时丢弃，包括补全正在渲染期间。
     * Environment invalidation and destruction discard, including while completion renders.
     */
    public void close(){finishClose();popup.dismiss();}
    private void finishClose(){
        if(closed)return;closed=true;
        cancelKeyboardRequest();
        if(invalidDialog!=null){AlertDialog dialog=invalidDialog;invalidDialog=null;dialog.dismiss();}
        if(expansion!=null){expansion.cancel();expansion=null;}
        if(observer!=null&&observer.isAlive()){observer.removeOnGlobalLayoutListener(layoutListener);observer.removeOnScrollChangedListener(scrollListener);}observer=null;
        if(input!=null){InputMethodManager keyboard=(InputMethodManager)activity.getSystemService(Context.INPUT_METHOD_SERVICE);if(keyboard!=null)keyboard.hideSoftInputFromWindow(input.getWindowToken(),0);}
        if(onClosed!=null)onClosed.run();
    }
    private boolean key(View view,int code,KeyEvent event){
        if(code==KeyEvent.KEYCODE_ESCAPE){if(event.getAction()==KeyEvent.ACTION_UP)finish();return true;}
        if(code==KeyEvent.KEYCODE_ENTER&&input!=null&&!event.isShiftPressed()){
            if(event.getAction()==KeyEvent.ACTION_DOWN)enterPressed=true;
            else if(event.getAction()==KeyEvent.ACTION_UP){boolean complete=enterPressed;enterPressed=false;if(complete)finish();}return true;
        }return false;
    }
    private boolean complete(String value,boolean sqlNull){
        if(closed||finishing)return true;
        if(invalidDialog!=null)return false;
        finishing=true;
        try{DatabaseTableData.parse(column,value,sqlNull);listener.stage(value,sqlNull);close();return true;}
        catch(IllegalArgumentException invalid){
            if(closed)return true;
            showInvalidValue(invalid.getMessage());return false;
        }finally{finishing=false;}
    }
    private void showInvalidValue(String message){
        if(activity.isFinishing()||activity.isDestroyed()){close();return;}
        cancelKeyboardRequest();
        AlertDialog dialog=AppDialogs.builder(activity,dark)
                .setTitle(R.string.database_cell_invalid_value).setMessage(message)
                .setNegativeButton(R.string.database_cell_cancel_edit,(ignored,which)->close())
                .setPositiveButton(R.string.database_cell_retry_edit,null)
                .setCancelable(false).create();
        invalidDialog=dialog;
        dialog.setOnDismissListener(ignored->{
            if(invalidDialog!=dialog)return;
            invalidDialog=null;
            if(closed)return;
            reposition();requestKeyboard();
        });
        dialog.show();
    }
    private void addChoice(String label,boolean value,boolean sqlNull,boolean selected){
        String literal=column.jdbcType==Types.BIT||column.jdbcType==Types.BOOLEAN?Boolean.toString(value):value?"1":"0";
        Button choice=button(label,()->complete(literal,sqlNull));choice.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        choice.setBackground(new RippleDrawable(ColorStateList.valueOf(dark?0x28ffffff:0x18000000),controlShape(selected?color(R.color.database_table_selected,R.color.database_table_selected_dark):0x00000000),controlShape(0xffffffff)));
        content.addView(choice,new LinearLayout.LayoutParams(-1,dp(30)));
    }
    /**
     * 让原生复选框在已测量且未裁切的行内居中它的标签与标记。
     * Let the native checkbox center its label and mark inside a measured, unclipped row.
     */
    private int footerHeight(int cellWidth){
        if(!column.nullable)return 0;
        int free=View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED);
        LinearLayout.LayoutParams params=(LinearLayout.LayoutParams)nullValue.getLayoutParams();
        nullValue.measure(View.MeasureSpec.makeMeasureSpec(Math.max(1,cellWidth-params.leftMargin-params.rightMargin),View.MeasureSpec.EXACTLY),free);
        return Math.max(dp(24),nullValue.getMeasuredHeight());
    }
    private static void layout(View view,int width,int height,float weight){
        LinearLayout.LayoutParams before=(LinearLayout.LayoutParams)view.getLayoutParams();
        if(before.width!=width||before.height!=height||before.weight!=weight){before.width=width;before.height=height;before.weight=weight;view.setLayoutParams(before);}
    }
    private int editorHeight(){
        if(input!=null){
            // 原生换行从一行增长到三行可见，字体内边距计入其中。
            // Native wrapping grows from one to three visible lines, including font padding.
            input.measure(View.MeasureSpec.makeMeasureSpec(Math.max(1,anchorWidth()),View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
            desiredInputHeight=Math.max(anchorHeight(),input.getMeasuredHeight());
        }
        desiredFooterHeight=input==null?0:footerHeight(anchorWidth());
        int desired=booleanColumn?dp((column.nullable?3:2)*30)
                :desiredInputHeight+desiredFooterHeight;
        return Math.max(anchorHeight(),desired);
    }
    private int[] placement(){
        if(anchor==null)return null;
        Rect visible=new Rect();anchor.getWindowVisibleDisplayFrame(visible);if(visible.width()<=0||visible.height()<=0||anchorWidth()<=0)return null;
        int desiredHeight=editorHeight();
        if(revealer!=null){
            for(int attempt=0;attempt<2;attempt++){
                View current=revealer.reveal(anchor,desiredHeight);if(closed||current==null)return null;
                if(current!=anchor){
                    if(observer!=null&&observer.isAlive()){observer.removeOnGlobalLayoutListener(layoutListener);observer.removeOnScrollChangedListener(scrollListener);}
                    anchor=current;observer=anchor.getViewTreeObserver();observer.addOnGlobalLayoutListener(layoutListener);observer.addOnScrollChangedListener(scrollListener);
                }
                int currentHeight=editorHeight();
                if(currentHeight==desiredHeight)break;
                if(attempt==1)return null;
                desiredHeight=currentHeight;
            }
        }else{
            Rect expanded=new Rect();expanded.set(0,0,anchorWidth(),desiredHeight);
            anchor.requestRectangleOnScreen(expanded,true);
        }
        int[] position=new int[2];anchor.getLocationOnScreen(position);
        anchor.getWindowVisibleDisplayFrame(visible);
        desiredHeight=Math.max(1,Math.min(Math.min(desiredHeight,availableHeight),visible.bottom-position[1]));
        if(input!=null){
            int footerHeight=Math.min(desiredFooterHeight,desiredHeight);
            if(column.nullable){layout(footer,-1,footerHeight,0);layout(nullValue,-1,footerHeight,0);}
            layout(input,-1,Math.max(0,desiredHeight-footerHeight),0);
        }
        return new int[]{position[0],position[1],anchorWidth(),desiredHeight};
    }
    private void reposition(){
        if(closed||invalidDialog!=null||anchor==null||revealing)return;
        if(revealer==null&&!anchorVisible(anchor)){close();return;}
        int[] next;revealing=true;try{next=placement();}finally{revealing=false;}
        if(closed||next==null)return;
        if(next[0]!=x||next[1]!=y||next[2]!=width||next[3]!=height)applyPlacement(next);
        showOnce();
    }
    private void applyPlacement(int[] next){
        if(expansion!=null){expansion.cancel();expansion=null;}
        x=next[0];y=next[1];width=next[2];height=next[3];
        Window window=popup.getWindow();WindowManager.LayoutParams attributes=window.getAttributes();
        attributes.x=x;attributes.y=y;attributes.width=width;attributes.height=height;window.setAttributes(attributes);
    }
    /**
     * 只给下边缘做动画；揭示与滚动按最终几何尺寸执行一次。
     * Animate only the lower edge; reveal/scroll runs once for the final geometry.
     */
    private void expand(){
        if(expansionStarted)return;expansionStarted=true;
        int from=Math.min(height,anchorHeight());if(from>=height)return;
        expansion=ValueAnimator.ofInt(from,height);expansion.setDuration(150L);
        expansion.addUpdateListener(animation->{
            if(closed)return;
            Window window=popup.getWindow();WindowManager.LayoutParams attributes=window.getAttributes();
            attributes.height=(Integer)animation.getAnimatedValue();window.setAttributes(attributes);
        });
        expansion.start();
    }
    /**
     * 编辑器上移到键盘上方时，IME 可能裁掉仍在挂载的下方单元格。
     * IME may clip a still-mounted lower cell while its editor moves above the keyboard.
     */
    static boolean anchorVisible(View anchor){
        if(anchor==null||!anchor.isShown())return false;
        if(anchor.getGlobalVisibleRect(new Rect()))return true;
        int[] cell=new int[2];anchor.getLocationOnScreen(cell);
        for(ViewParent parent=anchor.getParent();parent instanceof View;parent=parent.getParent()){
            if(parent instanceof DatabaseImeStableLayout){
                DatabaseImeStableLayout stable=(DatabaseImeStableLayout)parent;
                if(stable.hiddenHeight()<=0)return false;
                int[] origin=new int[2];stable.getLocationOnScreen(origin);
                return cell[0]+anchor.getWidth()>origin[0]&&cell[0]<origin[0]+stable.getWidth()
                        &&cell[1]+anchor.getHeight()>origin[1]+stable.getHeight()
                        &&cell[1]<origin[1]+stable.getHeight()+stable.hiddenHeight();
            }
        }
        return false;
    }
    static boolean isBoolean(DatabaseEngine.Column column){
        if(column.jdbcType==Types.BOOLEAN||column.jdbcType==Types.BIT&&column.size==1)return true;
        String type=column.type==null?"":column.type.toUpperCase(Locale.ROOT);
        return type.equals("BOOL")||type.equals("BOOLEAN");
    }
    private final class CellInput extends EditText {
        CellInput(Context context){super(context);}
        @Override protected void onAttachedToWindow(){
            super.onAttachedToWindow();
            // editorHeight 在 Dialog.show 之前测量。TextView 可能在根视图还没有应用窗口
            // 参数时缓存该布局，从而禁用两个原生光标控制器。仅 attach 不会为同一份
            // 布局宽度刷新它们。这里重新求值，不替换文本，也不改动选区。
            // editorHeight measures before Dialog.show. TextView can cache that layout
            // while its root has no application-window params, disabling both native
            // cursor controllers. Attaching alone does not refresh them for the same
            // layout width. Re-evaluate them now, without replacing text or selection.
            boolean visible=isCursorVisible();
            setCursorVisible(!visible);setCursorVisible(visible);
        }
        @Override public void onWindowFocusChanged(boolean focused){
            super.onWindowFocusChanged(focused);
            if(focused)queueKeyboardRequest();else removeCallbacks(keyboardRequest);
        }
        @Override public boolean bringPointIntoView(int offset){
            int start=getSelectionStart(),end=getSelectionEnd(),length=getText().length();
            // 打开时选中整个值；若把它远端显示出来，前几行会被顶掉。
            // Opening selects the whole value; revealing its far endpoint would hide the first lines.
            if(length>0&&Math.min(start,end)==0&&Math.max(start,end)==length)return false;
            return super.bringPointIntoView(offset);
        }
        @Override public InputConnection onCreateInputConnection(EditorInfo attributes){
            InputConnection connection=super.onCreateInputConnection(attributes);
            // TextView 在读取 setImeOptions 后为 MULTI_LINE 加上 NO_ENTER_ACTION。
            // 保留多行内容与正常 IME 组词，但对外暴露本单元格的 Done 动作。
            // TextView adds NO_ENTER_ACTION for MULTI_LINE after reading setImeOptions.
            // Keep multiline content and normal IME composition, but expose this cell's Done action.
            if(connection!=null){
                attributes.imeOptions=(attributes.imeOptions&~(EditorInfo.IME_FLAG_NO_ENTER_ACTION|EditorInfo.IME_MASK_ACTION))|EditorInfo.IME_ACTION_DONE;
                queueKeyboardRequest();
            }
            return connection;
        }
    }
    private Context context(){return AppDialogs.context(activity,dark);}
    private Button button(String label,Runnable action){Button button=new Button(context());button.setText(label);button.setTextSize(12);button.setAllCaps(false);button.setMinHeight(0);button.setMinimumHeight(0);button.setMinWidth(0);button.setMinimumWidth(0);button.setPadding(dp(8),0,dp(8),0);button.setTextColor(color(R.color.database_table_text,R.color.database_table_text_dark));button.setBackground(new RippleDrawable(ColorStateList.valueOf(dark?0x28ffffff:0x18000000),controlShape(0x00000000),controlShape(0xffffffff)));button.setOnClickListener(v->action.run());return button;}
    private GradientDrawable controlShape(int fill){GradientDrawable value=shape(fill);value.setCornerRadius(dp(8));return value;}
    private GradientDrawable shape(int fill){GradientDrawable shape=new GradientDrawable();shape.setColor(fill);shape.setCornerRadius(dp(3));return shape;}
    private int color(int light,int night){return activity.getResources().getColor(dark?night:light);}
    private int accent(){return color(R.color.database_table_cell_focus,R.color.database_table_cell_focus_dark);}
    private int dp(int value){return (int)(value*activity.getResources().getDisplayMetrics().density+.5f);}
}
