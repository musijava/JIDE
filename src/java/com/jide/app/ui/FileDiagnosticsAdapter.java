package com.jide.app.ui;

import com.jide.app.editor.DiagnosticColors;
import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.animation.DecelerateInterpolator;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.TextView;

import com.jide.app.R;
import com.jide.app.toolchain.JavaToolchain;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class FileDiagnosticsAdapter extends BaseAdapter {
    interface Presentation {
        String relativePath(String path);
        CharSequence message(JavaToolchain.Problem problem);
    }

    private final Context context;
    private final ListView list;
    private final boolean dark;
    private final Presentation presentation;
    private final Runnable onSettled;
    private final LayoutInflater inflater;
    private List<Object> rows = Collections.emptyList();
    private FileDiagnosticsRows metadata = new FileDiagnosticsRows(rows);
    private ValueAnimator animator;
    private ViewTreeObserver.OnPreDrawListener pendingStart;
    private TransitionOverlay overlay;
    private Bitmap oldPixels, newPixels;
    private String activeKey;
    private boolean animating, applyingToggle, expanding, disposed;
    private float progress;
    private int headerPosition, regionTop, visibleHeight, anchorFirst, anchorTop;

    private static final class RowState {
        final String key;
        final boolean header;
        final FileDiagnosticBlockDrawable background;
        final View surface;
        RowState(String key, boolean header, FileDiagnosticBlockDrawable background, View surface) {
            this.key = key;
            this.header = header;
            this.background = background;
            this.surface = surface;
        }
    }

    private final View.OnLayoutChangeListener layoutListener = new View.OnLayoutChangeListener() {
        @Override public void onLayoutChange(View view, int l, int t, int r, int b,
                int oldL, int oldT, int oldR, int oldB) {
            if (animating && oldR > oldL && oldB > oldT
                    && (r - l != oldR - oldL || b - t != oldB - oldT)) cancelTransition(true);
        }
    };
    private final View.OnAttachStateChangeListener attachListener = new View.OnAttachStateChangeListener() {
        @Override public void onViewAttachedToWindow(View view) { }
        @Override public void onViewDetachedFromWindow(View view) { dispose(); }
    };

    FileDiagnosticsAdapter(Context context, ListView list, boolean dark,
            Presentation presentation, Runnable onSettled) {
        this.context = context;
        this.list = list;
        this.dark = dark;
        this.presentation = presentation;
        this.onSettled = onSettled;
        inflater = LayoutInflater.from(context);
        // 每个内嵌的文件行表面已经自行绘制自己的按下状态。
        // Each inset file surface already paints its own pressed state.
        list.setSelector(android.R.color.transparent);
        list.addOnLayoutChangeListener(layoutListener);
        list.addOnAttachStateChangeListener(attachListener);
        list.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView view, int state) {
                if (state != SCROLL_STATE_IDLE && animating) cancelTransition(true);
            }
            @Override public void onScroll(AbsListView view, int first, int visible, int total) {
                int top = list.getChildCount() == 0 ? 0 : list.getChildAt(0).getTop();
                if (animator != null && (first != anchorFirst || top != anchorTop))
                    cancelTransition(true);
            }
        });
        // 滚动或快速反向点击会先结束上一次过渡动画。
        // Scrolling or a rapid opposite click settles the previous transition first.
        list.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View view, MotionEvent event) {
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN && animating)
                    cancelTransition(true);
                return false;
            }
        });
    }

    boolean isAnimating() { return animating; }

    void submit(ProjectDiagnosticsModel model) {
        if (disposed) return;
        // 新的诊断快照会让所有旧的像素/位置假设失效。
        // A fresh diagnostic snapshot invalidates all old pixel/position assumptions.
        if (!applyingToggle) cancelTransition(false);
        rows = new ArrayList<Object>(model.rows);
        metadata = new FileDiagnosticsRows(rows);
        notifyDataSetChanged();
    }

    @Override public int getCount() { return rows.size(); }
    @Override public Object getItem(int position) { return rows.get(position); }
    @Override public long getItemId(int position) { return position; }
    @Override public int getViewTypeCount() { return 2; }
    @Override public int getItemViewType(int position) {
        return rows.get(position) instanceof ProjectDiagnosticsModel.Section ? 0 : 1;
    }
    @Override public boolean areAllItemsEnabled() { return false; }
    @Override public boolean isEnabled(int position) { return true; }

    private int color(int resource) { return context.getResources().getColor(resource); }
    private int dp(int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    @Override public View getView(int position, View convertView, ViewGroup parent) {
        Object item = rows.get(position);
        boolean header = item instanceof ProjectDiagnosticsModel.Section;
        View view = convertView == null ? inflater.inflate(header
                ? R.layout.item_project_error_group : R.layout.item_project_error, parent, false)
                : convertView;
        // 回收复用的行绝不能继承上一次过渡的位移或透明度。
        // Recycled rows must never inherit a previous transition's translation or opacity.
        view.setTranslationY(0f);
        view.setAlpha(1f);
        View surface = view.findViewById(header ? R.id.project_error_group_surface
                : R.id.project_error_row_surface);
        int normal = color(header ? (dark ? R.color.project_error_group_header_dark
                : R.color.project_error_group_header) : (dark ? R.color.project_error_group_surface_dark
                : R.color.project_error_group_surface));
        boolean warning;
        float closed = 0f;
        if (header) {
            ProjectDiagnosticsModel.Section section = (ProjectDiagnosticsModel.Section) item;
            bindHeader(view, section);
            warning = section.errors == 0;
            closed = section.collapsed ? 1f : 0f;
            if (animating && section.key.equals(activeKey))
                closed = FileDiagnosticsRows.closedFraction(progress, expanding);
        } else {
            JavaToolchain.Problem problem = (JavaToolchain.Problem) item;
            bindProblem(view, problem);
            warning = problem.warning;
        }
        int pressed = color(warning ? (dark ? R.color.project_warning_tint_dark : R.color.project_warning_tint)
                : (dark ? R.color.project_error_tint_dark : R.color.project_error_tint));
        FileDiagnosticBlockDrawable background = new FileDiagnosticBlockDrawable(normal, pressed,
                color(dark ? R.color.diagnostics_divider_dark : R.color.diagnostics_divider),
                (warning ? DiagnosticColors.WARNING : DiagnosticColors.ERROR), dp(3),
                dp(6), Math.max(1f, context.getResources().getDisplayMetrics().density),
                header, !header && metadata.lastInFile(position), closed);
        surface.setBackground(background);
        surface.setClipToOutline(true);
        view.setTag(new RowState(metadata.keyAt(position), header, background, surface));
        return view;
    }

    private void bindHeader(View header, ProjectDiagnosticsModel.Section section) {
        String location = presentation.relativePath(section.path);
        String name = section.path == null ? context.getString(R.string.project_errors_project)
                : new File(section.path).getName();
        if (location.endsWith(File.separator + name))
            location = location.substring(0, location.length() - name.length() - 1);
        TextView nameView = (TextView) header.findViewById(R.id.project_error_group_name);
        nameView.setText(name);
        nameView.setTextColor(color(dark ? R.color.settings_title_dark : R.color.settings_title));
        ((ImageView) header.findViewById(R.id.project_error_group_icon)).setImageResource(
                name.endsWith(".java") ? R.drawable.ic_file_java
                        : name.endsWith(".json") ? R.drawable.ic_file_json : R.drawable.ic_file_generic);
        TextView toggle = (TextView) header.findViewById(R.id.project_error_group_toggle);
        toggle.setVisibility(View.VISIBLE);
        toggle.setText(section.collapsed ? R.string.project_error_group_expand : R.string.project_error_group_collapse);
        toggle.setTextColor(color(dark ? R.color.diagnostics_text_dark : R.color.diagnostics_text));
        header.setContentDescription(name + " · " + toggle.getText() + " · " + section.count);
        boolean warning = section.errors == 0;
        TextView count = (TextView) header.findViewById(R.id.project_error_group_count);
        count.setText(section.warnings == 0 ? context.getString(R.string.project_errors_count, section.errors)
                : section.errors == 0 ? context.getString(R.string.project_warnings_count, section.warnings)
                : context.getString(R.string.project_diagnostics_count, section.errors, section.warnings));
        count.setTextColor(warning ? DiagnosticColors.WARNING : DiagnosticColors.ERROR);
        count.setBackgroundResource(warning
                ? (dark ? R.drawable.bg_project_warning_count_dark : R.drawable.bg_project_warning_count)
                : (dark ? R.drawable.bg_project_error_count_dark : R.drawable.bg_project_error_count));
        header.findViewById(R.id.project_error_group_accent).setBackground(null);
        TextView path = (TextView) header.findViewById(R.id.project_error_group_path);
        path.setText(location);
        path.setVisibility(location.equals(name) ? View.GONE : View.VISIBLE);
        path.setTextColor(color(dark ? R.color.settings_desc_dark : R.color.settings_desc));
    }

    private void bindProblem(View row, JavaToolchain.Problem problem) {
        TextView location = (TextView) row.findViewById(R.id.project_error_location);
        location.setText(problem.line <= 0 ? context.getString(R.string.project_errors_no_location)
                : problem.column <= 0 ? context.getString(R.string.project_errors_line, problem.line)
                : context.getString(R.string.project_errors_line_column_short, problem.line, problem.column));
        location.setContentDescription(problem.line <= 0 ? context.getString(R.string.project_errors_no_location)
                : problem.column <= 0 ? context.getString(R.string.project_errors_line, problem.line)
                : context.getString(R.string.project_errors_line_column, problem.line, problem.column));
        location.setTextColor(color(dark ? R.color.settings_desc_dark : R.color.settings_desc));
        TextView message = (TextView) row.findViewById(R.id.project_error_message);
        message.setText(presentation.message(problem));
        message.setTextColor(color(dark ? R.color.settings_title_dark : R.color.settings_title));
        ((ImageView) row.findViewById(R.id.project_error_row_icon)).setImageResource(problem.warning
                ? (dark ? R.drawable.ic_problem_warning_dark : R.drawable.ic_problem_warning)
                : R.drawable.ic_problem_error);
        row.findViewById(R.id.project_error_row_accent).setBackground(null);
        row.setContentDescription(context.getString(problem.warning ? R.string.diagnostic_warning
                : R.string.diagnostic_error) + " · " + problem.message + " · " + location.getContentDescription());
        row.setPadding(row.getPaddingLeft(), row.getPaddingTop(), row.getPaddingRight(), 0);
    }

    /**
     * 提交只改动扁平的模型数据; 截图与变换都受视口范围限制。
     * Commit changes only the flat model; screenshots and transforms are bounded by the viewport.
     */
    void toggleSection(final ProjectDiagnosticsModel.Section section, Runnable commit) {
        if (disposed) return;
        cancelTransition(false);
        expanding = section.collapsed;
        activeKey = section.key;
        progress = 0f;
        View header = visibleHeader(activeKey);
        if (header == null || list.getWidth() <= 0 || list.getHeight() <= 0) {
            commit.run();
            if (onSettled != null) onSettled.run();
            return;
        }
        regionTop = Math.max(list.getPaddingTop(), header.getBottom());
        int end = expanding ? list.getHeight() - list.getPaddingBottom() : visibleFileBottom(activeKey);
        oldPixels = snapshot(regionTop, end);
        visibleHeight = oldPixels == null ? 0 : oldPixels.getHeight();
        animating = true;
        applyingToggle = true;
        try { commit.run(); } finally { applyingToggle = false; }
        headerPosition = findHeaderPosition(activeKey);
        if (headerPosition < 0) {
            cancelTransition(true);
            return;
        }
        pendingStart = new ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                removePendingStart();
                if (!animating || disposed) return true;
                beginTransition();
                return true;
            }
        };
        list.getViewTreeObserver().addOnPreDrawListener(pendingStart);
        list.invalidate();
    }

    private View visibleHeader(String key) {
        for (int i = 0; i < list.getChildCount(); i++) {
            View child = list.getChildAt(i);
            Object tag = child.getTag();
            if (tag instanceof RowState) {
                RowState row = (RowState) tag;
                if (row.header && key.equals(row.key)) return child;
            }
        }
        return null;
    }

    private int findHeaderPosition(String key) {
        for (int i = 0; i < rows.size(); i++)
            if (rows.get(i) instanceof ProjectDiagnosticsModel.Section && key.equals(metadata.keyAt(i))) return i;
        return -1;
    }

    private int visibleFileBottom(String key) {
        int bottom = list.getHeight() - list.getPaddingBottom();
        int first = list.getFirstVisiblePosition();
        int header = findHeaderPosition(key);
        for (int i = 0; i < list.getChildCount(); i++) {
            int position = first + i;
            if (position <= header || position >= rows.size()) continue;
            if (key.equals(metadata.keyAt(position)) && metadata.lastInFile(position)) {
                // 最后一个较短的文件止于其末行, 而不是视口底部的空白区。
                // The final short file ends at its last row, not at the viewport's blank tail.
                bottom = Math.min(bottom, list.getChildAt(i).getBottom());
                break;
            }
            if (rows.get(position) instanceof ProjectDiagnosticsModel.Section) {
                bottom = Math.min(bottom, list.getChildAt(i).getTop());
                break;
            }
        }
        return Math.max(regionTop, bottom);
    }

    private Bitmap snapshot(int top, int bottom) {
        top = Math.max(0, top);
        bottom = Math.min(list.getHeight(), bottom);
        if (bottom <= top || list.getWidth() <= 0) return null;
        Bitmap bitmap = null;
        try {
            bitmap = Bitmap.createBitmap(list.getWidth(), bottom - top, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            canvas.translate(0f, -top);
            list.draw(canvas);
            return bitmap;
        } catch (OutOfMemoryError unavailable) {
            if (bitmap != null) bitmap.recycle();
            return null;
        } catch (RuntimeException unavailable) {
            if (bitmap != null) bitmap.recycle();
            return null;
        }
    }

    private void beginTransition() {
        View header = visibleHeader(activeKey);
        if (header == null) { cancelTransition(true); return; }
        regionTop = Math.max(list.getPaddingTop(), header.getBottom());
        if (expanding) {
            newPixels = snapshot(regionTop, visibleFileBottom(activeKey));
            visibleHeight = newPixels == null ? 0 : newPixels.getHeight();
        }
        // 截图失败时回退到最终模型, 不留下不可见的可交互行。
        // A failed screenshot falls back to the final model, without invisible interactive rows.
        if (visibleHeight <= 0 || (!expanding && oldPixels == null)) {
            cancelTransition(true);
            return;
        }
        anchorFirst = list.getFirstVisiblePosition();
        anchorTop = list.getChildCount() == 0 ? 0 : list.getChildAt(0).getTop();
        overlay = new TransitionOverlay();
        overlay.setBounds(0, 0, list.getWidth(), list.getHeight());
        list.getOverlay().add(overlay);
        final ValueAnimator transition = ValueAnimator.ofFloat(0f, 1f);
        animator = transition;
        transition.setDuration(240L);
        transition.setInterpolator(new DecelerateInterpolator());
        transition.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator animation) {
                if (animator != transition || disposed) return;
                progress = (Float) animation.getAnimatedValue();
                applyFrame();
            }
        });
        transition.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                if (animator == transition) cancelTransition(true);
            }
        });
        applyFrame();
        transition.start();
    }

    private void applyFrame() {
        int first = list.getFirstVisiblePosition();
        for (int i = 0; i < list.getChildCount(); i++) {
            View child = list.getChildAt(i);
            Object tag = child.getTag();
            if (!(tag instanceof RowState)) continue;
            RowState row = (RowState) tag;
            if (activeKey.equals(row.key)) {
                if (row.header) {
                    row.background.setClosedFraction(FileDiagnosticsRows.closedFraction(progress, expanding));
                    row.surface.invalidateOutline();
                } else if (expanding) child.setAlpha(0f);
            } else if (first + i > headerPosition) {
                child.setTranslationY(FileDiagnosticsRows.followingOffset(visibleHeight, progress, expanding));
                child.setAlpha(expanding ? progress : 1f);
            }
        }
        if (overlay != null) overlay.invalidateSelf();
    }

    private final class TransitionOverlay extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        @Override public void draw(Canvas canvas) {
            int save = canvas.save();
            canvas.clipRect(0, list.getPaddingTop(), list.getWidth(), list.getHeight() - list.getPaddingBottom());
            if (expanding) {
                if (newPixels != null) {
                    int region = canvas.save();
                    canvas.clipRect(0f, regionTop, list.getWidth(), regionTop + visibleHeight * progress);
                    paint.setAlpha(255);
                    canvas.drawBitmap(newPixels, 0f, regionTop, paint);
                    canvas.restoreToCount(region);
                }
                if (oldPixels != null) {
                    paint.setAlpha(Math.round(255f * (1f - progress)));
                    canvas.drawBitmap(oldPixels, 0f, regionTop + visibleHeight * progress, paint);
                }
            } else if (oldPixels != null) {
                canvas.clipRect(0f, regionTop, list.getWidth(), regionTop + visibleHeight * (1f - progress));
                paint.setAlpha(255);
                canvas.drawBitmap(oldPixels, 0f, regionTop, paint);
            }
            canvas.restoreToCount(save);
        }
        @Override public void setAlpha(int alpha) { }
        @Override public void setColorFilter(ColorFilter filter) { }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private void removePendingStart() {
        if (pendingStart == null) return;
        ViewTreeObserver observer = list.getViewTreeObserver();
        if (observer.isAlive()) observer.removeOnPreDrawListener(pendingStart);
        pendingStart = null;
    }

    private void cancelTransition(boolean settled) {
        boolean wasAnimating = animating;
        animating = false;
        removePendingStart();
        if (animator != null) {
            ValueAnimator previous = animator;
            animator = null;
            previous.removeAllListeners();
            previous.removeAllUpdateListeners();
            previous.cancel();
        }
        if (overlay != null) { list.getOverlay().remove(overlay); overlay = null; }
        for (int i = 0; i < list.getChildCount(); i++) {
            View child = list.getChildAt(i);
            child.setTranslationY(0f);
            child.setAlpha(1f);
            Object tag = child.getTag();
            if (tag instanceof RowState) {
                RowState row = (RowState) tag;
                if (row.header) {
                    int at = findHeaderPosition(row.key);
                    if (at >= 0) row.background.setClosedFraction(
                            ((ProjectDiagnosticsModel.Section) rows.get(at)).collapsed ? 1f : 0f);
                    row.surface.invalidateOutline();
                }
            }
        }
        if (oldPixels != null) { oldPixels.recycle(); oldPixels = null; }
        if (newPixels != null) { newPixels.recycle(); newPixels = null; }
        activeKey = null;
        list.invalidate();
        if (settled && wasAnimating && !disposed && onSettled != null) onSettled.run();
    }

    void dispose() {
        if (disposed) return;
        disposed = true;
        cancelTransition(false);
        list.removeOnLayoutChangeListener(layoutListener);
        list.removeOnAttachStateChangeListener(attachListener);
        list.setOnTouchListener(null);
        list.setOnScrollListener(null);
    }
}
