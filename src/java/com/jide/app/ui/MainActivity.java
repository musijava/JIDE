package com.jide.app.ui;

import com.jide.app.editor.DiagnosticColors;
import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Environment;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.Menu;
import android.view.MenuItem;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.ImageView;
import android.widget.ListView;
import java.io.File;
import com.jide.app.R;
import com.jide.app.JideApplication;
import com.jide.app.database.DatabaseDocumentKey;
import com.jide.app.database.DatabaseProjectState;
import com.jide.app.lang.completion.ProjectClasspath;
import com.jide.app.lang.ecj.EcjOptions;
import com.jide.app.lang.ecj.EcjCompletionCore;
import com.jide.app.lang.ecj.EcjDiagnosticsCore;
import com.jide.app.lang.ecj.EcjResolveCore;
import com.jide.app.lang.quickfix.JavaQuickFix;
import com.jide.app.util.JavaLevel;
import com.jide.app.project.LibFingerprint;
import com.jide.app.project.SourceFingerprint;
import com.jide.app.project.OpenedFileRefresh;
import com.jide.app.project.EditorResumeState;
import com.jide.app.editor.CodeEditorView;
import com.jide.app.editor.EditorTheme;
import com.jide.app.editor.SelectionDiagnosticRange;
import com.jide.app.editor.SearchHistory;
import com.jide.app.lang.ecj.EcjDiagnosticsProvider;
import com.jide.app.project.EditorSession;
import com.jide.app.project.MainPicker;
import com.jide.app.project.MainPick;
import com.jide.app.project.JarBuildPreparation;
import com.jide.app.project.ProjectClasspathSettings;
import com.jide.app.project.ProjectConfig;
import com.jide.app.project.ProjectFiles;
import com.jide.app.project.FileTreeOrder;
import com.jide.app.project.JavaRenameFiles;
import com.jide.app.lang.ecj.JavaTypeRename;
import com.jide.app.project.ProjectSourceModel;
import com.jide.app.project.ProjectRunner;
import com.jide.app.project.RunLogDump;
import com.jide.app.project.TabModel;
import com.jide.app.project.TabDisplayNames;
import com.jide.app.project.TabDisplayNamesState;
import com.jide.app.toolchain.ProgramVmOptions;
import com.jide.app.toolchain.JavaToolchain;
import com.jide.app.toolchain.ToolchainJars;

public class MainActivity extends Activity implements JideApplication.BackgroundListener {

    private CodeEditorView mEditor;
    private int mAutoSaveFailures;
    private boolean mAppForeground;
    private final android.os.Handler mAutoSaveHandler = new android.os.Handler(Looper.getMainLooper());
    private final Runnable mAutoSaveRequest = this::runPeriodicAutoSave;
    private android.widget.Toolbar mToolbar;
    private ThemePopupMenu mRunMenu;
    private android.animation.ValueAnimator mRunPulse;
    private boolean mRunControlResumed;
    private final Runnable mRunSessionChanged = () -> {
        if (mRunMenu != null) { mRunMenu.dismiss(); mRunMenu = null; }
        refreshRunControl();
    };
    private LinearLayout mFindWrap;
    private EditText mFindInput;
    private EditText mReplInput;
    private TextView mFindCount;
    private android.widget.CheckBox mFindCase;
    private android.widget.CheckBox mFindRegex;
    private android.widget.CheckBox mFindWord;
    private View mReplaceRow;
    private int mFindFieldViewportHeight;
    private boolean mReplaceExpanded;
    private boolean mRefreshingFind;
    private CodeEditorView mSearchEditor;
    private final SearchHistory mFindHistory = new SearchHistory(false);
    private final SearchHistory mReplaceHistory = new SearchHistory(false);
    private String mDeletedFindHistoryText, mDeletedReplaceHistoryText;
    private android.widget.PopupWindow mSearchHistoryPopup;
    private View mSearchHistoryAnchor;
    private View mSkipHistoryClick;
    private static final String KEY_FIND_HISTORY = "search_find_history";
    private static final String KEY_REPLACE_HISTORY = "search_replace_history";
    private int mLangIdx = 0;

    private volatile boolean mDiagnosticsOn = true;
    /**
     * 偏好文件名(设置界面也用它, 故对外可见)
     * Preferences file name; the Settings screen uses it too, so it stays visible.
     */
    static final String PREFS_NAME = "jide";
    private static final String PREFS = PREFS_NAME;
    /**
     * 设置界面在前台时也应用与生命周期相关的偏好。
     * Apply lifecycle-sensitive preferences even while Settings is in front.
     */
    private final android.content.SharedPreferences.OnSharedPreferenceChangeListener mDiagnosticsPreferenceListener =
            new android.content.SharedPreferences.OnSharedPreferenceChangeListener() {
                @Override public void onSharedPreferenceChanged(android.content.SharedPreferences preferences, String key) {
                    if ("set_diagnostics".equals(key) && !mGitHostDestroyed
                            && !isFinishing() && !isDestroyed())
                        setDiagnosticsEnabled(preferences.getBoolean(key, true));
                    if ("set_method_usage_analysis".equals(key) && !mGitHostDestroyed
                            && !isFinishing() && !isDestroyed())
                        setMethodUsageAnalysisEnabled(preferences.getBoolean(key, true));
                    if ("set_unused_member_highlight".equals(key) && !mGitHostDestroyed
                            && !isFinishing() && !isDestroyed())
                        setUnusedMemberHighlightEnabled(preferences.getBoolean(key, true));
                    if ("set_auto_save_interval_seconds".equals(key)) updateAutoSaveSchedule();
                }
            };
    /**
     * 当前项目根(持久化, 重启恢复)
     * Current project root; persisted and restored on restart.
     */
    private static final String KEY_PROJECT = "project_root";
    private static final int REQ_SETTINGS = 102;
    private static final int REQ_PICK_PROJECT = 103;
    private static final String[] LANGS = {"Java", "C/C++", "Python", "JavaScript", "JSON", "纯文本"};

    // 项目层: 文件树 + 多标签
    // Project layer: file tree plus tabs.

    /**
     * 侧栏滑入/滑出与遮罩淡入淡出时长(同一节奏, 不生硬)
     * Sidebar slide and scrim fade duration; one rhythm, no abrupt change.
     */
    private static final int SIDEBAR_ANIM_MS = 180;
    /**
     * 打开的标签。每标签一个编辑器实例 —— 光标/撤销栈/高亮缓存/折叠状态天然隔离,
     * 与 IDEA "一个 Editor 组件"同构, 避免"切标签漏恢复某个字段"这类整类缺陷。
     * 标签语义(复用/关闭后激活谁/标题/语言)全在纯类 {@link TabModel}。
     * Opened tabs. Each tab has its own editor instance: cursor, undo stack, highlight cache and
     * fold state stay isolated, mirroring IDEA's single Editor component and ruling out whole
     * classes of defects such as a missed field on a tab switch. Tab semantics (reuse, which tab
     * to activate after a close, title, language) live in the pure class {@link TabModel}.
     */
    private final java.util.List<TabModel.Tab<CodeEditorView>> mTabs =
            new java.util.ArrayList<TabModel.Tab<CodeEditorView>>();
    private int mActiveTab = -1;
    public static final String EXTRA_OPEN_DATABASE = "com.jide.app.OPEN_DATABASE";
    private DatabaseWorkspace mDatabaseWorkspace;
    private final java.util.IdentityHashMap<TabModel.Tab<CodeEditorView>, DatabaseWorkspace.Document>
            mDatabaseDocuments = new java.util.IdentityHashMap<TabModel.Tab<CodeEditorView>, DatabaseWorkspace.Document>();
    private android.widget.FrameLayout mDatabaseHost, mGitHost;
    private View mDatabaseEntryLayer, mDatabaseEntryArea;
    private DatabaseFloatingButton mDatabaseFloatingButton, mFileTreeFloatingButton, mGitFloatingButton;
    private android.animation.ValueAnimator mTabEntryAnimator;
    private android.animation.ValueAnimator mToolbarEntryAnimator;
    private int mToolbarEntryTargetInset = -1, mToolbarEntryBaseLeft = -1, mToolbarEntryBaseRight = -1;
    private int mTabEntryTargetLeft = -1, mTabEntryTargetRight = -1;
    private boolean mUpdatingEntryBounds;
    private float mTabEntryProgress;
    private boolean mTabEntryCentering;
    private int mTabEntryWidth = -1, mTabEntryHeight = -1, mTabEntryDensity = -1;
    private int mFloatingEntryBottom, mFloatingEntryConfigWidth, mFloatingEntryConfigHeight;
    private int mFloatingEntryConfigDensity, mFloatingEntryConfigOrientation;
    private boolean mDatabaseShown;
    private int mDatabaseWidth;
    private int mDatabaseWidthRatio;
    private boolean mGitShown;
    private int mGitWidth, mGitWidthRatio;
    private FileTreePanel mTreePanel;
    private View mSidebar;
    /**
     * 侧栏默认收起(编辑器全宽); 展开时是浮层, 不挤编辑区
     * The sidebar starts collapsed (full-width editor); it overlays the editor when open.
     */
    private boolean mSidebarShown = false;
    private boolean mSidebarFromRight, mDatabaseFromRight, mGitFromRight;
    /**
     * 侧栏宽度按比例(千分比)持久化: 换屏/旋转后按同一比例换算, 不是写死的像素
     * Sidebar width persists as a permille ratio: a new screen or a rotation recomputes the same
     * share instead of hard-coded pixels.
     */
    private static final String KEY_SIDEBAR_RATIO = "sidebar_ratio";
    private View mScrim;
    private View mRootView;
    private ViewGroup mSidebarHost;
    private SidebarResizeHandle mSidebarResizeHandle, mDatabaseResizeHandle, mGitResizeHandle;
    private LinearLayout mTabRow;
    private android.widget.ImageButton mAllTabsButton;
    private android.view.ViewTreeObserver.OnGlobalLayoutListener mTabMenuAlignmentListener;
    private TabListPopup<TabModel.Tab<CodeEditorView>> mAllTabsPopup;
    private Runnable mAllTabsReturnEnd;
    private android.animation.ValueAnimator mTabCenterAnimator;
    private android.view.ViewTreeObserver mTabCenterObserver;
    private android.view.ViewTreeObserver.OnPreDrawListener mTabCenterLayoutListener;
    private long mTabCenterGeneration;
    private boolean mRestoringDatabaseTabs;
    private long mTabSessionRestoreGeneration;
    private TabStripScrollView mTabScroll;
    /**
     * 置顶标签(最多 1 个): 放到标签栏最左的固定位, 不参与横向滚动, 也不可移动
     * Pinned tab (at most one): it takes the fixed leftmost slot of the tab bar and never scrolls
     * with the strip, and it cannot be moved.
     */
    private String mPinnedTab;
    private LinearLayout mTabPinned;
    private android.widget.HorizontalScrollView mTabPinnedScroll;
    private View mTabBar;
    private View mTabBarGap;
    /**
     * 项目配置(jide.json): 源码/依赖目录; 打开项目时读取, 缺失就弹窗配置
     * Project configuration (jide.json): the source and library directories. It is read when a
     * project opens, and a missing file brings up the setup dialog.
     */
    private ProjectConfig mProjectConfig;
    private File mCfgDir;
    private String mCfgSrc, mCfgLib;
    /**
     * 配置弹窗里选中的 JDK 级别(单选按钮 -> 这个字段; 保存时写进 jide.json)
     * JDK level picked in the configuration dialog (the radio group drives this field, which is
     * written to jide.json on save).
     */
    private int mCfgJdk = JavaLevel.DEFAULT;
    private android.app.AlertDialog mCfgDialog;
    private android.app.AlertDialog mCfgDirectoryDialog;
    private android.app.AlertDialog mGoToLineDialog;
    private android.app.AlertDialog mProjectMainDialog;
    private android.widget.FrameLayout mEditorHost;
    private File mProjectRoot;
    private java.util.Map<TabModel.Tab<CodeEditorView>, String> mTabPrefixes =
            java.util.Collections.emptyMap();
    private final TabDisplayNamesState<CodeEditorView> mFileTabPrefixState =
            new TabDisplayNamesState<CodeEditorView>(new TabDisplayNamesState.Calculator<CodeEditorView>() {
                @Override public java.util.Map<TabModel.Tab<CodeEditorView>, String> prefixes(
                        java.util.List<TabModel.Tab<CodeEditorView>> tabs, String sourceRoot, String projectRoot) {
                    return TabDisplayNames.prefixes(tabs, sourceRoot, projectRoot);
                }
            });
    private final TabDisplayNamesState<CodeEditorView> mDatabaseTabPrefixState =
            new TabDisplayNamesState<CodeEditorView>(new TabDisplayNamesState.Calculator<CodeEditorView>() {
                @Override public java.util.Map<TabModel.Tab<CodeEditorView>, String> prefixes(
                        java.util.List<TabModel.Tab<CodeEditorView>> tabs, String sourceRoot, String projectRoot) {
                    return com.jide.app.database.DatabaseTabDisplayNames.prefixes(tabs);
                }
            });
    /**
     * 设置来源: 当前编辑器的视图; 没有打开文件时用最近一次的编辑器(不显示, 只作设置载体) ——
     * 这样"无文件"状态下菜单里的设置项仍有明确取值, 新打开的文件也继承用户上次的选择。
     * Settings source: the view of the current editor; with no file open it is the most recent
     * editor (hidden, acting only as a settings carrier), so menu settings keep a definite value
     * with no file open, and a newly opened file inherits the user's last choice.
     */
    private CodeEditorView mSettingsSource;
    /**
     * 当前界面是否深色，新增和复用的标签同步取当前主题。
     * Whether the current UI is dark; new and reused tabs take the current theme.
     */
    private boolean mDarkTheme;
    private EditorWindowInsets mEditorWindowInsets;
    /**
     * 快捷插入键表在偏好里的键(设置里可改; 空 -> 用默认)
     * Preference key of the quick-insert key table (editable in Settings; empty means default).
     */
    private static final String KEY_QUICK_KEYS = "set_quick_keys";
    /**
     * 底部快捷插入栏(只在键盘弹起时显示)与它的当前显隐状态
     * Bottom quick-insert bar (shown only while the keyboard is up) and its current visibility.
     */
    private android.view.View mKeysBar;
    private boolean mQuickKeysExpanded;
    private android.animation.ValueAnimator mQuickKeysAnimator;
    private int mQuickKeysViewportHeight;
    private int mQuickKeysCollapsedHeight;
    private boolean mQuickKeysDragging;
    private int mQuickKeysDragStartHeight;
    private int mQuickKeysDragHeight;
    private boolean mQuickKeysDragWasExpanded;
    private boolean mKeyboardWasUp;
    private boolean mMainWindowFocused, mQuickKeysShown;
    private android.view.WindowInsets mKeyboardInsets;
    /**
     * 上次登记的 lib 目录指纹(回到界面时核对它决定要不要重载类路径)
     * Fingerprint of the lib directory recorded last time; a resume compares it to decide
     * whether to reload the classpath.
     */
    private String mLibFingerprint;
    /**
     * 上次确认的源码树状态；源码未变时，恢复仍沿用已完成的诊断。
     * Last acknowledged source-tree state; unchanged resumes retain completed diagnostics.
     */
    private String mSourceFingerprint;
    private long mSourceDiskGeneration;
    /**
     * 无打开文件时的编辑区占位(布局在 layout/editor_empty.xml)
     * Placeholder in the editor area when no file is open (layout in layout/editor_empty.xml).
     */
    private View mEmptyView;
    /**
     * 触摸判定阈值的平方(与编辑器同源: ViewConfiguration 的 touch slop)。
     * 注意: 不能用字段初始化 —— 那会在 Activity 构造期执行, 此时 context 还没 attach,
     * `ViewConfiguration.get(this)` 直接崩(而且崩溃处理器是 onCreate 里才装的, 连日志都留不下)。
     * 所以这里只声明, 在 onCreate 里赋值。
     * Squared touch threshold, from the same source as the editor: the ViewConfiguration touch
     * slop. It cannot be a field initializer, because that runs in the Activity constructor while
     * the context is not attached, where `ViewConfiguration.get(this)` crashes outright; the crash
     * handler is installed only in onCreate, so not even a log survives. The field is declared here
     * and assigned in onCreate.
     */
    private float mTouchSlopSq;
    /**
     * 每个编辑器保留真实文件身份；所有诊断共享同一组工作副本。
     * Every editor keeps its real file identity; all diagnostics share one set of working copies.
     */
    private final ProjectSourceModel mProjectSources = new ProjectSourceModel();
    private final java.util.IdentityHashMap<CodeEditorView, EcjDiagnosticsProvider> mJavaDiags =
            new java.util.IdentityHashMap<CodeEditorView, EcjDiagnosticsProvider>();
    private DiagnosticBadge mDiagnosticsBadge;
    private boolean mWarningsOn = true;
    private boolean mShowDiagnosticStatus = true;
    private final DiagnosticPresentationState mDiagnosticPresentation = new DiagnosticPresentationState();
    private final java.util.Set<String> mCollapsedErrorFiles = new java.util.HashSet<String>();
    private java.util.List<JavaToolchain.Problem> mBuildProblems;
    private String mBuildErrorsTitle;
    private boolean mRestoringSession;
    /**
     * 整个项目的 ECJ 错误检查；输入防抖，旧检查取消并按代际丢弃结果。
     * ECJ error check for the whole project: typing is debounced, an older check is cancelled
     * and its results are discarded by generation.
     */
    private final java.util.concurrent.ThreadPoolExecutor mErrorExecutor =
            new java.util.concurrent.ThreadPoolExecutor(1, 1, 0L,
                    java.util.concurrent.TimeUnit.MILLISECONDS,
                    new java.util.concurrent.LinkedBlockingQueue<Runnable>());
    private java.util.concurrent.Future<?> mErrorFuture;
    private volatile long mErrorGeneration;
    private long mProjectErrorsRevision = -1;
    private String mProjectErrorFailure;
    private boolean mProjectErrorChecking;
    private final java.util.List<JavaToolchain.Problem> mProjectErrors =
            new java.util.ArrayList<JavaToolchain.Problem>();
    private final java.util.Set<String> mStaleErrorPaths = new java.util.HashSet<String>();
    private final java.util.IdentityHashMap<CodeEditorView, Long> mLiveErrorsReady =
            new java.util.IdentityHashMap<CodeEditorView, Long>();
    private final java.util.List<JavaToolchain.Problem> mVisibleErrors =
            new java.util.ArrayList<JavaToolchain.Problem>();
    /**
     * 列表行依次为文件标题和该文件的诊断，标题本身不能点击。
     * Each row holds a file title and then that file's diagnostics; the title itself is not
     * clickable.
     */
    private final java.util.List<Object> mErrorRows = new java.util.ArrayList<Object>();
    private static final java.util.regex.Pattern ERROR_MESSAGE_SYMBOL = java.util.regex.Pattern.compile(
            "(?i)\\b(?:method|field|type|variable|constructor|import)\\s+"
                    + "([\\p{L}_$][\\p{L}\\p{N}_$]*(?:\\.[\\p{L}_$][\\p{L}\\p{N}_$]*)*"
                    + "(?:\\([^)]*\\))?)|"
                    + "\\b([\\p{L}_$][\\p{L}\\p{N}_$]*(?:\\([^)]*\\))?)"
                    + "(?=\\s+(?:cannot be resolved|is undefined))");
    private final android.os.Handler mErrorHandler = new android.os.Handler(Looper.getMainLooper());
    private final Runnable mErrorScanRequest = new Runnable() {
        @Override public void run() { startProjectErrorScan(); }
    };
    private volatile long mProjectOperationGeneration;
    private final java.util.Set<android.app.ProgressDialog> mOperationProgress =
            new java.util.HashSet<android.app.ProgressDialog>();
    private ProjectErrorsDialog mErrorsDialog;
    private FileDiagnosticsAdapter mErrorsAdapter;
    private final java.util.concurrent.ThreadPoolExecutor mQuickFixExecutor =
            new java.util.concurrent.ThreadPoolExecutor(1, 1, 0L,
                    java.util.concurrent.TimeUnit.MILLISECONDS,
                    new java.util.concurrent.LinkedBlockingQueue<Runnable>());
    private java.util.concurrent.Future<?> mQuickFixFuture;
    private volatile long mQuickFixGeneration;
    private android.app.AlertDialog mQuickFixDialog;
    private boolean mPackInProgress;
    private boolean mRunCheckInProgress;
    private final java.util.concurrent.ExecutorService mRenameExecutor =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    private volatile long mRenameGeneration;
    private boolean mRenameInProgress;
    private boolean mRenameCommitting;
    private GitWorkspace mGitWorkspace;
    private CrashReportDialog mCrashReportDialog;
    private boolean mGitWorktreeChanging;
    private boolean mGitReplacingProject;
    private boolean mGitProjectWasReplaced;
    private boolean mGitHostDestroyed;
    private boolean mGitStartupWaiting;
    private Runnable mGitStartupRestore;
    private android.app.AlertDialog mGitStartupDialog;
    private File mGitWorktreeProject;
    private final java.util.IdentityHashMap<CodeEditorView, Boolean> mGitReadOnly =
            new java.util.IdentityHashMap<CodeEditorView, Boolean>();
    private final java.util.List<TabModel.Tab<CodeEditorView>> mGitCleanTabs =
            new java.util.ArrayList<TabModel.Tab<CodeEditorView>>();
    /**
     * 磁盘版本与编辑器缓冲区相互独立，保留冲突后尤其如此。
     * Disk versions are independent of the editor buffers, especially after keeping a conflict.
     */
    private final java.util.IdentityHashMap<TabModel.Tab<CodeEditorView>, OpenedFileRefresh.State>
            mOpenedFileStates = new java.util.IdentityHashMap<TabModel.Tab<CodeEditorView>, OpenedFileRefresh.State>();
    private final java.util.concurrent.ThreadPoolExecutor mFileRefreshExecutor =
            new java.util.concurrent.ThreadPoolExecutor(1, 1, 0L,
                    java.util.concurrent.TimeUnit.MILLISECONDS,
                    new java.util.concurrent.LinkedBlockingQueue<Runnable>());
    private java.util.concurrent.Future<?> mFileRefreshFuture;
    private final java.util.List<java.util.concurrent.Future<?>> mFileRefreshReads =
            new java.util.ArrayList<java.util.concurrent.Future<?>>();
    private volatile long mFileRefreshGeneration;
    private boolean mFileRefreshResumed;
    private String mEditorResumeToken;
    private boolean mFileRefreshAutoSavePaused;
    private boolean mFileRefreshRecheck;
    private int mFileRefreshReadCount;
    private android.app.AlertDialog mFileRefreshDialog;
    private FileRefreshRead mFileRefreshDialogRead;
    private final java.util.List<FileRefreshResult> mFileRefreshConflicts =
            new java.util.ArrayList<FileRefreshResult>();

    private static final class FileRefreshRead {
        final TabModel.Tab<CodeEditorView> tab;
        final CodeEditorView editor;
        final OpenedFileRefresh.Request request;
        final long generation;
        FileRefreshRead(TabModel.Tab<CodeEditorView> tab, OpenedFileRefresh.State state, long generation) {
            this.tab = tab;
            editor = tab.payload;
            request = state.request();
            this.generation = generation;
        }
    }

    private static final class FileRefreshResult {
        final FileRefreshRead read;
        final OpenedFileRefresh.Snapshot disk;
        final String failure;
        final boolean missing;
        FileRefreshResult(FileRefreshRead read, OpenedFileRefresh.Snapshot disk, String failure,
                          boolean missing) {
            this.read = read;
            this.disk = disk;
            this.failure = failure;
            this.missing = missing;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        selectStartupWindowTheme();
        super.onCreate(savedInstanceState);
        applyStartupWindowTheme();
        ((JideApplication)getApplication()).addBackgroundListener(this);
        com.jide.app.lang.ecj.JavaAnalysisWarmup.start();
        requestStoragePermission();
        float slop = android.view.ViewConfiguration.get(this).getScaledTouchSlop();
        // 平方后与 dx*dx+dy*dy 比较
        // Squared, then compared with dx*dx+dy*dy.
        mTouchSlopSq = slop * slop;

        // 界面全部来自 XML(activity_editor.xml + styles/dimens/colors/strings),
        // 这里只做接线: 找视图 + 挂监听。编辑器本体仍是自绘 View(每标签一个实例, 动态加入宿主)。
        // The whole UI comes from XML (activity_editor.xml plus styles/dimens/colors/strings); this
        // method only wires it up: find views, attach listeners.
        // The editor body stays a self-drawn View: one instance per tab, added to the host.
        setContentView(R.layout.activity_editor);

        mKeysBar = findViewById(R.id.editor_keys_bar);
        rebuildQuickKeys();
        mKeysBar.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int left, int top, int right, int bottom,
                    int oldLeft, int oldTop, int oldRight, int oldBottom) {
                // 分屏和旋转后按实际栏宽重新分行；高度变化不重建。
                // A split or rotation reflows by real bar width; height changes do not rebuild.
                if (right - left != oldRight - oldLeft) rebuildQuickKeys();
            }
        });
        watchKeyboard();
        mToolbar = (android.widget.Toolbar) findViewById(R.id.toolbar);
        syncToolbarHeight();
        mFindWrap = (LinearLayout) findViewById(R.id.find_wrap);
        mFindInput = (EditText) findViewById(R.id.find_input);
        mReplInput = (EditText) findViewById(R.id.repl_input);
        mTabRow = (LinearLayout) findViewById(R.id.tab_row);
        mAllTabsButton = (android.widget.ImageButton) findViewById(R.id.tab_all_button);
        mAllTabsButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) { showAllTabs(view); }
        });
        mTabScroll = (TabStripScrollView) findViewById(R.id.tab_scroll);
        mTabScroll.setListener(new TabStripScrollView.Listener() {
            @Override public void onTouchStarted() { cancelTabCenterAnimation(); }
            @Override public void onReturnToSelection() {
                TabModel.Tab<CodeEditorView> selected = activeTabOrNull();
                if (selected != null && !isFinishing() && !isDestroyed()) centerTab(selected);
            }
        });
        mTabPinned = (LinearLayout) findViewById(R.id.tab_pinned);
        mTabPinnedScroll = (android.widget.HorizontalScrollView) findViewById(R.id.tab_pinned_scroll);
        mTabBar = findViewById(R.id.tab_bar);
        mTabBar.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int left, int top, int right, int bottom,
                    int oldLeft, int oldTop, int oldRight, int oldBottom) {
                if (right - left != oldRight - oldLeft) updatePinnedTabWidths();
            }
        });
        mTabBarGap = findViewById(R.id.tab_bar_gap);
        mEditorHost = (android.widget.FrameLayout) findViewById(R.id.editor_host);
        mDiagnosticsBadge = (DiagnosticBadge) findViewById(R.id.diagnostics_badge);
        mDiagnosticsBadge.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                showProjectErrors();
            }
        });
        mScrim = findViewById(R.id.scrim);
        mRootView = findViewById(R.id.root);
        mSidebarHost = (ViewGroup) findViewById(R.id.sidebar_host);
        mEmptyView = findViewById(R.id.editor_empty);
        initDatabaseWorkspace();

        // 文件树与数据库从主体内的悬浮按钮打开，Toolbar 保留项目标题和操作。
        // The file tree and the database open from floating buttons in the body; the Toolbar keeps
        // the project title and actions.
        mToolbar.setNavigationIcon(null);
        mToolbar.inflateMenu(R.menu.toolbar_menu);
        mToolbar.setOnMenuItemClickListener(new android.widget.Toolbar.OnMenuItemClickListener() {
            @Override public boolean onMenuItemClick(android.view.MenuItem item) {
                if (item.getItemId() == R.id.action_overflow) {
                    showOverflowMenu();
                    return true;
                }
                return onToolbarAction(item.getItemId());
            }
        });
        // 不用框架溢出(自绘弹窗才能完全跟着主题)
        // No framework overflow: only a custom popup follows the theme fully.
        mToolbar.setOverflowIcon(null);
        mTabMenuAlignmentListener = new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
            @Override public void onGlobalLayout() {
                alignTabStartToInset();
                alignAllTabsButtonToMenu();
                updatePinnedTabWidths();
                updateAllTabsButtonVisibility();
                syncSidebarOverlayBounds();
                syncDatabaseBounds();
                syncGitBounds();
                syncDatabaseEntryBounds();
            }
        };
        mToolbar.getViewTreeObserver().addOnGlobalLayoutListener(mTabMenuAlignmentListener);

        initFindPanel();

        // 文件树浮层: 结构与样式来自 panel_file_tree.xml / item_file_row.xml
        // File tree overlay: its structure and styles come from panel_file_tree.xml /
        // item_file_row.xml.
        mTreePanel = new FileTreePanel(this, new FileTreePanel.Listener() {
            @Override public void onOpenFile(File f) {
                openFile(f);
                // 选完文件自动收起(抽屉式手感)
                // The drawer collapses itself once a file is picked.
                hideSidebar();
            }

            @Override public void onRenamed(File before, File after) {
                handleTreeRename(before, after);
                mRenameInProgress = false;
                mRenameCommitting = false;
                refreshOpenedFiles();
            }

            @Override public void onRequestJavaRename(File before, String fullName,
                    boolean updateSymbols, FileTreePanel.RenameCallback callback) {
                requestJavaRename(before, fullName, updateSymbols, callback);
            }

            @Override public void onDeleted(File file) {
                handleTreeDelete(file);
            }

            /**
             * 文件树改变了 jar 或源码时，重建诊断和补全索引。
             * A jar or source change in the tree rebuilds diagnostics and completion.
             */
            @Override public void onTreeChanged() {
                if (gitWorktreeBusy()) return;
                ++mRenameGeneration;
                reloadProjectClasspath();
            }
        });
        mSidebar = mTreePanel.view();
        // 默认收起: 编辑器全宽
        // Collapsed by default: the editor takes the full width.
        mSidebar.setVisibility(View.GONE);
        // 宽度按实际根视口和文件树内容约束；保存比例由面板在视口测量后恢复。
        // The width is bound by the real root viewport and the tree content; the saved ratio is
        // restored after the panel measures the viewport.
        int savedRatio = getSharedPreferences(PREFS, MODE_PRIVATE).getInt(KEY_SIDEBAR_RATIO, 0);
        if (savedRatio > 0) mTreePanel.setUserWidthRatio(savedRatio);
        // 没有保存值就不设: 面板会按文件树内容和侧栏最大宽度自动决定。
        // With no saved value nothing is set: the panel decides from the tree content and the
        // maximum sidebar width.
        mTreePanel.setOnWidthChanged(new FileTreePanel.WidthListener() {
            @Override public void onWidthChanged(int widthPx) {
                int viewportWidth = mRootView != null ? mRootView.getWidth() : 0;
                if (viewportWidth <= 0) return;
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                        .putInt(KEY_SIDEBAR_RATIO, SidebarGeometry.ratioPermille(widthPx, viewportWidth))
                        .apply();
            }
        });
        android.widget.FrameLayout.LayoutParams sideLp =
                new android.widget.FrameLayout.LayoutParams(
                        mTreePanel.widthPx(), ViewGroup.LayoutParams.MATCH_PARENT);
        mSidebarHost.addView(mSidebar, sideLp);
        initSidebarResizeHandles();

        // 遮罩的"点击"必须按未移动判定: 按下后滑到侧边栏区域再松手, UP 仍落在遮罩范围内
        // (侧边栏是画在遮罩之上的), 用 OnClickListener 会被误判成点击而关掉侧边栏
        // A scrim tap must be judged on no movement: press, slide onto the sidebar, release, and UP
        // still lies inside the scrim (the sidebar is drawn above it), so an OnClickListener would
        // misread it as a click and close the sidebar.
        mScrim.setOnTouchListener(new View.OnTouchListener() {
            private float downX, downY;
            @Override public boolean onTouch(View v, android.view.MotionEvent ev) {
                switch (ev.getActionMasked()) {
                    case android.view.MotionEvent.ACTION_DOWN:
                        downX = ev.getX();
                        downY = ev.getY();
                        return true;
                    case android.view.MotionEvent.ACTION_UP:
                        float dx = ev.getX() - downX, dy = ev.getY() - downY;
                        if (dx * dx + dy * dy <= mTouchSlopSq) dismissSidebarOverlay();
                        return true;
                    case android.view.MotionEvent.ACTION_CANCEL:
                        return true;
                }
                return false;
            }
        });

        // (崩溃处理器已在类初始化时装好, 见 static 块)
        // The crash handler is already installed during class initialization; see the static block.

        getSharedPreferences(PREFS, MODE_PRIVATE)
                .registerOnSharedPreferenceChangeListener(mDiagnosticsPreferenceListener);
        restoreStartupAfterGit(savedInstanceState);
    }

    /**
     * 替换后的 Activity 不能读到旧工作线程未完成的工作树更新。
     * A replacement Activity must not read an old worker's partially updated worktree.
     */
    private void restoreStartupAfterGit(final Bundle savedInstanceState) {
        if (!GitWorkspace.hasWorktreeOperation()) {
            restoreStartupProject(savedInstanceState);
            return;
        }
        mGitStartupWaiting = true;
        mGitStartupDialog = dialogBuilder().setTitle(R.string.git_menu)
                .setMessage(R.string.git_startup_wait).create();
        mGitStartupDialog.setCancelable(false);
        mGitStartupDialog.show();
        mGitStartupRestore = new Runnable() {
            @Override public void run() {
                if (mGitHostDestroyed || isFinishing() || isDestroyed()) return;
                if (GitWorkspace.hasWorktreeOperation()) {
                    mRootView.postDelayed(this, 80);
                    return;
                }
                mGitStartupRestore = null;
                mGitStartupWaiting = false;
                if (mGitStartupDialog != null) mGitStartupDialog.dismiss();
                mGitStartupDialog = null;
                restoreStartupProject(savedInstanceState);
            }
        };
        mRootView.postDelayed(mGitStartupRestore, 80);
    }

    /**
     * 在 Android 创建窗口装饰与系统栏界面之前选定原生窗口主题。
     * Select the native window theme before Android creates its decor and system-bar surfaces.
     */
    private void selectStartupWindowTheme() {
        mDarkTheme = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("set_dark", true);
        setTheme(mDarkTheme ? R.style.AppLaunchThemeDark : R.style.AppLaunchTheme);
    }

    /**
     * 窗口配色必须在布局充气或异步恢复项目之前就绪。
     * Window colors must be ready before layout inflation or asynchronous project restoration.
     */
    private void applyStartupWindowTheme() {
        getWindow().setBackgroundDrawableResource(mDarkTheme ? R.color.window_bg_dark : R.color.window_bg);
        EditorWindowInsets.configure(this);
        ToolbarTheme.applyEditor(this, null, mDarkTheme);
    }

    private void restoreStartupProject(Bundle savedInstanceState) {
        // 项目根: 优先用上次打开的项目, 否则用默认工作区 /sdcard/JProjects
        // 不默认打开任何项目 —— 只有上次真正打开过的项目才在启动时恢复
        // Project root: prefer the project opened last time, otherwise the default workspace
        // /sdcard/JProjects. No project opens by default: only a project really opened last time is
        // restored at startup.
        String savedRoot = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_PROJECT, null);
        mProjectRoot = (savedRoot == null) ? null : new File(savedRoot);
        attachProjectDatabaseWorkspace();
        mTreePanel.setRoot(mProjectRoot);
        applyFileTreeSettings();
        updateToolbarTitle();

        // 启动不默认载入示例代码: 显示"当前无打开文件", 由用户在文件树里打开
        // Startup does not load sample code by default: it shows "no open file" and the user opens
        // a file from the tree.
        // 只作设置载体, 不进标签、不显示
        // A settings carrier only: no tab, never shown.
        mSettingsSource = newEditor();
        updateEmptyState();
        // 多根类路径: java-core.jar(android.jar 的 java/*) + 编译期桩 + 项目 lib 目录(jide.json)
        // Multiple classpath roots: java-core.jar (the java/* of android.jar), compile-time stubs,
        // and the project lib directory from jide.json.
        // 启动恢复项目配置
        // Restore the project configuration at startup.
        if (mProjectRoot != null) loadOrAskProjectConfig(mProjectRoot, null);
        applyClasspathRoots();
        // 启动时先应用"设置"里的取值
        // Apply the values from Settings at startup first.
        applySettingsFromPrefs();
        applyUiTheme();
        // 启动即挂 ECJ 纠错(Java 语言下)
        // Attach ECJ diagnostics at startup, for Java only.
        updateDiagnostics();
        if (mProjectRoot != null) restoreSession(mProjectRoot, readEditorResumeSnapshot(savedInstanceState));
        restoreDatabaseSession(savedInstanceState);
        if (mFileRefreshResumed) refreshOpenedFiles();
        scheduleProjectErrorScan(250);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        saveSession();
        if (checkpointEditorSession()) state.putString("editor.resume.token", mEditorResumeToken);
        if (mDatabaseWorkspace != null && mProjectRoot != null) {
            state.putString("database.workspace.project",DatabaseProjectState.identity(mProjectRoot));
            mDatabaseWorkspace.saveState(state);
        }
        super.onSaveInstanceState(state);
    }

    /**
     * IDEA 风格的查找控件在更新编辑器高亮期间保持输入连接。
     * IDEA search controls keep the input connection while updating the editor's highlights.
     */
    private void initFindPanel() {
        mFindCount = (TextView) findViewById(R.id.find_count);
        mFindCase = (android.widget.CheckBox) findViewById(R.id.find_case);
        mFindRegex = (android.widget.CheckBox) findViewById(R.id.find_regex);
        mFindWord = (android.widget.CheckBox) findViewById(R.id.find_word);
        mReplaceRow = findViewById(R.id.replace_row);
        configureFindFieldHeight();
        android.content.SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        mFindHistory.load(prefs.getString(KEY_FIND_HISTORY, null));
        mReplaceHistory.load(prefs.getString(KEY_REPLACE_HISTORY, null));
        mFindCase.setChecked(prefs.getBoolean("search_case_sensitive", false));
        mFindRegex.setChecked(prefs.getBoolean("search_regex", false));
        mFindWord.setChecked(prefs.getBoolean("search_whole_word", false));
        android.text.TextWatcher watcher = new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(android.text.Editable text) {
                if (text == mFindInput.getText()) mDeletedFindHistoryText = null;
                if (text == mReplInput.getText()) mDeletedReplaceHistoryText = null;
                refreshFindMatches();
            }
        };
        mFindInput.addTextChangedListener(watcher);
        mReplInput.addTextChangedListener(watcher);
        android.widget.CompoundButton.OnCheckedChangeListener options =
                new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(android.widget.CompoundButton button, boolean checked) {
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                        .putBoolean("search_case_sensitive", mFindCase.isChecked())
                        .putBoolean("search_regex", mFindRegex.isChecked())
                        .putBoolean("search_whole_word", mFindWord.isChecked()).apply();
                refreshFindMatches();
            }
        };
        mFindCase.setOnCheckedChangeListener(options);
        mFindRegex.setOnCheckedChangeListener(options);
        mFindWord.setOnCheckedChangeListener(options);
        findViewById(R.id.replace_toggle).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { setReplaceExpanded(!mReplaceExpanded); }
        });
        findViewById(R.id.btn_find_prev).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { navigateFind(false); }
        });
        findViewById(R.id.btn_find_next).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { navigateFind(true); }
        });
        findViewById(R.id.btn_replace).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { replaceFromPanel(false); }
        });
        findViewById(R.id.btn_replace_all).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { replaceFromPanel(true); }
        });
        findViewById(R.id.btn_find_close).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { closeFindPanel(); }
        });
        findViewById(R.id.find_history).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showSearchHistory(v, false); }
        });
        findViewById(R.id.replace_history).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showSearchHistory(v, true); }
        });
        updateFindSummary(0, "");
        updateSearchHistoryButtons();
    }

    /**
     * 换行后输入行保持稳定；大字号也能完整显示一行。
     * Keep input rows stable across newlines; a large font still gets one complete line.
     */
    private void configureFindFieldHeight() {
        mFindFieldViewportHeight = Math.max(getResources().getDimensionPixelSize(R.dimen.search_field_content_height),
                Math.max(mFindInput.getLineHeight() + mFindInput.getCompoundPaddingTop() + mFindInput.getCompoundPaddingBottom(),
                        mReplInput.getLineHeight() + mReplInput.getCompoundPaddingTop() + mReplInput.getCompoundPaddingBottom()));
        SearchToolbarRow row = (SearchToolbarRow) findViewById(R.id.find_row);
        int leadingGap = mFindWrap.getPaddingStart() + row.getPaddingStart();
        row.setLeadingGap(leadingGap);
        View replaceGutter = findViewById(R.id.replace_gutter);
        ViewGroup.MarginLayoutParams gutterParams =
                (ViewGroup.MarginLayoutParams) replaceGutter.getLayoutParams();
        if (gutterParams.getMarginEnd() != leadingGap) {
            gutterParams.setMarginEnd(leadingGap);
            replaceGutter.setLayoutParams(gutterParams);
        }
        row.setFieldViewportHeight(mFindFieldViewportHeight);
        View field = findViewById(R.id.replace_field_box);
        ViewGroup.LayoutParams params = field.getLayoutParams();
        if (params.height != mFindFieldViewportHeight) {
            params.height = mFindFieldViewportHeight;
            field.setLayoutParams(params);
        }
    }

    private EditText focusedSearchInput() {
        if (mFindWrap == null || mFindWrap.getVisibility() != View.VISIBLE) return null;
        if (mFindInput.hasFocus()) return mFindInput;
        return mReplaceExpanded && mReplInput.hasFocus() ? mReplInput : null;
    }

    private void focusSearchInput(final EditText input, boolean showKeyboard) {
        input.requestFocus();
        if (!showKeyboard) return;
        input.post(new Runnable() {
            @Override public void run() {
                if (mFindWrap.getVisibility() != View.VISIBLE || !input.hasFocus()) return;
                android.view.inputmethod.InputMethodManager ime =
                        (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                if (ime != null) ime.showSoftInput(input, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
            }
        });
    }

    private void showFindPanel() {
        if (!requireEditor()) return;
        dismissSearchHistory();
        if (mFindWrap.getVisibility() != View.VISIBLE) {
            setReplaceExpanded(false);
            mFindWrap.setVisibility(View.VISIBLE);
        }
        refreshFindMatches();
        updateFindPanelLayout();
        focusSearchInput(mFindInput, true);
    }

    private void setReplaceExpanded(boolean expanded) {
        dismissSearchHistory();
        // 展开之前先移走获得焦点的输入框；展开不改变当前输入会话。
        // A focused field moves before it is hidden; expansion never changes the input session.
        if (!expanded && mReplInput.hasFocus()) mFindInput.requestFocus();
        mReplaceExpanded = expanded;
        mReplaceRow.setVisibility(expanded ? View.VISIBLE : View.GONE);
        View toggle = findViewById(R.id.replace_toggle);
        toggle.animate().cancel();
        toggle.animate().rotation(expanded ? 90f : 0f).setDuration(120).start();
        toggle.setContentDescription(getString(expanded ? R.string.search_collapse_replace : R.string.search_expand_replace));
        refreshFindMatches();
        updateFindPanelLayout();
    }

    private void closeFindPanel() {
        persistSearchHistory(mReplaceExpanded);
        dismissSearchHistory();
        mFindWrap.setVisibility(View.GONE);
        findViewById(R.id.appbar).invalidate();
        mFindInput.clearFocus();
        mReplInput.clearFocus();
        if (mSearchEditor != null) mSearchEditor.clearSearch();
        mSearchEditor = null;
        if (mEditor != null) {
            mEditor.clearSearch();
            mEditor.requestFocus();
        }
    }

    /**
     * 输入变化只更新计数与高亮，绝不动光标或当前输入框。
     * Input changes update counts and highlights, never the cursor or the focused input.
     */
    private void refreshFindMatches() {
        if (mRefreshingFind || mFindWrap == null || mFindCount == null
                || mFindWrap.getVisibility() != View.VISIBLE) return;
        mRefreshingFind = true;
        try {
            if (mSearchEditor != mEditor) {
                if (mSearchEditor != null) mSearchEditor.clearSearch();
                mSearchEditor = mEditor;
            }
            int count = mEditor == null ? 0 : mEditor.refreshSearch(mFindInput.getText().toString(),
                    mFindCase.isChecked(), mFindRegex.isChecked(), mFindWord.isChecked());
            updateFindSummary(count, mEditor == null ? "" : mEditor.getSearchError());
        } finally { mRefreshingFind = false; }
    }

    private void updateFindSummary(int count, String error) {
        boolean invalid = error != null && error.length() > 0;
        int position = mEditor == null ? 0 : mEditor.getSearchMatchPosition();
        String summary = invalid ? getString(R.string.search_error, error)
                : position > 0 ? getString(R.string.search_match_position, Integer.valueOf(position), Integer.valueOf(count))
                : getString(R.string.search_match_count, Integer.valueOf(count));
        mFindCount.setText(summary);
        mFindCount.setContentDescription(summary);
        mFindCount.setTextColor(getResources().getColor(invalid
                ? (mDarkTheme ? R.color.project_error_red_dark : R.color.project_error_red)
                : (mDarkTheme ? R.color.input_text_dark : R.color.input_text)));
        setSearchButtonEnabled(R.id.btn_find_prev, mEditor != null && count > 0);
        setSearchButtonEnabled(R.id.btn_find_next, mEditor != null && count > 0);
        setSearchButtonEnabled(R.id.btn_replace,
                mReplaceExpanded && mEditor != null && !mEditor.isReadOnly() && count > 0 && !invalid);
        setSearchButtonEnabled(R.id.btn_replace_all,
                mReplaceExpanded && mEditor != null && !mEditor.isReadOnly() && count > 0 && !invalid);
    }

    private void setSearchButtonEnabled(int id, boolean enabled) {
        View button = findViewById(id);
        button.setEnabled(enabled);
        button.setAlpha(enabled ? 1f : .4f);
    }

    private void applySearchTheme(boolean dark) {
        dismissSearchHistory();
        mFindWrap.setBackgroundResource(dark ? R.drawable.bg_search_panel_dark : R.drawable.bg_search_panel);
        int text = getResources().getColor(dark ? R.color.icon_dark : R.color.icon_light);
        for (int id : new int[] { R.id.btn_replace, R.id.btn_replace_all }) {
            TextView button = (TextView) findViewById(id);
            button.setTextColor(text);
            button.setBackgroundResource(dark ? R.drawable.bg_search_action_dark : R.drawable.bg_search_action);
        }
        for (int id : new int[] { R.id.find_field_box, R.id.replace_field_box })
            findViewById(id).setBackgroundResource(dark ? R.drawable.bg_search_field_dark : R.drawable.bg_search_field);
        for (int id : new int[] { R.id.find_input, R.id.repl_input }) {
            EditText input = (EditText) findViewById(id);
            input.setTextColor(getResources().getColor(dark ? R.color.input_text_dark : R.color.input_text));
            input.setHintTextColor(getResources().getColor(dark ? R.color.input_hint_dark : R.color.input_hint));
        }
        for (int id : new int[] { R.id.replace_toggle, R.id.btn_find_prev, R.id.btn_find_next,
                R.id.btn_find_close, R.id.find_history, R.id.replace_history }) {
            android.widget.ImageView button = (android.widget.ImageView) findViewById(id);
            IconButtonStyle.apply(button, dark);
            if (button.getDrawable() != null) button.getDrawable().setTint(text);
        }
        android.content.res.ColorStateList optionText = getResources().getColorStateList(
                dark ? R.color.search_option_text_dark : R.color.search_option_text);
        for (android.widget.CheckBox option : new android.widget.CheckBox[] { mFindCase, mFindWord, mFindRegex }) {
            option.setTextColor(optionText);
            option.setBackgroundResource(dark ? R.drawable.bg_search_option_dark : R.drawable.bg_search_option);
        }
        updateFindSummary(mEditor == null ? 0 : mEditor.getSearchMatchCount(),
                mEditor == null ? "" : mEditor.getSearchError());
        updateSearchHistoryButtons();
    }

    private void navigateFind(boolean forward) {
        if (mEditor == null) return;
        EditText focus = focusedSearchInput();
        commitSearchHistory(false);
        int match = mEditor.find(mFindInput.getText().toString(), mEditor.getCursorOffset(), forward,
                mFindCase.isChecked(), mFindRegex.isChecked(), mFindWord.isChecked());
        if (match >= 0) mEditor.centerCurrentSearchMatch();
        updateFindSummary(mEditor.getSearchMatchCount(), mEditor.getSearchError());
        if (focus != null) focus.requestFocus();
    }

    private void replaceFromPanel(boolean all) {
        if (!mReplaceExpanded) {
            if (all) return;
            setReplaceExpanded(true);
            return;
        }
        if (mEditor == null || mEditor.isReadOnly()) return;
        EditText focus = focusedSearchInput();
        String query = mFindInput.getText().toString();
        String replacement = mReplInput.getText().toString();
        mEditor.refreshSearch(query, mFindCase.isChecked(), mFindRegex.isChecked(), mFindWord.isChecked());
        commitSearchHistory(true);
        if (all) {
            int count = mEditor.replaceAll(query, replacement, mFindCase.isChecked(), mFindRegex.isChecked(), mFindWord.isChecked());
            if (mEditor.getSearchError().length() == 0)
                AppToast.show(this, getString(R.string.msg_replaced_n, Integer.valueOf(count)),
                        AppToast.LENGTH_SHORT);
        } else {
            if (!mEditor.isCurrentSearchMatchSelected()) {
                // 未确认的查询只选中第一个命中项，不改动文档。
                // An unconfirmed query selects its first hit without changing the document.
                mEditor.selectFirstSearchMatch();
            } else {
                int result = mEditor.replaceCurrent(replacement);
                if (result >= 0) mEditor.find(query, mEditor.getCursorOffset() - 1, true,
                        mFindCase.isChecked(), mFindRegex.isChecked(), mFindWord.isChecked());
            }
        }
        if (!all && mEditor.isCurrentSearchMatchSelected()) mEditor.centerCurrentSearchMatch();
        updateFindSummary(mEditor.getSearchMatchCount(), mEditor.getSearchError());
        if (focus != null) focus.requestFocus();
    }

    /**
     * 只保存已提交的取值，而不是每个输入中的前缀。
     * Store only committed values, rather than every intermediate typed prefix.
     */
    private void commitSearchHistory(boolean replacement) {
        mDeletedFindHistoryText = null;
        if (replacement) mDeletedReplaceHistoryText = null;
        persistSearchHistory(replacement);
    }

    /**
     * 离开面板不会重新写入被删除的当前值；编辑或使用该值才会。
     * Leaving the panel cannot recreate a deleted current value; editing or using it can.
     */
    private void persistSearchHistory(boolean replacement) {
        if (mFindInput == null) return;
        long now = System.currentTimeMillis();
        String query = mFindInput.getText().toString();
        if (!query.equals(mDeletedFindHistoryText)) mFindHistory.record(query, now);
        if (replacement) {
            String value = mReplInput.getText().toString();
            if (!value.equals(mDeletedReplaceHistoryText)) mReplaceHistory.record(value, now);
        }
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString(KEY_FIND_HISTORY, mFindHistory.serialize())
                .putString(KEY_REPLACE_HISTORY, mReplaceHistory.serialize()).apply();
        updateSearchHistoryButtons();
    }

    private void updateSearchHistoryButtons() {
        setSearchButtonEnabled(R.id.find_history, !mFindHistory.snapshot().isEmpty());
        setSearchButtonEnabled(R.id.replace_history, !mReplaceHistory.snapshot().isEmpty());
    }

    private void dismissSearchHistory() {
        android.widget.PopupWindow popup = mSearchHistoryPopup;
        mSearchHistoryPopup = null;
        if (mSearchHistoryAnchor != null) mSearchHistoryAnchor.setRotation(0f);
        mSearchHistoryAnchor = null;
        if (popup != null) popup.dismiss();
    }

    private void showSearchHistory(final View anchor, final boolean replacement) {
        if (mSkipHistoryClick == anchor) { mSkipHistoryClick = null; return; }
        mSkipHistoryClick = null;
        if (mSearchHistoryPopup != null) {
            boolean same = mSearchHistoryAnchor == anchor;
            dismissSearchHistory();
            if (same) return;
        }
        final EditText input = replacement ? mReplInput : mFindInput;
        if ((replacement ? mReplaceHistory : mFindHistory).snapshot().isEmpty()) return;
        input.requestFocus();
        LinearLayout items = (LinearLayout) android.view.LayoutInflater.from(this)
                .inflate(R.layout.popup_menu, null, false);
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.setFillViewport(false);
        scroll.addView(items);
        final android.widget.PopupWindow popup = new android.widget.PopupWindow(scroll, 1, 1, false);
        popup.setBackgroundDrawable(getResources().getDrawable(
                mDarkTheme ? R.drawable.bg_popup_dark : R.drawable.bg_popup));
        // 非模态的触摸会送达 Activity，它在外部点击时关闭且不夺走输入焦点。
        // Non-modal touches reach the Activity, which closes outside taps and keeps input focus.
        popup.setOutsideTouchable(false);
        popup.setInputMethodMode(android.widget.PopupWindow.INPUT_METHOD_NEEDED);
        popup.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        popup.setElevation(dp(10));
        popup.setAnimationStyle(R.style.MenuPopupAnimation);
        popup.setOnDismissListener(new android.widget.PopupWindow.OnDismissListener() {
            @Override public void onDismiss() {
                if (mSearchHistoryPopup != popup) return;
                mSearchHistoryPopup = null;
                if (mSearchHistoryAnchor != null) mSearchHistoryAnchor.setRotation(0f);
                mSearchHistoryAnchor = null;
            }
        });
        mSearchHistoryPopup = popup;
        mSearchHistoryAnchor = anchor;
        updateSearchHistoryPopup(anchor, replacement, input, popup, scroll, items);
        if (mSearchHistoryPopup != popup) return;
        anchor.setRotation(180f);
        // 历史箭头本身也旋转；位置按稳定的输入框边框和布局边缘算。
        // History arrows rotate too; position from the stable field border and layout edge.
        View historyParent = (View) anchor.getParent();
        popup.showAsDropDown(historyParent,
                anchor.getRight() - historyParent.getScrollX() - popup.getWidth(), 0, Gravity.LEFT);
    }

    /**
     * 行数与其自然尺寸变化时，保持当前弹窗与输入会话不变。
     * Keep the current popup and input session while rows and their natural size change.
     */
    private void updateSearchHistoryPopup(final View anchor, final boolean replacement,
            final EditText input, final android.widget.PopupWindow popup,
            final android.widget.ScrollView scroll, final LinearLayout items) {
        if (mSearchHistoryPopup != popup) return;
        final SearchHistory history = replacement ? mReplaceHistory : mFindHistory;
        java.util.List<SearchHistory.Entry> entries = history.snapshot();
        if (entries.isEmpty()) { dismissSearchHistory(); return; }
        items.removeAllViews();
        android.view.LayoutInflater inflater = android.view.LayoutInflater.from(this);
        int widestRow = 0;
        for (final SearchHistory.Entry entry : entries) {
            View row = inflater.inflate(R.layout.item_search_history, items, false);
            TextView text = (TextView) row.findViewById(R.id.search_history_text);
            text.setText(entry.text);
            text.setTextColor(getResources().getColor(mDarkTheme
                    ? R.color.settings_title_dark : R.color.settings_title));
            row.setBackgroundResource(mDarkTheme
                    ? R.drawable.bg_popup_menu_item_dark : R.drawable.bg_popup_menu_item);
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    dismissSearchHistory();
                    input.setText(entry.text);
                    input.setSelection(input.length());
                    focusSearchInput(input, true);
                }
            });
            ImageView remove = (ImageView) row.findViewById(R.id.search_history_remove);
            remove.setImageTintList(android.content.res.ColorStateList.valueOf(getResources().getColor(
                    mDarkTheme ? R.color.icon_dark : R.color.icon_light)));
            remove.setBackgroundResource(mDarkTheme ? R.drawable.bg_icon_button_dark : R.drawable.bg_icon_button);
            remove.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (mSearchHistoryPopup != popup || !history.remove(entry.text)) return;
                    if (entry.text.equals(input.getText().toString())) {
                        if (replacement) mDeletedReplaceHistoryText = entry.text;
                        else mDeletedFindHistoryText = entry.text;
                    }
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                            .putString(replacement ? KEY_REPLACE_HISTORY : KEY_FIND_HISTORY,
                                    history.serialize()).apply();
                    updateSearchHistoryButtons();
                    updateSearchHistoryPopup(anchor, replacement, input, popup, scroll, items);
                }
            });
            items.addView(row);
            // 整行的自然宽度包含最长文本行和删除按钮。
            // The row's natural width includes its longest text line and the delete target.
            row.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            widestRow = Math.max(widestRow, row.getMeasuredWidth());
        }
        android.graphics.Rect visible = new android.graphics.Rect();
        findViewById(R.id.root).getWindowVisibleDisplayFrame(visible);
        if (visible.width() <= 0 || visible.height() <= 0)
            visible.set(0, 0, getResources().getDisplayMetrics().widthPixels,
                    getResources().getDisplayMetrics().heightPixels);
        android.graphics.Rect backgroundPadding = new android.graphics.Rect();
        popup.getBackground().getPadding(backgroundPadding);
        int horizontalPadding = items.getPaddingLeft() + items.getPaddingRight()
                + scroll.getPaddingLeft() + scroll.getPaddingRight()
                + backgroundPadding.left + backgroundPadding.right;
        int width = Math.max(1, Math.min(widestRow + horizontalPadding,
                Math.max(1, visible.width() - dp(16))));
        scroll.measure(View.MeasureSpec.makeMeasureSpec(Math.max(1,
                        width - backgroundPadding.left - backgroundPadding.right), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int height = Math.max(1, Math.min(scroll.getMeasuredHeight()
                        + backgroundPadding.top + backgroundPadding.bottom,
                Math.min(dp(264), Math.max(1, visible.height() / 2))));
        if (popup.isShowing()) {
            View historyParent = (View) anchor.getParent();
            popup.update(historyParent, anchor.getRight() - historyParent.getScrollX() - width,
                    0, width, height);
        } else {
            popup.setWidth(width);
            popup.setHeight(height);
        }
    }

    /**
     * 输入框保持固定视口；工具栏按控件完整显示所需的高度取值。
     * Inputs keep a stable viewport; the toolbar takes the height its complete controls need.
     */
    private void updateFindPanelLayout() {
        if (mFindWrap == null) return;
        if (mFindWrap.getVisibility() == View.VISIBLE) configureFindFieldHeight();
        findViewById(R.id.appbar).invalidate();
    }

    private boolean mDatabaseTouchBlocked;
    @Override public boolean dispatchTouchEvent(android.view.MotionEvent event) {
        int touchAction=event.getActionMasked();
        if(touchAction==android.view.MotionEvent.ACTION_DOWN){
            mDatabaseTouchBlocked=false;
            DatabaseWorkspace.Document document=mDatabaseDocuments.get(activeTabOrNull());
            if(document!=null&&!document.finishCellEditing())mDatabaseTouchBlocked=true;
        }
        if(mDatabaseTouchBlocked){
            if(touchAction==android.view.MotionEvent.ACTION_UP||touchAction==android.view.MotionEvent.ACTION_CANCEL)mDatabaseTouchBlocked=false;
            return true;
        }
        if (event.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) {
            boolean quickTab = focusedSearchInput() == null
                    && isQuickTabTouch(mKeysBar, event.getRawX(), event.getRawY());
            eachEditor(editor -> {
                if (!quickTab || editor != mEditor)
                    editor.prepareInlineCompletionTouch(event.getRawX(), event.getRawY());
            });
            cancelSessionTabRestoreCenter();
            mSkipHistoryClick = null;
            if (mSearchHistoryPopup != null) {
                View anchor = mSearchHistoryAnchor;
                if (anchor != null) {
                    int[] location = new int[2];
                    View parent = (View) anchor.getParent();
                    parent.getLocationOnScreen(location);
                    location[0] += anchor.getLeft() - parent.getScrollX();
                    location[1] += anchor.getTop() - parent.getScrollY();
                    if (event.getRawX() >= location[0] && event.getRawX() < location[0] + anchor.getWidth()
                            && event.getRawY() >= location[1] && event.getRawY() < location[1] + anchor.getHeight())
                        mSkipHistoryClick = anchor;
                }
                dismissSearchHistory();
            }
        }
        return super.dispatchTouchEvent(event);
    }

    @Override public boolean dispatchKeyEvent(android.view.KeyEvent event) {
        if (event.getAction() == android.view.KeyEvent.ACTION_DOWN) {
            cancelSessionTabRestoreCenter();
            if (event.isCtrlPressed() && event.getKeyCode() == android.view.KeyEvent.KEYCODE_F) {
                showFindPanel();
                return true;
            }
            if (event.getKeyCode() == android.view.KeyEvent.KEYCODE_ESCAPE) {
                if (mSearchHistoryPopup != null) { dismissSearchHistory(); return true; }
                if (mFindWrap != null && mFindWrap.getVisibility() == View.VISIBLE) {
                    closeFindPanel();
                    return true;
                }
            }
        }
        return super.dispatchKeyEvent(event);
    }

    /**
     * 离开时保存会话(标签顺序/置顶/选中/光标)
     * Save the session on leave: tab order, pinned tab, selection and cursor.
     */
    @Override protected void onPause() {
        mRunControlResumed = false;
        RunConsoleSession.unobserve(mRunSessionChanged);
        stopRunPulse();
        if (mRunMenu != null) { mRunMenu.dismiss(); mRunMenu = null; }
        super.onPause();
        eachEditor(editor -> editor.pauseInlineCompletion());
        if (mCrashReportDialog != null) mCrashReportDialog.pause();
        cancelSessionTabRestoreCenter();
        mFileRefreshResumed = false;
        // 退到后台时保留未结束的对话框和保存屏障。
        // Keep unresolved dialogs and the save barrier across a trip to the background.
        if (mFindWrap != null && mFindWrap.getVisibility() == View.VISIBLE)
            persistSearchHistory(mReplaceExpanded);
        dismissSearchHistory();
        dismissAllTabs(true);
        saveSession();
        checkpointEditorSession();
        if (mTabScroll != null) mTabScroll.cancelReturn();
        cancelTabCenterAnimation();
        cancelTabEntryAnimation(true);
        cancelToolbarEntryAnimation(true);
    }

    @Override protected void onDestroy() {
        RunConsoleSession.unobserve(mRunSessionChanged);
        stopRunPulse();
        mAppForeground = false;
        mAutoSaveHandler.removeCallbacks(mAutoSaveRequest);
        ((JideApplication)getApplication()).removeBackgroundListener(this);
        getSharedPreferences(PREFS, MODE_PRIVATE)
                .unregisterOnSharedPreferenceChangeListener(mDiagnosticsPreferenceListener);
        if (mCrashReportDialog != null) mCrashReportDialog.close();
        mGitHostDestroyed = true;
        if (mGitStartupRestore != null && mRootView != null) mRootView.removeCallbacks(mGitStartupRestore);
        mGitStartupRestore = null;
        if (mGitStartupDialog != null) mGitStartupDialog.dismiss();
        mGitStartupDialog = null;
        if (mGitWorkspace != null) mGitWorkspace.close();
        cancelTabEntryAnimation(false);
        cancelToolbarEntryAnimation(false);
        if (mDatabaseFloatingButton != null) mDatabaseFloatingButton.setPreviewListener(null);
        if (mFileTreeFloatingButton != null) mFileTreeFloatingButton.setPreviewListener(null);
        if (mGitFloatingButton != null) mGitFloatingButton.setPreviewListener(null);
        if (mCfgDirectoryDialog != null) { mCfgDirectoryDialog.dismiss(); mCfgDirectoryDialog = null; }
        if (mCfgDialog != null) { mCfgDialog.dismiss(); mCfgDialog = null; }
        if (mGoToLineDialog != null) mGoToLineDialog.dismiss();
        cancelSessionTabRestoreCenter();
        mFileRefreshResumed = false;
        cancelOpenedFileRefresh();
        mFileRefreshExecutor.shutdownNow();
        mOpenedFileStates.clear();
        dismissSearchHistory();
        dismissAllTabs(true);
        if (mTabScroll != null) {
            mTabScroll.cancelReturn();
            mTabScroll.setListener(null);
        }
        if (mToolbar != null && mTabMenuAlignmentListener != null) {
            android.view.ViewTreeObserver observer = mToolbar.getViewTreeObserver();
            if (observer.isAlive()) observer.removeOnGlobalLayoutListener(mTabMenuAlignmentListener);
        }
        mTabMenuAlignmentListener = null;
        ++mProjectOperationGeneration;
        ++mRenameGeneration;
        mRenameExecutor.shutdownNow();
        cancelTabCenterAnimation();
        if (mProjectMainDialog != null) mProjectMainDialog.dismiss();
        for (android.app.ProgressDialog progress : mOperationProgress)
            if (progress.isShowing()) progress.dismiss();
        mOperationProgress.clear();
        mQuickKeysDragging = false;
        if (mKeysBar instanceof QuickKeysContainer)
            ((QuickKeysContainer) mKeysBar).setOnDragListener((QuickKeysContainer.OnDragListener) null);
        if (mQuickKeysAnimator != null) {
            android.animation.ValueAnimator animation = mQuickKeysAnimator;
            mQuickKeysAnimator = null;
            animation.cancel();
        }
        mErrorHandler.removeCallbacks(mErrorScanRequest);
        mErrorGeneration++;
        if (mErrorFuture != null) mErrorFuture.cancel(true);
        mErrorExecutor.shutdownNow();
        if (mErrorsDialog != null) mErrorsDialog.dismissImmediately();
        if (mSymbolUsagesDialog != null) mSymbolUsagesDialog.dismissImmediately();
        mSymbolUsagesDialog = null;
        cancelQuickFixRequest();
        cancelSymbolNavigation();
        mQuickFixExecutor.shutdownNow();
        for (int i = 0; i < mTabs.size(); i++) {
            CodeEditorView editor = mTabs.get(i).payload;
            if (editor != null) editor.disposeBackgroundWork();
        }
        if (mSettingsSource != null) mSettingsSource.disposeBackgroundWork();
        if (mDatabaseWorkspace != null) mDatabaseWorkspace.close();
        mDatabaseDocuments.clear();
        if (mDatabaseHost != null) { mDatabaseHost.animate().cancel(); mDatabaseHost.animate().withEndAction(null); }
        if (mGitHost != null) { mGitHost.animate().cancel(); mGitHost.animate().withEndAction(null); }
        if (mSidebar != null) { mSidebar.animate().cancel(); mSidebar.animate().withEndAction(null); }
        if (mScrim != null) { mScrim.animate().cancel(); mScrim.animate().withEndAction(null); }
        super.onDestroy();
    }

    private void initDatabaseWorkspace() {
        mDatabaseHost = (android.widget.FrameLayout)findViewById(R.id.database_dock);
        mGitHost = (android.widget.FrameLayout)findViewById(R.id.git_dock);
        mDatabaseEntryLayer = findViewById(R.id.database_entry_layer);
        mDatabaseEntryArea = findViewById(R.id.body);
        mDatabaseFloatingButton = (DatabaseFloatingButton)findViewById(R.id.database_floating_button);
        mFileTreeFloatingButton = (DatabaseFloatingButton)findViewById(R.id.file_tree_floating_button);
        mGitFloatingButton = (DatabaseFloatingButton)findViewById(R.id.git_floating_button);
        mFileTreeFloatingButton.setImageResource(R.drawable.ic_menu);
        mGitFloatingButton.setImageResource(R.drawable.ic_git_tool);
        DatabaseFloatingButton.bindGroup(mFileTreeFloatingButton, mDatabaseFloatingButton, mGitFloatingButton);
        android.content.SharedPreferences preferences = getSharedPreferences(PREFS, MODE_PRIVATE);
        mDatabaseWidth = preferences.getInt("database.width", 0);
        mDatabaseWidthRatio = preferences.getInt("database.width_ratio", 0);
        mGitWidthRatio = preferences.getInt("git.width_ratio", 0);
        mDatabaseFloatingButton.restorePosition(preferences.getBoolean("database.entry.right", true),
                preferences.getFloat("database.entry.y", .5f));
        mDatabaseFloatingButton.restoreTabBarPlacement(preferences.getBoolean("database.entry.tab_right", true),
                preferences.getInt("database.entry.tab_order", 0));
        mDatabaseFloatingButton.setPositionListener((right, fraction) ->
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                        .putBoolean("database.entry.right", right)
                        .putFloat("database.entry.y", fraction)
                        .putBoolean("database.entry.below_tab_docked", mDatabaseFloatingButton.isBelowTabDocked()).apply());
        mDatabaseFloatingButton.setOnClickListener(view -> showDatabaseSidebar());
        mFileTreeFloatingButton.restorePosition(preferences.getBoolean("file_tree.entry.right", false),
                preferences.getFloat("file_tree.entry.y", .5f));
        mFileTreeFloatingButton.restoreTabBarPlacement(preferences.getBoolean("file_tree.entry.tab_right", false),
                preferences.getInt("file_tree.entry.tab_order", 0));
        mFileTreeFloatingButton.restoreToolbarDocked(preferences.getBoolean("file_tree.entry.toolbar_docked", false));
        mFileTreeFloatingButton.setPositionListener((right, fraction) ->
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                        .putBoolean("file_tree.entry.right", right)
                        .putFloat("file_tree.entry.y", fraction)
                        .putBoolean("file_tree.entry.below_tab_docked", mFileTreeFloatingButton.isBelowTabDocked()).apply());
        mGitFloatingButton.restorePosition(preferences.getBoolean("git.entry.right", false),
                preferences.getFloat("git.entry.y", .72f));
        mGitFloatingButton.restoreTabBarPlacement(preferences.getBoolean("git.entry.tab_right", false),
                preferences.getInt("git.entry.tab_order", 0));
        // 先恢复既有入口；第三个已保存的停靠位不会顶掉它们。
        // Restore existing entries first; a third saved dock never displaces them.
        if (!mFileTreeFloatingButton.isToolbarDocked())
            mFileTreeFloatingButton.restoreTabBarDocked(preferences.getBoolean("file_tree.entry.tab_bar",
                    preferences.getBoolean("file_tree.entry.toolbar", false)));
        mDatabaseFloatingButton.restoreTabBarDocked(preferences.getBoolean("database.entry.tab_bar",
                preferences.getBoolean("database.entry.toolbar", false)));
        mGitFloatingButton.restoreTabBarDocked(preferences.getBoolean("git.entry.tab_bar", false));
        mFileTreeFloatingButton.restoreBelowTabDocked(preferences.getBoolean("file_tree.entry.below_tab_docked", false));
        mDatabaseFloatingButton.restoreBelowTabDocked(preferences.getBoolean("database.entry.below_tab_docked", false));
        mGitFloatingButton.restoreBelowTabDocked(preferences.getBoolean("git.entry.below_tab_docked", false));
        mGitFloatingButton.setPositionListener((right, fraction) ->
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                        .putBoolean("git.entry.right", right)
                        .putFloat("git.entry.y", fraction)
                        .putBoolean("git.entry.below_tab_docked", mGitFloatingButton.isBelowTabDocked()).apply());
        mGitFloatingButton.setOnClickListener(view -> toggleGitSidebar());
        DatabaseFloatingButton.DockListener docking = docked -> {
            saveTabEntryDocking();
            syncTabEntryInsets(true);
            syncToolbarEntryInsets(true);
            syncDatabaseEntryBounds();
        };
        mDatabaseFloatingButton.setDockListener(docking);
        mFileTreeFloatingButton.setDockListener(docking);
        mGitFloatingButton.setDockListener(docking);
        mDatabaseFloatingButton.setPreviewListener(reserved -> syncTabEntryInsets(!mUpdatingEntryBounds));
        mFileTreeFloatingButton.setPreviewListener(reserved -> {
            syncTabEntryInsets(!mUpdatingEntryBounds);
            syncToolbarEntryInsets(!mUpdatingEntryBounds);
        });
        mGitFloatingButton.setPreviewListener(reserved -> syncTabEntryInsets(!mUpdatingEntryBounds));
        mFileTreeFloatingButton.setOnClickListener(view -> toggleSidebar());
        if (preferences.getBoolean("git.entry.tab_bar", false) != mGitFloatingButton.isTabBarDocked())
            saveTabEntryDocking();
    }

    /**
     * 停靠、换边或重排之后，三个入口一起保存。
     * Store all three entries together after docking, side changes or reordering.
     */
    private void saveTabEntryDocking() {
        if (mDatabaseFloatingButton == null || mFileTreeFloatingButton == null || mGitFloatingButton == null) return;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putBoolean("database.entry.tab_bar", mDatabaseFloatingButton.isTabBarDocked())
                .putBoolean("database.entry.below_tab_docked", mDatabaseFloatingButton.isBelowTabDocked())
                .putBoolean("database.entry.tab_right", mDatabaseFloatingButton.isTabBarRight())
                .putInt("database.entry.tab_order", mDatabaseFloatingButton.getTabBarOrder())
                .putBoolean("file_tree.entry.tab_bar", mFileTreeFloatingButton.isTabBarDocked())
                .putBoolean("file_tree.entry.below_tab_docked", mFileTreeFloatingButton.isBelowTabDocked())
                .putBoolean("file_tree.entry.toolbar_docked", mFileTreeFloatingButton.isToolbarDocked())
                .putBoolean("file_tree.entry.tab_right", mFileTreeFloatingButton.isTabBarRight())
                .putInt("file_tree.entry.tab_order", mFileTreeFloatingButton.getTabBarOrder())
                .putBoolean("git.entry.tab_bar", mGitFloatingButton.isTabBarDocked())
                .putBoolean("git.entry.below_tab_docked", mGitFloatingButton.isBelowTabDocked())
                .putBoolean("git.entry.tab_right", mGitFloatingButton.isTabBarRight())
                .putInt("git.entry.tab_order", mGitFloatingButton.getTabBarOrder()).apply();
    }

    /**
     * 文件入口在工具栏左侧有专用槽位；所有入口都能用其下方的标签栏。
     * The file entry has a toolbar-left slot; all entries can use the tab bar below it.
     */
    private void syncDatabaseEntryBounds() {
        if (mDatabaseEntryLayer == null || mDatabaseEntryArea == null || mRootView == null || mToolbar == null || mTabBar == null) return;
        mUpdatingEntryBounds = true;
        try {
            int[] root = new int[2], body = new int[2], toolbar = new int[2], tabs = new int[2];
            mRootView.getLocationInWindow(root);
            mDatabaseEntryArea.getLocationInWindow(body);
            mToolbar.getLocationInWindow(toolbar);
            mTabBar.getLocationInWindow(tabs);
            int left = toolbar[0] - root[0], top = toolbar[1] - root[1];
            int bodyTop = body[1] - root[1];
            int width = mToolbar.getWidth();
            int bodyHeight = floatingEntryHeight(root[1], bodyTop, mDatabaseEntryArea.getHeight());
            int height = Math.max(0, bodyTop + bodyHeight - top);
            boolean paired = mDatabaseWorkspace != null;
            int entryCount = paired ? 3 : 2;
            int bodyCapacity = Math.min(2, Math.max(0, width / dp(40)))
                    * Math.max(0, bodyHeight / dp(48));
            boolean available = mProjectRoot != null
                    && width >= dp(40) && bodyHeight >= dp(48)
                    && bodyCapacity >= entryCount;
            if (mDatabaseFloatingButton != null) mDatabaseFloatingButton.setVisibility(paired ? View.VISIBLE : View.GONE);
            mDatabaseEntryLayer.setVisibility(available ? View.VISIBLE : View.GONE);
            syncTabEntryInsets();
            syncToolbarEntryInsets(false);
            if (!available) return;
            android.widget.FrameLayout.LayoutParams params =
                    (android.widget.FrameLayout.LayoutParams)mDatabaseEntryLayer.getLayoutParams();
            if (params.width != width || params.height != height
                    || params.leftMargin != left || params.topMargin != top) {
                params.width = width; params.height = height;
                params.leftMargin = left; params.topMargin = top;
                mDatabaseEntryLayer.setLayoutParams(params);
            }
            boolean tabBarAvailable = floatingTabBarAvailable();
            int tabTop = tabs[1] - toolbar[1];
            int tabHeight = mTabBar.getHeight();
            if (mFileTreeFloatingButton != null) {
                int buttonHeight = mFileTreeFloatingButton.getHeight() > 0 ? mFileTreeFloatingButton.getHeight() : dp(48);
                int buttonWidth = mFileTreeFloatingButton.getWidth() > 0 ? mFileTreeFloatingButton.getWidth() : dp(40);
                mFileTreeFloatingButton.setDockingBounds(bodyTop - top, mToolbar.getHeight(), tabTop + tabHeight,
                        dp(3), width - dp(4) - buttonWidth,
                        tabTop + (tabHeight - buttonHeight) * .5f, tabBarAvailable);
                mFileTreeFloatingButton.setToolbarDockingBounds(0, 0, dp(48), mToolbar.getHeight(),
                        dp(4), (mToolbar.getHeight() - buttonHeight) * .5f, width >= dp(168));
            }
            if (mDatabaseFloatingButton != null) {
                int buttonWidth = mDatabaseFloatingButton.getWidth() > 0 ? mDatabaseFloatingButton.getWidth() : dp(40);
                int buttonHeight = mDatabaseFloatingButton.getHeight() > 0 ? mDatabaseFloatingButton.getHeight() : dp(48);
                mDatabaseFloatingButton.setDockingBounds(bodyTop - top, 0, tabTop + tabHeight,
                        dp(3), width - dp(4) - buttonWidth,
                        tabTop + (tabHeight - buttonHeight) * .5f, tabBarAvailable && paired);
            }
            if (mGitFloatingButton != null) {
                int buttonWidth = mGitFloatingButton.getWidth() > 0 ? mGitFloatingButton.getWidth() : dp(40);
                int buttonHeight = mGitFloatingButton.getHeight() > 0 ? mGitFloatingButton.getHeight() : dp(48);
                mGitFloatingButton.setDockingBounds(bodyTop - top, 0, tabTop + tabHeight,
                        dp(3), width - dp(4) - buttonWidth,
                        tabTop + (tabHeight - buttonHeight) * .5f, tabBarAvailable);
            }
        } finally {
            mUpdatingEntryBounds = false;
        }
    }

    private boolean floatingTabBarAvailable() {
        // 为两个入口、标签菜单和标签内容留出保守的预算。
        // Keep a conservative budget for both entries, the tabs menu and tab content.
        return mToolbar != null && mTabBar != null && mProjectRoot != null
                && mDatabaseEntryLayer != null && mDatabaseEntryLayer.getVisibility() == View.VISIBLE
                && mToolbar.getWidth() >= dp(168) && mTabBar.getHeight() > 0;
    }

    /**
     * 只在标签栏内部预留空间，与工具栏标题和操作无关。
     * Reserve space only inside the tab bar, independently of toolbar title and actions.
     */
    private void syncTabEntryInsets() {
        syncTabEntryInsets(false);
    }

    /**
     * 文件入口预览或占用槽位时，为工具栏标题预留空间。
     * Reserve toolbar title space while the file entry previews or occupies its own slot.
     */
    private void syncToolbarEntryInsets(boolean animateContents) {
        if (mToolbar == null) return;
        if (mToolbarEntryBaseLeft < 0) {
            mToolbarEntryBaseLeft = mToolbar.getContentInsetLeft();
            mToolbarEntryBaseRight = mToolbar.getContentInsetRight();
        }
        boolean reserved = mProjectRoot != null && mDatabaseEntryLayer != null
                && mDatabaseEntryLayer.getVisibility() == View.VISIBLE && mToolbar.getWidth() >= dp(168)
                && mFileTreeFloatingButton != null && mFileTreeFloatingButton.isToolbarReserved();
        int target = mToolbarEntryBaseLeft + (reserved ? dp(32) : 0);
        if (mToolbarEntryTargetInset == target) {
            if (mToolbarEntryAnimator == null) setToolbarEntryInset(target);
            return;
        }
        mToolbarEntryTargetInset = target;
        cancelToolbarEntryAnimation(false);
        final int from = mToolbar.getContentInsetLeft();
        if (animateContents && from != target && mToolbar.isLaidOut() && mToolbar.isShown()
                && !isFinishing() && !isDestroyed()) {
            final android.animation.ValueAnimator animator = android.animation.ValueAnimator.ofFloat(0f, 1f);
            mToolbarEntryAnimator = animator;
            animator.setDuration(SIDEBAR_ANIM_MS);
            animator.setInterpolator(new android.view.animation.DecelerateInterpolator());
            animator.addUpdateListener(animation -> {
                if (mToolbarEntryAnimator != animator) return;
                float progress = (Float) animation.getAnimatedValue();
                setToolbarEntryInset(Math.round(from + (target - from) * progress));
            });
            animator.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(android.animation.Animator animation) {
                    if (mToolbarEntryAnimator != animator) return;
                    mToolbarEntryAnimator = null;
                    setToolbarEntryInset(mToolbarEntryTargetInset);
                }
            });
            animator.start();
        } else setToolbarEntryInset(target);
    }

    private void setToolbarEntryInset(int left) {
        if (mToolbar != null && (mToolbar.getContentInsetLeft() != left
                || mToolbar.getContentInsetRight() != mToolbarEntryBaseRight)) {
            mToolbar.setContentInsetsAbsolute(left, mToolbarEntryBaseRight);
            mToolbar.requestLayout();
        }
    }

    private void cancelToolbarEntryAnimation(boolean settle) {
        android.animation.ValueAnimator animator = mToolbarEntryAnimator;
        mToolbarEntryAnimator = null;
        if (animator != null) {
            animator.removeAllUpdateListeners();
            animator.removeAllListeners();
            animator.cancel();
        }
        if (settle && mToolbarEntryTargetInset >= 0) setToolbarEntryInset(mToolbarEntryTargetInset);
    }

    /**
     * 只有拖入停靠位的手势才有动画；布局与恢复的几何直接取当前目标值。
     * Only a docking gesture animates; layout and restored geometry keep their current target.
     */
    private void syncTabEntryInsets(boolean animateContents) {
        if (mTabBar == null) return;
        boolean available = floatingTabBarAvailable();
        boolean files = available && mFileTreeFloatingButton != null && mFileTreeFloatingButton.isTabBarReserved();
        boolean database = available && mDatabaseWorkspace != null
                && mDatabaseFloatingButton != null && mDatabaseFloatingButton.isTabBarReserved();
        boolean git = available && mGitFloatingButton != null && mGitFloatingButton.isTabBarReserved();
        int leftCount = 0, rightCount = 0;
        if (files) {
            if (mFileTreeFloatingButton.isTabBarReservedRight()) rightCount++; else leftCount++;
        }
        if (database) {
            if (mDatabaseFloatingButton.isTabBarReservedRight()) rightCount++; else leftCount++;
        }
        if (git) {
            if (mGitFloatingButton.isTabBarReservedRight()) rightCount++; else leftCount++;
        }
        int slotStep = dp(DatabaseFloatingButton.TAB_BAR_SLOT_STEP_DP);
        int left = leftCount == 0 ? 0 : dp(3) + dp(40) + slotStep * (leftCount - 1);
        int right = rightCount == 0 ? 0 : dp(4) + dp(40) + slotStep * (rightCount - 1);
        int width = mToolbar == null ? 0 : mToolbar.getWidth(), height = mTabBar.getHeight();
        int density = getResources().getConfiguration().densityDpi;
        boolean geometryChanged = mTabEntryWidth != width || mTabEntryHeight != height
                || mTabEntryDensity != density;
        mTabEntryWidth = width;
        mTabEntryHeight = height;
        mTabEntryDensity = density;
        if (mTabEntryTargetLeft != left || mTabEntryTargetRight != right || geometryChanged) {
            mTabEntryTargetLeft = left;
            mTabEntryTargetRight = right;
            cancelTabEntryAnimation(false);
            int fromLeft = mTabBar.getPaddingLeft(), fromRight = mTabBar.getPaddingRight();
            if (animateContents && !geometryChanged && (fromLeft != left || fromRight != right)
                    && mTabBar.isLaidOut() && mTabBar.isShown() && !isFinishing() && !isDestroyed()) {
                final android.animation.ValueAnimator animator = android.animation.ValueAnimator.ofFloat(0f, 1f);
                mTabEntryAnimator = animator;
                mTabEntryProgress = 0f;
                followTabEntrySelection();
                animator.setDuration(SIDEBAR_ANIM_MS);
                animator.setInterpolator(new android.view.animation.DecelerateInterpolator());
                animator.addUpdateListener(animation -> {
                    if (mTabEntryAnimator != animator) return;
                    float progress = (Float) animation.getAnimatedValue();
                    mTabEntryProgress = progress;
                    setTabEntryInsets(Math.round(fromLeft + (left - fromLeft) * progress),
                            Math.round(fromRight + (right - fromRight) * progress));
                });
                animator.addListener(new android.animation.AnimatorListenerAdapter() {
                    @Override public void onAnimationEnd(android.animation.Animator animation) {
                        if (mTabEntryAnimator != animator) return;
                        mTabEntryAnimator = null;
                        mTabEntryProgress = 1f;
                        setTabEntryInsets(mTabEntryTargetLeft, mTabEntryTargetRight);
                    }
                });
                animator.start();
            } else setTabEntryInsets(left, right);
        } else if (mTabEntryAnimator == null) {
            setTabEntryInsets(left, right);
        }
    }

    private void setTabEntryInsets(int left, int right) {
        if (mTabBar == null) return;
        if (mTabBar.getPaddingLeft() != left || mTabBar.getPaddingRight() != right)
            mTabBar.setPadding(left, mTabBar.getPaddingTop(), right, mTabBar.getPaddingBottom());
        if (mAllTabsButton != null) {
            ViewGroup.LayoutParams params = mAllTabsButton.getLayoutParams();
            int width = dp(32) - Math.round(dp(8) * tabEntryProgress(right, dp(44)));
            if (params.width != width) {
                params.width = width;
                mAllTabsButton.setLayoutParams(params);
            }
        }
        alignAllTabsButtonToMenu();
        if (mTabRow != null && mTabPinned != null) alignTabStartToInset();
        if (mTabEntryCentering && mTabRow != null) mTabRow.invalidate();
    }

    /**
     * 入口逐步占用槽位时，相邻的内容留白按比例收缩。
     * Remove the adjacent content gutter progressively as its entry takes a slot.
     */
    private float tabEntryProgress(int reserved, int total) {
        return Math.max(0f, Math.min(1f, reserved / (float) Math.max(1, total)));
    }

    private int tabEntryContentInset(int original, int reserved, int total) {
        return Math.round(original * (1f - tabEntryProgress(reserved, total)));
    }

    private void cancelTabEntryAnimation(boolean settle) {
        if (mTabEntryCentering) cancelTabCenterAnimation();
        android.animation.ValueAnimator animator = mTabEntryAnimator;
        mTabEntryAnimator = null;
        if (animator != null) {
            animator.removeAllUpdateListeners();
            animator.removeAllListeners();
            animator.cancel();
        }
        if (settle && mTabEntryTargetLeft >= 0 && mTabEntryTargetRight >= 0)
            setTabEntryInsets(mTabEntryTargetLeft, mTabEntryTargetRight);
    }

    /**
     * 入口定位用整个窗口主体；adjustResize 与快捷栏只是裁掉它。
     * Entry positions use the full window body; adjustResize and the shortcut bar only clip them.
     */
    private int floatingEntryHeight(int rootWindowTop, int bodyTop, int visibleHeight) {
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            android.view.WindowMetrics metrics = getWindowManager().getCurrentWindowMetrics();
            android.graphics.Insets bars = metrics.getWindowInsets().getInsetsIgnoringVisibility(
                    android.view.WindowInsets.Type.systemBars() | android.view.WindowInsets.Type.displayCutout());
            return Math.max(visibleHeight, metrics.getBounds().height() - bars.bottom - rootWindowTop - bodyTop);
        }
        android.content.res.Configuration configuration = getResources().getConfiguration();
        if (mFloatingEntryConfigWidth != configuration.screenWidthDp
                || mFloatingEntryConfigHeight != configuration.screenHeightDp
                || mFloatingEntryConfigDensity != configuration.densityDpi
                || mFloatingEntryConfigOrientation != configuration.orientation) {
            mFloatingEntryConfigWidth = configuration.screenWidthDp;
            mFloatingEntryConfigHeight = configuration.screenHeightDp;
            mFloatingEntryConfigDensity = configuration.densityDpi;
            mFloatingEntryConfigOrientation = configuration.orientation;
            mFloatingEntryBottom = 0;
        }
        android.view.WindowInsets insets = android.os.Build.VERSION.SDK_INT >= 23
                ? mRootView.getRootWindowInsets() : mKeyboardInsets;
        android.graphics.Rect frame = new android.graphics.Rect();
        mRootView.getWindowVisibleDisplayFrame(frame);
        int screenHeight = getResources().getDisplayMetrics().heightPixels;
        boolean keyboard = mKeyboardWasUp
                || SoftKeyboard.isUp(screenHeight, frame.bottom, frame.top,
                        SoftKeyboard.threshold(screenHeight, dp(80)))
                || insets != null && SoftKeyboard.isUpFromIme(insets.getSystemWindowInsetBottom(), dp(80));
        if (!keyboard) mFloatingEntryBottom = Math.max(mFloatingEntryBottom, bodyTop + visibleHeight);
        else if (mFloatingEntryBottom <= 0) {
            // Configuration 描述的是可用窗口，与输入法无关，多窗口下同样成立。
            // Configuration describes the usable window, independent of IME, multi-window included.
            mFloatingEntryBottom = Math.max(bodyTop + visibleHeight,
                    Math.round(configuration.screenHeightDp * getResources().getDisplayMetrics().density));
        }
        return Math.max(visibleHeight, mFloatingEntryBottom - bodyTop);
    }

    private void attachProjectDatabaseWorkspace() {
        if (mProjectRoot == null || mDatabaseHost == null) return;
        final File project = mProjectRoot;
        final DatabaseWorkspace[] owner = new DatabaseWorkspace[1];
        android.content.SharedPreferences preferences = getSharedPreferences(PREFS,MODE_PRIVATE);
        String identity=DatabaseProjectState.identity(project);
        String legacyOwner=preferences.getString("database.legacy.owner",null);
        if(legacyOwner==null && preferences.edit().putString("database.legacy.owner",identity).commit())legacyOwner=identity;
        File legacy=!preferences.getBoolean(DatabaseProjectState.key(project,"legacy.disabled"),false)
                &&identity.equals(legacyOwner)?new File(getFilesDir(),"database/connections.properties"):null;
        owner[0] = new DatabaseWorkspace(this, mDarkTheme, project, legacy, new DatabaseWorkspace.Listener() {
            @Override public void onOpenDocument(DatabaseWorkspace.Document document) {
                if(mDatabaseWorkspace!=owner[0]||!DatabaseProjectState.same(project,mProjectRoot))return;
                openDatabaseDocument(document);
                hideDatabaseSidebar();
            }
            @Override public void onDocumentChanged(DatabaseWorkspace.Document document) {
                if(mDatabaseWorkspace!=owner[0]||!DatabaseProjectState.same(project,mProjectRoot))return;
                updateDatabaseDocumentState(document);
            }
            @Override public boolean onConsoleExecutionSaved(DatabaseWorkspace.Document document) {
                return mDatabaseWorkspace==owner[0]&&DatabaseProjectState.same(project,mProjectRoot)
                        &&mDatabaseDocuments.containsValue(document)&&persistDatabaseSession(true);
            }
            @Override public void onHideSidebar() { if(mDatabaseWorkspace==owner[0])hideDatabaseSidebar(); }
            @Override public void onCloseDocument(DatabaseWorkspace.Document document) {
                if(mDatabaseWorkspace!=owner[0]||!DatabaseProjectState.same(project,mProjectRoot))return;
                for (int i = 0; i < mTabs.size(); i++) {
                    if (mDatabaseDocuments.get(mTabs.get(i)) == document) { doCloseTab(i); break; }
                }
            }
        });
        mDatabaseWorkspace=owner[0];
        mDatabaseWorkspace.setSidebarContentWidthListener(()->{
            if(mDatabaseWorkspace==owner[0]&&mDatabaseShown)syncDatabaseBounds();
        });
        mDatabaseHost.addView(mDatabaseWorkspace.sidebar(), new android.widget.FrameLayout.LayoutParams(-1, -1));
        syncSidebarNavigationInsets();
        syncDatabaseBounds();
        syncDatabaseEntryBounds();
    }

    private void updateDatabaseDocumentState(DatabaseWorkspace.Document document) {
        for (TabModel.Tab<CodeEditorView> tab : mTabs) {
            if (mDatabaseDocuments.get(tab) != document) continue;
            boolean titleChanged = tab.title == null ? document.title != null : !tab.title.equals(document.title);
            tab.title = document.title;
            tab.dirty = document.isDirty();
            if (titleChanged) refreshTabs();
            else updateDirtyMark(tab);
            if (tab == activeTabOrNull()) refreshToolbarState();
            break;
        }
    }

    private void openDatabaseDocument(DatabaseWorkspace.Document document) {
        int at = TabModel.indexOf(mTabs, document.key);
        if (at < 0) {
            TabModel.Tab<CodeEditorView> tab = new TabModel.Tab<CodeEditorView>(document.key, document.title);
            tab.dirty = document.isDirty();
            mDatabaseDocuments.put(tab, document);
            mTabs.add(tab);
            mEditorHost.addView(document.view(), new android.widget.FrameLayout.LayoutParams(-1, -1));
            at = mTabs.size() - 1;
            refreshTabs();
        }
        if (mRestoringDatabaseTabs) {
            // 存储层异步恢复文档。保留用户当前的选中项，
            // 等所有键与最终的混合文档顺序都就绪再切换。
            // Storage restores documents asynchronously. Keep the user's current selection
            // until all keys and the final mixed-document ordering are ready.
            document.view().setVisibility(at == mActiveTab ? View.VISIBLE : View.GONE);
            return;
        }
        activateTab(at);
        if (!mRestoringSession) centerTab(mTabs.get(at));
    }

    private void releaseTab(TabModel.Tab<CodeEditorView> tab) {
        forgetOpenedFile(tab);
        DatabaseWorkspace.Document document = mDatabaseDocuments.remove(tab);
        if (document != null) {
            mEditorHost.removeView(document.view());
            document.close();
        } else if (tab.payload != null) {
            mEditorHost.removeView(tab.payload);
            mLiveErrorsReady.remove(tab.payload);
            mJavaDiags.remove(tab.payload);
            tab.payload.disposeBackgroundWork();
        }
    }

    private void detachProjectDatabaseWorkspace() {
        ++mTabSessionRestoreGeneration;mRestoringDatabaseTabs=false;
        DatabaseWorkspace previous=mDatabaseWorkspace;mDatabaseWorkspace=null;
        syncDatabaseEntryBounds();
        if(mDatabaseShown)hideDatabaseSidebar();
        if(mDatabaseHost!=null){mDatabaseHost.animate().cancel();mDatabaseHost.animate().withEndAction(null);
            mDatabaseHost.setVisibility(View.GONE);mDatabaseHost.setTranslationX(0);mDatabaseHost.removeAllViews();}
        for(int i=mTabs.size()-1;i>=0;i--){
            TabModel.Tab<CodeEditorView> tab=mTabs.get(i);
            if(!mDatabaseDocuments.containsKey(tab))continue;
            releaseTab(tab);mTabs.remove(i);
            if(tab.path!=null&&tab.path.equals(mPinnedTab))mPinnedTab=null;
        }
        if(previous!=null)previous.close();
        mActiveTab=mTabs.isEmpty()?-1:Math.min(Math.max(0,mActiveTab),mTabs.size()-1);
        refreshTabs();syncSidebarResizeHandles();
    }

    private void requestDatabaseProjectClose(Runnable approved) {
        final DatabaseWorkspace workspace=mDatabaseWorkspace;final File root=mProjectRoot;
        if(workspace==null){approved.run();return;}
        workspace.requestCloseAll(()->{if(mDatabaseWorkspace==workspace&&DatabaseProjectState.same(root,mProjectRoot))approved.run();});
    }

    /**
     * 在当前入口的对侧打开，不改变编辑区几何。
     * Open opposite the current entry without changing editor geometry.
     */
    private void showDatabaseSidebar() {
        if (mDatabaseShown || mProjectRoot==null || mDatabaseWorkspace==null) return;
        hideSidebar();
        hideGitSidebar();
        mDatabaseFromRight = sidebarFromRight(mDatabaseFloatingButton, "database.entry.right", true);
        mDatabaseWorkspace.setFromRight(mDatabaseFromRight);
        setSidebarSide(mDatabaseHost, mDatabaseFromRight);
        syncSidebarOverlayBounds();
        syncDatabaseBounds();
        mDatabaseShown = true;
        mDatabaseHost.animate().cancel();
        mDatabaseHost.animate().withEndAction(null);
        mDatabaseHost.setVisibility(View.VISIBLE);
        mDatabaseHost.setTranslationX(mDatabaseFromRight ? mDatabaseWidth : -mDatabaseWidth);
        mScrim.bringToFront();
        mDatabaseHost.bringToFront();
        syncSidebarResizeHandles();
        animateSidebarScrim(true);
        mDatabaseHost.animate().translationX(0f).setDuration(SIDEBAR_ANIM_MS)
                .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
    }

    private void hideDatabaseSidebar() {
        if (!mDatabaseShown) return;
        mDatabaseShown = false;
        syncSidebarResizeHandles();
        mDatabaseHost.animate().cancel();
        mDatabaseHost.animate().withEndAction(null);
        mDatabaseHost.animate().translationX(mDatabaseFromRight ? mDatabaseWidth : -mDatabaseWidth).setDuration(SIDEBAR_ANIM_MS - 30)
                .setInterpolator(new android.view.animation.DecelerateInterpolator())
                .withEndAction(() -> {
                    if (mDatabaseShown) return;
                    mDatabaseHost.setVisibility(View.GONE);
                    mDatabaseHost.setTranslationX(0f);
                }).start();
        animateSidebarScrim(false);
    }

    private void syncDatabaseBounds() {
        if (mDatabaseHost == null || mRootView == null) return;
        int viewport = mRootView.getWidth(), height = mRootView.getHeight();
        if (viewport <= 0 || height <= 0) return;
        float density = getResources().getDisplayMetrics().density;
        int content=mDatabaseWorkspace==null?0:mDatabaseWorkspace.sidebarContentWidthPx();
        mDatabaseWidth = mDatabaseWidthRatio > 0
                ? SidebarGeometry.widthFromPermille(mDatabaseWidthRatio, viewport, density, content)
                : SidebarGeometry.minimumWidthPx(viewport, density, content);
        android.widget.FrameLayout.LayoutParams params =
                (android.widget.FrameLayout.LayoutParams)mDatabaseHost.getLayoutParams();
        if (params.width != mDatabaseWidth) { params.width = mDatabaseWidth; mDatabaseHost.setLayoutParams(params); }
        updateSidebarOverlayBounds(mDatabaseHost, 0, height);
        syncSidebarResizeHandles();
    }

    private void showGitSidebar() {
        if (mGitShown || mGitHost == null || mGitHostDestroyed) return;
        GitWorkspace workspace = gitWorkspace();
        if (workspace.view().getParent() != mGitHost) {
            mGitHost.removeAllViews();
            mGitHost.addView(workspace.view(), new android.widget.FrameLayout.LayoutParams(-1, -1));
        }
        workspace.show();
    }

    private void hideGitSidebar() {
        if (mGitWorkspace != null && mGitWorkspace.isVisible()) mGitWorkspace.hide();
    }

    private void toggleGitSidebar() {
        if (mGitShown) hideGitSidebar(); else showGitSidebar();
    }

    /**
     * Git 与各抽屉共用按入口侧决定的边缘和遮罩。
     * Git shares the drawers' entry-relative edge and scrim.
     */
    private void onGitVisibilityChanged(boolean shown) {
        if (mGitHost == null) return;
        if (shown) {
            hideSidebar();
            hideDatabaseSidebar();
            mGitFromRight = sidebarFromRight(mGitFloatingButton, "git.entry.right", false);
            if (mGitWorkspace != null) mGitWorkspace.setFromRight(mGitFromRight);
            setSidebarSide(mGitHost, mGitFromRight);
            mGitShown = true;
            syncSidebarOverlayBounds();
            syncGitBounds();
            mGitHost.animate().cancel();
            mGitHost.animate().withEndAction(null);
            mGitHost.setVisibility(View.VISIBLE);
            mGitHost.setTranslationX(mGitFromRight ? mGitWidth : -mGitWidth);
            mScrim.bringToFront();
            mGitHost.bringToFront();
            syncSidebarResizeHandles();
            animateSidebarScrim(true);
            mGitHost.animate().translationX(0f).setDuration(SIDEBAR_ANIM_MS)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
        } else {
            mGitShown = false;
            syncSidebarResizeHandles();
            mGitHost.animate().cancel();
            mGitHost.animate().withEndAction(null);
            if (mGitHostDestroyed || isFinishing() || isDestroyed()) {
                mGitHost.setVisibility(View.GONE);
                mGitHost.setTranslationX(0f);
                if (mGitWorkspace != null) mGitWorkspace.finishHide();
            } else {
                mGitHost.animate().translationX(mGitFromRight ? mGitWidth : -mGitWidth).setDuration(SIDEBAR_ANIM_MS - 30)
                        .setInterpolator(new android.view.animation.DecelerateInterpolator())
                        .withEndAction(() -> {
                            if (mGitShown) return;
                            mGitHost.setVisibility(View.GONE);
                            mGitHost.setTranslationX(0f);
                            if (mGitWorkspace != null) mGitWorkspace.finishHide();
                        }).start();
            }
            animateSidebarScrim(false);
        }
    }

    private void syncGitBounds() {
        if (mGitHost == null || mRootView == null) return;
        int viewport = mRootView.getWidth(), height = mRootView.getHeight();
        if (viewport <= 0 || height <= 0) return;
        float ratio = mGitWidthRatio > 0 ? Math.min(1000, mGitWidthRatio) / 1000f
                : SidebarGeometry.DEFAULT_RATIO;
        mGitWidth = clampGitWidthPx(Math.round(viewport * ratio), viewport);
        android.widget.FrameLayout.LayoutParams params =
                (android.widget.FrameLayout.LayoutParams) mGitHost.getLayoutParams();
        if (params.width != mGitWidth) { params.width = mGitWidth; mGitHost.setLayoutParams(params); }
        updateSidebarOverlayBounds(mGitHost, 0, height);
        syncSidebarResizeHandles();
    }

    /**
     * Git 的四个完整标签优先于通常给编辑区留的宽度。
     * Four complete Git labels take priority over the usual editor reserve.
     */
    private int clampGitWidthPx(int width, int viewport) {
        int content = mGitWorkspace == null ? dp(240) : mGitWorkspace.minimumWidthPx();
        int minimum = Math.min(Math.max(0, viewport), Math.max(0, content));
        int maximum = Math.max(minimum, SidebarGeometry.maximumWidthPx(viewport,
                getResources().getDisplayMetrics().density));
        return Math.max(minimum, Math.min(maximum, width));
    }

    /**
     * 两个浮层共用一个遮罩；过期的收起动画不得隐藏刚打开的页面。
     * Both overlays share one scrim; stale close animations must not hide a newly opened panel.
     */
    private void animateSidebarScrim(boolean shown) {
        mScrim.animate().cancel();
        mScrim.animate().withEndAction(null);
        if (shown) {
            if (mScrim.getVisibility() != View.VISIBLE) mScrim.setAlpha(0f);
            mScrim.setVisibility(View.VISIBLE);
            mScrim.animate().alpha(1f).setDuration(SIDEBAR_ANIM_MS)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
        } else if (!mSidebarShown && !mDatabaseShown && !mGitShown) {
            mScrim.animate().alpha(0f).setDuration(SIDEBAR_ANIM_MS - 30)
                    .withEndAction(() -> {
                        if (!mSidebarShown && !mDatabaseShown && !mGitShown) mScrim.setVisibility(View.GONE);
                    }).start();
        }
    }

    private void dismissSidebarOverlay() {
        if (mGitShown) hideGitSidebar();
        else if (mDatabaseShown) hideDatabaseSidebar(); else hideSidebar();
    }

    private void saveDatabaseSession() { persistDatabaseSession(false); }

    private boolean persistDatabaseSession(boolean synchronous) {
        if(mDatabaseWorkspace==null||mProjectRoot==null)return false;
        if(mRestoringDatabaseTabs)return !synchronous;
        // 配置加载失败不得抹掉上一次健康的会话。
        // A failed configuration load must not erase the last healthy session.
        if(mDatabaseWorkspace.hasStorageLoadFailure())return mDatabaseDocuments.isEmpty();
        try {
            EditorSession database=new EditorSession();
            for(TabModel.Tab<CodeEditorView> tab:mTabs)if(tab.path!=null)database.tabs.add(tab.path);
            database.pinned=DatabaseDocumentKey.isDatabase(mPinnedTab)?mPinnedTab:null;
            TabModel.Tab<CodeEditorView> active=activeTabOrNull();
            database.active=active==null?null:active.path;
            android.content.SharedPreferences.Editor editor=getSharedPreferences(PREFS,MODE_PRIVATE).edit()
                    .putString(DatabaseProjectState.key(mProjectRoot,"tabs"),database.toJson())
                    .putString(DatabaseProjectState.key(mProjectRoot,"consoles"),mDatabaseWorkspace.saveConsoleSession());
            if(synchronous)return editor.commit();
            editor.apply();return true;
        } catch(RuntimeException failure) {return false;}
    }

    private void restoreDatabaseSession(Bundle state) {
        if(mDatabaseWorkspace==null||mProjectRoot==null)return;
        final DatabaseWorkspace workspace=mDatabaseWorkspace;
        final File project=mProjectRoot;
        final long restoreGeneration = ++mTabSessionRestoreGeneration;
        mRestoringDatabaseTabs = true;
        android.content.SharedPreferences preferences=getSharedPreferences(PREFS,MODE_PRIVATE);
        String tabsKey=DatabaseProjectState.key(project,"tabs"),consolesKey=DatabaseProjectState.key(project,"consoles");
        if(!preferences.getBoolean(DatabaseProjectState.key(project,"legacy.disabled"),false)
                &&!preferences.contains(tabsKey)&&DatabaseProjectState.identity(project).equals(preferences.getString("database.legacy.owner",null))){
            preferences.edit().putString(tabsKey,preferences.getString("database.tabs",null))
                    .putString(consolesKey,preferences.getString("database.console.contexts",null)).commit();
        }
        workspace.restoreConsoleSession(preferences.getString(consolesKey,null));
        if(state!=null&&DatabaseProjectState.identity(project).equals(state.getString("database.workspace.project")))workspace.restoreState(state);
        EditorSession saved = EditorSession.parse(preferences.getString(tabsKey,null));
        java.util.List<String> keys = new java.util.ArrayList<String>();
        for (String key : saved.tabs) if (DatabaseDocumentKey.isDatabase(key)) keys.add(key);
        workspace.restoreDocumentKeys(keys, () -> {
            if(mDatabaseWorkspace!=workspace||!DatabaseProjectState.same(project,mProjectRoot))return;
            mRestoringDatabaseTabs = false;
            if (isFinishing() || isDestroyed()) return;
            boolean restoreSelection = restoreGeneration == mTabSessionRestoreGeneration;
            java.util.List<TabModel.Tab<CodeEditorView>> ordered = new java.util.ArrayList<TabModel.Tab<CodeEditorView>>();
            for (String key : saved.tabs) {
                int at = TabModel.indexOf(mTabs, key);
                if (at >= 0 && !ordered.contains(mTabs.get(at))) ordered.add(mTabs.get(at));
            }
            for (TabModel.Tab<CodeEditorView> tab : mTabs) if (!ordered.contains(tab)) ordered.add(tab);
            TabModel.Tab<CodeEditorView> current = activeTabOrNull();
            mTabs.clear(); mTabs.addAll(ordered);
            if (saved.pinned != null && TabModel.indexOf(mTabs, saved.pinned) >= 0) mPinnedTab = saved.pinned;
            int at = restoreSelection || current == null ? TabModel.indexOf(mTabs, saved.active) : -1;
            if (at < 0) at = TabModel.indexOfIdentity(mTabs, current);
            if (at < 0 && !mTabs.isEmpty()) at = 0;
            refreshTabs();
            if (at >= 0) {
                activateTab(at, !restoreSelection);
                // 刷新/激活会取消先前文件会话的居中请求。
                // 只为最终选中的身份登记一次，等它的真实布局完成后居中。
                // refresh/activation cancel the earlier file-session centering request.
                // Arm it once for the final selected identity and wait for its real layout.
                if (restoreSelection) centerTab(mTabs.get(at));
            }
        });
    }

    private void cancelSessionTabRestoreCenter() {
        if (!mRestoringDatabaseTabs) return;
        ++mTabSessionRestoreGeneration;
        cancelTabCenterAnimation();
    }

    // 标签 / 文件树 / 保存
    // Tabs, file tree and saving.

    /**
     * 设置类变更的统一出口(设置是全局的: 改一处要落到所有已打开标签, 否则切标签就"变回旧设置")
     * Single outlet for settings changes: settings are global, so one change must reach every open
     * tab, otherwise a tab switch brings the old setting back.
     */
    private interface EditorSetting {
        void apply(CodeEditorView e);
    }

    /**
     * 设置变更要落到所有已打开标签 + 设置来源(否则无文件时改的设置会丢)
     * A settings change must reach every open tab plus the settings source, otherwise a change made
     * with no file open is lost.
     */
    private void eachEditor(EditorSetting s) {
        for (int i = 0; i < mTabs.size(); i++) {
            CodeEditorView v = mTabs.get(i).payload;
            if (v != null) s.apply(v);
        }
        if (mSettingsSource != null && (mActiveTab < 0 || mActiveTab >= mTabs.size() || mTabs.get(mActiveTab) == null
                || mTabs.get(mActiveTab).payload != mSettingsSource)) {
            s.apply(mSettingsSource);
        }
    }

    /**
     * 被关闭的最后一个标签可继续提供设置值，但其后台任务必须已经停止。
     * The last closed tab still supplies settings values, but its background work must be stopped.
     */
    private void retainSettingsSource(CodeEditorView editor) {
        if (editor == null || editor == mSettingsSource) return;
        if (mSettingsSource != null) mSettingsSource.disposeBackgroundWork();
        mSettingsSource = editor;
    }

    /**
     * 读设置时的取值来源: 有打开文件用当前编辑器, 否则用设置载体
     * Source of settings reads: the current editor with a file open, else the settings carrier.
     */
    private CodeEditorView settings() {
        return (mEditor != null) ? mEditor : mSettingsSource;
    }

    /**
     * 编辑区空态: 没有打开文件时显示占位(见 layout/editor_empty.xml)
     * Editor empty state: a placeholder shown when no file is open (see layout/editor_empty.xml).
     */
    /**
     * 编辑区空态: 没有标签时显示, 文案分两种状态 ——
     * 还没打开项目 = "当前未打开项目"; 项目打开了但没打开文件 = "未打开文件"。
     * Editor empty state: shown when no tab is open, with two texts. No project yet shows
     * "no project open"; a project without an open file shows "no file open".
     */
    private void updateEmptyState() {
        if (mEmptyView == null) return;
        mEmptyView.setVisibility(mTabs.isEmpty() ? View.VISIBLE : View.GONE);
        boolean hasProject = (mProjectRoot != null);
        TextView title = (TextView) findViewById(R.id.editor_empty_title);
        TextView hint = (TextView) findViewById(R.id.editor_empty_hint);
        if (title != null) {
            title.setText(hasProject ? R.string.editor_empty_title : R.string.empty_no_project_title);
        }
        if (hint != null) {
            hint.setText(hasProject ? R.string.editor_empty_hint : R.string.empty_no_project_hint);
        }
        refreshFindMatches();
    }

    /**
     * 需要"有打开文件"的操作守卫: 没有就给提示而不是静默无反应
     * Guard for actions that need an open file: with none, show a hint instead of staying silent.
     */
    private boolean requireEditor() {
        if (mEditor != null) return true;
        AppToast.show(this, R.string.toast_no_open_file, AppToast.LENGTH_SHORT);
        return false;
    }

    /**
     * 编辑器实例的唯一创建点: 共享设置与回调一次挂全。
     * 新标签的设置从当前活着的编辑器复制(设置只有一份真值来源, 不在 Activity 里再存一套默认值),
     * 语言与诊断则按该文件自己的扩展名单独决定。
     * The only place an editor instance is created: shared settings and callbacks are attached in
     * one pass. A new tab copies its settings from the editor that is alive (settings have one
     * source of truth; the Activity keeps no second set of defaults), while language and
     * diagnostics follow that file's own extension.
     */
    private CodeEditorView newEditor() {
        final CodeEditorView e = new CodeEditorView(this);
        if (mEditorWindowInsets != null) {
            e.setNavigationBarInset(mEditorWindowInsets.navigationBarInset());
        }
        e.setOnSmartFixListener(new CodeEditorView.OnSmartFixListener() {
            @Override public void onSmartFixRequested(CodeEditorView editor, int start, int end) {
                if (editor != mEditor) return;
                TabModel.Tab<CodeEditorView> tab = activeTabOrNull();
                if (tab == null || !"Java".equals(languageOfTab(tab))) {
                    AppToast.show(MainActivity.this, R.string.quick_fix_java_only,
                            AppToast.LENGTH_SHORT);
                    return;
                }
                requestQuickFixes(editor, tab.path, start, end, null);
            }
        });
        e.setOnSymbolNavigationListener(new CodeEditorView.OnSymbolNavigationListener() {
            public void onGoToDefinition(CodeEditorView editor, int start, int end) {
                requestSymbolNavigation(editor, start, end, true);
            }
            public void onFindUsages(CodeEditorView editor, int start, int end) {
                requestSymbolNavigation(editor, start, end, false);
            }
        });
        // 折叠状态属于会话: 用户一折就立刻落盘(装机/被系统杀这类没有 onPause 的退出路径也能恢复)
        // Fold state belongs to the session: a fold is written to disk at once, so even an exit
        // path without onPause (a reinstall, or the system killing the process) can restore it.
        e.setOnFoldChangedListener(new CodeEditorView.OnFoldChangedListener() {
            @Override public void onFoldChanged() {
                saveSession();
            }
        });
        e.setOnTextChangedListener(new CodeEditorView.OnTextChangedListener() {
            @Override public void onTextChanged() {
                markDirty(e);
                onEditorSourceChanged(e);
                if (mEditor == e) {
                    // 撤销/重做可用性跟着文本状态走
                    // Undo and redo availability follows the text state.
                    refreshToolbarState();
                    if (mSearchEditor == e && mFindWrap != null
                            && mFindWrap.getVisibility() == View.VISIBLE) {
                        updateFindSummary(e.getSearchMatchCount(), e.getSearchError());
                    } else {
                        refreshFindMatches();
                    }
                }
            }
        });
        e.setOnDiagnosticsChangedListener(new CodeEditorView.OnDiagnosticsChangedListener() {
            @Override public void onDiagnosticsChanged() {
                if (!e.hasCurrentDiagnostics()) mLiveErrorsReady.remove(e);
                refreshProjectErrorUi();
            }
        });
        e.setOnDiagnosticsStateChangedListener(new CodeEditorView.OnDiagnosticsStateChangedListener() {
            @Override public void onDiagnosticsStateChanged(CodeEditorView.DiagnosticsState state,
                    String failure) {
                if (state == CodeEditorView.DiagnosticsState.COMPLETE && e.hasCurrentDiagnostics())
                    mLiveErrorsReady.put(e, Long.valueOf(mProjectSources.revision()));
                else mLiveErrorsReady.remove(e);
                refreshProjectErrorUi();
            }
        });
        e.setOnCursorChangeListener(new CodeEditorView.OnCursorChangeListener() {
            @Override public void onCursorChanged(int line, int column) {
                if (mEditor == e) {
                    refreshToolbarState();
                }
            }
        });
        CodeEditorView cur = (mActiveTab >= 0 && mActiveTab < mTabs.size())
                ? mTabs.get(mActiveTab).payload : mSettingsSource;
        if (cur == null) cur = mSettingsSource;
        if (cur != null && cur != e) copySettings(cur, e);
        e.setMethodUsageAnalysisEnabled(getSharedPreferences(PREFS, MODE_PRIVATE)
                .getBoolean("set_method_usage_analysis", true));
        e.setUnusedMemberHighlightEnabled(getSharedPreferences(PREFS, MODE_PRIVATE)
                .getBoolean("set_unused_member_highlight", true));
        return e;
    }

    private volatile long mSymbolNavigationGeneration;
    private java.util.concurrent.Future<?> mSymbolNavigationFuture;
    private android.app.AlertDialog mSymbolNavigationDialog;
    private ProjectErrorsDialog mSymbolUsagesDialog;

    private void cancelSymbolNavigation() {
        ++mSymbolNavigationGeneration;
        if (mSymbolNavigationFuture != null) mSymbolNavigationFuture.cancel(true);
        mSymbolNavigationFuture = null;
        mQuickFixExecutor.purge();
        if (mSymbolNavigationDialog != null) mSymbolNavigationDialog.dismiss();
        mSymbolNavigationDialog = null;
        if (mSymbolUsagesDialog != null) mSymbolUsagesDialog.dismissImmediately();
        mSymbolUsagesDialog = null;
    }

    private void requestSymbolNavigation(final CodeEditorView editor, final int start,
            final int end, final boolean definitions) {
        final TabModel.Tab<CodeEditorView> tab = activeTabOrNull();
        if (tab == null || tab.payload != editor) return;
        cancelSymbolNavigation();
        final String active = tab.path == null ? "<current>" : tab.path;
        final java.util.Map<String,String> buffers = new java.util.LinkedHashMap<String,String>();
        for (TabModel.Tab<CodeEditorView> t : mTabs)
            if (t.payload != null && t.path != null) buffers.put(t.path, t.payload.getText());
        buffers.put(active, editor.getText());
        final File sourceDir = projectSourceDir();
        final String[] roots = editor.getCompletionRoots();
        final long generation = mSymbolNavigationGeneration;
        final EcjCompletionCore.Cancel cancel = new EcjCompletionCore.Cancel() {
            public boolean isCancelled() {
                return generation != mSymbolNavigationGeneration || Thread.currentThread().isInterrupted();
            }
        };
        View content = android.view.LayoutInflater.from(this).inflate(R.layout.dialog_symbol_search, null);
        ((TextView) content.findViewById(R.id.symbol_search_label)).setTextColor(getResources().getColor(
                mDarkTheme ? R.color.settings_title_dark : R.color.settings_title));
        ((android.widget.ProgressBar) content.findViewById(R.id.symbol_search_progress))
                .setIndeterminateTintList(android.content.res.ColorStateList.valueOf(getResources().getColor(
                        mDarkTheme ? R.color.quick_fix_accent_dark : R.color.accent)));
        final android.app.AlertDialog progress = dialogBuilder()
                .setTitle(definitions ? R.string.selection_action_definition : R.string.selection_action_usages)
                .setView(content)
                .setNegativeButton(R.string.action_cancel, new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int which) { cancelSymbolNavigation(); }
                }).create();
        mSymbolNavigationDialog = progress;
        progress.setCanceledOnTouchOutside(false);
        progress.setOnCancelListener(new android.content.DialogInterface.OnCancelListener() {
            public void onCancel(android.content.DialogInterface d) { cancelSymbolNavigation(); }
        });
        progress.show();
        mSymbolNavigationFuture = mQuickFixExecutor.submit(new Runnable() {
            public void run() {
                java.util.List<com.jide.app.lang.ecj.SymbolNavigation.Location> locations;
                boolean failed = false;
                try {
                    collectNavigationSources(sourceDir, buffers, cancel);
                    if (cancel.isCancelled()) return;
                    locations = com.jide.app.lang.ecj.SymbolNavigation.find(buffers, active, start, end,
                            roots, definitions, cancel);
                } catch (Exception failure) {
                    locations = java.util.Collections.emptyList(); failed = true;
                }
                if (cancel.isCancelled()) return;
                final java.util.List<com.jide.app.lang.ecj.SymbolNavigation.Location> found = locations;
                final boolean searchFailed = failed;
                runOnUiThread(new Runnable() {
                    public void run() {
                        if (generation != mSymbolNavigationGeneration) return;
                        mSymbolNavigationDialog = null;
                        mSymbolNavigationFuture = null;
                        progress.dismiss();
                        if (isFinishing() || editor != mEditor
                                || !buffers.get(active).equals(editor.getText())) return;
                        if (found.isEmpty()) {
                            AppToast.show(MainActivity.this, searchFailed ? R.string.symbol_search_failed
                                    : definitions ? R.string.symbol_no_source : R.string.symbol_usages_empty,
                                    AppToast.LENGTH_SHORT); return;
                        }
                        if (definitions && found.size() == 1) {
                            navigateSymbol(found.get(0), buffers, active, editor); return;
                        }
                        if (!definitions) {
                            showSymbolUsages(found, buffers, active, editor);
                            return;
                        }
                        final SymbolNavigationAdapter resultAdapter =
                                new SymbolNavigationAdapter(MainActivity.this,
                                        found, buffers, mDarkTheme);
                        dialogBuilder().setTitle(definitions ? R.string.selection_action_definition
                                : R.string.selection_action_usages)
                                .setAdapter(resultAdapter,
                                new android.content.DialogInterface.OnClickListener() {
                            public void onClick(android.content.DialogInterface d,int which) {
                                com.jide.app.lang.ecj.SymbolNavigation.Location selected =
                                        resultAdapter.getLocation(which);
                                if (selected != null) navigateSymbol(selected, buffers, active, editor);
                            }
                        }).setNegativeButton(R.string.action_cancel,null).show();
                    }
                });
            }
        });
    }

    /**
     * 用法结果与项目错误共用底部弹层的紧凑/展开布局和拖动吸附。
     * Usage results reuse the project error bottom sheet: compact and expanded layouts, plus drag
     * snapping.
     */
    private void showSymbolUsages(java.util.List<com.jide.app.lang.ecj.SymbolNavigation.Location> found,
            final java.util.Map<String,String> buffers, final String active, final CodeEditorView editor) {
        final ProjectErrorsDialog dialog = new ProjectErrorsDialog(this, mDarkTheme,
                R.string.symbol_usages_expand, R.string.symbol_usages_collapse);
        mSymbolUsagesDialog = dialog;
        dialog.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
            @Override public void onDismiss(android.content.DialogInterface dismissed) {
                if (mSymbolUsagesDialog == dialog) mSymbolUsagesDialog = null;
            }
        });
        dialog.findViewById(R.id.project_errors_panel).setBackgroundResource(mDarkTheme
                ? R.drawable.bg_symbol_usages_sheet_dark : R.drawable.bg_symbol_usages_sheet);
        int accent = getResources().getColor(mDarkTheme
                ? R.color.symbol_usages_accent_dark : R.color.symbol_usages_accent);
        View grip = dialog.findViewById(R.id.project_errors_grip);
        grip.setBackgroundTintList(android.content.res.ColorStateList.valueOf(accent));
        TextView title = (TextView) dialog.findViewById(R.id.project_errors_title);
        title.setText(getString(R.string.symbol_usages_title, found.size()));
        title.setTextColor(accent);
        TextView empty = (TextView) dialog.findViewById(R.id.project_errors_empty);
        empty.setText(R.string.symbol_usages_empty);
        empty.setVisibility(View.GONE);
        final ListView list = (ListView) dialog.findViewById(R.id.project_errors_list);
        final SymbolNavigationAdapter resultAdapter = new SymbolNavigationAdapter(this,
                found, buffers, mDarkTheme, active,
                mProjectRoot == null ? null : mProjectRoot.getAbsolutePath());
        list.setAdapter(resultAdapter);
        list.setVisibility(View.VISIBLE);
        list.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            @Override public void onItemClick(android.widget.AdapterView<?> parent, View row,
                    int which, long id) {
                com.jide.app.lang.ecj.SymbolNavigation.Location selected = resultAdapter.getLocation(which);
                if (selected == null) return;
                dialog.dismiss();
                navigateSymbol(selected, buffers, active, editor);
            }
        });
        dialog.setCompactListHeight(compactListHeight(list, resultAdapter));
        list.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int left, int top, int right, int bottom,
                    int oldLeft, int oldTop, int oldRight, int oldBottom) {
                if (right > left && right - left != oldRight - oldLeft) {
                    dialog.setCompactListHeight(compactListHeight(list, resultAdapter));
                }
            }
        });
        dialog.show();
    }

    private static void collectNavigationSources(File dir, java.util.Map<String,String> buffers,
            EcjCompletionCore.Cancel cancel) {
        if(dir==null || !dir.isDirectory() || cancel.isCancelled()) return;
        File[] files=dir.listFiles(); if(files==null)return;
        for(File f:files) {
            if (cancel.isCancelled()) return;
            if(f.isDirectory()) collectNavigationSources(f,buffers,cancel);
            else if(f.getName().endsWith(".java") && !buffers.containsKey(f.getAbsolutePath())) {
                try {buffers.put(f.getAbsolutePath(),ProjectFiles.readText(f));}
                catch(java.io.IOException ignored) { }
            }
        }
    }

    private static int[] sourceLineColumn(String text,int offset) {
        int line=0,col=0;
        for(int i=0;text!=null && i<Math.min(offset,text.length());i++) {
            if(text.charAt(i)=='\n'){line++;col=0;}else col++;
        }
        return new int[]{line,col};
    }

    private void navigateSymbol(com.jide.app.lang.ecj.SymbolNavigation.Location loc,
            java.util.Map<String,String> sources,String active,CodeEditorView editor) {
        if(!loc.path.equals("<current>")) openFile(new File(loc.path));
        CodeEditorView target=loc.path.equals("<current>") ? editor : mEditor;
        if(target==null || !sources.get(loc.path).equals(target.getText())) return;
        String source = sources.get(loc.path);
        int targetOffset = symbolEndOffset(source, loc.offset);
        int[] lc=sourceLineColumn(source,targetOffset);
        target.revealSourcePosition(lc[0],lc[1]); target.requestFocus();
    }

    /**
     * 将导航光标放在目标标识符末尾，而不是名字首字符之前。
     * Place the navigation caret after the target identifier, not before its first character.
     */
    private static int symbolEndOffset(String source, int offset) {
        return com.jide.app.lang.ecj.SymbolNavigation.symbolEndOffset(source, offset);
    }

    /**
     * 把"活着的编辑器"上的设置复制到新标签(新增设置项只需在这里补一行)
     * Copy the settings of the live editor into a new tab; a new setting needs one more line here.
     */
    private void copySettings(CodeEditorView from, CodeEditorView to) {
        to.setTextSizePx(from.getTextSizePx());
        to.setThemeKind(from.getThemeKind());
        to.setLanguage(from.getLanguage());
        to.setGutterPinned(from.isGutterPinned());
        to.setUseTabs(from.isUseTabs());
        to.setTabSize(from.getCodeStyle().getTabSize());
        to.getCodeStyle().setJdtOptions(from.getCodeStyle().getJdtOptions());
        to.setFoldingEnabled(from.isFoldingEnabled());
        to.setBlockGuidesEnabled(from.isBlockGuidesEnabled());
        to.setBlockGuideMinLines(from.getBlockGuideMinLines());
        to.setMethodUsageAnalysisEnabled(from.isMethodUsageAnalysisEnabled());
        to.setUnusedMemberHighlightEnabled(from.isUnusedMemberHighlightEnabled());
        to.setDiagonalScroll(from.isDiagonalScroll());
        to.setScrollInertiaPercent(from.getScrollInertiaPercent());
        to.setSystemScrollInertia(from.isSystemScrollInertia());
        to.setScrollDeceleration(from.getScrollDeceleration());
        to.setParameterInfoEnabled(from.isParameterInfoEnabled());
        to.setCompletionEnabled(from.isCompletionEnabled());
        to.setInlineCompletionConfig(from.getInlineCompletionConfig());
        to.setCompletionFixedWidth(from.isCompletionFixedWidth());
        to.setSmartCompletion(from.isSmartCompletion());
        to.setOfficialJavaCompletion(from.isOfficialJavaCompletion());
        to.setCompletionCaseSensitive(from.isCompletionCaseSensitive());
        to.setCompletionMatchMode(from.getCompletionMatchMode());
        to.setCompletionAutoImport(from.isCompletionAutoImport());
        to.setCompletionEnterConfirms(from.isCompletionEnterConfirms());
        to.setClasspathRoots(from.getClasspathRoots());
        to.setCompletionRoots(from.getCompletionRoots());
    }

    /**
     * 新建标签并激活(已打开同一文件时由 {@link #openFile} 走复用路径)
     * Create a tab and activate it; when the same file is already open, {@link #openFile} takes the
     * reuse path.
     */
    private void addTab(File file, String title, OpenedFileRefresh.Snapshot disk) {
        addTab(file, title, disk == null ? null : disk.text,
                file == null ? null : new OpenedFileRefresh.State(file.getAbsolutePath(), disk), false, null);
    }

    private void addTab(File file, String title, String text, OpenedFileRefresh.State diskState,
                        boolean dirty, EditorResumeState.History history) {
        CodeEditorView v = newEditor();
        // 选定激活标签之后再挂分析
        // Attach analysis only after choosing the active tab.
        v.setAnalysisPaused(true);
        if (text != null) v.setText(text);
        TabModel.Tab<CodeEditorView> t = new TabModel.Tab<CodeEditorView>(
                file == null ? null : file.getAbsolutePath(), title);
        t.payload = v;
        t.dirty = dirty;
        if (diskState != null) mOpenedFileStates.put(t, diskState);
        // 语言按扩展名(未知扩展名 -> 纯文本); 诊断只在 Java 语言下挂
        // Language follows the extension (unknown means plain text); diagnostics attach only when
        // the language is Java.
        String lang = (file != null) ? TabModel.languageOf(file.getAbsolutePath()) : LANGS[mLangIdx];
        v.setLanguageByName(lang);
        mTabs.add(t);
        syncProjectSources(false);
        applyDiagnosticsTo(v, lang);
        if (history != null) v.restoreUndoHistory(history);
        mEditorHost.addView(v, new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // 先定选中态(它还找得到别的胶囊, 新标签还没有)
        // Set the selection first: it still finds the other chips, while the new tab has none yet.
        activateTab(mTabs.size() - 1);
        // 同步结构，只给新增标签创建胶囊。
        // Sync the structure and create a chip only for the new tab.
        refreshTabs();
        if (!mRestoringSession) centerTab(t);
        scheduleProjectErrorScan(250);
    }

    /**
     * 按语言决定这一标签挂不挂 ECJ 诊断(与"纠错"开关一致)
     * Decide by language whether this tab carries ECJ diagnostics, per the diagnostics switch.
     */
    private void applyDiagnosticsTo(CodeEditorView v, String lang) {
        applyDiagnosticsTo(v, lang, false);
    }

    private void applyDiagnosticsTo(CodeEditorView v, String lang, boolean retainSyntax) {
        boolean on = mDiagnosticsOn && "Java".equals(lang);
        String filePath = null;
        for (TabModel.Tab<CodeEditorView> tab : mTabs)
            if (tab.payload == v) { filePath = tab.path; break; }
        v.setCompletionProject("Java".equals(lang) ? filePath : null,
                "Java".equals(lang) ? mProjectSources : null);
        if (!on) {
            mJavaDiags.remove(v);
            v.setAnalysisProviders(null, null);
            return;
        }
        EcjDiagnosticsProvider provider = mJavaDiags.get(v);
        if (provider == null) {
            provider = new EcjDiagnosticsProvider(DiagnosticColors.ERROR,
                    ProjectClasspathSettings.roots(ToolchainJars.core(this), ToolchainJars.stubs(this),
                            projectLibJars(), projectSourcePath()), filePath, mProjectSources);
            mJavaDiags.put(v, provider);
        }
        if (retainSyntax) v.setAnalysisProviders(provider, provider, true);
        else v.setAnalysisProviders(provider, provider);
    }

    /**
     * 类路径根: 平台类 + 编译期桩 + 项目 lib 目录里的 jar(由 jide.json 配置)
     * Classpath roots: platform classes, compile-time stubs and the jars in the project lib
     * directory configured by jide.json.
     */
    private void applyClasspathRoots() {
        final String[] roots = ProjectClasspathSettings.roots(ToolchainJars.core(this), ToolchainJars.stubs(this),
                projectLibJars(), projectSourcePath());
        // 补全在后台解析，并按代际丢弃过期结果；包含源码根才能提示项目内其它文件的成员。
        // Completion resolves in the background and drops stale results by generation; the source
        // root is included so members of other files in the project are suggested.
        final String[] completionRoots = ProjectClasspathSettings.completionRoots(
                ToolchainJars.core(this), ToolchainJars.stubs(this),
                projectLibJars(), projectSourcePath());
        // 类路径变了，重新绑定每个文件的提供器。
        // The classpath changed, so every file's provider is bound again.
        mJavaDiags.clear();
        eachEditor(new EditorSetting() {
            @Override public void apply(CodeEditorView e) {
                e.setClasspathRoots(roots);
                e.setCompletionRoots(completionRoots);
            }
        });
    }

    /**
     * 项目源码目录路径(诊断/补全的源码根; 没项目就是 null)
     * Project source directory path: the source root of diagnostics and completion. It is null
     * when no project is open.
     */
    private String projectSourcePath() {
        File src = projectSourceDir();
        return (src == null) ? null : src.getAbsolutePath();
    }

    /**
     * 标签对应的文件(未命名标签返回 null)
     * The file behind a tab; an unnamed tab returns null.
     */
    private File fileOfTab(TabModel.Tab<CodeEditorView> t) {
        return (t == null || t.payload == null || t.path == null) ? null : new File(t.path);
    }

    private void applyFileTreeSettings() {
        if (mTreePanel == null) return;
        android.content.SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        mTreePanel.setSourceRoot(projectSourceDir());
        mTreePanel.setJavaSourceLevel(EcjOptions.projectJdk());
        int size = Math.max(1, Math.min(16, prefs.getInt("set_tab_size", 4)));
        StringBuilder spaces = new StringBuilder();
        for (int i = 0; i < size; i++) spaces.append(' ');
        mTreePanel.setJavaIndent(prefs.getBoolean("set_use_tabs", false) ? "\t" : spaces.toString());
        mTreePanel.setSortMode(prefs.getInt(FileTreeOrder.PREF_SORT_MODE, FileTreeOrder.SORT_NAME));
    }

    /**
     * 符号分析只读快照；提交前再核对缓冲区，保存版与未保存版分别改名。
     * Symbol analysis reads a snapshot; buffers are rechecked before committing, because the saved
     * and the unsaved versions are renamed separately.
     */
    private void requestJavaRename(final File before, final String fullName,
            boolean updateSymbols, final FileTreePanel.RenameCallback callback) {
        if (mRenameInProgress || gitWorktreeBusy()) {
            callback.onFailure(getString(R.string.java_rename_busy));
            return;
        }
        cancelOpenedFileRefresh();
        if (!updateSymbols) {
            File after = ProjectFiles.rename(before, fullName);
            if (after == null) {
                callback.onFailure(getString(R.string.err_rename));
                refreshOpenedFiles();
            }
            else callback.onSuccess(after);
            return;
        }
        final File sourceRoot = projectSourceDir();
        final String oldPath = ProjectSourceModel.normalizePath(before.getAbsolutePath());
        final File after = new File(before.getParentFile(), fullName);
        final String newPath = ProjectSourceModel.normalizePath(after.getAbsolutePath());
        final java.util.Map<String, String> buffers = javaRenameBuffers(sourceRoot, oldPath);
        final java.util.Map<String, TabModel.Tab<CodeEditorView>> originalTabs =
                new java.util.LinkedHashMap<String, TabModel.Tab<CodeEditorView>>();
        final java.util.Map<TabModel.Tab<CodeEditorView>, Boolean> dirty =
                new java.util.IdentityHashMap<TabModel.Tab<CodeEditorView>, Boolean>();
        for (TabModel.Tab<CodeEditorView> tab : mTabs) {
            if (tab.payload == null) continue;
            String path = ProjectSourceModel.normalizePath(tab.path);
            if (buffers.containsKey(path)) {
                originalTabs.put(path, tab);
                dirty.put(tab, tab.dirty);
            }
        }
        final String[] roots = ProjectClasspathSettings.roots(ToolchainJars.core(this),
                ToolchainJars.stubs(this), projectLibJars(), projectSourcePath());
        final long generation = ++mRenameGeneration;
        final long projectGeneration = mProjectOperationGeneration;
        final int jdk = EcjOptions.projectJdk();
        mRenameInProgress = true;
        final EcjCompletionCore.Cancel cancel = new EcjCompletionCore.Cancel() {
            @Override public boolean isCancelled() {
                return Thread.currentThread().isInterrupted() || callback.isCancelled()
                        || generation != mRenameGeneration || projectGeneration != mProjectOperationGeneration;
            }
        };
        mRenameExecutor.execute(new Runnable() {
            @Override public void run() {
                try {
                    final java.util.Map<String, byte[]> disk = JavaRenameFiles.snapshot(sourceRoot, before);
                    final java.util.Map<String, String> saved = JavaRenameFiles.sources(disk);
                    java.util.Map<String, String> overlay = new java.util.LinkedHashMap<String, String>(saved);
                    overlay.putAll(buffers);
                    final JavaTypeRename.Plan plan = JavaTypeRename.plan(overlay, oldPath, newPath, roots, cancel);
                    if (!plan.isReady()) throw new java.io.IOException(plan.error);
                    final JavaTypeRename.Plan diskPlan = overlay.equals(saved) ? plan
                            : JavaTypeRename.plan(saved, oldPath, newPath, roots, cancel);
                    if (!diskPlan.isReady()) throw new java.io.IOException(diskPlan.error);
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (cancel.isCancelled() || isFinishing() || isDestroyed()
                                    || projectGeneration != mProjectOperationGeneration
                                    || jdk != EcjOptions.projectJdk()
                                    || !buffers.equals(javaRenameBuffers(sourceRoot, oldPath))
                                    || !javaRenameTabsCurrent(originalTabs)) {
                                finishJavaRename(callback, getString(R.string.java_rename_changed));
                                return;
                            }
                            final java.util.Map<CodeEditorView, Boolean> readOnly =
                                    new java.util.IdentityHashMap<CodeEditorView, Boolean>();
                            for (java.util.Map.Entry<String, String> entry : plan.changes.entrySet()) {
                                TabModel.Tab<CodeEditorView> tab = originalTabs.get(entry.getKey());
                                if (tab != null && tab.payload.isReadOnly()) {
                                    finishJavaRename(callback, getString(R.string.java_rename_read_only));
                                    return;
                                }
                            }
                            // 磁盘提交期间，各编辑器保持各自的工作副本快照不变。
                            // During the disk commit, editors keep their working-copy snapshot.
                            for (TabModel.Tab<CodeEditorView> tab : mTabs) {
                                if (tab.payload == null) continue;
                                readOnly.put(tab.payload, tab.payload.isReadOnly());
                                tab.payload.setReadOnly(true);
                                if (dirty.containsKey(tab)) dirty.put(tab, tab.dirty);
                            }
                            mRenameCommitting = true;
                            callback.onCommitStarted();
                            mRenameExecutor.execute(new Runnable() {
                                @Override public void run() {
                                    String failure = null;
                                    try {
                                        java.util.Map<String, byte[]> current = JavaRenameFiles.snapshot(sourceRoot, before);
                                        if (!JavaRenameFiles.matchesSnapshot(disk, current))
                                            throw new java.io.IOException(getString(R.string.java_rename_changed));
                                        JavaRenameFiles.apply(disk, diskPlan.changes, oldPath, after.getAbsolutePath(),
                                                new JavaRenameFiles.Cancel() {
                                                    @Override public boolean isCancelled() {
                                                        return cancel.isCancelled();
                                                    }
                                                });
                                    } catch (Exception ex) {
                                        failure = ex.getMessage();
                                        if (failure == null) failure = ex.toString();
                                    }
                                    final String error = failure;
                                    runOnUiThread(new Runnable() {
                                        @Override public void run() {
                                            for (java.util.Map.Entry<CodeEditorView, Boolean> entry : readOnly.entrySet())
                                                entry.getKey().setReadOnly(entry.getValue());
                                            if (error != null) {
                                                finishJavaRename(callback, error);
                                                return;
                                            }
                                            java.util.List<TabModel.Tab<CodeEditorView>> applied =
                                                    new java.util.ArrayList<TabModel.Tab<CodeEditorView>>();
                                            String bufferError = null;
                                            for (java.util.Map.Entry<String, String> entry : plan.changes.entrySet()) {
                                                TabModel.Tab<CodeEditorView> tab = originalTabs.get(entry.getKey());
                                                if (tab != null && TabModel.indexOfIdentity(mTabs, tab) >= 0
                                                        && !buffers.get(entry.getKey()).equals(tab.payload.getText())) {
                                                    bufferError = getString(R.string.java_rename_changed);
                                                    break;
                                                }
                                            }
                                            for (java.util.Map.Entry<String, String> entry : plan.changes.entrySet()) {
                                                if (bufferError != null) break;
                                                TabModel.Tab<CodeEditorView> tab = originalTabs.get(entry.getKey());
                                                if (tab == null || TabModel.indexOfIdentity(mTabs, tab) < 0) continue;
                                                if (!tab.payload.applyQuickFix(buffers.get(entry.getKey()), entry.getValue(),
                                                        tab.payload.getCursorOffset())) {
                                                    bufferError = getString(R.string.java_rename_changed);
                                                    break;
                                                }
                                                applied.add(tab);
                                                String savedText = diskPlan.changes.containsKey(entry.getKey())
                                                        ? diskPlan.changes.get(entry.getKey()) : saved.get(entry.getKey());
                                                tab.dirty = Boolean.TRUE.equals(dirty.get(tab))
                                                        || !entry.getValue().equals(savedText);
                                                updateDirtyMark(tab);
                                            }
                                            if (bufferError != null) {
                                                rollbackJavaRename(disk, diskPlan, plan, buffers, applied,
                                                        dirty, readOnly, callback, bufferError);
                                                return;
                                            }
                                            updateJavaRenameBaselines(originalTabs, disk, diskPlan);
                                            if (mEditor != null) mEditor.requestFocus();
                                            callback.onSuccess(after);
                                        }
                                    });
                                }
                            });
                        }
                    });
                } catch (Exception ex) {
                    final String message = ex.getMessage() == null ? ex.toString() : ex.getMessage();
                    runOnUiThread(new Runnable() {
                        @Override public void run() { finishJavaRename(callback, message); }
                    });
                }
            }
        });
    }

    private void finishJavaRename(FileTreePanel.RenameCallback callback, String error) {
        mRenameInProgress = false;
        mRenameCommitting = false;
        callback.onFailure(error);
        refreshOpenedFiles();
    }

    private boolean javaRenameTabsCurrent(java.util.Map<String, TabModel.Tab<CodeEditorView>> tabs) {
        for (java.util.Map.Entry<String, TabModel.Tab<CodeEditorView>> entry : tabs.entrySet()) {
            TabModel.Tab<CodeEditorView> tab = entry.getValue();
            if (TabModel.indexOfIdentity(mTabs, tab) < 0
                    || !entry.getKey().equals(ProjectSourceModel.normalizePath(tab.path))) return false;
        }
        return true;
    }

    /**
     * 以事务实际写入的字节为准，未保存的覆盖内容单独保留。
     * Match the transaction's actual written bytes, preserving unsaved overlays separately.
     */
    private void updateJavaRenameBaselines(
            java.util.Map<String, TabModel.Tab<CodeEditorView>> tabs,
            java.util.Map<String, byte[]> disk, JavaTypeRename.Plan diskPlan) {
        for (java.util.Map.Entry<String, TabModel.Tab<CodeEditorView>> entry : tabs.entrySet()) {
            TabModel.Tab<CodeEditorView> tab = entry.getValue();
            OpenedFileRefresh.State state = mOpenedFileStates.get(tab);
            byte[] original = disk.get(entry.getKey());
            if (state == null || original == null || TabModel.indexOfIdentity(mTabs, tab) < 0) continue;
            String changed = diskPlan.changes.get(entry.getKey());
            state.saved(tab.path, changed == null ? OpenedFileRefresh.bytes(original)
                    : OpenedFileRefresh.written(changed));
        }
    }

    /**
     * 磁盘已提交后若缓冲区拒绝，必须先回滚磁盘改动再报告失败。
     * A buffer rejection after disk commit must reverse the disk edit before reporting failure.
     */
    private void rollbackJavaRename(final java.util.Map<String, byte[]> disk,
            final JavaTypeRename.Plan diskPlan, final JavaTypeRename.Plan bufferPlan,
            final java.util.Map<String, String> buffers,
            final java.util.List<TabModel.Tab<CodeEditorView>> applied,
            final java.util.Map<TabModel.Tab<CodeEditorView>, Boolean> dirty,
            final java.util.Map<CodeEditorView, Boolean> readOnly,
            final FileTreePanel.RenameCallback callback, final String message) {
        for (CodeEditorView editor : readOnly.keySet()) editor.setReadOnly(true);
        mRenameExecutor.execute(new Runnable() {
            @Override public void run() {
                String failure = message;
                try {
                    java.util.Map<String, byte[]> committed = new java.util.LinkedHashMap<String, byte[]>();
                    java.util.Map<String, byte[]> restore = new java.util.LinkedHashMap<String, byte[]>();
                    for (java.util.Map.Entry<String, byte[]> entry : disk.entrySet()) {
                        String path = entry.getKey().equals(diskPlan.oldPath) ? diskPlan.newPath : entry.getKey();
                        String changed = diskPlan.changes.get(entry.getKey());
                        committed.put(path, changed == null ? entry.getValue()
                                : changed.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                        if (changed != null) restore.put(path, entry.getValue());
                    }
                    JavaRenameFiles.applyBytes(committed, restore, diskPlan.newPath, diskPlan.oldPath, null);
                } catch (Exception ex) {
                    failure += "\n" + getString(R.string.java_rename_rollback_failed,
                            ex.getMessage() == null ? ex.toString() : ex.getMessage());
                }
                final String error = failure;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        String bufferError = error;
                        for (java.util.Map.Entry<CodeEditorView, Boolean> entry : readOnly.entrySet())
                            entry.getKey().setReadOnly(entry.getValue());
                        for (TabModel.Tab<CodeEditorView> tab : applied) {
                            String path = ProjectSourceModel.normalizePath(tab.path);
                            boolean restored = tab.payload.applyQuickFix(bufferPlan.changes.get(path), buffers.get(path),
                                    tab.payload.getCursorOffset());
                            tab.dirty = Boolean.TRUE.equals(dirty.get(tab)) || !restored || !message.equals(error);
                            if (!restored) bufferError += "\n" + getString(R.string.java_rename_buffer_restore_failed,
                                    tab.title);
                            updateDirtyMark(tab);
                        }
                        if (!message.equals(error)) {
                            for (TabModel.Tab<CodeEditorView> tab : mTabs) {
                                if (bufferPlan.changes.containsKey(ProjectSourceModel.normalizePath(tab.path))) {
                                    tab.dirty = true;
                                    updateDirtyMark(tab);
                                }
                            }
                            mTreePanel.refresh();
                        }
                        syncProjectSources(true);
                        scheduleProjectErrorScan(150);
                        if (mEditor != null) mEditor.requestFocus();
                        finishJavaRename(callback, bufferError);
                    }
                });
            }
        });
    }

    private java.util.Map<String, String> javaRenameBuffers(File sourceRoot, String targetPath) {
        java.util.Map<String, String> sources = new java.util.LinkedHashMap<String, String>();
        String root = sourceRoot == null ? null : ProjectSourceModel.normalizePath(sourceRoot.getAbsolutePath());
        for (TabModel.Tab<CodeEditorView> tab : mTabs) {
            if (tab.payload == null) continue;
            String path = ProjectSourceModel.normalizePath(tab.path);
            if ("java".equals(TabModel.extensionOf(path))
                    && (TabModel.isAtOrBelow(path, root) || targetPath.equals(path)))
                sources.put(path, tab.payload.getText());
        }
        return sources;
    }

    /**
     * 文件树改名后，已打开文件和目录下的子文件都必须继续指向新路径。
     * After a rename in the tree, opened files and files below a renamed directory must still
     * point at the new path.
     */
    private void handleTreeRename(File before, File after) {
        String oldPath = before.getAbsolutePath();
        String newPath = after.getAbsolutePath();
        boolean changed = false;
        for (int i = 0; i < mTabs.size(); i++) {
            TabModel.Tab<CodeEditorView> t = mTabs.get(i);
            if (t.payload == null || !TabModel.renameTab(t, oldPath, newPath)) continue;
            OpenedFileRefresh.State state = mOpenedFileStates.get(t);
            if (state != null) state.moved(t.path);
            String lang = TabModel.languageOf(t.path);
            t.payload.setLanguageByName(lang);
            mJavaDiags.remove(t.payload);
            applyDiagnosticsTo(t.payload, lang);
            changed = true;
        }
        mPinnedTab = TabModel.pathAfterRename(mPinnedTab, oldPath, newPath);
        syncProjectSources(true);
        if (changed) {
            refreshTabs();
            saveSession();
            scheduleProjectErrorScan(150);
        }
    }

    /**
     * 删除磁盘项同时关闭对应标签（包含被删目录下已打开的文件）。
     * Deleting a disk entry closes its tabs, including files opened inside a deleted directory.
     */
    private void handleTreeDelete(File file) {
        String deletedPath = file.getAbsolutePath();
        cancelQuickFixRequest();
        TabModel.Tab<CodeEditorView> previous = activeTabOrNull();
        TabModel.DeletedTabs<CodeEditorView> closed =
                TabModel.closeDeleted(mTabs, deletedPath, mActiveTab);
        for (TabModel.Tab<CodeEditorView> tab : closed.removed) {
            forgetOpenedFile(tab);
            mEditorHost.removeView(tab.payload);
            mLiveErrorsReady.remove(tab.payload);
            mJavaDiags.remove(tab.payload);
            tab.payload.disposeBackgroundWork();
        }
        if (TabModel.isAtOrBelow(mPinnedTab, deletedPath)) mPinnedTab = null;
        mActiveTab = closed.activeIndex;
        syncProjectSources(true);
        if (!closed.removed.isEmpty()) {
            refreshTabs();
            if (mActiveTab >= 0) activateTab(mActiveTab);
            else {
                if (previous != null) retainSettingsSource(previous.payload);
                mEditor = null;
                refreshToolbarState();
                updateEmptyState();
                mTreePanel.select(null);
            }
            saveSession();
            scheduleProjectErrorScan(150);
        }
    }

    /**
     * 激活第 index 个标签(所有标签视图都挂在宿主里, 只切可见性:
     * 不 detach/attach, 状态与监听器不受影响)
     * Activate tab number index. All tab views stay in the host and only visibility changes:
     * nothing is detached or attached, so state and listeners are untouched.
     */
    private void activateTab(int index) {
        activateTab(index, false);
    }

    private void activateTab(int index, boolean preserveTabReturn) {
        if (index < 0 || index >= mTabs.size()) return;
        if (index != mActiveTab && mActiveTab >= 0 && mActiveTab < mTabs.size()) {
            DatabaseWorkspace.Document previous = mDatabaseDocuments.get(mTabs.get(mActiveTab));
            if (previous != null && !previous.finishCellEditing()) return;
        }
        if (index != mActiveTab || mEditor != mTabs.get(index).payload) closeFindPanel();
        EditText searchFocus = focusedSearchInput();
        if (!preserveTabReturn && mTabScroll != null) mTabScroll.cancelReturn();
        cancelTabCenterAnimation();
        syncProjectSources(false);
        mActiveTab = index;
        for (int i = 0; i < mTabs.size(); i++) {
            TabModel.Tab<CodeEditorView> tab = mTabs.get(i);
            if (tab.payload != null) {
                tab.payload.setVisibility(i == index ? View.VISIBLE : View.GONE);
                tab.payload.setAnalysisPaused(mRestoringSession || i != index);
            } else {
                DatabaseWorkspace.Document document = mDatabaseDocuments.get(tab);
                if (document != null) document.view().setVisibility(i == index ? View.VISIBLE : View.GONE);
            }
        }
        mEditor = mTabs.get(index).payload;
        if (mEditor != null && searchFocus == null) mEditor.requestFocus();
        if (mEditor == null) {
            closeFindPanel();
            DatabaseWorkspace.Document document = mDatabaseDocuments.get(mTabs.get(index));
            if (document != null) document.activate();
        }
        applyKeyboardState(mKeyboardWasUp);
        // 撤销/重做跟着当前编辑器: 每个标签各有自己的撤销栈, 不刷新的话图标启用态(和禁用置灰)
        // 会停留在上一个标签的样子
        // Undo and redo follow the current editor: each tab has its own undo stack, and without a
        // refresh the enabled (and greyed) icons would keep the previous tab's state.
        refreshToolbarState();
        // 原地换选中态: 不重建标签栏(重建会闪一下, 并冲掉滚动区位置)
        // Change the selection in place; a rebuild would flash and reset the scroll position.
        updateTabSelection();
        updateEmptyState();
        // 标签切换要同步文件树选中
        // A tab switch syncs the file tree selection.
        File active = fileOfTab(mTabs.get(index));
        mTreePanel.select(active);
        refreshProjectErrorUi();
    }

    /**
     * 按 Tab 身份同步结构：复用现有胶囊，只删除关闭项或移动必要的视图。
     * Sync the structure by tab identity: reuse existing chips, and only remove closed ones or move
     * the views that need it.
     */
    private void refreshTabs() {
        cancelTabCenterAnimation();
        updateTabPrefixes();
        removeClosedTabChips(mTabRow);
        removeClosedTabChips(mTabPinned);
        android.widget.ImageButton allTabs = (android.widget.ImageButton) findViewById(R.id.tab_all_button);
        IconButtonStyle.apply(allTabs, mDarkTheme);
        if (allTabs.getDrawable() != null) allTabs.getDrawable().setTint(getResources().getColor(
                mDarkTheme ? R.color.icon_dark : R.color.icon_light));
        if (mTabBarGap != null) {
            mTabBarGap.setVisibility(mTabs.isEmpty() ? View.GONE : View.VISIBLE);
        }
        findViewById(R.id.tab_strip).setVisibility(mTabs.isEmpty() ? View.GONE : View.VISIBLE);
        int rowPosition = 0, pinnedPosition = 0;
        for (int i = 0; i < mTabs.size(); i++) {
            final TabModel.Tab<CodeEditorView> t = mTabs.get(i);
            boolean active = i == mActiveTab;
            boolean pinned = t.path != null && t.path.equals(mPinnedTab);
            ViewGroup host = pinned ? mTabPinned : mTabRow;
            int position = pinned ? pinnedPosition++ : rowPosition++;
            View chip = chipOf(t);
            if (chip == null) {
                chip = inflateTabChip(t, active, host);
                bindTabChipActions(chip, t);
            }
            ViewGroup oldHost = (ViewGroup) chip.getParent();
            if (oldHost != host || host.indexOfChild(chip) != position) {
                if (oldHost != null) oldHost.removeView(chip);
                ViewGroup.LayoutParams chipParams = chip.getLayoutParams();
                if (host instanceof LinearLayout && !(chipParams instanceof LinearLayout.LayoutParams)) {
                    chip.setLayoutParams(chipParams instanceof ViewGroup.MarginLayoutParams
                            ? new LinearLayout.LayoutParams((ViewGroup.MarginLayoutParams) chipParams)
                            : new LinearLayout.LayoutParams(chipParams));
                }
                host.addView(chip, position);
            }
            chip.setVisibility(View.VISIBLE);
            applyChipState(chip, t, active);
            // 同步铺色：换主题和重排都不等待 post，不会出现一帧空白胶囊。
            // Paint at once: theme changes and reordering need no post, so no chip frame is blank.
            TabChipBackground.apply(chip, mDarkTheme);
        }
        mTabPinned.setVisibility(pinnedPosition == 0 ? View.GONE : View.VISIBLE);
        mTabPinnedScroll.setVisibility(pinnedPosition == 0 ? View.GONE : View.VISIBLE);
        alignTabStartToInset();
        updatePinnedTabWidths();
        updateAllTabsButtonVisibility();
        updateAllTabsPopup();
    }

    /**
     * 在按钮占位之前，用胶囊的真实边界与整行容量做比较。
     * Compare actual capsule edges with the full row capacity before the button takes space.
     */
    private void updateAllTabsButtonVisibility() {
        if (mAllTabsButton == null || mTabRow == null || mTabPinned == null
                || !(mAllTabsButton.getParent() instanceof ViewGroup)) return;
        boolean overflow = false;
        if (!mTabs.isEmpty()) {
            ViewGroup row = (ViewGroup) mAllTabsButton.getParent();
            View scroll = findViewById(R.id.tab_scroll);
            if (scroll == null || row.getWidth() <= 0 || row.isLayoutRequested()
                    || scroll.isLayoutRequested() || mTabRow.isLayoutRequested()
                    || (mTabPinnedScroll.getVisibility() != View.GONE && mTabPinnedScroll.isLayoutRequested())
                    || (mTabPinned.getVisibility() != View.GONE && mTabPinned.isLayoutRequested())) return;
            int content = tabContentWidth(mTabRow);
            int available = row.getWidth() - row.getPaddingLeft() - row.getPaddingRight();
            if (content > 0) available -= scroll.getPaddingLeft() + scroll.getPaddingRight()
                    + tabHorizontalMargins(scroll);
            int pinned = mTabPinned.getVisibility() == View.GONE ? 0
                    : content == 0 ? tabContentWidth(mTabPinned) : tabOuterWidth(mTabPinned);
            overflow = TabScrollGeometry.overflows(available, pinned, content);
        }
        int visibility = overflow ? View.VISIBLE : View.GONE;
        if (mAllTabsButton.getVisibility() == visibility) return;
        if (!overflow) dismissAllTabs(true);
        mAllTabsButton.setVisibility(visibility);
    }

    /**
     * 按胶囊的实际边缘计算，排除末尾内边距和最后一个胶囊的外边距。
     * Count the actual capsule edge, excluding trailing padding and the final capsule's margin.
     */
    private static int tabContentWidth(ViewGroup host) {
        boolean rtl = host.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
        int end = 0;
        for (int i = 0; i < host.getChildCount(); i++) {
            View chip = host.getChildAt(i);
            if (chip.getVisibility() == View.GONE) continue;
            end = Math.max(end, rtl ? host.getWidth() - chip.getLeft() : chip.getRight());
        }
        if (end == 0) return 0;
        ViewGroup.LayoutParams params = host.getLayoutParams();
        if (params instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams margins = (ViewGroup.MarginLayoutParams) params;
            end += rtl ? margins.rightMargin : margins.leftMargin;
        }
        return Math.max(0, end);
    }

    private static int tabOuterWidth(View view) {
        return view.getMeasuredWidth() + tabHorizontalMargins(view);
    }

    private static int tabHorizontalMargins(View view) {
        ViewGroup.LayoutParams params = view.getLayoutParams();
        if (!(params instanceof ViewGroup.MarginLayoutParams)) return 0;
        ViewGroup.MarginLayoutParams margins = (ViewGroup.MarginLayoutParams) params;
        return margins.leftMargin + margins.rightMargin;
    }

    private void removeClosedTabChips(ViewGroup host) {
        for (int i = host.getChildCount() - 1; i >= 0; i--) {
            Object tag = host.getChildAt(i).getTag();
            boolean retained = false;
            for (TabModel.Tab<CodeEditorView> tab : mTabs) {
                if (tag == tab) { retained = true; break; }
            }
            if (!retained) host.removeViewAt(i);
        }
    }

    /**
     * 让第一个标签的滚动留白与标签栏顶部内缩一致。
     * Match the first tab's scrolling gutter to the strip's top inset.
     */
    private void alignTabStartToInset() {
        applyTabStartPadding(getResources().getDimensionPixelSize(R.dimen.tab_bar_content_inset));
    }

    /**
     * 把留白放在第一个内容组上，绝不放在固定条或两组上。
     * Put the gutter on the first content group, never on the fixed strip or both groups.
     */
    private void applyTabStartPadding(int padding) {
        padding = tabEntryContentInset(padding, mTabBar == null ? 0 : mTabBar.getPaddingLeft(), dp(43));
        boolean pinned = mTabPinned.getVisibility() == View.VISIBLE;
        int rowStart = pinned ? 0 : padding;
        int pinnedStart = pinned ? padding : 0;
        if (mTabRow.getPaddingStart() != rowStart) {
            mTabRow.setPaddingRelative(rowStart, mTabRow.getPaddingTop(),
                    mTabRow.getPaddingEnd(), mTabRow.getPaddingBottom());
        }
        if (mTabPinned.getPaddingStart() != pinnedStart) {
            mTabPinned.setPaddingRelative(pinnedStart, mTabPinned.getPaddingTop(),
                    mTabPinned.getPaddingEnd(), mTabPinned.getPaddingBottom());
        }
    }

    /**
     * 在标签栏内容区内放得下时，对齐到测量出的菜单中心。
     * Match the measured menu center where it fits inside the tab bar content area.
     */
    private void alignAllTabsButtonToMenu() {
        if (mToolbar == null || mTabBar == null || mAllTabsButton == null
                || !(mAllTabsButton.getParent() instanceof ViewGroup)) return;
        View menuButton = mToolbar.findViewById(R.id.action_overflow);
        ViewGroup row = (ViewGroup) mAllTabsButton.getParent();
        if (menuButton == null || menuButton.getVisibility() != View.VISIBLE
                || menuButton.getWidth() <= 0 || mTabBar.getWidth() <= 0) return;
        int[] menuLocation = new int[2], barLocation = new int[2];
        menuButton.getLocationInWindow(menuLocation);
        mTabBar.getLocationInWindow(barLocation);
        int left = mTabBar.getPaddingLeft(), reserved = mTabBar.getPaddingRight();
        int rowWidth = Math.max(0, mTabBar.getWidth() - left - reserved);
        float menuCenter = menuLocation[0] - barLocation[0] - left + menuButton.getWidth() * 0.5f;
        boolean rtl = row.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
        // 用固定条的边界，使内边距、按钮宽度和外边距进入同一套布局计算。
        // Use the fixed bar bounds so padding, button width and margin enter the same layout.
        int endMargin = alignedTabButtonEndMargin(rowWidth + (rtl ? 0 : reserved), row.getPaddingLeft(),
                row.getPaddingRight(), dp(32), menuCenter,
                rtl);
        ViewGroup.MarginLayoutParams params = (ViewGroup.MarginLayoutParams) mAllTabsButton.getLayoutParams();
        endMargin = Math.min(Math.max(0, rowWidth - row.getPaddingLeft()
                - row.getPaddingRight() - Math.max(0, params.width)), tabEntryContentInset(endMargin, reserved, dp(44)));
        if (params.getMarginEnd() == endMargin) return;
        params.setMarginEnd(endMargin);
        mAllTabsButton.setLayoutParams(params);
    }

    /**
     * menuCenter 使用父行局部坐标；极窄窗口或越界菜单夹到可用范围，避免按钮被推出边缘。
     * menuCenter uses the parent row's local coordinates; a very narrow window or an out-of-range
     * menu is clamped to the available range, so the button is never pushed past the edge.
     */
    static int alignedTabButtonEndMargin(int rowWidth, int paddingLeft, int paddingRight,
            int buttonWidth, float menuCenter, boolean rtl) {
        int maximum = Math.max(0, rowWidth - paddingLeft - paddingRight - buttonWidth);
        float margin = rtl ? menuCenter - paddingLeft - buttonWidth * 0.5f
                : rowWidth - paddingRight - menuCenter - buttonWidth * 0.5f;
        return Math.max(0, Math.min(maximum, Math.round(margin)));
    }

    /**
     * 标签移动后监听仍指向同一个 Tab，点击时再计算当前下标和置顶状态。
     * The listener still points at the same Tab after a move; the current index and pinned
     * state are computed on click.
     */
    private void bindTabChipActions(View chip, final TabModel.Tab<CodeEditorView> t) {
        chip.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                int idx = TabModel.indexOfIdentity(mTabs, t);
                if (idx < 0) return;
                boolean pinned = t.path != null && t.path.equals(mPinnedTab);
                if (idx == mActiveTab) showTabMenu(v, idx, pinned);
                else activateTab(idx);
                centerTab(t);
            }
        });
        chip.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                int idx = TabModel.indexOfIdentity(mTabs, t);
                if (idx < 0) return false;
                boolean pinned = t.path != null && t.path.equals(mPinnedTab);
                showTabMenu(v, idx, pinned, true);
                return true;
            }
        });
    }

    /**
     * 置顶标题保持自然宽度，整行放不下时才滚动。
     * Keep the pinned title at its natural width; scroll only when the row cannot fit it.
     */
    private void updatePinnedTabWidths() {
        if (mTabPinnedScroll == null || mTabPinned.getVisibility() != View.VISIBLE
                || !(mAllTabsButton.getParent() instanceof ViewGroup)) return;
        ViewGroup row = (ViewGroup) mAllTabsButton.getParent();
        int available = row.getWidth() - row.getPaddingLeft() - row.getPaddingRight();
        if (available <= 0) return;
        int unspecified = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
        mTabPinned.measure(unspecified, unspecified);
        int natural = mTabPinned.getMeasuredWidth();
        View last = mTabPinned.getChildAt(mTabPinned.getChildCount() - 1);
        int trailing = 0;
        if (last != null && last.getLayoutParams() instanceof ViewGroup.MarginLayoutParams)
            trailing = ((ViewGroup.MarginLayoutParams) last.getLayoutParams()).getMarginEnd();
        int content = tabContentWidth(mTabRow);
        int buttons = mAllTabsButton.getLayoutParams().width + tabHorizontalMargins(mAllTabsButton);
        int width = TabScrollGeometry.pinnedViewportWidth(available, natural,
                mTabPinned.getPaddingEnd() + trailing, content, buttons, dp(48));
        ViewGroup.LayoutParams params = mTabPinnedScroll.getLayoutParams();
        if (params.width == width) return;
        params.width = width;
        mTabPinnedScroll.setLayoutParams(params);
    }

    /**
     * 右侧固定的折叠箭头展开列表，选择与关闭各有独立的点击目标。
     * The fixed right-hand chevron toggles a list with separate select and close targets.
     */
    private void showAllTabs(View anchor) {
        if (mAllTabsPopup != null) {
            dismissAllTabs(false);
            return;
        }
        if (mTabs.isEmpty() || anchor == null || anchor.getVisibility() != View.VISIBLE
                || isFinishing() || isDestroyed()) return;
        final TabStripScrollView strip = mTabScroll;
        final long returnToken = strip == null ? 0L : strip.keepReturnForTabList();
        final Runnable returnEnd = new Runnable() {
            @Override public void run() {
                if (strip != null && mTabScroll == strip && !isFinishing() && !isDestroyed())
                    strip.finishReturnAfterTabList(returnToken);
            }
        };
        final TabListPopup<TabModel.Tab<CodeEditorView>> popup =
                new TabListPopup<TabModel.Tab<CodeEditorView>>(this, anchor, mDarkTheme,
                        new TabListPopup.Listener<TabModel.Tab<CodeEditorView>>() {
            @Override public void onSelect(TabModel.Tab<CodeEditorView> tab) {
                int index = TabModel.indexOfIdentity(mTabs, tab);
                if (index < 0) return;
                activateTab(index);
                centerTab(tab);
            }
            @Override public void onClose(TabModel.Tab<CodeEditorView> tab) {
                int index = TabModel.indexOfIdentity(mTabs, tab);
                if (index < 0) return;
                // 无改动的关闭留在列表里做；需要保存/放弃的询问会接管界面。
                // Keep clean closes in the list; a save/discard question takes over the UI.
                if (tab.dirty) {
                    TabMenuReturnSession returnSession = new TabMenuReturnSession(mTabScroll);
                    dismissAllTabs(false);
                    closeTab(index, returnSession);
                    returnSession.run();
                } else closeTab(index);
            }
        });
        popup.setOnDismissListener(new Runnable() {
            @Override public void run() {
                if (mAllTabsPopup != popup) return;
                mAllTabsPopup = null;
                mAllTabsReturnEnd = null;
                returnEnd.run();
                setTabListExpanded(false, true);
            }
        });
        mAllTabsPopup = popup;
        mAllTabsReturnEnd = returnEnd;
        popup.update(allTabEntries());
        if (popup.show()) setTabListExpanded(true, true);
        else dismissAllTabs(true);
    }

    private java.util.List<TabListPopup.Entry<TabModel.Tab<CodeEditorView>>> allTabEntries() {
        java.util.List<TabListPopup.Entry<TabModel.Tab<CodeEditorView>>> entries =
                new java.util.ArrayList<TabListPopup.Entry<TabModel.Tab<CodeEditorView>>>();
        for (int i = 0; i < mTabs.size(); i++) {
            TabModel.Tab<CodeEditorView> tab = mTabs.get(i);
            entries.add(new TabListPopup.Entry<TabModel.Tab<CodeEditorView>>(tab, tabDisplayTitle(tab),
                    showsTabDirtyMark(tab), tab.path != null && tab.path.equals(mPinnedTab), i == mActiveTab));
        }
        return entries;
    }

    /**
     * SQL 草稿保留关闭与恢复状态，但不加标签星号。
     * SQL drafts keep their close/recovery state without adding a tab asterisk.
     */
    private boolean showsTabDirtyMark(TabModel.Tab<CodeEditorView> tab) {
        return tab.dirty && (!mDatabaseDocuments.containsKey(tab)
                || DatabaseDocumentKey.parse(tab.path).kind != DatabaseDocumentKey.Kind.CONSOLE);
    }

    private void updateAllTabsPopup() {
        if (mAllTabsPopup == null) return;
        if (mTabs.isEmpty() || mAllTabsPopup.isDarkTheme() != mDarkTheme) {
            dismissAllTabs(true);
            return;
        }
        mAllTabsPopup.update(allTabEntries());
    }

    private void setTabListExpanded(boolean expanded, boolean animate) {
        if (mAllTabsButton == null) return;
        mAllTabsButton.animate().cancel();
        mAllTabsButton.setContentDescription(getString(expanded ? R.string.tabs_collapse : R.string.tabs_expand));
        float rotation = expanded ? 180f : 0f;
        if (animate) mAllTabsButton.animate().rotation(rotation).setDuration(160)
                .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
        else mAllTabsButton.setRotation(rotation);
    }

    private void dismissAllTabs(boolean immediate) {
        if (mAllTabsPopup == null) {
            setTabListExpanded(false, !immediate);
            return;
        }
        if (immediate) {
            TabListPopup<TabModel.Tab<CodeEditorView>> popup = mAllTabsPopup;
            Runnable returnEnd = mAllTabsReturnEnd;
            mAllTabsPopup = null;
            mAllTabsReturnEnd = null;
            popup.dispose();
            if (returnEnd != null) returnEnd.run();
            setTabListExpanded(false, false);
        } else mAllTabsPopup.dismiss();
    }

    /**
     * 布局完成后居中；首次会话恢复和点击共用可取消的布局等待与动画。
     * Center after layout completes; the first session restore and a click share one cancellable
     * layout wait and animation.
     */
    private void centerTab(final TabModel.Tab<CodeEditorView> t) {
        if (t == null) return;
        if (mTabScroll != null) mTabScroll.cancelReturn();
        if (mTabEntryAnimator != null) {
            followTabEntrySelection();
            return;
        }
        cancelTabCenterAnimation();
        final long generation = mTabCenterGeneration;
        mTabCenterLayoutListener = new android.view.ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                if (mTabCenterLayoutListener != this) return true;
                if (generation != mTabCenterGeneration || activeTabOrNull() != t
                        || isFinishing() || isDestroyed()) {
                    clearTabCenterLayoutListener();
                    return true;
                }
                View chip = chipOf(t);
                if (chip == null || chip.getParent() != mTabRow) {
                    clearTabCenterLayoutListener();
                    return true;
                }
                final android.widget.HorizontalScrollView scroll =
                        (android.widget.HorizontalScrollView) findViewById(R.id.tab_scroll);
                if (scroll == null) {
                    clearTabCenterLayoutListener();
                    return true;
                }
                if (scroll.getWidth() <= 0 || mTabRow.getWidth() <= 0 || chip.getWidth() <= 0
                        || (mTabBar != null && mTabBar.isLayoutRequested())
                        || scroll.isLayoutRequested() || mTabRow.isLayoutRequested()
                        || chip.isLayoutRequested()) return true;
                int viewport = scroll.getWidth() - scroll.getPaddingLeft() - scroll.getPaddingRight();
                if (viewport <= 0) return true;
                clearTabCenterLayoutListener();
                int target = TabScrollGeometry.centeredOffset(chip.getLeft(), chip.getRight(), viewport,
                        mTabRow.getWidth());
                scroll.fling(0);
                int start = scroll.getScrollX();
                if (start == target) return true;
                final android.animation.ValueAnimator animator =
                        android.animation.ValueAnimator.ofInt(start, target);
                mTabCenterAnimator = animator;
                animator.setDuration(220);
                animator.setInterpolator(new android.view.animation.DecelerateInterpolator());
                animator.addUpdateListener(new android.animation.ValueAnimator.AnimatorUpdateListener() {
                    @Override public void onAnimationUpdate(android.animation.ValueAnimator animation) {
                        if (mTabCenterAnimator != animator) return;
                        View currentChip = chipOf(t);
                        if (generation != mTabCenterGeneration || activeTabOrNull() != t
                                || currentChip == null || currentChip.getParent() != mTabRow
                                || isFinishing() || isDestroyed()) {
                            cancelTabCenterAnimation();
                            return;
                        }
                        scroll.scrollTo((Integer) animation.getAnimatedValue(), 0);
                    }
                });
                animator.addListener(new android.animation.AnimatorListenerAdapter() {
                    @Override public void onAnimationEnd(android.animation.Animator animation) {
                        if (mTabCenterAnimator == animator) mTabCenterAnimator = null;
                    }
                });
                animator.start();
                return true;
            }
        };
        mTabCenterObserver = mTabRow.getViewTreeObserver();
        mTabCenterObserver.addOnPreDrawListener(mTabCenterLayoutListener);
        mTabRow.invalidate();
    }

    /**
     * 每次测量布局后跟随入口自身的动画，不另起一个滚动计时。
     * Follow the entry's own animation after each measured layout, without another scroll clock.
     */
    private void followTabEntrySelection() {
        cancelTabCenterAnimation();
        final TabModel.Tab<CodeEditorView> selected = activeTabOrNull();
        final TabStripScrollView scroll = mTabScroll;
        if (selected == null || scroll == null || mTabRow == null
                || isFinishing() || isDestroyed()) return;
        View chip = chipOf(selected);
        if (chip == null || chip.getParent() != mTabRow) return;
        final int initialScroll = scroll.getScrollX();
        // 在入口下一次布局之前，把当前显示的边界与滚动位置一起记下。
        // Capture the displayed bounds with the scroll position, before the next entry layout.
        final int initialTarget = scroll.getWidth() > 0 && mTabRow.getWidth() > 0 && chip.getWidth() > 0
                ? TabScrollGeometry.centeredOffset(chip.getLeft(), chip.getRight(),
                        scroll.getWidth() - scroll.getPaddingLeft() - scroll.getPaddingRight(),
                        mTabRow.getWidth()) : -1;
        final float initialProgress = mTabEntryProgress;
        final long generation = mTabCenterGeneration;
        mTabEntryCentering = true;
        scroll.fling(0);
        mTabCenterLayoutListener = new android.view.ViewTreeObserver.OnPreDrawListener() {
            private int start = initialScroll, startTarget = initialTarget;
            private float fromProgress = initialProgress;
            @Override public boolean onPreDraw() {
                if (mTabCenterLayoutListener != this) return true;
                View currentChip = chipOf(selected);
                if (generation != mTabCenterGeneration || activeTabOrNull() != selected
                        || mTabScroll != scroll || currentChip == null || currentChip.getParent() != mTabRow
                        || !scroll.isShown() || isFinishing() || isDestroyed()) {
                    clearTabCenterLayoutListener();
                    return true;
                }
                if (scroll.getWidth() <= 0 || mTabRow.getWidth() <= 0 || currentChip.getWidth() <= 0
                        || (mTabBar != null && mTabBar.isLayoutRequested())
                        || scroll.isLayoutRequested() || mTabRow.isLayoutRequested()
                        || currentChip.isLayoutRequested()) return true;
                int viewport = scroll.getWidth() - scroll.getPaddingLeft() - scroll.getPaddingRight();
                if (viewport <= 0) return true;
                int target = TabScrollGeometry.centeredOffset(currentChip.getLeft(), currentChip.getRight(),
                        viewport, mTabRow.getWidth());
                if (startTarget < 0) {
                    start = scroll.getScrollX();
                    startTarget = target;
                    fromProgress = mTabEntryProgress;
                }
                float progress = mTabEntryProgress >= 1f ? 1f : Math.max(0f, Math.min(1f,
                        (mTabEntryProgress - fromProgress) / Math.max(.0001f, 1f - fromProgress)));
                // 几何已跟随入口动画的时钟，这里只把初始居中误差缓出去。
                // Geometry already follows the entry clock; only ease the initial centering error.
                scroll.scrollForTabEntry(Math.round(target + (start - startTarget) * (1f - progress)));
                // 动画可能在原生布局应用最终内边距/菜单宽度之前就结束。
                // The animator may end before native layout applies its final padding/menu width.
                if (mTabEntryProgress >= 1f) clearTabCenterLayoutListener();
                return true;
            }
        };
        mTabCenterObserver = mTabRow.getViewTreeObserver();
        mTabCenterObserver.addOnPreDrawListener(mTabCenterLayoutListener);
        mTabRow.invalidate();
    }

    private void clearTabCenterLayoutListener() {
        mTabEntryCentering = false;
        android.view.ViewTreeObserver.OnPreDrawListener listener = mTabCenterLayoutListener;
        android.view.ViewTreeObserver observer = mTabCenterObserver;
        mTabCenterLayoutListener = null;
        mTabCenterObserver = null;
        if (listener == null) return;
        if (observer != null && observer.isAlive()) observer.removeOnPreDrawListener(listener);
        else if (mTabRow != null) {
            // 首次 attach 之前用的浮动观察者会并入窗口观察者。
            // The floating observer used before first attach is merged into the window observer.
            observer = mTabRow.getViewTreeObserver();
            if (observer.isAlive()) observer.removeOnPreDrawListener(listener);
        }
    }

    private void cancelTabCenterAnimation() {
        ++mTabCenterGeneration;
        clearTabCenterLayoutListener();
        if (mTabCenterAnimator == null) return;
        android.animation.ValueAnimator animator = mTabCenterAnimator;
        mTabCenterAnimator = null;
        animator.removeAllUpdateListeners();
        animator.removeAllListeners();
        animator.cancel();
    }

    /**
     * 某个标签的胶囊(在置顶位或滚动区里按标签对象找; 没有则 null)
     * The chip of a tab, found by tab object in the pinned slot or in the scroll area; null when
     * absent.
     */
    private View chipOf(TabModel.Tab<CodeEditorView> t) {
        View c = chipIn(mTabPinned, t);
        if (c != null) return c;
        return chipIn(mTabRow, t);
    }

    private View chipIn(ViewGroup host, TabModel.Tab<CodeEditorView> t) {
        if (host == null) return null;
        for (int i = 0; i < host.getChildCount(); i++) {
            View c = host.getChildAt(i);
            if (c.getTag() == t) return c;
        }
        return null;
    }

    /**
     * 一个标签的视图(文件名 + 修改星号 + 置顶图钉)。只在结构变化时充气:
     * 注意必须带着真实父容器充气, 否则 XML 里的 layout_margin 会被丢掉。
     * 圆角底色/完整细边框随Drawable状态更新(见 {@link TabChipBackground})。
     * The view of one tab: file name, dirty asterisk and pin. It is inflated only on a structural
     * change, and must be inflated with its real parent, or layout_margin from the XML is dropped.
     * The rounded background and full thin border follow the Drawable state (see
     * {@link TabChipBackground}).
     */
    private View inflateTabChip(TabModel.Tab<CodeEditorView> t, boolean active, ViewGroup parent) {
        View chip = android.view.LayoutInflater.from(this)
                .inflate(R.layout.item_tab, parent, false);
        chip.setTag(t);
        TabChipBackground.apply(chip, mDarkTheme);

        applyChipState(chip, t, active);
        return chip;
    }

    /**
     * 一个胶囊的全部外观(选中态 / 文件名与配色 / 星号 / 图钉)。
     * The whole look of one chip: selected state, file name and colors, asterisk and pin.
     *
     * 单一来源: 充气时({@link #refreshTabs()})与原地更新时({@link #updateTabSelection()} /
     * {@link #updateDirtyMark})都只走这里，否则"原地换选中态"还得再抄一份，
     * 抄出来迟早不同步。胶囊只在新增标签时充气，关闭/移动/置顶/换主题均复用已有视图。
     * Single source: inflation ({@link #refreshTabs()}) and in-place updates
     * ({@link #updateTabSelection()} / {@link #updateDirtyMark}) both go through here; otherwise an
     * in-place selection change needs a second copy, and the copies drift apart. A chip is inflated
     * only for a new tab; closing, moving, pinning and theme changes reuse the existing view.
     */
    private void applyChipState(View chip, TabModel.Tab<CodeEditorView> t, boolean active) {
        chip.setSelected(active);
        int textColor = getResources().getColor(active
                ? (mDarkTheme ? R.color.ide_tab_text_dark : R.color.ide_tab_text)
                : (mDarkTheme ? R.color.tab_inactive_text_dark : R.color.tab_inactive_text));
        TextView title = (TextView) chip.findViewById(R.id.tab_title);
        CharSequence displayTitle = tabDisplayTitle(t);
        title.setText(displayTitle);
        title.setTextColor(textColor);
        chip.setContentDescription(displayTitle);
        if (title.getMaxWidth() != Integer.MAX_VALUE) title.setMaxWidth(Integer.MAX_VALUE);
        title.setEllipsize(t.path != null && t.path.equals(mPinnedTab)
                ? null : android.text.TextUtils.TruncateAt.MIDDLE);
        TextView dirty = (TextView) chip.findViewById(R.id.tab_dirty);
        dirty.setVisibility(showsTabDirtyMark(t) ? View.VISIBLE : View.GONE);
        // 星号与文件名同色(深色主题下也保持一致)
        // The asterisk takes the file name's color, in the dark theme too.
        dirty.setTextColor(textColor);
        // 置顶标记: 文件名右侧的图钉, 颜色与文件名一致
        // Pin mark: the pin right of the file name, tinted like the file name.
        android.widget.ImageView pin = (android.widget.ImageView) chip.findViewById(R.id.tab_pin);
        pin.setVisibility((t.path != null && t.path.equals(mPinnedTab)) ? View.VISIBLE : View.GONE);
        android.graphics.drawable.Drawable pinDrawable = pin.getDrawable();
        if (pinDrawable != null) pinDrawable.setTint(textColor);
        android.widget.ImageView fileIcon = (android.widget.ImageView) chip.findViewById(R.id.tab_file_icon);
        String filename = t.path == null ? t.title : t.path;
        boolean javaFile = filename != null && filename.toLowerCase(java.util.Locale.ROOT).endsWith(".java");
        boolean databaseTab = mDatabaseDocuments.containsKey(t);
        boolean consoleTab = databaseTab
                && DatabaseDocumentKey.parse(t.path).kind == DatabaseDocumentKey.Kind.CONSOLE;
        fileIcon.setImageResource(consoleTab ? R.drawable.ic_database_workspace_sql
                : databaseTab ? R.drawable.ic_database_tool : javaFile
                ? (mDarkTheme ? R.drawable.ic_tab_java_dark : R.drawable.ic_tab_java)
                : (mDarkTheme ? R.drawable.ic_tab_generic_dark : R.drawable.ic_tab_generic));
    }

    private void updateTabPrefixes() {
        java.util.List<TabModel.Tab<CodeEditorView>> files = new java.util.ArrayList<TabModel.Tab<CodeEditorView>>();
        java.util.List<TabModel.Tab<CodeEditorView>> databases = new java.util.ArrayList<TabModel.Tab<CodeEditorView>>();
        for (TabModel.Tab<CodeEditorView> tab : mTabs) {
            if (tab.payload != null) files.add(tab);
            if (mDatabaseDocuments.containsKey(tab)) databases.add(tab);
        }
        java.util.Map<TabModel.Tab<CodeEditorView>, String> prefixes =
                new java.util.IdentityHashMap<TabModel.Tab<CodeEditorView>, String>(
                        mFileTabPrefixState.update(files, projectSourcePath(),
                                mProjectRoot == null ? null : mProjectRoot.getAbsolutePath()));
        prefixes.putAll(mDatabaseTabPrefixState.update(databases, null, null));
        mTabPrefixes = java.util.Collections.unmodifiableMap(prefixes);
    }

    private CharSequence tabDisplayTitle(TabModel.Tab<CodeEditorView> tab) {
        String prefix = mTabPrefixes.get(tab);
        String name = tab.title == null ? TabModel.titleOf(tab.path) : tab.title;
        if (prefix == null || prefix.length() == 0) return name;
        android.text.SpannableStringBuilder label = new android.text.SpannableStringBuilder(prefix);
        label.append(name);
        int color = getResources().getColor(TabModel.indexOfIdentity(mTabs, tab) == mActiveTab
                ? (mDarkTheme ? R.color.ide_tab_path_dark : R.color.ide_tab_path)
                : mDarkTheme ? R.color.tab_path_text_dark : R.color.tab_path_text);
        label.setSpan(new android.text.style.RelativeSizeSpan(.83f), 0, prefix.length(),
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        label.setSpan(new android.text.style.ForegroundColorSpan(color), 0, prefix.length(),
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return label;
    }

    /**
     * 切标签: 原地只改各胶囊的选中态, 不重建标签栏。
     * Tab switch: change only the selected state of each chip in place, never rebuild the tab bar.
     *
     * 重建会做三件不该做的事: 胶囊底色有一帧没画上(闪一下)、横向滚动位置被冲回 0、
     * 每次点标签都重新充气(白扔掉刚建好的视图)。选中态只是 `setSelected` + 文字/图标配色。
     * A rebuild would do three wrong things: the chip background is missing for one frame (a
     * flash), the horizontal scroll position resets to 0, and every tab click reinflates the views
     * just built. The selected state is only `setSelected` plus text and icon colors.
     */
    private void updateTabSelection() {
        for (int i = 0; i < mTabs.size(); i++) {
            TabModel.Tab<CodeEditorView> t = mTabs.get(i);
            View chip = chipOf(t);
            if (chip != null) applyChipState(chip, t, i == mActiveTab);
        }
        updateAllTabsPopup();
    }

    /**
     * 脏标记原地更新: 只重画这一条胶囊的外观(星号显隐), 不重建标签栏。
     * Dirty mark in place: repaint only this chip (show or hide the asterisk), not the whole bar.
     *
     * 这里不能走 {@link #refreshTabs()}(整条标签栏 removeAllViews + 重新充气)，
     * 否则"第一次敲键出现星号"和"保存后星号消失"都会让整条标签栏闪一下 ——
     * 重新充气的胶囊底色是 `post` 里按实际高度画的, 重建后有一帧没有底色。
     * 星号本身只是一个 View 的可见性, 不该牵动整条标签栏。
     * The {@link #refreshTabs()} path (removeAllViews plus reinflation of the whole bar) is closed
     * here: both the asterisk appearing on the first keystroke and vanishing after a save would
     * flash the bar, because a reinflated chip draws its background in `post` from the real height
     * and has no background for one frame. The asterisk is just one View's visibility and must not
     * touch the bar.
     */
    private void updateDirtyMark(TabModel.Tab<CodeEditorView> t) {
        View chip = chipOf(t);
        // 标签栏还没建(不可达: 标签入列必经 refreshTabs)
        // The tab bar is not built yet; unreachable, as a tab always enters through refreshTabs.
        if (chip == null) return;
        applyChipState(chip, t, TabModel.indexOfIdentity(mTabs, t) == mActiveTab);
        updateAllTabsPopup();
    }

    /**
     * 长按标签的菜单: 关闭 / 关闭其他文件 / 关闭全部文件 / 左右移动 / 置顶。
     * Long-press tab menu: close, close other files, close all files, move left or right, pin.
     *
     * 位置规则: 非置顶标签里最左的那个不显示"左移"、最右的那个不显示"右移";
     * 置顶标签本身不显示左移/右移(它固定在置顶位)。
     * 另外: 移动/置顶不能改变"当前选中哪个标签" —— 所以移动前记住激活的 Tab 对象,
     * 移动后按对象身份找回它的新下标(见 {@link TabModel#indexOfIdentity})。
     * Position rules: the leftmost unpinned tab hides "move left" and the rightmost hides "move
     * right"; a pinned tab shows neither, since it stays in the pinned slot.
     * Moving or pinning must not change which tab is selected, so the active Tab object is
     * remembered before the move and its new index is looked up by identity afterwards (see
     * {@link TabModel#indexOfIdentity}).
     */
    private void showTabMenu(View anchor, final int index, final boolean pinned) {
        showTabMenu(anchor, index, pinned, false);
    }

    private void showTabMenu(View anchor, final int index, final boolean pinned, boolean centerAfterDismiss) {
        if (index < 0 || index >= mTabs.size()) return;
        final TabModel.Tab<CodeEditorView> t = mTabs.get(index);
        final int firstMovable = (mPinnedTab == null) ? 0 : 1;
        final int lastMovable = mTabs.size() - 1;
        if (centerAfterDismiss) cancelTabCenterAnimation();
        final TabMenuReturnSession returnSession = new TabMenuReturnSession(mTabScroll, centerAfterDismiss);
        ThemePopupMenu menu = new ThemePopupMenu(this, mDarkTheme);
        if (t.dirty && t.payload != null && !mDatabaseDocuments.containsKey(t)) {
            menu.add(R.string.tab_menu_save, new Runnable() {
                @Override public void run() {
                    if (isFinishing() || isDestroyed() || mRenameCommitting || gitWorktreeBusy()
                            || TabModel.indexOfIdentity(mTabs, t) < 0 || !t.dirty
                            || t.payload == null || mDatabaseDocuments.containsKey(t)) return;
                    saveTab(t);
                }
            });
        }
        menu.add(R.string.tab_menu_close, new Runnable() {
            @Override public void run() { closeTab(TabModel.indexOfIdentity(mTabs, t), returnSession); }
        });
        if (mTabs.size() > 1) {
            menu.add(R.string.tab_menu_close_others, new Runnable() {
                @Override public void run() { closeTabsFromMenu(t, returnSession); }
            });
        }
        menu.add(R.string.tab_menu_close_all, new Runnable() {
            @Override public void run() { closeTabsFromMenu(null, returnSession); }
        });
        if (!pinned) {
            if (index > firstMovable) {
                menu.add(R.string.tab_menu_left, new Runnable() {
                    @Override public void run() { moveTabKeepingActive(TabModel.indexOfIdentity(mTabs, t), -1); }
                });
            }
            if (index < lastMovable) {
                menu.add(R.string.tab_menu_right, new Runnable() {
                    @Override public void run() { moveTabKeepingActive(TabModel.indexOfIdentity(mTabs, t), 1); }
                });
            }
            menu.add(R.string.tab_menu_pin, new Runnable() {
                @Override public void run() {
                    int currentIndex = TabModel.indexOfIdentity(mTabs, t);
                    if (currentIndex >= 0) pinTab(currentIndex, t);
                }
            });
        } else {
            menu.add(R.string.tab_menu_unpin, new Runnable() {
                @Override public void run() {
                    if (t.path == null || !t.path.equals(mPinnedTab)
                            || TabModel.indexOfIdentity(mTabs, t) < 0) return;
                    mPinnedTab = null;
                    refreshTabs();
                    if (!centerAfterDismiss) centerTab(activeTabOrNull());
                }
            });
        }
        menu.setOnDismissListener(returnSession);
        menu.show(anchor, false);
    }

    /**
     * 确认对话框属于这个菜单，必须关完之后它的回位计时才继续。
     * Confirmation windows belong to this menu and must close before its return timer resumes.
     */
    private final class TabMenuReturnSession implements Runnable {
        private final TabStripScrollView strip;
        private final long returnToken;
        private final boolean centerAfterDismiss;
        private int pendingDialogs;
        private boolean menuDismissed, resumeRequested;

        TabMenuReturnSession(TabStripScrollView strip) {
            this(strip, false);
        }

        TabMenuReturnSession(TabStripScrollView strip, boolean centerAfterDismiss) {
            this.strip = strip;
            this.centerAfterDismiss = centerAfterDismiss;
            returnToken = strip == null ? 0L : strip.suspendReturnForMenu();
        }

        @Override public void run() {
            menuDismissed = true;
            resumeWhenReady();
        }

        void showConfirmation(android.app.AlertDialog dialog) {
            pendingDialogs++;
            dialog.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
                @Override public void onDismiss(android.content.DialogInterface dismissed) {
                    pendingDialogs--;
                    resumeWhenReady();
                }
            });
            dialog.show();
        }

        private void resumeWhenReady() {
            if (!menuDismissed || pendingDialogs != 0 || resumeRequested) return;
            resumeRequested = true;
            if (strip == null || mTabScroll != strip || isFinishing() || isDestroyed()) return;
            if (centerAfterDismiss) strip.resumeReturnAfterMenu(returnToken, () -> {
                if (mTabScroll == strip && !isFinishing() && !isDestroyed())
                    centerTab(activeTabOrNull());
            });
            else strip.resumeReturnAfterMenu(returnToken);
        }
    }

    private void showTabCloseDialog(android.app.AlertDialog dialog, TabMenuReturnSession returnSession) {
        if (returnSession == null) dialog.show();
        else returnSession.showConfirmation(dialog);
    }

    /**
     * 左右移动一个标签, 保持选中的标签不变(只重排, 不换选中)
     * Move one tab left or right while the selected tab stays selected; only the order changes.
     */
    private void moveTabKeepingActive(int index, int delta) {
        TabModel.Tab<CodeEditorView> active = activeTabOrNull();
        if (TabModel.moveAt(mTabs, index, delta) < 0) return;
        mActiveTab = TabModel.indexOfIdentity(mTabs, active);
        refreshTabs();
    }

    /**
     * 置顶: 移到最左并记为置顶(最多 1 个), 同样不改变选中的是哪个标签
     * Pin: move the tab to the left end and record it as pinned (at most one), without changing
     * which tab is selected.
     */
    private void pinTab(int index, TabModel.Tab<CodeEditorView> t) {
        TabModel.Tab<CodeEditorView> active = activeTabOrNull();
        TabModel.moveToFront(mTabs, index);
        mActiveTab = TabModel.indexOfIdentity(mTabs, active);
        // 未命名标签(path=null)不做置顶: 只记路径
        // An unnamed tab (path=null) is never pinned: only the path is recorded.
        mPinnedTab = t.path;
        refreshTabs();
    }

    /**
     * 当前激活的标签对象(没有则 null)
     * The active tab object; null when there is none.
     */
    private TabModel.Tab<CodeEditorView> activeTabOrNull() {
        return (mActiveTab >= 0 && mActiveTab < mTabs.size()) ? mTabs.get(mActiveTab) : null;
    }

    /**
     * 文本变了 -> 该标签标脏(标签栏上的 * 标记): 只切星号显隐, 不重建标签栏(重建会闪)
     * Text changed, so the tab is marked dirty (the * in the tab bar): only the asterisk visibility
     * changes; no tab bar rebuild, which would flash.
     */
    private void markDirty(CodeEditorView e) {
        for (int i = 0; i < mTabs.size(); i++) {
            TabModel.Tab<CodeEditorView> t = mTabs.get(i);
            if (t.payload == e) {
                OpenedFileRefresh.State state = mOpenedFileStates.get(t);
                if (state != null) state.edited();
                if (!t.dirty) {
                    t.dirty = true;
                    updateDirtyMark(t);
                }
                return;
            }
        }
    }

    /**
     * 关闭标签: 未保存先问(保存失败就不关, 不静默丢内容)
     * Close a tab: ask first when it is unsaved, and keep it if the save fails, so content is never
     * lost silently.
     */
    private void closeTab(final int index) {
        closeTab(index, null);
    }

    private void closeTab(final int index, final TabMenuReturnSession returnSession) {
        if (mRenameCommitting || gitWorktreeBusy()) return;
        if (index < 0 || index >= mTabs.size()) return;
        final TabModel.Tab<CodeEditorView> t = mTabs.get(index);
        DatabaseWorkspace.Document document = mDatabaseDocuments.get(t);
        if (document != null) {
            document.requestClose(new Runnable() {
                @Override public void run() {
                    int current = TabModel.indexOfIdentity(mTabs, t);
                    if (current >= 0) doCloseTab(current);
                }
            });
            return;
        }
        if (!t.dirty) {
            doCloseTab(index);
            return;
        }
        android.app.AlertDialog dialog = dialogBuilder()
                .setTitle(getString(R.string.dlg_close_tab_title, t.title))
                .setMessage(R.string.dlg_close_tab_msg)
                .setPositiveButton(R.string.action_save, new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) {
                        if (TabModel.indexOfIdentity(mTabs, t) < 0 || !saveTab(t)) return;
                        int current = TabModel.indexOfIdentity(mTabs, t);
                        if (current >= 0) doCloseTab(current);
                    }
                })
                .setNegativeButton(R.string.action_discard, new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) {
                        int current = TabModel.indexOfIdentity(mTabs, t);
                        if (current >= 0) doCloseTab(current);
                    }
                })
                .setNeutralButton(R.string.action_cancel, null)
                .create();
        showTabCloseDialog(dialog, returnSession);
    }

    /**
     * 标签菜单的批量关闭：有未保存内容时一次询问，取消或保存失败则保留所有目标标签。
     * Batch close from the tab menu: ask once for all unsaved content, and keep every target tab
     * on a cancel or a failed save.
     */
    private void closeTabsFromMenu(final TabModel.Tab<CodeEditorView> keep,
            final TabMenuReturnSession returnSession) {
        if (keep != null && TabModel.indexOfIdentity(mTabs, keep) < 0) return;
        int targetCount = 0;
        int dirtyCount = 0;
        final java.util.List<TabModel.Tab<CodeEditorView>> targets = new java.util.ArrayList<TabModel.Tab<CodeEditorView>>();
        for (int i = 0; i < mTabs.size(); i++) {
            TabModel.Tab<CodeEditorView> t = mTabs.get(i);
            if (t == keep) continue;
            targetCount++;
            targets.add(t);
            if (t.payload != null && t.dirty) dirtyCount++;
        }
        if (targetCount == 0) return;
        if (dirtyCount == 0) {
            closeTabsNow(keep, targets);
            return;
        }
        android.app.AlertDialog dialog = dialogBuilder()
                .setTitle(getString(R.string.dlg_close_tabs_title, Integer.valueOf(dirtyCount)))
                .setMessage(R.string.dlg_close_tabs_msg)
                .setPositiveButton(R.string.action_save, new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) {
                        int saved = 0, failed = 0;
                        for (TabModel.Tab<CodeEditorView> t : targets) {
                            if (TabModel.indexOfIdentity(mTabs, t) < 0 || t.payload == null || !t.dirty) continue;
                            if (saveTabQuiet(t)) saved++;
                            else failed++;
                        }
                        if (failed > 0) {
                            android.app.AlertDialog failure = dialogBuilder()
                                    .setTitle(R.string.save_failed_title)
                                    .setMessage(getString(R.string.toast_saved_partial,
                                            Integer.valueOf(saved), Integer.valueOf(failed)))
                                    .setPositiveButton(R.string.action_ok, null)
                                    .create();
                            showTabCloseDialog(failure, returnSession);
                            return;
                        }
                        closeTabsNow(keep, targets);
                    }
                })
                .setNegativeButton(R.string.action_discard, new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) {
                        closeTabsNow(keep, targets);
                    }
                })
                .setNeutralButton(R.string.action_cancel, null)
                .create();
        showTabCloseDialog(dialog, returnSession);
    }

    /**
     * 一次移走目标标签并恢复选中项；关闭其他文件时 long press 的那一个成为唯一选中项。
     * Remove the target tabs in one pass and restore the selection; in close other files, the
     * long-pressed tab is the one that stays selected.
     */
    private void closeTabsNow(final TabModel.Tab<CodeEditorView> keep,
            final java.util.List<TabModel.Tab<CodeEditorView>> targets) {
        if (mRenameCommitting || gitWorktreeBusy()) return;
        confirmDatabaseTabs(targets, 0, new Runnable() {
            @Override public void run() { closeTabsApproved(keep, targets); }
        });
    }

    private void confirmDatabaseTabs(final java.util.List<TabModel.Tab<CodeEditorView>> targets,
            final int index, final Runnable approved) {
        if (index >= targets.size()) { approved.run(); return; }
        DatabaseWorkspace.Document document = mDatabaseDocuments.get(targets.get(index));
        Runnable next = new Runnable() {
            @Override public void run() { confirmDatabaseTabs(targets, index + 1, approved); }
        };
        if (document == null) next.run(); else document.requestClose(next);
    }

    private void closeTabsApproved(TabModel.Tab<CodeEditorView> keep,
            java.util.List<TabModel.Tab<CodeEditorView>> targets) {
        if (mRenameCommitting || gitWorktreeBusy()) return;
        cancelQuickFixRequest();
        TabModel.Tab<CodeEditorView> previous = activeTabOrNull();
        for (TabModel.Tab<CodeEditorView> tab : targets) {
            if (TabModel.indexOfIdentity(mTabs, tab) < 0) continue;
            releaseTab(tab);
            mTabs.remove(tab);
            if (tab.path != null && tab.path.equals(mPinnedTab)) mPinnedTab = null;
        }
        int next = TabModel.indexOfIdentity(mTabs, keep);
        if (next < 0) next = TabModel.indexOfIdentity(mTabs, previous);
        if (next < 0 && !mTabs.isEmpty()) next = 0;
        mActiveTab = next;
        refreshTabs();
        if (next >= 0) activateTab(next, mTabScroll != null && (mTabScroll.isReturnSuspendedForMenu()
                || mTabScroll.isReturnKeptForTabList()));
        else {
            if (previous != null) retainSettingsSource(previous.payload);
            mEditor = null;
            refreshToolbarState();
            updateEmptyState();
            mTreePanel.select(null);
        }
        saveSession();
        scheduleProjectErrorScan(150);
    }

    private void doCloseTab(int index) {
        if (gitWorktreeBusy()) return;
        if (index < 0 || index >= mTabs.size()) return;
        cancelQuickFixRequest();
        TabModel.Tab<CodeEditorView> t = mTabs.get(index);
        TabModel.Tab<CodeEditorView> previous = activeTabOrNull();
        releaseTab(t);
        // 关掉的正是置顶标签
        // The closed tab is the pinned one.
        if (t.path != null && t.path.equals(mPinnedTab)) mPinnedTab = null;
        // 口径在纯类: 优先右邻, 无右邻取左邻
        // The rule lives in the pure class: prefer the right neighbour, else the left one.
        int next = TabModel.closeAt(mTabs, index);
        if (previous != t) {
            int retained = TabModel.indexOfIdentity(mTabs, previous);
            if (retained >= 0) next = retained;
        }
        // 结构变化后删除关闭项，保留其余胶囊与滚动位置，再更新选中态。
        // After a structural change, remove closed chips, keep the rest and the scroll position,
        // then update the selected state.
        refreshTabs();
        if (next < 0) {
            // 关掉最后一个标签: 回到"当前无打开文件"的空态(该视图留作设置载体, 不再新建标签)
            // The last tab was closed: return to the "no open file" empty state; that view stays
            // as the settings carrier instead of a new tab.
            retainSettingsSource(t.payload);
            mActiveTab = -1;
            mEditor = null;
            refreshToolbarState();
            updateEmptyState();
            // 没有打开文件: 文件树也不该停在旧选中项
            // No file open: the tree keeps no stale selection.
            mTreePanel.select(null);
            saveSession();
            scheduleProjectErrorScan(150);
            return;
        }
        activateTab(next, mTabScroll != null && (mTabScroll.isReturnSuspendedForMenu()
                || mTabScroll.isReturnKeptForTabList()));
        saveSession();
        scheduleProjectErrorScan(150);
    }

    /**
     * 打开项目里的文件: 已打开则激活既有标签(同一文件不会有第二份编辑副本)
     * Open a project file: an open file activates its existing tab, not a second copy.
     */
    private void openFile(File f) {
        tryOpenFile(f);
    }

    /**
     * 返回是否已进入编辑器，供侧栏入口在打开成功后收起面板。
     * Returns whether the editor opened, so the sidebar entry can hide the panel on success.
     */
    private boolean tryOpenFile(File f) {
        if (mRenameCommitting || gitWorktreeBusy()) return false;
        if (f == null) return false;
        if (!ProjectFiles.isTextFile(f)) {
            AppToast.show(this, getString(R.string.err_binary, f.getName()),
                    AppToast.LENGTH_SHORT);
            return false;
        }
        String path = f.getAbsolutePath();
        int at = TabModel.indexOf(mTabs, path);
        if (at >= 0) {
            activateTab(at);
            if (!mRestoringSession) centerTab(mTabs.get(at));
            return true;
        }
        try {
            addTab(f, TabModel.titleOf(path), OpenedFileRefresh.read(f));
            mTreePanel.select(f);
            return true;
        } catch (Throwable e) {
            AppToast.show(this, getString(R.string.err_open, e), AppToast.LENGTH_LONG);
        }
        return false;
    }

    /**
     * 保存所有已修改的文件: 逐个脏标签写盘, 不弹任何提示, 返回 {成功数, 失败数}。
     * Save every modified file: write each dirty tab to disk silently, returning {saved, failed}.
     *
     * 点运行/打包之前必须调它 —— 编译与扫 main 入口都是读磁盘, 不落盘就会跑到旧代码
     * (刚写完的 main 类甚至扫不出来)。所以"保存全部"只有这一份实现,
     * 菜单里的「保存全部」只是加了提示。
     * Call it before run/package: compiling and main scanning read the disk, not buffers.
     * (a just-written main class may not be found). The silent save is the only implementation;
     * the Save All menu item adds only a prompt.
     */
    private int[] saveAllDirtyQuiet() {
        return saveAllDirtyQuiet(true);
    }

    private int[] saveAllDirtyQuiet(boolean reportFailure) {
        int saved = 0, failed = 0;
        boolean refresh = false;
        for (int i = 0; i < mTabs.size(); i++) {
            TabModel.Tab<CodeEditorView> t = mTabs.get(i);
            if (t.payload == null || !t.dirty) continue;
            if (!reportFailure && !autoSaveDiskUnchanged(t)) {
                refresh = true;
                continue;
            }
            if (saveTabQuiet(t, reportFailure)) saved++;
            else failed++;
        }
        if (refresh) refreshOpenedFiles();
        return new int[] { saved, failed };
    }

    /**
     * 暂停中的 Activity 可能在下一次前台扫描之前就收到后台自动保存。
     * A paused activity can receive the app-background save before its next foreground scan.
     */
    private boolean autoSaveDiskUnchanged(TabModel.Tab<CodeEditorView> tab) {
        OpenedFileRefresh.State state = mOpenedFileStates.get(tab);
        if (tab.path == null || state == null) return true;
        FileRefreshRead read = new FileRefreshRead(tab, state, mFileRefreshGeneration);
        FileRefreshResult result = readOpenedFile(read);
        return result.failure == null ? !read.request.changed(result.disk)
                : result.missing && read.request.missingAcknowledged();
    }

    @Override public void onAppBackgrounded() {
        mAppForeground = false;
        mAutoSaveHandler.removeCallbacks(mAutoSaveRequest);
        if (mGitHostDestroyed || isFinishing() || isDestroyed()
                || !getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("set_auto_save_background", false)) return;
        autoSaveFiles();
    }

    @Override public void onAppForegrounded() {
        mAppForeground = true;
        updateAutoSaveSchedule();
    }

    private int autoSaveIntervalSeconds() {
        return Math.max(0, Math.min(60,
                getSharedPreferences(PREFS, MODE_PRIVATE).getInt("set_auto_save_interval_seconds", 0)));
    }

    private void updateAutoSaveSchedule() {
        mAutoSaveHandler.removeCallbacks(mAutoSaveRequest);
        if (!mAppForeground || mGitHostDestroyed || mFileRefreshAutoSavePaused
                || isFinishing() || isDestroyed()) return;
        int seconds = autoSaveIntervalSeconds();
        if (seconds > 0) mAutoSaveHandler.postDelayed(mAutoSaveRequest, seconds * 1000L);
    }

    private void runPeriodicAutoSave() {
        if (!mAppForeground || mGitHostDestroyed || isFinishing() || isDestroyed()
                || autoSaveIntervalSeconds() == 0) return;
        if (!mRenameCommitting && !gitWorktreeBusy()) {
            autoSaveFiles();
            if (mFileRefreshResumed) showAutoSaveFailure();
        }
        updateAutoSaveSchedule();
    }

    private void autoSaveFiles() {
        if (mFileRefreshAutoSavePaused) return;
        int[] result = saveAllDirtyQuiet(false);
        mAutoSaveFailures = result[1];
        if (result[0] > 0) {
            saveSession();
            updateEditorResumeSnapshot();
        }
    }

    private void showAutoSaveFailure() {
        if (mAutoSaveFailures == 0) return;
        int failed = mAutoSaveFailures;
        mAutoSaveFailures = 0;
        AppToast.show(this, getString(R.string.auto_save_failed, Integer.valueOf(failed)), AppToast.LENGTH_LONG);
    }

    /**
     * 运行/打包之前: 把所有已修改的文件落盘(编译与扫 main 入口读的都是磁盘)。
     * 返回 false = 有文件没存下去 —— 调用方不要继续(不拿旧文件糊弄, 也不静默)。
     * Before run/package: write every modified file to disk; compile and main scanning read it.
     * false means a file did not save: the caller must not continue, and nothing is faked.
     */
    private boolean saveAllBeforeRun() {
        int[] r = saveAllDirtyQuiet();
        if (r[1] == 0) return true;
        dialogBuilder()
                .setTitle(R.string.save_failed_title)
                .setMessage(getString(R.string.toast_saved_partial,
                        Integer.valueOf(r[0]), Integer.valueOf(r[1])))
                .setPositiveButton(R.string.action_ok, null)
                .show();
        return false;
    }

    /**
     * 菜单「保存全部」: 静默保存后汇总提示一次(没有脏文件时说一句"没有需要保存的")。
     * 单个标签的关闭询问仍走 {@link #saveTab}, 那里需要"这个文件保存成功了吗"的返回值。
     * Save All: one summary prompt after the silent save; with nothing dirty it says so.
     * Closing one tab still asks through {@link #saveTab}, which needs the saved result.
     */
    private void saveAllDirty() {
        int[] r = saveAllDirtyQuiet();
        int saved = r[0], failed = r[1];
        if (saved == 0 && failed == 0) {
            AppToast.show(this, R.string.toast_nothing_to_save, AppToast.LENGTH_SHORT);
            return;
        }
        if (failed > 0) {
            AppToast.show(this, getString(R.string.toast_saved_partial,
                    Integer.valueOf(saved), Integer.valueOf(failed)), AppToast.LENGTH_LONG);
        } else {
            AppToast.show(this, getString(R.string.toast_saved_all, Integer.valueOf(saved)),
                    AppToast.LENGTH_SHORT);
        }
    }


    private boolean saveTab(TabModel.Tab<CodeEditorView> t) {
        boolean ok = saveTabQuiet(t);
        if (ok) {
            File f = (t.path == null) ? null : new File(t.path);
            AppToast.show(this, getString(R.string.toast_saved, f == null ? "" : f.getName()),
                    AppToast.LENGTH_SHORT);
        }
        return ok;
    }

    /**
     * 保存某个标签(不弹单个文件的提示, 供批量保存用); 返回是否成功
     * Save one tab without the per-file prompt, for batch saving; returns whether it succeeded.
     */
    private boolean saveTabQuiet(TabModel.Tab<CodeEditorView> t) {
        return saveTabQuiet(t, true);
    }

    private boolean saveTabQuiet(TabModel.Tab<CodeEditorView> t, boolean reportFailure) {
        if (t != null && t.path != null && mFileRefreshAutoSavePaused) {
            if (reportFailure) AppToast.show(this, R.string.external_file_refresh_pending, AppToast.LENGTH_SHORT);
            return false;
        }
        return saveTabQuiet(t, reportFailure, null);
    }

    private boolean saveTabQuiet(TabModel.Tab<CodeEditorView> t, boolean reportFailure,
                                 FileRefreshResult approved) {
        if (mRenameCommitting || gitWorktreeBusy() || t == null || t.payload == null) return false;
        File f = fileOfTab(t);
        if (f == null) {
            if (mProjectRoot == null) mProjectRoot = ProjectFiles.defaultRoot();
            String base = getString(R.string.untitled);
            f = new File(mProjectRoot, base + ".java");
            int n = 1;
            while (f.exists()) f = new File(mProjectRoot, base + (++n) + ".java");
        }
        boolean wasUntitled = (t.path == null);
        try {
            String savedText = t.payload.getText();
            if (approved == null) {
                ProjectFiles.writeText(f, savedText);
            } else if (!OpenedFileRefresh.writeIfUnchanged(f, savedText, approved.disk,
                    MainActivity::copyOpenedFilePermissions)) {
                rereadOpenedFile(approved.read, false);
                return false;
            }
            t.path = f.getAbsolutePath();
            OpenedFileRefresh.State state = mOpenedFileStates.get(t);
            OpenedFileRefresh.Snapshot written = OpenedFileRefresh.written(savedText);
            if (state == null) mOpenedFileStates.put(t, new OpenedFileRefresh.State(t.path, written));
            else state.saved(t.path, written);
            t.title = TabModel.titleOf(t.path);
            t.payload.setLanguageByName(TabModel.languageOf(t.path));
            t.dirty = false;
            // 标题/置顶归属变了(未命名 -> 有文件名)才重建标签栏; 普通保存只把星号原地收掉,
            // Rebuild the tab bar only when the title owner changes (untitled to named);
            // 不整条重建(重建会闪)。
            // a normal save clears the dirty star in place, since a rebuild would flicker.
            if (wasUntitled) refreshTabs();
            else updateDirtyMark(t);
            if (wasUntitled || getSharedPreferences(PREFS, MODE_PRIVATE).getInt(
                    FileTreeOrder.PREF_SORT_MODE, FileTreeOrder.SORT_NAME) == FileTreeOrder.SORT_UPDATED)
                // 更新时间排序要在保存后立即反映新的时间。
                // The updated-time sort reflects the new time right after saving.
                mTreePanel.refresh();
            mTreePanel.select(f);
            if ("Java".equals(TabModel.languageOf(t.path))) reloadProjectClasspath(true);
            else { syncProjectSources(true); scheduleProjectErrorScan(200); }
            return true;
        } catch (Throwable e) {
            if (reportFailure) AppToast.show(this, getString(R.string.err_save, e), AppToast.LENGTH_LONG);
            if (approved != null && openedFileReadCurrent(approved.read)) mFileRefreshConflicts.add(0, approved);
            return false;
        }
    }

    private static void copyOpenedFilePermissions(File source, File staged) throws java.io.IOException {
        try {
            int mode = android.system.Os.stat(source.getPath()).st_mode & 0777;
            if ((android.system.Os.stat(staged.getPath()).st_mode & 0777) != mode)
                android.system.Os.chmod(staged.getPath(), mode);
        } catch (android.system.ErrnoException failure) {
            throw new java.io.IOException(failure);
        }
    }

    /**
     * 每次从主题推导紧凑高度, 配置变化不会累积。
     * Derive the compact height from the theme each time, so config changes never accumulate.
     */
    private void syncToolbarHeight() {
        if (mToolbar == null) return;
        android.util.TypedValue value = new android.util.TypedValue();
        if (!getTheme().resolveAttribute(android.R.attr.actionBarSize, value, true)
                || value.type != android.util.TypedValue.TYPE_DIMENSION) return;
        int height = Math.max(1, android.util.TypedValue.complexToDimensionPixelSize(value.data,
                getResources().getDisplayMetrics()) - dp(4));
        View header = mTreePanel == null ? null : mTreePanel.view().findViewById(R.id.panel_header);
        for (View view : new View[] { mToolbar, header }) {
            if (view == null) continue;
            ViewGroup.LayoutParams params = view.getLayoutParams();
            if (params != null && params.height != height) {
                params.height = height;
                view.setLayoutParams(params);
            }
        }
    }

    /**
     * 侧栏和遮罩覆盖根内容区，包括工具栏与底部快捷栏。
     * The sidebar and scrim cover the root content area, including the toolbar and bottom key bar.
     */
    private void syncSidebarOverlayBounds() {
        syncToolbarHeight();
        syncSidebarNavigationInsets();
        if (mRootView == null || mSidebarHost == null || mScrim == null) return;
        int rootHeight = mRootView.getHeight();
        int rootWidth = mRootView.getWidth();
        if (rootHeight <= 0 || rootWidth <= 0) return;
        if (mTreePanel != null) mTreePanel.setViewportWidth(rootWidth);
        updateSidebarOverlayBounds(mScrim, 0, rootHeight);
        updateSidebarOverlayBounds(mSidebarHost, 0, rootHeight);
        syncSidebarResizeHandles();
    }

    /**
     * 每个面板预留可滚动的尾部空间或固定动作的留白, 不裁剪自身根视图。
     * Each panel reserves scrollable tail space or fixed-action clearance without clipping.
     */
    private void syncSidebarNavigationInsets() {
        int bottom = mEditorWindowInsets == null ? 0 : mEditorWindowInsets.navigationBarInset();
        if (mTreePanel != null) mTreePanel.setNavigationBarInset(bottom);
        if (mDatabaseWorkspace != null) mDatabaseWorkspace.setNavigationBarInset(bottom);
        if (mGitWorkspace != null) mGitWorkspace.setNavigationBarInset(bottom);
    }

    private void updateSidebarOverlayBounds(View overlay, int top, int height) {
        android.widget.FrameLayout.LayoutParams params =
                (android.widget.FrameLayout.LayoutParams) overlay.getLayoutParams();
        if (params.topMargin == top && params.height == height) return;
        params.topMargin = top;
        params.height = height;
        overlay.setLayoutParams(params);
    }

    /**
     * 打开时解析屏幕坐标; 隐藏或未测量的入口沿用已保存的侧别语义。
     * Resolve screen coordinates at open time; hidden or unmeasured entries keep the saved side.
     */
    private boolean sidebarFromRight(DatabaseFloatingButton entry, String preference, boolean defaultRight) {
        android.content.SharedPreferences preferences = getSharedPreferences(PREFS, MODE_PRIVATE);
        boolean savedRight = entry != null && entry.isTabBarDocked() ? entry.isTabBarRight()
                : preferences.getBoolean(preference, defaultRight);
        boolean oppositeFromRight = !savedRight;
        if (entry != null && mRootView != null && entry.isShown()
                && entry.isLaidOut() && mRootView.isLaidOut()) {
            int[] entryPosition = new int[2], rootPosition = new int[2];
            entry.getLocationOnScreen(entryPosition);
            mRootView.getLocationOnScreen(rootPosition);
            oppositeFromRight = SidebarGeometry.panelFromRight(entryPosition[0], entry.getWidth(), rootPosition[0],
                    mRootView.getWidth(), savedRight);
        }
        return preferences.getBoolean("sidebar.entry_opposite", true) ? oppositeFromRight : !oppositeFromRight;
    }

    private void setSidebarSide(View panel, boolean fromRight) {
        android.widget.FrameLayout.LayoutParams params =
                (android.widget.FrameLayout.LayoutParams) panel.getLayoutParams();
        int gravity = android.view.Gravity.TOP | (fromRight ? android.view.Gravity.RIGHT : android.view.Gravity.LEFT);
        if (params.gravity != gravity) { params.gravity = gravity; panel.setLayoutParams(params); }
    }

    /**
     * 各抽屉共用同一套外侧边缘手势, 与列表触摸分开。
     * Drawers share the same outside-edge affordance, separate from list touches.
     */
    private void initSidebarResizeHandles() {
        mSidebarResizeHandle = (SidebarResizeHandle) findViewById(R.id.sidebar_resize_handle);
        mDatabaseResizeHandle = (SidebarResizeHandle) findViewById(R.id.database_resize_handle);
        mGitResizeHandle = (SidebarResizeHandle) findViewById(R.id.git_resize_handle);
        mSidebarResizeHandle.bind(mSidebar, mSidebarFromRight, false, new SidebarResizeHandle.Listener() {
            @Override public int width() { return mTreePanel.widthPx(); }
            @Override public int resize(int width) {
                if (mSidebarShown && !isFinishing() && !isDestroyed()) {
                    mTreePanel.setUserWidthPx(width);
                    syncSidebarResizeHandles();
                }
                return mTreePanel.widthPx();
            }
            @Override public void finished() {
                if (!isFinishing() && !isDestroyed()) mTreePanel.finishUserResize();
            }
            @Override public void close() {
                if (mSidebarShown && !isFinishing() && !isDestroyed()) hideSidebar();
            }
        });
        mDatabaseResizeHandle.bind(mDatabaseHost, mDatabaseFromRight, true, new SidebarResizeHandle.Listener() {
            @Override public int width() { return mDatabaseWidth; }
            @Override public int resize(int width) {
                if (mDatabaseShown && !isFinishing() && !isDestroyed()) {
                    mDatabaseWidth = SidebarGeometry.clampWidthPx(width, mRootView.getWidth(),
                            getResources().getDisplayMetrics().density, mDatabaseWorkspace==null?0:mDatabaseWorkspace.sidebarContentWidthPx());
                    mDatabaseWidthRatio = SidebarGeometry.ratioPermille(mDatabaseWidth, mRootView.getWidth());
                    syncDatabaseBounds();
                }
                return mDatabaseWidth;
            }
            @Override public void finished() {
                if (!isFinishing() && !isDestroyed()) getSharedPreferences(PREFS, MODE_PRIVATE)
                        .edit().putInt("database.width_ratio", mDatabaseWidthRatio).apply();
            }
            @Override public void close() {
                if (mDatabaseShown && !isFinishing() && !isDestroyed()) hideDatabaseSidebar();
            }
        });
        mGitResizeHandle.bind(mGitHost, mGitFromRight, false, new SidebarResizeHandle.Listener() {
            @Override public int width() { return mGitWidth; }
            @Override public int resize(int width) {
                if (mGitShown && !isFinishing() && !isDestroyed()) {
                    mGitWidth = clampGitWidthPx(width, mRootView.getWidth());
                    mGitWidthRatio = SidebarGeometry.ratioPermille(mGitWidth, mRootView.getWidth());
                    syncGitBounds();
                }
                return mGitWidth;
            }
            @Override public void finished() {
                if (!isFinishing() && !isDestroyed()) getSharedPreferences(PREFS, MODE_PRIVATE)
                        .edit().putInt("git.width_ratio", mGitWidthRatio).apply();
            }
            @Override public void close() {
                if (mGitShown && !isFinishing() && !isDestroyed()) hideGitSidebar();
            }
        });
        syncSidebarResizeHandles();
    }

    private void syncSidebarResizeHandles() {
        if (mSidebarResizeHandle != null) {
            mSidebarResizeHandle.setFromRight(mSidebarFromRight);
            mSidebarResizeHandle.setVisibility(mSidebarShown && mTreePanel != null
                    && mTreePanel.widthPx() > 0 ? View.VISIBLE : View.GONE);
            if (mSidebarShown) mSidebarResizeHandle.bringToFront();
        }
        if (mDatabaseResizeHandle != null) {
            mDatabaseResizeHandle.setFromRight(mDatabaseFromRight);
            mDatabaseResizeHandle.setVisibility(mDatabaseShown && mDatabaseWidth > 0 ? View.VISIBLE : View.GONE);
            if (mDatabaseShown) mDatabaseResizeHandle.bringToFront();
        }
        if (mGitResizeHandle != null) {
            mGitResizeHandle.setFromRight(mGitFromRight);
            mGitResizeHandle.setVisibility(mGitShown && mGitWidth > 0 ? View.VISIBLE : View.GONE);
            if (mGitShown) mGitResizeHandle.bringToFront();
        }
    }

    /**
     * 展开文件树浮层(编辑区宽度不变): 侧栏滑入 + 遮罩淡入, 同一时长节奏
     * Show the file tree overlay (editor width unchanged): the sidebar slides in, the scrim fades.
     */
    private void showSidebar() {
        if (mSidebarShown) return;
        hideDatabaseSidebar();
        hideGitSidebar();
        mSidebar.animate().cancel();
        mSidebar.animate().withEndAction(null);
        mSidebarFromRight = sidebarFromRight(mFileTreeFloatingButton, "file_tree.entry.right", false);
        setSidebarSide(mSidebarHost, mSidebarFromRight);
        setSidebarSide(mSidebar, mSidebarFromRight);
        mTreePanel.setFromRight(mSidebarFromRight);
        syncSidebarOverlayBounds();
        mSidebarShown = true;
        mScrim.bringToFront();
        mSidebarHost.bringToFront();
        animateSidebarScrim(true);
        mTreePanel.showAnimated();
        syncSidebarResizeHandles();
    }

    /**
     * 收起文件树浮层，保持共享遮罩与当前打开的面板一致。
     * Hide the file tree overlay, keeping the shared scrim consistent with the open panel.
     */
    private void hideSidebar() {
        if (!mSidebarShown) return;
        mSidebarShown = false;
        syncSidebarResizeHandles();
        animateSidebarScrim(false);
        mTreePanel.hideAnimated(null);
    }

    /**
     * 工具栏「文件」: 切换浮层(默认收起)
     * Toolbar File: toggle the overlay, collapsed by default.
     */
    private void toggleSidebar() {
        if (mSidebarShown) hideSidebar(); else showSidebar();
    }


    /**
     * 选工程 jar(可多选)。Android 分区存储下拿到的是 content:// URI, 不能当路径读,
     * 因此先把字节复制到应用私有目录 filesDir/cp/, 再把私有路径挂进类路径。
     * Pick project jars (multi-select). Under scoped storage the result is a content:// URI,
     * so copy the bytes into filesDir/cp/ and mount that private path on the classpath.
     */
    /**
     * 某标签当前应使用的语言: 有文件按扩展名, 未命名标签用全局选择
     * Language a tab should use: by file extension, or the global choice for untitled tabs.
     */
    private String languageOfTab(TabModel.Tab<CodeEditorView> t) {
        return (t.path != null) ? TabModel.languageOf(t.path) : LANGS[mLangIdx];
    }

    /**
     * 返回键: 侧边栏开着先关侧边栏, 否则才退出
     * Back key: close the sidebar first if it is open, otherwise leave.
     */
    @Override
    public void onBackPressed() {
        if (gitWorktreeBusy()) { showGitBusy(); return; }
        if (mSearchHistoryPopup != null) { dismissSearchHistory(); return; }
        if (mSidebarShown) {
            hideSidebar();
            return;
        }
        if (mDatabaseShown) { hideDatabaseSidebar(); return; }
        if (mGitShown) { hideGitSidebar(); return; }
        if (mFindWrap != null && mFindWrap.getVisibility() == View.VISIBLE) {
            closeFindPanel();
            return;
        }
        if (mDatabaseWorkspace != null && mDatabaseWorkspace.hasPendingChanges()) {
            mDatabaseWorkspace.requestCloseAll(() -> MainActivity.super.onBackPressed());
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (mDatabaseWorkspace != null && mDatabaseWorkspace.onActivityResult(requestCode, resultCode, data)) return;
        if (requestCode == REQ_SETTINGS) {
            applySettingsFromPrefs();
            if (resultCode == RESULT_OK && data != null) {
                String json = data.getStringExtra(SettingsActivity.EXTRA_HIGHLIGHT_CONFIG);
                if (json != null) {
                    CodeEditorView target = settings();
                    boolean ok = target != null && target.applyConfigJson(json);
                    AppToast.show(this, ok ? R.string.config_applied : R.string.config_failed,
                            AppToast.LENGTH_SHORT);
                }
            }
            return;
        }
        if (requestCode == REQ_PICK_PROJECT) {
            if (data == null || data.getData() == null) return;
            File dir = realPathOf(data.getData());
            if (dir == null) {
                AppToast.show(this, R.string.err_project_path, AppToast.LENGTH_LONG);
                return;
            }
            if (!dir.exists() || !dir.isDirectory()) {
                AppToast.show(this, R.string.err_project_path, AppToast.LENGTH_LONG);
                return;
            }
            openProject(dir);
            return;
        }
    }

    /**
     * 复制文本到剪贴板并提示(纠错信息导出用)
     * Copy text to the clipboard and show a toast (used to export error details).
     */
    private void copyToClipboard(String text, String toast) {
        try {
            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                    getSystemService(android.content.Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(
                    android.content.ClipData.newPlainText("jide", text));
            AppToast.show(this, toast, AppToast.LENGTH_SHORT);
        } catch (Throwable t) {
            AppToast.show(this, R.string.toast_copy_failed, AppToast.LENGTH_SHORT);
        }
    }

    /**
     * ECJ 纠错仅在 Java 语言下生效; 挂设备端类路径后可做语义级诊断
     * ECJ diagnostics apply to Java only; the on-device classpath adds semantic checks.
     */
    private void updateDiagnostics() {
        updateDiagnostics(false);
    }

    private void updateDiagnostics(boolean retainSyntax) {
        syncProjectSources(false);
        // 从设置返回不改变文件/提供器的身份, 复用既有绑定;
        // A settings return does not change file/provider identity. Reuse each binding;
        // 类路径重载与文件重命名/删除才显式让受影响的提供器失效。
        // classpath reload and file rename/delete explicitly invalidate the affected providers.
        for (int i = 0; i < mTabs.size(); i++) {
            TabModel.Tab<CodeEditorView> t = mTabs.get(i);
            if (t.payload == null) continue;
            String lang = languageOfTab(t);
            if (!retainSyntax) t.payload.setLanguageByName(lang);
            applyDiagnosticsTo(t.payload, lang, retainSyntax);
        }
    }

    private void setDiagnosticsEnabled(boolean enabled) {
        boolean changed = mDiagnosticsOn != enabled;
        mDiagnosticsOn = enabled;
        if (!enabled) cancelProjectDiagnostics();
        updateDiagnostics();
        if (enabled && changed) scheduleProjectErrorScan(0);
    }

    private void setMethodUsageAnalysisEnabled(final boolean enabled) {
        eachEditor(new EditorSetting() {
            @Override public void apply(CodeEditorView editor) {
                editor.setMethodUsageAnalysisEnabled(enabled);
            }
        });
    }

    private void setUnusedMemberHighlightEnabled(final boolean enabled) {
        eachEditor(new EditorSetting() {
            @Override public void apply(CodeEditorView editor) {
                editor.setUnusedMemberHighlightEnabled(enabled);
            }
        });
    }

    /**
     * 丢弃全部自动诊断结果, 不影响显式的构建问题。
     * Drop every automatic diagnostic result without affecting explicit build problems.
     */
    private void cancelProjectDiagnostics() {
        mErrorHandler.removeCallbacks(mErrorScanRequest);
        ++mErrorGeneration;
        if (mErrorFuture != null) mErrorFuture.cancel(true);
        mErrorFuture = null;
        mErrorExecutor.purge();
        cancelQuickFixRequest();
        mProjectErrors.clear();
        mProjectErrorsRevision = -1;
        mProjectErrorFailure = null;
        mProjectErrorChecking = false;
        mLiveErrorsReady.clear();
        mStaleErrorPaths.clear();
        mDiagnosticPresentation.reset();
        if (mBuildProblems == null && mErrorsDialog != null) mErrorsDialog.dismissImmediately();
        refreshProjectErrorUi();
    }

    /**
     * 完整替换工作副本，依赖变化同时使兄弟文件的结果失效。
     * Replace the working copy completely; a dependency change also invalidates sibling results.
     */
    private boolean syncProjectSources(boolean diskChanged) {
        java.util.Map<String, String> buffers = new java.util.LinkedHashMap<String, String>();
        for (TabModel.Tab<CodeEditorView> tab : mTabs)
            if (tab.payload != null && tab.path != null && "Java".equals(languageOfTab(tab)))
                buffers.put(tab.path, tab.payload.getText());
        boolean changed = mProjectSources.update(buffers);
        if (diskChanged) {
            mSourceFingerprint = SourceFingerprint.of(projectSourceDir());
            ++mSourceDiskGeneration;
            // 子目录新增文件/顶层类型不会改变源码根戳，
            // New files or top-level types in a subdirectory keep the source root stamp;
            // 重新索引才能看到外部变更。
            // only a re-index sees the external change.
            ProjectClasspath.invalidate();
            mProjectSources.invalidate();
            changed = true;
        }
        if (changed) invalidateSharedDiagnostics();
        return changed;
    }

    private void invalidateSharedDiagnostics() {
        invalidateSharedDiagnostics(null);
    }

    private void invalidateSharedDiagnostics(CodeEditorView edited) {
        cancelQuickFixRequest();
        mProjectErrorsRevision = -1;
        mProjectErrors.clear();
        mLiveErrorsReady.clear();
        mStaleErrorPaths.clear();
        for (TabModel.Tab<CodeEditorView> tab : mTabs)
            if (tab.payload != null) {
                tab.payload.invalidateProjectCompletion();
                if (tab.payload != edited) tab.payload.invalidateProjectDiagnostics();
            }
        refreshProjectErrorUi();
    }

    /**
     * 行内与900ms工程检查从同一工作副本版本启动。
     * Inline and 900ms project checks start from the same working-copy revision.
     */
    private void onEditorSourceChanged(CodeEditorView editor) {
        // 未命名标签没有项目path，仍必须取消基于其旧文本的纠错。
        // An untitled tab has no project path, but stale quick fixes still need cancelling.
        cancelQuickFixRequest();
        for (TabModel.Tab<CodeEditorView> tab : mTabs) {
            if (tab.payload != editor) continue;
            if ("Java".equals(languageOfTab(tab))) {
                String path = editor.getCompletionFilePath();
                if (path == null && tab.path != null) path = ProjectSourceModel.normalizePath(tab.path);
                boolean changed = path != null && mProjectSources.updateSource(path, editor.getText());
                if (changed) invalidateSharedDiagnostics(editor);
                scheduleProjectErrorScan(900, false);
            }
            return;
        }
    }

    private void scheduleProjectErrorScan(long delayMs) {
        scheduleProjectErrorScan(delayMs, true);
    }

    private void scheduleProjectErrorScan(long delayMs, boolean collectSources) {
        if (collectSources) syncProjectSources(false);
        if (!mDiagnosticsOn) return;
        mProjectErrorFailure = null;
        mErrorHandler.removeCallbacks(mErrorScanRequest);
        ++mErrorGeneration;
        if (mErrorFuture != null) mErrorFuture.cancel(true);
        mErrorExecutor.purge();
        if (mProjectRoot == null || mErrorExecutor.isShutdown()) {
            mProjectErrorChecking = false;
            refreshProjectErrorUi();
            return;
        }
        mProjectErrorChecking = true;
        refreshProjectErrorUi();
        mErrorHandler.postDelayed(mErrorScanRequest, delayMs);
    }

    private void clearProjectErrors() {
        ++mProjectOperationGeneration;
        mDiagnosticPresentation.reset();
        if (mErrorsDialog != null) mErrorsDialog.dismissImmediately();
        if (mErrorsAdapter != null) mErrorsAdapter.dispose();
        mErrorsDialog = null;
        mErrorsAdapter = null;
        mBuildProblems = null;
        mBuildErrorsTitle = null;
        mCollapsedErrorFiles.clear();
        cancelQuickFixRequest();
        mErrorHandler.removeCallbacks(mErrorScanRequest);
        ++mErrorGeneration;
        if (mErrorFuture != null) mErrorFuture.cancel(true);
        mErrorExecutor.purge();
        mProjectErrors.clear();
        mProjectErrorsRevision = -1;
        mProjectErrorFailure = null;
        syncProjectSources(true);
        mStaleErrorPaths.clear();
        mLiveErrorsReady.clear();
        mProjectErrorChecking = false;
        mDiagnosticPresentation.reset();
        refreshProjectErrorUi();
    }

    private void startProjectErrorScan() {
        if (!mDiagnosticsOn || mProjectRoot == null || mErrorExecutor.isShutdown()) return;
        syncProjectSources(false);
        final File sourceDir = projectSourceDir();
        if (sourceDir == null || !sourceDir.isDirectory()) {
            mProjectErrorChecking = false;
            mProjectErrorFailure = getString(R.string.project_diagnostics_source_unavailable);
            refreshProjectErrorUi();
            return;
        }
        final String bootJar = ToolchainJars.core(this);
        final java.util.List<String> jars = new java.util.ArrayList<String>();
        jars.add(ToolchainJars.stubs(this));
        jars.addAll(projectLibJars());
        final ProjectSourceModel.Snapshot snapshot = mProjectSources.snapshot();
        final long generation = mErrorGeneration;
        try {
            mErrorFuture = mErrorExecutor.submit(new Runnable() {
                @Override public void run() {
                    if (!mDiagnosticsOn || generation != mErrorGeneration) return;
                    final JavaToolchain.ProjectCheck results = JavaToolchain.checkProjectResult(
                            sourceDir, bootJar, jars.toArray(new String[0]), snapshot.sources(),
                            new JavaToolchain.Cancel() {
                                @Override public boolean isCancelled() {
                                    return !mDiagnosticsOn || generation != mErrorGeneration
                                            || snapshot.revision() != mProjectSources.revision();
                                }
                            });
                    if (!mDiagnosticsOn || generation != mErrorGeneration
                            || results.cancelled || Thread.currentThread().isInterrupted()) return;
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (!mDiagnosticsOn || generation != mErrorGeneration || isFinishing()
                                    || snapshot.revision() != mProjectSources.revision()) return;
                            mProjectErrors.clear();
                            if (results.failure == null) mProjectErrors.addAll(results.problems);
                            mProjectErrorsRevision = results.failure == null ? snapshot.revision() : -1;
                            mProjectErrorFailure = results.failure;
                            mStaleErrorPaths.clear();
                            mProjectErrorChecking = false;
                            refreshProjectErrorUi();
                        }
                    });
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException failure) {
            if (!mDiagnosticsOn || generation != mErrorGeneration) return;
            mProjectErrorChecking = false;
            mProjectErrorFailure = failure.toString();
            refreshProjectErrorUi();
        }
    }

    /**
     * 同代完整工程结果优先；进行中的检查只合并同代行内结果。
     * A complete project result of this generation wins; in-flight checks merge inline results.
     */
    private void refreshProjectErrorUi() {
        if (mDiagnosticsBadge == null) return;
        mVisibleErrors.clear();
        long revision = mProjectSources.revision();
        if (mDiagnosticsOn && mProjectErrorsRevision == revision) {
            mVisibleErrors.addAll(mProjectErrors);
        } else if (mDiagnosticsOn) {
            for (TabModel.Tab<CodeEditorView> tab : mTabs) {
                if (tab.payload == null || tab.path == null || !Long.valueOf(revision).equals(mLiveErrorsReady.get(tab.payload))
                        || !tab.payload.hasCurrentDiagnostics()) continue;
                for (CodeEditorView.Decoration d : tab.payload.allDecorations()) {
                    if (d.type == CodeEditorView.DECO_SQUIGGLE) {
                        mVisibleErrors.add(new JavaToolchain.Problem(tab.path, d.line + 1,
                                d.startCol + 1, d.message == null
                                ? getString(R.string.msg_syntax_error) : d.message, d.isWarning()));
                    }
                }
            }
        }
        final TabModel.Tab<CodeEditorView> current = activeTabOrNull();
        final String currentPath = current == null ? null : current.path;
        java.util.Collections.sort(mVisibleErrors, new java.util.Comparator<JavaToolchain.Problem>() {
            @Override public int compare(JavaToolchain.Problem a, JavaToolchain.Problem b) {
                boolean ac = currentPath != null && currentPath.equals(a.path);
                boolean bc = currentPath != null && currentPath.equals(b.path);
                if (ac != bc) return ac ? -1 : 1;
                String ap = a.path == null ? "" : a.path, bp = b.path == null ? "" : b.path;
                int file = ap.compareTo(bp);
                if (file != 0) return file;
                if (a.line != b.line) return Integer.compare(a.line, b.line);
                if (a.column != b.column) return Integer.compare(a.column, b.column);
                return a.warning == b.warning ? 0 : a.warning ? 1 : -1;
            }
        });
        ProjectDiagnosticsModel model = ProjectDiagnosticsModel.build(
                mVisibleErrors, mWarningsOn, mCollapsedErrorFiles);
        int errors = model.errors, warnings = model.warnings;
        refreshDiagnosticsStatus(errors, warnings);
        if (mBuildProblems != null) model = ProjectDiagnosticsModel.build(
                mBuildProblems, false, mCollapsedErrorFiles);
        mErrorRows.clear();
        mErrorRows.addAll(model.rows);
        if (mErrorsAdapter != null) mErrorsAdapter.submit(model);
        if (mErrorsDialog != null && mErrorsDialog.isShowing()) {
            String failure = diagnosticsFailure();
            boolean checking = diagnosticsChecking();
            TextView title = (TextView) mErrorsDialog.findViewById(R.id.project_errors_title);
            View empty = mErrorsDialog.findViewById(R.id.project_errors_empty);
            ListView list = (ListView) mErrorsDialog.findViewById(R.id.project_errors_list);
            if (title != null) title.setText(mBuildProblems != null ? mBuildErrorsTitle
                    + " · " + getString(R.string.project_errors_count, model.errors)
                    : getString(R.string.project_diagnostics_title, errors, warnings)
                    + (failure != null ? " · " + getString(R.string.diagnostics_failed)
                            : checking ? " · " + getString(R.string.diagnostics_checking) : ""));
            if (empty != null) empty.setVisibility(model.count == 0 ? View.VISIBLE : View.GONE);
            if (empty instanceof TextView) {
                ((TextView) empty).setText(mBuildProblems != null
                        ? getString(R.string.project_errors_empty) : failure != null
                        ? getString(R.string.project_diagnostics_failed, failure) : checking
                        ? getString(R.string.project_errors_checking)
                        : getString(R.string.project_diagnostics_empty));
            }
            if (list != null) {
                list.setVisibility(model.count == 0 ? View.GONE : View.VISIBLE);
                sizeProjectErrorList(list);
            }
        }
    }

    private String diagnosticsFailure() {
        if (!mDiagnosticsOn) return null;
        if (mProjectErrorFailure != null) return mProjectErrorFailure;
        if (mEditor == null || mEditor.getDiagnosticsState() != CodeEditorView.DiagnosticsState.FAILED)
            return null;
        String detail = mEditor.getDiagnosticsFailure();
        return detail == null || detail.length() == 0 ? getString(R.string.diagnostics_failed) : detail;
    }

    private boolean diagnosticsChecking() {
        if (!mDiagnosticsOn) return false;
        CodeEditorView.DiagnosticsState state = mEditor == null
                ? CodeEditorView.DiagnosticsState.DISABLED : mEditor.getDiagnosticsState();
        return mProjectErrorChecking || state == CodeEditorView.DiagnosticsState.PENDING
                || state == CodeEditorView.DiagnosticsState.RUNNING;
    }

    private void refreshDiagnosticsStatus(int errors, int warnings) {
        if (mDiagnosticsBadge == null) return;
        if (!mDiagnosticsOn) {
            mDiagnosticPresentation.reset();
            mDiagnosticsBadge.update(0, 0, false, mDarkTheme, false);
            return;
        }
        String failure = diagnosticsFailure();
        boolean checking = diagnosticsChecking();
        long revision = mProjectSources.revision();
        boolean complete = mProjectErrorsRevision == revision;
        if (!complete && !mProjectErrorChecking && failure == null) {
            // 未完成的实时文件结果不能替换已完成的工程计数。
            // A partial live-file result must not replace a completed project count.
            boolean found = false, allReady = true;
            for (TabModel.Tab<CodeEditorView> tab : mTabs) {
                if (tab.payload == null || tab.path == null || !mDiagnosticsOn || !"Java".equals(languageOfTab(tab))) continue;
                found = true;
                if (!Long.valueOf(revision).equals(mLiveErrorsReady.get(tab.payload))
                        || !tab.payload.hasCurrentDiagnostics()) allReady = false;
            }
            complete = found && allReady;
        }
        DiagnosticPresentationState.Counts counts = mDiagnosticPresentation.update(
                errors, warnings, complete, mShowDiagnosticStatus, mWarningsOn);
        mDiagnosticsBadge.update(counts.errors, counts.warnings,
                mShowDiagnosticStatus && checking, mDarkTheme, failure != null);

    }

    /**
     * 自然内容高度最多 320dp；错误弹层自身再保证至少半屏，长列表仍可滚动。
     * Content height caps at 320dp; the popup also keeps half a screen and long lists scroll.
     */
    private void sizeProjectErrorList(ListView list) {
        if (mErrorsDialog == null || mErrorsAdapter == null || mErrorsAdapter.isAnimating()) return;
        mErrorsDialog.setCompactListHeight(compactListHeight(list, mErrorsAdapter));
    }

    /**
     * 两种源码列表都按实际行高决定紧凑视口，保留相同的 320dp 上限。
     * Both source lists size the compact viewport from real row height under the same 320dp cap.
     */
    private int compactListHeight(ListView list, android.widget.BaseAdapter adapter) {
        int width = list.getWidth() > 0 ? list.getWidth()
                : getResources().getDisplayMetrics().widthPixels;
        int widthSpec = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY);
        int heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
        int limit = dp(320);
        int height = list.getPaddingTop() + list.getPaddingBottom();
        View[] reuse = new View[adapter.getViewTypeCount()];
        for (int i = 0; i < adapter.getCount() && height < limit; i++) {
            int type = adapter.getItemViewType(i);
            View row = adapter.getView(i, reuse[type], list);
            reuse[type] = row;
            row.measure(widthSpec, heightSpec);
            height += row.getMeasuredHeight();
        }
        return Math.min(limit, height);
    }

    private String projectErrorPath(String path) {
        if (path == null) return getString(R.string.project_errors_project);
        if (mProjectRoot != null) {
            String prefix = mProjectRoot.getAbsolutePath() + File.separator;
            if (path.startsWith(prefix)) return path.substring(prefix.length());
        }
        return path;
    }

    /**
     * 把 ECJ 消息里引用的标识符、代码片段点亮，方便扫读长错误信息。
     * Highlight identifiers and snippets referenced in ECJ messages so long errors scan fast.
     */
    private CharSequence highlightedErrorMessage(String message) {
        return highlightedDiagnosticMessage(message, false);
    }

    private CharSequence highlightedDiagnosticMessage(String message, boolean warning) {
        android.text.SpannableString result = new android.text.SpannableString(message);
        int red = warning ? DiagnosticColors.WARNING : DiagnosticColors.ERROR;
        java.util.regex.Matcher symbol = ERROR_MESSAGE_SYMBOL.matcher(message);
        while (symbol.find()) {
            int start = symbol.start(1) >= 0 ? symbol.start(1) : symbol.start(2);
            int end = symbol.end(1) >= 0 ? symbol.end(1) : symbol.end(2);
            result.setSpan(new android.text.style.ForegroundColorSpan(red), start, end,
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            result.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD),
                    start, end, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        for (int i = 0; i < message.length(); i++) {
            char quote = message.charAt(i);
            if (quote != '\'' && quote != '"' && quote != '`') continue;
            int end = message.indexOf(quote, i + 1);
            if (end <= i + 1) continue;
            result.setSpan(new android.text.style.ForegroundColorSpan(red), i, end + 1,
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            result.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD),
                    i, end + 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            i = end;
        }
        return result;
    }

    private void showProjectErrors() {
        if (!mDiagnosticsOn) return;
        showProjectErrors(null, null);
    }

    private void showProjectErrors(java.util.List<JavaToolchain.Problem> problems, String heading) {
        if (isFinishing() || isDestroyed()) return;
        // 每次打开重新建列表窗口，
        // Rebuild the list window on each open,
        // 使主题与当前编辑文件的优先顺序同步。
        // so theme and the active file's priority order stay in sync.
        if (mErrorsDialog != null) mErrorsDialog.dismissImmediately();
        mBuildProblems = problems;
        mBuildErrorsTitle = heading;
        final ProjectErrorsDialog dialog = new ProjectErrorsDialog(this, mDarkTheme);
        mErrorsDialog = dialog;
        dialog.setDiagnosticContentStyle();
        final JavaToolchain.Problem[] pendingNavigation = new JavaToolchain.Problem[1];
        final File navigationProject = mProjectRoot;
        final long navigationGeneration = mProjectOperationGeneration;
        dialog.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
            @Override public void onDismiss(android.content.DialogInterface dismissed) {
                if (mErrorsDialog != dialog) return;
                if (mErrorsAdapter != null) mErrorsAdapter.dispose();
                mErrorsDialog = null;
                mErrorsAdapter = null;
                mBuildProblems = null;
                mBuildErrorsTitle = null;
                final JavaToolchain.Problem problem = pendingNavigation[0];
                if (problem == null || isFinishing() || isDestroyed()
                        || navigationGeneration != mProjectOperationGeneration
                        || (navigationProject == null ? mProjectRoot != null : !navigationProject.equals(mProjectRoot))) return;
                openFile(new File(problem.path));
                final TabModel.Tab<CodeEditorView> active = activeTabOrNull();
                if (active != null && problem.path.equals(active.path)) {
                    active.payload.requestFocus();
                    active.payload.post(new Runnable() {
                        @Override public void run() {
                            if (!isFinishing() && !isDestroyed() && activeTabOrNull() == active
                                    && navigationGeneration == mProjectOperationGeneration)
                                active.payload.revealSourcePositionCentered(
                                        Math.max(0, problem.line - 1), Math.max(0, problem.column - 1));
                        }
                    });
                }
            }
        });
        dialog.findViewById(R.id.project_errors_grip).setBackgroundResource(mDarkTheme
                ? R.drawable.bg_project_error_grip_dark : R.drawable.bg_project_error_grip);
        int color = getResources().getColor(mDarkTheme ? R.color.settings_title_dark : R.color.settings_title);
        TextView title = (TextView) dialog.findViewById(R.id.project_errors_title);
        TextView empty = (TextView) dialog.findViewById(R.id.project_errors_empty);
        title.setTextColor(color);
        empty.setTextColor(color);
        final ListView list = (ListView) dialog.findViewById(R.id.project_errors_list);
        mErrorsAdapter = new FileDiagnosticsAdapter(this, list, mDarkTheme,
                new FileDiagnosticsAdapter.Presentation() {
                    @Override public String relativePath(String path) {
                        return projectErrorPath(path);
                    }
                    @Override public CharSequence message(JavaToolchain.Problem problem) {
                        return highlightedDiagnosticMessage(problem.message, problem.warning);
                    }
                }, new Runnable() {
                    @Override public void run() {
                        if (mErrorsDialog == dialog) sizeProjectErrorList(list);
                    }
                });
        list.setAdapter(mErrorsAdapter);
        list.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int left, int top, int right, int bottom,
                    int oldLeft, int oldTop, int oldRight, int oldBottom) {
                if (mErrorsDialog == dialog && right > left && right - left != oldRight - oldLeft) {
                    sizeProjectErrorList(list);
                }
            }
        });
        list.setOnItemLongClickListener(new android.widget.AdapterView.OnItemLongClickListener() {
            @Override public boolean onItemLongClick(android.widget.AdapterView<?> parent,
                    View view, int position, long id) {
                if (position < 0 || position >= mErrorRows.size()
                        || !(mErrorRows.get(position) instanceof JavaToolchain.Problem)) return false;
                JavaToolchain.Problem problem = (JavaToolchain.Problem) mErrorRows.get(position);
                if (problem.warning) return true;
                if (problem.path == null || !problem.path.endsWith(".java") || problem.line <= 0) {
                    AppToast.show(MainActivity.this, R.string.quick_fix_unavailable,
                            AppToast.LENGTH_SHORT);
                    return true;
                }
                int at = TabModel.indexOf(mTabs, problem.path);
                CodeEditorView target = at < 0 ? null : mTabs.get(at).payload;
                requestQuickFixes(target, problem.path, -1, -1, problem);
                return true;
            }
        });
        list.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            @Override public void onItemClick(android.widget.AdapterView<?> parent, View view,
                    int position, long id) {
                if (position < 0 || position >= mErrorRows.size()) return;
                Object item = mErrorRows.get(position);
                if (item instanceof ProjectDiagnosticsModel.Section) {
                    final ProjectDiagnosticsModel.Section section = (ProjectDiagnosticsModel.Section) item;
                    final int top = view.getTop() - list.getPaddingTop();
                    final int headerPosition = position;
                    mErrorsAdapter.toggleSection(section, new Runnable() {
                        @Override public void run() {
                            if (!mCollapsedErrorFiles.add(section.key)) mCollapsedErrorFiles.remove(section.key);
                            refreshProjectErrorUi();
                            list.setSelectionFromTop(headerPosition, top);
                        }
                    });
                    return;
                }
                if (!(item instanceof JavaToolchain.Problem)) return;
                JavaToolchain.Problem problem = (JavaToolchain.Problem) mErrorRows.get(position);
                if (problem.path == null) return;
                pendingNavigation[0] = problem;
                dialog.dismiss();
            }
        });
        refreshProjectErrorUi();
        sizeProjectErrorList(list);
        dialog.show();
        refreshProjectErrorUi();
    }

    private void cancelQuickFixRequest() {
        ++mQuickFixGeneration;
        if (mQuickFixFuture != null) mQuickFixFuture.cancel(true);
        mQuickFixFuture = null;
        mQuickFixExecutor.purge();
        if (mQuickFixDialog != null) mQuickFixDialog.dismiss();
        mQuickFixDialog = null;
    }

    /**
     * 项目错误和选区共用同一份源码快照；分析与类型索引都在后台运行。
     * Errors and selection share one source snapshot; analysis and indexing run in the background.
     */
    private void requestQuickFixes(final CodeEditorView editor, final String path,
            final int selectionStart, final int selectionEnd, final JavaToolchain.Problem problem) {
        if ((problem != null && problem.warning) || (editor != null && editor.isReadOnly())) return;
        syncProjectSources(false);
        cancelQuickFixRequest();
        final long generation = mQuickFixGeneration;
        final ProjectSourceModel.Snapshot projectSnapshot = mProjectSources.snapshot();
        final EcjCompletionCore.Cancel cancelled = new EcjCompletionCore.Cancel() {
            @Override public boolean isCancelled() {
                return generation != mQuickFixGeneration
                        || projectSnapshot.revision() != mProjectSources.revision();
            }
        };
        final String snapshot = editor == null ? null : editor.getText();
        // 未打开标签的错误项也使用当前工程源码根，
        // Errors for unopened tabs also use the project source roots,
        // 不能依赖是否有活动编辑器。
        // never whether an editor is active.
        final String[] roots = ProjectClasspathSettings.roots(ToolchainJars.core(this),
                ToolchainJars.stubs(this), projectLibJars(), projectSourcePath());
        final android.app.AlertDialog progress = dialogBuilder()
                .setTitle(R.string.quick_fix_title)
                .setMessage(R.string.quick_fix_checking)
                .setNegativeButton(R.string.quick_fix_cancel, null).create();
        mQuickFixDialog = progress;
        progress.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
            @Override public void onDismiss(android.content.DialogInterface d) {
                if (generation == mQuickFixGeneration && mQuickFixDialog == progress)
                    cancelQuickFixRequest();
            }
        });
        progress.show();
        mQuickFixFuture = mQuickFixExecutor.submit(new Runnable() {
            @Override public void run() {
                final java.util.List<JavaQuickFix.Fix> fixes = new java.util.ArrayList<JavaQuickFix.Fix>();
                String failure = null;
                String analyzed = snapshot;
                try {
                    if (analyzed == null) analyzed = ProjectFiles.readText(new File(path))
                            .replace("\r\n", "\n").replace('\r', '\n');
                    int from = problem == null ? selectionStart
                            : sourceOffset(analyzed, problem.line - 1, Math.max(0, problem.column - 1));
                    int to = problem == null ? selectionEnd : from;
                    EcjResolveCore.Result resolved = EcjResolveCore.resolve(analyzed, roots, path,
                            projectSnapshot.withCurrentSource(path, analyzed), cancelled);
                    if (cancelled.isCancelled() || Thread.currentThread().isInterrupted()) return;
                    java.util.List<EcjDiagnosticsCore.Entry> diagnostics =
                            new java.util.ArrayList<EcjDiagnosticsCore.Entry>();
                    if (resolved != null) {
                        diagnostics.addAll(EcjResolveCore.syntaxProblems(resolved.compilationResult, analyzed));
                        diagnostics.addAll(EcjResolveCore.semanticProblems(resolved, analyzed));
                    } else diagnostics.addAll(EcjDiagnosticsCore.analyze(analyzed));
                    java.util.Set<String> seen = new java.util.HashSet<String>();
                    for (EcjDiagnosticsCore.Entry diagnostic : diagnostics) {
                        if (Thread.currentThread().isInterrupted()) return;
                        if (diagnostic.warning) continue;
                        boolean overlaps = problem == null
                                ? SelectionDiagnosticRange.overlaps(from, to, diagnostic.start, diagnostic.end)
                                : diagnostic.start == from;
                        if (!overlaps) continue;
                        for (JavaQuickFix.Fix fix : JavaQuickFix.find(analyzed, diagnostic.start,
                                diagnostic.end, diagnostic.message, roots, path, projectSnapshot, cancelled)) {
                            if (seen.add(fix.title + "\n" + fix.apply(analyzed))) fixes.add(fix);
                        }
                    }
                } catch (Exception exception) {
                    failure = exception.getMessage() == null
                            ? exception.getClass().getSimpleName() : exception.getMessage();
                }
                if (Thread.currentThread().isInterrupted()) return;
                final String source = analyzed;
                final String error = failure;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (generation != mQuickFixGeneration || isFinishing() || isDestroyed()) return;
                        // 主动结束进度窗口不取消已经完成的结果。
                        // Ending the progress window on purpose keeps finished results.
                        mQuickFixDialog = null;
                        progress.dismiss();
                        if (projectSnapshot.revision() != mProjectSources.revision()
                                || (editor != null && !source.equals(editor.getText()))) {
                            AppToast.show(MainActivity.this, R.string.quick_fix_stale,
                                    AppToast.LENGTH_SHORT);
                            return;
                        }
                        if (error != null || fixes.isEmpty()) {
                            mQuickFixDialog = dialogBuilder().setTitle(R.string.quick_fix_title)
                                    .setMessage(error == null ? getString(R.string.quick_fix_unavailable)
                                            : getString(R.string.quick_fix_failed, error))
                                    .setPositiveButton(R.string.action_ok, null).show();
                            return;
                        }
                        mQuickFixDialog = dialogBuilder().setTitle(R.string.quick_fix_title)
                                .setAdapter(new QuickFixAdapter(MainActivity.this, fixes, mDarkTheme),
                                        new android.content.DialogInterface.OnClickListener() {
                                    @Override public void onClick(android.content.DialogInterface d, int which) {
                                        if (generation != mQuickFixGeneration) return;
                                        if (projectSnapshot.revision() != mProjectSources.revision()) {
                                            AppToast.show(MainActivity.this, R.string.quick_fix_stale,
                                                    AppToast.LENGTH_SHORT);
                                            return;
                                        }
                                        JavaQuickFix.Fix fix = fixes.get(which);
                                        CodeEditorView target = editor;
                                        if (path != null) {
                                            if (mErrorsDialog != null) mErrorsDialog.dismiss();
                                            openFile(new File(path));
                                            TabModel.Tab<CodeEditorView> tab = activeTabOrNull();
                                            if (tab == null || !path.equals(tab.path)) return;
                                            target = tab.payload;
                                        }
                                        if (target == null) return;
                                        String replacement = fix.apply(target.getText());
                                        if (replacement == null || !target.applyQuickFix(
                                                fix.expectedSource, replacement, fix.cursorOffset)) {
                                            AppToast.show(MainActivity.this, R.string.quick_fix_stale,
                                                    AppToast.LENGTH_SHORT);
                                            return;
                                        }
                                        target.requestFocus();
                                    }
                                }).setNegativeButton(R.string.quick_fix_cancel, null).show();
                        // 候选自身提供圆角边界和按压反馈，
                        // Candidates draw their own rounded bounds and pressed feedback,
                        // 列表不再叠加系统分隔线。
                        // so the list drops system dividers.
                        mQuickFixDialog.getListView().setDivider(null);
                        mQuickFixDialog.getListView().setDividerHeight(0);
                    }
                });
            }
        });
    }

    private static int sourceOffset(String source, int line, int column) {
        int offset = 0;
        for (int i = 0; i < line; i++) {
            int newline = source.indexOf('\n', offset);
            if (newline < 0) return source.length();
            offset = newline + 1;
        }
        int end = source.indexOf('\n', offset);
        if (end < 0) end = source.length();
        return Math.min(end, offset + column);
    }

    /**
     * assets/java-core.jar 解包到 filesDir(一次, 按关键条目校验, 不硬编码大小)
     * Unpack assets/java-core.jar into filesDir once; key entries verify it, not a hardcoded size.
     */
    private void requestStoragePermission() {
        if (android.os.Build.VERSION.SDK_INT >= 23
                && checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] { android.Manifest.permission.WRITE_EXTERNAL_STORAGE }, 1);
        }
    }

    /**
     * 界面跟随编辑器主题: 工具栏、分隔线、输入框、空态、标签栏、侧边栏 一起切。
     * 浅深两套取值都在 colors.xml 与 drawable(两套 drawable 只在配色上不同), 代码只做"选一支"。
     * The UI follows the editor theme; toolbar, dividers, inputs and sidebar switch together.
     * Both palettes live in colors.xml and drawable (differing only in color); code picks one.
     */
    private void applyUiTheme() {
        boolean dark = settings() != null && settings().getThemeKind() == EditorTheme.THEME_DARK;
        mDarkTheme = dark;
        if (mDatabaseWorkspace != null) mDatabaseWorkspace.applyTheme(dark);
        // 工具栏(底色/标题字色/导航与菜单项图标/溢出菜单)一起跟主题:
        // The toolbar (backdrop, title color, icons, overflow menu) follows the theme:
        // 收口在 ToolbarTheme, 运行界面共用
        // It is centralized in ToolbarTheme and shared with the run UI.
        ToolbarTheme.applyEditor(this, mToolbar, dark);
        // 主题化会重设图标 tint: 禁用态(置灰)跟着落一次
        // Theming resets icon tint, so the disabled grey state lands again.
        refreshToolbarState();
        // 底部快捷插入栏: 底色跟着主题;
        // Bottom quick-key bar: its backdrop follows the theme;
        // 键的字色在充气时就取当前主题, 所以主题变了要重摆一次
        // key text colors are read at inflate time, so a theme change needs a rebuild.
        if (mKeysBar != null) {
            mKeysBar.setBackgroundColor(getResources().getColor(
                    dark ? R.color.toolbar_bg_dark : R.color.toolbar_bg_light));
            findViewById(R.id.editor_keys_divider).setBackgroundColor(getResources().getColor(
                    dark ? R.color.quick_keys_divider_dark : R.color.quick_keys_divider));
            rebuildQuickKeys();
        }
        findViewById(R.id.root).setBackgroundColor(getResources().getColor(
                dark ? R.color.window_bg_dark : R.color.window_bg));
        applySearchTheme(dark);
        TextView emptyTitle = (TextView) findViewById(R.id.editor_empty_title);
        TextView emptyHint = (TextView) findViewById(R.id.editor_empty_hint);
        int sub = getResources().getColor(dark ? R.color.tree_empty_text_dark
                : R.color.tree_empty_text);
        emptyTitle.setTextColor(sub);
        emptyHint.setTextColor(sub);
        // 保留标签圆角周围的工具栏底色; 搜索区外层由 AppBar 绘制。
        // Keep the toolbar backdrop around the tab corners; AppBar paints the search exterior.
        AppBar appbar = (AppBar) findViewById(R.id.appbar);
        appbar.setBackgroundColor(getResources().getColor(
                dark ? R.color.toolbar_bg_dark : R.color.toolbar_bg_light));
        appbar.setDarkTheme(dark);
        findViewById(R.id.tab_bar).setBackgroundResource(dark
                ? R.drawable.bg_tab_bar_dark : R.drawable.bg_tab_bar);
        findViewById(R.id.tab_bar_shadow).setBackgroundResource(dark
                ? R.drawable.bg_tab_bar_shadow_dark : R.drawable.bg_tab_bar_shadow);
        // 标签栏按主题重刷(改设置/纠错都不影响)
        // Refresh the tab bar for the theme; settings and diagnostics do not affect it.
        refreshTabs();
        mTreePanel.setDarkTheme(dark);        // 侧边栏浮层 / The sidebar overlay.
        if (mSidebarResizeHandle != null) mSidebarResizeHandle.setDarkTheme(dark);
        if (mDatabaseResizeHandle != null) mDatabaseResizeHandle.setDarkTheme(dark);
        if (mGitResizeHandle != null) mGitResizeHandle.setDarkTheme(dark);
        // 右上诊断入口同步主题。
        // The top-right diagnostics entry follows the theme.
        refreshProjectErrorUi();
        IconButtonStyle.applyTree(findViewById(R.id.root), dark);
        if (mDatabaseFloatingButton != null) mDatabaseFloatingButton.setDarkTheme(dark);
        if (mFileTreeFloatingButton != null) mFileTreeFloatingButton.setDarkTheme(dark);
        if (mGitFloatingButton != null) mGitFloatingButton.setDarkTheme(dark);
        if (mGitWorkspace != null) mGitWorkspace.setDarkTheme(dark);
    }

    /**
     * 只有可见的 Tab 键可以让活动编辑器在 Activity DOWN 期间保留预览。
     * Only a visible Tab key may keep the active editor's preview through Activity DOWN.
     */
    private boolean isQuickTabTouch(View view, float rawX, float rawY) {
        if (view == null || !view.isShown() || !view.isEnabled()) return false;
        if (QuickKeys.TAB.equals(view.getTag())) {
            android.graphics.Rect bounds = new android.graphics.Rect();
            if (!view.getLocalVisibleRect(bounds)) return false;
            int[] location = new int[2];
            view.getLocationOnScreen(location);
            bounds.offset(location[0] - view.getScrollX(), location[1] - view.getScrollY());
            return rawX >= bounds.left && rawX < bounds.right && rawY >= bounds.top && rawY < bounds.bottom;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++)
                if (isQuickTabTouch(group.getChildAt(i), rawX, rawY)) return true;
        }
        return false;
    }

    private View createQuickKey(android.view.LayoutInflater inflater, ViewGroup parent, String token,
            int color, View.OnClickListener insert) {
        boolean tab = QuickKeys.TAB.equals(token);
        View key = inflater.inflate(tab ? R.layout.item_quick_tab : R.layout.item_quick_key, parent, false);
        if (tab) ((ImageView) key).setImageTintList(android.content.res.ColorStateList.valueOf(color));
        else {
            ((TextView) key).setText(QuickKeys.displayText(token));
            ((TextView) key).setTextColor(color);
        }
        key.setTag(token);
        key.setContentDescription(token);
        key.setOnClickListener(insert);
        key.setBackgroundResource(mDarkTheme ? R.drawable.bg_quick_key_ripple_dark : R.drawable.bg_quick_key_ripple);
        return key;
    }

    /**
     * 两种布局都以固定的 Tab 图标开头, 其后是可配置的符号键。
     * Both layouts begin with a fixed Tab icon, followed by the configurable symbol keys.
     */
    private void rebuildQuickKeys() {
        android.view.ViewGroup keys = (android.view.ViewGroup) findViewById(R.id.editor_keys);
        LinearLayout grid = (LinearLayout) findViewById(R.id.editor_keys_grid);
        if (keys == null || grid == null) return;
        mQuickKeysDragging = false;
        cancelQuickKeysAnimation();
        if (mKeysBar instanceof QuickKeysContainer)
            ((QuickKeysContainer) mKeysBar).setOnDragListener((QuickKeysContainer.OnDragListener) null);
        keys.removeAllViews();
        grid.removeAllViews();
        java.util.List<String> list = QuickKeys.parse(getSharedPreferences(PREFS, MODE_PRIVATE)
                .getString(KEY_QUICK_KEYS, null));
        android.view.LayoutInflater inflater = android.view.LayoutInflater.from(this);
        android.view.View.OnClickListener ins = new android.view.View.OnClickListener() {
            @Override public void onClick(android.view.View v) {
                if (!(v.getTag() instanceof String)) return;
                String token = (String) v.getTag();
                String text = QuickKeys.textToInsert(token);
                EditText input = focusedSearchInput();
                if (input != null) {
                    int start = input.getSelectionStart(), end = input.getSelectionEnd();
                    if (start < 0 || end < 0) start = end = input.length();
                    int left = Math.min(start, end), right = Math.max(start, end);
                    input.getText().replace(left, right, text);
                    input.setSelection(left + text.length());
                } else if (mEditor != null) {
                    if (QuickKeys.TAB.equals(token)) mEditor.insertQuickTab();
                    else mEditor.insertTextAtCursor(text);
                }
            }
        };
        int color = getResources().getColor(mDarkTheme ? R.color.icon_dark : R.color.icon_light);
        int barWidth = mKeysBar != null && mKeysBar.getWidth() > 0
                ? mKeysBar.getWidth() : getResources().getDisplayMetrics().widthPixels;
        int gridWidth = Math.max(1, barWidth
                - (mKeysBar != null ? mKeysBar.getPaddingLeft() + mKeysBar.getPaddingRight() : 0));
        // 两种模式共用 FrameLayout 宽度。GONE 的横向视口可能保留
        // Both modes share the FrameLayout width. A GONE horizontal viewport may retain
        // 旋转前的宽度, 不能拿它当排布依据。
        // its pre-rotation width, so do not use it as the packing source.
        int available = Math.max(1, gridWidth - grid.getPaddingLeft() - grid.getPaddingRight());
        int uniformKeyWidth = Math.min(available,
                getResources().getDimensionPixelSize(R.dimen.key_width));
        QuickKeyRows packing = new QuickKeyRows(available, uniformKeyWidth);
        LinearLayout row = null;
        int rowIndex = -1;
        for (int i = 0; i < list.size(); i++) {
            View key = createQuickKey(inflater, keys, list.get(i), color, ins);
            keys.addView(key, new LinearLayout.LayoutParams(uniformKeyWidth,
                    getResources().getDimensionPixelSize(R.dimen.key_height)));

            View expandedKey = createQuickKey(inflater, grid, list.get(i), color, ins);
            int width = uniformKeyWidth;
            int nextRow = packing.append(width);
            if (row == null || nextRow != rowIndex) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setMinimumHeight(getResources().getDimensionPixelSize(R.dimen.key_grid_row_height));
                row.setGravity(Gravity.CENTER_VERTICAL);
                grid.addView(row, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                rowIndex = nextRow;
            }
            row.addView(expandedKey, new LinearLayout.LayoutParams(
                    packing.itemWidth(width), getResources().getDimensionPixelSize(R.dimen.key_height)));
        }
        // 自定义键表可以很长，展开区最多占屏幕三分之一，
        // The custom key list can be long; the expanded area takes at most a third of the screen.
        // 更多行可在栏内滚动。
        // Extra rows scroll inside the bar.
        keys.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        mQuickKeysCollapsedHeight = Math.max(getResources().getDimensionPixelSize(R.dimen.key_toggle_height),
                keys.getMeasuredHeight());
        grid.measure(View.MeasureSpec.makeMeasureSpec(gridWidth, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        View content = findViewById(android.R.id.content);
        int visibleHeight = content != null && content.getHeight() > 0
                ? content.getHeight() - content.getPaddingTop() - content.getPaddingBottom()
                : getResources().getDisplayMetrics().heightPixels;
        // 内容或宽度变了；只重算一次既有视口。
        // Content or width changed; recompute the existing viewport once.
        mQuickKeysViewportHeight = 0;
        updateQuickKeysViewportHeight(visibleHeight);
        if (mKeysBar instanceof QuickKeysContainer) {
            ((QuickKeysContainer) mKeysBar).setOnSwipeListener(new QuickKeysContainer.OnSwipeListener() {
                @Override public void onSwipe(boolean expanded) { setQuickKeysExpanded(expanded); }
            });
            ((QuickKeysContainer) mKeysBar).setOnDragListener(new QuickKeysContainer.OnDragListener() {
                @Override public void onDragBegin() {
                    cancelQuickKeysAnimation();
                    mQuickKeysDragging = true;
                    mQuickKeysDragWasExpanded = mQuickKeysExpanded;
                    mQuickKeysDragStartHeight = Math.max(quickKeysCollapsedHeight(), mKeysBar.getHeight());
                    mQuickKeysDragHeight = mQuickKeysDragStartHeight;
                    findViewById(R.id.editor_keys_scroll).setVisibility(View.GONE);
                    View expandedKeys = findViewById(R.id.editor_keys_expanded_scroll);
                    expandedKeys.setVisibility(View.VISIBLE);
                    if (!mQuickKeysDragWasExpanded) expandedKeys.scrollTo(0, 0);
                    applyQuickKeysHeight(mQuickKeysDragHeight);
                }
                @Override public void onDragProgress(float deltaUp) {
                    if (!mQuickKeysDragging) return;
                    mQuickKeysDragHeight = QuickKeysDragGeometry.height(mQuickKeysDragStartHeight,
                            deltaUp, quickKeysCollapsedHeight(), quickKeysExpandedHeight());
                    applyQuickKeysHeight(mQuickKeysDragHeight);
                }
                @Override public void onDragEnd(float velocityUp, boolean cancelled) {
                    if (!mQuickKeysDragging) return;
                    mQuickKeysDragging = false;
                    boolean expanded = QuickKeysDragGeometry.expanded(mQuickKeysDragHeight,
                            velocityUp, android.view.ViewConfiguration.get(MainActivity.this)
                                    .getScaledMinimumFlingVelocity(),
                            quickKeysCollapsedHeight(), quickKeysExpandedHeight(),
                            mQuickKeysDragWasExpanded, cancelled);
                    setQuickKeysExpanded(expanded, true);
                }
            });
        }
        setQuickKeysExpanded(mQuickKeysExpanded, false);
    }

    /**
     * 视口尺寸变化只改高度上限, 不改键实例或当前输入。
     * A viewport resize changes the cap, never the key instances or active input.
     */
    private void updateQuickKeysViewportHeight(int visibleHeight) {
        if (visibleHeight <= 0 || visibleHeight == mQuickKeysViewportHeight) return;
        View expanded = findViewById(R.id.editor_keys_expanded_scroll);
        View grid = findViewById(R.id.editor_keys_grid);
        if (expanded == null || grid == null) return;
        mQuickKeysViewportHeight = visibleHeight;
        int height = Math.max(quickKeysCollapsedHeight(), Math.min(grid.getMeasuredHeight(),
                Math.max(quickKeysCollapsedHeight(), visibleHeight / 3)));
        ViewGroup.LayoutParams params = expanded.getLayoutParams();
        if (params.height == height) return;
        params.height = height;
        expanded.setLayoutParams(params);
        if (mQuickKeysExpanded && !mQuickKeysDragging && mQuickKeysAnimator == null)
            applyQuickKeysHeight(height);
    }

    private int quickKeysCollapsedHeight() {
        return Math.max(mQuickKeysCollapsedHeight,
                getResources().getDimensionPixelSize(R.dimen.key_toggle_height));
    }

    private int quickKeysExpandedHeight() {
        View grid = findViewById(R.id.editor_keys_expanded_scroll);
        return Math.max(quickKeysCollapsedHeight(), grid == null ? 0 : grid.getLayoutParams().height);
    }

    private void applyQuickKeysHeight(int height) {
        if (mKeysBar == null) return;
        ViewGroup.LayoutParams lp = mKeysBar.getLayoutParams();
        if (lp.height == height) return;
        lp.height = height;
        mKeysBar.setLayoutParams(lp);
    }

    private void cancelQuickKeysAnimation() {
        if (mQuickKeysAnimator == null) return;
        android.animation.ValueAnimator old = mQuickKeysAnimator;
        mQuickKeysAnimator = null;
        old.cancel();
    }

    private void setQuickKeysExpanded(boolean expanded) {
        setQuickKeysExpanded(expanded, true);
    }

    private void setQuickKeysExpanded(boolean expanded, boolean animate) {
        mQuickKeysExpanded = expanded;
        View collapsed = findViewById(R.id.editor_keys_scroll);
        View grid = findViewById(R.id.editor_keys_expanded_scroll);
        if (mKeysBar == null || collapsed == null || grid == null) return;
        if (mKeysBar instanceof QuickKeysContainer) ((QuickKeysContainer) mKeysBar).setExpanded(expanded);
        mKeysBar.setContentDescription(getString(expanded
                ? R.string.quick_keys_collapse : R.string.quick_keys_expand));
        int fromHeight = mKeysBar.getHeight();
        cancelQuickKeysAnimation();
        final int targetHeight = expanded ? quickKeysExpandedHeight() : quickKeysCollapsedHeight();
        if (!animate || mKeysBar.getVisibility() != View.VISIBLE || fromHeight <= 0
                || fromHeight == targetHeight) {
            collapsed.setVisibility(expanded ? View.GONE : View.VISIBLE);
            grid.setVisibility(expanded ? View.VISIBLE : View.GONE);
            applyQuickKeysHeight(targetHeight);
            return;
        }

        final View collapsedKeys = collapsed;
        final View expandedKeys = grid;
        // 展开内容在动画落定之前一直被移动中的栏裁剪。
        // The expanded content stays clipped by the moving bar until it settles.
        collapsed.setVisibility(View.GONE);
        grid.setVisibility(View.VISIBLE);
        final android.animation.ValueAnimator animator =
                android.animation.ValueAnimator.ofInt(fromHeight, targetHeight);
        mQuickKeysAnimator = animator;
        animator.setDuration(180L);
        animator.setInterpolator(new android.view.animation.DecelerateInterpolator());
        animator.addUpdateListener(new android.animation.ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(android.animation.ValueAnimator animation) {
                if (mQuickKeysAnimator != animator) return;
                applyQuickKeysHeight(((Integer) animation.getAnimatedValue()).intValue());
            }
        });
        animator.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator animation) {
                if (mQuickKeysAnimator != animator) return;
                mQuickKeysAnimator = null;
                collapsedKeys.setVisibility(mQuickKeysExpanded ? View.GONE : View.VISIBLE);
                expandedKeys.setVisibility(mQuickKeysExpanded ? View.VISIBLE : View.GONE);
                // 动画运行期间 insets 或旋转可能已经改变了视口。
                // Insets or rotation may have changed the viewport while this animation ran.
                applyQuickKeysHeight(mQuickKeysExpanded ? quickKeysExpandedHeight() : quickKeysCollapsedHeight());
            }
        });
        animator.start();
    }

    /**
     * 底部快捷插入栏只跟随主窗口的键盘会话；对话框输入不显示主页面快捷栏。
     * API30 起用真实 IME 可见性；旧版合并当前 insets 与可见区域信号。
     * 全屏内容由 EditorWindowInsets 避让键盘，不通过根视图高度差判断。
     * The quick-key bar follows the main window keyboard session only; dialog input hides it.
     * From API 30 real IME visibility is used; older versions merge insets and visible signals.
     * EditorWindowInsets moves full-screen content above the keyboard, not by root height delta.
     */
    private void watchKeyboard() {
        final android.view.View root = findViewById(android.R.id.content);
        if (root == null) return;
        mEditorWindowInsets = new EditorWindowInsets(root);
        final float density = getResources().getDisplayMetrics().density;
        final int dp80 = (int) (80 * density);
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override public android.view.WindowInsets onApplyWindowInsets(android.view.View v,
                    android.view.WindowInsets insets) {
                mKeyboardInsets = insets;
                mEditorWindowInsets.apply(insets);
                final int navigationInset = mEditorWindowInsets.navigationBarInset();
                eachEditor(editor -> editor.setNavigationBarInset(navigationInset));
                syncSidebarNavigationInsets();
                updateKeyboardState(root, insets, dp80);
                return insets;
            }
        });
        root.getViewTreeObserver().addOnGlobalLayoutListener(
                new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                    @Override public void onGlobalLayout() {
                        android.view.WindowInsets current = android.os.Build.VERSION.SDK_INT >= 23
                                ? root.getRootWindowInsets() : mKeyboardInsets;
                        updateKeyboardState(root, current != null ? current : mKeyboardInsets, dp80);
                        updateQuickKeysViewportHeight(root.getHeight()
                                - root.getPaddingTop() - root.getPaddingBottom());
                        updateFindPanelLayout();
                    }
                });
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        mMainWindowFocused = hasFocus;
        if (!hasFocus) {
            applyKeyboardState(mKeyboardWasUp);
            return;
        }
        ToolbarTheme.applyNavigationBar(this, mDarkTheme, true);
        View root = findViewById(android.R.id.content);
        if (root == null) { applyKeyboardState(mKeyboardWasUp); return; }
        // 本窗口不活跃期间，导航模式可能已在设置里改变。
        // Navigation mode may have changed in Settings while this window was inactive.
        root.requestApplyInsets();
        android.view.WindowInsets current = android.os.Build.VERSION.SDK_INT >= 23
                ? root.getRootWindowInsets() : mKeyboardInsets;
        updateKeyboardState(root, current != null ? current : mKeyboardInsets, dp(80));
    }

    /**
     * 只提交一次当前 IME 采样；adjustResize 给出的 0 不能覆盖可见的窗口框。
     * Submit one current IME sample; an adjustResize zero cannot override a visible frame.
     */
    private void updateKeyboardState(View root, android.view.WindowInsets insets, int dp80) {
        if (android.os.Build.VERSION.SDK_INT >= 30 && insets != null) {
            applyKeyboardState(insets.isVisible(android.view.WindowInsets.Type.ime()));
            return;
        }
        android.graphics.Rect frame = new android.graphics.Rect();
        root.getWindowVisibleDisplayFrame(frame);
        int screenH = getResources().getDisplayMetrics().heightPixels;
        boolean upFromFrame = SoftKeyboard.isUp(screenH, frame.bottom, frame.top,
                SoftKeyboard.threshold(screenH, dp80));
        boolean upFromInsets = insets != null
                && SoftKeyboard.isUpFromIme(insets.getSystemWindowInsetBottom(), dp80);
        applyKeyboardState(upFromFrame || upFromInsets);
    }

    /**
     * 把原始 IME 可见性与主窗口聚焦时显示的快捷栏分开记录。
     * Keep raw IME visibility separate from the focused main window's visible shortcut bar.
     */
    private void applyKeyboardState(boolean up) {
        mKeyboardWasUp = up;
        boolean shown = up && mMainWindowFocused && mEditor != null;
        if (shown == mQuickKeysShown) return;
        mQuickKeysShown = shown;
        if (mKeysBar != null) {
            if (!shown) {
                // 先复位再隐藏: 可见性变化会同步取消进行中的拖动。
                // Reset before hiding: visibility cancels an active drag synchronously.
                mQuickKeysDragging = false;
                mQuickKeysExpanded = false;
                cancelQuickKeysAnimation();
                setQuickKeysExpanded(false, false);
            }
            mKeysBar.setVisibility(shown ? View.VISIBLE : View.GONE);
        }
    }

    /**
     * 「菜单」PopupMenu: 低频功能集中入口, 动态标签显示当前状态
     * Menu popup: one entry for low-frequency actions, its dynamic label showing current state.
     */
    // 运行 / 打包(复用应用内工具链)
    // Run / package (reuses the in-app toolchain).

    /**
     * 项目源目录: 由 jide.json 的 src 决定(没配置时退回"项目下的 src, 否则项目根")
     * Project source dir: jide.json src, or src under the project, or the root.
     */
    private File projectSourceDir() {
        if (mProjectRoot == null) return null;
        if (mProjectConfig != null) {
            File src = mProjectConfig.srcDir(mProjectRoot);
            if (src != null && src.isDirectory()) return src;
        }
        File fallback = new File(mProjectRoot, "src");
        return fallback.isDirectory() ? fallback : mProjectRoot;
    }

    private ProjectConfig savedProjectConfig() {
        ProjectConfig saved = ProjectConfig.read(mProjectRoot);
        return saved == null ? ProjectConfig.defaults() : saved;
    }

    /**
     * 点运行: 保存全部修改 -> 选择入口 -> 编译检查 -> 打开控制台。
     * Run: save all changes, pick the entry, compile and check, then open the console.
     *
     * 代码有错就在编辑器底部弹层报错，不打开运行界面; 没错了才进控制台。
     * 项目固定运行目录中的编译产物顺手交给控制台复用 ——
     * 检查用的就是待运行的那份 class, 不重复编译。
     * Code errors open the bottom error popup instead of the run UI; the console opens when clean.
     * Compiled classes from the fixed run dir are handed to the console;
     * the check reuses the exact classes that run, with no second compile.
     */
    private void openConsole() {
        if (gitWorktreeBusy()) { showGitBusy(); return; }
        if (mRunCheckInProgress || mPackInProgress) return;
        if (mProjectRoot == null) {
            AppToast.show(this, R.string.no_project, AppToast.LENGTH_SHORT);
            return;
        }
        // 点运行先把所有已修改的文件落盘:
        // Run first writes every modified file to disk:
        // 编译读的是磁盘, 不落盘就是跑旧代码
        // compiling reads the disk, so unsaved edits run stale code.
        if (!saveAllBeforeRun()) return;
        final String vmOptions = savedProjectConfig().vmOptions;
        try {
            ProgramVmOptions.parse(vmOptions);
        } catch (IllegalArgumentException invalid) {
            showProjectErrors(java.util.Collections.singletonList(
                    new JavaToolchain.Problem(null, 0, invalid.getMessage())), getString(R.string.run_failed_title));
            return;
        }
        final TabModel.Tab<CodeEditorView> runTab = activeTabOrNull();
        final String currentFilePath = runTab == null || runTab.payload == null ? null : runTab.path;
        final File project = mProjectRoot;
        final long operationGeneration = mProjectOperationGeneration;
        final File src = projectSourceDir();
        if (src == null || !src.isDirectory()) {
            showProjectErrors(java.util.Collections.singletonList(new JavaToolchain.Problem(null, 0,
                    getString(R.string.console_no_src, String.valueOf(src)))), getString(R.string.run_failed_title));
            return;
        }
        final File runWork = com.jide.app.toolchain.ProjectRunFiles.directory(project);
        final File classes = new File(runWork, "classes");
        final String[] libraries = projectLibJars().toArray(new String[0]);
        final String stubs = ToolchainJars.stubs(this);
        final String runCore = ToolchainJars.core(this);
        mRunCheckInProgress = true;
        selectProjectMain(project,src,runCore,stubs,libraries,currentFilePath,true,operationGeneration,
                new ProjectMainReady(){
            @Override public void onPicked(final String selectedMain, final String[] dependencies){
                if(selectedMain==null||selectedMain.isEmpty()){mRunCheckInProgress=false;return;}
                final android.app.ProgressDialog pd = progressDialog(
                        R.string.action_run, R.string.console_status_compile);
                final com.jide.app.toolchain.ProjectRunFiles.Lease runLease;
                try {
                    runLease = com.jide.app.toolchain.ProjectRunFiles.tryAcquire(project);
                } catch (java.io.IOException failure) {
                    mRunCheckInProgress = false;
                    showProjectErrors(java.util.Collections.singletonList(new JavaToolchain.Problem(null, 0,
                            failure.toString())), getString(R.string.run_failed_title));
                    return;
                }
                if (runLease == null) {
                    mRunCheckInProgress = false;
                    AppToast.show(MainActivity.this, R.string.run_previous_busy, AppToast.LENGTH_SHORT);
                    return;
                }
                mRunCheckInProgress = true;
                mOperationProgress.add(pd);
                try {
                    pd.show();
                } catch (RuntimeException failure) {
                    mRunCheckInProgress = false;
                    mOperationProgress.remove(pd);
                    runLease.close();
                    throw failure;
                }
                final boolean preserveVariableNames = getSharedPreferences(PREFS, MODE_PRIVATE)
                        .getBoolean(SettingsActivity.KEY_PRESERVE_VARIABLE_NAMES, false);
                new Thread(new Runnable() {
                    @Override public void run() {
                        JavaToolchain.Step compiled;
                        try {
                            com.jide.app.toolchain.ProjectRunFiles.prepare(project);
                            compiled = com.jide.app.toolchain.ProjectBuildCache.compile(project, src, classes,
                                    runCore, projectCompileRoots(stubs, dependencies), preserveVariableNames);
                            if(compiled.ok&&!ProjectRunner.findRunMainClasses(
                                    com.jide.app.toolchain.ProjectBuildCache.runClasses(project,classes)).contains(selectedMain))
                                compiled=new JavaToolchain.Step(false,compiled.log+getString(R.string.project_main_changed)+"\n");
                        } catch (Throwable failure) {
                            java.io.StringWriter trace = new java.io.StringWriter();
                            failure.printStackTrace(new java.io.PrintWriter(trace));
                            compiled = new JavaToolchain.Step(false, trace.toString());
                        }
                        final JavaToolchain.Step c = compiled;
                        RunLogDump.write(MainActivity.this, "==== 运行前编译 ====\n" + c.log);
                        runOnUiThread(new Runnable() {
                            @Override public void run() {
                                mRunCheckInProgress = false;
                                if (pd.isShowing()) pd.dismiss();
                                mOperationProgress.remove(pd);
                                if (isFinishing() || isDestroyed() || operationGeneration != mProjectOperationGeneration
                                        || !project.equals(mProjectRoot)) {
                                    runLease.close();
                                    return;
                                }
                                if (!c.ok) {
                                    runLease.close();
                                    showCompileErrors(c);
                                    // 有错: 停在编辑器里改代码, 不进运行界面
                                    // On errors, fix code in the editor, not the run UI.
                                    return;
                                }
                                try {
                                    startActivity(new android.content.Intent(MainActivity.this,
                                        ConsoleActivity.class)
                                        .putExtra(ConsoleActivity.EXTRA_PROJECT, project.getAbsolutePath())
                                        .putExtra(ConsoleActivity.EXTRA_SOURCE, src.getAbsolutePath())
                                        .putExtra(ConsoleActivity.EXTRA_DEPS, dependencies)
                                        .putExtra(ConsoleActivity.EXTRA_CLASSES, classes.getAbsolutePath())
                                        .putExtra(ConsoleActivity.EXTRA_CURRENT_FILE, currentFilePath)
                                        .putExtra(ConsoleActivity.EXTRA_MAIN, selectedMain)
                                        .putExtra(ConsoleActivity.EXTRA_VM_OPTIONS, vmOptions)
                                        .putExtra(ConsoleActivity.EXTRA_PRESERVE_VARIABLE_NAMES,
                                                preserveVariableNames)
                                        .putExtra(ConsoleActivity.EXTRA_RUN_LEASE, runLease.id));
                                } catch (RuntimeException failure) {
                                    runLease.close();
                                    showProjectErrors(java.util.Collections.singletonList(new JavaToolchain.Problem(null, 0,
                                            failure.toString())), getString(R.string.run_failed_title));
                                }
                            }
                        });
                    }
                }, "run-check").start();
            }
        });
    }

    private boolean projectMainSelectionCurrent(File project,File src,long operationGeneration){
        return !isFinishing()&&!isDestroyed()&&!gitWorktreeBusy()
                &&operationGeneration==mProjectOperationGeneration&&project.equals(mProjectRoot)
                &&src.equals(projectSourceDir());
    }

    private interface ProjectMainReady {
        void onPicked(String main, String[] dependencies);
    }

    private static String[] projectCompileRoots(String stubs, String[] dependencies) {
        String[] roots = new String[dependencies.length + 1];
        roots[0] = stubs;
        System.arraycopy(dependencies, 0, roots, 1, dependencies.length);
        return roots;
    }

    /**
     * 先只解析源码声明不产出字节码, 编译前再确定入口选择。
     * Resolve source declarations without bytecode output, then settle selection before compiling.
     */
    private void selectProjectMain(final File project,final File src,final String core,final String stubs,
            final String[] libraries,
            final String currentFilePath,final boolean running,final long operationGeneration,
            final ProjectMainReady callback){
        final String[] roots = projectCompileRoots(stubs, libraries);
        final android.app.ProgressDialog progress=progressDialog(running?R.string.action_run:R.string.pack_title,
                R.string.project_main_scanning);
        mOperationProgress.add(progress);
        try{progress.show();}catch(RuntimeException failed){
            mOperationProgress.remove(progress);callback.onPicked(null, null);throw failed;
        }
        new Thread(()->{
            ProjectRunner.SourceMains found=null;Throwable failure=null;
            try{found=ProjectRunner.findSourceMainClasses(project,src,core,roots,
                    currentFilePath==null?null:new File(currentFilePath));}catch(Throwable failed){failure=failed;}
            final ProjectRunner.SourceMains candidates=found;final Throwable problem=failure;
            runOnUiThread(()->{
                if(progress.isShowing())progress.dismiss();mOperationProgress.remove(progress);
                if(!projectMainSelectionCurrent(project,src,operationGeneration)){callback.onPicked(null, null);return;}
                if(problem!=null||candidates==null){
                    callback.onPicked(null, null);
                    showProjectErrors(java.util.Collections.singletonList(new JavaToolchain.Problem(null,0,
                            String.valueOf(problem))),getString(running?R.string.run_failed_title:R.string.pack_failed_title));
                    return;
                }
                if(running&&candidates.mains.isEmpty()){
                    callback.onPicked(null, null);
                    showProjectErrors(java.util.Collections.singletonList(new JavaToolchain.Problem(null,0,
                            getString(R.string.run_no_main_msg))),getString(R.string.run_failed_title));return;
                }
                String automatic = running ? MainPick.resolveForRun(candidates.mains,candidates.preferred)
                        : MainPick.resolve(candidates.mains);
                String choiceKey = automatic == MainPick.ASK
                        ? "project.main:" + ProjectSourceModel.normalizePath(project.getPath()) : null;
                MainPicker.Callback selected=main->{
                    mProjectMainDialog = null;
                    boolean validMain = candidates.mains.isEmpty() ? MainPick.NONE.equals(main)
                            : main != null && !main.isEmpty() && candidates.mains.contains(main);
                    if (!validMain || !projectMainSelectionCurrent(project,src,operationGeneration)) {
                        callback.onPicked(null, null);return;
                    }
                    // 确认后用源码快照解析, 编译前再核对一次。
                    // Resolve with the confirmed snapshot, then check it again before compiling.
                    if (libraries.length > 0) {
                        progress.setMessage(getString(R.string.project_libraries_scanning));
                        mOperationProgress.add(progress);
                        try { progress.show(); }
                        catch (RuntimeException failed) {
                            mOperationProgress.remove(progress);
                            callback.onPicked(null, null);
                            throw failed;
                        }
                    }
                    new Thread(()->{
                        String[] required = null;
                        try {
                            if (candidates.isCurrent()) {
                                required = candidates.requiredLibraries(libraries);
                                if (libraries.length > 0 && !candidates.isCurrent()) required = null;
                            }
                        // 输入已过期或无法读取。
                        // Stale or unreadable inputs.
                        } catch (java.io.IOException | RuntimeException failed) { }
                        final String[] dependencies = required;
                        runOnUiThread(()->{
                            if (libraries.length > 0) {
                                if (progress.isShowing()) progress.dismiss();
                                mOperationProgress.remove(progress);
                            }
                            if(!projectMainSelectionCurrent(project,src,operationGeneration)){callback.onPicked(null, null);return;}
                            if(dependencies == null){
                                callback.onPicked(null, null);
                                showProjectErrors(java.util.Collections.singletonList(new JavaToolchain.Problem(null,0,
                                        getString(R.string.project_main_changed))),
                                        getString(running?R.string.run_failed_title:R.string.pack_failed_title));return;
                            }
                            if (choiceKey != null) getSharedPreferences(PREFS, MODE_PRIVATE)
                                    .edit().putString(choiceKey, main).apply();
                            callback.onPicked(main, dependencies);
                        });
                    },"project-main-check").start();
                };
                if (automatic != MainPick.ASK) selected.onPicked(automatic);
                else try {
                    String remembered = getSharedPreferences(PREFS, MODE_PRIVATE).getString(choiceKey, null);
                    mProjectMainDialog = MainPicker.ask(MainActivity.this, dialogBuilder(), candidates.mains,
                            running, remembered, selected);
                } catch (RuntimeException failed) { callback.onPicked(null, null); throw failed; }
            });
        },"project-main-scan").start();
    }

    /**
     * 全量结构化编译错误使用同款可折叠底部列表，日志只作环境故障的后备。
     * Structured compile errors use the same collapsible list; logs cover environment failures.
     */
    private void showCompileErrors(JavaToolchain.Step compilation) {
        java.util.List<JavaToolchain.Problem> errors = new java.util.ArrayList<JavaToolchain.Problem>();
        for (JavaToolchain.Problem problem : compilation.problems)
            if (!problem.warning) errors.add(problem);
        if (errors.isEmpty()) errors.add(new JavaToolchain.Problem(null, 0, compilation.log));
        mCollapsedErrorFiles.clear();
        showProjectErrors(errors, getString(R.string.run_errors_title));
    }

    /**
     * 打包为 jar: 选择入口 -> 编译 -> 写标准 jar(带 Main-Class) 到项目下的 out/
     * Package a jar: pick the entry, compile, then write a standard jar with Main-Class to out/.
     */
    private void buildJar() {
        if (gitWorktreeBusy()) { showGitBusy(); return; }
        if (mPackInProgress || mRunCheckInProgress) return;
        if (mProjectRoot == null) {
            AppToast.show(this, R.string.no_project, AppToast.LENGTH_SHORT);
            return;
        }
        // 打包同样按磁盘上的源码来(编译 + 扫 main 入口),
        // Packaging also works from disk sources (compile plus main scanning),
        // 所以先落盘 —— 与运行同一收口
        // so it saves first, through the same path as run.
        if (!saveAllBeforeRun()) return;
        final String vmOptions = savedProjectConfig().vmOptions;
        final File src = projectSourceDir();
        final File project = mProjectRoot;
        final long operationGeneration = mProjectOperationGeneration;
        final File jar = new File(new File(project, "out"), project.getName() + ".jar");
        final File classes = new File(project, "out/build/classes");
        final String[] libraries = projectLibJars().toArray(new String[0]);
        final String stubs = ToolchainJars.stubs(this);
        final String core = ToolchainJars.core(this);
        mPackInProgress = true;
        selectProjectMain(project,src,core,stubs,libraries,null,false,operationGeneration,
                new ProjectMainReady(){
            @Override public void onPicked(final String selectedMain, final String[] dependencies){
                if(selectedMain==null){mPackInProgress=false;return;}
                final android.app.ProgressDialog pd = progressDialog(
                        R.string.pack_title, R.string.pack_stage_compile);
                mOperationProgress.add(pd);
                try{pd.show();}catch(RuntimeException failed){
                    mOperationProgress.remove(pd);mPackInProgress=false;throw failed;
                }
                final boolean preserveVariableNames = getSharedPreferences(PREFS, MODE_PRIVATE)
                        .getBoolean(SettingsActivity.KEY_PRESERVE_VARIABLE_NAMES, false);
                // 选择在编译前确定；成功的编译产物直接用于打包。
                // Selection settles before compiling; successful classes are reused for packaging.
                new Thread(new Runnable() {
                    @Override public void run() {
                        JarBuildPreparation.Result found=null;Throwable failure=null;
                        try{found=JarBuildPreparation.prepare(project,src,classes,core,
                                projectCompileRoots(stubs, dependencies),preserveVariableNames);}
                        catch(Throwable failed){failure=failed;}
                        final JarBuildPreparation.Result prepared=found;final Throwable problem=failure;
                        if(prepared!=null)RunLogDump.write(MainActivity.this,prepared.compilation.log);
                        runOnUiThread(new Runnable() {
                            @Override public void run() {
                                if (pd.isShowing()) pd.dismiss();
                                mOperationProgress.remove(pd);
                                if (isFinishing() || isDestroyed() || operationGeneration != mProjectOperationGeneration
                                        || !project.equals(mProjectRoot)) {
                                    mPackInProgress = false;
                                    return;
                                }
                                if(problem!=null||prepared==null){
                                    mPackInProgress=false;
                                    showProjectErrors(java.util.Collections.singletonList(new JavaToolchain.Problem(null,0,
                                            String.valueOf(problem))),getString(R.string.pack_failed_title));return;
                                }
                                if (!prepared.compilation.ok) {
                                    mPackInProgress = false;
                                    showCompileErrors(prepared.compilation);
                                    return;
                                }
                                if (!selectedMain.isEmpty()&&!prepared.mainClasses.contains(selectedMain)
                                        ||selectedMain.isEmpty()&&!prepared.mainClasses.isEmpty()) {
                                    mPackInProgress=false;
                                    showProjectErrors(java.util.Collections.singletonList(new JavaToolchain.Problem(null,0,
                                            getString(R.string.project_main_changed))),getString(R.string.pack_failed_title));
                                    return;
                                }
                                packProject(classes,jar,selectedMain.isEmpty()?null:selectedMain,
                                        dependencies,prepared.compilation.log,vmOptions);
                            }
                        });
                    }
                }, "jar-compile-check").start();
            }
        });
    }

    /**
     * 打包进度按阶段换文案；成功显示产物路径，失败显示底部错误列表。
     * Pack progress swaps stage text; success shows the artifact path, failure the error list.
     *
     * @param main 入口类(写进 `Main-Class`; 可空 = 打成库 jar) / Entry class; empty packs a library jar.
     */
    private void packProject(final File classes, final File jar, final String main,
            final String[] dependencies, final String compilationLog, final String vmOptions) {
        final File project = mProjectRoot;
        final long operationGeneration = mProjectOperationGeneration;
        final android.app.ProgressDialog pd = progressDialog(R.string.pack_title,
                dependencies.length == 0 ? R.string.pack_stage_write : R.string.jar_stage_copy_dependencies);
        mOperationProgress.add(pd);
        pd.show();
        new Thread(new Runnable() {
            @Override public void run() {
                final StringBuilder log = new StringBuilder();
                log.append(compilationLog);
                String err = ProjectRunner.writeJar(classes, jar, main,
                            dependencies, log, new ProjectRunner.Progress() {
                                @Override public void stage(int which) {
                                    setStage(pd, which == ProjectRunner.Progress.STAGE_COPY
                                            ? R.string.jar_stage_copy_dependencies : R.string.pack_stage_write);
                                }
                            });
                final String error = err == null ? null : getString(R.string.build_failed, err);
                if (error == null) {
                    // 普通 JAR 引用旁边的独立依赖目录，
                    // Plain JARs reference a sibling dependencies dir;
                    // 不生成额外启动脚本。
                    // no launch script is generated.
                    log.append(getString(R.string.built_jar, jar.getAbsolutePath())).append('\n');
                } else {
                    log.append(error).append('\n');
                }
                RunLogDump.write(MainActivity.this, log.toString());
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        mPackInProgress = false;
                        if (pd.isShowing()) pd.dismiss();
                        mOperationProgress.remove(pd);
                        if (isFinishing() || isDestroyed() || operationGeneration != mProjectOperationGeneration
                                || !project.equals(mProjectRoot)) return;
                        if (error != null) {
                            showProjectErrors(java.util.Collections.singletonList(
                                    new JavaToolchain.Problem(null, 0, error)), getString(R.string.pack_failed_title));
                            return;
                        }
                        showPackResult(jar, main, vmOptions, dependencies.length != 0);
                        // out/ 目录可能刚出现
                        // out/ may have just appeared.
                        mTreePanel.refresh();
                    }
                });
            }
        }, "build-jar").start();
    }

    private void showPackResult(File jar, String main, String vmOptions, boolean hasDependencies) {
        android.app.AlertDialog.Builder result = dialogBuilder()
                .setTitle(R.string.pack_done_title)
                .setMessage(getString(hasDependencies ? R.string.jar_done_with_dependencies
                        : R.string.pack_done_msg, jar.getAbsolutePath()))
                .setPositiveButton(R.string.action_ok, null);
        if (main != null) {
            result.setNeutralButton(R.string.copy_jdk_command, (dialog, which) -> {
                try {
                    String command = ProgramVmOptions.jarCommand(vmOptions, jar);
                    copyToClipboard(command, getString(R.string.jdk_command_copied));
                } catch (IllegalArgumentException invalid) {
                    AppToast.show(this, invalid.getMessage(), AppToast.LENGTH_LONG);
                }
            });
        }
        result.show();
    }

    /**
     * 进度弹窗换阶段文案(后台线程调用: 回主线程改; 弹窗已关就什么都不做)
     * Swap the progress dialog stage text from any thread; no-op after dismissal.
     */
    private void setStage(final android.app.ProgressDialog pd, final int textRes) {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                if (pd.isShowing()) pd.setMessage(getString(textRes));
            }
        });
    }

    // 对话框主题
    // Dialog theme.

    /**
     * 对话框里的输入框也要跟着主题(深色下 EditText 字色不变会看不见)
     * Dialog inputs follow the theme too; in dark mode a fixed EditText color stays invisible.
     */
    private void themeDialogInput(android.widget.EditText input) {
        if (input == null) return;
        input.setTextColor(getResources().getColor(
                mDarkTheme ? R.color.input_text_dark : R.color.input_text));
        input.setHintTextColor(getResources().getColor(
                mDarkTheme ? R.color.input_hint_dark : R.color.input_hint));
        input.setBackgroundResource(mDarkTheme
                ? R.drawable.bg_app_dialog_input_dark : R.drawable.bg_app_dialog_input);
    }

    /**
     * 框架内容与进度指示器使用相同的主题上下文。
     * Framework content and the progress indicator share the same themed context.
     */
    private android.content.Context dialogContext() {
        return AppDialogs.context(this,mDarkTheme);
    }

    private android.app.AlertDialog.Builder dialogBuilder() {
        return AppDialogs.builder(this,mDarkTheme);
    }

    private android.app.ProgressDialog progressDialog(int titleRes, int messageRes) {
        android.app.ProgressDialog dialog = new android.app.ProgressDialog(dialogContext());
        dialog.setTitle(titleRes);
        dialog.setMessage(getString(messageRes));
        dialog.setIndeterminate(true);
        dialog.setCancelable(false);
        AppDialogs.prepare(dialog,this,mDarkTheme,440);
        return dialog;
    }

    // 工具栏动作 / 项目
    // Toolbar actions / project.

    /**
     * 项目已打开时显示编辑动作；数据库入口由悬浮按钮提供。
     * Show edit actions once a project is open; the floating button provides the database entry.
     */
    private GitWorkspace gitWorkspace() {
        if (mGitWorkspace == null) mGitWorkspace = new GitWorkspace(this, new GitWorkspace.Host() {
            @Override public boolean isDark() { return mDarkTheme; }
            @Override public File projectRoot() { return mProjectRoot; }
            @Override public boolean beginWorktreeChange() { return beginGitWorktreeChange(); }
            @Override public boolean beginProjectReplacement() { return beginGitProjectReplacement(); }
            @Override public void projectReplaced(File backup) { gitProjectReplaced(backup); }
            @Override public void endWorktreeChange() { endGitWorktreeChange(); }
            @Override public void openProject(File directory) { MainActivity.this.openProject(directory); }
            @Override public void openFile(File file) {
                if (MainActivity.this.tryOpenFile(file)) hideGitSidebar();
            }
            @Override public void gitVisibilityChanged(boolean visible) { onGitVisibilityChanged(visible); }
            @Override public void gitMinimumWidthChanged() { syncGitBounds(); }
        });
        return mGitWorkspace;
    }

    private void showGitBusy() {
        AppToast.show(this, R.string.git_worktree_busy, AppToast.LENGTH_SHORT);
    }

    /**
     * 进程级租约在旧工作线程停止期间也保护新宿主。
     * The process-wide lease also protects a new host while an old worker is stopping.
     */
    private boolean gitWorktreeBusy() {
        return mGitWorktreeChanging || mGitStartupWaiting || GitWorkspace.hasWorktreeOperation();
    }

    /**
     * 只有所有文件缓冲与树变更都被冻结时, Git 才会改动磁盘。
     * Git changes disk only while every file buffer and tree mutation is frozen.
     */
    private boolean beginGitWorktreeChange() {
        if (mGitHostDestroyed || mProjectRoot == null || mGitWorktreeChanging
                || mRenameInProgress || mPackInProgress || mRunCheckInProgress) {
            showGitBusy();
            return false;
        }
        for (TabModel.Tab<CodeEditorView> tab : mTabs) {
            if (tab.payload != null && tab.dirty) {
                dialogBuilder().setTitle(R.string.git_unsaved_title)
                        .setMessage(R.string.git_unsaved_message)
                        .setPositiveButton(R.string.action_save_all, (dialog, which) -> saveAllDirty())
                        .setNegativeButton(R.string.action_cancel, null).show();
                return false;
            }
        }
        cancelOpenedFileRefresh();
        cancelQuickFixRequest();
        cancelSymbolNavigation();
        ++mRenameGeneration;
        mGitWorktreeProject = mProjectRoot;
        mGitCleanTabs.clear();
        mGitReadOnly.clear();
        for (TabModel.Tab<CodeEditorView> tab : mTabs) {
            if (tab.payload == null) continue;
            mGitCleanTabs.add(tab);
            mGitReadOnly.put(tab.payload, tab.payload.isReadOnly());
            tab.payload.setReadOnly(true);
        }
        mGitWorktreeChanging = true;
        mTreePanel.setMutationsBlocked(true);
        return true;
    }

    /**
     * 克隆前先冻结旧项目；目录切换后不允许还有数据库写线程存活。
     * Freeze the old project before cloning; no database writer may survive the directory swap.
     */
    private boolean beginGitProjectReplacement() {
        if (mDatabaseWorkspace != null && !mDatabaseWorkspace.canReplaceProject()) {
            AppToast.show(this, R.string.git_replace_database_busy, AppToast.LENGTH_LONG);
            return false;
        }
        if (mDatabaseWorkspace != null && !persistDatabaseSession(true)) {
            AppToast.show(this, R.string.database_sql_save_failed, AppToast.LENGTH_LONG);
            return false;
        }
        saveSession();
        if (!beginGitWorktreeChange()) return false;
        mGitReplacingProject = true;
        mGitProjectWasReplaced = false;
        if (mCfgDialog != null) { mCfgDialog.dismiss(); mCfgDialog = null; }
        detachProjectDatabaseWorkspace();
        return true;
    }

    /**
     * 即使宿主正在关闭也会调用, 位置在全局租约放行新 Activity 还原之前。
     * Called even for a closing host, before the global lease lets a new Activity restore.
     */
    private void gitProjectReplaced(File backup) {
        if (!mGitWorktreeChanging || !mGitReplacingProject || mGitWorktreeProject == null) return;
        mGitProjectWasReplaced = true;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .remove(sessionKey(mGitWorktreeProject))
                .putString(editorResumeKey(mGitWorktreeProject), "")
                .remove(DatabaseProjectState.key(mGitWorktreeProject, "tabs"))
                .remove(DatabaseProjectState.key(mGitWorktreeProject, "consoles"))
                .putBoolean(DatabaseProjectState.key(mGitWorktreeProject, "legacy.disabled"), true).commit();
    }

    private void finishGitProjectReplacement(boolean replaced) {
        mGitCleanTabs.clear();
        if (replaced) {
            cancelOpenedFileRefresh();
            for (TabModel.Tab<CodeEditorView> tab : new java.util.ArrayList<>(mTabs)) releaseTab(tab);
            mTabs.clear();
            mActiveTab = -1;
            mEditor = null;
            mPinnedTab = null;
            mProjectConfig = null;
            mLibFingerprint = null;
            clearProjectErrors();
            EcjOptions.setProjectJdk(JavaLevel.DEFAULT);
            refreshTabs();
            mTreePanel.setRoot(mProjectRoot);
            reloadProjectClasspath();
            loadOrAskProjectConfig(mProjectRoot, null);
            updateToolbarTitle();
            updateEmptyState();
        } else {
            mTreePanel.refresh();
            refreshOpenedFiles();
        }
        attachProjectDatabaseWorkspace();
        if (!replaced) restoreDatabaseSession(null);
        refreshToolbarState();
    }

    /**
     * 失败后同样执行: 被取消的检出可能已经改动了部分文件。
     * Also runs after failures: a cancelled checkout may have changed some files.
     */
    private void endGitWorktreeChange() {
        if (!mGitWorktreeChanging) return;
        boolean replacing = mGitReplacingProject;
        boolean replaced = mGitProjectWasReplaced;
        mGitReplacingProject = false;
        for (java.util.Map.Entry<CodeEditorView, Boolean> entry : mGitReadOnly.entrySet())
            entry.getKey().setReadOnly(entry.getValue());
        mGitReadOnly.clear();
        mGitWorktreeChanging = false;
        mTreePanel.setMutationsBlocked(false);
        File project = mGitWorktreeProject;
        mGitWorktreeProject = null;
        if (mGitHostDestroyed || isFinishing() || isDestroyed() || !project.equals(mProjectRoot)) {
            mGitCleanTabs.clear();
            return;
        }
        mGitProjectWasReplaced = false;
        if (replacing) {
            finishGitProjectReplacement(replaced);
            return;
        }
        java.util.List<TabModel.Tab<CodeEditorView>> deleted =
                new java.util.ArrayList<TabModel.Tab<CodeEditorView>>();
        for (TabModel.Tab<CodeEditorView> tab : mGitCleanTabs) {
            if (TabModel.indexOfIdentity(mTabs, tab) >= 0 && !tab.dirty && tab.path != null
                    && !new File(tab.path).exists()) deleted.add(tab);
        }
        mGitCleanTabs.clear();
        if (!deleted.isEmpty()) closeTabsApproved(activeTabOrNull(), deleted);
        mTreePanel.refresh();
        reloadProjectClasspath();
        refreshOpenedFiles();
        refreshToolbarState();
    }

    private void showOverflowMenu() {
        if (mRenameCommitting || gitWorktreeBusy()) return;
        boolean hasProject = (mProjectRoot != null);
        TabModel.Tab<CodeEditorView> tab = activeTabOrNull();
        ThemePopupMenu menu = new ThemePopupMenu(this, mDarkTheme);
        if (hasProject) {
            if (mEditor != null && tab != null && tab.payload == mEditor) {
                boolean folding = mEditor.isFoldingEnabled();
                menu.add(R.string.action_save_all, new Runnable() {
                    @Override public void run() { saveAllDirty(); }
                });
                menu.add(R.string.menu_search, new Runnable() {
                    @Override public void run() { showFindPanel(); }
                });
                menu.add(R.string.menu_go_to_line, () -> showGoToLineDialog(tab));
                menu.add(R.string.menu_format, new Runnable() {
                    @Override public void run() { if (mEditor != null) mEditor.format(); }
                }, !mEditor.isReadOnly());
                menu.add(R.string.menu_cleanup_imports, new Runnable() {
                    @Override public void run() { requestImportCleanup(); }
                }, canCleanImports());
                menu.add(R.string.act_expand_folds, new Runnable() {
                    @Override public void run() { if (mEditor != null) mEditor.expandAllFolds(); }
                }, folding);
            }
            menu.add(R.string.action_build, new Runnable() {
                @Override public void run() { buildJar(); }
            }, hasProject);
            menu.add(R.string.menu_project_operations, new Runnable() {
                @Override public void run() { showProjectOperationsMenu(); }
            });
        } else {
            menu.add(R.string.action_open_project, new Runnable() {
                @Override public void run() { openProjectDialog(); }
            });
            menu.add(R.string.menu_new_project, new Runnable() {
                @Override public void run() { createProjectFlow(); }
            });
        }
        menu.add(R.string.git_clone, () -> gitWorkspace().showClone());
        menu.add(R.string.action_settings, new Runnable() {
            @Override public void run() {
                startActivityForResult(new Intent(MainActivity.this,
                        SettingsActivity.class), REQ_SETTINGS);
            }
        });
        menu.show(toolbarMenuAnchor(), true);
    }

    private void showGoToLineDialog(TabModel.Tab<CodeEditorView> tab) {
        final CodeEditorView editor = tab.payload;
        if (editor == null || editor != mEditor || tab != activeTabOrNull()
                || mGoToLineDialog != null || isFinishing() || isDestroyed()
                || mRenameCommitting || gitWorktreeBusy()) return;

        View content = android.view.LayoutInflater.from(dialogContext())
                .inflate(R.layout.dialog_settings_number, null, false);
        TextView range = (TextView) content.findViewById(R.id.dialog_number_range);
        range.setTextColor(getResources().getColor(mDarkTheme ? R.color.input_hint_dark : R.color.input_hint));
        range.setText(getString(R.string.go_to_line_range, editor.getLineCount()));
        EditText input = (EditText) content.findViewById(R.id.dialog_input);
        themeDialogInput(input);
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        input.setText(String.valueOf(editor.getCursorLine() + 1));
        input.requestFocus();
        input.selectAll();

        final android.app.AlertDialog dialog = dialogBuilder().setTitle(R.string.menu_go_to_line)
                .setView(content).setPositiveButton(R.string.action_ok, null)
                .setNegativeButton(R.string.action_cancel, null).create();
        mGoToLineDialog = dialog;
        dialog.setOnDismissListener(ignored -> {
            if (mGoToLineDialog == dialog) mGoToLineDialog = null;
        });
        Runnable jump = () -> {
            if (!dialog.isShowing()) return;
            if (tab != activeTabOrNull() || editor != mEditor || editor != tab.payload
                    || isFinishing() || isDestroyed() || mRenameCommitting || gitWorktreeBusy()) {
                dialog.dismiss();
                return;
            }
            int line;
            try {
                line = Integer.parseInt(input.getText().toString().trim());
            } catch (NumberFormatException invalid) {
                line = 0;
            }
            int lineCount = editor.getLineCount();
            if (line < 1 || line > lineCount) {
                String message = getString(R.string.go_to_line_range, lineCount);
                range.setText(message);
                input.requestFocus();
                input.setError(message);
                return;
            }
            dialog.dismiss();
            editor.requestFocus();
            editor.revealSourcePositionCentered(line - 1, 0);
        };
        dialog.setOnShowListener(ignored -> dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(view -> jump.run()));
        input.setOnEditorActionListener((view, action, event) -> {
            if (event != null) {
                int key = event.getKeyCode();
                if (key != android.view.KeyEvent.KEYCODE_ENTER && key != android.view.KeyEvent.KEYCODE_NUMPAD_ENTER)
                    return false;
                if (event.getAction() == android.view.KeyEvent.ACTION_UP && !event.isCanceled()) jump.run();
                return true;
            }
            if (action != android.view.inputmethod.EditorInfo.IME_ACTION_DONE) return false;
            jump.run();
            return true;
        });
        if (dialog.getWindow() != null) dialog.getWindow().setSoftInputMode(
                android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                        | android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        dialog.show();
    }

    private volatile long mImportCleanupGeneration;
    private java.util.concurrent.Future<?> mImportCleanupFuture;

    private boolean canCleanImports() {
        TabModel.Tab<CodeEditorView> tab = activeTabOrNull();
        return mProjectRoot != null && mEditor != null && tab != null && tab.payload == mEditor
                && "Java".equals(languageOfTab(tab)) && !mEditor.isReadOnly()
                && mImportCleanupFuture == null && !mRenameCommitting && !gitWorktreeBusy();
    }

    /**
     * 在 UI 线程之外解析未使用的导入, 只发布给未变化的所属编辑器。
     * Resolve unused imports away from the UI thread, then publish only to its unchanged owner.
     */
    private void requestImportCleanup() {
        if (!canCleanImports() || !mFileRefreshResumed || isFinishing() || isDestroyed()) return;
        final CodeEditorView editor = mEditor;
        final TabModel.Tab<CodeEditorView> tab = activeTabOrNull();
        final EcjDiagnosticsProvider provider = mJavaDiags.get(editor);
        final File project = mProjectRoot;
        final String path = tab.path;
        final String source = editor.getText();
        final long revision = editor.getTextRevision();
        final String[] roots = editor.getCompletionRoots();
        final ProjectSourceModel.Snapshot snapshot = mProjectSources.snapshot();
        final long generation = ++mImportCleanupGeneration;
        final int jdk = com.jide.app.lang.ecj.EcjOptions.projectJdk();
        final EcjCompletionCore.Cancel cancel = new EcjCompletionCore.Cancel() {
            @Override public boolean isCancelled() {
                return generation != mImportCleanupGeneration || Thread.currentThread().isInterrupted();
            }
        };
        try {
            mImportCleanupFuture = mQuickFixExecutor.submit(new Runnable() {
                @Override public void run() {
                    com.jide.app.lang.quickfix.JavaImportCleanup.Plan plan = null;
                    boolean failed = false;
                    try {
                        plan = provider == null
                                ? com.jide.app.lang.quickfix.JavaImportCleanup.plan(source, roots, path, snapshot, cancel)
                                : provider.planImportCleanup(source, cancel);
                    } catch (java.util.concurrent.CancellationException cancelled) {
                        // 下面的代次与宿主检查也会丢弃被中断的工作。
                        // The generation and owner checks below also drop interrupted work.
                    } catch (RuntimeException failure) {
                        failed = true;
                    }
                    final com.jide.app.lang.quickfix.JavaImportCleanup.Plan result = plan;
                    final boolean error = failed;
                    mErrorHandler.post(new Runnable() {
                        @Override public void run() {
                            if (generation != mImportCleanupGeneration) return;
                            mImportCleanupFuture = null;
                            if (isFinishing() || isDestroyed() || mEditor != editor || activeTabOrNull() != tab
                                    || tab.payload != editor || !java.util.Objects.equals(path, tab.path)
                                    || !java.util.Objects.equals(project, mProjectRoot) || editor.isReadOnly()
                                    || !"Java".equals(languageOfTab(tab)) || revision != editor.getTextRevision()
                                    || !source.equals(editor.getText()) || provider != mJavaDiags.get(editor)
                                    || !java.util.Arrays.equals(roots, editor.getCompletionRoots())
                                    || snapshot.revision() != mProjectSources.revision()
                                    || jdk != com.jide.app.lang.ecj.EcjOptions.projectJdk()
                                    || !mFileRefreshResumed || mRenameCommitting || gitWorktreeBusy()) return;
                            if (result != null && result.apply(source) == null) return;
                            if (error) {
                                AppToast.show(MainActivity.this, R.string.cleanup_imports_failed, AppToast.LENGTH_SHORT);
                            } else if (result != null && result.removedCount == 0) {
                                AppToast.show(MainActivity.this, R.string.cleanup_imports_unchanged, AppToast.LENGTH_SHORT);
                            } else if (result != null && editor.applyImportCleanup(source, result.replacement,
                                    result.mapOffset(editor.getSelectionAnchorOffset()),
                                    result.mapOffset(editor.getCursorOffset()))) {
                                AppToast.show(MainActivity.this, R.string.cleanup_imports_done, AppToast.LENGTH_SHORT);
                            }
                        }
                    });
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException closed) {
            mImportCleanupFuture = null;
            if (!isFinishing() && !isDestroyed())
                AppToast.show(this, R.string.cleanup_imports_failed, AppToast.LENGTH_SHORT);
        }
    }

    private View toolbarMenuAnchor() {
        View button = mToolbar.findViewById(R.id.action_overflow);
        return button == null ? mToolbar : button;
    }

    /**
     * ThemePopupMenu 会先关掉父菜单再分派这个子菜单动作。
     * ThemePopupMenu dismisses the parent before dispatching this submenu action.
     */
    private void showProjectOperationsMenu() {
        final boolean hasProject = mProjectRoot != null;
        ThemePopupMenu menu = new ThemePopupMenu(this, mDarkTheme);
        menu.add(R.string.action_project_config, new Runnable() {
            @Override public void run() {
                askProjectConfig(mProjectRoot, savedProjectConfig());
            }
        }, hasProject);
        menu.add(R.string.action_close_project, new Runnable() {
            @Override public void run() { closeProjectDialog(); }
        }, hasProject);
        menu.add(R.string.action_open_project, new Runnable() {
            @Override public void run() { openProjectDialog(); }
        });
        // 创建项目: 成功后才切换；
        // Create project: switch only after success;
        // 新建位置固定在共享存储的 JProjects 下
        // new projects always live under JProjects in shared storage.
        menu.add(R.string.menu_new_project, new Runnable() {
            @Override public void run() { createProjectFlow(); }
        });
        menu.show(toolbarMenuAnchor(), true);
    }

    /**
     * 工具栏与三点菜单的分派(结构与文案都在 menu/toolbar_menu.xml + strings.xml)
     * Toolbar and overflow dispatch; items and wording live in menu/toolbar_menu.xml.
     */
    private boolean onToolbarAction(int id) {
        if (id == R.id.action_run) { onRunAction(); return true; }
        if (mRenameCommitting || gitWorktreeBusy()) return true;
        if (id == R.id.action_undo) {
            CodeEditorView editor = activeHistoryEditor();
            if (editor != null) {
                editor.undo();
                editor.requestFocus();
            }
            refreshToolbarState();
            return true;
        }
        if (id == R.id.action_redo) {
            CodeEditorView editor = activeHistoryEditor();
            if (editor != null) {
                editor.redo();
                editor.requestFocus();
            }
            refreshToolbarState();
            return true;
        }
        if (id == R.id.action_save) {
            if (requireEditor()) saveAllDirty();
            return true;
        }
        if (id == R.id.action_format) {
            if (requireEditor()) mEditor.format();
            return true;
        }
        if (id == R.id.action_cleanup_imports) { requestImportCleanup(); return true; }
        if (id == R.id.action_build) { buildJar(); return true; }
        if (id == R.id.action_find) {
            showFindPanel();
            return true;
        }
        if (id == R.id.action_expand_folds) {
            if (requireEditor()) mEditor.expandAllFolds();
            return true;
        }
        if (id == R.id.action_open_project) { openProjectDialog(); return true; }
        if (id == R.id.action_close_project) { closeProjectDialog(); return true; }
        if (id == R.id.action_settings) {
            startActivityForResult(new Intent(this, SettingsActivity.class), REQ_SETTINGS);
            return true;
        }
        return false;
    }

    /**
     * 工具栏标题固定为 Java IDE, 副标题显示项目名;
     * 没有打开项目时, 与项目/编辑内容相关的项全部隐藏(运行/撤销/重做/保存/格式化/打包/关闭项目)。
     * The toolbar title stays Java IDE and the subtitle shows the project name;
     * with no project open, project and edit items are hidden (run, undo, save, format, close).
     */
    private void updateToolbarTitle() {
        if (mToolbar == null) return;
        // 已打开项目 -> 标题=项目名(不要副标题); 未打开项目 -> 标题=Java IDE
        // Project open: title is the project name, no subtitle; no project: Java IDE.
        if (mProjectRoot == null) {
            mToolbar.setTitle(R.string.app_title);
            mToolbar.setSubtitle(null);
        } else {
            mToolbar.setTitle(mProjectRoot.getName());
            mToolbar.setSubtitle(null);
        }
        android.view.Menu menu = mToolbar.getMenu();
        boolean hasProject = (mProjectRoot != null);
        int[] projectOnly = { R.id.action_run, R.id.action_undo, R.id.action_redo };
        for (int i = 0; i < projectOnly.length; i++) {
            android.view.MenuItem it = menu.findItem(projectOnly[i]);
            if (it != null) it.setVisible(hasProject);
        }
        refreshToolbarState();
        mToolbar.setNavigationIcon(null);
        syncTabEntryInsets();
        syncToolbarEntryInsets(false);
        if (!hasProject && mSidebarShown) hideSidebar();
        if (!hasProject && mSidebar != null) mSidebar.setVisibility(View.GONE);
    }

    /**
     * 文件与 SQL 的历史留在各自的编辑器上; 其它文件动作仍用 mEditor。
     * File and SQL histories stay on their own editors; other file actions keep using mEditor.
     */
    private CodeEditorView activeHistoryEditor() {
        TabModel.Tab<CodeEditorView> tab = activeTabOrNull();
        if (tab == null) return null;
        DatabaseWorkspace.Document document = mDatabaseDocuments.get(tab);
        return document != null ? document.historyEditor() : tab.payload;
    }

    /**
     * 光标/文本变化后刷新工具栏按钮可用性(撤销/重做)
     * Refresh toolbar button availability after a cursor or text change (undo, redo).
     */
    private void refreshToolbarState() {
        if (mToolbar == null) return;
        android.view.Menu menu = mToolbar.getMenu();
        android.view.MenuItem undo = menu.findItem(R.id.action_undo);
        android.view.MenuItem redo = menu.findItem(R.id.action_redo);
        boolean historyVisible=mProjectRoot!=null&&!mDatabaseDocuments.containsKey(activeTabOrNull());
        if(undo!=null)undo.setVisible(historyVisible);
        if(redo!=null)redo.setVisible(historyVisible);
        CodeEditorView historyEditor = activeHistoryEditor();
        // 启用态与图标颜色一起切: 平台菜单项 setEnabled(false) 不会自己置灰
        // Enabled state and icon color switch together: setEnabled(false) greys out nothing,
        // (重做不可用时图标还是正常颜色)。口径收在 ToolbarTheme.applyItemState。
        // so a disabled redo keeps its color; see ToolbarTheme.applyItemState.
        ToolbarTheme.applyItemState(this, undo, historyEditor != null && historyEditor.canUndo(), mDarkTheme);
        ToolbarTheme.applyItemState(this, redo, historyEditor != null && historyEditor.canRedo(), mDarkTheme);
        refreshRunControl();
    }

    private void onRunAction() {
        final RunConsoleSession.Host session = RunConsoleSession.current();
        if (session == null) {
            if (!mRenameCommitting && !gitWorktreeBusy()) openConsole();
            return;
        }
        if (RunConsoleSession.isRestarting()) return;
        if (mRunMenu != null && mRunMenu.isShowing()) { mRunMenu.dismiss(); mRunMenu = null; return; }
        ThemePopupMenu menu = new ThemePopupMenu(this, mDarkTheme);
        mRunMenu = menu;
        menu.add(R.string.console_return, () -> {
            if (RunConsoleSession.current() == session && !RunConsoleSession.isRestarting())
                session.returnToConsole();
        });
        menu.add(R.string.console_rerun, () -> {
            if (RunConsoleSession.current() != session || mProjectRoot == null
                    || mRenameCommitting || gitWorktreeBusy() || mRunCheckInProgress || mPackInProgress) return;
            final File project = mProjectRoot;
            final long generation = mProjectOperationGeneration;
            RunConsoleSession.restart(() -> {
                if (!isFinishing() && !isDestroyed() && project.equals(mProjectRoot)
                        && generation == mProjectOperationGeneration) openConsole();
            });
        }, mProjectRoot != null && !mRenameCommitting && !gitWorktreeBusy()
                && !mRunCheckInProgress && !mPackInProgress);
        if (session.isRunning()) menu.add(R.string.console_terminate, () -> {
            if (RunConsoleSession.current() == session && session.isRunning()
                    && !RunConsoleSession.isRestarting()) RunConsoleSession.terminate();
        });
        View anchor = mToolbar.findViewById(R.id.action_run);
        menu.show(anchor == null ? mToolbar : anchor, true);
    }

    private void refreshRunControl() {
        if (mToolbar == null) return;
        android.view.MenuItem item = mToolbar.getMenu().findItem(R.id.action_run);
        if (item == null) return;
        RunConsoleSession.Host session = RunConsoleSession.current();
        boolean remembered = session != null;
        boolean visible = remembered || mProjectRoot != null;
        item.setVisible(visible);
        ToolbarTheme.applyItemState(this, item, visible && !RunConsoleSession.isRestarting(), mDarkTheme);
        android.graphics.drawable.Drawable icon = item.getIcon();
        if (!remembered) { stopRunPulse(); return; }
        if (mRunControlResumed && session.isRunning()) {
            if (mRunPulse == null) {
                mRunPulse = android.animation.ValueAnimator.ofArgb(0xFF2A6CD8, 0xFF80B6FF);
                mRunPulse.setDuration(1100);
                mRunPulse.setRepeatCount(android.animation.ValueAnimator.INFINITE);
                mRunPulse.setRepeatMode(android.animation.ValueAnimator.REVERSE);
                mRunPulse.addUpdateListener(animation -> {
                    android.view.MenuItem run = mToolbar.getMenu().findItem(R.id.action_run);
                    if (run != null && run.getIcon() != null) run.getIcon().setTint((Integer) animation.getAnimatedValue());
                });
                mRunPulse.start();
            }
            if (icon != null) icon.setTint((Integer) mRunPulse.getAnimatedValue());
        } else {
            stopRunPulse();
            if (icon != null) icon.setTint(0xFF2A6CD8);
        }
    }

    private void stopRunPulse() {
        if (mRunPulse == null) return;
        mRunPulse.cancel();
        mRunPulse = null;
    }

    // 项目配置(jide.json)
    // Project configuration (jide.json).

    /**
     * 打开项目后读 `jide.json`: 有就应用, 没有(或解析失败)就弹窗让用户输入/选择 src 与 lib 目录,
     * 确认后写回项目根 —— 下次打开自动读取
     * Read `jide.json` after opening a project: apply it when present; otherwise,
     * prompt for src and lib dirs and write them back to the root, read automatically later.
     */
    private void loadOrAskProjectConfig(final File dir, final ProjectConfig existing) {
        ProjectConfig cfg = (existing != null) ? existing : ProjectConfig.read(dir);
        if (cfg != null) {
            applyProjectConfig(cfg);
            return;
        }
        askProjectConfig(dir, ProjectConfig.defaults());
    }

    /**
     * 配置源码与依赖库目录、语言级别, 以及运行时系统属性。
     * Configure source/library directories, language level, and runtime system properties.
     */
    private void askProjectConfig(final File dir, final ProjectConfig initial) {
        if (isFinishing() || isDestroyed()) return;
        mCfgDir = dir;
        mCfgSrc = initial.src;
        mCfgLib = initial.lib;
        mCfgJdk = initial.jdk;
        final View form = buildConfigDialogView();
        final EditText src = (EditText) form.findViewById(R.id.cfg_src);
        final EditText lib = (EditText) form.findViewById(R.id.cfg_lib);
        final EditText vmOptions = (EditText) form.findViewById(R.id.cfg_vm_options);
        vmOptions.setText(initial.vmOptions);
        final android.app.AlertDialog dialog = dialogBuilder()
                .setTitle(getString(R.string.dlg_project_config, dir == null ? "" : dir.getName()))
                .setView(form)
                .setPositiveButton(R.string.action_save, null)
                .setNegativeButton(R.string.action_cancel, (d, which) -> {
                    if (mProjectConfig == null) applyProjectConfig(ProjectConfig.defaults());
                })
                .create();
        mCfgDialog = dialog;
        dialog.setOnShowListener(ignored -> dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            if (mCfgDialog != dialog || gitWorktreeBusy() || isFinishing() || isDestroyed()) return;
            String options = vmOptions.getText().toString();
            try {
                ProgramVmOptions.parseForJdk(options);
            } catch (IllegalArgumentException invalid) {
                vmOptions.requestFocus();
                vmOptions.setError(invalid.getMessage());
                return;
            }
            ProjectConfig entered = new ProjectConfig(src.getText().toString().trim(), lib.getText().toString().trim(), mCfgJdk);
            try {
                com.jide.app.project.ProjectDirectoryScope scope = new com.jide.app.project.ProjectDirectoryScope(dir);
                String source = scope.relativePath(entered.srcDir(dir));
                String libraries = scope.relativePath(entered.libDir(dir));
                if (source == null) { src.setError(getString(R.string.project_directory_outside)); return; }
                if (libraries == null) { lib.setError(getString(R.string.project_directory_outside)); return; }
                ProjectConfig config = new ProjectConfig(source, libraries, mCfgJdk, options);
                boolean existed = new File(dir, ProjectConfig.FILE_NAME).isFile();
                String error = ProjectConfig.write(dir, config);
                if (error != null) {
                    AppToast.show(MainActivity.this, getString(R.string.err_config_write, error), AppToast.LENGTH_LONG);
                    return;
                }
                mCfgSrc = source; mCfgLib = libraries;
                applyProjectConfig(config);
                dialog.dismiss();
                AppToast.show(MainActivity.this, getString(existed ? R.string.toast_config_updated
                        : R.string.toast_config_saved, ProjectConfig.FILE_NAME), AppToast.LENGTH_SHORT);
            } catch (java.io.IOException | SecurityException failure) {
                AppToast.show(MainActivity.this, R.string.project_directory_outside, AppToast.LENGTH_LONG);
            }
        }));
        dialog.show();
    }

    /**
     * 弹窗内容(结构在 XML): 目录输入框内嵌文件夹选择图标。
     * Dialog content (structure in XML): each directory field embeds a folder picker icon.
     */
    private View buildConfigDialogView() {
        View v = android.view.LayoutInflater.from(this)
                .inflate(R.layout.dialog_project_config, null, false);
        final EditText src = (EditText) v.findViewById(R.id.cfg_src);
        final EditText lib = (EditText) v.findViewById(R.id.cfg_lib);
        src.setText(mCfgSrc);
        lib.setText(mCfgLib);
        themeDialogInput(src);
        themeDialogInput(lib);
        // JDK 级别: 按当前值选中对应单选项;
        // JDK level: check the radio that matches the current value;
        // 用户点选后记进 mCfgJdk(保存时写进 jide.json)
        // a pick goes into mCfgJdk and is written to jide.json on save.
        final android.widget.RadioGroup jdk = (android.widget.RadioGroup) v.findViewById(R.id.cfg_jdk);
        int checked = (mCfgJdk == 8) ? R.id.cfg_jdk_8
                : (mCfgJdk == 11) ? R.id.cfg_jdk_11
                : (mCfgJdk == 21) ? R.id.cfg_jdk_21 : R.id.cfg_jdk_17;
        jdk.check(checked);
        jdk.setOnCheckedChangeListener(new android.widget.RadioGroup.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(android.widget.RadioGroup g, int id) {
                mCfgJdk = (id == R.id.cfg_jdk_8) ? 8
                        : (id == R.id.cfg_jdk_11) ? 11 : (id == R.id.cfg_jdk_21) ? 21 : 17;
            }
        });
        v.findViewById(R.id.cfg_src_pick).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View b) {
                mCfgSrc = src.getText().toString().trim();
                mCfgLib = lib.getText().toString().trim();
                pickConfigDir(R.id.cfg_src);
            }
        });
        v.findViewById(R.id.cfg_lib_pick).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View b) {
                mCfgSrc = src.getText().toString().trim();
                mCfgLib = lib.getText().toString().trim();
                pickConfigDir(R.id.cfg_lib);
            }
        });
        ProjectConfigDialogTheme.apply(v, mDarkTheme);
        return v;
    }

    /**
     * 在项目内浏览目录, 同时保持配置表单与其草稿不变。
     * Browse within the project while keeping the configuration form and its draft intact.
     */
    private void pickConfigDir(int fieldId) {
        final android.app.AlertDialog owner = mCfgDialog;
        if (owner == null || !owner.isShowing() || isFinishing() || isDestroyed()) return;
        final EditText input = (EditText) owner.findViewById(fieldId);
        if (input == null) return;
        try {
            final com.jide.app.project.ProjectDirectoryScope scope = new com.jide.app.project.ProjectDirectoryScope(mCfgDir);
            if (mCfgDirectoryDialog != null) mCfgDirectoryDialog.dismiss();
            mCfgDirectoryDialog = ProjectDirectoryPicker.show(this, mDarkTheme, mCfgDir,
                    ProjectConfig.dirOf(mCfgDir, input.getText().toString().trim()), directory -> {
                        if (mCfgDialog != owner || !owner.isShowing() || isFinishing() || isDestroyed()) return;
                        String value = scope.relativePath(directory);
                        if (value == null) return;
                        input.setText(value);
                        input.setError(null);
                        if (fieldId == R.id.cfg_lib) mCfgLib = value; else mCfgSrc = value;
                    });
            mCfgDirectoryDialog.setOnDismissListener(d -> {
                if (mCfgDirectoryDialog == d) mCfgDirectoryDialog = null;
            });
        } catch (java.io.IOException | SecurityException failure) {
            AppToast.show(this, R.string.project_directory_outside, AppToast.LENGTH_LONG);
        }
    }

    /**
     * 配置生效: 运行/打包用 src 目录, 类路径用 lib 目录下的 jar,
     * 编译级别用 jide.json 里的 jdk。
     * Apply a config: run/package uses the src dir and the classpath uses the jars under lib;
     * the compile level comes from the jide.json jdk.
     *
     * 级别先交给 {@link EcjOptions}(诊断/补全/编译三条链路的唯一来源),
     * 再重载类路径 ——
     * 重载会重建诊断提供器, 于是新级别对新算出来的诊断/补全立即生效。
     * The level goes to {@link EcjOptions}, the one source for diagnostics, completion and compile,
     * then the classpath reloads;
     * the reload rebuilds the diagnostic providers, so the new level applies to fresh results.
     */
    private void applyProjectConfig(ProjectConfig cfg) {
        mProjectConfig = cfg;
        EcjOptions.setProjectJdk(cfg == null ? JavaLevel.DEFAULT : cfg.jdk);
        ++mRenameGeneration;
        applyFileTreeSettings();
        reloadProjectClasspath();
        if (mTabRow != null) refreshTabs();
    }

    /**
     * 回到界面时核对 `lib/` 指纹: 变了才重载类路径
     * On return to the screen, check the `lib/` fingerprint and reload only when it changed;
     *
     * 会重算类路径, 编辑器里的诊断/补全还按旧类路径,
     * 表现为"jar 放进去了还是调不了"。
     * the classpath is recomputed while diagnostics and completion still use the old one,
     * so a dropped jar still cannot be called.
     */
    private void reloadClasspathIfLibChanged() {
        if (mProjectRoot == null) return;
        String now = LibFingerprint.of(projectLibJars());
        if (!LibFingerprint.changed(mLibFingerprint, now)) return;
        reloadProjectClasspath();
    }

    /**
     * 类路径重载的唯一收口(打开项目 / 改项目配置 / 回到界面发现 lib 变了, 三条路都走这里):
     * The one entry for a classpath reload (open project, config change, lib change on return);
     * 先显式失效类路径索引缓存，再重算两档 roots、
     * it invalidates the classpath cache and recomputes both root sets,
     * 重建并挂载诊断提供器，最后落新指纹。
     * then rebuilds and mounts the diagnostic providers and stores the new fingerprint.
     */
    private void reloadProjectClasspath() {
        reloadProjectClasspath(false);
    }

    private void reloadProjectClasspath(boolean retainSyntax) {
        // 磁盘、类路径及工作副本改变时，所有依赖文件同时失效。
        // When disk, classpath or the working copy changes, every dependent file is invalidated.
        syncProjectSources(true);
        ProjectClasspath.invalidate();
        EcjCompletionCore.invalidateTypeEngineClasspath();
        applyClasspathRoots();
        updateDiagnostics(retainSyntax);
        mLibFingerprint = LibFingerprint.of(projectLibJars());
        scheduleProjectErrorScan(200);
    }

    private void cancelOpenedFileRefresh() {
        ++mFileRefreshGeneration;
        if (mFileRefreshFuture != null) mFileRefreshFuture.cancel(true);
        mFileRefreshFuture = null;
        for (java.util.concurrent.Future<?> read : mFileRefreshReads) read.cancel(true);
        mFileRefreshReads.clear();
        mFileRefreshExecutor.getQueue().clear();
        mFileRefreshReadCount = 0;
        mFileRefreshRecheck = false;
        mFileRefreshConflicts.clear();
        android.app.AlertDialog dialog = mFileRefreshDialog;
        mFileRefreshDialog = null;
        mFileRefreshDialogRead = null;
        if (dialog != null) dialog.dismiss();
        if (mFileRefreshAutoSavePaused) {
            mFileRefreshAutoSavePaused = false;
            updateAutoSaveSchedule();
        }
    }

    private void forgetOpenedFile(TabModel.Tab<CodeEditorView> tab) {
        mOpenedFileStates.remove(tab);
        for (int i = mFileRefreshConflicts.size() - 1; i >= 0; i--)
            if (mFileRefreshConflicts.get(i).read.tab == tab) mFileRefreshConflicts.remove(i);
        if (mFileRefreshDialogRead != null && mFileRefreshDialogRead.tab == tab) {
            android.app.AlertDialog dialog = mFileRefreshDialog;
            mFileRefreshDialog = null;
            mFileRefreshDialogRead = null;
            if (dialog != null) dialog.dismiss();
            showNextFileRefreshConflict();
        }
    }

    /**
     * 在 UI 线程捕获身份, 哈希与读取每个已打开文件都在 UI 线程之外完成。
     * Capture identities on the UI thread; hash and read every open file off the UI thread.
     */
    private void refreshOpenedFiles() {
        if (!mFileRefreshResumed || mRenameInProgress || gitWorktreeBusy() || isFinishing() || isDestroyed()) return;
        if (mFileRefreshDialog != null || !mFileRefreshConflicts.isEmpty()) {
            mFileRefreshRecheck = true;
            showNextFileRefreshConflict();
            return;
        }
        cancelOpenedFileRefresh();
        mFileRefreshAutoSavePaused = true;
        mAutoSaveHandler.removeCallbacks(mAutoSaveRequest);
        final long generation = mFileRefreshGeneration;
        final long sourceGeneration = mSourceDiskGeneration;
        final File projectRoot = mProjectRoot;
        final File sourceDir = projectSourceDir();
        final java.util.List<FileRefreshRead> reads = new java.util.ArrayList<FileRefreshRead>();
        for (TabModel.Tab<CodeEditorView> tab : mTabs) {
            if (tab.path == null || tab.payload == null) continue;
            OpenedFileRefresh.State state = mOpenedFileStates.get(tab);
            if (state == null) {
                state = new OpenedFileRefresh.State(tab.path, null);
                mOpenedFileStates.put(tab, state);
            }
            reads.add(new FileRefreshRead(tab, state, generation));
        }
        if (reads.isEmpty() && sourceDir == null) {
            finishOpenedFileRefresh();
            return;
        }
        mFileRefreshReadCount++;
        mFileRefreshFuture = mFileRefreshExecutor.submit(new Runnable() {
            @Override public void run() {
                final java.util.List<FileRefreshResult> results = new java.util.ArrayList<FileRefreshResult>();
                for (FileRefreshRead read : reads) {
                    if (generation != mFileRefreshGeneration || Thread.currentThread().isInterrupted()) return;
                    results.add(readOpenedFile(read));
                }
                final String sourceFingerprint = SourceFingerprint.of(sourceDir);
                if (generation != mFileRefreshGeneration || Thread.currentThread().isInterrupted()) return;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (generation != mFileRefreshGeneration) return;
                        mFileRefreshReadCount--;
                        for (FileRefreshResult result : results) acceptOpenedFileResult(result, false);
                        acceptSourceFingerprint(projectRoot, sourceDir, generation, sourceGeneration, sourceFingerprint);
                        showNextFileRefreshConflict();
                    }
                });
            }
        });
    }

    private void acceptSourceFingerprint(File projectRoot, File sourceDir, long generation,
                                         long sourceGeneration, String fingerprint) {
        if (fingerprint == null || !mFileRefreshResumed || generation != mFileRefreshGeneration
                || sourceGeneration != mSourceDiskGeneration || mRenameInProgress || gitWorktreeBusy()
                || isFinishing() || isDestroyed()) return;
        if (projectRoot == null ? mProjectRoot != null : !projectRoot.equals(mProjectRoot)) return;
        File currentSource = projectSourceDir();
        if (sourceDir == null ? currentSource != null : !sourceDir.equals(currentSource)) return;
        if (fingerprint.equals(mSourceFingerprint)) return;
        syncProjectSources(true);
        scheduleProjectErrorScan(200);
    }

    private FileRefreshResult readOpenedFile(FileRefreshRead read) {
        File file = new File(read.request.path);
        try {
            return new FileRefreshResult(read, OpenedFileRefresh.read(file), null, false);
        } catch (java.io.IOException | SecurityException failure) {
            boolean missing = false;
            try { missing = !(failure instanceof SecurityException) && !file.exists(); }
            catch (SecurityException ignored) { }
            return new FileRefreshResult(read, null,
                    failure.getMessage() == null ? failure.toString() : failure.getMessage(), missing);
        }
    }

    private boolean openedFileReadAlive(FileRefreshRead read) {
        return mFileRefreshResumed && read.generation == mFileRefreshGeneration
                && !mRenameInProgress && !gitWorktreeBusy() && !isFinishing() && !isDestroyed()
                && TabModel.indexOfIdentity(mTabs, read.tab) >= 0 && read.tab.payload == read.editor
                && read.request.path.equals(read.tab.path);
    }

    private boolean openedFileReadCurrent(FileRefreshRead read) {
        return openedFileReadAlive(read) && mOpenedFileStates.get(read.tab) == read.request.state
                && read.request.state.current(read.request, read.tab.path);
    }

    /**
     * 迟到的编辑或保存会触发重新读取, 而不是把外部改动丢到下次恢复。
     * A late edit or save triggers a fresh read instead of losing the external change.
     */
    private void rereadOpenedFile(FileRefreshRead before, final boolean discardCapturedEdits) {
        if (!openedFileReadAlive(before)) return;
        OpenedFileRefresh.State state = mOpenedFileStates.get(before.tab);
        if (state == null) return;
        final FileRefreshRead fresh = new FileRefreshRead(before.tab, state, before.generation);
        mFileRefreshReadCount++;
        mFileRefreshReads.add(mFileRefreshExecutor.submit(new Runnable() {
            @Override public void run() {
                if (fresh.generation != mFileRefreshGeneration || Thread.currentThread().isInterrupted()) return;
                final FileRefreshResult result = readOpenedFile(fresh);
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (fresh.generation != mFileRefreshGeneration) return;
                        mFileRefreshReadCount--;
                        acceptOpenedFileResult(result, discardCapturedEdits);
                        showNextFileRefreshConflict();
                    }
                });
            }
        }));
    }

    private void acceptOpenedFileResult(FileRefreshResult result, boolean discardCapturedEdits) {
        FileRefreshRead read = result.read;
        if (!openedFileReadCurrent(read)) {
            // 重新加载的确认不覆盖确认之后做出的编辑。
            // Reload approval never extends to edits made after that approval.
            if (openedFileReadAlive(read)) rereadOpenedFile(read, false);
            return;
        }
        if (result.failure != null) {
            if (result.missing && read.request.missingAcknowledged()) return;
            if (!result.missing && read.request.failureAcknowledged(result.failure)) return;
            mFileRefreshConflicts.add(result);
            return;
        }
        if (!read.request.changed(result.disk) && !discardCapturedEdits) {
            read.request.state.acknowledge(read.request, read.tab.path, result.disk);
            return;
        }
        if (!discardCapturedEdits) {
            mFileRefreshConflicts.add(result);
            return;
        }
        applyOpenedFileReload(result);
    }

    /**
     * setText 没有文本变化回调: 需显式同步源码、诊断与查找界面。
     * setText has no text-change callback: sync sources, diagnostics and find UI explicitly.
     */
    private void applyOpenedFileReload(FileRefreshResult result) {
        FileRefreshRead read = result.read;
        if (!openedFileReadCurrent(read)) return;
        CodeEditorView editor = read.editor;
        if (!result.disk.text.equals(editor.getText())) {
            int startLine = editor.getSelectionStartLine(), startCol = editor.getSelectionStartColumn();
            int endLine = editor.getSelectionEndLine(), endCol = editor.getSelectionEndColumn();
            int scrollX = editor.getScrollX(), scrollY = editor.getScrollY();
            editor.setText(result.disk.text);
            editor.setSelection(startLine, startCol, endLine, endCol);
            editor.restoreScroll(scrollX, scrollY);
        }
        read.request.state.saved(read.tab.path, result.disk);
        read.tab.dirty = false;
        updateDirtyMark(read.tab);
        syncProjectSources(true);
        scheduleProjectErrorScan(200);
        if (editor == mEditor) {
            refreshFindMatches();
            refreshToolbarState();
        }
        saveSession();
    }

    private void keepOpenedFileEdits(FileRefreshResult result) {
        if (!openedFileReadCurrent(result.read)) {
            if (openedFileReadAlive(result.read)) rereadOpenedFile(result.read, false);
            return;
        }
        FileRefreshRead read = result.read;
        OpenedFileRefresh.State state = read.request.state;
        if (result.disk != null) {
            if (read.tab.dirty) {
                state.acknowledge(read.request, read.tab.path, result.disk);
                rereadOpenedFile(read, false);
            } else if (saveTabQuiet(read.tab, true, result)) {
                saveSession();
            }
            return;
        }
        if (result.missing) {
            state.acknowledgeMissing(read.request, read.tab.path);
        } else {
            state.acknowledgeFailure(read.request, read.tab.path, result.failure);
        }
        read.tab.dirty = true;
        updateDirtyMark(read.tab);
        syncProjectSources(true);
        scheduleProjectErrorScan(200);
        saveSession();
    }

    private void discardDeletedOpenedFile(FileRefreshResult result) {
        if (!openedFileReadCurrent(result.read)) {
            if (openedFileReadAlive(result.read)) rereadOpenedFile(result.read, false);
            return;
        }
        int index = TabModel.indexOfIdentity(mTabs, result.read.tab);
        if (index >= 0) {
            // 按钮在销毁标签之后才关对话框;
            // The button dismisses the dialog after tab disposal;
            // 移除过程中不要再检查。
            // do not recheck mid-removal.
            mFileRefreshDialogRead = null;
            doCloseTab(index);
        }
    }

    /**
     * 等排队的每次选择与新的磁盘读取都完成后, 才恢复保存。
     * Resume saving only after every queued choice and fresh disk read has completed.
     */
    private void finishOpenedFileRefresh() {
        if (!mFileRefreshResumed || mFileRefreshDialog != null || !mFileRefreshConflicts.isEmpty()
                || mFileRefreshReadCount != 0 || isFinishing() || isDestroyed()) return;
        if (mFileRefreshRecheck) {
            mFileRefreshRecheck = false;
            refreshOpenedFiles();
            return;
        }
        mFileRefreshAutoSavePaused = false;
        updateAutoSaveSchedule();
    }

    /**
     * 每处变更都要一次明确的按钮选择, 包括未修改缓冲的变更。
     * Every change needs an explicit button choice, including changes to clean buffers.
     */
    private void showNextFileRefreshConflict() {
        if (!mFileRefreshResumed || mFileRefreshDialog != null || isFinishing() || isDestroyed()) return;
        while (!mFileRefreshConflicts.isEmpty()) {
            final FileRefreshResult result = mFileRefreshConflicts.remove(0);
            if (!openedFileReadCurrent(result.read)) {
                if (openedFileReadAlive(result.read)) rereadOpenedFile(result.read, false);
                continue;
            }
            mFileRefreshDialogRead = result.read;
            int title = result.missing ? R.string.external_file_deleted_title
                    : result.failure != null ? R.string.external_file_read_failed_title
                    : R.string.external_file_changed_title;
            String message = result.missing
                    ? getString(R.string.external_file_deleted_message, result.read.tab.path)
                    : result.failure != null
                    ? getString(R.string.external_file_read_failed, result.read.tab.path, result.failure)
                    : getString(result.read.tab.dirty ? R.string.external_file_changed_dirty_message
                            : R.string.external_file_changed_message, result.read.tab.path);
            final android.app.AlertDialog dialog = dialogBuilder()
                    .setTitle(title)
                    .setMessage(message)
                    .setCancelable(false)
                    .setPositiveButton(result.missing ? R.string.external_file_keep_file : R.string.external_file_keep_edits,
                            new android.content.DialogInterface.OnClickListener() {
                                @Override public void onClick(android.content.DialogInterface ignored, int which) {
                                    keepOpenedFileEdits(result);
                                }
                            })
                    .setNegativeButton(result.missing ? R.string.external_file_discard_file
                                    : result.failure != null ? R.string.external_file_retry : R.string.external_file_reload,
                            new android.content.DialogInterface.OnClickListener() {
                                @Override public void onClick(android.content.DialogInterface ignored, int which) {
                                    if (result.missing) discardDeletedOpenedFile(result);
                                    else if (openedFileReadCurrent(result.read)) rereadOpenedFile(result.read, result.failure == null);
                                    else if (openedFileReadAlive(result.read)) rereadOpenedFile(result.read, false);
                                }
                            })
                    .create();
            dialog.setCanceledOnTouchOutside(false);
            dialog.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
                @Override public void onDismiss(android.content.DialogInterface ignored) {
                    if (mFileRefreshDialog == dialog) {
                        mFileRefreshDialog = null;
                        mFileRefreshDialogRead = null;
                        showNextFileRefreshConflict();
                    }
                }
            });
            mFileRefreshDialog = dialog;
            dialog.show();
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).requestFocus();
            return;
        }
        finishOpenedFileRefresh();
    }

    @Override protected void onResume() {
        super.onResume();
        mEditorResumeToken = null;
        mRunControlResumed = true;
        RunConsoleSession.observe(mRunSessionChanged);
        refreshToolbarState();
        showAutoSaveFailure();
        if (mCrashReportDialog == null) mCrashReportDialog = new CrashReportDialog(this);
        mCrashReportDialog.showPending(mDarkTheme);
        mFileRefreshResumed = true;
        applyFileTreeSettings();
        // 从别处拷了 jar 回来: 自动重载(不提示)
        // A jar copied in from elsewhere reloads automatically, with no prompt.
        reloadClasspathIfLibChanged();
        if (syncProjectSources(false)) scheduleProjectErrorScan(350);
        refreshOpenedFiles();
    }

    /**
     * 项目依赖目录下的 jar(作为编译/打包/补全/诊断的类路径根)。
     * 目录口径在 {@link ProjectConfig#libJars}(控制台那条运行路径也用它) —— 不各自扫一遍目录。
     * Dependency jars act as classpath roots for compile, package, completion and diagnostics.
     * The rule lives in {@link ProjectConfig#libJars}, also used by the console path.
     */
    private java.util.List<String> projectLibJars() {
        return (mProjectConfig == null || mProjectRoot == null)
                ? new java.util.ArrayList<String>() : mProjectConfig.libJars(mProjectRoot);
    }

    // 会话状态(启动还原)
    // Session state (restored on launch).

    /**
     * 会话在偏好里的键(按项目根分开存, 换项目不串)
     * Session preference key, stored per project root so projects never mix.
     */
    private String sessionKey(File root) {
        return "session:" + (root == null ? "" : root.getAbsolutePath());
    }

    private android.util.AtomicFile editorResumeFile() {
        return new android.util.AtomicFile(new File(getFilesDir(), "editor-resume"));
    }

    private String editorResumeKey(File root) {
        return sessionKey(root) + ":editor-resume";
    }

    /**
     * 即使 Android 结束 Activity 时没有保存 Bundle, 也记录一次检查点。
     * Record a checkpoint even when Android finishes the Activity without saving a Bundle.
     */
    private boolean checkpointEditorSession() {
        if (mProjectRoot == null || mGitReplacingProject || mGitProjectWasReplaced || gitWorktreeBusy())
            return false;
        if (mEditorResumeToken != null) return true;
        mEditorResumeToken = java.util.UUID.randomUUID().toString();
        boolean written = updateEditorResumeSnapshot();
        android.content.SharedPreferences.Editor preferences = getSharedPreferences(PREFS, MODE_PRIVATE).edit();
        String key = editorResumeKey(mProjectRoot);
        if (written) {
            preferences.putString(key, mEditorResumeToken).apply();
        } else {
            mEditorResumeToken = null;
            preferences.putString(key, "").apply();
        }
        return written;
    }

    /**
     * 把大缓冲区存在 Android 的保存状态 Bundle 之外。
     * Store large buffers outside Android's saved-state Bundle.
     */
    private boolean updateEditorResumeSnapshot() {
        if (mEditorResumeToken == null || mProjectRoot == null || mGitReplacingProject
                || mGitProjectWasReplaced || gitWorktreeBusy()) return false;
        EditorResumeState snapshot = new EditorResumeState(mProjectRoot.getAbsolutePath(), mEditorResumeToken);
        for (TabModel.Tab<CodeEditorView> tab : mTabs) {
            OpenedFileRefresh.State state = mOpenedFileStates.get(tab);
            if (tab.path != null && tab.payload != null && state != null)
                snapshot.put(tab.path, tab.payload.getText(), state.diskFingerprint(), tab.dirty,
                        tab.payload.captureUndoHistory());
        }
        if (snapshot.isEmpty()) return false;
        android.util.AtomicFile file = editorResumeFile();
        java.io.FileOutputStream output = null;
        try {
            output = file.startWrite();
            snapshot.write(output);
            file.finishWrite(output);
            return true;
        } catch (java.io.IOException failure) {
            file.failWrite(output);
            android.util.Log.w("JIDE", "Could not save editor buffers for Activity restoration", failure);
            return false;
        }
    }

    private EditorResumeState readEditorResumeSnapshot(Bundle state) {
        if (mProjectRoot == null) return null;
        String latest = getSharedPreferences(PREFS, MODE_PRIVATE)
                .getString(editorResumeKey(mProjectRoot), null);
        String token = state == null ? null : state.getString("editor.resume.token");
        if (token == null) token = latest;
        if (token == null || token.isEmpty() || (latest != null && !token.equals(latest))) return null;
        try (java.io.FileInputStream input = editorResumeFile().openRead()) {
            EditorResumeState snapshot = EditorResumeState.read(input);
            return token.equals(snapshot.token) && mProjectRoot.getAbsolutePath().equals(snapshot.project)
                    ? snapshot : null;
        } catch (java.io.IOException failure) {
            android.util.Log.w("JIDE", "Could not restore editor buffers", failure);
            return null;
        }
    }

    /**
     * 把当前会话写进偏好: 标签顺序 / 置顶 / 选中 / 各文件的现场(光标 + 字号 + 滚动位置)
     * Write the session to preferences: tab order, pinning, selection, and each file's state.
     */
    private void saveSession() {
        if (mGitReplacingProject || mGitProjectWasReplaced) return;
        saveDatabaseSession();
        if (mProjectRoot == null) return;
        EditorSession s = new EditorSession();
        for (int i = 0; i < mTabs.size(); i++) {
            TabModel.Tab<CodeEditorView> t = mTabs.get(i);
            // 未命名标签不还原(内容不在磁盘上)
            // Untitled tabs are not restored; their content is not on disk.
            if (t.payload == null || t.path == null) continue;
            s.tabs.add(t.path);
            s.setState(t.path,
                    t.payload.getCursorLine(), t.payload.getCursorColumn(),
                    // 字号(捏合可以只改一个标签)
                    // Font size; a pinch can change just one tab.
                    t.payload.getTextSizePx(),
                    t.payload.getScrollX(), t.payload.getScrollY(), // 滚动位置 / Scroll position.
                    t.payload.foldedLines());                       // 已折叠的块 / Folded blocks.
        }
        s.pinned = mPinnedTab;
        TabModel.Tab<CodeEditorView> act = activeTabOrNull();
        s.active = (act == null) ? null : act.path;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString(sessionKey(mProjectRoot), s.toJson()).apply();
    }

    /**
     * 启动/打开项目后还原会话: 逐个打开标签 → 恢复置顶与选中 → 恢复各文件的现场。
     * Restore after launch or open: open tabs, restore pinning and selection, then each file.
     *
     * 现场按"字号 → 光标 → 滚动"的顺序落: 字号决定行高与内容尺寸(滚动上限), 必须先;
     * 光标(setCursorPosition)内部会"把光标露出来"滚一次视口, 所以滚动位置最后落才对。
     * 启动时视图还没测量, {@link CodeEditorView#restoreScroll} 会把请求挂起到首次布局。
     * State applies as size, cursor, scroll: the size sets row height, so it comes first;
     * setCursorPosition scrolls to reveal the cursor, so the scroll position applies last.
     * The view is unmeasured at launch, so {@link CodeEditorView#restoreScroll} defers it.
     */
    private void restoreSession(File root) {
        restoreSession(root, null);
    }

    private void restoreSession(File root, EditorResumeState snapshot) {
        if (root == null) return;
        EditorSession s = EditorSession.parse(getSharedPreferences(PREFS, MODE_PRIVATE)
                .getString(sessionKey(root), null));
        if (s.isEmpty()) return;
        mRestoringSession = true;
        try {
            restoreSessionTabs(s, snapshot);
        } finally {
            mRestoringSession = false;
            if (mActiveTab >= 0 && mActiveTab < mTabs.size()) {
                activateTab(mActiveTab);
                centerTab(mTabs.get(mActiveTab));
            }
        }
    }

    private void restoreSessionTabs(EditorSession s, EditorResumeState snapshot) {
        int opened = 0;
        for (int i = 0; i < s.tabs.size(); i++) {
            if (DatabaseDocumentKey.isDatabase(s.tabs.get(i))) continue;
            File f = new File(s.tabs.get(i));
            String path = f.getAbsolutePath();
            EditorResumeState.Entry saved = snapshot == null ? null : snapshot.get(path);
            if (saved != null) {
                addTab(f, TabModel.titleOf(path), saved.text,
                        OpenedFileRefresh.State.restored(path, saved.diskFingerprint),
                        saved.dirty, saved.history);
            } else {
                if (!f.isFile()) continue;
                openFile(f);
            }
            opened++;
        }
        if (opened == 0) return;
        if (s.pinned != null && TabModel.indexOf(mTabs, s.pinned) >= 0) {
            mPinnedTab = s.pinned;
            refreshTabs();
        }
        if (s.active != null) {
            int at = TabModel.indexOf(mTabs, s.active);
            if (at >= 0) activateTab(at);
        }
        for (int i = 0; i < mTabs.size(); i++) {
            TabModel.Tab<CodeEditorView> t = mTabs.get(i);
            if (t.payload == null) continue;
            EditorSession.FileState st = s.stateOf(t.path);
            if (st == null) continue;
            // 字号: 每个标签按自己保存的值
            // Font size: each tab uses its own saved value.
            if (st.hasFont()) t.payload.setTextSizePx(st.fontPx);
            // 光标越界由 setCursorPosition 内部夹取
            // setCursorPosition clamps an out-of-range cursor.
            t.payload.setCursorPosition(st.line, st.col);
            // 折叠在光标之后落: 光标若在折叠区内, setCursorPosition 会把折叠展开(视图的既有规则),
            // Folds apply after the cursor: setCursorPosition expands a fold holding the cursor,
            // 顺序反了就成了"折叠状态没恢复"视图会把这种光标改锚到折叠块末尾 } 之后。
            // reversed, the fold state is not restored and the cursor re-anchors past the block.
            t.payload.setFoldedLines(st.folds);
            // 滚动位置: 最后落, 压过"露出光标"
            // Scroll position: applied last, overriding the reveal-cursor scroll.
            t.payload.restoreScroll(st.scrollX, st.scrollY);
        }
        // 新开的标签从"当前活着的编辑器"复制设置(见 newEditor): 让设置载体跟上还原后的字号
        // New tabs copy settings from the live editor (see newEditor) to track the restored size.
        TabModel.Tab<CodeEditorView> act = activeTabOrNull();
        if (act != null && act.payload != null) mSettingsSource.setTextSizePx(act.payload.getTextSizePx());
    }

    /**
     * 打开项目: 用系统目录选择器在存储卡上任意选
     * SAF 给的是 tree Uri, 这里把它映射回真实路径 —— 编译/运行/打包与 Termux 侧都靠真实路径,
     * 映射不出来就明确提示换位置(不静默失败)。
     * Open project: pick any folder on storage with the system directory picker;
     * SAF returns a tree Uri, mapped to a real path, since compile, run and packaging need one,
     * and a failed mapping tells the user to pick another location instead of failing silently.
     */
    private void openProjectDialog() {
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivityForResult(intent, REQ_PICK_PROJECT);
        } catch (Throwable t) {
            AppToast.show(this, R.string.picker_failed, AppToast.LENGTH_SHORT);
        }
    }

    /**
     * SAF 的 tree Uri -> 真实文件路径(primary 与 SD 卡卷各一支)
     * SAF tree Uri to a real path, with separate branches for primary and SD card volumes.
     */
    private File realPathOf(android.net.Uri treeUri) {
        if (treeUri == null) return null;
        String docId = null;
        try {
            docId = android.provider.DocumentsContract.getTreeDocumentId(treeUri);
        } catch (Throwable ignore) { }
        if (docId == null) docId = treeUri.getLastPathSegment();
        if (docId == null) return null;
        int colon = docId.indexOf(':');
        String volume = (colon > 0) ? docId.substring(0, colon) : "primary";
        String rel = (colon >= 0) ? docId.substring(colon + 1) : docId;
        File base = "primary".equals(volume)
                ? android.os.Environment.getExternalStorageDirectory()
                : new File("/storage/" + volume);
        return (rel == null || rel.length() == 0) ? base : new File(base, rel);
    }

    /**
     * 切换项目: 先处理未保存的标签, 再换根并持久化
     * Switch project: settle unsaved tabs first, then swap the root and persist it.
     */
    private void openProject(File dir) {
        if (gitWorktreeBusy()) { showGitBusy(); return; }
        if (dir == null || DatabaseProjectState.same(mProjectRoot, dir)) return;
        requestDatabaseProjectClose(()->openProjectApproved(dir));
    }
    private void openProjectApproved(File dir) {
        if (gitWorktreeBusy()) { showGitBusy(); return; }
        if(mDatabaseWorkspace!=null&&!persistDatabaseSession(true)){
            dialogBuilder().setMessage(R.string.database_sql_save_failed).setPositiveButton(R.string.action_ok,null).show();return;
        }
        saveSession();
        if (!closeAllTabs(true)) {
            dialogBuilder()
                    .setTitle(R.string.save_failed_title)
                    .setMessage(R.string.close_project_failed)
                    .setPositiveButton(R.string.action_ok, null)
                    .show();
            return;
        }
        hideGitSidebar();
        detachProjectDatabaseWorkspace();
        clearProjectErrors();
        mProjectRoot = dir;
        attachProjectDatabaseWorkspace();
        mProjectConfig = null;
        mLibFingerprint = null;
        EcjOptions.setProjectJdk(JavaLevel.DEFAULT);
        // 配置对话框尚未确认时，先用新目录的默认源码根，
        // Until the config dialog is confirmed, use the new directory's default source root
        // 清掉旧项目依赖。
        // and drop the old project dependencies.
        reloadProjectClasspath();
        mTreePanel.setRoot(dir);
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString(KEY_PROJECT, dir.getAbsolutePath()).apply();
        updateToolbarTitle();
        updateEmptyState();
        // jide.json: 有则读取, 没有则弹窗配置
        // jide.json: read it when present, otherwise prompt for config.
        loadOrAskProjectConfig(dir, null);
        // 还原上次的标签/置顶/选中/光标
        // Restore the previous tabs, pinning, selection and cursor.
        restoreSession(dir);
        restoreDatabaseSession(null);
        AppToast.show(this, getString(R.string.toast_project_opened, dir.getName()),
                AppToast.LENGTH_SHORT);
    }

    /**
     * 关闭项目: 回到"没有项目"的状态
     * Close the project: return to the no-project state.
     */
    /**
     * 关掉当前项目: 逐个标签收尾(未保存的先存, 存不下去就保留该标签并如实报错)、
     * 清掉项目根与配置。
     * Close the project: settle each tab first, saving unsaved ones and keeping any failed save,
     * then clear the project root and config.
     *
     * @return 是否完全关闭(还有标签没关掉时返回 false —— 比如某个文件保存失败) / Whether the project closed fully.
     */
    private boolean closeProject() {
        if (gitWorktreeBusy()) { showGitBusy(); return false; }
        if (mProjectRoot == null) return true;
        if(mDatabaseWorkspace!=null&&!persistDatabaseSession(true))return false;
        saveSession();
        if (!closeAllTabs(true)) return false;
        hideGitSidebar();
        detachProjectDatabaseWorkspace();
        clearProjectErrors();
        mProjectRoot = null;
        mProjectConfig = null;
        // 换项目: 指纹作废, 下次进来必然按新项目重载
        // Project change: the fingerprint is void, so the next entry reloads for the new project.
        mLibFingerprint = null;
        // 没有项目了: 编译级别回到默认
        // No project, so the compile level returns to the default.
        EcjOptions.setProjectJdk(JavaLevel.DEFAULT);
        // 设置载体也不能保留旧项目类路径
        // The settings carrier must not keep the old project classpath.
        reloadProjectClasspath();
        mTreePanel.setRoot(null);
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().remove(KEY_PROJECT).apply();
        updateToolbarTitle();
        updateEmptyState();
        return true;
    }

    /**
     * 创建成功后才切换项目；输入、取消或创建失败均保留当前项目。
     * Switch only after a successful create; input, cancel or failure keeps the current project.
     */
    private void createProjectFlow() {
        if (gitWorktreeBusy()) { showGitBusy(); return; }
        askNewProjectName();
    }

    /**
     * 问项目名(主题化的输入弹窗):
     * 校验与建目录全在纯类 {@link ProjectFiles#createProject}
     * Ask for the project name in a themed input dialog:
     * validation and directory creation live in {@link ProjectFiles#createProject}.
     */
    private void askNewProjectName() {
        // 注意: dialog_text_input 的根是 LinearLayout(输入框是里面的 dialog_input) ——
        // Note: dialog_text_input's root is a LinearLayout (the input is dialog_input),
        // 直接把充气结果强转成 EditText 会 ClassCastException。
        // so casting the inflated view to EditText throws ClassCastException.
        // 与文件树里的新建/重命名弹窗同一套用法。
        // The file tree's new and rename dialogs use the same pattern.
        View content = android.view.LayoutInflater.from(this)
                .inflate(R.layout.dialog_text_input, null, false);
        final android.widget.EditText input =
                (android.widget.EditText) content.findViewById(R.id.dialog_input);
        input.setHint(R.string.new_project_name_hint);
        themeDialogInput(input);
        ProjectNameInputFilter.apply(input);
        android.widget.LinearLayout form = (android.widget.LinearLayout) content;
        form.setPadding(form.getPaddingLeft(), dp(4), form.getPaddingRight(), form.getPaddingBottom());
        final File projectsRoot = ProjectFiles.projectsRoot();
        final TextView location = new TextView(dialogContext());
        location.setText(projectsRoot.getAbsolutePath() + File.separator);
        input.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                String name = text.toString().trim();
                location.setText(name.isEmpty() ? projectsRoot.getAbsolutePath() + File.separator
                        : new File(projectsRoot, name).getAbsolutePath());
            }
            @Override public void afterTextChanged(android.text.Editable value) { }
        });
        location.setTextSize(12);
        location.setTextColor(getResources().getColor(mDarkTheme
                ? R.color.settings_desc_dark : R.color.settings_desc));
        android.widget.LinearLayout.LayoutParams locationSize =
                new android.widget.LinearLayout.LayoutParams(-1, -2);
        locationSize.bottomMargin = dp(8);
        form.addView(location, 0, locationSize);
        dialogBuilder()
                .setTitle(R.string.menu_new_project)
                .setView(content)
                .setPositiveButton(R.string.action_ok, new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) {
                        doCreateProject(input.getText().toString());
                    }
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    /**
     * 真正建项目: 结果码 -> 文案, 成功后直接打开
     * Create the project for real: map the result code to a message and open it on success.
     */
    private void doCreateProject(String name) {
        File base = ProjectFiles.projectsRoot();
        int r = ProjectFiles.createProject(base, name, readMainTemplate());
        if (r == ProjectFiles.ERR_EMPTY_NAME) {
            AppToast.show(this, R.string.err_name_empty, AppToast.LENGTH_SHORT);
            return;
        }
        if (r == ProjectFiles.ERR_BAD_NAME) {
            AppToast.show(this, R.string.err_name_slash, AppToast.LENGTH_SHORT);
            return;
        }
        if (r == ProjectFiles.ERR_EXISTS) {
            dialogBuilder()
                    .setTitle(R.string.new_project_failed)
                    .setMessage(R.string.new_project_exists)
                    .setPositiveButton(R.string.action_ok, null)
                    .show();
            return;
        }
        if (r != ProjectFiles.OK) {
            dialogBuilder()
                    .setTitle(R.string.new_project_failed)
                    .setMessage(getString(R.string.new_project_failed_msg, base.getAbsolutePath()))
                    .setPositiveButton(R.string.action_ok, null)
                    .show();
            return;
        }
        // 建好了就直接打开(openProject 自己会提示"已打开项目: xxx", 不再叠一条 toast)
        // Open it right after creation; openProject already toasts it, so no second toast.
        openProject(new File(base, name.trim()));
    }

    /**
     * 新建项目用的 Main.java 模板(与其它随包资产一样放 assets:
     * 改模板不用改代码)
     * Main.java template for new projects, shipped in assets like other packaged assets:
     * template edits need no code change.
     */
    private String readMainTemplate() {
        java.io.InputStream in = null;
        try {
            in = getAssets().open("templates/Main.java");
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return bo.toString("UTF-8");
        } catch (Throwable t) {
            // 模板缺失不该挡住"建项目": 建出空 src/ 让用户自己写
            // A missing template must not block creation; an empty src/ lets the user start.
            return "";
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignore) { }
        }
    }

    private void closeProjectDialog() {
        dialogBuilder()
                .setTitle(R.string.dlg_close_project)
                .setMessage(R.string.dlg_close_project_msg)
                .setPositiveButton(R.string.action_close, new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int which) {
                        requestDatabaseProjectClose(()->{
                        // 有文件没存下去: 如实说明, 不静默丢内容
                        // A file did not save: say so plainly and never drop content silently.
                        if (!closeProject()) {
                            dialogBuilder()
                                    .setTitle(R.string.save_failed_title)
                                    .setMessage(R.string.close_project_failed)
                                    .setPositiveButton(R.string.action_ok, null)
                                    .show();
                            return;
                        }
                        AppToast.show(MainActivity.this, R.string.toast_project_closed,
                                AppToast.LENGTH_SHORT);
                        });
                    }
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    /**
     * 切换或关闭项目时先保存所有脏标签；任一失败就保留整个工作区。
     * Save all dirty tabs before switching or closing a project; any failure keeps everything.
     */
    private boolean closeAllTabs(boolean saveDirty) {
        if (gitWorktreeBusy()) return false;
        if (saveDirty && saveAllDirtyQuiet()[1] > 0) return false;
        cancelOpenedFileRefresh();
        TabModel.Tab<CodeEditorView> previous = activeTabOrNull();
        for (int i = mTabs.size() - 1; i >= 0; i--) {
            if (mTabs.get(i).payload == null) continue;
            forgetOpenedFile(mTabs.get(i));
            CodeEditorView editor = mTabs.get(i).payload;
            mEditorHost.removeView(editor);
            mLiveErrorsReady.remove(editor);
            mJavaDiags.remove(editor);
            editor.disposeBackgroundWork();
            mTabs.remove(i);
        }
        mActiveTab = TabModel.indexOfIdentity(mTabs, previous);
        if (mActiveTab < 0 && !mTabs.isEmpty()) mActiveTab = 0;
        mEditor = null;
        if (mPinnedTab != null && TabModel.indexOf(mTabs, mPinnedTab) < 0) mPinnedTab = null;
        syncProjectSources(true);
        refreshTabs();
        if (mActiveTab >= 0) activateTab(mActiveTab);
        updateEmptyState();
        return true;
    }

    /**
     * 把"设置"里的取值落到所有编辑器(启动时与从设置界面返回时各调一次)
     * Apply the Settings values to every editor; called at launch and on return from Settings.
     */
    private void applySettingsFromPrefs() {
        final android.content.SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        applyFileTreeSettings();
        final boolean dark = p.getBoolean("set_dark", true);
        final boolean useTabs = p.getBoolean("set_use_tabs", false);
        final int tabSize = p.getInt("set_tab_size", 4);
        final boolean folding = p.getBoolean("set_folding", true);
        final boolean blockGuides = p.getBoolean("set_block_guides", true);
        final int blockGuideMinLines = p.getInt("set_block_guide_min_lines", 3);
        final boolean gutter = p.getBoolean("set_gutter", true);
        final boolean paramInfo = p.getBoolean("set_param_info", true);
        final boolean completion = p.getBoolean("set_completion", true);
        final boolean diagScroll = p.getBoolean("set_diag_scroll", true);
        final int scrollInertia = p.getInt("set_scroll_inertia", 100);
        final boolean systemScrollInertia = p.getBoolean("set_system_scroll_inertia", false);
        final int scrollDeceleration = p.getInt("set_scroll_deceleration", 500);
        final java.util.Map<String, String> formatterOptions = new JdtFormatterPreferences(p).overrides();
        final com.jide.app.inline.InlineCompletionConfig inlineCompletion = new InlineCompletionPreferences(this, p).read();
        final boolean autoKb = p.getBoolean("set_auto_keyboard", true);
        final boolean ccase = p.getBoolean("set_case_sensitive", false);
        final String matchMode = p.getString(CompletionSettingsActivity.KEY_MATCH_MODE,
                com.jide.app.lang.jdt.JdtCompletionSettings.PREFIX);
        final boolean autoImport = p.getBoolean(CompletionSettingsActivity.KEY_AUTO_IMPORT, true);
        final boolean officialCompletion = CompletionSettingsActivity.usesOfficialEngine(p);
        final boolean enterOk = p.getBoolean("set_enter_confirm", true);
        final boolean popupWide = p.getBoolean("set_popup_wide", false);
        final boolean diagOn = p.getBoolean("set_diagnostics", true);
        final boolean methodUsageAnalysis = p.getBoolean("set_method_usage_analysis", true);
        final boolean unusedMemberHighlight = p.getBoolean("set_unused_member_highlight", true);
        final boolean warningsOn = p.getBoolean("set_warnings", true);
        mShowDiagnosticStatus = p.getBoolean("set_show_diagnostic_status", true);
        final boolean warningsChanged = mWarningsOn != warningsOn
                || com.jide.app.lang.ecj.EcjOptions.warningsEnabled() != warningsOn;
        mWarningsOn = warningsOn;
        com.jide.app.lang.ecj.EcjOptions.setWarningsEnabled(warningsOn);
        if (warningsChanged) {
            // 选项变化就是新的项目环境, 即使源码文本没变。
            // An option change is a new project environment, even when source text is unchanged.
            mProjectSources.invalidate();
            invalidateSharedDiagnostics();
        }
        eachEditor(new EditorSetting() {
            @Override public void apply(CodeEditorView e) {
                e.setThemeKind(dark ? EditorTheme.THEME_DARK : EditorTheme.THEME_LIGHT);
                e.setUseTabs(useTabs);
                e.setTabSize(tabSize);
                e.setFoldingEnabled(folding);
                e.setBlockGuidesEnabled(blockGuides);
                e.setBlockGuideMinLines(blockGuideMinLines);
                e.setMethodUsageAnalysisEnabled(methodUsageAnalysis);
                e.setUnusedMemberHighlightEnabled(unusedMemberHighlight);
                e.setGutterPinned(gutter);
                e.setParameterInfoEnabled(paramInfo);
                e.setCompletionEnabled(completion);
                e.setInlineCompletionConfig(inlineCompletion);
                e.setDiagonalScroll(diagScroll);
                e.setScrollInertiaPercent(scrollInertia);
                e.setSystemScrollInertia(systemScrollInertia);
                e.setScrollDeceleration(scrollDeceleration);
                e.getCodeStyle().setJdtOptions(formatterOptions);
                e.setAutoShowKeyboard(autoKb);
                e.setSmartCompletion(true);
                e.setOfficialJavaCompletion(officialCompletion);
                e.setCompletionCaseSensitive(ccase);
                e.setCompletionMatchMode(matchMode);
                e.setCompletionAutoImport(autoImport);
                e.setCompletionEnterConfirms(enterOk);
                e.setCompletionFixedWidth(popupWide);
            }
        });
        setDiagnosticsEnabled(diagOn);
        if (diagOn && warningsChanged) scheduleProjectErrorScan(0);
        applyUiTheme();
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
