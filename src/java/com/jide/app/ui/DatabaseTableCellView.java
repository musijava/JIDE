package com.jide.app.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Build;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextDirectionHeuristic;
import android.text.TextDirectionHeuristics;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.TextView;

public final class DatabaseTableCellView extends TextView {
    private final TextPaint textPaint=new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final float referenceTextSize;
    private float gridScale=1f;
    private float referencePadding=Float.NaN,referenceHeight=Float.NaN;
    private int textWidth=1,cachedWidth,cachedGravity,cachedDirection;
    private CharSequence cachedText;
    private Typeface cachedTypeface;
    private StaticLayout textLayout;

    public DatabaseTableCellView(Context context){
        super(context);setTextSize(12);referenceTextSize=getTextSize();
        setFocusable(false);setFocusableInTouchMode(false);
        setSingleLine(true);setEllipsize(TextUtils.TruncateAt.END);
    }

    @Override protected void onMeasure(int widthSpec,int heightSpec){
        // 网格固定两个方向并自己绘制文本布局。让 TextView 再排一份不用的布局，
        // 会使快速跳转测量每一列的文本，包括水平视口之外的列。
        // The grid fixes both dimensions and draws its own text layout. Letting
        // TextView shape another, unused layout makes fast jumps measure every
        // column's text, including columns outside the horizontal viewport.
        if(MeasureSpec.getMode(widthSpec)==MeasureSpec.EXACTLY&&MeasureSpec.getMode(heightSpec)==MeasureSpec.EXACTLY)
            setMeasuredDimension(MeasureSpec.getSize(widthSpec),MeasureSpec.getSize(heightSpec));
        else super.onMeasure(widthSpec,heightSpec);
    }

    public void setGridGeometry(float scale,int referenceTextWidth){
        int width=Math.max(1,referenceTextWidth);
        if(gridScale==scale&&textWidth==width)return;
        gridScale=scale;textWidth=width;
        setTextSize(TypedValue.COMPLEX_UNIT_PX,referenceTextSize*gridScale);invalidate();
    }

    public void setGridGeometry(float scale,int referenceTextWidth,int referencePadding,int referenceHeight){
        boolean changed=this.referencePadding!=referencePadding||this.referenceHeight!=referenceHeight;
        this.referencePadding=referencePadding;this.referenceHeight=referenceHeight;
        setGridGeometry(scale,referenceTextWidth);
        if(changed)invalidate();
    }

