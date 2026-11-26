package com.jide.app.editor;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.TextPaint;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupWindow;
import android.widget.TextView;
import com.jide.app.R;
import com.jide.app.lang.completion.CompletionPopupGeometry;
import com.jide.app.lang.completion.CompletionPresentation;
import com.jide.app.ui.FileTreeScrollbarGeometry;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;

public final class CompletionPopupWindow {
    public interface Listener {
        void choose(int position);
        void dismissed();
        default void interacting() { }
    }

    private final Context context;
    private final Listener listener;
    private final LookupListView list;
    private final LinearLayout container;
    private final PopupWindow window;
    private final RowsAdapter adapter = new RowsAdapter();
    private List<CompletionPresentation.Row> rows = Collections.emptyList();
    private List<CompletionPresentation.Row> sourceRows = Collections.emptyList();
    private List<CompletionPresentation.Row> formattedRows = Collections.emptyList();
    private String prefix = "";
    private EditorTheme theme;
    private boolean dark, caseSensitive, styled;
    private View anchor;
    private final View.OnAttachStateChangeListener attachment = new View.OnAttachStateChangeListener() {
        @Override public void onViewAttachedToWindow(View v) { }
        @Override public void onViewDetachedFromWindow(View v) { dismiss(); }
    };
    private int selected, rowHeight, typeWidth;
    private float textSize, detailSize, packageSize, measuredDensity, preferredWidth, maxTypeWidth;

