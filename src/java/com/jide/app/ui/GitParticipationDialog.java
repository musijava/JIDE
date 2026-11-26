package com.jide.app.ui;

import android.app.Activity;
import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.view.MotionEvent;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.HorizontalScrollView;
import android.widget.TextView;

import com.jide.app.R;
import com.jide.app.git.GitParticipation;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.IdentityHashMap;

final class GitParticipationDialog {
    interface Listener {
        void requestDirectory(String directory);
        void apply(List<String> exclusions);
    }

    private final Activity activity;
    private final boolean dark;
    private final Context context;
    private final Listener listener;
    private GitParticipationDraft draft = new GitParticipationDraft();
    private GitParticipationTree tree = new GitParticipationTree();
    private List<String> loadingDirectories = new ArrayList<>();
    private final List<Item> rows = new ArrayList<>();
    private final ChooserLayout body;
    private final TextView empty;
    private final FrameLayout viewport;
    private final Scrollbars scrollbars;
    private final OverflowScrollView list;
    private final OverflowHorizontalScrollView horizontal;
    private final TreeRows rowContainer;
    private final Map<String, View> rowViews = new LinkedHashMap<>();
    private final Map<View, Integer> naturalHeights = new IdentityHashMap<>();
    private final Map<View, Integer> naturalWidths = new IdentityHashMap<>();
    private final Map<String, GitParticipationDraft.DisplayState> selectionStates = new LinkedHashMap<>();
    private final List<View> changingRows = new ArrayList<>();
    private ValueAnimator branchAnimator;
    private View branchParent;
    private boolean branchCollapsing;
    private String pendingExpansionPath;
    private long request, revision;
    private boolean active, loading, applying, disposed, loadFailed, statusVisible, fromRight;