    private void prepareTextLayout(){
        // 整型的列宽与内边距宽度、小数号字体，都会让边界字符在省略阈值两侧来回跳。
        // Integer column/padding widths and fractional font sizes otherwise put
        // a borderline character on alternating sides of the ellipsis threshold.
        textPaint.set(getPaint());
        textPaint.setTextSize(referenceTextSize);textPaint.setColor(getCurrentTextColor());
        // 保持字形位置连续，而不是把每一缩放帧重新对齐到新的像素网格，
        // 与编辑器的可缩放字体策略一致。
        // Keep glyph positions continuous instead of fitting each scaled frame
        // back to a new pixel grid, as in the editor's scalable font policy.
        textPaint.setSubpixelText(true);textPaint.setLinearText(true);textPaint.setHinting(Paint.HINTING_OFF);
        CharSequence text=getText();Typeface typeface=getTypeface();
        int gravity=Gravity.getAbsoluteGravity(getGravity(),getLayoutDirection())&Gravity.HORIZONTAL_GRAVITY_MASK;
        int direction=getLayoutDirection();
        if(cachedText!=text||cachedTypeface!=typeface||cachedWidth!=textWidth||cachedGravity!=gravity||cachedDirection!=direction){
            String line=text.toString().replace('\n',' ').replace('\r',' ');
            TextDirectionHeuristic textDirection=direction==LAYOUT_DIRECTION_RTL
                    ?TextDirectionHeuristics.FIRSTSTRONG_RTL:TextDirectionHeuristics.FIRSTSTRONG_LTR;
            boolean rtl=textDirection.isRtl(line,0,line.length());
            Layout.Alignment alignment=gravity==Gravity.CENTER_HORIZONTAL?Layout.Alignment.ALIGN_CENTER
                    :(gravity==Gravity.RIGHT)==rtl?Layout.Alignment.ALIGN_NORMAL:Layout.Alignment.ALIGN_OPPOSITE;
            if(Build.VERSION.SDK_INT>=23){
                textLayout=StaticLayout.Builder.obtain(line,0,line.length(),textPaint,textWidth)
                        .setMaxLines(1).setEllipsize(TextUtils.TruncateAt.END).setEllipsizedWidth(textWidth)
                        .setIncludePad(getIncludeFontPadding()).setAlignment(alignment)
                        .setTextDirection(textDirection).build();
            } else {
                // 工程支持 API 21。它的公开构造函数默认 FIRSTSTRONG_LTR，
                // 没有单行的 builder。
                // The project supports API 21. Its public constructor defaults
                // to FIRSTSTRONG_LTR and has no one-line builder.
                rtl=TextDirectionHeuristics.FIRSTSTRONG_LTR.isRtl(line,0,line.length());
                alignment=gravity==Gravity.CENTER_HORIZONTAL?Layout.Alignment.ALIGN_CENTER
                        :(gravity==Gravity.RIGHT)==rtl?Layout.Alignment.ALIGN_NORMAL:Layout.Alignment.ALIGN_OPPOSITE;
                CharSequence oneLine=TextUtils.ellipsize(line,textPaint,textWidth,TextUtils.TruncateAt.END);
                textLayout=new StaticLayout(oneLine,textPaint,textWidth,alignment,1f,0f,getIncludeFontPadding());
            }
            cachedText=text;cachedTypeface=typeface;cachedWidth=textWidth;cachedGravity=gravity;cachedDirection=direction;
        }
    }

    private float textTop(){
        float height=Float.isNaN(referenceHeight)?getHeight():referenceHeight*gridScale;
        return (height-textLayout.getHeight()*gridScale)/2f;
    }

    @Override public int getBaseline(){
        // 固定尺寸的快速路径不需要创建 TextView 的原生布局。
        // 编辑器必须与我们绘制的布局对齐，首次打开时也一样。
        // The fixed-size fast path need not create TextView's native layout.
        // Editors must align with the layout we draw, including on the first open.
        prepareTextLayout();
        return Math.round(textTop()+textLayout.getLineBaseline(0)*gridScale);
    }

    @Override protected void onDraw(Canvas canvas){
        prepareTextLayout();
        // 布局边界必须保持整数以便 ListView 使用；文本在整个手势中沿用同一份未取整的
        // 几何。对它的 X 缩放或行内居中进行重新适配，会让它在收缩过程中变宽或跳动。
        // Layout bounds must remain integral for ListView; text uses the same
        // unrounded geometry throughout the gesture. Re-fitting its X scale or
        // centering in a rounded row makes it widen or jump during a shrink.
        float left=Float.isNaN(referencePadding)?getCompoundPaddingLeft():referencePadding*gridScale;
        int saved=canvas.save();
        // TextView 可能会滚动自己的单行布局以对齐短文本。
        // 我们的布局使用视口坐标，而 View 已经对这个 canvas 应用了 -scrollX/-scrollY。
        // 这里只撤销本单元格的原生偏移。
        // TextView may scroll its own single-line layout to align short text.
        // Our layout uses viewport coordinates, while View has already applied
        // -scrollX/-scrollY to this canvas. Undo only this cell's native offset.
        canvas.translate(getScrollX(),getScrollY());
        canvas.translate(left,textTop());
        canvas.scale(gridScale,gridScale);
        textLayout.draw(canvas);
        canvas.restoreToCount(saved);
    }
}
