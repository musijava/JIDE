package com.jide.app.ui;

import android.app.AlertDialog;
import android.content.Context;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.res.ColorStateList;
import android.content.DialogInterface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.EditText;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.HorizontalScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.HashSet;
import java.util.Set;
import java.util.ArrayList;
import java.util.List;
import java.util.IdentityHashMap;
import com.jide.app.R;
import com.jide.app.project.FileTreeOrder;
import com.jide.app.project.ProjectFiles;
import com.jide.app.project.TabModel;
import com.jide.app.project.JavaSourceTemplate;
import com.jide.app.project.ProjectSourceModel;
import com.jide.app.util.JavaLevel;

public final class FileTreePanel {

    public interface Listener {
        void onOpenFile(File f);

        /**
         * 文件树已重命名文件或目录；调用方同步打开标签的保存路径。
         * The tree renamed a file or directory; the caller syncs the open tabs' save paths.
         */
        void onRenamed(File before, File after);

        /**
         * 文件树已删除文件或目录；调用方处理仍打开的编辑缓冲区。
         * The tree deleted a file or directory; the caller handles the buffers still open.
         */
        void onDeleted(File file);

        /**
         * Java 文件重命名由 Activity 同步磁盘和编辑缓冲；回调可从工作线程返回。
         * `Activity` syncs disk and edit buffers for a Java file rename; the callback may arrive on a
         * worker thread.
         */
        void onRequestJavaRename(File before, String fullName, boolean updateSymbols, RenameCallback callback);

        /**
         * 文件树改动磁盘内容(新建/重命名/删除)，或用户手动刷新之后回调。
         * Called after the tree changes disk content (create/rename/delete) or the user refreshes manually.
         *
         * `lib/` 里的 jar 变(删掉一个 jar、把 jar 改名成别的后缀、把别的文件改成 `.jar`, 依赖就变了),
         * 上层据此重新核对 lib 指纹并重载类路径
         * A jar change under `lib/` (a jar deleted, a jar renamed to another suffix, another file renamed
         * to `.jar`) changes the dependencies, so the caller rechecks the lib fingerprint and reloads the
         * classpath.
         */
        void onTreeChanged();
    }

    public interface RenameCallback {
        void onSuccess(File renamed);
        void onFailure(String message);
        default boolean isCancelled() { return false; }
        default void onCommitStarted() { }
    }

    public interface WidthListener {
        void onWidthChanged(int widthPx);
    }

    private final Context mContext;
    private final Listener mListener;
    private boolean mMutationsBlocked;
    private final LayoutInflater mInflater;
    private final float mDensity;

    private final FrameLayout mWrap;
    private final ScrollView mScroll;
    private final int mScrollBasePaddingBottom;
    private final HorizontalScrollView mHScroll;
    private final FileTreePullRefreshLayout mPullRefresh;
    private final FileTreeScrollbarView mScrollbar;
    private final LinearLayout mRows;
    private final TextView mTitle;
    private final TextView mSubtitle;
    private final View mEdge;
    private final LinearLayout mHeader;

    private final View mDividerTop;
    private final ImageView mCollapseAll, mRefresh, mMore;
    /**
     * 当前是否深色主题(行是重建的, 新建的行要按当前主题着色)
     * Whether the theme is dark; rows are rebuilt, so new rows must be colored by the current theme.
     */
    private boolean mDark;
    /**
     * 自然宽度从不包含用于填满当前视口的最小宽度。
     * Natural widths never include the minimum width that fills the current viewport.
     */
    private final IdentityHashMap<View, Integer> mNaturalRowWidths = new IdentityHashMap<View, Integer>();
    private final IdentityHashMap<View, Integer> mNaturalRowHeights = new IdentityHashMap<View, Integer>();
    private final IdentityHashMap<View, Integer> mRowDepths = new IdentityHashMap<View, Integer>();
    private final List<View> mChangingRows = new ArrayList<View>();
    private android.animation.ValueAnimator mBranchAnimator;
    private View mBranchParent;
    private boolean mBranchCollapsing;
    private int mTreeGeneration;
    private int mContentWidthPx;
    /**
     * 内容变窄时保留用户宽度，新内容需要更多空间时再变宽。
     * User widths stay when content shrinks and grow when new content requires more space.
     */
    private boolean mUserWidth;
    private int mViewportWidthPx;
    private boolean mViewportMeasured;
    private int mUserRatioPermille;
    /**
     * 折叠箭头旋转到展开态的角度(▸ -> ▾)
     * Angle the folder arrow rotates to for the expanded state (▸ -> ▾).
     */
    private static final float ARROW_EXPANDED_DEG = 90f;
    private static final int ARROW_ANIM_MS = 140;
    private static final int BRANCH_ANIM_MS = 180;

    private final Set<String> mExpanded = new HashSet<String>();
    private File mRootDir;
    private File mSourceRoot;
    private String mJavaIndent = "    ";
    private int mJavaSourceLevel = JavaLevel.DEFAULT;
    private int mSortMode = FileTreeOrder.SORT_NAME;
    private File mSelected;
    private int mWidthPx;
    private boolean mFromRight;
    private int mAnimationGeneration;
    private WidthListener mWidthListener;