    GitParticipationDialog(Activity activity, boolean dark, Listener listener) {
        this.activity = activity;
        this.dark = dark;
        this.listener = listener;
        context = AppDialogs.context(activity, dark);
        body = new ChooserLayout();
        body.setPadding(0, dp(4), 0, 0);

        list = new OverflowScrollView(context);
        list.setFillViewport(true);
        // thumb 覆盖层共享树的视口，不另行预留一条通道。
        // The thumb overlay shares the tree viewport instead of reserving a lane.
        list.setPadding(0, 0, 0, 0);
        horizontal = new OverflowHorizontalScrollView(context);
        horizontal.setFillViewport(true);
        rowContainer = new TreeRows();
        horizontal.addView(rowContainer, new ViewGroup.LayoutParams(-2, -2));
        list.addView(horizontal, new ViewGroup.LayoutParams(-1, -2));
        empty = label("", 12);
        empty.setGravity(Gravity.CENTER);
        empty.setTextColor(muted());
        empty.setPadding(dp(4), dp(8), dp(4), dp(4));
        body.addView(empty, params(-1, -2));
        empty.setOnClickListener(view -> {
            if (isShowing() && !loading) listener.requestDirectory("");
        });
        viewport = new FrameLayout(context);
        GradientDrawable background = new GradientDrawable();
        background.setColor(surface());
        background.setCornerRadius(dp(6));
        viewport.setBackground(background);
        viewport.setClipToOutline(true);
        viewport.addView(list, new FrameLayout.LayoutParams(-1, -1));
        scrollbars = new Scrollbars();
        viewport.addView(scrollbars, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout.LayoutParams listSize = params(-1, 0);
        listSize.weight = 1;
        body.addView(viewport, listSize);
        render();
    }

    View view() { return body; }
    void setFromRight(boolean value) {
        if (disposed || fromRight == value) return;
        scrollbars.cancelDrag();
        fromRight = value;
        scrollbars.invalidate();
    }
    boolean isShowing() { return !disposed && active && !activity.isFinishing() && !activity.isDestroyed(); }
    boolean isLoaded() { return !disposed && tree.isLoaded() && draft.isLoaded(); }
    String directory() { return ""; }
    List<String> loadDirectories(String requested) {
        return loadDirectories(requested, false);
    }
    List<String> loadDirectories(String requested, boolean refresh) {
        List<String> paths = disposed ? new ArrayList<>() : tree.loadDirectories(requested);
        paths = new ArrayList<>(paths);
        if (!refresh) paths.removeIf(path -> !tree.needsRead(path));
        return paths;
    }

    void setActive(boolean value) {
        if (disposed || active == value) return;
        active = value;
        if (!active) { finishBranchAnimation(); scrollbars.cancelDrag(); }
        render();
    }

    long beginLoading(String path) {
        return beginLoading(path, false);
    }
    long beginLoading(String path, boolean refresh) {
        if (disposed) return request;
        loadingDirectories = loadDirectories(path, refresh);
        loading = true;
        ++request;
        render();
        return request;
    }

    boolean current(long ticket) {
        return !disposed && request == ticket && !activity.isFinishing() && !activity.isDestroyed();
    }

    void bind(long ticket, GitParticipation.Snapshot loaded) {
        List<GitParticipation.Snapshot> snapshots = new ArrayList<>();
        snapshots.add(loaded);
        bind(ticket, snapshots, new ArrayList<>());
    }

    void bind(long ticket, List<GitParticipation.Snapshot> snapshots, List<String> failedDirectories) {
        if (!current(ticket)) return;
        for (GitParticipation.Snapshot loaded : snapshots) {
            tree.bind(loaded);
            if (loaded != null && "".equals(loaded.directory)) {
                if (!draft.isLoaded()) draft.loadOnce(loaded.excludedPaths);
                else if (!draft.isDirty() && !applying) draft.restore(loaded.excludedPaths);
            }
        }
        for (String failed : failedDirectories) tree.fail(failed);
        loading = false;
        loadFailed = tree.failed("");
        String expansion = pendingExpansionPath;
        pendingExpansionPath = null;
        render(isShowing() && expansion != null && tree.expanded(expansion) ? expansion : null);
    }

    void finishLoading(long ticket, boolean success) {
        if (!current(ticket)) return;
        loading = false;
        if (!success) {
            pendingExpansionPath = null;
            for (String path : loadingDirectories) tree.fail(path);
        }
        loadFailed = tree.failed("");
        render();
    }

    boolean beginApplying() {
        if (disposed || applying || !isLoaded()) return false;
        applying = true;
        render();
        return true;
    }

    void finishApplying() {
        if (disposed) return;
        applying = false;
        render();
    }

    long revision() { return revision; }
    List<String> selection() { return new ArrayList<>(draft.exclusions()); }
    List<String> savedSelection() { return new ArrayList<>(draft.savedSelection()); }
    boolean isDirty() { return !disposed && draft.isDirty(); }

    void applied(List<String> persisted) {
        if (disposed) return;
        draft.markSaved(persisted);
        applying = false;
        render();
    }

    void applied() { applied(selection()); }

    void revert(long failedRevision, List<String> persisted) {
        if (disposed) return;
        if (revision == failedRevision) draft.restore(persisted);
        else draft.markSaved(persisted);
        applying = false;
        render();
    }

    void dispose() {
        if (disposed) return;
        disposed = true;
        ++request;
        finishBranchAnimation();
        scrollbars.cancelDrag();
        active = false;
        applying = loading = false;
        rows.clear();
        tree.clear();
        loadingDirectories.clear();
        pendingExpansionPath = null;
        draft = new GitParticipationDraft();
        for (View row : rowViews.values()) {
            row.animate().cancel();
            View arrow = row.findViewById(R.id.row_mark);
            if (arrow != null) arrow.animate().cancel();
        }
        rowContainer.removeAllViews();
        rowViews.clear();
        naturalHeights.clear();
        naturalWidths.clear();
        selectionStates.clear();
    }

    private void render() { render(null); }

    private void render(String animatedDirectory) {
        if (disposed) return;
        selectionStates.clear();
        List<Item> next = new ArrayList<>();
        for (GitParticipationTree.Row row : tree.rows())
            next.add(new Item(row.path, row.failed() ? "" : row.entry.name,
                    !row.failed() && row.entry.directory, row.entry, row.depth, row.failed()));
        boolean same = rows.size() == next.size();
        for (int index = 0; same && index < rows.size(); index++) same = key(rows.get(index)).equals(key(next.get(index)));
        if (!same || animatedDirectory != null) finishBranchAnimation();
        List<Item> before = new ArrayList<>(rows);
        rows.clear();
        rows.addAll(next);
        boolean collapsing = animatedDirectory != null && !tree.expanded(animatedDirectory);
        List<Item> display = collapsing ? before : next;
        if (branchAnimator == null) {
            Map<String, View> retained = new LinkedHashMap<>();
            for (int index = 0; index < display.size(); index++) {
                Item item = display.get(index);
                String key = key(item);
                View view = rowViews.get(key);
                boolean inserted = view == null;
                if (inserted) view = row(item, rowContainer);
                else bindRow(view, item);
                retained.put(key, view);
                if (view.getParent() != rowContainer) rowContainer.addView(view, index);
                else if (rowContainer.indexOfChild(view) != index) {
                    rowContainer.removeView(view);
                    rowContainer.addView(view, index);
                }
                boolean descendant = animatedDirectory != null && item.path.startsWith(animatedDirectory + "/");
                if (descendant && (collapsing || inserted)) {
                    changingRows.add(view);
                    if (collapsing) disableRow(view);
                    else {
                        view.getLayoutParams().height = 0;
                        view.setLayoutParams(view.getLayoutParams());
                        view.setAlpha(0f);
                    }
                }
            }
            for (View old : new ArrayList<>(rowViews.values())) if (!retained.containsValue(old)) {
                rowContainer.removeView(old);
                naturalHeights.remove(old);
                naturalWidths.remove(old);
            }
            rowViews.clear();
            rowViews.putAll(retained);
            if (animatedDirectory != null) animateBranch(animatedDirectory, collapsing);
        } else {
            // 加载中与已稳定的回调只更新 gate，不会截断进行中的分支动画。
            // Loading and settled callbacks update gates without truncating an in-flight branch animation.
            for (Item item : next) {
                View view = rowViews.get(key(item));
                if (view != null) bindRow(view, item);
            }
        }
        list.post(() -> { list.updateOverflow(); horizontal.updateOverflow(); });
        statusVisible = rows.isEmpty() || loadFailed;
        empty.setVisibility(statusVisible ? View.VISIBLE : View.GONE);
        empty.setText(loading && !tree.isLoaded() ? R.string.git_participation_loading : loadFailed ? R.string.git_participation_load_failed
                : R.string.git_participation_empty);
    }

    private View row(Item item, ViewGroup parent) {
        View row;
        if (item.failed) {
            row = label(activity.getString(R.string.git_participation_load_failed), 11);
            row.setLayoutParams(params(-2, -2));
        } else {
            LinearLayout treeRow = (LinearLayout) FileTreeRowStyle.inflate(context, parent);
            CheckBox check = new CheckBox(context);
            CompactChoiceStyle.apply(check, dark);
            check.setMinHeight(dp(32));
            check.setMinimumHeight(dp(32));
            treeRow.addView(check, 0, params(dp(32), dp(32)));
            row = treeRow;
        }
        bindRow(row, item);
        return row;
    }

    private void bindRow(View row, Item item) {
        if (item.failed) {
            TextView retry = (TextView) row;
            retry.setTextColor(muted());
            retry.setPadding(dp(42 + item.depth * 14), dp(6), dp(8), dp(6));
            retry.setEnabled(editable());
            retry.setOnClickListener(view -> {
                if (attachedEditable(view)) listener.requestDirectory(item.path);
            });
            measureNaturalRow(row);
            return;
        }
        boolean directory = item.directory;
        ImageView arrow = (ImageView) row.findViewById(R.id.row_mark);
        float rotation = arrow.getRotation();
        FileTreeRowStyle.bind(row, dark, item.name, directory, directory && tree.expanded(item.path),
                directory && tree.hasChildren(item.path), item.depth, false);
        if (row == branchParent && branchAnimator != null) arrow.setRotation(rotation);
        row.getLayoutParams().width = ViewGroup.LayoutParams.WRAP_CONTENT;
        TextView name = (TextView) row.findViewById(R.id.row_name);
        LinearLayout.LayoutParams nameSize = (LinearLayout.LayoutParams) name.getLayoutParams();
        nameSize.width = ViewGroup.LayoutParams.WRAP_CONTENT;
        nameSize.weight = 0;
        name.setSingleLine(true);
        name.setEllipsize(null);
        GitParticipationDraft.DisplayState state = selectionState(item.path, item.directory);
        String detail = detail(item, state);
        if (!detail.isEmpty()) name.setText(item.name + " · " + detail);
        CheckBox check = (CheckBox) ((LinearLayout) row).getChildAt(0);
        check.setContentDescription(activity.getString(R.string.git_participation_checkbox, item.name));
        check.setOnCheckedChangeListener(null);
        check.setChecked(state.anySelected);
        check.setEnabled(editable());
        check.setOnCheckedChangeListener((button, selected) -> {
            if (attachedEditable(row)) changeSelection(item, selected);
        });
        row.setEnabled(editable());
        row.setOnClickListener(view -> {
            if (!attachedEditable(view)) return;
            if (directory) {
                finishBranchAnimation();
                boolean wasExpanded = tree.expanded(item.path);
                if (!tree.toggle(item.path)) return;
                render(item.path);
                if (!wasExpanded && tree.needsRead(item.path)) {
                    pendingExpansionPath = item.path;
                    listener.requestDirectory(item.path);
                }
                arrow.animate().cancel();
                arrow.setRotation(wasExpanded ? 90f : 0f);
                arrow.animate().rotation(tree.expanded(item.path) ? 90f : 0f).setDuration(140).start();
            }
            else changeSelection(item, draft.excluded(item.path));
        });
        row.setContentDescription(activity.getString(R.string.git_participation_checkbox, item.name)
                + (detail.isEmpty() ? "" : " · " + detail));
        measureNaturalRow(row);
    }

    private boolean attachedEditable(View row) { return editable() && row.isEnabled() && row.getParent() == rowContainer; }
    private String key(Item item) { return (item.failed ? "!:" : item.entry == null ? "e:" : "t:") + item.path; }
    private void disableRow(View row) {
        row.setEnabled(false);
        if (row instanceof LinearLayout) ((LinearLayout) row).getChildAt(0).setEnabled(false);
    }
    private void measureNaturalRow(View row) {
        int height = row.getLayoutParams().height;
        int minimum = row.getMinimumWidth();
        row.setMinimumWidth(0);
        row.getLayoutParams().height = ViewGroup.LayoutParams.WRAP_CONTENT;
        row.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        naturalHeights.put(row, row.getMeasuredHeight());
        naturalWidths.put(row, row.getMeasuredWidth());
        row.getLayoutParams().height = height;
        row.setMinimumWidth(minimum);
    }

    /**
     * 被点击的行保持附着，只有它的后代块在变大或变小。
     * The clicked row stays attached while only its descendant block grows or shrinks.
     */
    private void animateBranch(String path, boolean collapsing) {
        branchParent = rowViews.get("t:" + path);
        branchCollapsing = collapsing;
        if (changingRows.isEmpty()) { branchParent = null; branchCollapsing = false; return; }
        final int count = changingRows.size();
        final int[] starts = new int[count], targets = new int[count];
        final float[] alphas = new float[count];
        for (int index = 0; index < count; index++) {
            View row = changingRows.get(index);
            int height = row.getLayoutParams().height;
            starts[index] = height >= 0 ? height : Math.max(row.getHeight(), naturalHeights.get(row));
            targets[index] = collapsing ? 0 : naturalHeights.get(row);
            alphas[index] = row.getAlpha();
        }
        final ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
        branchAnimator = animator;
        animator.setDuration(180);
        animator.setInterpolator(new DecelerateInterpolator());
        animator.addUpdateListener(animation -> {
            if (disposed || branchAnimator != animator) return;
            float fraction = (Float) animation.getAnimatedValue();
            for (int index = 0; index < changingRows.size(); index++) {
                View row = changingRows.get(index);
                ViewGroup.LayoutParams size = row.getLayoutParams();
                size.height = Math.round(starts[index] + (targets[index] - starts[index]) * fraction);
                row.setLayoutParams(size);
                row.setAlpha(alphas[index] + ((branchCollapsing ? 0f : 1f) - alphas[index]) * fraction);
            }
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                if (branchAnimator != animator) return;
                branchAnimator = null;
                finishChangingRows();
            }
        });
        animator.start();
    }

