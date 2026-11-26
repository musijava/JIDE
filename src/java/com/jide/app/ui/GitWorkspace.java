package com.jide.app.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.graphics.Typeface;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.method.PasswordTransformationMethod;
import android.text.method.HideReturnsTransformationMethod;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.HorizontalScrollView;
import android.widget.TextView;

import com.jide.app.R;
import com.jide.app.git.GitEnvironment;
import com.jide.app.git.GitCredentialStore;
import com.jide.app.git.GitParticipation;
import com.jide.app.git.GitRepository;
import com.jide.app.project.ProjectFiles;
import com.jide.app.project.ProjectNameRules;

import org.eclipse.jgit.lib.ProgressMonitor;

import java.io.File;
import java.io.InterruptedIOException;
import java.net.URI;
import java.lang.ref.WeakReference;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class GitWorkspace {
    public interface Host {
        boolean isDark();
        File projectRoot();
        boolean beginWorktreeChange();
        boolean beginProjectReplacement();
        void projectReplaced(File backup);
        void endWorktreeChange();
        void openProject(File directory);
        void openFile(File file);
        default void gitVisibilityChanged(boolean visible) { }
        default void gitMinimumWidthChanged() { }
    }

    private static final int HISTORY_PAGE_SIZE = 10;
    private static final Object HISTORY_MORE = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final Object WORK_LOCK = new Object();
    private static Operation activeOperation;
    private static final List<PendingRefresh> PENDING_REFRESHES = new ArrayList<>();
    private static final List<ParticipationSave> PENDING_PARTICIPATION_SAVES = new ArrayList<>();

    private final Activity activity;
    private final Host host;
    private final List<AlertDialog> children = new ArrayList<>();
    private final List<Row> rows = new ArrayList<>();
    private FrameLayout sidebar;
    private View panel;
    private AlertDialog progress;
    private ThemePopupMenu menu;
    private TextView summary;
    private ImageView refreshButton, branchChevron, configEye;
    private LinearLayout branchSelector, participationPage;
    private AnimatedTabBar navigation;
    private boolean branchExpanded, configPasswordVisible, participationLoadPending;
    private ConfigBaseline configBaseline;
    private int itemMinimumWidth;
    private int historyLimit = HISTORY_PAGE_SIZE;
    private Button configSave, configCancel, commitButton, pushButton, initButton;
    private View panelHeading, footer;
    private int navigationBarInset;
    private FrameLayout initializePage;
    private LinearLayout panelContent;
    private FrameLayout contentFrame;
    private ProgressBar loadingRing;
    private Operation inlineOperation;
    private PendingRefresh pendingRefresh;
    private ScrollView configScroll;
    private EditText configOrigin, configUsername, configPassword;
    private boolean configLoaded, configLoading, configRepositoryReady;
    private String configLoadedOrigin = "";
    private ListView list;
    private ArrayAdapter<Row> adapter;
    private final TextView[] tabs = new TextView[4];
    private File panelRoot;
    private PanelData data;
    private Operation operation;
    private GitParticipationDialog participation;
    private ParticipationSave participationSave;
    private boolean participationForceRefreshPending;
    private int page;
    private long generation;
    private boolean closed, dark, fromRight;
    private boolean remoteUnsynced;
    private boolean initialReadFailed;

    public GitWorkspace(Activity activity, Host host) {
        this.activity = activity;
        this.host = host;
        this.dark = host.isDark();
    }

    /**
     * 稳定的宿主视图。挂载、宽度、尺寸调整与侧栏互斥都由主界面负责。
     * Stable host view. Main owns attachment, width, resizing and sidebar exclusivity.
     */
    public View view() {
        if (sidebar == null) {
            sidebar = new FrameLayout(activity) {
                @Override public boolean dispatchTouchEvent(MotionEvent event) {
                    return panel == null || super.dispatchTouchEvent(event);
                }
                @Override public boolean dispatchKeyEvent(KeyEvent event) {
                    return panel == null || super.dispatchKeyEvent(event);
                }
            };
            sidebar.setVisibility(View.GONE);
        }
        return sidebar;
    }

    public boolean isVisible() { return panel != null && sidebar != null && sidebar.getVisibility() == View.VISIBLE; }

    public void toggle() { if (isVisible()) hide(); else show(); }

    /**
     * 固定的操作行保持在导航之上；侧栏本身仍占满整高。
     * The fixed action row stays above navigation; the sidebar itself remains full height.
     */
    public void setNavigationBarInset(int inset) {
        navigationBarInset = Math.max(0, inset);
        if (footer != null) applyNavigationBarInset(footer);
    }

    private void applyNavigationBarInset(View row) {
        int bottom = dp(12) + navigationBarInset;
        if (row.getPaddingBottom() != bottom) {
            row.setPadding(row.getPaddingLeft(), row.getPaddingTop(), row.getPaddingRight(), bottom);
        }
    }

    /**
     * 侧栏控件朝向编辑器，与物理展开边缘相对。
     * Sidebar controls face the editor, opposite the physical opening edge.
     */
    public void setFromRight(boolean value) {
        fromRight = value;
        if (list instanceof OverflowListView) ((OverflowListView) list).setThumbLeft(value);
        if (configScroll instanceof ContentScrollView) ((ContentScrollView) configScroll).thumb.setLeft(value);
        if (footer instanceof LinearLayout)
            ((LinearLayout) footer).setGravity(Gravity.CENTER_VERTICAL | (value ? Gravity.LEFT : Gravity.RIGHT));
        if (participation != null) participation.setFromRight(value);
    }

    public void setDarkTheme(boolean value) {
        if (dark == value) return;
        boolean visible = isVisible();
        dark = value;
        if (visible) { hide(); show(); }
    }

    /**
     * 结束这个可见会话，但不提前释放工作线程持有的仓库租约。
     * End this visible session without releasing a worker's repository lease early.
     */
    public void hide() {
        if (panel == null) return;
        Operation running = operation;
        if (running != null && !running.task.durable() && running.panelOwner == panel
                && (running.inlineLoading || running.task.background())) running.monitor.cancelled = true;
        clearPendingRefresh();
        inlineOperation = null;
        panel.clearFocus();
        disableInteraction(panel);
        panel = null;
        if (sidebar != null) sidebar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        clearConfigurationSecret();
        disposeParticipation();
        ++generation;
        dismissMenu();
        if (progress != null) progress.dismiss();
        progress = null;
        for (AlertDialog dialog : new ArrayList<>(children)) dialog.dismiss();
        children.clear();
        host.gitVisibilityChanged(false);
    }

    private static void disableInteraction(View view) {
        view.setEnabled(false);
        view.setFocusable(false);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int index = 0; index < group.getChildCount(); index++) disableInteraction(group.getChildAt(index));
        }
    }

    /**
     * 由宿主在其滑出后调用；重新打开的会话必须保持已挂载状态。
     * Called by the host after its slide-out; a reopened session must remain attached.
     */
    public void finishHide() {
        if (panel != null || sidebar == null) return;
        for (int index = 0; index < sidebar.getChildCount(); index++) sidebar.getChildAt(index).setVisibility(View.GONE);
        sidebar.removeAllViews();
        sidebar.setVisibility(View.GONE);
    }

    public boolean isBusy() {
        synchronized (WORK_LOCK) { return activeOperation != null; }
    }

    public boolean isChangingWorktree() {
        return hasWorktreeOperation();
    }

    /**
     * 在替换用的 Activity 还原任何文件或创建控制器之前即可用。
     * Available before a replacement Activity restores any files or constructs a controller.
     */
    public static boolean hasWorktreeOperation() {
        synchronized (WORK_LOCK) {
            return activeOperation != null && activeOperation.changingWorktree;
        }
    }

    public void show() {
        if (!available()) return;
        File root = host.projectRoot();
        if (isVisible() && sameRoot(root, panelRoot)) return;
        hide();
        finishHide();
        panelRoot = root;
        data = null;
        remoteUnsynced = false;
        initialReadFailed = false;
        page = 0;
        configLoaded = false;
        configLoading = false;
        configRepositoryReady = false;
        configLoadedOrigin = "";
        itemMinimumWidth = 0;
        clearConfigurationSecret();
        disposeParticipation();
        historyLimit = HISTORY_PAGE_SIZE;
        Context context = context();
        int height = dp(390);
        LinearLayout body = new PanelLayout(context, height);
        LinearLayout heading = new LinearLayout(context);
        heading.setPadding(dp(12), dp(14), dp(12), dp(4));
        heading.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = label(activity.getString(R.string.git_title), 14);
        title.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams titleSize = params(0, -2);
        titleSize.weight = 1;
        heading.addView(title, titleSize);
        refreshButton = iconButton(R.drawable.ic_refresh, R.string.git_refresh, this::refreshRemote);
        heading.addView(refreshButton, params(dp(32), dp(32)));
        ImageView actions = iconButton(R.drawable.ic_more, R.string.git_actions, null);
        actions.setOnClickListener(this::showActions);
        heading.addView(actions, params(dp(32), dp(32)));
        panelHeading = heading;
        body.addView(heading, params(-1, -2));
        contentFrame = new FrameLayout(context);
        panelContent = column();
        panelContent.setPadding(dp(12), 0, dp(12), 0);
        branchSelector = new LinearLayout(context);
        branchSelector.setGravity(Gravity.CENTER_VERTICAL);
        branchSelector.setMinimumHeight(dp(40));
        summary = label(activity.getString(R.string.git_loading), 12);
        summary.setGravity(Gravity.CENTER_VERTICAL);
        summary.setMinHeight(dp(40));
        summary.setPadding(0, 0, 0, 0);
        summary.setSingleLine(true);
        summary.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams summarySize = params(0, -2); summarySize.weight = 1;
        branchSelector.addView(summary, summarySize);
        summary.setClickable(false);
        summary.setFocusable(false);
        branchChevron = new ImageView(context);
        branchChevron.setImageResource(R.drawable.ic_chevron_down);
        branchChevron.setImageTintList(ColorStateList.valueOf(muted()));
        branchChevron.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        branchChevron.setPadding(dp(10), dp(10), dp(10), dp(10));
        branchChevron.setClickable(false);
        branchChevron.setFocusable(false);
        branchChevron.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        branchSelector.addView(branchChevron, params(dp(40), dp(40)));
        GradientDrawable branchFrame = rounded(surface(), 8);
        branchFrame.setStroke(dp(1), color(R.color.database_table_border, R.color.database_table_border_dark));
        branchSelector.setBackground(new RippleDrawable(ColorStateList.valueOf(dark ? 0x22ffffff : 0x16000000),
                branchFrame, rounded(android.graphics.Color.WHITE, 8)));
        branchSelector.setPadding(dp(12), 0, 0, 0);
        branchSelector.setContentDescription(activity.getString(R.string.git_branch_actions));
        branchSelector.setFocusable(true);
        branchSelector.setOnClickListener(this::showBranches);
        LinearLayout.LayoutParams branchSize = params(-1, -2); branchSize.bottomMargin = dp(8);
        panelContent.addView(branchSelector, branchSize);
        navigation = new AnimatedTabBar(context);
        navigation.setGravity(Gravity.CENTER_VERTICAL);
        int[] titles = {R.string.git_changes, R.string.git_history, R.string.git_participation_tab, R.string.git_configuration};
        for (int index = 0; index < tabs.length; index++) {
            final int selected = index;
            tabs[index] = button(titles[index], () -> selectPage(selected));
            tabs[index].setSingleLine(true);
            tabs[index].setMinHeight(dp(32));
            tabs[index].setPadding(dp(10), dp(3), dp(10), dp(3));
            LinearLayout.LayoutParams size = params(-2, -2);
            size.weight = 1;
            navigation.addView(tabs[index], size);
        }
        LinearLayout.LayoutParams navigationSize = params(-1, -2);
        navigationSize.bottomMargin = dp(6);
        HorizontalScrollView navigationScroll = new HorizontalScrollView(context);
        navigationScroll.setFillViewport(true);
        navigationScroll.setHorizontalScrollBarEnabled(false);
        navigationScroll.addView(navigation, new ViewGroup.LayoutParams(-2, -2));
        panelContent.addView(navigationScroll, navigationSize);
        FrameLayout pages = new FrameLayout(context);
        list = new OverflowListView(context);
        ((OverflowListView) list).thumb.setColors(muted(), accent());
        list.setDivider(new ColorDrawable(android.graphics.Color.TRANSPARENT));
        list.setDividerHeight(dp(4));
        list.setPadding(dp(4), dp(4), dp(4), dp(4));
        list.setBackground(rounded(surface(), 6));
        list.setClipToOutline(true);
        adapter = new ArrayAdapter<Row>(context, android.R.layout.simple_list_item_1, rows) {
            @Override public boolean areAllItemsEnabled() { return false; }
            @Override public boolean isEnabled(int position) { return actionable(getItem(position)); }
            @Override public View getView(int position, View recycled, ViewGroup parent) {
                Row item = getItem(position);
                if (item.value instanceof GitRepository.Change || item.value instanceof GitRepository.Commit) {
                    ItemRow row = recycled instanceof ItemRow ? (ItemRow) recycled : new ItemRow();
                    row.bind(item);
                    return row;
                }
                TextView row = recycled instanceof TextView ? (TextView) recycled : label("", 12);
                bindRow(row, item);
                return row;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> clickRow(view, rows.get(position)));
        pages.addView(list, new FrameLayout.LayoutParams(-1, -1));
        participationPage = column();
        participationPage.setBackground(rounded(surface(), 6));
        participationPage.setClipToOutline(true);
        participationPage.setVisibility(View.GONE);
        pages.addView(participationPage, new FrameLayout.LayoutParams(-1, -1));
        configScroll = contentScroll(-1);
        configScroll.setPadding(0, 0, 0, 0);
        ((ContentScrollView) configScroll).thumb.setLane(dp(2), dp(8));
        configScroll.setFillViewport(false);
        configScroll.setVisibility(View.GONE);
        LinearLayout configuration = column();
        configuration.setPadding(0, dp(4), 0, dp(4));
        configOrigin = configurationField(configuration, R.string.git_remote_url, false);
        configUsername = configurationField(configuration, R.string.git_configuration_username, false);
        configPassword = configurationField(configuration, R.string.git_password, true);
        configEye = addPasswordEye(configuration, configPassword, this::toggleConfigurationPassword);
        resetConfigurationPasswordVisibility();
        TextWatcher configurationWatcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) { updatePanelControls(); }
            @Override public void afterTextChanged(Editable value) { }
        };
        configOrigin.addTextChangedListener(configurationWatcher);
        configUsername.addTextChangedListener(configurationWatcher);
        configPassword.addTextChangedListener(configurationWatcher);
        LinearLayout configButtons = column();
        configCancel = actionButton(R.string.git_configuration_cancel, this::cancelConfigurationChanges, false);
        configCancel.setVisibility(View.GONE);
        LinearLayout.LayoutParams cancelSize = params(-1, -2); cancelSize.bottomMargin = dp(4);
        configButtons.addView(configCancel, cancelSize);
        configSave = actionButton(R.string.git_configuration_save, this::saveConfiguration, true);
        configButtons.addView(configSave, params(-1, -2));
        configuration.addView(configButtons, params(-1, -2));
        configScroll.addView(configuration, new ScrollView.LayoutParams(-1, -2));
        pages.addView(configScroll, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout.LayoutParams pagesSize = params(-1, 0); pagesSize.weight = 1;
        panelContent.addView(pages, pagesSize);
        contentFrame.addView(panelContent, new FrameLayout.LayoutParams(-1, -1));
        initializePage = new FrameLayout(context);
        initializePage.setVisibility(View.GONE);
        initButton = actionButton(R.string.git_init_project, this::initializeRepository, true);
        initializePage.addView(initButton, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        contentFrame.addView(initializePage, new FrameLayout.LayoutParams(-1, -1));
        loadingRing = new ProgressBar(context);
        loadingRing.setIndeterminate(true);
        loadingRing.setIndeterminateTintList(ColorStateList.valueOf(accent()));
        loadingRing.setContentDescription(activity.getString(R.string.git_loading));
        loadingRing.setVisibility(View.GONE);
        contentFrame.addView(loadingRing, new FrameLayout.LayoutParams(dp(32), dp(32), Gravity.CENTER));
        inlineOperation = null;
        body.addView(contentFrame, params(-1, 0));
        footer = panelFooter();
        setFromRight(fromRight);
        body.addView(footer, params(-1, -2));
        view();
        sidebar.setBackgroundResource(dark ? R.drawable.bg_panel_dark : R.drawable.bg_panel);
        sidebar.addView(body, new FrameLayout.LayoutParams(-1, -1));
        panel = body;
        sidebar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        sidebar.setVisibility(View.VISIBLE);
        host.gitMinimumWidthChanged();
        host.gitVisibilityChanged(true);
        render();
        refresh();
    }

    /**
     * 在测量可滚动内容之前预留标题与页脚空间，输入法弹出时同样预留。
     * Reserve the title and footer before sizing scrollable content, including when the IME opens.
     */
    private static final class PanelLayout extends LinearLayout {
        final int preferredContentHeight;
        PanelLayout(Context context, int preferredContentHeight) {
            super(context);
            setOrientation(LinearLayout.VERTICAL);
            this.preferredContentHeight = preferredContentHeight;
        }
        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            if (getChildCount() == 3) {
                int chrome = getPaddingTop() + getPaddingBottom();
                for (int index : new int[] {0, 2}) {
                    View child = getChildAt(index);
                    if (child.getVisibility() == View.GONE) continue;
                    LinearLayout.LayoutParams size = (LinearLayout.LayoutParams) child.getLayoutParams();
                    int childWidth = ViewGroup.getChildMeasureSpec(widthSpec,
                            getPaddingLeft() + getPaddingRight() + size.leftMargin + size.rightMargin, size.width);
                    child.measure(childWidth, View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                    chrome += child.getMeasuredHeight() + size.topMargin + size.bottomMargin;
                }
                LinearLayout.LayoutParams contentSize = (LinearLayout.LayoutParams) getChildAt(1).getLayoutParams();
                int available = View.MeasureSpec.getMode(heightSpec) == View.MeasureSpec.UNSPECIFIED
                        ? preferredContentHeight : Math.max(0, View.MeasureSpec.getSize(heightSpec) - chrome
                                - contentSize.topMargin - contentSize.bottomMargin);
                contentSize.height = available;
            }
            super.onMeasure(widthSpec, heightSpec);
        }
    }

    private interface ThumbScroll {
        int contentHeight();
        int offset();
        void scrollTo(int offset);
        default double dragFraction() { return Double.NaN; }
        default void scrollToFraction(double fraction, int range) { scrollTo((int) Math.round(fraction * range)); }
    }

    /**
     * 静止的边缘滑块。普通行/内容触摸原样穿透。
     * A stationary edge thumb. Ordinary row/content touches pass through unchanged.
     */
    private static final class DragThumb {
        final View host;
        final ThumbScroll scroll;
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final float density;
        float edgeInset, hitWidth;
        boolean left;
        int normalColor = 0x885E6066, activeColor = 0xFF3574F0;
        int pointer = -1;
        boolean ownsGesture;
        float grab;
        DragThumb(View host, ThumbScroll scroll) {
            this.host = host; this.scroll = scroll;
            density = host.getResources().getDisplayMetrics().density;
            hitWidth = 18f * density;
        }
        void setColors(int normal, int active) {
            normalColor = (normal & 0x00ffffff) | 0x99000000;
            activeColor = active;
            host.invalidate();
        }
        void setLane(int inset, int width) {
            edgeInset = Math.max(0, inset);
            hitWidth = Math.max(6f * density, width);
            host.invalidate();
        }
        void setLeft(boolean value) {
            if (left == value) return;
            reset();
            left = value;
            host.invalidate();
        }
        FileTreeScrollbarGeometry geometry() {
            return new FileTreeScrollbarGeometry(host.getHeight(), scroll.contentHeight(), scroll.offset(), density);
        }
        void draw(Canvas canvas) {
            FileTreeScrollbarGeometry geometry = geometry();
            if (!geometry.scrollable() || !host.isEnabled()) { reset(); return; }
            double fraction = scroll.dragFraction();
            float top = geometry.top;
            if (pointer >= 0 && !Double.isNaN(fraction)) top = geometry.trackTop
                    + (geometry.trackBottom - geometry.trackTop - geometry.height) * (float) fraction;
            paint.setColor(pointer >= 0 ? activeColor : normalColor);
            int saved = canvas.save();
            canvas.translate(host.getScrollX(), host.getScrollY());
            float start = left ? Math.min(host.getWidth(), edgeInset) : Math.max(0, host.getWidth() - edgeInset - 6f * density);
            canvas.drawRect(start, top,
                    Math.min(host.getWidth(), start + 6f * density), top + geometry.height, paint);
            canvas.restoreToCount(saved);
        }
        boolean begin(MotionEvent event) {
            reset();
            if (!host.isEnabled() || event.getPointerCount() != 1) return false;
            FileTreeScrollbarGeometry geometry = geometry();
            boolean inLane = left ? event.getX() >= edgeInset && event.getX() < Math.min(host.getWidth(), edgeInset + hitWidth)
                    : FileTreeScrollbarGeometry.inScrollLane(event.getX(), host.getWidth(), edgeInset, hitWidth);
            if (!inLane
                    || !geometry.hitsThumb(event.getY(), 4f * density)) return false;
            ownsGesture = true;
            pointer = event.getPointerId(0);
            grab = Math.max(0, Math.min(geometry.height, event.getY() - geometry.top));
            if (host.getParent() != null) host.getParent().requestDisallowInterceptTouchEvent(true);
            host.invalidate();
            return true;
        }
        boolean touch(MotionEvent event) {
            if (!ownsGesture) return false;
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) { reset(); return true; }
            if (event.getPointerCount() != 1 || action == MotionEvent.ACTION_POINTER_DOWN
                    || action == MotionEvent.ACTION_POINTER_UP || !host.isEnabled()
                    || !geometry().scrollable()) {
                pointer = -1;
                host.invalidate();
                return true;
            }
            int index = event.findPointerIndex(pointer);
            if (index < 0) { pointer = -1; host.invalidate(); return true; }
            if (action == MotionEvent.ACTION_MOVE) {
                FileTreeScrollbarGeometry geometry = geometry();
                double travel = geometry.trackBottom - geometry.trackTop - geometry.height;
                double fraction = travel <= 0 ? 0d : Math.max(0d, Math.min(1d,
                        (event.getY(index) - grab - geometry.trackTop) / travel));
                scroll.scrollToFraction(fraction, geometry.range);
            }
            host.invalidate();
            return true;
        }
        void reset() {
            if (!ownsGesture && pointer < 0) return;
            ownsGesture = false;
            pointer = -1;
            if (host.getParent() != null) host.getParent().requestDisallowInterceptTouchEvent(false);
            host.invalidate();
        }
    }

    /**
     * 让滑块手势保持在稳定的行坐标空间；相邻像素移动复用已测量的行。
     * Keep a thumb gesture in stable row space; reuse measured rows for nearby pixel moves.
     */
    private static final class OverflowListView extends ListView {
        final DragThumb thumb;
        private int targetPosition = -1, targetCount;
        private double targetFraction;
        private boolean targetBottom, framePosted, settlingAfterRelease;
        private int gestureCount, gestureWidth, gestureHeight;
        private double gestureRows, queuedFraction = Double.NaN, lastFraction = Double.NaN;
        private final Runnable scrollFrame = new Runnable() {
            @Override public void run() { framePosted = false; flushThumbScroll(); }
        };
        OverflowListView(Context context) {
            super(context);
            // 每张卡片自带圆角涟漪；原生行选择器是矩形。
            // Each card supplies its own rounded ripple; the native row selector is rectangular.
            setSelector(new ColorDrawable(android.graphics.Color.TRANSPARENT));
            setVerticalScrollBarEnabled(false);
            setFastScrollEnabled(false);
            setFastScrollAlwaysVisible(false);
            setSmoothScrollbarEnabled(true);
            thumb = new DragThumb(this, new ThumbScroll() {
                @Override public int contentHeight() { return getHeight() + pixelRange(); }
                @Override public int offset() {
                    int extent = Math.max(1, computeVerticalScrollExtent());
                    int range = pixelRange();
                    if (!canScrollVertically(-1)) return 0;
                    if (!canScrollVertically(1)) return range;
                    return Math.max(0, (int) Math.min(range,
                            computeVerticalScrollOffset() * (double) getHeight() / extent));
                }
                @Override public void scrollTo(int offset) {
                    int range = pixelRange();
                    requestThumbScroll(range <= 0 ? 0d : offset / (double) range);
                }
                @Override public void scrollToFraction(double fraction, int range) { requestThumbScroll(fraction); }
                @Override public double dragFraction() {
                    return Double.isNaN(queuedFraction) ? lastFraction : queuedFraction;
                }
            });
        }
        private boolean thumbEnvironmentCurrent() {
            return isEnabled() && isShown() && getCount() == gestureCount
                    && getWidth() == gestureWidth && getHeight() == gestureHeight;
        }
        private boolean validThumbDrag() {
            return thumb.ownsGesture && thumb.pointer >= 0 && thumbEnvironmentCurrent();
        }
        void setThumbLeft(boolean left) {
            if (thumb.left != left) cancelThumbScroll();
            thumb.setLeft(left);
        }
        private void requestThumbScroll(double fraction) {
            if (!validThumbDrag() || pixelRange() <= 0) { cancelThumbScroll(); return; }
            fraction = Math.max(0d, Math.min(1d, fraction));
            if (fraction == lastFraction && Double.isNaN(queuedFraction)) return;
            queuedFraction = fraction;
            clearThumbTarget();
            if (!framePosted) { framePosted = true; postOnAnimation(scrollFrame); }
        }
        private void flushThumbScroll() {
            if (Double.isNaN(queuedFraction)) return;
            double fraction = queuedFraction;
            queuedFraction = Double.NaN;
            if (!validThumbDrag() || !thumb.geometry().scrollable()) { cancelThumbScroll(); return; }
            lastFraction = fraction;
            clearThumbTarget();
            double rows = fraction * gestureRows;
            targetBottom = fraction >= 1d;
            targetPosition = targetBottom ? gestureCount - 1 : Math.min(gestureCount - 1, (int) rows);
            targetFraction = targetBottom ? 0d : Math.max(0d, Math.min(1d, rows - targetPosition));
            targetCount = gestureCount;
            int childIndex = targetPosition - getFirstVisiblePosition();
            View child = childIndex < 0 || childIndex >= getChildCount() ? null : getChildAt(childIndex);
            if (child != null && child.getHeight() > 0) positionThumbTarget(child);
            else setSelectionFromTop(targetPosition, 0);
        }
        private void clearThumbTarget() {
            targetPosition = -1;
            settlingAfterRelease = false;
        }
        private void positionThumbTarget(View child) {
            int position = targetPosition;
            int top = targetBottom
                    ? getHeight() - getPaddingTop() - getPaddingBottom() - child.getHeight()
                    : -(int) Math.round(targetFraction * child.getHeight());
            int distance = child.getTop() - getPaddingTop() - top;
            clearThumbTarget();
            if (distance == 0) return;
            // 原生 scrollListBy 每步最多滚动 viewport - 1；远距离目标改用精确摆放。
            // Native scrollListBy caps each step to viewport - 1; distant targets use exact placement.
            int limit = Math.max(0, getHeight() - getPaddingTop() - getPaddingBottom() - 1);
            if (Math.abs((long) distance) <= limit) scrollListBy(distance);
            else setSelectionFromTop(position, top);
        }
        private void finishThumbScroll() {
            if (targetPosition < 0) return;
            if ((!validThumbDrag() && !settlingAfterRelease) || !isEnabled() || !isShown()
                    || getCount() != targetCount || getWidth() != gestureWidth || getHeight() != gestureHeight) {
                clearThumbTarget();
                return;
            }
            int childIndex = targetPosition - getFirstVisiblePosition();
            if (childIndex < 0 || childIndex >= getChildCount()) return;
            View child = getChildAt(childIndex);
            if (child != null && child.getHeight() > 0) positionThumbTarget(child);
        }
        private void cancelThumbScroll() {
            removeCallbacks(scrollFrame);
            framePosted = false;
            queuedFraction = lastFraction = Double.NaN;
            clearThumbTarget();
            if (thumb != null) thumb.reset();
        }
        private int pixelRange() {
            if (getHeight() <= 0 || !(canScrollVertically(-1) || canScrollVertically(1))) return 0;
            int extent = Math.max(1, computeVerticalScrollExtent());
            return (int) Math.min(Integer.MAX_VALUE - getHeight(), Math.max(0,
                    (computeVerticalScrollRange() - extent) * (double) getHeight() / extent));
        }
        @Override protected void dispatchDraw(Canvas canvas) {
            if (thumb.ownsGesture && !thumbEnvironmentCurrent()) cancelThumbScroll();
            super.dispatchDraw(canvas);
            thumb.draw(canvas);
        }
        @Override public boolean onInterceptTouchEvent(MotionEvent event) {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                cancelThumbScroll();
                if (thumb.begin(event)) {
                    gestureCount = getCount(); gestureWidth = getWidth(); gestureHeight = getHeight();
                    // 不同高度的提交行进入视野时，ListView 的可见高度估算会变化。
                    // ListView's extent estimate changes as differently sized commit rows enter view.
                    gestureRows = Math.max(0d, gestureCount - Math.max(1, computeVerticalScrollExtent()) / 100d);
                    smoothScrollBy(0, 0);
                    return true;
                }
            }
            return thumb.ownsGesture || super.onInterceptTouchEvent(event);
        }
        @Override public boolean onTouchEvent(MotionEvent event) {
            if (!thumb.ownsGesture) return super.onTouchEvent(event);
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_CANCEL) { cancelThumbScroll(); return true; }
            if (action == MotionEvent.ACTION_UP) {
                removeCallbacks(scrollFrame); framePosted = false;
                flushThumbScroll();
                settlingAfterRelease = targetPosition >= 0 && validThumbDrag();
                queuedFraction = lastFraction = Double.NaN;
                return thumb.touch(event);
            }
            if (event.getPointerCount() != 1 || action == MotionEvent.ACTION_POINTER_DOWN
                    || action == MotionEvent.ACTION_POINTER_UP || !validThumbDrag()
                    || event.findPointerIndex(thumb.pointer) < 0 || !thumb.geometry().scrollable()) {
                removeCallbacks(scrollFrame); framePosted = false;
                queuedFraction = lastFraction = Double.NaN;
                clearThumbTarget();
                thumb.pointer = -1;
                invalidate();
                return true;
            }
            return thumb.touch(event);
        }
        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            super.onLayout(changed, left, top, right, bottom);
            if (!thumb.geometry().scrollable() || thumb.ownsGesture && !thumbEnvironmentCurrent()) cancelThumbScroll();
            else finishThumbScroll();
        }
        @Override protected void onVisibilityChanged(View changed, int visibility) {
            super.onVisibilityChanged(changed, visibility);
            if (visibility != View.VISIBLE) cancelThumbScroll();
        }
        @Override public void setEnabled(boolean enabled) {
            super.setEnabled(enabled);
            if (!enabled) cancelThumbScroll();
        }
        @Override public void onWindowFocusChanged(boolean focused) {
            super.onWindowFocusChanged(focused);
            if (!focused) cancelThumbScroll();
        }
        @Override protected void onDetachedFromWindow() {
            cancelThumbScroll(); super.onDetachedFromWindow();
        }
    }

    /**
     * 包裹内容的自然高度，同时受可用空间与可选的详情上限约束。
     * Wrap natural content height while respecting the available space and optional details cap.
     */
    private static final class ContentScrollView extends ScrollView {
        private final int maximumHeight;
        final DragThumb thumb;
        ContentScrollView(Context context, int maximumHeight) {
            super(context);
            this.maximumHeight = maximumHeight;
            setFillViewport(false);
            setVerticalScrollBarEnabled(false);
            thumb = new DragThumb(this, new ThumbScroll() {
                @Override public int contentHeight() {
                    return getChildCount() == 0 ? 0 : getChildAt(0).getHeight() + getPaddingTop() + getPaddingBottom();
                }
                @Override public int offset() { return getScrollY(); }
                @Override public void scrollTo(int offset) { ContentScrollView.this.scrollTo(0, offset); }
            });
        }
        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            if (maximumHeight >= 0) {
                int mode = View.MeasureSpec.getMode(heightSpec);
                int available = mode == View.MeasureSpec.UNSPECIFIED ? maximumHeight
                        : Math.min(maximumHeight, View.MeasureSpec.getSize(heightSpec));
                heightSpec = View.MeasureSpec.makeMeasureSpec(available, View.MeasureSpec.AT_MOST);
            }
            super.onMeasure(widthSpec, heightSpec);
        }
        @Override protected void dispatchDraw(Canvas canvas) { super.dispatchDraw(canvas); thumb.draw(canvas); }
        @Override public boolean onInterceptTouchEvent(MotionEvent event) {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN && thumb.begin(event)) {
                fling(0);
                return true;
            }
            return thumb.ownsGesture || super.onInterceptTouchEvent(event);
        }
        @Override public boolean onTouchEvent(MotionEvent event) { return thumb.touch(event) || super.onTouchEvent(event); }
        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            super.onLayout(changed, left, top, right, bottom);
            if (!thumb.geometry().scrollable()) thumb.reset();
        }
        @Override protected void onVisibilityChanged(View changed, int visibility) {
            super.onVisibilityChanged(changed, visibility);
            if (visibility != View.VISIBLE && thumb != null) thumb.reset();
        }
        @Override public void setEnabled(boolean enabled) { super.setEnabled(enabled); if (!enabled && thumb != null) thumb.reset(); }
        @Override protected void onDetachedFromWindow() { thumb.reset(); super.onDetachedFromWindow(); }
    }

    private ContentScrollView contentScroll(int maximumHeight) {
        ContentScrollView scroll = new ContentScrollView(context(), maximumHeight);
        scroll.thumb.setColors(muted(), accent());
        scroll.setPadding(0, 0, dp(12), 0);
        return scroll;
    }

    /**
     * 行宽在渲染时缓存；调整尺寸期间只测量四个页签标签。
     * Row widths are cached at render time; only four tab labels are measured during resizing.
     */
    public int minimumWidthPx() {
        int width = dp(24);
        int[] titles = {R.string.git_changes, R.string.git_history, R.string.git_participation_tab, R.string.git_configuration};
        for (int index = 0; index < tabs.length; index++) {
            TextView tab = tabs[index];
            if (tab == null) tab = button(titles[index], null);
            android.graphics.Paint paint = new android.graphics.Paint(tab.getPaint());
            paint.setTypeface(Typeface.create(tab.getTypeface(), Typeface.BOLD));
            width += Math.max(dp(44), (int) Math.ceil(paint.measureText(activity.getString(titles[index]))) + dp(20));
        }
        return Math.max(itemMinimumWidth, Math.max(dp(240), width));
    }

    private void updateItemMinimumWidth() {
        int width = 0;
        if (data != null && data.snapshot != null) {
            ItemRow item = new ItemRow();
            for (GitRepository.Change change : data.snapshot.changes) {
                item.bind(new Row("", change));
                width = Math.max(width, item.naturalWidth());
            }
            for (GitRepository.Commit commit : data.commits) {
                item.bind(new Row("", commit));
                width = Math.max(width, item.naturalWidth());
            }
            if (width > 0) width += panelContent.getPaddingLeft() + panelContent.getPaddingRight()
                    + list.getPaddingLeft() + list.getPaddingRight();
        }
        if (itemMinimumWidth == width) return;
        itemMinimumWidth = width;
        host.gitMinimumWidthChanged();
    }

    private ImageView addPasswordEye(LinearLayout form, EditText password, Runnable toggle) {
        LinearLayout.LayoutParams passwordSize = (LinearLayout.LayoutParams) password.getLayoutParams();
        form.removeView(password);
        FrameLayout passwordBox = new FrameLayout(context());
        passwordBox.setBackground(rounded(surface(), 8));
        passwordBox.setPadding(dp(1), dp(1), dp(1), dp(1));
        passwordBox.setAddStatesFromChildren(true);
        GradientDrawable tokenFocus = rounded(android.graphics.Color.TRANSPARENT, 8);
        tokenFocus.setStroke(dp(2), color(R.color.database_table_cell_focus, R.color.database_table_cell_focus_dark));
        GradientDrawable tokenIdle = rounded(android.graphics.Color.TRANSPARENT, 8);
        tokenIdle.setStroke(dp(1), color(R.color.database_table_border, R.color.database_table_border_dark));
        StateListDrawable tokenBorder = new StateListDrawable();
        tokenBorder.addState(new int[] {android.R.attr.state_focused}, tokenFocus);
        tokenBorder.addState(new int[0], tokenIdle);
        passwordBox.setForeground(tokenBorder);
        password.setBackground(null);
        // 预留的正是眼睛按钮的触摸区域；视觉间隙由其自身 padding 提供。
        // Reserve exactly the eye's touch area; its own padding supplies the visual gap.
        password.setPadding(dp(8), dp(4), dp(32), dp(4));
        passwordBox.addView(password, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_VERTICAL));
        ImageView eye = iconButton(R.drawable.git_ic_visibility, R.string.git_token_show, toggle);
        eye.setPadding(dp(9), dp(9), dp(9), dp(9));
        passwordBox.addView(eye, new FrameLayout.LayoutParams(dp(32), dp(32), Gravity.END | Gravity.CENTER_VERTICAL));
        form.addView(passwordBox, passwordSize);
        return eye;
    }

    private EditText configurationField(LinearLayout form, int title, boolean password) {
        TextView caption = label(activity.getString(title), 12);
        caption.setTextColor(muted());
        LinearLayout.LayoutParams size = params(-1, -2);
        size.topMargin = dp(4);
        form.addView(caption, size);
        return input(form, title, "", password);
    }

    private LinearLayout panelFooter() {
        LinearLayout footer = new LinearLayout(context());
        footer.setGravity(Gravity.CENTER_VERTICAL | (fromRight ? Gravity.LEFT : Gravity.RIGHT));
        footer.setPadding(dp(12), dp(4), dp(12), dp(12));
        applyNavigationBarInset(footer);
        commitButton = actionButton(R.string.git_commit, this::showCommit, false);
        pushButton = actionButton(R.string.git_commit_and_push, this::pushOrCommit, true);
        footer.addView(commitButton, params(-2, -2));
        LinearLayout.LayoutParams pushSize = params(-2, -2); pushSize.leftMargin = dp(8);
        footer.addView(pushButton, pushSize);
        return footer;
    }

    private void bindRow(TextView row, Row item) {
        row.setText(item.title);
        row.setTextSize(12);
        row.setTextColor(item.value == null ? muted() : text());
        row.setSingleLine(false);
        row.setMaxLines(4);
        row.setEllipsize(TextUtils.TruncateAt.END);
        row.setPadding(dp(8), dp(7), dp(8), dp(7));
        row.setMinHeight(dp(40));
        row.setGravity(item.value == HISTORY_MORE ? Gravity.CENTER : Gravity.START | Gravity.CENTER_VERTICAL);
        row.setBackground(item.value == null ? null : itemBackground(actionable(item)));
    }

    /**
     * 更改与提交共用紧凑卡片，含清晰的标题、元数据与行尾状态。
     * Changes and commits share a compact card with a clear title, metadata and trailing status.
     */
    private final class ItemRow extends LinearLayout {
        final ImageView icon;
        final TextView primary, secondary, badge;
        ItemRow() {
            super(context());
            setGravity(Gravity.CENTER_VERTICAL);
            setMinimumHeight(dp(40));
            setPadding(dp(8), dp(4), dp(8), dp(4));
            icon = new ImageView(context());
            icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(icon, params(dp(18), dp(18)));
            LinearLayout words = column();
            primary = label("", 12);
            primary.setTypeface(null, Typeface.BOLD);
            primary.setSingleLine(false);
            primary.setMaxLines(Integer.MAX_VALUE);
            primary.setEllipsize(null);
            secondary = label("", 10);
            secondary.setTextColor(muted());
            secondary.setSingleLine(false);
            secondary.setMaxLines(Integer.MAX_VALUE);
            secondary.setEllipsize(null);
            words.addView(primary, params(-1, -2));
            LinearLayout.LayoutParams secondarySize = params(-1, -2);
            secondarySize.topMargin = dp(1);
            words.addView(secondary, secondarySize);
            LinearLayout.LayoutParams wordSize = params(0, -2);
            wordSize.weight = 1;
            wordSize.leftMargin = dp(6);
            addView(words, wordSize);
            badge = label("", 10);
            badge.setSingleLine(true);
            badge.setGravity(Gravity.CENTER);
            badge.setPadding(dp(4), dp(2), dp(4), dp(2));
            LinearLayout.LayoutParams badgeSize = params(-2, -2);
            badgeSize.leftMargin = dp(6);
            addView(badge, badgeSize);
        }
        void bind(Row item) {
            setBackground(itemBackground(true));
            setContentDescription(item.title);
            if (item.value instanceof GitRepository.Change) {
                GitRepository.Change change = (GitRepository.Change) item.value;
                int slash = change.path.lastIndexOf('/');
                primary.setText(change.path.substring(slash + 1));
                secondary.setText(slash < 0 ? "" : change.path.substring(0, slash));
                secondary.setVisibility(slash < 0 ? View.GONE : View.VISIBLE);
                icon.setImageResource(R.drawable.ic_file_generic);
                int status = changeStatus(change);
                int tint = status == R.string.git_status_added ? dark ? 0xFF79C98E : 0xFF287D41
                        : status == R.string.git_status_deleted || status == R.string.git_status_conflict
                        ? dark ? 0xFFFF968B : 0xFFB84740 : accent();
                icon.setImageTintList(ColorStateList.valueOf(tint));
                badge.setTypeface(null, Typeface.BOLD);
                badge.setText(status);
                badge.setTextColor(tint);
                badge.setBackground(rounded((tint & 0x00ffffff) | 0x18000000, 3));
                setContentDescription(change.path + " · " + activity.getString(status));
            } else {
                GitRepository.Commit commit = (GitRepository.Commit) item.value;
                primary.setText(firstLine(commit.message));
                String author = commit.author == null ? "" : commit.author;
                String date = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(new Date(commit.time));
                secondary.setText(author.isEmpty() ? date : author + " · " + date);
                secondary.setVisibility(View.VISIBLE);
                icon.setImageResource(R.drawable.ic_git_tool);
                icon.setImageTintList(ColorStateList.valueOf(accent()));
                badge.setTypeface(Typeface.MONOSPACE);
                badge.setText(commit.id == null ? "" : commit.id.substring(0, Math.min(8, commit.id.length())));
                badge.setTextColor(muted());
                badge.setBackground(rounded(color(R.color.database_table_header, R.color.database_table_header_dark), 3));
            }
        }
        int naturalWidth() {
            LinearLayout words = (LinearLayout) primary.getParent();
            LinearLayout.LayoutParams iconSize = (LinearLayout.LayoutParams) icon.getLayoutParams();
            LinearLayout.LayoutParams wordSize = (LinearLayout.LayoutParams) words.getLayoutParams();
            LinearLayout.LayoutParams badgeSize = (LinearLayout.LayoutParams) badge.getLayoutParams();
            // 极长的路径或标题会换行，而不是把每个抽屉都顶到屏幕上限。
            // A very long path or subject wraps instead of forcing every drawer to its screen cap.
            int wordWidth = Math.min(dp(320), Math.max(textWidth(primary),
                    secondary.getVisibility() == View.GONE ? 0 : textWidth(secondary)));
            return getPaddingLeft() + getPaddingRight() + iconSize.width + iconSize.leftMargin + iconSize.rightMargin
                    + wordSize.leftMargin + wordSize.rightMargin + words.getPaddingLeft() + words.getPaddingRight()
                    + wordWidth + badgeSize.leftMargin + badgeSize.rightMargin + textWidth(badge);
        }
        int textWidth(TextView view) {
            float width = 0;
            for (String line : view.getText().toString().split("\n", -1))
                width = Math.max(width, view.getPaint().measureText(line));
            return (int) Math.ceil(width) + view.getPaddingLeft() + view.getPaddingRight();
        }
    }

    private static int changeStatus(GitRepository.Change change) {
        if (change.conflict) return R.string.git_status_conflict;
        String status = change.workTreeStatus;
        if ("A".equals(status) || "?".equals(status)) return R.string.git_status_added;
        if ("D".equals(status)) return R.string.git_status_deleted;
        return R.string.git_status_modified;
    }

    public void showClone() {
        if (!available()) return;
        if (isBusy()) { toast(R.string.git_busy); return; }
        final File owner = host.projectRoot();
        if (owner == null) { showCloneForm(null, false); return; }
        AlertDialog decision = AppDialogs.builder(activity, dark)
                .setTitle(R.string.git_clone_replace_title)
                .setMessage(activity.getString(R.string.git_clone_replace_message, owner.getName()))
                .setPositiveButton(R.string.git_clone_replace_yes, (dialog, which) -> {
                    if (alive(owner)) showCloneForm(owner, true);
                }).setNegativeButton(R.string.git_clone_replace_no, (dialog, which) -> {
                    if (alive(owner)) showCloneForm(owner, false);
                }).setNeutralButton(R.string.action_cancel, null).create();
        showChild(decision);
    }

    private void showCloneForm(final File owner, final boolean replace) {
        if (!alive(owner)) return;
        LinearLayout form = form();
        addHint(form, activity.getString(replace ? R.string.git_clone_replace_location : R.string.git_clone_location,
                replace ? owner.getAbsolutePath() : ProjectFiles.projectsRoot().getAbsolutePath()));
        EditText url = input(form, R.string.git_remote_url, "", false);
        EditText name = replace ? null : input(form, R.string.git_clone_name, "", false);
        if (name != null) ProjectNameInputFilter.apply(name);
        CredentialFields credentials = new CredentialFields(form);
        AlertDialog dialog = formDialog(R.string.git_clone, form);
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(view -> {
                    if (!alive(owner)) return;
                    String address = url.getText().toString().trim();
                    String rawName = name == null ? "" : name.getText().toString();
                    if (!validUrl(address)) { url.setError(activity.getString(R.string.git_url_invalid)); return; }
                    if (!replace && !validName(rawName)) {
                        name.setError(activity.getString(R.string.git_clone_name_invalid)); return;
                    }
                    File destination = new File(ProjectFiles.projectsRoot(), rawName.trim());
                    Task task = credentials.networkTask(address, (repository, monitor, user, secret) -> {
                            if (replace) return repository.cloneIntoProject(address, owner, user, secret, monitor);
                            if (destination.exists()) throw new DestinationExistsException();
                            File parent = destination.getParentFile();
                            if (!parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory())
                                throw new CloneParentException();
                            repository.cloneRepository(address, destination, user, secret, monitor);
                            return destination;
                        }, replace);
                    if (start(R.string.git_clone, owner, replace, true, task, result -> {
                        toastSuccess(R.string.git_clone);
                        if (replace) {
                            GitRepository.CloneResult cloned = (GitRepository.CloneResult) result;
                            showText(activity.getString(R.string.git_clone), activity.getString(
                                    R.string.git_clone_backup, cloned.backup.getAbsolutePath()), false);
                            data = null;
                            refresh();
                        } else host.openProject((File) result);
                    })) dialog.dismiss();
                }));
        showChild(dialog, credentials::clearInputs);
    }

    /**
     * 取消操作，但在工作线程真正退出之前不释放进程级租约。
     * Cancel without releasing the process-wide lease before the worker actually exits.
     */
    public void close() {
        if (closed) return;
        hide();
        finishHide();
        closed = true;
        clearConfigurationSecret();
        disposeParticipation();
        clearPendingRefresh();
        ++generation;
        Operation running = operation;
        if (running != null && !running.task.durable()) running.monitor.cancelled = true;
        dismissMenu();
        panel = null;
        if (progress != null) progress.dismiss();
        progress = null;
        for (AlertDialog dialog : new ArrayList<>(children)) dialog.dismiss();
        children.clear();
    }

    private void refresh() {
        refresh(false);
    }

    private void refreshRemote() {
        refresh(true);
    }

    private void refresh(final boolean synchronizeRemote) {
        final File root = panelRoot;
        if (!alive(root) || panel == null) return;
        if (root == null) {
            data = new PanelData(null, Collections.emptyList(), Collections.emptyList());
            render();
            return;
        }
        if (deferRefresh(root, synchronizeRemote)) return;
        clearPendingRefresh();
        final int requestedHistoryLimit = historyLimit;
        if (!start(R.string.git_refresh, root, false, false, new Task() {
            @Override boolean inlineLoading() { return true; }
            @Override Object run(GitRepository repository, Monitor monitor) throws Exception {
                if (!new File(root, ".git").exists()) return new PanelData(null,
                        Collections.emptyList(), Collections.emptyList());
                GitRepository.Snapshot snapshot = repository.workingTreeStatus(root);
                Exception warning = null;
                if (synchronizeRemote && validUrl(snapshot.remoteUrl)) {
                    final String remote = snapshot.remoteUrl;
                    try {
                        withSavedCredentials(remote, (user, password) -> {
                            repository.fetch(root, remote, user, password, monitor);
                            return null;
                        });
                    } catch (Exception failure) { warning = failure; }
                    snapshot = repository.workingTreeStatus(root);
                }
                HistoryPage history = readHistory(repository, root, requestedHistoryLimit);
                return new PanelData(snapshot, history.commits,
                        repository.branches(root), warning, synchronizeRemote, history.hasMore);
            }
        }, result -> {
            data = (PanelData) result;
            if (data.snapshot != null && configLoaded && !configRepositoryReady) configLoaded = false;
            if (data.remoteRequested) remoteUnsynced = data.warning != null;
            render();
            if (data.warning != null) showSafeFailure(data.warning, true);
            if (page == 3 && !configLoaded && !configLoading) loadConfiguration();
            if (page == 2) showParticipation(true);
        }) && isBusy()) deferRefresh(root, synchronizeRemote);
    }

    private static HistoryPage readHistory(GitRepository repository, File root, int limit) throws Exception {
        List<GitRepository.Commit> fetched = repository.history(root, limit + 1);
        boolean hasMore = fetched.size() > limit;
        return new HistoryPage(new ArrayList<>(fetched.subList(0, Math.min(limit, fetched.size()))), hasMore, limit);
    }

    private void loadMoreHistory() {
        final File root = panelRoot;
        final View owner = panel;
        final PanelData source = data;
        if (!alive(root) || owner == null || source == null || !source.hasMore || isBusy()) return;
        final int requested = (int) Math.min(Integer.MAX_VALUE - 1L, (long) historyLimit + HISTORY_PAGE_SIZE);
        if (requested == historyLimit) return;
        final int position = list.getFirstVisiblePosition();
        final View first = list.getChildAt(0);
        final int top = first == null ? 0 : first.getTop();
        start(R.string.git_history_more, root, false, false,
                loadingTask((repository, monitor) -> readHistory(repository, root, requested)), result -> {
                    if (panel != owner || data != source) return;
                    HistoryPage loaded = (HistoryPage) result;
                    historyLimit = loaded.limit;
                    data = new PanelData(source.snapshot, loaded.commits, source.branches,
                            source.warning, source.remoteRequested, loaded.hasMore);
                    render();
                    if (page == 1) list.setSelectionFromTop(position, top);
                });
    }

    private boolean deferRefresh(File root, boolean synchronizeRemote) {
        return deferRefresh(root, synchronizeRemote, false);
    }

    private boolean deferRefresh(File root, boolean synchronizeRemote, boolean queueDuringOwnOperation) {
        final View owner = panel;
        if (owner == null || !alive(root)) return false;
        synchronized (WORK_LOCK) {
            if (activeOperation == null || (activeOperation.panelOwner == owner && !queueDuringOwnOperation)) return false;
            if (pendingRefresh != null && pendingRefresh.panel.get() == owner
                    && pendingRefresh.generation == generation && sameRoot(pendingRefresh.root, root)) {
                pendingRefresh.synchronizeRemote |= synchronizeRemote;
            } else {
                if (pendingRefresh != null) PENDING_REFRESHES.remove(pendingRefresh);
                pendingRefresh = new PendingRefresh(this, owner, generation, root, synchronizeRemote);
                PENDING_REFRESHES.add(pendingRefresh);
            }
        }
        panelContent.setVisibility(View.INVISIBLE);
        loadingRing.setVisibility(View.VISIBLE);
        updatePanelControls();
        return true;
    }

    private void clearPendingRefresh() {
        synchronized (WORK_LOCK) {
            if (pendingRefresh != null) PENDING_REFRESHES.remove(pendingRefresh);
            pendingRefresh = null;
        }
    }

    private static void notifyPendingRefreshes() {
        synchronized (WORK_LOCK) {
            if (PENDING_REFRESHES.isEmpty()) return;
        }
        MAIN.post(GitWorkspace::drainPendingRefreshes);
    }

    private static void drainPendingRefreshes() {
        while (true) {
            PendingRefresh waiting;
            synchronized (WORK_LOCK) {
                if (activeOperation != null || PENDING_REFRESHES.isEmpty()) return;
                waiting = PENDING_REFRESHES.remove(0);
            }
            GitWorkspace owner = waiting.owner.get();
            View dialog = waiting.panel.get();
            if (owner == null || owner.pendingRefresh != waiting) continue;
            owner.pendingRefresh = null;
            if (!owner.aliveActivity() || dialog == null || owner.panel != dialog || !owner.isVisible()
                    || owner.generation != waiting.generation || !sameRoot(owner.panelRoot, waiting.root)
                    || !sameRoot(owner.host.projectRoot(), waiting.root)) continue;
            owner.refresh(waiting.synchronizeRemote);
            synchronized (WORK_LOCK) { if (activeOperation != null) return; }
        }
    }

    private void render() {
        if (panel == null || summary == null || adapter == null) return;
        if (list instanceof OverflowListView) ((OverflowListView) list).cancelThumbScroll();
        rows.clear();
        for (int index = 0; index < tabs.length; index++) {
            boolean selected = index == page;
            tabs[index].setSelected(selected);
            tabs[index].setTextColor(selected ? accent() : muted());
            tabs[index].setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);
            tabs[index].setBackground(new RippleDrawable(ColorStateList.valueOf((accent() & 0x00ffffff) | 0x22000000),
                    null, new ColorDrawable(android.graphics.Color.WHITE)));
        }
        navigation.setSelection(page, accent(), color(R.color.database_table_border, R.color.database_table_border_dark));
        if (data == null) {
            summary.setText(R.string.git_loading);
        } else if (data.snapshot == null) {
            summary.setText(panelRoot == null ? R.string.git_no_project : R.string.git_no_repository);
        } else {
            GitRepository.Snapshot snapshot = data.snapshot;
            summary.setText(activity.getString(R.string.git_branch_dropdown, snapshot.branch));
            if (page == 0) {
                for (GitRepository.Change change : snapshot.changes) {
                    StringBuilder detail = new StringBuilder(change.path);
                    if (change.conflict) detail.append('\n').append(activity.getString(R.string.git_conflict_status));
                    rows.add(new Row(detail.toString(), change));
                }
            } else if (page == 1) {
                DateFormat format = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT);
                for (GitRepository.Commit commit : data.commits) {
                    String id = commit.id == null ? "" : commit.id.substring(0, Math.min(8, commit.id.length()));
                    rows.add(new Row(id + "  " + firstLine(commit.message) + "\n"
                            + commit.author + " · " + format.format(new Date(commit.time)), commit));
                }
                if (data.hasMore) rows.add(new Row(activity.getString(R.string.git_history_more), HISTORY_MORE));
            }
        }
        if (rows.isEmpty()) rows.add(new Row(activity.getString(data == null
                ? R.string.git_loading : data.snapshot == null ? panelRoot == null ? R.string.git_no_project : R.string.git_no_repository
                : page == 0 ? R.string.git_no_changes : page == 1 ? R.string.git_no_history
                : R.string.git_no_branches), null));
        adapter.notifyDataSetChanged();
        list.setVisibility(page < 2 ? View.VISIBLE : View.GONE);
        participationPage.setVisibility(page == 2 ? View.VISIBLE : View.GONE);
        configScroll.setVisibility(page == 3 ? View.VISIBLE : View.GONE);
        updateItemMinimumWidth();
        updatePanelControls();
        updateRepositoryLayout();
    }

    private void updateRepositoryLayout() {
        if (panel == null || initializePage == null) return;
        boolean loading = inlineOperation != null;
        boolean uninitialized = panelRoot != null && data != null && data.snapshot == null;
        boolean awaitingRepository = panelRoot != null && data == null && !initialReadFailed;
        boolean hideChrome = uninitialized || awaitingRepository;
        panelHeading.setVisibility(hideChrome ? View.GONE : View.VISIBLE);
        footer.setVisibility(hideChrome ? View.GONE : View.VISIBLE);
        initializePage.setVisibility(uninitialized && !loading ? View.VISIBLE : View.GONE);
        panelContent.setVisibility(hideChrome ? View.GONE : loading ? View.INVISIBLE : View.VISIBLE);
        loadingRing.setVisibility(loading || awaitingRepository ? View.VISIBLE : View.GONE);
    }

    private void initializeRepository() {
        final File root = panelRoot;
        if (root == null || data == null || data.snapshot != null || !alive(root)) return;
        change(R.string.git_init, root, false, (repository, monitor) -> {
            repository.init(root);
            return null;
        });
    }

    private void updatePanelControls() {
        if (panel == null || refreshButton == null) return;
        boolean ready = data != null && data.snapshot != null;
        boolean idle = !isBusy();
        refreshButton.setEnabled(idle);
        summary.setEnabled(ready && idle);
        branchSelector.setEnabled(ready && idle);
        branchChevron.setEnabled(ready && idle);
        if (participation != null) participation.setActive(page == 2 && ready
                && (idle || operation != null && operation.task.participationTask()));
        boolean editable = ready && idle && !configLoading && configRepositoryReady;
        configOrigin.setEnabled(editable);
        configUsername.setEnabled(editable);
        configPassword.setEnabled(editable);
        configEye.setEnabled(editable);
        configSave.setEnabled(editable && configLoaded && configurationDirty());
        boolean edited = configLoaded && configurationEdited();
        configCancel.setVisibility(edited ? View.VISIBLE : View.GONE);
        configCancel.setEnabled(editable && edited);
        boolean hasChanges = ready && !data.snapshot.changes.isEmpty();
        boolean hasUnpushed = ready && data.snapshot.hasUnpushedCommits;
        boolean hasRemote = ready && validUrl(data.snapshot.remoteUrl);
        commitButton.setEnabled(idle && hasChanges);
        pushButton.setVisibility(hasRemote ? View.VISIBLE : View.GONE);
        pushButton.setText(hasUnpushed ? R.string.git_push : R.string.git_commit_and_push);
        pushButton.setEnabled(hasRemote && idle && (hasUnpushed || hasChanges));
        initButton.setEnabled(!ready && panelRoot != null && idle);
    }


    private void showActions(View anchor) {
        if (!alive(panelRoot)) return;
        dismissMenu();
        final File root = panelRoot;
        boolean ready = data != null && data.snapshot != null;
        boolean idle = !isBusy();
        ThemePopupMenu actions = new ThemePopupMenu(activity, dark).maxHeightDp(360);
        menu = actions;
        if (!ready) actions.add(R.string.git_init, () -> change(R.string.git_init, root, false,
                (repository, monitor) -> { repository.init(root); return null; }), root != null && idle);
        actions.add(R.string.git_pull, () -> startRemote(false), ready && idle);
        actions.add(R.string.git_clone, this::showClone, idle);
        actions.show(anchor, true);
    }

    private void clickRow(View anchor, Row row) {
        if (!alive(panelRoot) || row.value == null) return;
        final File root = panelRoot;
        if (row.value == HISTORY_MORE) { loadMoreHistory(); return; }
        if (row.value instanceof GitRepository.Change) {
            GitRepository.Change change = (GitRepository.Change) row.value;
            dismissMenu();
            ThemePopupMenu actions = new ThemePopupMenu(activity, dark);
            menu = actions;
            boolean idle = !isBusy();
            actions.add(R.string.git_diff_current, () -> showDiff(root, change.path), idle);
            actions.add(R.string.git_open_file, () -> {
                if (alive(root)) host.openFile(new File(root, change.path));
            }, idle);
            actions.show(anchor, true);
        } else if (row.value instanceof GitRepository.Branch) {
            GitRepository.Branch branch = (GitRepository.Branch) row.value;
            if (branch.remote) return;
            dismissMenu();
            ThemePopupMenu actions = new ThemePopupMenu(activity, dark);
            menu = actions;
            actions.add(R.string.git_checkout, () -> confirmBranchAction(root, branch, false), !branch.current && !isBusy());
            actions.add(R.string.git_delete_branch, () -> confirmBranchAction(root, branch, true), !branch.current && !isBusy());
            actions.show(anchor, true);
        } else if (row.value instanceof GitRepository.Commit) {
            GitRepository.Commit commit = (GitRepository.Commit) row.value;
            showText(commit.id, commit.author + "\n\n" + commit.message, false);
        }
    }

    private void confirmBranchAction(File root, GitRepository.Branch branch, boolean delete) {
        int title = delete ? R.string.git_delete_branch : R.string.git_checkout;
        AlertDialog dialog = AppDialogs.builder(activity, dark).setTitle(title)
                .setMessage(activity.getString(delete ? R.string.git_delete_branch_confirm
                        : R.string.git_checkout_confirm, branch.name))
                .setPositiveButton(title, (ignored, which) -> change(title, root, !delete,
                        (repository, monitor) -> {
                            if (delete) repository.deleteBranch(root, branch.name);
                            else repository.checkout(root, branch.name);
                            return null;
                        })).setNegativeButton(R.string.action_cancel, null).create();
        showChild(dialog);
    }

    private void showDiff(File root, String path) {
        start(R.string.git_diff_current, root, false, false,
                loadingTask((repository, monitor) -> repository.diffWorkingTree(root, path)),
                result -> showText(path, ((String) result).length() == 0
                        ? activity.getString(R.string.git_no_diff) : (String) result, true));
    }

    private void showCommit() {
        showCommit(false);
    }

    private void pushOrCommit() {
        if (data == null || data.snapshot == null || !validUrl(data.snapshot.remoteUrl) || isBusy()) return;
        if (data.snapshot.hasUnpushedCommits) startRemote(true);
        else if (!data.snapshot.changes.isEmpty()) showCommit(true);
    }

    private void showCommit(boolean pushAfterCommit) {
        final File root = panelRoot;
        final View owner = panel;
        if (!alive(root) || owner == null || data == null || data.snapshot == null) return;
        int title = pushAfterCommit ? R.string.git_commit_and_push : R.string.git_commit;
        start(title, root, false, false, loadingTask((repository, monitor) -> {
            GitRepository.Snapshot snapshot = repository.workingTreeStatus(root);
            if (monitor.isCancelled()) throw new InterruptedIOException();
            return snapshot;
        }), result -> {
            if (panel != owner || !isVisible()) return;
            GitRepository.Snapshot snapshot = (GitRepository.Snapshot) result;
            if (snapshot.changes.isEmpty()) { toast(R.string.git_no_changes); refresh(); return; }
            showCommitForm(root, snapshot, pushAfterCommit);
        });
    }

    private void showCommitForm(final File root, GitRepository.Snapshot snapshot, boolean pushAfterCommit) {
        if (!alive(root) || panel == null) return;
        final View owner = panel;
        final long ticket = generation;
        final CommitSelection selection = new CommitSelection(snapshot);
        final List<CheckBox> choices = new ArrayList<>();
        LinearLayout form = form();
        TextView files = label(activity.getString(R.string.git_commit_files, selection.paths.size()), 12);
        files.setTypeface(null, Typeface.BOLD);
        form.addView(files, params(-1, -2));
        for (int index = 0; index < selection.paths.size(); index++) {
            final int position = index;
            CheckBox choice = new CheckBox(context());
            choice.setText(selection.paths.get(index));
            choice.setTextSize(12);
            choice.setTextColor(text());
            choice.setSingleLine(false);
            CompactChoiceStyle.apply(choice, dark);
            choice.setPadding(0, dp(4), 0, dp(4));
            choice.setContentDescription(activity.getString(R.string.git_commit_select_file, selection.paths.get(index)));
            choice.setChecked(true);
            choice.setOnCheckedChangeListener((button, checked) -> selection.setChecked(position, checked));
            choices.add(choice);
            LinearLayout row = new LinearLayout(context());
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(dp(32));
            row.setPadding(dp(8), 0, dp(8), 0);
            row.setBackground(itemBackground(false));
            row.addView(choice, params(-1, -1));
            row.setOnClickListener(view -> {
                if (choice.isEnabled()) choice.setChecked(!choice.isChecked());
            });
            LinearLayout.LayoutParams size = params(-1, -2);
            size.topMargin = dp(4);
            form.addView(row, size);
        }
        EditText message = input(form, R.string.git_commit_message, "", false);
        message.setSingleLine(false);
        message.setMinLines(2);
        message.setMaxLines(4);
        message.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        EditText name = input(form, R.string.git_author_name, snapshot.authorName, false);
        EditText email = input(form, R.string.git_author_email, snapshot.authorEmail, false);
        email.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        AlertDialog dialog = formDialog(pushAfterCommit ? R.string.git_commit_and_push : R.string.git_commit, form);
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(view -> {
                    if (panel != owner || generation != ticket || !alive(root)) return;
                    String description = message.getText().toString().trim();
                    if (description.isEmpty()) description = "...";
                    String author = name.getText().toString().trim();
                    String address = email.getText().toString().trim();
                    if (author.isEmpty() || address.isEmpty()) {
                        (author.isEmpty() ? name : email).setError(activity.getString(R.string.git_commit_required)); return;
                    }
                    if (submitCommit(root, selection, description, author, address, dialog::dismiss, () -> {
                        if (panel == owner && generation == ticket && dialog.isShowing())
                            setCommitFormEnabled(dialog, choices, message, name, email, true, pushAfterCommit);
                    }, pushAfterCommit)) setCommitFormEnabled(dialog, choices, message, name, email, false, pushAfterCommit);
                }));
        showChild(dialog);
    }

    private void setCommitFormEnabled(AlertDialog dialog, List<CheckBox> choices, EditText message,
            EditText name, EditText email, boolean enabled, boolean pushAfterCommit) {
        for (CheckBox choice : choices) choice.setEnabled(enabled);
        message.setEnabled(enabled);
        name.setEnabled(enabled);
        email.setEnabled(enabled);
        int action = pushAfterCommit ? R.string.git_commit_and_push : R.string.git_commit;
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setText(enabled ? action : R.string.git_commit_running);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(enabled);
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(enabled);
        dialog.setCancelable(enabled);
        dialog.setCanceledOnTouchOutside(enabled);
    }

    private boolean submitCommit(File root, CommitSelection selection, String description, String author,
            String email, Runnable committed, Runnable settled, boolean pushAfterCommit) {
        final List<String> selected = selection.selectedPaths();
        if (selected.isEmpty()) { toast(R.string.git_commit_select_required); return false; }
        if (author.trim().isEmpty() || email.trim().isEmpty()) {
            toast(R.string.git_commit_required); return false;
        }
        final String body = description == null || description.trim().isEmpty() ? "..." : description.trim();
        Task commit = new Task() {
            @Override boolean modalProgress() { return false; }
            @Override Object run(GitRepository repository, Monitor monitor) throws Exception {
                repository.commitSelected(root, selected, body, author, email); return null;
            }
            @Override void settled(boolean success) { settled.run(); }
        };
        return start(R.string.git_commit, root, false, false, commit, result -> {
            committed.run();
            toastSuccess(R.string.git_commit);
            if (data != null && data.snapshot != null) data.snapshot.hasUnpushedCommits = true;
            updatePanelControls();
            if (pushAfterCommit) {
                startRemote(true);
                if (deferRefresh(root, false, true)) return;
            }
            refresh();
        });
    }

    private void showNewBranch() {
        final File root = panelRoot;
        LinearLayout form = form();
        EditText name = input(form, R.string.git_branch_name, "", false);
        AlertDialog dialog = formDialog(R.string.git_create_branch, form);
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(view -> {
                    String branch = name.getText().toString().trim();
                    if (branch.isEmpty()) { name.setError(activity.getString(R.string.git_branch_required)); return; }
                    if (change(R.string.git_create_branch, root, false, (repository, monitor) -> {
                        repository.createBranch(root, branch); return null;
                    })) dialog.dismiss();
                }));
        showChild(dialog);
    }

    private void selectPage(int selected) {
        dismissMenu();
        page = selected;
        render();
        if (page == 3 && !configLoaded && !configLoading) loadConfiguration();
        if (page == 2) showParticipation();
    }

    private void showBranches(View anchor) {
        if (branchExpanded && menu != null && menu.isShowing()) { dismissMenu(); return; }
        final File root = panelRoot;
        if (!alive(root) || data == null || data.snapshot == null) return;
        dismissMenu();
        final View owner = panel;
        final long ticket = generation;
        ThemePopupMenu branches = new ThemePopupMenu(activity, dark).maxHeightDp(360)
                .widthPx(branchSelector.getWidth());
        menu = branches;
        boolean idle = !isBusy();
        branches.add(R.string.git_create_branch, () -> {
            if (panel == owner && generation == ticket && alive(root)) showNewBranch();
        }, idle);
        for (GitRepository.Branch branch : data.branches) if (!branch.remote)
            branches.addWithTrailingAction(branch.current
                    ? activity.getString(R.string.git_current_branch, branch.name) : branch.name,
                    () -> {
                        if (panel == owner && generation == ticket && alive(root)) confirmBranchAction(root, branch, false);
                    }, idle && !branch.current, R.drawable.ic_quick_fix_delete, R.string.git_delete_branch,
                    () -> {
                        if (panel == owner && generation == ticket && alive(root)) confirmBranchAction(root, branch, true);
                    }, idle && !branch.current);
        final ImageView chevron = branchChevron;
        branches.setOnDismissListener(() -> {
            if (branchChevron == chevron && menu == branches) setBranchExpanded(false);
        });
        setBranchExpanded(true);
        branches.show(branchSelector, false);
        if (!branches.isShowing()) setBranchExpanded(false);
    }

    private void setBranchExpanded(boolean expanded) {
        branchExpanded = expanded;
        if (branchChevron == null) return;
        branchChevron.animate().cancel();
        branchChevron.animate().rotation(expanded ? 180f : 0f).setDuration(160).start();
    }

    private boolean configurationDirty() {
        if (configBaseline == null || configOrigin == null || configUsername == null || configPassword == null) return false;
        char[] current = secret(configPassword);
        try { return !configBaseline.matches(configOrigin.getText().toString().trim(),
                configUsername.getText().toString().trim(), current); }
        finally { Arrays.fill(current, '\0'); }
    }

    private void setConfigurationBaseline(String origin, String user, char[] password) {
        if (configBaseline != null) configBaseline.clear();
        configBaseline = new ConfigBaseline(origin, user, password);
        updatePanelControls();
    }

    private boolean configurationEdited() {
        if (configBaseline == null || configOrigin == null || configUsername == null || configPassword == null) return false;
        char[] current = secret(configPassword);
        try { return !configBaseline.matches(configOrigin.getText().toString(),
                configUsername.getText().toString(), current); }
        finally { Arrays.fill(current, '\0'); }
    }

    private void cancelConfigurationChanges() {
        if (panel == null || !alive(panelRoot) || isBusy() || configLoading || !configLoaded
                || !configRepositoryReady || data == null || data.snapshot == null || configBaseline == null) return;
        restoreConfigurationBaseline();
    }

    private void restoreConfigurationBaseline() {
        EditText[] fields = {configOrigin, configUsername, configPassword};
        int[] starts = new int[fields.length], ends = new int[fields.length];
        for (int i = 0; i < fields.length; i++) {
            starts[i] = fields[i].getSelectionStart();
            ends[i] = fields[i].getSelectionEnd();
        }
        configOrigin.setText(configBaseline.origin);
        configUsername.setText(configBaseline.username);
        configPassword.setText(configBaseline.password, 0, configBaseline.password.length);
        for (int i = 0; i < fields.length; i++) {
            fields[i].setSelection(Math.max(0, Math.min(starts[i], fields[i].length())),
                    Math.max(0, Math.min(ends[i], fields[i].length())));
            fields[i].setError(null);
        }
        updatePanelControls();
    }

    private void clearConfigurationSecret() {
        if (configBaseline != null) configBaseline.clear();
        configBaseline = null;
        if (configCancel != null) {
            configCancel.setVisibility(View.GONE);
            configCancel.setEnabled(false);
        }
        if (configPassword != null) configPassword.setText("");
        resetConfigurationPasswordVisibility();
    }

    private void resetConfigurationPasswordVisibility() {
        configPasswordVisible = false;
        if (configPassword != null) configPassword.setTransformationMethod(PasswordTransformationMethod.getInstance());
        if (configEye != null) {
            configEye.setImageResource(R.drawable.git_ic_visibility);
            configEye.setContentDescription(activity.getString(R.string.git_token_show));
        }
    }

    private void toggleConfigurationPassword() {
        if (configPassword == null || !configPassword.isEnabled()) return;
        int start = configPassword.getSelectionStart();
        int end = configPassword.getSelectionEnd();
        configPasswordVisible = !configPasswordVisible;
        configPassword.setTransformationMethod(configPasswordVisible ? HideReturnsTransformationMethod.getInstance()
                : PasswordTransformationMethod.getInstance());
        configPassword.setSelection(Math.max(0, Math.min(start, configPassword.length())),
                Math.max(0, Math.min(end, configPassword.length())));
        configEye.setImageResource(configPasswordVisible ? R.drawable.git_ic_visibility_off : R.drawable.git_ic_visibility);
        configEye.setContentDescription(activity.getString(configPasswordVisible ? R.string.git_token_hide : R.string.git_token_show));
    }

    private void loadConfiguration() {
        final File root = panelRoot;
        if (panel == null || root == null || !alive(root) || configLoading || isBusy()) return;
        configLoading = true;
        Task read = new Task() {
            @Override boolean background() { return true; }
            @Override Object run(GitRepository repository, Monitor monitor) throws Exception {
                if (!new File(root, ".git").exists()) return new ConfigurationData("", "", false, false);
                String remote = repository.status(root).remoteUrl;
                if (!validUrl(remote)) return new ConfigurationData(remote, "", true, false);
                GitCredentialStore.Credentials saved = null;
                try {
                    saved = credentialStore().load(remote);
                    return new ConfigurationData(remote, saved == null ? "" : saved.username, true, false,
                            saved == null ? new char[0] : saved.password);
                } catch (Exception failure) {
                    return new ConfigurationData(remote, "", true, true);
                } finally { if (saved != null) saved.close(); }
            }
            @Override void settled(boolean success) { configLoading = false; }
            @Override void discard(Object result) { if (result instanceof ConfigurationData) ((ConfigurationData) result).clear(); }
        };
        if (!start(R.string.git_configuration, root, false, false, read, result -> {
            if (panel == null || !sameRoot(root, panelRoot)) return;
            ConfigurationData loaded = (ConfigurationData) result;
            configLoaded = true;
            configRepositoryReady = loaded.repository;
            configLoadedOrigin = loaded.origin;
            configOrigin.setText(loaded.origin);
            configUsername.setText(loaded.username);
            configPassword.setText(loaded.password, 0, loaded.password.length);
            resetConfigurationPasswordVisibility();
            setConfigurationBaseline(loaded.origin, loaded.username, loaded.password);
            if (loaded.corrupt) toast(R.string.git_configuration_corrupt);
            updatePanelControls();
        })) {
            configLoading = false;
            updatePanelControls();
        }
    }

    private void saveConfiguration() {
        final File root = panelRoot;
        if (panel == null || !alive(root) || !configLoaded || !configRepositoryReady) return;
        final String address = configOrigin.getText().toString().trim();
        final String user = configUsername.getText().toString().trim();
        if (!validUrl(address)) { configOrigin.setError(activity.getString(R.string.git_url_invalid)); return; }
        if (!validUsername(user)) {
            configUsername.setError(activity.getString(R.string.git_configuration_username_required)); return;
        }
        final char[] provided = secret(configPassword);
        if (provided.length == 0) {
            configPassword.setError(activity.getString(R.string.git_configuration_token_required)); return;
        }
        if (!configurationDirty()) { Arrays.fill(provided, '\0'); return; }
        final String reusableOrigin = configLoadedOrigin;
        Task save = new Task() {
            @Override Object run(GitRepository repository, Monitor monitor) throws Exception {
                return persistConfiguration(repository, root, address, user, provided, reusableOrigin);
            }
            @Override void clear() { Arrays.fill(provided, '\0'); }
        };
        start(R.string.git_configuration_save, root, false, false, save, result -> {
            if (panel == null || !sameRoot(root, panelRoot)) return;
            configLoadedOrigin = address;
            char[] current = secret(configPassword);
            try {
                setConfigurationBaseline(address, user, current);
                restoreConfigurationBaseline();
            }
            finally { Arrays.fill(current, '\0'); }
            toast(R.string.git_configuration_saved);
            if (address.equals(reusableOrigin)) refresh();
            else refreshRemote();
        });
    }

    private Object persistConfiguration(GitRepository repository, File root, String address,
            String user, char[] provided, String reusableOrigin) throws Exception {
        if (!validUrl(address) || !validUsername(user)) throw new ConfigurationRequiredException();
        repository.status(root);
        GitCredentialStore.Credentials saved = null;
        char[] effective = provided.clone();
        try {
            if (effective.length == 0) {
                if (!address.equals(reusableOrigin))
                    throw new GitRepository.UserException(activity.getString(R.string.git_configuration_token_required));
                saved = credentialStore().load(address);
                if (saved == null || !user.equals(saved.username) || saved.password.length == 0)
                    throw new GitRepository.UserException(activity.getString(R.string.git_configuration_token_required));
                effective = saved.password.clone();
            }
            credentialStore().save(address, user, effective);
            try { repository.setRemote(root, address); }
            catch (Exception failure) {
                throw new GitRepository.UserException(activity.getString(R.string.git_configuration_origin_failed));
            }
            return null;
        } finally {
            Arrays.fill(effective, '\0');
            if (saved != null) saved.close();
        }
    }

    private void clearConfiguration() {
        final File root = panelRoot;
        if (panel == null || !alive(root) || !configLoaded || !configRepositoryReady) return;
        final String address = configOrigin.getText().toString().trim();
        if (!validUrl(address)) { configOrigin.setError(activity.getString(R.string.git_url_invalid)); return; }
        start(R.string.git_credentials_clear, root, false, false, task((repository, monitor) -> {
            credentialStore().clear(address); return null;
        }), result -> {
            if (panel == null || !sameRoot(root, panelRoot)) return;
            configUsername.setText("");
            clearConfigurationSecret();
            setConfigurationBaseline(address, "", new char[0]);
            toast(R.string.git_credentials_cleared);
        });
    }

    private void startRemote(final boolean push) {
        final File root = panelRoot;
        if (!alive(root) || panel == null) return;
        final int title = push ? R.string.git_push : R.string.git_pull;
        start(title, root, false, push, loadingTask((repository, monitor) -> prepareRemote(repository, root, monitor, push)),
                result -> {
                    RemotePreparation prepared = (RemotePreparation) result;
                    if (panel == null || !sameRoot(root, panelRoot)) return;
                    if (push && !prepared.hasUnpushedCommits) {
                        if (data != null && data.snapshot != null) data.snapshot.hasUnpushedCommits = false;
                        updatePanelControls();
                        toast(R.string.git_push_no_commits);
                        return;
                    }
                    startConfiguredRemote(root, prepared.origin, push);
                });
    }

    private RemotePreparation prepareRemote(GitRepository repository, File root, Monitor monitor,
            boolean push) throws Exception {
        String remote = configuredOrigin(repository, root);
        if (!push) return new RemotePreparation(remote, true);
        GitCredentialStore.Credentials saved = null;
        try {
            try {
                saved = credentialStore().load(remote);
                if (saved == null || !validUsername(saved.username) || saved.password.length == 0)
                    throw new ConfigurationRequiredException();
            } catch (Exception failure) { throw new ConfigurationRequiredException(); }
            return new RemotePreparation(remote, repository.hasUnpushedCommits(
                    root, remote, saved.username, saved.password, monitor));
        } finally { if (saved != null) saved.close(); }
    }

    private void startConfiguredRemote(final File root, final String remote, final boolean push) {
        final int title = push ? R.string.git_push : R.string.git_pull;
        start(title, root, !push, true, task((repository, monitor) ->
                runConfiguredRemote(repository, root, remote, monitor, push)), completed -> {
                    toastSuccess(title); refresh();
                });
    }

    private String configuredOrigin(GitRepository repository, File root) throws Exception {
        final String remote = repository.status(root).remoteUrl;
        if (!validUrl(remote)) throw new ConfigurationRequiredException();
        GitCredentialStore.Credentials saved = null;
        try {
            saved = credentialStore().load(remote);
            if (saved == null || !validUsername(saved.username) || saved.password.length == 0)
                throw new ConfigurationRequiredException();
            return remote;
        } catch (Exception failure) {
            throw new ConfigurationRequiredException();
        } finally { if (saved != null) saved.close(); }
    }

    private Object runConfiguredRemote(GitRepository repository, File root, String expectedOrigin,
            Monitor monitor, boolean push) throws Exception {
        final String remote = repository.status(root).remoteUrl;
        if (!validUrl(remote) || !remote.equals(expectedOrigin)) throw new ConfigurationRequiredException();
        GitCredentialStore.Credentials saved = null;
        try {
            try {
                saved = credentialStore().load(remote);
                if (saved == null || !validUsername(saved.username) || saved.password.length == 0)
                    throw new ConfigurationRequiredException();
            } catch (Exception failure) { throw new ConfigurationRequiredException(); }
            if (push) repository.push(root, remote, saved.username, saved.password, monitor);
            else repository.pull(root, remote, saved.username, saved.password, monitor);
            return null;
        } finally { if (saved != null) saved.close(); }
    }

    private void showConfigurationRequired() {
        final File root = panelRoot;
        final View owner = panel;
        final long ticket = generation;
        showChild(AppDialogs.builder(activity, dark).setTitle(R.string.git_configuration_required_title)
                .setMessage(R.string.git_configuration_required)
                .setNegativeButton(R.string.git_close, null)
                .setPositiveButton(R.string.git_configuration_open, (dialog, which) -> {
                    if (panel == owner && panel != null && generation == ticket
                            && alive(root) && sameRoot(root, panelRoot)) selectPage(3);
                }).create());
    }

    private boolean change(int title, File root, boolean changesWorktree, Work work) {
        return start(title, root, changesWorktree, false, task(work), result -> {
            toastSuccess(title); refresh();
        });
    }

    private void showParticipation() { showParticipation(false); }

    private void showParticipation(boolean forceRefresh) {
        final File root = panelRoot;
        if (!available() || !alive(root) || panel == null || page != 2) return;
        if (participation == null) {
            final GitParticipationDialog[] owner = new GitParticipationDialog[1];
            owner[0] = new GitParticipationDialog(activity, dark, new GitParticipationDialog.Listener() {
                @Override public void requestDirectory(String directory) {
                    loadParticipation(owner[0], root, directory);
                }
                @Override public void apply(List<String> exclusions) {
                    applyParticipation(owner[0], root, exclusions);
                }
            });
            participation = owner[0];
            participation.setFromRight(fromRight);
            participationPage.addView(participation.view(), params(-1, -1));
        }
        updatePanelControls();
        if (data == null || data.snapshot == null) return;
        loadParticipation(participation, root, participation.directory(), forceRefresh);
    }

    private void disposeParticipation() {
        participationLoadPending = false;
        if (participation != null) participation.dispose();
        participation = null;
        participationSave = null;
        participationForceRefreshPending = false;
        if (participationPage != null) participationPage.removeAllViews();
    }

    private void loadParticipation(GitParticipationDialog view, File root, String directory) {
        loadParticipation(view, root, directory, false);
    }

    private void loadParticipation(final GitParticipationDialog view, final File root,
            final String directory, boolean forceRefresh) {
        if (participation != view || panel == null || page != 2 || !alive(root)) return;
        final List<String> directories = new ArrayList<>(view.loadDirectories(directory, forceRefresh));
        if (directories.isEmpty()) return;
        if (isBusy()) {
            participationLoadPending = true;
            participationForceRefreshPending |= forceRefresh;
            return;
        }
        if (!view.isShowing()) return;
        participationLoadPending = false;
        final long ticket = view.beginLoading(directory, forceRefresh);
        Task task = new Task() {
            @Override boolean background() { return true; }
            @Override boolean participationTask() { return true; }
            @Override Object run(GitRepository repository, Monitor monitor) throws Exception {
                ParticipationData result = new ParticipationData();
                GitParticipation reader = new GitParticipation();
                for (String path : directories) {
                    if (monitor.isCancelled()) throw new InterruptedIOException();
                    try {
                        result.snapshots.add(reader.read(root, path));
                    } catch (InterruptedIOException cancelled) {
                        throw cancelled;
                    } catch (Exception failure) {
                        if (monitor.isCancelled()) throw new InterruptedIOException();
                        result.failedDirectories.add(path);
                        if (path.length() == 0) break;
                    }
                    if (monitor.isCancelled()) throw new InterruptedIOException();
                }
                return result;
            }
            @Override void settled(boolean success) {
                if (participation == view) view.finishLoading(ticket, success);
            }
        };
        if (!start(R.string.git_participation_title, root, false, false, task,
                result -> {
                    if (participation != view) return;
                    ParticipationData loaded = (ParticipationData) result;
                    view.bind(ticket, loaded.snapshots, loaded.failedDirectories);
                })) view.finishLoading(ticket, false);
    }

    private static final class ParticipationData {
        final List<GitParticipation.Snapshot> snapshots = new ArrayList<>();
        final List<String> failedDirectories = new ArrayList<>();
    }

    private void applyParticipation(final GitParticipationDialog view, final File root, List<String> exclusions) {
        if (participation != view || !view.isShowing() || !alive(root) || !view.isLoaded()) return;
        if (participationSave == null || participationSave.view != view)
            participationSave = new ParticipationSave(this, view, root);
        ParticipationSave save = participationSave;
        if (!save.running && !PENDING_PARTICIPATION_SAVES.contains(save))
            save.persisted = new ArrayList<>(view.savedSelection());
        save.latest = new ArrayList<>(exclusions);
        save.revision = view.revision();
        if (!save.running && !PENDING_PARTICIPATION_SAVES.contains(save)) PENDING_PARTICIPATION_SAVES.add(save);
        drainParticipationSaves();
    }

    /**
     * 已请求的选中项在其侧栏或 Activity 关闭后仍然保留。
     * Already requested selections remain durable if their sidebar or Activity is closed.
     */
    private static void drainParticipationSaves() {
        synchronized (WORK_LOCK) { if (activeOperation != null) return; }
        if (PENDING_PARTICIPATION_SAVES.isEmpty()) return;
        final ParticipationSave save = PENDING_PARTICIPATION_SAVES.remove(0);
        final GitWorkspace owner = save.owner;
        final List<String> frozen = new ArrayList<>(save.latest);
        final long revision = save.revision;
        save.running = true;
        save.view.beginApplying();
        Task task = new Task() {
            @Override boolean background() { return true; }
            @Override boolean participationTask() { return true; }
            @Override boolean durable() { return true; }
            @Override Object run(GitRepository repository, Monitor monitor) throws Exception {
                new GitParticipation().apply(save.root, frozen);
                // 即使随后的状态读取不可用，选中也已提交。
                // Selection is committed even if a subsequent status read becomes unavailable.
                try { return repository.workingTreeStatus(save.root); }
                catch (Exception unavailableStatus) { return null; }
            }
            @Override void completed(Exception failure) {
                save.running = false;
                save.view.finishApplying();
                if (failure == null) {
                    save.persisted = new ArrayList<>(frozen);
                    save.view.applied(frozen);
                } else {
                    save.view.revert(revision, save.persisted);
                    if ((!owner.isVisible() || owner.participation != save.view) && owner.alive(save.root))
                        owner.showSafeFailure(failure, false);
                }
                if (save.revision != revision && !save.latest.equals(save.persisted))
                    PENDING_PARTICIPATION_SAVES.add(save);
            }
        };
        if (!owner.start(R.string.git_participation_apply, save.root, false, false, task, result -> {
            if (owner.participation == save.view && owner.data != null && result instanceof GitRepository.Snapshot) {
                PanelData previous = owner.data;
                owner.data = new PanelData((GitRepository.Snapshot) result, previous.commits, previous.branches,
                        previous.warning, previous.remoteRequested, previous.hasMore);
                owner.render();
            }
        })) {
            // 只有当另一个进程级操作先抢到名额时，准入才会失败。
            // Admission can only fail if another process-wide operation acquired the slot.
            save.running = false;
            PENDING_PARTICIPATION_SAVES.add(0, save);
        }
    }

    private static final class ParticipationSave {
        final GitWorkspace owner;
        final GitParticipationDialog view;
        final File root;
        List<String> latest, persisted;
        long revision;
        boolean running;
        ParticipationSave(GitWorkspace owner, GitParticipationDialog view, File root) {
            this.owner = owner; this.view = view; this.root = root;
            persisted = new ArrayList<>(view.savedSelection());
        }
    }

    private boolean start(int title, File root, boolean changesWorktree, boolean network,
            Task task, Accepted accepted) {
        if (!task.durable() && (!available() || !alive(root))) { task.clear(); return false; }
        final Operation request = new Operation(this, root, generation, title, changesWorktree,
                network, task, accepted);
        synchronized (WORK_LOCK) {
            if (activeOperation != null) { task.clear(); if (!task.background()) toast(R.string.git_busy); return false; }
            activeOperation = request;
            operation = request;
        }
        try {
            if (changesWorktree) {
                if (!(request.replacingProject ? host.beginProjectReplacement() : host.beginWorktreeChange())) {
                    task.clear();
                    synchronized (WORK_LOCK) { activeOperation = null; operation = null; }
                    notifyPendingRefreshes();
                    toast(R.string.git_save_first);
                    return false;
                }
                request.hostLease = true;
            }
            if (request.inlineLoading) showInlineLoading(request, true);
            else if (!task.background() && task.modalProgress()) showProgress(request);
            updatePanelControls();
            WORKER.execute(() -> {
                Object result = null;
                Exception error = null;
                try {
                    if (request.monitor.isCancelled()) throw new InterruptedIOException();
                    result = EngineAccess.run(new File(activity.getFilesDir(), "git"), task, request.monitor);
                } catch (Exception failure) {
                    error = failure;
                } catch (LinkageError incompatibleRuntime) {
                    error = new Exception("Git runtime is unavailable on this device");
                } finally {
                    task.clear();
                    final Object completed = result;
                    final Exception failure = error;
                    MAIN.post(() -> finish(request, completed, failure));
                }
            });
        } catch (RuntimeException failure) {
            task.clear();
            finish(request, null, failure);
            return false;
        }
        return true;
    }

    private void finish(Operation request, Object result, Exception failure) {
        try {
            synchronized (WORK_LOCK) {
                if (activeOperation == request) activeOperation = null;
                if (operation == request) operation = null;
            }
            if (request.progressDialog != null) {
                request.progressDialog.dismiss();
                if (progress == request.progressDialog) progress = null;
                request.progressDialog = null;
            }
            if (request.inlineLoading) showInlineLoading(request, false);
            if (request.hostLease) {
                request.hostLease = false;
                try {
                    if (request.replacingProject && failure == null && result instanceof GitRepository.CloneResult)
                        host.projectReplaced(((GitRepository.CloneResult) result).backup);
                } finally {
                    host.endWorktreeChange();
                }
            }
            if (request.generation != generation || !aliveActivity()
                    || (request.inlineLoading || request.task.background())
                    && request.panelOwner != null && panel != request.panelOwner) return;
            if (!sameRoot(request.root, host.projectRoot())) {
                if (failure == null && request.title == R.string.git_clone && result instanceof File)
                    showText(activity.getString(R.string.git_clone), activity.getString(
                            R.string.git_clone_complete_path, ((File) result).getAbsolutePath()), false);
                return;
            }
            request.task.settled(failure == null);
            updatePanelControls();
            if (failure == null) request.accepted.accept(result);
            else {
                if (data == null && request.inlineLoading) {
                    initialReadFailed = true;
                    updateRepositoryLayout();
                }
                if (data == null && summary != null) summary.setText(R.string.git_local_failed);
                showSafeFailure(failure, request.network);
            }
            if (participationLoadPending && page == 2 && !isBusy()) {
                boolean force = participationForceRefreshPending;
                participationForceRefreshPending = false;
                showParticipation(force);
            }
        } finally {
            try { request.task.completed(failure); }
            finally {
                request.task.discard(result);
                drainParticipationSaves();
                notifyPendingRefreshes();
            }
        }
    }

    private void showSafeFailure(Exception failure, boolean network) {
        if (failure instanceof ConfigurationRequiredException) { showConfigurationRequired(); return; }
        int message = failureMessage(failure, network, false);
        AlertDialog.Builder builder = AppDialogs.builder(activity, dark)
                .setTitle(R.string.git_failed).setPositiveButton(R.string.action_ok, null);
        if (failure instanceof GitRepository.UserException) builder.setMessage(failure.getMessage());
        else builder.setMessage(message);
        showChild(builder.create());
    }

    private void showInlineLoading(Operation request, boolean loading) {
        if (panel == null || panel != request.panelOwner || generation != request.generation
                || panelContent == null || loadingRing == null) return;
        if (loading) inlineOperation = request;
        else {
            if (inlineOperation != request) return;
            inlineOperation = null;
        }
        updateRepositoryLayout();
    }

    private void showProgress(Operation request) {
        AlertDialog dialog = AppDialogs.builder(activity, dark).setTitle(request.title)
                .setMessage(R.string.git_working).setNegativeButton(R.string.action_cancel, null).create();
        dialog.setCancelable(false);
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
                .setOnClickListener(view -> {
                    request.monitor.cancelled = true;
                    dialog.setMessage(activity.getString(R.string.git_cancelling));
                    dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
                }));
        request.progressDialog = dialog;
        progress = dialog;
        dialog.show();
    }

    private void showText(String title, String value, boolean code) {
        TextView text = label(value, 12);
        text.setTextIsSelectable(true);
        text.setPadding(dp(12), dp(4), dp(12), dp(8));
        if (code) text.setTypeface(Typeface.MONOSPACE);
        ScrollView scroll = contentScroll(Math.min(dp(340),
                activity.getResources().getDisplayMetrics().heightPixels / 2));
        scroll.addView(text, new ScrollView.LayoutParams(-1, -2));
        LinearLayout body = column();
        body.addView(scroll, params(-1, -2));
        AlertDialog dialog = AppDialogs.builder(activity, dark).setTitle(title)
                .setView(body).setPositiveButton(R.string.git_close, null).create();
        showChild(dialog);
    }

    private void showChild(AlertDialog dialog) {
        showChild(dialog, null);
    }

    private void showChild(AlertDialog dialog, Runnable dismissed) {
        if (!aliveActivity()) {
            dialog.dismiss();
            if (dismissed != null) dismissed.run();
            return;
        }
        children.add(dialog);
        dialog.setOnDismissListener(ignored -> {
            children.remove(dialog);
            if (dismissed != null) dismissed.run();
        });
        dialog.show();
    }

    private AlertDialog formDialog(int title, LinearLayout form) {
        ScrollView scroll = contentScroll(-1);
        scroll.setFillViewport(false);
        scroll.addView(form, new ScrollView.LayoutParams(-1, -2));
        return AppDialogs.builder(activity, dark).setTitle(title).setView(scroll)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(title, null).create();
    }

    private LinearLayout form() {
        LinearLayout form = column();
        form.setPadding(dp(12), dp(4), dp(12), dp(4));
        return form;
    }

    private EditText input(LinearLayout form, int hint, String initial, boolean password) {
        EditText input = new EditText(context());
        input.setTextSize(12);
        input.setTextColor(text());
        input.setHintTextColor(muted());
        input.setSingleLine(true);
        input.setHint(hint);
        input.setText(initial == null ? "" : initial);
        input.setSaveEnabled(false);
        input.setSaveFromParentEnabled(false);
        if (Build.VERSION.SDK_INT >= 26)
            input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        input.setInputType(InputType.TYPE_CLASS_TEXT | (password
                ? InputType.TYPE_TEXT_VARIATION_PASSWORD : InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS));
        input.setBackgroundResource(dark ? R.drawable.bg_app_dialog_input_dark
                : R.drawable.bg_app_dialog_input);
        input.setPadding(dp(8), dp(4), dp(8), dp(4));
        input.setIncludeFontPadding(true);
        input.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        input.setMinHeight(dp(34));
        input.setMinimumHeight(dp(34));
        LinearLayout.LayoutParams size = params(-1, -2);
        size.topMargin = dp(4);
        size.bottomMargin = dp(4);
        form.addView(input, size);
        return input;
    }

    private void addHint(LinearLayout form, String value) {
        TextView hint = label(value, 12);
        hint.setTextColor(muted());
        LinearLayout.LayoutParams size = params(-1, -2);
        size.bottomMargin = dp(4);
        form.addView(hint, size);
    }

    private TextView button(int resource, Runnable action) {
        TextView button = label(activity.getString(resource), 12);
        button.setGravity(Gravity.CENTER);
        button.setMinHeight(dp(32));
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(dark ? 0x22ffffff : 0x16000000),
                rounded(android.graphics.Color.TRANSPARENT, 8), rounded(android.graphics.Color.WHITE, 8)));
        button.setPadding(dp(4), 0, dp(4), 0);
        if (action != null) button.setOnClickListener(ignored -> action.run());
        return button;
    }

    private Button actionButton(int resource, Runnable action, boolean primary) {
        Button button = new Button(context());
        button.setText(resource);
        button.setTextSize(12);
        button.setAllCaps(false);
        button.setMinHeight(dp(32));
        button.setMinimumHeight(dp(32));
        button.setMinWidth(dp(64));
        button.setMinimumWidth(dp(64));
        button.setPadding(dp(12), dp(4), dp(12), dp(4));
        button.setGravity(Gravity.CENTER);
        int normal = primary ? android.graphics.Color.WHITE : text();
        button.setTextColor(new ColorStateList(new int[][] {new int[] {-android.R.attr.state_enabled}, new int[0]},
                new int[] {(normal & 0x00ffffff) | 0x66000000, normal}));
        GradientDrawable shape = rounded(primary ? accent() : surface(), 8);
        shape.setStroke(dp(1), primary ? accent()
                : color(R.color.database_table_border, R.color.database_table_border_dark));
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(dark ? 0x28ffffff : 0x18000000),
                shape, rounded(android.graphics.Color.WHITE, 8)));
        button.setOnClickListener(ignored -> action.run());
        return button;
    }

    private ImageView iconButton(int drawable, int description, Runnable action) {
        ImageView button = new ImageView(context());
        button.setImageResource(drawable);
        button.setImageTintList(ColorStateList.valueOf(muted()));
        button.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        button.setPadding(dp(6), dp(6), dp(6), dp(6));
        button.setContentDescription(activity.getString(description));
        button.setFocusable(true);
        IconButtonStyle.apply(button, dark);
        if (action != null) button.setOnClickListener(ignored -> action.run());
        return button;
    }

    private Drawable itemBackground(boolean interactive) {
        GradientDrawable shape = rounded(surface(), 6);
        shape.setStroke(dp(1), color(R.color.database_table_border, R.color.database_table_border_dark));
        return interactive ? new RippleDrawable(ColorStateList.valueOf(dark ? 0x22ffffff : 0x16000000),
                shape, rounded(android.graphics.Color.WHITE, 6)) : shape;
    }

    private GradientDrawable rounded(int fill, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private GitCredentialStore credentialStore() {
        return new GitCredentialStore(new File(activity.getFilesDir(), "git-credentials"), new GitCredentialVault());
    }

    private Object withSavedCredentials(String url, SavedNetwork work) throws Exception {
        GitCredentialStore.Credentials credentials = credentialStore().load(url);
        if (credentials == null) return work.run("", new char[0]);
        try { return work.run(credentials.username, credentials.password); }
        finally { credentials.close(); }
    }

    /**
     * 密码只保存在工作线程持有的 char 数组中；表单状态从不持有一个已保存的令牌。
     * Passwords remain in worker-owned char arrays; form state never holds a saved token.
     */
    private final class CredentialFields {
        final EditText username, password;
        final CheckBox remember;
        final ImageView eye;
        boolean passwordVisible;

        CredentialFields(LinearLayout form) {
            username = input(form, R.string.git_username, "", false);
            password = input(form, R.string.git_password, "", true);
            eye = addPasswordEye(form, password, this::togglePassword);
            setPasswordVisible(false);
            remember = new CheckBox(context());
            remember.setText(R.string.git_credentials_remember);
            remember.setTextSize(12);
            remember.setTextColor(text());
            remember.setChecked(true);
            CompactChoiceStyle.apply(remember, dark);
            remember.setMinHeight(dp(32));
            remember.setMinimumHeight(dp(32));
            LinearLayout.LayoutParams rememberSize = params(-1, -2);
            rememberSize.topMargin = dp(4);
            form.addView(remember, rememberSize);
        }

        void togglePassword() {
            if (password.isEnabled()) setPasswordVisible(!passwordVisible);
        }

        void setPasswordVisible(boolean visible) {
            int start = password.getSelectionStart(), end = password.getSelectionEnd();
            passwordVisible = visible;
            password.setTransformationMethod(visible ? HideReturnsTransformationMethod.getInstance()
                    : PasswordTransformationMethod.getInstance());
            password.setSelection(Math.max(0, Math.min(start, password.length())),
                    Math.max(0, Math.min(end, password.length())));
            eye.setImageResource(visible ? R.drawable.git_ic_visibility_off : R.drawable.git_ic_visibility);
            eye.setContentDescription(activity.getString(visible ? R.string.git_token_hide : R.string.git_token_show));
        }

        Task networkTask(final String url, final CredentialNetwork work, final boolean replacement) {
            final String user = username.getText().toString().trim();
            final char[] provided = secret(password);
            final boolean persist = remember.isChecked();
            return new Task() {
                boolean storageFailed;
                @Override boolean replacesProject() { return replacement; }
                @Override Object run(GitRepository repository, Monitor monitor) throws Exception {
                    char[] effective = provided.clone();
                    GitCredentialStore.Credentials saved = null;
                    try {
                        if (effective.length == 0) {
                            saved = credentialStore().load(url);
                            if (saved != null && user.equals(saved.username)) effective = saved.password.clone();
                            else if (saved != null && !user.isEmpty())
                                throw new GitRepository.UserException(activity.getString(R.string.git_credentials_username_changed));
                        }
                        Object result = work.run(repository, monitor, user, effective);
                        // 持久化错误绝不能把已完成的项目替换变成克隆失败。
                        // A persistence error must never turn a completed project replacement into a failed clone.
                        if (persist && provided.length > 0) try { credentialStore().save(url, user, effective); }
                        catch (Exception failure) { storageFailed = true; }
                        return result;
                    } finally {
                        Arrays.fill(effective, '\0');
                        if (saved != null) saved.close();
                    }
                }
                @Override void clear() { Arrays.fill(provided, '\0'); }
                @Override void settled(boolean success) {
                    if (storageFailed) toast(R.string.git_credentials_storage_failed);
                }
            };
        }

        void clearInputs() { username.setText(""); password.setText(""); setPasswordVisible(false); }
    }

    private TextView label(String value, int size) {
        TextView view = new TextView(context());
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(text());
        return view;
    }

    private boolean available() {
        if (!aliveActivity()) return false;
        if (Build.VERSION.SDK_INT < 26) { toast(R.string.git_api_required); return false; }
        return true;
    }

    private boolean aliveActivity() { return !closed && !activity.isFinishing() && !activity.isDestroyed(); }
    private boolean alive(File root) { return aliveActivity() && sameRoot(root, host.projectRoot()); }
    private static boolean sameRoot(File left, File right) { return left == null ? right == null : left.equals(right); }
    private void toast(int resource) { AppToast.show(activity, resource, AppToast.LENGTH_LONG); }
    private void toastSuccess(int resource) {
        AppToast.show(activity, activity.getString(R.string.git_success, activity.getString(resource)), AppToast.LENGTH_SHORT);
    }
    private void dismissMenu() {
        if (menu != null) { menu.dismiss(); menu = null; }
        setBranchExpanded(false);
    }
    private Context context() { return AppDialogs.context(activity, dark); }
    private LinearLayout column() {
        LinearLayout view = new LinearLayout(context());
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }
    private LinearLayout.LayoutParams params(int width, int height) { return new LinearLayout.LayoutParams(width, height); }
    private int dp(int value) { return Math.round(value * activity.getResources().getDisplayMetrics().density); }
    private int color(int light, int night) { return activity.getResources().getColor(dark ? night : light); }
    private int text() { return color(R.color.database_table_text, R.color.database_table_text_dark); }
    private int muted() { return color(R.color.database_table_muted, R.color.database_table_muted_dark); }
    private int accent() { return color(R.color.database_table_cell_focus, R.color.database_table_cell_focus_dark); }
    private int surface() { return color(R.color.database_table_surface, R.color.database_table_surface_dark); }

    private static boolean validUrl(String value) {
        if (value == null) return false;
        try {
            URI uri = new URI(value);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                    && !uri.getHost().isEmpty() && uri.getRawUserInfo() == null
                    && uri.getRawQuery() == null && uri.getRawFragment() == null
                    && uri.getRawPath() != null && uri.getRawPath().length() > 1
                    && uri.getPort() != 0 && uri.getPort() <= 65535
                    && value.indexOf('\\') < 0 && value.indexOf('\n') < 0 && value.indexOf('\r') < 0;
        } catch (Exception ignored) { return false; }
    }

    private static boolean validUsername(String value) {
        return value != null && !value.trim().isEmpty() && value.indexOf('\r') < 0
                && value.indexOf('\n') < 0 && value.indexOf(':') < 0;
    }
    private static boolean validName(String value) {
        return ProjectNameRules.isValid(value);
    }
    private static char[] secret(EditText input) {
        char[] result = new char[input.length()];
        for (int index = 0; index < result.length; index++) result[index] = input.getText().charAt(index);
        return result;
    }
    private static String firstLine(String value) {
        if (value == null) return "";
        int line = value.indexOf('\n');
        return line < 0 ? value : value.substring(0, line);
    }

    /**
     * 从不渲染传输层异常消息，它们可能来自远端服务器。
     * Never render transport exception messages, which may originate from remote servers.
     */
    private static int failureMessage(Exception failure, boolean network, boolean cancelled) {
        if (failure instanceof DestinationExistsException) return R.string.git_clone_exists;
        if (failure instanceof CloneParentException) return R.string.git_clone_parent_failed;
        if (cancelled || failure instanceof InterruptedIOException) return R.string.git_cancelled;
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            String type = cause.getClass().getSimpleName().toLowerCase(Locale.ROOT);
            String message = cause.getMessage();
            String value = message == null ? "" : message.toLowerCase(Locale.ROOT);
            if (type.contains("checkoutconflict") || value.contains("worktree") && value.contains("clean")
                    || value.contains("本地修改") || value.contains("未完成操作")
                    || value.contains("工作区") && (value.contains("更改") || value.contains("修改") || value.contains("冲突")))
                return R.string.git_worktree_not_clean;
            if (value.contains("fast-forward") || value.contains("non-fast-forward") || value.contains("快进")
                    || value.contains("rejected_nonfastforward")) return R.string.git_not_fast_forward;
            if (value.contains("not authorized") || value.contains("authentication") || value.contains("401")
                    || value.contains("403") || value.contains("认证")) return R.string.git_auth_failed;
        }
        return network ? R.string.git_network_failed : R.string.git_local_failed;
    }

    private interface Work { Object run(GitRepository repository, Monitor monitor) throws Exception; }
    private interface SavedNetwork { Object run(String username, char[] password) throws Exception; }
    private interface CredentialNetwork {
        Object run(GitRepository repository, Monitor monitor, String username, char[] password) throws Exception;
    }
    private interface Accepted { void accept(Object value); }
    private abstract static class Task {
        abstract Object run(GitRepository repository, Monitor monitor) throws Exception;
        void clear() { }
        void settled(boolean success) { }
        void completed(Exception failure) { }
        boolean background() { return false; }
        boolean modalProgress() { return true; }
        boolean participationTask() { return false; }
        boolean durable() { return false; }
        void discard(Object result) { }
        boolean replacesProject() { return false; }
        boolean inlineLoading() { return false; }
    }
    private static Task loadingTask(Work work) {
        return new Task() {
            @Override boolean inlineLoading() { return true; }
            @Override Object run(GitRepository repository, Monitor monitor) throws Exception {
                return work.run(repository, monitor);
            }
        };
    }
    private static Task task(Work work) {
        return new Task() {
            @Override Object run(GitRepository repository, Monitor monitor) throws Exception {
                return work.run(repository, monitor);
            }
        };
    }
    /**
     * 置于 API 检查之后，使构造控制器时不会初始化 Git 引擎。
     * Kept behind the API gate so constructing the controller never initializes the Git engine.
     */
    private static final class EngineAccess {
        static Object run(File environment, Task task, Monitor monitor) throws Exception {
            GitEnvironment.install(environment);
            return task.run(new GitRepository(), monitor);
        }
    }
    private static boolean actionable(Row item) {
        return item.value != null && (!(item.value instanceof GitRepository.Branch)
                || !((GitRepository.Branch) item.value).remote);
    }
    private static final class Row {
        final String title;
        final Object value;
        Row(String title, Object value) { this.title = title; this.value = value; }
        @Override public String toString() { return title; }
    }
    private static final class PanelData {
        final GitRepository.Snapshot snapshot;
        final List<GitRepository.Commit> commits;
        final List<GitRepository.Branch> branches;
        final Exception warning;
        final boolean remoteRequested;
        final boolean hasMore;
        PanelData(GitRepository.Snapshot snapshot, List<GitRepository.Commit> commits,
                List<GitRepository.Branch> branches) {
            this(snapshot, commits, branches, null, false);
        }
        PanelData(GitRepository.Snapshot snapshot, List<GitRepository.Commit> commits,
                List<GitRepository.Branch> branches, Exception warning, boolean remoteRequested) {
            this(snapshot, commits, branches, warning, remoteRequested, false);
        }
        PanelData(GitRepository.Snapshot snapshot, List<GitRepository.Commit> commits,
                List<GitRepository.Branch> branches, Exception warning, boolean remoteRequested, boolean hasMore) {
            this.snapshot = snapshot; this.commits = commits; this.branches = branches;
            this.warning = warning; this.remoteRequested = remoteRequested; this.hasMore = hasMore;
        }
    }
    private static final class HistoryPage {
        final List<GitRepository.Commit> commits;
        final boolean hasMore;
        final int limit;
        HistoryPage(List<GitRepository.Commit> commits, boolean hasMore, int limit) {
            this.commits = commits; this.hasMore = hasMore; this.limit = limit;
        }
    }
    private static final class ConfigBaseline {
        final String origin, username;
        final char[] password;
        ConfigBaseline(String origin, String username, char[] password) {
            this.origin = origin; this.username = username; this.password = password.clone();
        }
        boolean matches(String origin, String username, char[] password) {
            return this.origin.equals(origin) && this.username.equals(username) && Arrays.equals(this.password, password);
        }
        void clear() { Arrays.fill(password, '\0'); }
    }
    private static final class CommitSelection {
        final List<String> paths = new ArrayList<>();
        final boolean[] checked;
        CommitSelection(GitRepository.Snapshot snapshot) {
            LinkedHashSet<String> unique = new LinkedHashSet<>();
            for (GitRepository.Change change : snapshot.changes)
                if (change.path != null && !change.path.isEmpty()) unique.add(change.path);
            paths.addAll(unique);
            checked = new boolean[paths.size()];
            Arrays.fill(checked, true);
        }
        void setChecked(int position, boolean selected) { checked[position] = selected; }
        List<String> selectedPaths() {
            List<String> selected = new ArrayList<>();
            for (int index = 0; index < paths.size(); index++) if (checked[index]) selected.add(paths.get(index));
            return selected;
        }
    }
    private static final class ConfigurationData {
        final String origin, username;
        final boolean repository, corrupt;
        final char[] password;
        ConfigurationData(String origin, String username, boolean repository, boolean corrupt) {
            this(origin, username, repository, corrupt, new char[0]);
        }
        ConfigurationData(String origin, String username, boolean repository, boolean corrupt, char[] password) {
            this.origin = origin == null ? "" : origin;
            this.username = username == null ? "" : username;
            this.repository = repository; this.corrupt = corrupt;
            this.password = password.clone();
        }
        void clear() { Arrays.fill(password, '\0'); }
    }
    private static final class ConfigurationRequiredException extends Exception { }
    private static final class RemotePreparation {
        final String origin;
        final boolean hasUnpushedCommits;
        RemotePreparation(String origin, boolean hasUnpushedCommits) {
            this.origin = origin;
            this.hasUnpushedCommits = hasUnpushedCommits;
        }
    }
    private static final class DestinationExistsException extends Exception { }
    private static final class CloneParentException extends Exception { }
    private static final class PendingRefresh {
        final WeakReference<GitWorkspace> owner;
        final WeakReference<View> panel;
        final long generation;
        final File root;
        boolean synchronizeRemote;
        PendingRefresh(GitWorkspace owner, View panel, long generation, File root, boolean synchronizeRemote) {
            this.owner = new WeakReference<>(owner);
            this.panel = new WeakReference<>(panel);
            this.generation = generation;
            this.root = root;
            this.synchronizeRemote = synchronizeRemote;
        }
    }
    private static final class Operation {
        final File root;
        final long generation;
        final int title;
        final boolean changingWorktree;
        final boolean replacingProject;
        final boolean network;
        final Task task;
        final Accepted accepted;
        final Monitor monitor;
        final View panelOwner;
        final boolean inlineLoading;
        AlertDialog progressDialog;
        boolean hostLease;
        Operation(GitWorkspace owner, File root, long generation, int title, boolean changingWorktree,
                boolean network, Task task, Accepted accepted) {
            this.root = root; this.generation = generation; this.title = title;
            this.panelOwner = owner.panel; this.inlineLoading = task.inlineLoading();
            this.changingWorktree = changingWorktree; this.network = network;
            this.replacingProject = changingWorktree && task.replacesProject();
            this.task = task; this.accepted = accepted; this.monitor = new Monitor(owner, this);
        }
    }
    private static final class Monitor implements ProgressMonitor {
        final GitWorkspace owner;
        final Operation operation;
        volatile boolean cancelled;
        int completed;
        int total;
        long lastUpdate;
        Monitor(GitWorkspace owner, Operation operation) { this.owner = owner; this.operation = operation; }
        @Override public void start(int totalTasks) { }
        @Override public void beginTask(String title, int totalWork) { completed = 0; total = totalWork; update(0); }
        @Override public void update(int count) {
            completed += count;
            long now = android.os.SystemClock.uptimeMillis();
            if (now - lastUpdate < 150) return;
            lastUpdate = now;
            final int done = completed;
            final int maximum = total;
            MAIN.post(() -> {
                if (!cancelled && owner.operation == operation && operation.progressDialog != null
                        && owner.progress == operation.progressDialog && owner.aliveActivity() && maximum > 0)
                    operation.progressDialog.setMessage(owner.activity.getString(R.string.git_progress,
                            owner.activity.getString(operation.title), done, maximum));
            });
        }
        @Override public void endTask() { }
        @Override public boolean isCancelled() { return cancelled; }
    }
}