    public CompletionPopupWindow(Context context, Listener listener) {
        this.context = context;
        this.listener = listener;
        list = new LookupListView(context);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setPadding(0, 0, 0, 0);
        list.setClipToPadding(true);
        list.setVerticalScrollBarEnabled(false);
        list.setScrollBarStyle(View.SCROLLBARS_INSIDE_OVERLAY);
        list.setDrawSelectorOnTop(true);
        list.setAdapter(adapter);
        container = new LinearLayout(context) {
            @Override public boolean dispatchTouchEvent(MotionEvent event) {
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) listener.interacting();
                return super.dispatchTouchEvent(event);
            }
        };
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(dp(1), dp(4), dp(1), dp(4));
        container.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        window = new PopupWindow(container, 1, 1, false);
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setOutsideTouchable(true);
        window.setInputMethodMode(PopupWindow.INPUT_METHOD_NEEDED);
        window.setElevation(dp(6));
        window.setOnDismissListener(() -> {
            list.invalidateInput();
            clearAnchor();
            clearRows();
            listener.dismissed();
        });
        list.setOnItemClickListener((parent, view, position, id) -> {
            if (!window.isShowing() || position < 0 || position >= rows.size()) return;
            Holder holder = view == null ? null : (Holder) view.getTag();
            if (holder == null || holder.row != rows.get(position)) return;
            listener.choose(position);
        });
        if (Build.VERSION.SDK_INT >= 23) window.setIsLaidOutInScreen(true);
    }

    public boolean isShowing() { return window.isShowing(); }

    public void dismiss() {
        list.invalidateInput();
        if (window.isShowing()) window.dismiss();
        clearAnchor();
        clearRows();
    }

    private void clearRows() {
        rows = Collections.emptyList();
        sourceRows = Collections.emptyList();
        formattedRows = Collections.emptyList();
    }

    /**
     * 行不可变；布局或前缀的更新可复用格式化结果，原始标识变化则不可复用。
     * Rows are immutable; layout/prefix updates can reuse formatting, raw identity changes cannot.
     */
    private List<CompletionPresentation.Row> compactRows(List<CompletionPresentation.Row> values) {
        boolean same = sourceRows.size() == values.size();
        for (int i = 0; same && i < values.size(); i++) same = sourceRows.get(i) == values.get(i);
        if (same) return formattedRows;
        List<CompletionPresentation.Row> formatted = CompletionPresentation.compactTypes(values);
        sourceRows = new ArrayList<CompletionPresentation.Row>(values);
        formattedRows = formatted;
        return formatted;
    }

    private void clearAnchor() {
        if (anchor != null) anchor.removeOnAttachStateChangeListener(attachment);
        anchor = null;
    }

    public void select(int position) {
        if (rows.isEmpty()) return;
        int next = Math.max(0, Math.min(position, rows.size() - 1));
        if (selected == next) { ensureSelectionVisible(); return; }
        selected = next;
        refreshVisibleRows();
        ensureSelectionVisible();
    }

    private void refreshVisibleRows() {
        int first = list.getFirstVisiblePosition();
        for (int i = 0; i < list.getChildCount() && first + i < rows.size(); i++)
            adapter.getView(first + i, list.getChildAt(i), list);
        list.invalidate();
    }

    /**
     * 只把被遮挡的部分移入可视区域；绝不把下一个键盘行放在顶部。
     * Move only the obscured part into view; never place the next keyboard row at the top.
     */
    private void ensureSelectionVisible() {
        if (!window.isShowing() || list.getChildCount() == 0 || list.getHeight() <= 0) return;
        View first = list.getChildAt(0);
        int top = first.getTop() + (selected - list.getFirstVisiblePosition()) * rowHeight;
        int bottom = top + rowHeight;
        int distance = top < 0 ? top : Math.max(0, bottom - list.getHeight());
        if (distance != 0) list.smoothScrollBy(distance, 120);
    }

    /**
     * 光标坐标相对编辑器视口局部计算，与该视口的滚动偏移无关。
     * Caret coordinates are local to the editor viewport, independent of its scroll offsets.
     */
    public void show(View anchor, List<CompletionPresentation.Row> values, int selection,
            String completionPrefix, boolean caseSensitive, boolean fixed, boolean darkTheme, EditorTheme editorTheme,
            float caretX, float caretTop, float caretBottom) {
        if (anchor == null || values == null || values.isEmpty() || anchor.getWindowToken() == null
                || anchor.getWidth() <= 0 || anchor.getHeight() <= 0 || !anchor.isShown()) {
            dismiss();
            return;
        }
        values = compactRows(values);
        boolean opening = !window.isShowing() || this.anchor != anchor;
        if (this.anchor != anchor) {
            clearAnchor();
            this.anchor = anchor;
            anchor.addOnAttachStateChangeListener(attachment);
        }
        String nextPrefix = completionPrefix == null ? "" : completionPrefix;
        boolean dataChanged = !rows.equals(values);
        boolean prefixChanged = !prefix.equals(nextPrefix) || this.caseSensitive != caseSensitive;
        boolean themeChanged = dark != darkTheme || theme != editorTheme;
        boolean changed = dataChanged || prefixChanged || themeChanged || selected != selection;
        int firstPosition = list.getFirstVisiblePosition();
        int firstTop = list.getChildCount() == 0 ? 0 : list.getChildAt(0).getTop();
        if (opening || dataChanged || prefixChanged) list.invalidateInput();
        if (dataChanged) rows = new ArrayList<CompletionPresentation.Row>(values);
        prefix = nextPrefix;
        this.caseSensitive = caseSensitive;
        theme = editorTheme;
        dark = darkTheme;
        selected = Math.max(0, Math.min(selection, rows.size() - 1));
        float sd = context.getResources().getDisplayMetrics().scaledDensity;
        float density = context.getResources().getDisplayMetrics().density;
        boolean metricsChanged = textSize != 12 * sd || measuredDensity != density;
        changed |= metricsChanged;
        textSize = 12 * sd;
        detailSize = 10 * sd;
        packageSize = 9 * sd;
        if (dataChanged || metricsChanged) {
            measuredDensity = density;
            Paint namePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            EditorFont.apply(namePaint, context);
            namePaint.setTextSize(textSize);
            Paint typePaint = new Paint(namePaint);
            typePaint.setTextSize(detailSize);
            Paint packagePaint = new Paint(namePaint);
            packagePaint.setTextSize(packageSize);
            TextPaint boldNamePaint = new TextPaint(namePaint);
            new StyleSpan(Typeface.BOLD).updateMeasureState(boldNamePaint);
            Paint.FontMetrics font = namePaint.getFontMetrics();
            Paint.FontMetrics boldFont = boldNamePaint.getFontMetrics();
            float fontHeight = Math.max(font.descent, boldFont.descent)
                    - Math.min(font.ascent, boldFont.ascent);
            rowHeight = Math.max(dp(30), (int) Math.ceil(fontHeight) + dp(10));
            preferredWidth = dp(220);
            maxTypeWidth = 0;
            TextWidths names = new TextWidths(namePaint);
            TextWidths boldNames = new TextWidths(boldNamePaint);
            TextWidths types = new TextWidths(typePaint);
            TextWidths packages = new TextWidths(packagePaint);
            float widthCap = dp(520), horizontalPadding = dp(64);
            for (CompletionPresentation.Row row : rows) {
                float type = types.measure(row.type);
                if (preferredWidth < widthCap) {
                    preferredWidth = Math.min(widthCap, Math.max(preferredWidth,
                            (row.boldName ? boldNames : names).measure(row.name)
                            + names.measure(row.parameters)
                            + packages.measure(row.tail) + type + horizontalPadding));
                }
                maxTypeWidth = Math.max(maxTypeWidth, type);
            }
        }
        Rect frame = new Rect();
        anchor.getWindowVisibleDisplayFrame(frame);
        int[] screen = new int[2];
        anchor.getLocationOnScreen(screen);
        if (frame.width() <= 0 || frame.height() <= 0)
            frame.set(screen[0], screen[1], screen[0] + anchor.getWidth(), screen[1] + anchor.getHeight());
        // 将查找范围同时限制在本编辑器以及 IME 上方的可见区域内。
        // Restrict the lookup to this editor as well as the visible area above the IME.
        if (!frame.intersect(screen[0], screen[1], screen[0] + anchor.getWidth(), screen[1] + anchor.getHeight())) {
            dismiss();
            return;
        }
        CompletionPopupGeometry.Bounds bounds = CompletionPopupGeometry.lookupBounds(
                frame.left, frame.top, frame.right, frame.bottom,
                screen[0] + caretX, screen[1] + caretTop, screen[1] + caretBottom,
                Math.min(preferredWidth, dp(520)), rowHeight, rows.size(), fixed, density);
        if (bounds.width <= 0 || bounds.height <= 0) { dismiss(); return; }
        int nextTypeWidth = Math.max(0, Math.min((int) Math.ceil(maxTypeWidth), (int) (bounds.width * .32f)));
        changed |= typeWidth != nextTypeWidth;
        typeWidth = nextTypeWidth;
        if (!styled || themeChanged) {
            GradientDrawable background = new GradientDrawable();
            background.setColor(dark ? 0xFF3C3F41 : 0xFFFFFFFF);
            background.setCornerRadius(dp(6));
            background.setStroke(dp(1), dark ? 0xFF606366 : 0xFFB8BDC3);
            container.setBackground(background);
            container.setClipToOutline(true);
            list.setSelector(rowInset(new RippleDrawable(ColorStateList.valueOf(
                    dark ? 0x40FFFFFF : 0x302A6CD8), null, rowShape(Color.WHITE))));
            styled = true;
        }
        if (opening || dataChanged || metricsChanged) {
            adapter.notifyDataSetChanged();
            // 重新打开的查找从初始状态开始；原地更新则保留其可见锚点。
            // A reopened lookup starts fresh; an in-place update retains its visible anchor.
            list.setSelectionFromTop(opening ? 0 : Math.min(firstPosition, rows.size() - 1),
                    opening ? 0 : firstTop);
            list.ensureAfterLayout = !opening;
            if (!opening) list.requestLayout();
        } else if (changed) refreshVisibleRows();
        int x = bounds.left, y = bounds.top;
        if (Build.VERSION.SDK_INT < 23) {
            int[] inWindow = new int[2];
            anchor.getLocationInWindow(inWindow);
            x -= screen[0] - inWindow[0];
            y -= screen[1] - inWindow[1];
        }
        if (window.isShowing()) window.update(x, y, bounds.width, bounds.height);
        else {
            window.setWidth(bounds.width);
            window.setHeight(bounds.height);
            window.showAtLocation(anchor, Gravity.TOP | Gravity.LEFT, x, y);
        }
        if (!opening && changed && !dataChanged && !metricsChanged) ensureSelectionVisible();
    }

    /**
     * 每次绘制由一次测量过程给出精确宽度；空列没有前进宽度。
     * One measurement pass owns each paint's exact widths; empty columns have no advance.
     */
    private static final class TextWidths {
        private final Paint paint;
        private final HashMap<String, Float> values = new HashMap<String, Float>();

        TextWidths(Paint paint) { this.paint = paint; }

        float measure(String text) {
            if (text.isEmpty()) return 0;
            Float known = values.get(text);
            if (known != null) return known.floatValue();
            float width = paint.measureText(text);
            values.put(text, width);
            return width;
        }
    }

    private int dp(float value) {
        return Math.max(1, Math.round(value * context.getResources().getDisplayMetrics().density));
    }

    private GradientDrawable rowShape(int color) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(6));
        return shape;
    }

    /**
     * 列表行与其原生按压选择器共用同一内缩，且不额外绘制分隔线。
     * List rows and their native press selector share one inset, with no extra dividers.
     */
    private Drawable rowInset(Drawable drawable) {
        return new InsetDrawable(drawable, dp(4), dp(1), dp(4), dp(1)) {
            @Override public boolean getPadding(Rect padding) {
                // AbsListView 用 drawable 的 padding 扩大选择器边界，从而抵消了内缩。
                // 行内容本身已带有 padding；这层包装只负责绘制时的内缩。
                // AbsListView expands selector bounds by drawable padding, canceling the inset.
                // Row content already owns its padding; this wrapper only insets the painting.
                padding.set(0, 0, 0, 0);
                return false;
            }
        };
    }

    private TextView text() {
        TextView text = new TextView(context);
        EditorFont.apply(text);
        text.setSingleLine(true);
        text.setIncludeFontPadding(false);
        text.setEllipsize(TextUtils.TruncateAt.END);
        text.setGravity(Gravity.CENTER_VERTICAL);
        text.setTextDirection(View.TEXT_DIRECTION_LTR);
        return text;
    }

    /**
     * 浮层只负责滑块拖动；原生行按压、滚动与 fling 都保持原生处理。
     * The overlay owns only thumb drags; native row presses, scrolling and flings stay native.
     */
    private final class LookupListView extends ListView {
        private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int thumbPointer = -1;
        private float thumbGrab;
        private boolean ensureAfterLayout;
        private long inputEpoch, callbackEpoch = -1;
        private boolean nativeGesture, discardGesture;
        private final List<InputCallback> inputCallbacks = new ArrayList<InputCallback>();

        LookupListView(Context context) { super(context); }

        // AbsListView 在 mTouchModeReset 中投递 UP 点击，cancelPendingInputEvents 不会移除它。
        // 因此要把原生输入回调限定在它们入队时所属的绑定内。
        // AbsListView posts its UP click in mTouchModeReset, which cancelPendingInputEvents
        // does not remove. Scope native input callbacks to the binding they were queued for.
        private final class InputCallback implements Runnable {
            final Runnable action;
            final long epoch;
            InputCallback(Runnable action, long epoch) { this.action = action; this.epoch = epoch; }
            @Override public void run() {
                inputCallbacks.remove(this);
                if (epoch != inputEpoch) return;
                long previous = callbackEpoch;
                callbackEpoch = epoch;
                try { action.run(); } finally { callbackEpoch = previous; }
            }
        }

        private Runnable inputCallback(Runnable action) {
            if (callbackEpoch < 0 || inputCallbacks == null) return action;
            InputCallback callback = new InputCallback(action, callbackEpoch);
            inputCallbacks.add(callback);
            return callback;
        }

        @Override public boolean post(Runnable action) { return super.post(inputCallback(action)); }
        @Override public boolean postDelayed(Runnable action, long delayMillis) {
            return super.postDelayed(inputCallback(action), delayMillis);
        }

        @Override public boolean removeCallbacks(Runnable action) {
            boolean removed = super.removeCallbacks(action);
            if (inputCallbacks != null) for (int i = inputCallbacks.size() - 1; i >= 0; i--) {
                InputCallback callback = inputCallbacks.get(i);
                if (callback.action == action) {
                    removed |= super.removeCallbacks(callback);
                    inputCallbacks.remove(i);
                }
            }
            return removed;
        }

        private boolean nativeTouch(MotionEvent event) {
            long previous = callbackEpoch;
            callbackEpoch = inputEpoch;
            try { return super.onTouchEvent(event); } finally { callbackEpoch = previous; }
        }

        void invalidateInput() {
            inputEpoch++;
            discardGesture |= nativeGesture || thumbPointer >= 0;
            nativeGesture = false;
            cancelPendingInputEvents();
            for (InputCallback callback : inputCallbacks) super.removeCallbacks(callback);
            inputCallbacks.clear();
            // CANCEL 可能投递原生的滚动缓存清理，这部分新 epoch 的工作要保留。
            // CANCEL can post native scrolling-cache cleanup; retain that new-epoch work.
            MotionEvent cancel = MotionEvent.obtain(0, 0, MotionEvent.ACTION_CANCEL, 0, 0, 0);
            nativeTouch(cancel);
            cancel.recycle();
            cancelThumbDrag();
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            super.onLayout(changed, left, top, right, bottom);
            if (ensureAfterLayout) {
                ensureAfterLayout = false;
                ensureSelectionVisible();
            }
        }

        private FileTreeScrollbarGeometry thumbGeometry() {
            int viewport = Math.max(0, getHeight());
            View first = getChildCount() == 0 ? null : getChildAt(0);
            long offset = first == null ? 0 : (long) getFirstVisiblePosition() * rowHeight - first.getTop();
            int content = (int) Math.min(Integer.MAX_VALUE, (long) rowHeight * rows.size());
            return new FileTreeScrollbarGeometry(viewport, content,
                    (int) Math.max(0, Math.min(Integer.MAX_VALUE, offset)),
                    context.getResources().getDisplayMetrics().density, 0f);
        }

        @Override protected void dispatchDraw(Canvas canvas) {
            super.dispatchDraw(canvas);
            FileTreeScrollbarGeometry geometry = thumbGeometry();
            if (!geometry.scrollable()) return;
            thumbPaint.setColor(thumbPointer >= 0 ? 0xFF4B8BF5 : (dark ? 0xFF969A9F : 0xFF8A8F98));
            float left = Math.max(0, getWidth() - dp(6));
            float radius = (getWidth() - left) / 2f;
            canvas.drawRoundRect(left, geometry.top, getWidth(), geometry.bottom,
                    radius, radius, thumbPaint);
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                discardGesture = false;
                cancelThumbDrag();
                FileTreeScrollbarGeometry geometry = thumbGeometry();
                if (event.getPointerCount() == 1 && event.getX() >= getWidth() - dp(12)
                        && event.getX() < getWidth() && geometry.hitsThumb(event.getY(), dp(6))) {
                    thumbPointer = event.getPointerId(0);
                    ensureAfterLayout = false;
                    thumbGrab = Math.max(0, Math.min(geometry.height, event.getY() - geometry.top));
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                    // 先停止原生 fling，再映射拖动。
                    // Stop a native fling before mapping the drag.
                    smoothScrollBy(0, 0);
                    MotionEvent cancel = MotionEvent.obtain(event);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    nativeTouch(cancel);
                    cancel.recycle();
                    invalidate();
                    return true;
                }
            }
            if (discardGesture) {
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) discardGesture = false;
                return true;
            }
            if (thumbPointer < 0) {
                if (action == MotionEvent.ACTION_DOWN) nativeGesture = true;
                else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) nativeGesture = false;
                return nativeTouch(event);
            }
            if (action == MotionEvent.ACTION_MOVE) {
                int pointer = event.findPointerIndex(thumbPointer);
                FileTreeScrollbarGeometry geometry = thumbGeometry();
                if (pointer < 0 || !geometry.scrollable()) cancelThumbDrag();
                else {
                    int offset = geometry.scrollForDrag(event.getY(pointer), thumbGrab);
                    setSelectionFromTop(offset / rowHeight, -(offset % rowHeight));
                }
            } else if (action == MotionEvent.ACTION_POINTER_UP) {
                int lifted = event.getActionIndex();
                if (event.getPointerId(lifted) == thumbPointer) {
                    int next = lifted == 0 ? 1 : 0;
                    if (next < event.getPointerCount()) {
                        thumbPointer = event.getPointerId(next);
                        thumbGrab = event.getY(next) - thumbGeometry().top;
                    } else cancelThumbDrag();
                }
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) cancelThumbDrag();
            invalidate();
            return true;
        }

        void cancelThumbDrag() {
            ensureAfterLayout = false;
            if (thumbPointer < 0) return;
            thumbPointer = -1;
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
            invalidate();
        }

        @Override protected void onDetachedFromWindow() {
            invalidateInput();
            super.onDetachedFromWindow();
        }
    }

    private final class RowsAdapter extends BaseAdapter {
        @Override public int getCount() { return rows.size(); }
        @Override public Object getItem(int position) { return rows.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public View getView(int position, View convertView, ViewGroup parent) {
            Holder holder;
            if (convertView == null) {
                LinearLayout row = new LinearLayout(context);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setPadding(dp(12), dp(1), dp(14), dp(1));
                row.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
                holder = new Holder();
                holder.icon = new ImageView(context);
                LinearLayout.LayoutParams icon = new LinearLayout.LayoutParams(dp(16), dp(16));
                icon.rightMargin = dp(8);
                row.addView(holder.icon, icon);
                holder.label = text();
                row.addView(holder.label, new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.MATCH_PARENT, 1));
                holder.type = text();
                holder.type.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
                row.addView(holder.type, new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.MATCH_PARENT));
                row.setTag(holder);
                convertView = row;
            } else holder = (Holder) convertView.getTag();
            CompletionPresentation.Row item = rows.get(position);
            holder.row = item;
            boolean active = position == selected;
            int foreground = dark ? 0xFFA9B7C6 : 0xFF202124;
            int secondary = dark ? 0xFF969A9F : 0xFF73777D;
            convertView.setBackground(rowInset(rowShape(active ? 0x332A6CD8 : Color.TRANSPARENT)));
            convertView.setMinimumHeight(rowHeight);
            convertView.setLayoutParams(new android.widget.AbsListView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, rowHeight));
            holder.icon.setImageResource(iconResource(item.icon, item.staticMember, dark));
            holder.label.setTextSize(TypedValue.COMPLEX_UNIT_PX, textSize);
            holder.label.setTextColor(foreground);
            SpannableString label = new SpannableString(item.label());
            if (item.boldName && item.name.length() > 0)
                label.setSpan(new StyleSpan(Typeface.BOLD), 0, item.name.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            if (item.name.length() < label.length()) label.setSpan(new ForegroundColorSpan(secondary),
                    item.name.length(), label.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            if (item.tail.length() > 0) label.setSpan(new RelativeSizeSpan(packageSize / textSize),
                    item.name.length() + item.parameters.length(), label.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            int matched = CompletionPresentation.matchingPrefixLength(item.name, prefix, caseSensitive);
            if (matched > 0) label.setSpan(new ForegroundColorSpan(0xFF538AF9),
                    0, matched, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            holder.label.setText(label);
            holder.type.setTextSize(TypedValue.COMPLEX_UNIT_PX, detailSize);
            holder.type.setTextColor(secondary);
            holder.type.setText(item.type);
            LinearLayout.LayoutParams type = (LinearLayout.LayoutParams) holder.type.getLayoutParams();
            type.width = typeWidth;
            type.leftMargin = typeWidth > 0 ? dp(12) : 0;
            holder.type.setLayoutParams(type);
            convertView.setContentDescription(item.label() + (item.type.length() > 0 ? ", " + item.type : ""));
            return convertView;
        }
    }

    private static int iconResource(int icon, boolean staticMember, boolean dark) {
        if (icon == CompletionPresentation.CLASS) return dark ? R.drawable.ic_completion_class_dark : R.drawable.ic_completion_class;
        if (icon == CompletionPresentation.METHOD) return staticMember
                ? (dark ? R.drawable.ic_completion_method_static_dark : R.drawable.ic_completion_method_static)
                : (dark ? R.drawable.ic_completion_method_dark : R.drawable.ic_completion_method);
        if (icon == CompletionPresentation.FIELD) return staticMember
                ? (dark ? R.drawable.ic_completion_field_static_dark : R.drawable.ic_completion_field_static)
                : (dark ? R.drawable.ic_completion_field_dark : R.drawable.ic_completion_field);
        if (icon == CompletionPresentation.VARIABLE) return dark ? R.drawable.ic_completion_variable_dark : R.drawable.ic_completion_variable;
        return dark ? R.drawable.ic_completion_keyword_dark : R.drawable.ic_completion_keyword;
    }

    private static final class Holder {
        ImageView icon;
        TextView label, type;
        CompletionPresentation.Row row;
    }
}