    private void finishBranchAnimation() {
        ValueAnimator animator = branchAnimator;
        branchAnimator = null;
        if (animator != null) animator.cancel();
        finishChangingRows();
    }
    private void finishChangingRows() {
        for (View row : changingRows) {
            if (branchCollapsing) {
                rowContainer.removeView(row);
                rowViews.values().remove(row);
                naturalHeights.remove(row);
                naturalWidths.remove(row);
            } else {
                row.getLayoutParams().height = ViewGroup.LayoutParams.WRAP_CONTENT;
                row.setLayoutParams(row.getLayoutParams());
                row.setAlpha(1f);
            }
        }
        changingRows.clear();
        branchParent = null;
        branchCollapsing = false;
    }

    /**
     * 显示由缓存的子项决定；缓存为空时使用默认状态，未读目录则使用规则。
     * Cached children determine display; an empty cache uses the default
     * and unread directories use rules.
     */
    private GitParticipationDraft.DisplayState selectionState(String path, boolean directory) {
        String key = (directory ? "d:" : "f:") + path;
        GitParticipationDraft.DisplayState state = selectionStates.get(key);
        if (state != null) return state;
        List<GitParticipationDraft.DisplayState> children = null;
        List<String> paths = directory ? tree.cachedChildren(path) : null;
        List<String> directories = directory ? tree.cachedDirectories(path) : null;
        if (paths != null && directories != null) {
            children = new ArrayList<>();
            for (String child : paths) children.add(selectionState(child, directories.contains(child)));
        }
        state = draft.displayState(path, directory, children);
        selectionStates.put(key, state);
        return state;
    }