    public FileTreePanel(Context context, Listener listener) {
        mContext = context;
        mListener = listener;
        mInflater = LayoutInflater.from(context);
        mDensity = context.getResources().getDisplayMetrics().density;
        mViewportWidthPx = context.getResources().getDisplayMetrics().widthPixels;
        mWidthPx = SidebarGeometry.defaultWidthPx(mViewportWidthPx, mDensity);

        mWrap = (FrameLayout) mInflater.inflate(R.layout.panel_file_tree, null, false);
        mScroll = (ScrollView) mWrap.findViewById(R.id.panel_scroll);
        mScrollBasePaddingBottom = mScroll.getPaddingBottom();
        mScroll.setClipToPadding(false);
        mHScroll = (HorizontalScrollView) mWrap.findViewById(R.id.panel_hscroll);
        mPullRefresh = (FileTreePullRefreshLayout) mWrap.findViewById(R.id.panel_pull_refresh);
        mPullRefresh.bind(mScroll, new FileTreePullRefreshLayout.OnRefreshListener() {
            @Override public void onRefresh() {
                if (mutationsBlocked()) return;
                refresh();
                mListener.onTreeChanged();
            }
        });
        mScrollbar = (FileTreeScrollbarView) mWrap.findViewById(R.id.panel_scrollbar);
        mScrollbar.bind(mScroll, mHScroll);
        mRows = (LinearLayout) mWrap.findViewById(R.id.panel_rows);
        mTitle = (TextView) mWrap.findViewById(R.id.panel_title);
        mSubtitle = (TextView) mWrap.findViewById(R.id.panel_subtitle);
        mEdge = mWrap.findViewById(R.id.panel_edge);
        mHeader = (LinearLayout) mWrap.findViewById(R.id.panel_header);

        mDividerTop = mWrap.findViewById(R.id.panel_divider_top);
        mCollapseAll = (ImageView) mWrap.findViewById(R.id.panel_collapse_all);
        mCollapseAll.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { collapseAll(); }
        });
        mRefresh = (ImageView) mWrap.findViewById(R.id.panel_refresh);
        mWrap.findViewById(R.id.panel_refresh).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (mutationsBlocked()) return;
                mPullRefresh.requestRefresh();
            }
        });
        mMore = (ImageView) mWrap.findViewById(R.id.panel_more);
        mMore.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View anchor) { showPanelMenu(anchor); }
        });
        // 构造时就按当前主题着色(图标色也在这里)
        // Colors follow the current theme at construction, icon colors included.
        applyThemeColors();
    }

    // 对外 API
    // Public API

    public View view() { return mWrap; }

    /**
     * 每次写回调都重新复查，包括 Git 操作前弹出的对话框。
     * Recheck at every write callback, including dialogs opened before a Git operation.
     */
    public void setMutationsBlocked(boolean blocked) { mMutationsBlocked = blocked; }

    private boolean mutationsBlocked() {
        return mMutationsBlocked || GitWorkspace.hasWorktreeOperation();
    }

    public void setSourceRoot(File root) { mSourceRoot = root; }
    public void setJavaIndent(String indent) { mJavaIndent = indent == null ? "    " : indent; }
    public void setJavaSourceLevel(int level) { mJavaSourceLevel = JavaLevel.normalize(level); }

    public void setSortMode(int mode) {
        int normalized = FileTreeOrder.normalizeSortMode(mode);
        if (mSortMode == normalized) return;
        mSortMode = normalized;
        refresh();
    }

    private void showPanelMenu(View anchor) {
        new ThemePopupMenu(mContext, mDark)
                .add(R.string.set_file_tree_sort, new Runnable() {
                    @Override public void run() { showSortOptions(); }
                })
                .show(anchor, true);
    }

    private void showSortOptions() {
        AppDialogs.builder(dialogContext())
                .setTitle(R.string.set_file_tree_sort)
                .setSingleChoiceItems(R.array.file_tree_sort_options, mSortMode,
                        new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        int mode = FileTreeOrder.normalizeSortMode(which);
                        mContext.getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
                                .edit().putInt(FileTreeOrder.PREF_SORT_MODE, mode).apply();
                        setSortMode(mode);
                        dialog.dismiss();
                    }
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    /**
     * 空态提示文案(未打开项目 / 项目里还没有文件)
     * Text shown when no project is open or the project holds no files.
     */
    private CharSequence mEmptyText;

    public void setRoot(File dir) {
        mPullRefresh.cancelRefresh();
        mPullRefresh.setRefreshEnabled(dir != null);
        mRootDir = dir;
        mEmptyText = (dir == null)
                ? mContext.getString(R.string.panel_no_project)
                : mContext.getString(R.string.tree_empty);
        if (dir != null && !dir.exists()) {
            try { dir.mkdirs(); } catch (Throwable ignore) { }
        }
        mExpanded.clear();
        if (dir != null) mExpanded.add(dir.getAbsolutePath());
        refresh();
    }

    /**
     * 折叠所有目录，同时保持项目的顶层条目可见。
     * Fold every directory while keeping the project's top-level entries visible.
     */
    public void collapseAll() {
        if (mRootDir == null || mutationsBlocked()) return;
        mExpanded.clear();
        mExpanded.add(mRootDir.getAbsolutePath());
        refresh();
    }

    /**
     * 选中某个文件(标签切换时由 Activity 调用): 展开它的各级父目录 + 高亮 + 滚到可见。
     * 不这么做就会出现"标签切了、文件树还停在旧选中项"
     * Select one file (called by `Activity` on a tab switch): expand every parent directory, highlight
     * it, and scroll it into view. Otherwise the tree would stay on the old selection after a tab switch.
     */
    public void select(File f) {
        mSelected = f;
        boolean expanded = expandAncestors(f);
        boolean found = highlightSelectedRow();
        if (!expanded && (found || f == null)) {
            // 行集合没变(最常见: 标签切换同步选中) -> 只改选中态, 不重建整棵树, 自然不闪
            // Row set unchanged, most often a tab switch syncing the selection: only the selected state
            // changes, the tree is not rebuilt, so nothing flickers.
            scrollToSelected();
            return;
        }
        refresh();
        scrollToSelected();
    }

    /**
     * 就地把"选中态"更新到已有行上(不创建/移除任何视图); 返回是否找到目标行
     * Update the selected state in place on existing rows, creating or removing no view; returns whether
     * the target row was found.
     */
    private boolean highlightSelectedRow() {
        boolean found = false;
        for (int i = 0; i < mRows.getChildCount(); i++) {
            View row = mRows.getChildAt(i);
            Object tag = row.getTag();
            boolean sel = (tag instanceof File) && tag.equals(mSelected);
            row.setSelected(sel);
            if (sel) found = true;
        }
        return found;
    }

    /**
     * 展开到该文件的父目录链(否则选中项在折叠的目录里, 高亮根本看不见); 返回是否有新展开的目录
     * Expand the parent directory chain of the file (otherwise a selection inside a collapsed directory
     * is not visible at all); returns whether any new directory was expanded.
     */
    private boolean expandAncestors(File f) {
        if (f == null || mRootDir == null) return false;
        boolean changed = false;
        File dir = f.isDirectory() ? f : f.getParentFile();
        String rootPath = mRootDir.getAbsolutePath();
        while (dir != null) {
            String p = dir.getAbsolutePath();
            if (!p.startsWith(rootPath)) break;
            if (mExpanded.add(p)) changed = true;
            if (p.equals(rootPath)) break;
            dir = dir.getParentFile();
        }
        return changed;
    }

    /**
     * 把选中行滚到可见(在下一帧布局完成后执行: 刚 rebuild 完 getTop 还是 0)
     * Scroll the selected row into view after the next layout pass, since `getTop` is still 0 right after
     * a rebuild.
     */
    private void scrollToSelected() {
        if (mSelected == null) return;
        final int generation = mTreeGeneration;
        afterRowsLayout(new Runnable() {
            @Override public void run() {
                if (generation != mTreeGeneration) return;
                for (int i = 0; i < mRows.getChildCount(); i++) {
                    View row = mRows.getChildAt(i);
                    Object tag = row.getTag();
                    if (tag instanceof File && tag.equals(mSelected)) {
                        int h = mScroll.getHeight();
                        mScroll.scrollTo(0, Math.max(0, row.getTop() - h / 3));
                        return;
                    }
                }
            }
        });
    }

    public int widthPx() { return mWidthPx; }

    /**
     * 宽度一律经纯类夹取(初始化/拖动/持久化恢复三条路径共用同一口径)
     * Every width is clamped by the pure class, so initialization, dragging and persisted restore share
     * one rule.
     */
    public void setWidthPx(int w) {
        int clamped = SidebarGeometry.clampWidthPx(w, screenWidth(), mDensity, mContentWidthPx);
        mWidthPx = clamped;
        ViewGroup.LayoutParams lp = mWrap.getLayoutParams();
        if (lp != null && lp.width != mWidthPx) {
            lp.width = mWidthPx;
            mWrap.setLayoutParams(lp);
        }
        updateRowFillWidths();
    }

    private void updateRowFillWidths() {
        int rowW = Math.max(mContentWidthPx, mWidthPx);
        for (int i = 0; i < mRows.getChildCount(); i++) {
            View row = mRows.getChildAt(i);
            if (row.getMinimumWidth() != rowW) row.setMinimumWidth(rowW);
        }
    }

    /**
     * 除非窗口或可见内容需要变化，否则保留用户的合法宽度。
     * A user's legal width remains unless the window or visible content requires a change.
     */
    public void setUserWidthPx(int w) {
        mUserWidth = true;
        setWidthPx(w);
        mUserRatioPermille = SidebarGeometry.ratioPermille(mWidthPx, screenWidth());
    }

    /**
     * 在实际根窗口宽度已知前保留保存的比例，而不是用显示估计值。
     * Keep the saved ratio until the actual root width is known, rather than a display estimate.
     */
    public void setUserWidthRatio(int permille) {
        if (permille <= 0) return;
        mUserWidth = true;
        mUserRatioPermille = Math.min(1000, permille);
        setWidthPx(SidebarGeometry.widthFromPermille(mUserRatioPermille,
                screenWidth(), mDensity, mContentWidthPx));
    }

    /**
     * 布局完成后由 Main 提供完整的根窗口宽度，包含分屏变化。
     * Main supplies the full root window width after layout, including split-screen changes.
     */
    public void setViewportWidth(int widthPx) {
        if (widthPx <= 0 || (mViewportMeasured && mViewportWidthPx == widthPx)) return;
        finishBranchAnimation();
        mViewportWidthPx = widthPx;
        mViewportMeasured = true;
        for (int i = 0; i < mRows.getChildCount(); i++) {
            View row = mRows.getChildAt(i);
            if (row.getTag() instanceof File) measureNaturalRow(row);
        }
        recomputeContentWidth();
        int target = mUserWidth
                ? SidebarGeometry.widthFromPermille(mUserRatioPermille, widthPx, mDensity, mContentWidthPx)
                : mContentWidthPx;
        setWidthPx(target);
        if (mUserWidth) mUserRatioPermille = SidebarGeometry.ratioPermille(mWidthPx, widthPx);
    }

    public void setOnWidthChanged(WidthListener l) { mWidthListener = l; }

    /**
     * 用户宽度手势结束后由外部把手调用一次。
     * Called once by the outside handle after a user width gesture.
     */
    public void finishUserResize() {
        if (mWidthListener != null) mWidthListener.onWidthChanged(mWidthPx);
    }

    /**
     * 跟随编辑器主题切换侧栏配色
     * 结构仍在 XML 里, 这里只按主题把颜色重新指到另一组资源(浅/深两套都在 colors.xml)。
     * Sidebar colors follow the editor theme. The layout still lives in XML; only the colors are
     * re-pointed to another resource set per theme, with both the light and dark sets in colors.xml.
     */
    public void setDarkTheme(boolean dark) {
        if (mDark == dark) return;
        mDark = dark;
        mWrap.setBackgroundResource(dark ? R.drawable.bg_panel_dark : R.drawable.bg_panel);
        applyThemeColors();
        // 行是重建的: 重刷一次让每行拿到当前主题的字色/底色
        // Rows are rebuilt, so one refresh lets every row pick up the current text and background colors.
        refresh();
    }

    /**
     * 头部/底部分隔线与文字颜色(切换主题与拖拽结束时都会调)
     * Header, bottom divider and text colors, set on theme switches and when a drag ends.
     */
    private void applyThemeColors() {
        mHeader.setBackgroundColor(color(mDark ? R.color.panel_header_bg_dark
                : R.color.panel_header_bg));
        int divider = color(mDark ? R.color.panel_divider_dark : R.color.panel_divider);
        mDividerTop.setBackgroundColor(divider);
        mEdge.setBackgroundColor(divider);
        mTitle.setTextColor(color(mDark ? R.color.panel_title_dark : R.color.panel_title));
        mSubtitle.setTextColor(color(mDark ? R.color.panel_subtitle_dark : R.color.panel_subtitle));
        mScrollbar.setColors(color(mDark ? R.color.panel_subtitle_dark : R.color.panel_subtitle),
                color(R.color.accent));
        mPullRefresh.setColors(color(mDark ? R.color.panel_subtitle_dark : R.color.panel_subtitle),
                divider, color(R.color.accent));
        for (ImageView button : new ImageView[] {mCollapseAll, mRefresh, mMore}) if (button != null) {
            button.setImageTintList(ColorStateList.valueOf(color(mDark ? R.color.icon_action_dark
                    : R.color.icon_action)));
            // 图标按钮的圆形点击反馈: 深色下要用浅色 ripple 才看得见
            // Round touch feedback for the icon buttons: dark mode needs a light ripple to stay visible.
            button.setBackgroundResource(mDark ? R.drawable.bg_icon_button_dark
                    : R.drawable.bg_icon_button);
        }
    }

    private int color(int resId) {
        return mContext.getResources().getColor(resId);
    }

    public void setFromRight(boolean fromRight) {
        mFromRight = fromRight;
        mScrollbar.setFromRight(fromRight);
        FrameLayout.LayoutParams edge = (FrameLayout.LayoutParams) mEdge.getLayoutParams();
        edge.gravity = Gravity.TOP | (fromRight ? Gravity.LEFT : Gravity.RIGHT);
        mEdge.setLayoutParams(edge);
    }

    /**
     * 行依旧绘制到导航栏后面，同时让最后一行能滚动到导航栏之外。
     * Keep rows drawing behind navigation while letting the final row scroll clear of it.
     */
    public void setNavigationBarInset(int inset) {
        int navigation = Math.max(0, inset);
        int bottom = mScrollBasePaddingBottom + navigation;
        if (mScroll.getPaddingBottom() != bottom) {
            mScroll.setPadding(mScroll.getPaddingLeft(), mScroll.getPaddingTop(),
                    mScroll.getPaddingRight(), bottom);
        }
        mScrollbar.setNavigationBarInset(navigation);
    }

    /** 从本次展开时确定的物理边缘滑入。 / Slide in from the physical edge resolved for this expansion. */
    public void showAnimated() {
        ++mAnimationGeneration;
        mWrap.setVisibility(View.VISIBLE);
        scrollToSelected();   // 浮层展开时把选中项带进视野 / Brings the selection into view as the panel opens.
        mWrap.setTranslationX(mFromRight ? mWidthPx : -mWidthPx);
        mWrap.animate().translationX(0f)
                .setDuration(ANIM_IN_MS)
                .setInterpolator(new DecelerateInterpolator())
                .start();
    }

    /**
     * 滑出, 动画结束后回调(Activity 借它同步收遮罩)
     * Slide out and run the callback when the animation ends, which `Activity` uses to close the scrim.
     */
    public void hideAnimated(final Runnable onEnd) {
        final int animation = ++mAnimationGeneration;
        mPullRefresh.cancelRefresh();
        mWrap.animate().translationX(mFromRight ? mWidthPx : -mWidthPx)
                .setDuration(ANIM_OUT_MS)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(new Runnable() {
                    @Override public void run() {
                        if (animation != mAnimationGeneration) return;
                        mWrap.setVisibility(View.GONE);
                        mWrap.setTranslationX(0f);
                        if (onEnd != null) onEnd.run();
                    }
                }).start();
    }

    /** 滑入/滑出时长(与遮罩淡入淡出同一节奏) / Slide in/out duration, in step with the scrim fade. */
    private static final int ANIM_IN_MS = 180;
    private static final int ANIM_OUT_MS = 150;

    // 树
    // Tree

    /**
     * 重建整棵树(程序化路径: setRoot / 刷新按钮 / 切主题…)
     * Rebuild the whole tree for programmatic paths such as setRoot, the refresh button and theme switches.
     */
    public void refresh() {
        finishBranchAnimation();
        final int scrollY = mScroll.getScrollY(), scrollX = mHScroll.getScrollX();
        final int generation = ++mTreeGeneration;
        rebuildRows();
        restoreScrollAfterLayout(scrollX, scrollY, generation);
        trace("refresh rows=" + (mRows.getChildCount()));
    }

    private void trace(String line) {
    /*
        try {
            java.io.File f = new java.io.File(
                    android.os.Environment.getExternalStoragePublicDirectory(
                            android.os.Environment.DIRECTORY_DOWNLOADS), "jide-tree.txt");
            long now = android.os.SystemClock.uptimeMillis();
            java.io.PrintWriter pw = new java.io.PrintWriter(new java.io.FileWriter(f, true));
            pw.println(now + " " + line);
            pw.flush();
            pw.close();
        } catch (Throwable ignore) { }*/
    }

    private void rebuildRows() {
        mRows.removeAllViews();
        mNaturalRowWidths.clear();
        mNaturalRowHeights.clear();
        mRowDepths.clear();
        mContentWidthPx = 0;
        // 没有项目: 侧栏只留一条提示 —— 头部(项目名/路径/刷新)与列表都不显示
        // No project: only a hint remains, so neither the header (name/path/refresh) nor the list shows.
        mHeader.setVisibility(mRootDir == null ? View.GONE : View.VISIBLE);
        if (mRootDir == null) {
            // 没有项目: 只留一条提示, 且竖直水平都居中
            // No project: only a hint remains, centered both vertically and horizontally.
            TextView empty = (TextView) mInflater.inflate(R.layout.panel_empty, mRows, false);
            empty.setTextColor(color(mDark ? R.color.tree_empty_text_dark : R.color.tree_empty_text));
            if (mEmptyText != null) empty.setText(mEmptyText);
            int pad = (int) (24 * mDensity + 0.5f);
            empty.setPadding(pad, pad, pad, pad);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            mRows.addView(empty, lp);
            mTitle.setText(mContext.getString(R.string.no_project));
            mSubtitle.setText("");
            applyContentWidth();
            return;
        }
        mTitle.setText(mRootDir.getName());
        mSubtitle.setText(mRootDir.getAbsolutePath());
        List<View> rows = new ArrayList<View>();
        addChildren(mRootDir, 0, rows);
        for (View row : rows) mRows.addView(row);
        recomputeContentWidth();
        applyContentWidth();
        // 所有行统一到最宽那一行的宽度: 否则短行的选中底色比长行短一截,
        // 横向滚动时右缘会出现"半截底色 + 空隙", 很难看。
        // Every row is widened to the widest row: otherwise a short row's selected background stops
        // short, and horizontal scrolling shows a half-painted edge plus a gap on the right.
        updateRowFillWidths();
    }

    /**
     * 内容变宽时用户宽度也会变大；内容变窄后允许之后再拖得更窄。
     * Growing content widens even a user width; shrinking content permits a later smaller drag.
     */
    private void applyContentWidth() {
        int target = mUserWidth ? mWidthPx : mContentWidthPx;
        setWidthPx(target);
        if (mUserWidth && mViewportMeasured)
            mUserRatioPermille = SidebarGeometry.ratioPermille(mWidthPx, screenWidth());
    }

    /**
     * 先测量再填满视口；绝不把拉伸后的最小宽度写回约束。
     * Measure before filling the viewport; never feed a stretched minimum back into constraints.
     */
    private void measureNaturalRow(View row) {
        int fillWidth = row.getMinimumWidth();
        row.setMinimumWidth(0);
        row.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        mNaturalRowWidths.put(row, row.getMeasuredWidth());
        mNaturalRowHeights.put(row, row.getMeasuredHeight());
        row.setMinimumWidth(fillWidth);
    }

    private void recomputeContentWidth() {
        mContentWidthPx = 0;
        Set<View> disappearing = mBranchCollapsing ? new HashSet<View>(mChangingRows) : null;
        for (int i = 0; i < mRows.getChildCount(); i++) {
            View row = mRows.getChildAt(i);
            if (disappearing != null && disappearing.contains(row)) continue;
            Integer width = mNaturalRowWidths.get(row);
            if (width != null) mContentWidthPx = Math.max(mContentWidthPx, width);
        }
    }

    private void addChildren(File dir, int depth, List<View> rows) {
        File[] fs = sortedChildren(dir);
        if (fs.length == 0) {
            if (depth == 0) {
                View empty = mInflater.inflate(R.layout.panel_empty, mRows, false);
                if (empty instanceof TextView) {
                    ((TextView) empty).setTextColor(color(mDark ? R.color.tree_empty_text_dark
                            : R.color.tree_empty_text));
                    if (mEmptyText != null) ((TextView) empty).setText(mEmptyText);
                }
                rows.add(empty);
            }
            return;
        }
        for (int i = 0; i < fs.length; i++) {
            final File f = fs[i];
            final boolean isDir = f.isDirectory();
            final boolean expanded = isDir && mExpanded.contains(f.getAbsolutePath());
            // 空目录不显示展开箭头: 先看一眼有没有子项
            // An empty directory shows no expand arrow, so its children are looked up first.
            final boolean hasChildren = isDir && ProjectFiles.children(f).length > 0;
            rows.add(createRow(f, isDir, expanded, hasChildren, depth, f.equals(mSelected)));
            if (isDir && expanded) addChildren(f, depth + 1, rows);
        }
    }

    private void restoreScrollAfterLayout(final int scrollX, final int scrollY, final int generation) {
        afterRowsLayout(new Runnable() {
            @Override public void run() {
                if (generation != mTreeGeneration) return;
                mScroll.scrollTo(0, scrollY);
                mHScroll.scrollTo(scrollX, 0);
            }
        });
    }

    private void afterRowsLayout(final Runnable action) {
        mRows.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                android.view.ViewTreeObserver observer = mRows.getViewTreeObserver();
                if (observer.isAlive()) observer.removeOnPreDrawListener(this);
                action.run();
                return true;
            }
        });
        mRows.requestLayout();
    }

    /**
     * 保留被点击的行及其 ripple；只有它下面的那一块进入或离开。
     * Keep the clicked row and its ripple; only its descendant block enters or leaves.
     */
    private void toggleDirectory(View parentRow, File directory) {
        boolean reversing = mBranchAnimator != null && mBranchParent == parentRow;
        if (reversing) {
            android.animation.ValueAnimator previous = mBranchAnimator;
            mBranchAnimator = null;
            previous.cancel();
        } else {
            finishBranchAnimation();
        }
        int position = mRows.indexOfChild(parentRow);
        Integer depth = mRowDepths.get(parentRow);
        if (position < 0 || depth == null) return;
        ++mTreeGeneration;
        String path = directory.getAbsolutePath();
        mBranchCollapsing = mExpanded.contains(path);
        if (mBranchCollapsing) mExpanded.remove(path);
        else mExpanded.add(path);

        ImageView mark = (ImageView) parentRow.findViewById(R.id.row_mark);
        mark.animate().cancel();
        mark.animate().rotation(mBranchCollapsing ? 0f : ARROW_EXPANDED_DEG)
                .setDuration(ARROW_ANIM_MS).start();
        ((ImageView) parentRow.findViewById(R.id.row_icon)).setImageResource(
                mBranchCollapsing ? R.drawable.ic_dir_closed : R.drawable.ic_dir_open);

        if (reversing) {
            for (View row : mChangingRows) row.setEnabled(!mBranchCollapsing);
        } else if (mBranchCollapsing) {
            for (int index = position + 1; index < mRows.getChildCount(); index++) {
                View row = mRows.getChildAt(index);
                Integer rowDepth = mRowDepths.get(row);
                if (rowDepth == null || rowDepth <= depth) break;
                mChangingRows.add(row);
                // 消失中的行不能再发起另一次文件夹或文件操作。
                // A disappearing row cannot start another folder or file operation.
                row.setEnabled(false);
            }
        } else {
            addChildren(directory, depth + 1, mChangingRows);
            for (int index = 0; index < mChangingRows.size(); index++) {
                View row = mChangingRows.get(index);
                ViewGroup.LayoutParams params = row.getLayoutParams();
                params.height = 0;
                row.setLayoutParams(params);
                row.setAlpha(0f);
                mRows.addView(row, position + 1 + index);
            }
        }
        recomputeContentWidth();
        applyContentWidth();
        if (mChangingRows.isEmpty()) {
            mBranchCollapsing = false;
            return;
        }

        final int[] startHeights = new int[mChangingRows.size()];
        final int[] targetHeights = new int[mChangingRows.size()];
        final float[] startAlphas = new float[mChangingRows.size()];
        for (int index = 0; index < startHeights.length; index++) {
            View row = mChangingRows.get(index);
            int height = row.getLayoutParams().height;
            startHeights[index] = height >= 0 ? height : Math.max(row.getHeight(), row.getMeasuredHeight());
            Integer naturalHeight = mNaturalRowHeights.get(row);
            targetHeights[index] = mBranchCollapsing ? 0
                    : (naturalHeight == null ? startHeights[index] : naturalHeight);
            startAlphas[index] = row.getAlpha();
        }
        final android.animation.ValueAnimator animator = android.animation.ValueAnimator.ofFloat(0f, 1f);
        mBranchAnimator = animator;
        mBranchParent = parentRow;
        animator.setDuration(BRANCH_ANIM_MS);
        animator.setInterpolator(new DecelerateInterpolator());
        animator.addUpdateListener(new android.animation.ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(android.animation.ValueAnimator animation) {
                if (mBranchAnimator != animator) return;
                float fraction = ((Float) animation.getAnimatedValue()).floatValue();
                float targetAlpha = mBranchCollapsing ? 0f : 1f;
                for (int index = 0; index < mChangingRows.size(); index++) {
                    View row = mChangingRows.get(index);
                    int height = Math.round(startHeights[index]
                            + (targetHeights[index] - startHeights[index]) * fraction);
                    ViewGroup.LayoutParams params = row.getLayoutParams();
                    if (params.height != height) {
                        params.height = height;
                        row.setLayoutParams(params);
                    }
                    row.setAlpha(startAlphas[index] + (targetAlpha - startAlphas[index]) * fraction);
                }
            }
        });
        animator.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator animation) {
                if (mBranchAnimator != animator) return;
                mBranchAnimator = null;
                finishChangingRows();
            }
        });
        animator.start();
    }

    /**
     * 先取消回调再提交目标，避免重复操作把新行删掉。
     * Cancel callbacks before committing their target so repeated actions cannot remove new rows.
     */
    private void finishBranchAnimation() {
        android.animation.ValueAnimator animator = mBranchAnimator;
        mBranchAnimator = null;
        if (animator != null) animator.cancel();
        finishChangingRows();
    }

    private void finishChangingRows() {
        for (View row : mChangingRows) {
            if (mBranchCollapsing) {
                mRows.removeView(row);
                mNaturalRowWidths.remove(row);
                mNaturalRowHeights.remove(row);
                mRowDepths.remove(row);
            } else {
                ViewGroup.LayoutParams params = row.getLayoutParams();
                params.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                row.setLayoutParams(params);
                row.setAlpha(1f);
                row.setEnabled(true);
            }
        }
        mChangingRows.clear();
        mBranchParent = null;
        mBranchCollapsing = false;
        recomputeContentWidth();
        applyContentWidth();
    }

    /**
     * 先快照元数据，再排序，避免排序期间文件更新时间变化破坏比较器顺序。
     * Snapshot the metadata before sorting so a changing file modification time cannot break the
     * comparator order.
     */
    private File[] sortedChildren(File dir) {
        File[] files = ProjectFiles.children(dir);
        if (mSortMode == FileTreeOrder.SORT_NAME || files.length < 2) return files;
        final java.util.Map<File, Long> updated = new java.util.IdentityHashMap<File, Long>();
        final java.util.Map<File, Boolean> directories = new java.util.IdentityHashMap<File, Boolean>();
        for (File file : files) {
            updated.put(file, file.lastModified());
            directories.put(file, file.isDirectory());
        }
        java.util.Arrays.sort(files, new java.util.Comparator<File>() {
            @Override public int compare(File a, File b) {
                return FileTreeOrder.compare(mSortMode, directories.get(a), a.getName(), updated.get(a),
                        directories.get(b), b.getName(), updated.get(b));
            }
        });
        return files;
    }

    /**
     * 一行: 结构/样式来自 `layout/item_file_row.xml`, 这里只设"随行变化"的属性
     * One row: structure and style come from `layout/item_file_row.xml`, so only per-row properties are
     * set here.
     */
    private View createRow(final File f, final boolean isDir, boolean expanded, boolean hasChildren,
                           int depth, boolean selected) {
        View row = FileTreeRowStyle.inflate(mContext, mRows);
        FileTreeRowStyle.bind(row, mDark, f.getName(), isDir, expanded, hasChildren, depth, selected);
        row.setTag(f);               // 滚到选中行时用来定位 / Finds the row when scrolling to the selection.

        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (mutationsBlocked()) return;
                if (isDir && !hasChildren) {
                    // 空目录: 没有可展开的内容, 点了也不做事
                    // Empty directory: nothing to expand, so the click does nothing.
                    return;
                }
                if (isDir) {
                    toggleDirectory(v, f);
                } else {
                    mSelected = f;
                    highlightSelectedRow();
                    mListener.onOpenFile(f);
                }
            }
        });
        // 行操作回到长按出菜单
        // Row actions stay on the long-press menu.
        row.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                showRowMenu(v, f, isDir);
                return true;
            }
        });
        mRowDepths.put(row, depth);
        measureNaturalRow(row);
        return row;
    }

    // 菜单 / 对话框
    // Menus / dialogs

    /**
     * 行长按菜单：目录首项新建Java类，另有文件/文件夹入口；复制地址紧随重命名。
     * Row long-press menu: a new Java class comes first for a directory, then file and folder entries;
     * copy path follows rename.
     */
    private void showRowMenu(final View anchor, final File f, final boolean isDir) {
        if (mutationsBlocked()) return;
        mPullRefresh.cancelTouchForMenu();
        ThemePopupMenu menu = new ThemePopupMenu(mContext, mDark);
        if (isDir) {
            menu.add(R.string.tree_menu_new_java, new Runnable() {
                @Override public void run() { promptNewJava(dirOf(f)); }
            });
            menu.add(R.string.tree_menu_new_file, new Runnable() {
                @Override public void run() { promptNew(f, true); }
            });
            menu.add(R.string.tree_menu_new_dir, new Runnable() {
                @Override public void run() { promptNew(f, false); }
            });
        }
        menu.add(R.string.tree_menu_rename, new Runnable() {
            @Override public void run() { promptRename(f); }
        });
        menu.add(R.string.tree_menu_copy_path, new Runnable() {
            @Override public void run() { copyPath(f); }
        });
        menu.add(R.string.tree_menu_delete, new Runnable() {
            @Override public void run() { promptDelete(f); }
        });
        menu.show(anchor, true);
    }

    private void copyPath(File file) {
        ClipboardManager clipboard = (ClipboardManager)
                mContext.getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard == null) { toast(R.string.toast_copy_failed); return; }
        try {
            clipboard.setPrimaryClip(ClipData.newPlainText(
                    mContext.getString(R.string.tree_menu_copy_path), file.getAbsolutePath()));
            toast(R.string.tree_path_copied);
        } catch (RuntimeException failure) {
            toast(R.string.toast_copy_failed);
        }
    }


    /** 删除前确认(与重命名同一套风格) / Confirm before deleting, in the same style as rename. */
    private void promptDelete(final File f) {
        String suffix = f.isDirectory() ? mContext.getString(R.string.dlg_delete_with_content) : "";
        AppDialogs.builder(dialogContext())
                .setTitle(R.string.dlg_delete)
                .setMessage(mContext.getString(R.string.dlg_delete_confirm, f.getName(), suffix))
                .setPositiveButton(R.string.action_delete, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        if (mutationsBlocked()) return;
                        if (!ProjectFiles.delete(f)) { toast(R.string.err_delete); return; }
                        String deletedPath = f.getAbsolutePath();
                        if (mSelected != null && TabModel.isAtOrBelow(
                                mSelected.getAbsolutePath(), deletedPath)) mSelected = null;
                        java.util.Iterator<String> it = mExpanded.iterator();
                        while (it.hasNext()) {
                            if (TabModel.isAtOrBelow(it.next(), deletedPath)) it.remove();
                        }
                        refresh();
                        mListener.onDeleted(f);
                        // 磁盘内容变了: 让上层核对类路径指纹
                        // Disk content changed, so the caller rechecks the classpath fingerprint.
                        mListener.onTreeChanged();
                    }
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private File dirOf(File f) {
        return f.isDirectory() ? f : f.getParentFile();
    }

    private void promptNew(final File dir, final boolean file) {
        promptPlainNew(dir, file);
    }

    private View creationHeader(int resource, File dir) {
        View header = dialogView(R.layout.dialog_creation_header);
        TextView title = (TextView) header.findViewById(R.id.creation_title);
        TextView subtitle = (TextView) header.findViewById(R.id.creation_subtitle);
        title.setText(resource);
        title.setTextColor(color(mDark ? R.color.input_text_dark : R.color.input_text));
        subtitle.setTextColor(color(mDark ? R.color.settings_desc_dark : R.color.settings_desc));
        if (dir == null) subtitle.setVisibility(View.GONE);
        else {
            String path = relativeDirectory(mSourceRoot, dir);
            if (path != null) subtitle.setText(mContext.getString(R.string.creation_package_path,
                    path.length() == 0 ? mContext.getString(R.string.creation_default_package) : path));
            else {
                path = relativeDirectory(mRootDir, dir);
                if (path == null) path = dir.getAbsolutePath();
                else if (path.length() == 0) path = dir.getName();
                subtitle.setText(mContext.getString(R.string.creation_directory_path, path));
            }
        }
        return header;
    }

    /**
     * 显示完整的相对包/目录路径，避免前缀匹配带来的误导。
     * Display the complete relative package/directory path without a misleading prefix match.
     */
    private static String relativeDirectory(File root, File dir) {
        if (root == null || dir == null) return null;
        String base = ProjectSourceModel.normalizePath(root.getAbsolutePath());
        String path = ProjectSourceModel.normalizePath(dir.getAbsolutePath());
        if (!TabModel.isAtOrBelow(path, base)) return null;
        if (path.equals(base)) return "";
        return path.substring(base.endsWith("/") ? base.length() : base.length() + 1);
    }

    private View dialogView(int layout) {
        return LayoutInflater.from(dialogContext()).inflate(layout, null, false);
    }

    private void promptPlainNew(final File dir, final boolean file) {
        View content = dialogView(R.layout.dialog_text_input);
        final EditText input = (EditText) content.findViewById(R.id.dialog_input);
        input.setHint(file ? R.string.hint_plain_file_name : R.string.hint_dir_name);
        themeInput(input);
        final AlertDialog dialog = AppDialogs.builder(dialogContext())
                .setCustomTitle(creationHeader(file ? R.string.dlg_new_file : R.string.dlg_new_dir, dir))
                .setView(content)
                .setPositiveButton(R.string.action_create, null)
                .setNegativeButton(R.string.action_cancel, null).create();
        dialog.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override public void onShow(DialogInterface ignored) {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View ignored) {
                        if (mutationsBlocked()) return;
                        String name = input.getText().toString().trim();
                        if (!validateFileName(input, name)) return;
                        try {
                            File created = file ? ProjectFiles.createFile(dir, name)
                                    : ProjectFiles.createDir(dir, name);
                            if (created == null) { input.setError(mContext.getString(R.string.err_name_exists)); return; }
                            createdFile(dir, created, file);
                            dialog.dismiss();
                        } catch (Exception failure) {
                            input.setError(mContext.getString(R.string.err_create, failure.getMessage()));
                        }
                    }
                });
            }
        });
        dialog.show();
    }

    private void promptNewJava(final File dir) {
        final View content = dialogView(R.layout.dialog_new_java);
        final EditText input = (EditText) content.findViewById(R.id.dialog_input);
        final View kinds = content.findViewById(R.id.java_new_kind);
        final TextView kindLabel = (TextView) content.findViewById(R.id.java_new_kind_label);
        final ImageView kindChevron = (ImageView) content.findViewById(R.id.java_new_kind_chevron);
        final int[] selected = {0};
        final ThemePopupMenu[] kindMenu = {null};
        final CheckBox main = (CheckBox) content.findViewById(R.id.java_new_main);
        themeInput(input);
        themeChoice(main);
        themeJavaKindSelector(kinds, kindLabel, kindChevron);
        boolean recordsSupported = JavaSourceTemplate.supports(JavaSourceTemplate.Kind.RECORD, mJavaSourceLevel);
        TextView recordHint = (TextView) content.findViewById(R.id.java_record_unavailable);
        recordHint.setTextColor(color(mDark ? R.color.input_hint_dark : R.color.input_hint));
        recordHint.setVisibility(recordsSupported ? View.GONE : View.VISIBLE);
        updateMainOption(main, JavaSourceTemplate.Kind.CLASS);
        final AlertDialog dialog = AppDialogs.builder(dialogContext())
                .setCustomTitle(creationHeader(R.string.new_java_title, dir)).setView(content)
                .setPositiveButton(R.string.action_create, null)
                .setNegativeButton(R.string.action_cancel, null).create();
        kinds.setOnClickListener(anchor -> {
            if (!dialog.isShowing() || !anchor.isAttachedToWindow()) return;
            if (kindMenu[0] != null && kindMenu[0].isShowing()) {
                kindMenu[0].dismiss();
                return;
            }
            final ThemePopupMenu menu = new ThemePopupMenu(dialogContext(), mDark)
                    .widthPx(anchor.getWidth()).maxHeightDp(360);
            for (int index = 0; index < JAVA_KIND_LABELS.length; index++) {
                final int position = index;
                menu.add(JAVA_KIND_LABELS[position], () -> {
                    if (!dialog.isShowing() || !isJavaKindEnabled(position)) return;
                    selected[0] = position;
                    kindLabel.setText(JAVA_KIND_LABELS[position]);
                    kinds.setContentDescription(mContext.getString(R.string.java_type_kind)
                            + " " + kindLabel.getText());
                    updateMainOption(main, selectedKind(position));
                }, isJavaKindEnabled(position));
            }
            kindMenu[0] = menu;
            menu.setOnDismissListener(() -> {
                if (kindMenu[0] == menu) {
                    kindMenu[0] = null;
                    setJavaKindExpanded(kindChevron, false);
                }
            });
            setJavaKindExpanded(kindChevron, true);
            menu.show(anchor, false);
            if (!menu.isShowing()) setJavaKindExpanded(kindChevron, false);
        });
        dialog.setOnDismissListener(ignored -> {
            if (kindMenu[0] != null) kindMenu[0].dismiss();
            kindChevron.animate().cancel();
        });
        dialog.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override public void onShow(DialogInterface ignored) {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View ignored) {
                        if (mutationsBlocked()) return;
                        String name = input.getText().toString().trim();
                        if (!JavaSourceTemplate.isTypeName(name, mJavaSourceLevel)) {
                            input.setError(mContext.getString(R.string.err_java_type_name)); return;
                        }
                        JavaSourceTemplate.Kind kind = selectedKind(selected[0]);
                        if (!JavaSourceTemplate.supports(kind, mJavaSourceLevel)) {
                            input.setError(mContext.getString(R.string.new_java_record_unavailable)); return;
                        }
                        final String source;
                        try {
                            String pkg = JavaSourceTemplate.packageName(
                                    mSourceRoot == null ? null : mSourceRoot.getAbsolutePath(),
                                    dir == null ? null : dir.getAbsolutePath());
                            source = JavaSourceTemplate.render(pkg, name, kind,
                                    kind == JavaSourceTemplate.Kind.CLASS && main.isChecked(), mJavaIndent, mJavaSourceLevel);
                        } catch (IllegalArgumentException invalid) {
                            input.setError(mContext.getString(R.string.err_java_package_path)); return;
                        }
                        File created = null;
                        try {
                            created = ProjectFiles.createFile(dir, name + ".java");
                            if (created == null) { input.setError(mContext.getString(R.string.err_name_exists)); return; }
                            ProjectFiles.writeText(created, source);
                        } catch (Exception failure) {
                            if (created != null) ProjectFiles.delete(created);
                            input.setError(mContext.getString(R.string.err_create, failure.getMessage())); return;
                        }
                        createdFile(dir, created, true);
                        dialog.dismiss();
                    }
                });
            }
        });
        dialog.show();
    }

    private static JavaSourceTemplate.Kind selectedKind(int position) {
        if (position == 1) return JavaSourceTemplate.Kind.INTERFACE;
        if (position == 2) return JavaSourceTemplate.Kind.RECORD;
        if (position == 3) return JavaSourceTemplate.Kind.ENUM;
        if (position == 4) return JavaSourceTemplate.Kind.ANNOTATION;
        if (position == 5) return JavaSourceTemplate.Kind.EXCEPTION;
        return JavaSourceTemplate.Kind.CLASS;
    }

    private static void updateMainOption(CheckBox main, JavaSourceTemplate.Kind kind) {
        boolean regularClass = kind == JavaSourceTemplate.Kind.CLASS;
        main.setVisibility(regularClass ? View.VISIBLE : View.GONE);
        if (!regularClass) main.setChecked(false);
    }

    private static final int[] JAVA_KIND_LABELS = { R.string.java_kind_class, R.string.java_kind_interface,
            R.string.java_kind_record, R.string.java_kind_enum, R.string.java_kind_annotation,
            R.string.java_kind_exception };

    private boolean isJavaKindEnabled(int position) {
        return position >= 0 && position < JAVA_KIND_LABELS.length
                && JavaSourceTemplate.supports(selectedKind(position), mJavaSourceLevel);
    }

    /**
     * 外观与 Git 分支选择器一致；弹窗行与几何参数都来自 ThemePopupMenu。
     * Match the Git branch selector; popup rows and geometry come from ThemePopupMenu.
     */
    private void themeJavaKindSelector(View selector, TextView label, ImageView chevron) {
        GradientDrawable frame = new GradientDrawable();
        frame.setColor(color(mDark ? R.color.database_table_surface_dark : R.color.database_table_surface));
        frame.setCornerRadius(8 * mDensity);
        frame.setStroke(Math.round(mDensity),
                color(mDark ? R.color.database_table_border_dark : R.color.database_table_border));
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(android.graphics.Color.WHITE);
        mask.setCornerRadius(8 * mDensity);
        selector.setBackground(new RippleDrawable(ColorStateList.valueOf(mDark ? 0x22ffffff : 0x16000000),
                frame, mask));
        selector.setPaddingRelative(Math.round(12 * mDensity), 0, 0, 0);
        selector.setContentDescription(mContext.getString(R.string.java_type_kind) + " " + label.getText());
        selector.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host,
                    android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName("android.widget.Spinner");
            }
        });
        label.setTextColor(color(mDark ? R.color.database_table_text_dark : R.color.database_table_text));
        chevron.setImageTintList(ColorStateList.valueOf(
                color(mDark ? R.color.database_table_muted_dark : R.color.database_table_muted)));
    }

    private static void setJavaKindExpanded(ImageView chevron, boolean expanded) {
        chevron.animate().cancel();
        chevron.animate().rotation(expanded ? 180f : 0f).setDuration(160).start();
    }

    private boolean validateFileName(EditText input, String name) {
        if (name.length() == 0) { input.setError(mContext.getString(R.string.err_name_empty)); return false; }
        if (".".equals(name) || "..".equals(name) || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0
                || name.indexOf('\0') >= 0 || name.indexOf('\n') >= 0 || name.indexOf('\r') >= 0) {
            input.setError(mContext.getString(R.string.err_file_name)); return false;
        }
        input.setError(null);
        return true;
    }

    private void createdFile(File dir, File created, boolean open) {
        if (dir != null) mExpanded.add(dir.getAbsolutePath());
        if (open) mSelected = created;
        refresh();
        mListener.onTreeChanged();
        if (open) mListener.onOpenFile(created);
    }

    private void promptRename(final File f) {
        View content = dialogView(R.layout.dialog_rename_file);
        final EditText input = (EditText) content.findViewById(R.id.dialog_input);
        final CheckBox sync = (CheckBox) content.findViewById(R.id.java_rename_sync);
        final boolean javaFile = f.isFile() && "java".equals(TabModel.extensionOf(f.getName()));
        input.setText(f.getName());
        input.setSelection(0, javaFile ? f.getName().length() - 5 : f.getName().length());
        themeInput(input);
        themeChoice(sync);
        sync.setChecked(javaFile);
        sync.setVisibility(javaFile ? View.VISIBLE : View.GONE);
        final AlertDialog dialog = AppDialogs.builder(dialogContext())
                .setTitle(R.string.dlg_rename)
                .setView(content)
                .setPositiveButton(R.string.action_ok, null)
                .setNegativeButton(R.string.action_cancel, null).create();
        final java.util.concurrent.atomic.AtomicBoolean cancelled = new java.util.concurrent.atomic.AtomicBoolean();
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override public void onDismiss(DialogInterface ignored) { cancelled.set(true); }
        });
        dialog.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override public void onShow(DialogInterface ignored) {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View ignored) {
                        if (mutationsBlocked()) return;
                        String name = input.getText().toString().trim();
                        if (!validateFileName(input, name)) return;
                        if (name.equals(f.getName())) { dialog.dismiss(); return; }
                        if (javaFile) {
                            if (sync.isChecked() && (!name.endsWith(".java")
                                    || !JavaSourceTemplate.isTypeName(name.substring(0, name.length() - 5), mJavaSourceLevel))) {
                                input.setError(mContext.getString(R.string.err_java_rename_name)); return;
                            }
                            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
                            input.setEnabled(false);
                            sync.setEnabled(false);
                            mListener.onRequestJavaRename(f, name, sync.isChecked(), new RenameCallback() {
                                @Override public boolean isCancelled() { return cancelled.get(); }
                                @Override public void onCommitStarted() {
                                    dialog.setCancelable(false);
                                    dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
                                }
                                @Override public void onSuccess(final File renamed) {
                                    mWrap.post(new Runnable() {
                                        @Override public void run() {
                                            if (renamed == null) { onFailure(mContext.getString(R.string.err_rename)); return; }
                                            renamedFile(f, renamed);
                                            dialog.dismiss();
                                        }
                                    });
                                }
                                @Override public void onFailure(final String message) {
                                    mWrap.post(new Runnable() {
                                        @Override public void run() {
                                            if (cancelled.get()) return;
                                            dialog.setCancelable(true);
                                            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(true);
                                            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                                            input.setEnabled(true);
                                            sync.setEnabled(true);
                                            input.setError(message == null ? mContext.getString(R.string.err_rename) : message);
                                        }
                                    });
                                }
                            });
                            return;
                        }
                        File renamed = ProjectFiles.rename(f, name);
                        if (renamed == null) { input.setError(mContext.getString(R.string.err_rename)); return; }
                        renamedFile(f, renamed);
                        dialog.dismiss();
                    }
                });
            }
        });
        dialog.show();
    }

    private void renamedFile(File before, File after) {
        String oldPath = before.getAbsolutePath(), newPath = after.getAbsolutePath();
        if (mSelected != null) mSelected = new File(TabModel.pathAfterRename(
                mSelected.getAbsolutePath(), oldPath, newPath));
        Set<String> expanded = new HashSet<String>();
        for (String path : mExpanded) expanded.add(TabModel.pathAfterRename(path, oldPath, newPath));
        mExpanded.clear();
        mExpanded.addAll(expanded);
        refresh();
        mListener.onRenamed(before, after);
        mListener.onTreeChanged();
    }

    private void themeChoice(CompoundButton choice) {
        choice.setTextColor(color(mDark ? R.color.input_text_dark : R.color.input_text));
        int tint = color(mDark ? R.color.icon_dark : R.color.accent);
        choice.setButtonTintList(ColorStateList.valueOf(tint));
    }


    /**
     * 深色下用深色主题上下文构造框架对话框(弹窗/对话框都要跟着主题)
     * In dark mode framework dialogs are built with a dark theme context, so popups follow the theme.
     */
    /**
     * 对话框输入框的字体/提示色随主题(深色下不改会看不见)
     * Dialog input text and hint colors follow the theme; otherwise they are invisible in dark mode.
     */
    private void themeInput(EditText input) {
        if (input == null) return;
        input.setTextColor(color(mDark ? R.color.input_text_dark : R.color.input_text));
        input.setHintTextColor(color(mDark ? R.color.input_hint_dark : R.color.input_hint));
        input.setBackgroundResource(mDark?R.drawable.bg_app_dialog_input_dark:R.drawable.bg_app_dialog_input);
    }

    private android.content.Context dialogContext() {
        return AppDialogs.context(mContext,mDark);
    }

    private void toast(int resId) {
        AppToast.show(mContext, resId, AppToast.LENGTH_SHORT);
    }

    private int screenWidth() {
        return mViewportWidthPx;
    }
}