    private String detail(Item item, GitParticipationDraft.DisplayState selected) {
        String detail = selected.partial ? activity.getString(R.string.git_participation_partial) : "";
        if (item.entry != null && item.entry.ignoredExternally)
            detail += (detail.isEmpty() ? "" : " · ") + activity.getString(R.string.git_participation_external);
        return detail;
    }

    private void changeSelection(Item item, boolean selected) {
        if (!editable() || !draft.setParticipating(item.path, selected, item.directory)) return;
        String ancestor = item.path;
        for (int slash = ancestor.lastIndexOf('/'); slash > 0; slash = ancestor.lastIndexOf('/')) {
            ancestor = ancestor.substring(0, slash);
            List<String> children = tree.cachedChildren(ancestor);
            if (children != null) draft.promoteDirectory(ancestor, children, tree.cachedDirectories(ancestor));
        }
        ++revision;
        List<String> frozen = selection();
        render();
        listener.apply(frozen);
    }

    private boolean editable() { return isShowing() && isLoaded(); }

    private final class TreeRows extends LinearLayout {
        TreeRows() { super(GitParticipationDialog.this.context); setOrientation(VERTICAL); }
        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int width = horizontal.getWidth();
            for (Integer natural : naturalWidths.values()) width = Math.max(width, natural);
            for (int index = 0; index < getChildCount(); index++) getChildAt(index).setMinimumWidth(width);
            super.onMeasure(widthSpec, heightSpec);
        }
        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            super.onLayout(changed, left, top, right, bottom);
            list.updateOverflow();
            horizontal.updateOverflow();
        }
    }

    private final class OverflowScrollView extends ScrollView {
        OverflowScrollView(Context context) {
            super(context);
            setVerticalScrollBarEnabled(false);
            setHorizontalScrollBarEnabled(false);
        }
        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            super.onLayout(changed, left, top, right, bottom);
            updateOverflow();
        }
        @Override protected void onScrollChanged(int x, int y, int oldX, int oldY) {
            super.onScrollChanged(x, y, oldX, oldY);
            updateOverflow();
        }
        void updateOverflow() {
            if (scrollbars != null) scrollbars.invalidate();
        }
    }
    private final class OverflowHorizontalScrollView extends HorizontalScrollView {
        OverflowHorizontalScrollView(Context context) {
            super(context);
            setVerticalScrollBarEnabled(false);
            setHorizontalScrollBarEnabled(false);
        }
        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            super.onMeasure(widthSpec, heightSpec);
            // 把最后一行滚动到覆盖的 6dp thumb 之上，留出 2dp 间隙。
            // Scroll the final row above the overlaid 6dp thumb, with 2dp clearance.
            int bottom = rowContainer.getMeasuredWidth() > getMeasuredWidth() ? dp(8) : 0;
            if (getPaddingBottom() != bottom) {
                setPadding(0, 0, 0, bottom);
                super.onMeasure(widthSpec, heightSpec);
            }
        }
        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            super.onLayout(changed, left, top, right, bottom);
            updateOverflow();
        }
        @Override protected void onScrollChanged(int x, int y, int oldX, int oldY) {
            super.onScrollChanged(x, y, oldX, oldY);
            updateOverflow();
        }
        void updateOverflow() {
            if (scrollbars != null) scrollbars.invalidate();
        }
    }

    /**
     * 两个 thumb 都使用文件树的拖动几何；原生滚动条保持禁用。
     * Both thumbs use the file-tree drag geometry; native scrollbars stay disabled.
     */
    private final class Scrollbars extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int axis, pointer = -1;
        private float grab;
        Scrollbars() {
            super(GitParticipationDialog.this.context);
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
        private FileTreeScrollbarGeometry geometry(boolean across) {
            int track = Math.max(0, (across ? getWidth() : getHeight()) - dp(8));
            int content = across ? rowContainer.getWidth() : horizontal.getHeight();
            int viewportSize = across ? horizontal.getWidth()
                    : Math.max(0, list.getHeight() - list.getPaddingTop() - list.getPaddingBottom());
            int range = getWidth() <= 0 || getHeight() <= 0 || viewportSize <= 0
                    ? 0 : Math.max(0, content - viewportSize);
            return new FileTreeScrollbarGeometry(track, track + range,
                    across ? horizontal.getScrollX() : list.getScrollY(),
                    activity.getResources().getDisplayMetrics().density);
        }
        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            FileTreeScrollbarGeometry vertical = geometry(false), across = geometry(true);
            float width = dp(6);
            if (vertical.scrollable()) {
                float left = fromRight ? 0 : getWidth() - width;
                paint.setColor(0x22000000);
                canvas.drawRect(left, vertical.trackTop, left + width, vertical.trackBottom, paint);
                paint.setColor(thumbColor(axis == 1));
                canvas.drawRect(left, vertical.top, left + width, vertical.bottom, paint);
            }
            if (across.scrollable()) {
                paint.setColor(thumbColor(axis == 2));
                float start = horizontalStart();
                canvas.drawRect(start + across.top, getHeight() - width, start + across.bottom, getHeight(), paint);
            }
        }
        private int thumbColor(boolean pressed) {
            return pressed ? color(R.color.database_table_cell_focus, R.color.database_table_cell_focus_dark)
                    : color(R.color.database_table_muted, R.color.database_table_muted_dark);
        }
        @Override public boolean onTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                if (!isShowing()) return false;
                FileTreeScrollbarGeometry vertical = geometry(false), across = geometry(true);
                boolean verticalLane = fromRight ? event.getX() >= 0 && event.getX() < dp(12)
                        : event.getX() >= getWidth() - dp(12) && event.getX() < getWidth();
                float acrossPosition = event.getX() - horizontalStart();
                if (verticalLane && event.getY() >= 0 && event.getY() < getHeight() - dp(8)
                        && vertical.hitsThumb(event.getY(), dp(6))) axis = 1;
                else if (event.getY() >= getHeight() - dp(12) && event.getY() < getHeight()
                        && acrossPosition >= 0 && acrossPosition < getWidth() - dp(8)
                        && across.hitsThumb(acrossPosition, dp(6))) axis = 2;
                else return false;
                pointer = event.getPointerId(0);
                FileTreeScrollbarGeometry geometry = axis == 1 ? vertical : across;
                grab = Math.max(0, Math.min(geometry.height, position(event, 0) - geometry.top));
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                View target = axis == 1 ? list : horizontal;
                MotionEvent down = MotionEvent.obtain(event);
                target.onTouchEvent(down);
                down.recycle();
                if (axis == 1) list.scrollTo(list.getScrollX(), list.getScrollY());
                else horizontal.scrollTo(horizontal.getScrollX(), horizontal.getScrollY());
                MotionEvent cancel = MotionEvent.obtain(event);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                target.onTouchEvent(cancel);
                cancel.recycle();
                invalidate();
                return true;
            }
            if (axis == 0) return false;
            if (action == MotionEvent.ACTION_MOVE) {
                int index = event.findPointerIndex(pointer);
                if (index >= 0) {
                    int scroll = geometry(axis == 2).scrollForDrag(position(event, index), grab);
                    if (axis == 1) list.scrollTo(list.getScrollX(), scroll);
                    else horizontal.scrollTo(scroll, horizontal.getScrollY());
                }
            } else if (action == MotionEvent.ACTION_POINTER_UP) {
                int lifted = event.getActionIndex();
                if (event.getPointerId(lifted) == pointer) {
                    int next = lifted == 0 ? 1 : 0;
                    if (next < event.getPointerCount()) {
                        pointer = event.getPointerId(next);
                        grab = position(event, next) - geometry(axis == 2).top;
                    } else cancelDrag();
                }
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) cancelDrag();
            invalidate();
            return true;
        }
        private float horizontalStart() { return fromRight ? dp(8) : 0; }
        private float position(MotionEvent event, int index) { return axis == 1 ? event.getY(index) : event.getX(index) - horizontalStart(); }
        void cancelDrag() {
            axis = 0;
            pointer = -1;
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
            invalidate();
        }
        @Override protected void onDetachedFromWindow() { cancelDrag(); super.onDetachedFromWindow(); }
    }

    /**
     * 树在可选的本地状态之后获得全部可用高度。
     * The tree gets all available height after its optional local status.
     */
    private final class ChooserLayout extends LinearLayout {
        ChooserLayout() { super(GitParticipationDialog.this.context); setOrientation(LinearLayout.VERTICAL); }
        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            if (getChildCount() == 2 && View.MeasureSpec.getMode(heightSpec) != View.MeasureSpec.UNSPECIFIED) {
                int height = View.MeasureSpec.getSize(heightSpec);
                setPadding(0, Math.min(dp(4), height), 0, 0);
                int available = Math.max(0, height - getPaddingTop());
                LinearLayout.LayoutParams statusSize = (LinearLayout.LayoutParams) empty.getLayoutParams();
                empty.measure(widthSpec, View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                statusSize.height = statusVisible ? Math.min(empty.getMeasuredHeight(), available) : 0;
                empty.setVisibility(statusSize.height > 0 ? View.VISIBLE : View.GONE);
            } else {
                ((LinearLayout.LayoutParams) empty.getLayoutParams()).height = ViewGroup.LayoutParams.WRAP_CONTENT;
                empty.setVisibility(statusVisible ? View.VISIBLE : View.GONE);
            }
            super.onMeasure(widthSpec, heightSpec);
        }
    }
    private TextView label(String value, int size) {
        TextView view = new TextView(context); view.setText(value); view.setTextSize(size); view.setTextColor(text()); return view;
    }
    private LinearLayout.LayoutParams params(int width, int height) { return new LinearLayout.LayoutParams(width, height); }
    private int dp(int value) { return Math.round(value * activity.getResources().getDisplayMetrics().density); }
    private int color(int light, int night) { return activity.getResources().getColor(dark ? night : light); }
    private int text() { return color(R.color.database_table_text, R.color.database_table_text_dark); }
    private int muted() { return color(R.color.database_table_muted, R.color.database_table_muted_dark); }
    private int surface() { return color(R.color.database_table_surface, R.color.database_table_surface_dark); }
    private static final class Item {
        final String path, name;
        final boolean directory;
        final GitParticipation.Entry entry;
        final int depth;
        final boolean failed;
        Item(String path, String name, boolean directory, GitParticipation.Entry entry, int depth, boolean failed) {
            this.path = path; this.name = name; this.directory = directory; this.entry = entry;
            this.depth = depth; this.failed = failed;
        }
    }
}
