package com.jide.app.editor;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Rect;
import android.graphics.Shader;
import android.os.Build;
import android.os.Bundle;
import android.os.Parcelable;
import android.os.SystemClock;
import android.text.InputType;
import android.util.AttributeSet;
import android.util.DisplayMetrics;
import android.util.SparseArray;
import android.view.GestureDetector;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewTreeObserver;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.ExtractedText;
import android.view.inputmethod.ExtractedTextRequest;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputContentInfo;
import android.view.inputmethod.InputMethodManager;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import com.jide.app.R;
import com.jide.app.inline.InlineCompletionConfig;
import com.jide.app.inline.InlineCompletionContext;
import com.jide.app.project.EditorResumeState;
import com.jide.app.lang.IncrementalLex;
import com.jide.app.lang.JavaHighlighter;
import com.jide.app.lang.LanguageSpec;
import com.jide.app.lang.RuleHighlighter;
import com.jide.app.lang.completion.CodeCompleter;
import com.jide.app.lang.completion.CompletionPopupGeometry;
import com.jide.app.lang.completion.CompletionPresentation;
import com.jide.app.lang.completion.CompletionReuse;
import com.jide.app.lang.completion.CompletionStatistics;
import com.jide.app.lang.completion.JavaCompletionContext;
import com.jide.app.lang.completion.JavaReturnContext;
import com.jide.app.lang.completion.ImportCompletion;
import com.jide.app.lang.completion.ParameterInfo;
import com.jide.app.lang.completion.ProjectClasspath;
import com.jide.app.lang.ecj.EcjCompletionCore;
import com.jide.app.lang.ecj.EcjOptions;
import com.jide.app.lang.jdt.JdtCompletionAdapter;
import com.jide.app.lang.jdt.JdtEditorCompletion;
import com.jide.app.ui.AppToast;
import com.jide.app.util.EdgeAutoScroll;
import com.jide.app.project.ProjectSourceModel;

public class CodeEditorView extends View {

    // 常量。
    // Constants.
    private static final int MAX_TOKEN_CACHE = 2048;
    // 诊断文件上限。
    // Size limit of the diagnostic file.
    private static final long MAX_TRACE_BYTES = 2L * 1024 * 1024;
    // 单条诊断长度上限。
    // Maximum length of one diagnostic line.
    private static final int MAX_TRACE_LINE = 200;
    private static final int MAX_UNDO_STACK = EditorResumeState.MAX_HISTORY_FRAMES;
    private static final long MAX_UNDO_CHARS = 4L * 1024 * 1024;
    private static final long UNDO_COALESCE_MS = 500L;
    private static final float LINE_HEIGHT_FACTOR = 1.35f;
    private static final int DEFAULT_TAB_SIZE = 4;
    private static final float BLINK_INTERVAL_MS = 500f;

    // 数据模型。
    // Data model.
    private ArrayList<StringBuilder> mLines = new ArrayList<StringBuilder>();
    // 每行起始绝对偏移。
    // Absolute offset where each line starts.
    private int[] mLineStart = new int[1];
    private int mTotalLength = 0;
    private String mTextSnapshot;
    private volatile long mTextRevision;
    // 每行进入词法状态: 普通、块注释、Java 文本块。
    // Lexical state entering each line: normal, block comment or Java text block.
    private byte[] mBlockState = new byte[1];

    // 光标 / 选区。
    // Caret and selection.
    private int mCurLine = 0, mCurCol = 0;
    private int mAnchorLine = 0, mAnchorCol = 0;
    // 输入法组合区（绝对偏移）。
    // IME composition range (absolute offsets).
    private int mCompStart = -1, mCompEnd = -1;
    private boolean mRestoringHistory;
    private InlineCompletionConfig mInlineConfig = InlineCompletionConfig.defaults();
    private InlineCompletionSupport mInlineCompletion;
    private InlinePreviewLayout mInlinePreviewLayout;
    private java.util.List<MethodUsage> mMethodUsages = java.util.Collections.emptyList();
    private java.util.Map<Integer, java.util.List<MethodUsage>> mMethodUsageHeaders = java.util.Collections.emptyMap();
    private java.util.List<MethodUsage> mUnusedMembers = java.util.Collections.emptyList();
    private java.util.Map<Integer, java.util.List<MethodUsage>> mUnusedMemberNames = java.util.Collections.emptyMap();
    private boolean mUnusedMembersDirty = true;
    private boolean mUnusedMemberHighlightEnabled = true;
    private final Paint mMethodUsagePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private boolean mMethodUsageTouch;
    private boolean mMethodUsagesDirty = true;
    private boolean mMethodUsageAnalysisEnabled = true;
    private LatestAnalysisWorker.Cancellation mMethodUsageCancellation;
    private final Runnable mMethodUsageRunnable = new Runnable() {
        @Override public void run() { runMethodUsageAnalysis(); }
    };
    private MethodUsage mMethodUsagePressed;
    private final Paint mInlineProgressPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF mInlineProgressBounds = new RectF();
    private float mInlineDrawOffsetX;
    private float mInlineTouchOffsetX, mInlineTouchOffsetY;
    private boolean mInlineTouchPrepared, mInlineTouchNoFold, mInlineSourceTouch;
    private boolean mInlineTouchTracking, mInlineTouchScrolled;
    private float mInlineTouchDownX, mInlineTouchDownY;
    private long mInlineComposingRevision = -1;
    private int mInlineComposingCaret = -1;
    private final Runnable mInlineRefresh = new Runnable() {
        @Override public void run() { if (inlineCompletionAvailable()) inlineCompletion().changed(); }
    };
    /**
     * 实时随机访问的窗口数据源: 提取上下文时不快照整份大文档。
     * A live random-access window source: extracting context never snapshots a large document.
     */
    private final CharSequence mInlineDocument = new CharSequence() {
        public int length() { return mTotalLength; }
        public char charAt(int index) {
            if (index < 0 || index >= mTotalLength) throw new IndexOutOfBoundsException();
            int line = lineOf(index), column = index - mLineStart[line];
            return column < mLines.get(line).length() ? mLines.get(line).charAt(column) : '\n';
        }
        public CharSequence subSequence(int start, int end) { return getTextRange(start, end); }
    };

    // 主题 / 画笔 / 度量。
    // Theme, paints and metrics.
    private int mThemeKind = EditorTheme.THEME_LIGHT;
    private EditorTheme mTheme = EditorTheme.light();
    private Paint mTextPaint, mGutterPaint, mFoldIndicatorPaint, mSelectionPaint;
    private final Paint mCellMeasurePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float[] mCellAdvance = new float[1];
    private Paint mCurrentLinePaint, mComposePaint;
    private float mTextSize;
    private float mMinTextSize, mMaxTextSize;
    private float mCharWidth;
    private float mLineHeight;
    private float mBaselineOffset;
    private float mGutterBaselineOffset;
    private int mCaretWidth;
    private int mPaddingLeft, mPaddingTop, mPaddingRight, mPaddingBottom;
    private int mNavigationBarInset;
    // 文本行内左缩进(每行首与分隔线之间的间距)。
    // Left inset inside a text row, between the row start and the divider.
    private int mTextLeftGap;
    private float mGutterWidth, mGutterDigitWidth;
    private FoldIndicatorGeometry mFoldIndicatorGeometry;
    // 行号列固定钉在左侧(true)或随内容水平滚动(false)。
    // Gutter pinned to the left edge (true) or scrolled horizontally with the content (false).
    private boolean mGutterPinned = true;
    private int mTabSize = DEFAULT_TAB_SIZE;
    // 缩进风格(空格/tab/续行缩进)。
    // Indent style: spaces, tabs or continuation indent.
    private final CodeStyle mCodeStyle = new CodeStyle();
    /**
     * 非 ASCII 字符单元格宽度缓存(按当前字号度量), 字号变化时清空。
     * Cell-width cache for non-ASCII characters measured at
     * the current text size; cleared when the size changes.
     */
    private final java.util.HashMap<Character, Integer> mWideCache =
            new java.util.HashMap<Character, Integer>();
    private final EditorDragGeometry.CellWidth mDragCellWidths = new EditorDragGeometry.CellWidth() {
        @Override public int width(char current, char next) {
            return charVisualWidth(current, next);
        }
    };

    // 滚动 / 手势。
    // Scrolling and gestures.
    private EditorScroller mScroller;
    private boolean mSearchScrollAnimating;
    private int mScrollInertiaPercent = 100;
    private int mMaxScrollX, mMaxScrollY;
    private double mMaxScrollPositionX, mMaxScrollPositionY;
    // 视图滚动按整数进行: 绘制与命中测试都保留余数,
    // 捏合结束后也一样, 不把末帧吸附到整像素。
    // View scroll is integral. Keep the remainder in both rendering and hit testing,
    // including after the pinch ends, rather than snapping the final frame to pixels.
    private double mScrollRemainderX, mScrollRemainderY;
    private int mTopOverlayHeight;
    private int mMaxVisualWidth, mMaxVisualLine;
    private GestureDetector mGestureDetector;
    private EditorPinchGesture mScaleDetector;
    // 0=无 1=起始把手 2=结束把手。
    // 0 = none, 1 = start handle, 2 = end handle.
    private int mDragHandle = 0;
    private boolean mInSelectionDrag = false;
    private boolean mCaretDrag = false;   // 拖动光标球。 / The caret ball is being dragged.
    // 拖动时手指相对锚点(边界/行底)的抓取偏移。
    // Finger grab offset from the anchor (boundary or line bottom) while dragging.
    private float mGrabDx, mGrabDy;
    private final EdgeAutoScroll.Session mDragAutoScroll = new EdgeAutoScroll.Session();
    private final Rect mDragScrollViewport = new Rect();
    private final Rect mDragScrollWindow = new Rect();
    private final int[] mDragScrollScreen = new int[2];
    private float mDragScrollRawX, mDragScrollRawY;
    private boolean mDragScrollFramePosted;
    private final Runnable mDragScrollFrame = new Runnable() {
        @Override public void run() {
            mDragScrollFramePosted = false;
            runDragAutoScrollFrame();
        }
    };
    private float mHandleRadius;
    private SelectionHandleRenderer mSelectionHandleRenderer;
    private CaretMagnifierPopup mCaretMagnifier;
    private final CaretMagnifierGeometry.TouchSession mMagnifierTouch =
            new CaretMagnifierGeometry.TouchSession();
    private float mMagnifierSourceX, mMagnifierSourceY, mMagnifierCaretX;
    private float mMagnifierSampleFingerX, mMagnifierSampleFingerY;
    private boolean mMagnifierSampleFingerKnown;
    private int mMagnifierRow;
    private final CaretMagnifierGeometry.FingerMotion mMagnifierMotion =
            new CaretMagnifierGeometry.FingerMotion();
    private boolean mMagnifierFramePosted;
    private boolean mMagnifierSampleDirty = true;
    private int mMagnifierAnchorLine, mMagnifierAnchorCol, mMagnifierCurLine, mMagnifierCurCol;
    private float mMagnifierScrollX, mMagnifierScrollY;
    private Object mMagnifierSyntaxSnapshot;
    private EditorTheme mMagnifierThemeSnapshot;
    private long mMagnifierDiagnosticsSnapshot;
    private int mMagnifierHandleSnapshot;
    private final Runnable mMagnifierFrame = new Runnable() {
        @Override public void run() {
            mMagnifierFramePosted = false;
            renderCaretMagnifierFrame();
        }
    };
    private final CaretMagnifierPopup.Renderer mMagnifierRenderer =
            new CaretMagnifierPopup.Renderer() {
                @Override public void drawSample(Canvas canvas, int width, int height, float zoom) {
                    drawCaretMagnifierSample(canvas, width, height, zoom);
                }
            };
    private float mDownX, mDownY;
    private float mScrollTouchSlop, mLastScrollTouchX, mLastScrollTouchY;
    private boolean mTouchScrolling;
    private boolean mTouchMoved = false;
    private boolean mLongPressed = false;
    private boolean mSelectionKeyboardTap = false;
    private android.widget.PopupWindow mSelectionActionsPopup;
    private SelectionActionBar mSelectionActionBar;
    private android.widget.PopupWindow mSelectionMorePopup;
    private android.widget.LinearLayout mSelectionActionsRow;
    private android.widget.TextView[] mSelectionActionButtons =
            new android.widget.TextView[5];
    // 1=选区起点，2=选区终点；拖动后保留该端点。
    // 1 = selection start, 2 = selection end; that endpoint survives dragging.
    private int mSelectionActionsAnchor = 1;
    private int mSelectionActionsReservedTop;
    private boolean mSelectionActionsUpdatePosted;
    private int mSelectionActionsX = Integer.MIN_VALUE, mSelectionActionsY;
    private int mSelectionActionsWidth;
    private int mSelectionActionsTheme = -1;
    private final Runnable mSelectionActionsUpdate = new Runnable() {
        @Override public void run() {
            mSelectionActionsUpdatePosted = false;
            updateSelectionActions();
        }
    };
    // 折叠按钮消费的点击, 不再触发光标定位。
    // The fold button consumed the tap, so caret placement is skipped.
    private boolean mFoldTap = false;
    // 点击折叠行 {...} 之后的空白: 记录折叠行, UP 放光标到块末。
    // Tap on the space after a folded row {...}: records the row so UP places the caret at the block end.
    private int mFoldEndTap = -1;
    // 点击折叠块占位区: UP 时把光标放到 { 之后。
    // Tap on the folded placeholder: UP places the caret after {.
    private int mFoldStartTap = -1;
    // 点折叠行尾段时命中的真实列(点哪落哪)。
    // Real column hit inside the folded row's tail; the caret lands where the finger tapped.
    private int mFoldEndTapCol = -1;
    // 光标虚拟置于折叠块末尾 } 之后(mCurLine 为隐藏的块末行)。
    // The caret is virtualized after the folded block's closing }; mCurLine is the hidden block-end line.
    private boolean mFoldEndCaret = false;
    // 对应折叠起始行(光标绘制行)。
    // Matching fold header line, where the caret is drawn.
    private int mFoldEndCaretLine = -1;
    private long mLastTapUpTime = 0;
    private float mLastTapX, mLastTapY;
    private int mLastTapLine = -1;          // 上次点击所在行。 / Line of the previous tap.
    private int mLastTapWordStart = -1;     // 上次点击所在词区间。 / Word range of the previous tap.
    private int mLastTapWordEnd = -1;
    private int mTouchSlopSq;
    private int mDoubleTapSlop;

    // 高亮缓存。
    // Highlight caches.
    private static final class LineEntry {
        JavaHighlighter.Token[] tokens;
        int count;
        int endState;
        // 延迟生成的描边字形快照; 随行 token 缓存一起失效。
        // Lazy styled-ink snapshot; invalidated with the line token cache.
        char[] glyphChars;
        long italicMetricsVersion = -1;
        SparseArray<ItalicGlyphFit> wideItalicFits;
        java.util.List<SyntaxHighlightModel.Span> syntaxSpans;
        java.util.List<MethodUsage> methodUsages;
        java.util.List<SyntaxHighlightModel.Run> styledRuns;
    }
    private final SparseArray<LineEntry> mTokenCache = new SparseArray<LineEntry>();
    private LanguageSpec mLangSpec = LanguageSpec.java();
    // -1=未覆盖, 否则为强制颜色。
    // -1 = not overridden, otherwise the forced color.
    private final int[] mTokenColorOverride = new int[8];
    private java.util.Map<Integer, java.util.List<SyntaxHighlightModel.Span>> mSyntaxByLine =
            java.util.Collections.emptyMap();
    private long mSyntaxEnvironment;
    // 同文本的旧语义样式可先绘制，完整结果到达后必须替换。
    // Old semantic styles for the same text may be painted first; the full result must replace them.
    private boolean mSyntaxProvisional;
    private final java.util.EnumMap<EditorSyntaxStyle.Kind, Integer> mSyntaxColors =
            new java.util.EnumMap<EditorSyntaxStyle.Kind, Integer>(EditorSyntaxStyle.Kind.class);
    private final java.util.EnumMap<EditorSyntaxStyle.Kind, Integer> mSyntaxFontMasks =
            new java.util.EnumMap<EditorSyntaxStyle.Kind, Integer>(EditorSyntaxStyle.Kind.class);
    private final java.util.EnumMap<EditorSyntaxStyle.Kind, Integer> mSyntaxFontValues =
            new java.util.EnumMap<EditorSyntaxStyle.Kind, Integer>(EditorSyntaxStyle.Kind.class);
    // 装饰层: 按行索引的诊断/区间装饰。
    // Decoration layer: diagnostics and ranges indexed per line.
    private final SparseArray<ArrayList<Decoration>> mDecoByLine =
            new SparseArray<ArrayList<Decoration>>();
    private Paint mDecoPaint;
    private Paint mDecoBgPaint;
    // 括号匹配: 光标附近括号与其配对位置(行,列), -1 表示无。
    // Bracket matching: bracket near the caret and its mate as (line, column); -1 means none.
    private int mBracketLine1 = -1, mBracketCol1 = -1;
    private int mBracketLine2 = -1, mBracketCol2 = -1;
    // 折叠图标的旋转动画: 折叠态箭头 ▸ 旋成展开态 ▾。
    // 只动画"刚被点的那一行", 用时间戳驱动(与光标闪烁同一套 postInvalidate 机制, 不额外起 Animator)。
    // Rotation animation of the fold icon: the collapsed arrow ▸ turns into the
    // expanded ▾. Only the row just tapped animates, driven by timestamps on
    // the same postInvalidate path as the caret blink, with no extra Animator.
    private static final long FOLD_ARROW_ANIM_MS = 150;
    // 正在动画的逻辑行(-1 = 没有)。
    // Logical row being animated; -1 = none.
    private int mFoldArrowAnimLine = -1;
    private long mFoldArrowAnimStart;
    private float mFoldArrowAnimFrom, mFoldArrowAnimTo;

    // 虚拟 } 高亮所在逻辑行(折叠占位符 {...})。
    // Logical row of the virtual } highlight, the folded placeholder {...}.
    private int mBracketVLine = -1;
    private int mBracketVVCol = -1;   // 虚拟 } 的视觉列(单元格)。 / Visual cell column of the virtual }.
    private Paint mBracketPaint;
    private boolean mBracketMatchEnabled = true;
    private float mDescentOffset;
    // 补全。
    // Completion.
    private boolean mCompletionEnabled = true;
    // ECJ 作用域/成员智能补全(仅 Java), 关闭回退词法。
    // ECJ scope and member completion for Java only; turning it off falls back to the lexical engine.
    private boolean mSmartCompletion = true;
    // 工程级类路径(jar/class 目录, 按顺序), 可空。
    // Project-level classpath of jars and class directories in order; may be null.
    private String[] mClasspathRoots = null;
    /**
     * 补全和参数提示的类路径，包含项目源码根。
     * Classpath for completion and parameter info, including the project source roots.
     */
    private String[] mCompletionRoots = null;
    private String mCompletionFilePath;
    private ProjectSourceModel mCompletionProject;
    private volatile long mCompletionEnvironment;
    // 补全异步代际(丢弃过期结果)。
    // Completion generation counter that drops stale results.
    private volatile long mCompletionAsyncGen = 0;
    // 前缀增长复用快照。
    // Reuse snapshot for a growing prefix.
    private volatile CompletionReuse.Snapshot mCompletionSnapshot = null;
    // 补全使用统计：完整符号及上下文 -> 采纳次数/最近顺序，持久化于 SharedPreferences。
    // Completion usage statistics: full symbol and context to
    // adoption count and recency, persisted in SharedPreferences.
    private final java.util.HashMap<String, Integer> mCompletionUsage =
            new java.util.HashMap<String, Integer>();
    private boolean mUsageLoaded = false;
    private int mUsageDirty = 0;
    private java.util.concurrent.ExecutorService mCompletionExecutor;
    private java.util.concurrent.Future<?> mCompletionTask;
    private java.util.concurrent.Future<?> mParamInfoTask;
    private volatile boolean mBackgroundDisposed;
    private boolean mOfficialJavaCompletion = true;
    private JdtEditorCompletion.Result mJdtCompletionResult;
    private ProjectSourceModel.Snapshot mJdtCompletionProject;
    private String mJdtCompletionClasspathKey;
    private long mJdtCompletionJdkRevision;
    private CodeCompleter mCompleter;
    private CompletionProvider mCompletionProvider;
    private final ArrayList<String> mCompletionItems = new ArrayList<String>();
    private int mCompletionIndex = 0;
    private CompletionPopupWindow mCompletionPopup;
    private java.util.List<CompletionPresentation.Row> mCompletionRows;
    private long mCompletionPopupRevision, mCompletionPopupGeneration;
    private final ArrayList<String> mCompletionDetails = new ArrayList<String>();
    private final ArrayList<String> mCompletionPresentationDetails = new ArrayList<String>();
    private final ArrayList<String> mCompletionPresentationParams = new ArrayList<String>();
    private final ArrayList<Integer> mCompletionKinds = new ArrayList<Integer>();
    // null=非方法。
    // null = not a method.
    private final ArrayList<String> mCompletionParams = new ArrayList<String>();
    private final ArrayList<String> mCompletionUsageKeys = new ArrayList<String>();
    /**
     * 补全弹窗宽度模式: false = 按内容(默认, 随字号), true = 固定铺满(留边距, 与字号无关)。
     * Completion popup width mode: false = wrap content (default, follows the text
     * size), true = fill the available width with margins regardless of text size.
     */
    private boolean mCompletionFixedWidth;
    private final ArrayList<String> mCompletionOwners = new ArrayList<String>();
    private final ArrayList<Boolean> mCompletionStaticMembers = new ArrayList<Boolean>();
    private final ArrayList<Boolean> mCompletionDirectMembers = new ArrayList<Boolean>();
    private final Paint mSignatureNamePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mSignatureParamPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private String mCompletionMatchMode = com.jide.app.lang.jdt.JdtCompletionSettings.PREFIX;
    private boolean mCompletionAutoImport = true;
    // 补全前缀匹配大小写(默认不敏感, 同 IDEA)。
    // Completion prefix case sensitivity; insensitive by default, as in IDEA.
    private boolean mCompletionCaseSensitive = false;
    private boolean mScrollBarDrag = false; // 右侧滚动条拖动中。 / The right scrollbar is being dragged.
    // 滚动停止后滑块继续显示到该时刻(淡出)。
    // Time until which the thumb stays visible after scrolling stops, while it fades out.
    private long mScrollBarShowUntil = 0;
    private float mLastScrollY = Integer.MIN_VALUE; // 滚动变化检测。 / Scroll-change detection.
    private String mCompletionPrefix = "";
    private int mCompletionLine = -1;
    private int mCompletionStartCol = 0;
    private boolean mCompletionOpen = false;
    private boolean mSkipAutoCompleteOnce = false;
    // 弹窗打开时回车是否确认补全。
    // Whether Enter confirms a completion while the popup is open.
    private boolean mCompletionEnterConfirms = true;
    // 诊断(异步防抖)。
    // Diagnostics (asynchronous, debounced).
    private DiagnosticsProvider mDiagnosticsProvider;
    /**
     * Java 样式独立于错误提示开关；二者共用一次后台解析。
     * Java styles are independent of the error setting; both share one background parse.
     */
    private DiagnosticsProvider mSyntaxProvider;
    private long mDiagnosticsGeneration = 0;
    /**
     * 一次防抖的环境重试; 外部失效会让代际前进, 越过这次重试。
     * One debounced environment retry; external invalidation advances past this generation.
     */
    private long mDiagnosticsEnvironmentRetryGeneration = -1;
    /**
     * 队列归工作线程所有; 过期的 UI 回调改不动更新的任务。
     * The worker owns its queue; stale UI callbacks cannot change newer work.
     */
    private LatestAnalysisWorker mDiagnosticsWorker;
    private boolean mAnalysisPaused;
    private boolean mAnalysisDetached;
    private boolean mAnalysisDirty = true;
    private StickyLinesModel mStickyModel = StickyLinesModel.empty();
    private LatestAnalysisWorker mStickyWorker;
    private long mStickyGeneration;
    private boolean mStickyDirty = true;
    private boolean mStickyTouch, mStickyTouchMoved;
    private int mStickyPressedLine = -1, mStickyTargetLine = -1;
    private float mStickyDownX, mStickyDownY;
    private final Paint mStickyPaint = new Paint();
    private final Paint mStickyDividerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mStickyShadowPaint = new Paint();
    private float mStickyShadowHeight;
    private int mStickyShadowColor;
    private final StickyLinesMotion mStickyMotion = new StickyLinesMotion();
    private boolean mStickyZoomUpdating;
    private boolean mStickyUserScroll;
    private final Runnable mStickyRunnable = new Runnable() {
        @Override public void run() { runStickyAnalysis(); }
    };
    private final StickyLinesGeometry.Rows mStickyRows = new StickyLinesGeometry.Rows() {
        @Override public int count() { return visibleCount(); }
        @Override public int rowOf(int line) { return mFolds.rowOf(line); }
        @Override public boolean folded(int line) { return isFolded(line); }
        @Override public int offsetAt(int row) {
            int line = mFolds.sourceLineNearRow(row);
            return mLineStart[line] + Math.max(0, lineLength(line) - 1);
        }
    };
    private DiagnosticsState mDiagnosticsState = DiagnosticsState.DISABLED;
    private String mDiagnosticsFailure;
    /**
     * 诊断防抖: 停手这么久才分析, 连打时不分析。带源码根时一次分析要解析工程里被引用到的类
     * (约 0.5s), 所以停顿阈值不能低于它。
     * Diagnostic debounce: analysis starts only after typing pauses this long, so
     * continuous typing skips it. With source roots one analysis resolves the classes the
     * project references (about 0.5s), so the pause threshold cannot drop below that.
     */
    private static final int DIAGNOSTICS_DELAY_MS = 350;
    private final Runnable mDiagnosticsRunnable = new Runnable() {
        @Override
        public void run() {
            runDiagnostics();
        }
    };
    private Paint mPopupBgPaint;
    // 参数提示(IDEA Parameter Info)。
    // Parameter info, as in IDEA's Parameter Info.
    private boolean mParamInfoEnabled = true;
    private boolean mParamInfoOpen;
    private final java.util.List<EcjCompletionCore.Entry> mParamInfoEntries =
            new java.util.ArrayList<EcjCompletionCore.Entry>();
    private final java.util.Map<EcjCompletionCore.Entry, CompletionPresentation.Row> mParamInfoPresentations =
            new java.util.IdentityHashMap<EcjCompletionCore.Entry, CompletionPresentation.Row>();
    private int mParamInfoIndex;
    private final ParameterInfo.Context mParamInfoCtxHolder[] = new ParameterInfo.Context[1];
    private float mParamInfoX, mParamInfoY, mParamInfoW, mParamInfoH;
    private float mParamInfoBaselineOffset;
    private final Paint.FontMetrics mParamInfoFontMetrics = new Paint.FontMetrics();
    private float mParamInfoContentW, mParamInfoViewportW;
    private float mParamInfoScrollPx, mParamInfoDownScrollPx;
    private volatile long mParamInfoGen;
    // 本次手势被提示框消费(不穿透到文本)。
    // This gesture is consumed by the popup and does not reach the text.
    private boolean mParamInfoTouch;
    /**
     * 行长度来源(给纯类 CaretStep 用; 单例避免每次按键分配)。
     * Line-length source for the pure CaretStep class;
     * a singleton avoids an allocation per keystroke.
     */
    private final CaretStep.Lines mCaretLines = new CaretStep.Lines() {
        @Override public int count() { return lineCount(); }
        @Override public int length(int line) { return lineLength(line); }
    };
    /**
     * 垂直移动的"目标列"(IDEA 的 goal column): 上下穿过短行时列不缩水; -1 = 未设定。
     * Goal column for vertical moves: crossing a short line keeps the column; -1 = unset.
     */
    private int mGoalCol = -1;
    /**
     * Shift 键是否处于按下状态(只发 SHIFT 键的输入法/键盘靠它判定扩选)。
     * Whether Shift is held; IMEs and keyboards that send
     * only the SHIFT key use it to detect extending.
     */
    private boolean mShiftHeld;

    /**
     * 是否允许斜向滚动(默认允许, 保持原有手感); 关闭后一次手势只作用于一个轴。
     * Whether diagonal scrolling is allowed (default), keeping the
     * existing feel; when off, one gesture drives a single axis.
     */
    private boolean mDiagonalScroll = true;
    /**
     * 本次手势的滚动方向锁定(ScrollAxisLock)。
     * Scroll axis lock (ScrollAxisLock) for this gesture.
     */
    private int mScrollLock = ScrollAxisLock.UNDECIDED;
    private Paint mParamInfoCurrentPaint;   // 当前实参: 加粗。 / The current argument is bold.
    private Paint mScrollBarPaint;
    private Paint mPopupBorderPaint;
    // 查找/替换。
    // Find and replace.
    private String mFindQuery = "";
    private boolean mFindCaseSensitive, mFindRegex, mFindWholeWord;
    private String mFindError = "";
    private SearchEngine.Result mFindResult;
    private final ArrayList<int[]> mFindMatches = new ArrayList<int[]>();
    private int mFindIndex = -1;
    private final SparseArray<ArrayList<int[]>> mFindDecoByLine =
            new SparseArray<ArrayList<int[]>>();
    private int mFindCurrentLine = -1, mFindCurrentCol = -1;
    // 折叠。
    // Folding.

    // 折叠区间 + 折叠状态 + 可见行映射。
    // Fold ranges, fold state and the visible-row mapping.
    private final FoldModel mFolds = new FoldModel();
    private boolean mFoldingEnabled = true;
    private boolean mBlockGuidesEnabled = true;
    private int mBlockGuideMinLines = 3;
    // 起始行、收尾行、起始行缩进(UTF-16)、收尾花括号列。
    // Header line, closing line, header indentation (UTF-16), closing brace column.
    private final ArrayList<int[]> mBlockGuideRanges = new ArrayList<int[]>();
    private EditorStructure.GuideIndex mBlockGuideIndex;
    private final Paint mBlockGuidePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path mBlockGuidePath = new Path();
    private final Paint mBlockGuideGlyphPaint = new Paint();
    private final Path mBlockGuideGlyphPath = new Path();
    private final RectF mBlockGuideGlyphBounds = new RectF();
    private LatestAnalysisWorker mStructureWorker;
    private final Runnable mFoldRunnable = new Runnable() {
        @Override
        public void run() {
            requestStructure();
        }
    };

    // 撤销 / 重做。
    // Undo and redo.
    private static final class Snapshot {
        final ArrayList<StringBuilder> lines;
        final int curLine, curCol, anchorLine, anchorCol;
        final int scrollX, scrollY;
        final long chars;
        final java.util.Map<Integer, java.util.List<SyntaxHighlightModel.Span>> syntax;
        final java.util.List<MethodUsage> methodUsages, unusedMembers;
        final long syntaxEnvironment;
        final StickyLinesModel sticky;
        final LanguageSpec stickyLanguage;
        Snapshot(ArrayList<StringBuilder> lines, int curLine, int curCol,
                int anchorLine, int anchorCol, int scrollX, int scrollY, long chars,
                java.util.Map<Integer, java.util.List<SyntaxHighlightModel.Span>> syntax,
                java.util.List<MethodUsage> methodUsages, java.util.List<MethodUsage> unusedMembers, long syntaxEnvironment,
                StickyLinesModel sticky, LanguageSpec stickyLanguage) {
            this.lines = lines;
            this.curLine = curLine;
            this.curCol = curCol;
            this.anchorLine = anchorLine;
            this.anchorCol = anchorCol;
            this.scrollX = scrollX;
            this.scrollY = scrollY;
            this.chars = chars;
            this.syntax = syntax;
            this.methodUsages = methodUsages;
            this.unusedMembers = unusedMembers;
            this.syntaxEnvironment = syntaxEnvironment;
            this.sticky = sticky;
            this.stickyLanguage = stickyLanguage;
        }
    }
    private final ArrayDeque<Snapshot> mUndoStack = new ArrayDeque<Snapshot>();
    private final ArrayDeque<Snapshot> mRedoStack = new ArrayDeque<Snapshot>();
    private long mUndoChars = 0;
    private long mLastEditTime = 0;
    // 上一次编辑的命令类型(撤销合并依据)。
    // Command kind of the previous edit, the basis for undo merging.
    private int mLastUndoKind = UndoGroup.NONE;
    private boolean mSuppressUndo = false;
    // 多阶段编辑期间抑制中间光标滚动(格式化 / 纠错)。
    // Suppress intermediate caret scrolling during multi-step edits (formatting, fixes).
    private boolean mSuppressScrollSync = false;

    // 其他状态。
    // Other state.
    private boolean mReadOnly = false;
    private boolean mCaretOn = true;
    private long mLastBlink = 0;
    private String[] mNumberCache = new String[0];
    private EditorInputConnection mInputConnection;

    /**
     * 波浪线/下划线相对字形下缘(descent)再往下多少 dp。
     * Distance in dp below the glyph descent for underlines and squiggles.
     */
    private static final float SQUIGGLE_GAP_DP = 0.5f;

    public static final int DECO_SQUIGGLE = 0;
    public static final int DECO_UNDERLINE = 1;
    public static final int DECO_BG = 2;

    public static final class Decoration {
        public static final int SEVERITY_ERROR = 0;
        public static final int SEVERITY_WARNING = 1;
        public final int line;
        public final int startCol;
        public final int endCol;
        public final int type;
        public final int color;
        public final String message;
        public final int severity;
        public Decoration(int line, int startCol, int endCol, int type, int color) {
            this(line, startCol, endCol, type, color, null);
        }
        public Decoration(int line, int startCol, int endCol, int type, int color, String message) {
            this(line, startCol, endCol, type, color, message, SEVERITY_ERROR);
        }
        public Decoration(int line, int startCol, int endCol, int type, int color,
                String message, int severity) {
            this.line = line;
            this.startCol = startCol;
            this.endCol = endCol;
            this.type = type;
            this.color = color;
            this.message = message;
            this.severity = severity;
        }
        public boolean isError() { return severity == SEVERITY_ERROR; }
        public boolean isWarning() { return severity == SEVERITY_WARNING; }
    }

    public interface CompletionProvider {
        java.util.List<String> complete(String prefix, int line, int col);
    }

    public interface DiagnosticsProvider {
        void analyze(String text, java.util.List<Decoration> sink);
        default void analyzeCancelable(String text, java.util.List<Decoration> sink,
                LatestAnalysisWorker.Cancel cancelled) {
            checkAnalysisCancellation(cancelled);
            analyze(text, sink);
            checkAnalysisCancellation(cancelled);
        }
        /**
         * 不加载解析器和类路径: 只取字面量与可调用拼写, 供首帧绘制。
         * No parser or classpath loading: literals and callable spellings for the first paint.
         */
        default void analyzeLexicalSyntax(String text, java.util.List<SyntaxHighlightModel.Span> sink) { }
        /**
         * 轻量语法扫描, 在同一个后台工作线程上先于类型绑定执行。
         * Lightweight syntax pass on the same background worker, before type binding.
         */
        default void analyzeInitialSyntax(String text, java.util.List<SyntaxHighlightModel.Span> sink) { }
        default void analyzeWithSyntax(String text, java.util.List<Decoration> sink,
                java.util.List<SyntaxHighlightModel.Span> syntaxSink) {
            analyze(text, sink);
        }
        default void analyzeWithSyntaxCancelable(String text, java.util.List<Decoration> sink,
                java.util.List<SyntaxHighlightModel.Span> syntaxSink,
                LatestAnalysisWorker.Cancel cancelled) {
            checkAnalysisCancellation(cancelled);
            analyzeWithSyntax(text, sink, syntaxSink);
            checkAnalysisCancellation(cancelled);
        }
        /**
         * 可选的工程引用扫描, 在诊断已经到达 UI 之后进行。
         * Optional project reference pass, after diagnostics have already reached the UI.
         */
        default java.util.List<MethodUsage> analyzeMethodUsagesCancelable(String text,
                LatestAnalysisWorker.Cancel cancelled) {
            return java.util.Collections.emptyList();
        }
        /**
         * 不可变的下界快照可能先于同一请求的最终结果到达。
         * Immutable lower-bound snapshots may arrive before the final result of the same request.
         */
        default java.util.List<MethodUsage> analyzeMethodUsagesCancelable(String text,
                LatestAnalysisWorker.Cancel cancelled,
                java.util.function.Consumer<java.util.List<MethodUsage>> progress) {
            return analyzeMethodUsagesCancelable(text, cancelled);
        }
        /**
         * 独立的未使用成员检查; 永远不要求精确的引用计数。
         * Independent unused-member inspection; never requires an exact reference count.
         */
        default java.util.List<MethodUsage> analyzeUnusedMembersCancelable(String text,
                LatestAnalysisWorker.Cancel cancelled) {
            return java.util.Collections.emptyList();
        }
        static void checkAnalysisCancellation(LatestAnalysisWorker.Cancel cancelled) {
            if (Thread.currentThread().isInterrupted()
                    || (cancelled != null && cancelled.isCancelled())) {
                throw new java.util.concurrent.CancellationException("Analysis cancelled");
            }
        }
    }

    public enum DiagnosticsState { DISABLED, PENDING, RUNNING, COMPLETE, FAILED, PAUSED }

    public interface OnDiagnosticsStateChangedListener {
        void onDiagnosticsStateChanged(DiagnosticsState state, String failure);
    }

    private OnDiagnosticsStateChangedListener mDiagnosticsStateChangedListener;

    public void setOnDiagnosticsStateChangedListener(OnDiagnosticsStateChangedListener listener) {
        mDiagnosticsStateChangedListener = listener;
    }

    public DiagnosticsState getDiagnosticsState() { return mDiagnosticsState; }
    public String getDiagnosticsFailure() { return mDiagnosticsFailure; }

    private void setDiagnosticsState(DiagnosticsState state, String failure) {
        boolean changed = mDiagnosticsState != state
                || !java.util.Objects.equals(mDiagnosticsFailure, failure);
        mDiagnosticsState = state;
        mDiagnosticsFailure = failure;
        if (changed && mDiagnosticsStateChangedListener != null) {
            mDiagnosticsStateChangedListener.onDiagnosticsStateChanged(state, failure);
        }
    }

    public interface OnDiagnosticsChangedListener {
        void onDiagnosticsChanged();
    }

    private OnDiagnosticsChangedListener mDiagnosticsChangedListener;

    public void setOnDiagnosticsChangedListener(OnDiagnosticsChangedListener listener) {
        mDiagnosticsChangedListener = listener;
    }

    public interface OnCursorChangeListener {
        void onCursorChanged(int line, int column);
    }

    public interface OnTextChangedListener {
        void onTextChanged();
    }

    public interface OnSymbolNavigationListener {
        void onGoToDefinition(CodeEditorView editor, int start, int end);
        void onFindUsages(CodeEditorView editor, int start, int end);
    }
    private OnSymbolNavigationListener mSymbolNavigationListener;
    public void setOnSymbolNavigationListener(OnSymbolNavigationListener listener) {
        mSymbolNavigationListener = listener; scheduleSelectionActionsUpdate();
    }

    public interface OnSmartFixListener {
        void onSmartFixRequested(CodeEditorView editor, int startOffset, int endOffset);
    }
    private OnSmartFixListener mSmartFixListener;

    public void setOnSmartFixListener(OnSmartFixListener listener) {
        mSmartFixListener = listener;
        scheduleSelectionActionsUpdate();
    }

    public interface OnFoldChangedListener {
        void onFoldChanged();
    }
    private OnFoldChangedListener mFoldChangedListener;
    private OnCursorChangeListener mCursorListener;
    private OnTextChangedListener mTextChangeListener;

    private boolean mAutoShowKeyboard = true;

    // 键盘遮挡补偿(pan/悬浮键盘兜底): 键盘把窗口顶起的高度。
    // Keyboard occlusion compensation, a fallback for pan and floating
    // keyboards: the height by which the keyboard lifts the window.
    private int mKeyboardInset = 0;
    private int mBaseVisibleTop = -1;
    private int mBaseBottomInset = -1;
    private int mScreenH = 0;
    // 键盘可见性跟踪(布局监听维护)。
    // Keyboard visibility tracking, maintained by layout listeners.
    private boolean mKeyboardVisible = false;
    private final ViewTreeObserver.OnGlobalLayoutListener mLayoutListener =
            new ViewTreeObserver.OnGlobalLayoutListener() {
                @Override
                public void onGlobalLayout() {
                    updateKeyboardInset();
                    scheduleSelectionActionsUpdate();
                }
            };

    /**
     * 延迟弹键盘的调度器：等待窗口焦点+视图焦点双就绪再触发。
     * Scheduler for the deferred keyboard request; it fires
     * once both the window focus and the view focus are ready.
     */
    private final Runnable mShowKeyboardRunnable = new Runnable() {
        @Override
        public void run() {
            traceDiag("showKbReq auto=" + mAutoShowKeyboard + " focus=" + isFocused()
                    + " win=" + hasWindowFocus());
            if (mAutoShowKeyboard && isFocused() && hasWindowFocus()) showKeyboard();
        }
    };

    /**
     * 轻点已有选区是明确的唤起请求，不受普通点击的自动弹键盘开关影响。
     * A tap on an existing selection is an explicit request to raise the
     * keyboard and ignores the automatic keyboard setting for ordinary taps.
     */
    private final Runnable mShowSelectionKeyboardRunnable = new Runnable() {
        @Override public void run() {
            if (!isFocused() || !hasWindowFocus()) return;
            showKeyboard();
            notifyIME();
        }
    };

    // 构造。
    // Construction.
    public CodeEditorView(Context context) {
        this(context, null);
    }

    public CodeEditorView(Context context, AttributeSet attrs) {
        super(context, attrs);
        float density = getResources().getDisplayMetrics().density;
        float scaled = getResources().getDisplayMetrics().scaledDensity;
        mTextSize = 14f * scaled;
        mMinTextSize = 6f * scaled;
        mMaxTextSize = 48f * scaled;
        mPaddingLeft = (int) (6 * density);
        mPaddingTop = (int) (4 * density);
        mPaddingRight = (int) (16 * density);
        mPaddingBottom = (int) (8 * density);
        mTextLeftGap = (int) (3 * density);
        mBlockGuidePaint.setStyle(Paint.Style.STROKE);

        mTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        EditorFont.applyScalable(mTextPaint, context);
        mTextPaint.setTextAlign(Paint.Align.LEFT);
        mGutterPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        EditorFont.applyScalable(mGutterPaint, context);
        mGutterPaint.setTextAlign(Paint.Align.LEFT);
        mFoldIndicatorPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        mFoldIndicatorPaint.setStyle(Paint.Style.FILL_AND_STROKE);
        mFoldIndicatorPaint.setStrokeJoin(Paint.Join.ROUND);
        mSelectionPaint = new Paint();
        mCurrentLinePaint = new Paint();
        mComposePaint = new Paint();
        mSelectionHandleRenderer = new SelectionHandleRenderer(context);
        mHandleRadius = 8 * density;
        mDecoPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        mDecoPaint.setStyle(Paint.Style.STROKE);
        mDecoPaint.setStrokeWidth(1.2f * density);
        mDecoBgPaint = new Paint();
        mBracketPaint = new Paint();
        mBracketPaint.setColor(0x402675BF);
        mPopupBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        EditorFont.apply(mSignatureNamePaint, context);
        EditorFont.apply(mSignatureParamPaint, context);
        mParamInfoCurrentPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        EditorFont.apply(mParamInfoCurrentPaint, context);
        // 当前实参加粗(对齐 IDEA 的写法)。
        // The current argument is bold, matching IDEA.
        mParamInfoCurrentPaint.setFakeBoldText(true);
        mScrollBarPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        mPopupBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        mPopupBorderPaint.setStyle(Paint.Style.STROKE);
        mPopupBorderPaint.setStrokeWidth(density);
        for (int i = 0; i < mTokenColorOverride.length; i++) mTokenColorOverride[i] = -1;

        mScroller = new EditorScroller(context);
        ViewConfiguration vc = ViewConfiguration.get(context);
        mTouchSlopSq = vc.getScaledTouchSlop() * vc.getScaledTouchSlop();
        mScrollTouchSlop = Math.min(vc.getScaledTouchSlop(), 2f * density);
        mDoubleTapSlop = vc.getScaledDoubleTapSlop();
        mGestureDetector = new GestureDetector(context, new EditorGestureListener());
        mScaleDetector = new EditorPinchGesture(new EditorScaleListener());

        setFocusable(true);
        setFocusableInTouchMode(true);
        setLongClickable(true);

        updateMetrics();
        mLines.add(new StringBuilder());
        rebuildLineStarts();
        mBlockState = new byte[1];
        mTokenCache.clear();
        rescanMax();
        updateGutter();
    }

    // 公开 API。
    // Public API.
    public void setText(CharSequence text) {
        mInlineComposingRevision = -1;
        pauseInlineCompletion();
        dismissCaretMagnifier(true);
        cancelPendingCaretCenter();
        mSuppressUndo = true;
        mCompStart = mCompEnd = -1;
        invalidateCompletionForTextChange();
        closeCompletion();
        invalidateDiagnosticsForTextChange();
        clearSyntaxHighlights();
        setMethodUsages(java.util.Collections.<MethodUsage>emptyList());
        setUnusedMembers(java.util.Collections.<MethodUsage>emptyList());
        if (analysisProvider() != null) scheduleDiagnostics();
        String s = text == null ? "" : text.toString();
        invalidateStickySource();
        String[] parts = s.split("\\r?\\n", -1);
        ArrayList<StringBuilder> nl = new ArrayList<StringBuilder>(Math.max(1, parts.length));
        for (String p : parts) nl.add(new StringBuilder(p));
        if (nl.isEmpty()) nl.add(new StringBuilder());
        mLines = nl;
        resetSearchMatches();
        mCurLine = mCurCol = mAnchorLine = mAnchorCol = 0;
        mUndoStack.clear();
        mRedoStack.clear();
        mUndoChars = 0;
        mLastUndoKind = UndoGroup.NONE;
        rebuildAll();
        scrollTo(0, 0);
        mSuppressUndo = false;
        mLastEditTime = SystemClock.uptimeMillis();
        if (!mFindQuery.isEmpty()) refreshSearch(mFindQuery, mFindCaseSensitive, mFindRegex, mFindWholeWord);
    }

    public String getText() {
        if (mTextSnapshot == null) mTextSnapshot = getTextRange(0, mTotalLength);
        return mTextSnapshot;
    }

    public void setInlineCompletionConfig(InlineCompletionConfig config) {
        if (config == null) config = InlineCompletionConfig.defaults();
        if (config.equals(mInlineConfig)) return;
        pauseInlineCompletion();
        mInlineConfig = config;
        if (mInlineCompletion != null) mInlineCompletion.configure(config);
    }

    public InlineCompletionConfig getInlineCompletionConfig() { return mInlineConfig; }

    /**
     * 手势、生命周期变化以及每次真实编辑之前都会调用。
     * Called on gestures and lifecycle changes as well as before each real edit.
     */
    public void pauseInlineCompletion() {
        removeCallbacks(mInlineRefresh);
        if (mInlineCompletion != null && !mInlineCompletion.inputInProgress()) mInlineCompletion.cancel();
    }

    private boolean inlineCompletionAvailable() {
        return mInlineConfig.canRequest()
                && !mReadOnly && !mBackgroundDisposed && !mRestoringHistory
                && isAttachedToWindow() && isShown() && isFocused() && hasWindowFocus()
                && !hasSelection() && !hasComposingText();
    }

    private boolean inlineCompletionEligible() {
        if (mCurLine < 0 || mCurLine >= mLines.size() || lineLength(mCurLine) > 16384) return false;
        // 完整词法器能识别有界上下文窗口之外的字面字符。
        // 注释、文档、字符串和文本块都有可用的 FIM 插入位置。
        // The full lexer identifies character literals even outside the bounded context window.
        // Comments, documentation, strings and text blocks all have useful FIM insertion positions.
        int type = cursorTokenType();
        if (type == JavaHighlighter.T_CHAR) return false;
        if (type == JavaHighlighter.T_COMMENT || type == JavaHighlighter.T_JAVADOC
                || type == JavaHighlighter.T_STRING
                || mCurLine < mBlockState.length && mBlockState[mCurLine] != RuleHighlighter.STATE_NORMAL) return true;
        // 正在输入的标识符可能带有语义错误。
        // 只拒绝明显的局部语法/词法问题, 而不是所有诊断。
        // An unfinished identifier may carry a semantic error while it is being typed. Only
        // obvious local syntax and lexical problems are rejected, not every diagnostic.
        return InlineCompletionContext.eligible(mInlineDocument, cursorAbs());
    }

    private InlineCompletionSupport inlineCompletion() {
        if (mInlineCompletion == null) {
            mInlineCompletion = new InlineCompletionSupport(new InlineCompletionSupport.Host() {
                public View view() { return CodeEditorView.this; }
                public boolean available() { return inlineCompletionAvailable(); }
                public boolean eligible() { return inlineCompletionEligible(); }
                public long revision() { return mTextRevision; }
                public int caret() { return cursorAbs(); }
                public int cellColumns(char current, char next) { return charVisualWidth(current, next); }
                public void previewChanged() { updateInlinePreviewLayout(); }
                public InlineCompletionContext context() {
                    return InlineCompletionContext.extract(mInlineDocument, cursorAbs(),
                            mInlineConfig.maxInputTokens, mInlineConfig.maxInputTokens);
                }
                public InlineCompletionAnalysis.Snapshot snapshot() {
                    return new InlineCompletionAnalysis.Snapshot(getText(), cursorAbs(), mTextRevision,
                            mCompletionEnvironment, mCompletionRoots, mCompletionFilePath,
                            completionProjectSnapshot());
                }
                public boolean matchesSnapshot(InlineCompletionAnalysis.Snapshot snapshot) {
                    ProjectSourceModel.Snapshot project = completionProjectSnapshot();
                    return snapshot.revision == mTextRevision && snapshot.caret == cursorAbs()
                            && snapshot.environment == mCompletionEnvironment
                            && snapshot.optionsCurrent()
                            && java.util.Objects.equals(snapshot.filePath, mCompletionFilePath)
                            && snapshot.projectKey.equals(project == null ? "" : project.environmentKey())
                            && snapshot.classpathKey.equals(ProjectClasspath.keyOf(mCompletionRoots));
                }
                public void insert(String text) {
                    closeCompletion();
                    replaceRangeAbs(cursorAbs(), cursorAbs(), text, UndoGroup.OTHER);
                }
                public void reject() {
                    AppToast.show(getContext(), R.string.inline_editor_unresolved, AppToast.LENGTH_SHORT);
                }
                public void diagnostic(String reason) {
                    // 只记录原因和计数: 绝不记录源码、生成的文本、提示词或凭据。
                    // Reasons and counts only: source, generated
                    // text, prompts and credentials are never logged.
                    android.util.Log.d("JIDE-Inline", reason);
                }
            });
            mInlineCompletion.configure(mInlineConfig);
        }
        return mInlineCompletion;
    }

    /**
     * 仅视觉插入: 源码文本、token、折叠与撤销都不变。
     * A visual insertion only: source text, tokens, folding and undo remain unchanged.
     */
    private void updateInlinePreviewLayout() {
        mInlinePreviewLayout = null;
        if (mInlineCompletion != null
                && (mInlineCompletion.hasSuggestion() || mInlineCompletion.hasProgress())) {
            int[] anchor = displayPosOf(mCurLine, mCurCol);
            if (anchor != null) mInlinePreviewLayout = mInlineCompletion.layout(anchor[0], anchor[1],
                    mTextPaint, mTabSize, mCharWidth, inlineSourceEndColumn(anchor[0]) > anchor[1],
                    mInlineCompletion.hasProgress() ? inlineProgressColumns() : 0);
        }
        updateScrollRange();
        invalidate();
    }

    private int inlineProgressColumns() {
        if (mCharWidth <= 0 || mLineHeight <= 0) return 0;
        float density = getResources().getDisplayMetrics().density;
        return Math.max(1, (int) Math.ceil((Math.min(12 * density, mLineHeight * .55f)
                + 2 * density) / mCharWidth));
    }

    /**
     * 圆环占用临时的显示单元格; 它的帧循环在视口之外结束。
     * The ring occupies temporary display cells; its frame loop ends outside the viewport.
     */
    private void drawInlineProgress(Canvas canvas, InlinePreviewLayout layout, float contentLeft) {
        if (layout == null || layout.leadingColumns <= 0 || mInlineCompletion == null
                || !mInlineCompletion.hasProgress() || !isShown() || getWindowVisibility() != VISIBLE) return;
        float density = getResources().getDisplayMetrics().density;
        float slotWidth = layout.leadingColumns * mCharWidth;
        float diameter = Math.min(Math.min(12 * density, mLineHeight * .55f), slotWidth - 2 * density);
        if (diameter <= 0) return;
        float centerX = contentLeft + layout.anchorColumn * mCharWidth + slotWidth * .5f;
        float centerY = mPaddingTop + (layout.anchorRow + .5f) * mLineHeight;
        float radius = diameter * .5f;
        float left = Math.max(contentLeft, scrollXPosition()
                + (mGutterPinned ? contentLeft : 0));
        float top = scrollYPosition() + stickyContentTop();
        float right = scrollXPosition() + getWidth();
        float bottom = scrollYPosition() + getHeight();
        if (centerX + radius <= left || centerX - radius >= right
                || centerY + radius <= top || centerY - radius >= bottom) return;
        int saved = canvas.save();
        try {
            canvas.clipRect(left, top, right, bottom);
            mInlineProgressPaint.setStyle(Paint.Style.STROKE);
            mInlineProgressPaint.setStrokeWidth(Math.max(1, 1.25f * density));
            mInlineProgressPaint.setStrokeCap(Paint.Cap.ROUND);
            mInlineProgressPaint.setColor(mTheme.selectionHandle);
            mInlineProgressPaint.setAlpha(55);
            canvas.drawCircle(centerX, centerY, radius, mInlineProgressPaint);
            mInlineProgressPaint.setAlpha(230);
            mInlineProgressBounds.set(centerX - radius, centerY - radius,
                    centerX + radius, centerY + radius);
            float angle = (SystemClock.uptimeMillis() % 900L) * .4f;
            canvas.drawArc(mInlineProgressBounds, angle - 90, 250, false, mInlineProgressPaint);
        } finally { canvas.restoreToCount(saved); }
        postInvalidateOnAnimation();
    }

    /**
     * 包含折叠占位符之后显示的收尾行尾段。
     * Includes the real closing-line tail displayed after a folded placeholder.
     */
    private int inlineSourceEndColumn(int row) {
        int line = mFolds.lineOfRow(row), end = lineVisualWidth(line);
        if (!isFolded(line)) return end;
        int[] range = mFolds.rangeAt(line);
        end += 4;
        if (range != null && range[1] != line) {
            int close = FoldTail.closeBraceCol(mLines.get(range[1]), skipOf(range[1]));
            if (close >= 0) end += lineVisualWidth(range[1])
                    - textColToVisualCol(range[1], close + 1);
        }
        return end;
    }

    /**
     * Activity 把外部点击路由到这里; 正文手势要等点击确认之后才处理。
     * The Activity routes outside taps here; body gestures wait until a tap is confirmed.
     */
    public void prepareInlineCompletionTouch(float rawX, float rawY) {
        mInlineTouchPrepared = true;
        mInlineTouchOffsetX = mInlineTouchOffsetY = 0;
        mInlineTouchNoFold = false;
        mInlineSourceTouch = false;
        mInlineTouchTracking = mInlineTouchScrolled = false;
        InlinePreviewLayout layout = mInlinePreviewLayout;
        if (layout == null) { pauseInlineCompletion(); return; }
        int[] location = new int[2];
        getLocationOnScreen(location);
        float x = rawX - location[0], y = rawY - location[1];
        if (!isShown() || x < 0 || x >= getWidth() || y < stickyContentTop() || y >= getHeight()
                || paramInfoHitTest(x, y)) {
            pauseInlineCompletion();
            return;
        }
        if (caretHandleHitTest(x, y)) {
            float oldScrollX = scrollXPosition(), oldScrollY = scrollYPosition();
            pauseInlineCompletion();
            // 移除较长的预览行可能在原生把手的 DOWN 事件之前钳制视口。
            // Removing long preview rows may clamp the viewport before native handle DOWN.
            mInlineTouchOffsetX = oldScrollX - scrollXPosition();
            mInlineTouchOffsetY = oldScrollY - scrollYPosition();
            return;
        }
        mInlineTouchTracking = true;
        mInlineTouchDownX = x; mInlineTouchDownY = y;
        mInlineSourceTouch = !scrollBarHitTest(x);
        mInlineTouchNoFold = mInlineSourceTouch;
    }

    /**
     * 只为已确认的点击/长按恢复源码坐标, 且在移除多余行之前。
     * Restore source coordinates only for a confirmed
     * tap or long press, before removing extra rows.
     */
    private void completeInlineCompletionTouch(float x, float y) {
        mInlineTouchTracking = false;
        InlinePreviewLayout layout = mInlinePreviewLayout;
        if (layout == null) { pauseInlineCompletion(); return; }
        float contentX = x + scrollXPosition(), contentY = y + scrollYPosition();
        mInlineSourceTouch = true;
        int row = Math.max(0, (int) Math.floor((contentY - mPaddingTop) / mLineHeight));
        int column = Math.max(0, (int) Math.floor((contentX - contentLeftPx()) / mCharWidth));
        InlinePreviewLayout.Position source = layout.visualToSource(row, column);
        boolean gutter = x < (mGutterPinned ? mPaddingLeft + mGutterWidth
                : mPaddingLeft + mGutterWidth - scrollXPosition());
        boolean ghost = !gutter && row >= layout.anchorRow && row <= layout.suffixRow
                && !(row == layout.anchorRow && column < layout.anchorColumn)
                && !(layout.hasSuffix && row == layout.suffixRow && column >= layout.suffixColumn);
        mInlineTouchNoFold = ghost || (gutter && row > layout.anchorRow && row <= layout.suffixRow);
        contentY += (source.row - row) * mLineHeight;
        if (!gutter) contentX = ghost ? contentLeftPx() + layout.anchorColumn * mCharWidth
                : contentX + (source.column - column) * mCharWidth;
        // 移除多余行会钳制滚动位置, 偏移量按结果视口重新推导。
        // Removing extra rows can clamp scrolling; offsets are derived from the resulting viewport.
        pauseInlineCompletion();
        mInlineTouchOffsetX = gutter ? 0 : contentX - scrollXPosition() - x;
        mInlineTouchOffsetY = contentY - scrollYPosition() - y;
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            if (!mInlineTouchPrepared) prepareInlineCompletionTouch(event.getRawX(), event.getRawY());
            mInlineTouchPrepared = false;
        }
        if (mInlineTouchTracking && (action == MotionEvent.ACTION_MOVE || event.getPointerCount() > 1)) {
            float dx = event.getX() - mInlineTouchDownX, dy = event.getY() - mInlineTouchDownY;
            if (event.getPointerCount() > 1 || dx * dx + dy * dy > mTouchSlopSq) mInlineTouchScrolled = true;
        }
        if (action == MotionEvent.ACTION_UP && mInlineTouchTracking && !mInlineTouchScrolled && mInlineSourceTouch)
            completeInlineCompletionTouch(event.getX(), event.getY());
        // 新的捏合手势使用当前预览视口和真实的指针焦点。
        // A new pinch uses the current preview viewport and real pointer focus.
        if (event.getPointerCount() > 1) {
            mInlineTouchOffsetX = mInlineTouchOffsetY = 0;
            mInlineSourceTouch = false;
        }
        MotionEvent mapped = null;
        try {
            if (mInlineTouchOffsetX != 0 || mInlineTouchOffsetY != 0) {
                mapped = MotionEvent.obtain(event);
                mapped.offsetLocation(mInlineTouchOffsetX, mInlineTouchOffsetY);
            }
            return super.dispatchTouchEvent(mapped == null ? event : mapped);
        } finally {
            if (mapped != null) mapped.recycle();
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                mInlineTouchOffsetX = mInlineTouchOffsetY = 0;
                mInlineTouchNoFold = false;
                mInlineSourceTouch = false;
                mInlineTouchTracking = mInlineTouchScrolled = false;
            }
        }
    }

    private void scheduleInlineCompletion() {
        removeCallbacks(mInlineRefresh);
        if (mInlineConfig.canRequest()) post(mInlineRefresh);
    }

    /**
     * 真实输入(包括新增一个逻辑行)会派发请求; 单独的 Tab 不会。
     * Actual input, including a new logical line, may enqueue a request; a bare Tab does not.
     */
    private void scheduleInlineCompletionAfterInput(long revisionBefore, String inserted) {
        if (mTextRevision != revisionBefore && hasInlineInput(inserted)) scheduleInlineCompletion();
    }

    private static boolean hasInlineInput(String text) {
        if (text == null) return false;
        for (int i = 0; i < text.length();) {
            int point = text.codePointAt(i);
            if (point == '\n' || point == '\r' || Character.getType(point) == Character.SPACE_SEPARATOR
                    || (!Character.isWhitespace(point) && !Character.isSpaceChar(point))) return true;
            i += Character.charCount(point);
        }
        return false;
    }

    /**
     * 输入法更新可能重复带上旧词; 只统计其中新插入的部分。
     * IME updates may carry an old word again; only their newly inserted portion counts.
     */
    private static boolean hasNewInlineInput(String before, String after) {
        int start = 0, oldEnd = before.length(), newEnd = after.length();
        while (start < oldEnd && start < newEnd && before.charAt(start) == after.charAt(start)) start++;
        while (oldEnd > start && newEnd > start && before.charAt(oldEnd - 1) == after.charAt(newEnd - 1)) {
            oldEnd--; newEnd--;
        }
        return hasInlineInput(after.substring(start, newEnd));
    }

    public int getLineCount() { return mLines.size(); }

    /**
     * 外部自动编辑必须等输入法的组合区结束。
     * External automatic edits must wait until an IME composition has finished.
     */
    public boolean hasComposingText() { return mCompStart >= 0 && mCompEnd > mCompStart; }
    public boolean isRestoringHistory() { return mRestoringHistory; }

    public String getLineText(int line) {
        if (line < 0 || line >= mLines.size()) return "";
        return mLines.get(line).toString();
    }

    public void setThemeKind(int kind) {
        if (kind == mThemeKind) return;
        mThemeKind = kind;
        mTheme = EditorTheme.of(kind);
        if (mCompletionOpen) layoutCompletionPopup();
        invalidate();
    }

    public int getThemeKind() { return mThemeKind; }

    public void toggleTheme() {
        setThemeKind(mThemeKind == EditorTheme.THEME_DARK
                ? EditorTheme.THEME_LIGHT : EditorTheme.THEME_DARK);
    }

    public void setTheme(EditorTheme theme) {
        if (theme == null) return;
        mTheme = theme;
        if (mCompletionOpen) layoutCompletionPopup();
        invalidate();
    }

    public void setTextSizePx(float sizePx) {
        cancelPendingCaretCenter();
        float ns = ZoomAnchor.quantize(Math.max(mMinTextSize, Math.min(mMaxTextSize, sizePx)));
        if (Math.abs(ns - mTextSize) < 0.01f) return;
        pauseInlineCompletion();
        beginStickyZoom();
        try {
            mTextSize = ns;
            updateMetrics();
            updateGutter();
            updateScrollRange();
            ensureCursorVisible();
        } finally {
            finishStickyZoom();
        }
        if (mParamInfoOpen) layoutParameterInfo();
        traceZoom("btn");
        invalidate();
    }

    /**
     * 缩放诊断: 记录尺寸/行高/可见行与滚动, 用于判定"空帧/抖动"。
     * Zoom diagnostics: log size, row height, visible rows
     * and scrolling to detect empty frames and jitter.
     */
    /**
     * 文本内容左边界(含 gutter): 锚定与绘制必须共用同一来源。
     * Left edge of the text content including the gutter;
     * anchoring and drawing must share one source.
     */
    private float contentLeftPx() {
        return mPaddingLeft + mGutterWidth + mTextLeftGap;
    }

    /**
     * 光标水平可见性的左界(屏幕 x, 未滚动时): 光标左缘不得比它更靠左。
     * Left limit for horizontal caret visibility (screen x,
     * unscrolled): the caret's left edge may not sit further left.
     *
     * 行号固定时行号栏背景不透明地盖住屏幕 `[0, mPaddingLeft + mGutterWidth]`(画在文本之后),
     * 文本自然左缘 `contentLeftPx()` 在其右侧 —— 左界取文本自然左缘, 于是"光标移到行首"
     * 时水平滚动正好收到 0(与从未滚动过一致, 行的开头整段露出)。
     * 行号随内容滚动时行号栏跟着内容走、永远盖不住光标, 左界保持视图 padding(既有口径, 不动)。
     * While the gutter is pinned its background opaquely covers screen `[0, mPaddingLeft +
     * mGutterWidth]` and is drawn after the text, so the natural text left edge `contentLeftPx()`
     * lies to its right. Taking that natural edge as the limit makes horizontal scrolling reach
     * exactly 0 when the caret moves to the line start, as if the view had never scrolled and the
     * whole line start stays visible. While the gutter scrolls with the content it follows the
     * text and can never cover the caret, so the limit stays at the view padding.
     */
    private int caretLeftLimitPx() {
        return mGutterPinned ? (int) contentLeftPx() : mPaddingLeft;
    }

    private void traceZoom(String how) {
        traceDiag("zoom " + how + " size=" + mTextSize + " lineH=" + mLineHeight
                + " charW=" + mCharWidth + " left=" + contentLeftPx()
                + " vn=" + visibleCount() + " scrollY=" + getScrollY() + " maxY=" + mMaxScrollY
                + " first=" + (getScrollY() / Math.max(1, mLineHeight)));
    }

    public float getTextSizePx() { return mTextSize; }

    public void zoomIn() { setTextSizePx(mTextSize * 1.25f); }

    public void zoomOut() { setTextSizePx(mTextSize / 1.25f); }

    public void setTabSize(int tabSize) {
        if (tabSize < 1 || tabSize > 16 || tabSize == mTabSize) return;
        pauseInlineCompletion();
        mTabSize = tabSize;
        mCodeStyle.setTabSize(tabSize);
        rescanMax();
        updateScrollRange();
        invalidate();
    }

    public void setReadOnly(boolean readOnly) {
        if (readOnly) pauseInlineCompletion();
        mReadOnly = readOnly;
        if (readOnly) {
            closeCompletion();
            closeParameterInfo();
        }
        scheduleSelectionActionsUpdate();
    }

    public boolean isReadOnly() { return mReadOnly; }

    public int getCursorLine() { return mCurLine; }

    public int getCursorColumn() { return mCurCol; }

    public void setCursorPosition(int line, int col) {
        dismissCaretMagnifier(true);
        setCursor(line, col, true);
    }

    /**
     * 跳转到源码位置时展开遮挡目标的折叠块，使精确列和光标都可见。
     * A jump to a source position expands the folds hiding the
     * target so the exact column and the caret stay visible.
     */
    public void revealSourcePosition(int line, int col) {
        dismissCaretMagnifier(true);
        cancelPendingCaretCenter();
        if (lineCount() == 0) return;
        int targetLine = Math.max(0, Math.min(line, lineCount() - 1));
        boolean expanded = mFolds.expandContaining(targetLine);
        if (mFolds.isFolded(targetLine) && col > lastOpenBraceCol(targetLine)) {
            mFolds.toggle(targetLine);
            expanded = true;
        }
        if (expanded) {
            mFolds.rebuild(lineCount());
            updateScrollRange();
        }
        setCursor(targetLine, col, true);
        if (expanded && mFoldChangedListener != null) mFoldChangedListener.onFoldChanged();
    }

    /**
     * 精确源码跳转：目标位置在当前可见编辑区两轴居中，短暂等待键盘/窗口布局稳定。
     * Exact source jump: the target is centered on both axes of the visible editor
     * area after a brief wait for the keyboard and window layout to settle.
     */
    public void revealSourcePositionCentered(int line, int col) {
        revealSourcePosition(line, col);
        if (lineCount() == 0) return;
        mScroller.forceFinished(true);
        mPendingScrollX = mPendingScrollY = NO_PENDING_SCROLL;
        mPendingCaretCenter.begin(mCurLine, mCurCol, SystemClock.uptimeMillis());
        applyPendingCaretCenter();
    }

    /**
     * 缩进使用 tab(默认空格)。
     * Indentation uses tabs; spaces by default.
     */
    public void setUseTabs(boolean on) {
        mCodeStyle.setUseTabs(on);
    }

    public boolean isUseTabs() {
        return mCodeStyle.isUseTabs();
    }

    public CodeStyle getCodeStyle() {
        return mCodeStyle;
    }

    /**
     * 重新缩进全文(对齐 IDEA 的 reformat 缩进部分)。
     * Re-indent the whole text, matching the indentation part of IDEA's reformat.
     */
    public void reindent() {
        reindentRange(0, lineCount() - 1);
    }

    /**
     * 使用 Eclipse JDT 格式化 Java 全文；其他语言保留缩进重排。
     * Format Java text with Eclipse JDT; other languages keep the indentation pass only.
     */
    public void format() {
        applyLineTransform(0, lineCount() - 1, true);
    }

    /**
     * 重新缩进选中行; 无选区时全文。
     * Re-indent the selected lines, or the whole text when there is no selection.
     */
    public void reindentSelection() {
        if (hasSelection()) {
            int[] sel = sortedSelection();
            reindentRange(Math.min(sel[0], sel[2]), Math.max(sel[0], sel[2]));
        } else {
            reindent();
        }
    }

    /**
     * 重排 [firstLine, lastLine] 的前导空白。
     * 花括号深度从文件开头累计(先算全文, 只回写范围内变化的行), 保证选区缩进与全文一致;
     * 仅前导空白变化, 光标/选区按所在行的缩进差平移。
     * Re-indent the leading whitespace of [firstLine, lastLine]. Brace depth accumulates from
     * the start of the file and only the lines whose leading whitespace changes are written
     * back, so a selected-line pass matches a whole-file pass. Only leading whitespace
     * changes; the caret and the selection shift by the indent difference of their rows.
     */
    private void reindentRange(int firstLine, int lastLine) {
        applyLineTransform(firstLine, lastLine, false);
    }

    /**
     * withSpacing=false 只重排 [firstLine, lastLine] 的缩进；true 格式化全文。
     * 通过 JDT 的 UTF-16 编辑偏移映射光标及原选区，统一单次替换。
     * withSpacing=false re-indents only [firstLine, lastLine]; true formats
     * the whole text. JDT UTF-16 edit offsets map the caret and the original
     * selection, and the whole result is applied in one replacement.
     */
    private void applyLineTransform(int firstLine, int lastLine, boolean withSpacing) {
        if (mReadOnly) return;
        int n = lineCount();
        if (n == 0) return;
        firstLine = withSpacing ? 0 : Math.max(0, Math.min(firstLine, n - 1));
        lastLine = withSpacing ? n - 1 : Math.max(0, Math.min(lastLine, n - 1));
        if (lastLine < firstLine) return;
        String[] all = new String[n];
        for (int i = 0; i < n; i++) all[i] = mLines.get(i).toString();
        boolean javaSyntax = "Java".equals(mLangSpec.name);
        Formatter.Result formatted = withSpacing
                ? Formatter.formatDocument(all, mCodeStyle, javaSyntax) : null;
        String[] fmt = withSpacing ? (formatted == null ? null : formatted.lines)
                : IndentFormatter.reindent(all, mCodeStyle, javaSyntax);
        if (fmt == null) return;
        boolean changed = withSpacing && formatted.changed;
        for (int i = firstLine; !withSpacing && i <= lastLine; i++) {
            if (!fmt[i].equals(all[i])) { changed = true; break; }
        }
        if (!changed) return;
        int caretLine = mCurLine, caretCol = mCurCol;
        int anchorLine = mAnchorLine, anchorCol = mAnchorCol;
        boolean hadSelection = hasSelection();
        int[] mappedCaret = withSpacing ? formatted.mapCaret(caretLine, caretCol) : new int[] {
                caretLine, caretLine >= firstLine && caretLine <= lastLine
                        ? Formatter.mapCaretColumn(all[caretLine], fmt[caretLine], caretCol) : caretCol};
        int[] mappedAnchor = withSpacing ? formatted.mapCaret(anchorLine, anchorCol) : new int[] {
                anchorLine, anchorLine >= firstLine && anchorLine <= lastLine
                        ? Formatter.mapCaretColumn(all[anchorLine], fmt[anchorLine], anchorCol) : anchorCol};
        int sx0 = getScrollX(), sy0 = getScrollY();
        StringBuilder sb = new StringBuilder();
        int replacementCount = withSpacing ? formatted.lines.length : lastLine - firstLine + 1;
        for (int i = 0; i < replacementCount; i++) {
            if (i > 0) sb.append('\n');
            sb.append(fmt[firstLine + i]);
        }
        // 整段替换会让内部光标先落到文本末尾并滚动到底, 故变换期间抑制滚动同步。
        // A whole-range replacement first drops the internal caret to the text end and
        // scrolls to the bottom, so scroll sync is suppressed during the transform.
        mSuppressScrollSync = true;
        try {
            applyReplace(firstLine, 0, lastLine, lineLength(lastLine), sb.toString(), UndoGroup.OTHER);
            int cl = Math.max(0, Math.min(mappedCaret[0], lineCount() - 1));
            int cc = Math.min(mappedCaret[1], lineLength(cl));
            if (hadSelection) {
                int al = Math.max(0, Math.min(mappedAnchor[0], lineCount() - 1));
                int ac = Math.min(mappedAnchor[1], lineLength(al));
                setSelection(al, ac, cl, cc);
            } else {
                setCursor(cl, cc, true);
            }
        } finally {
            mSuppressScrollSync = false;
        }
        // 恢复原视口并钳制到新的行数，再保证映射后的光标可见。
        // Restore the original viewport clamped to the
        // new line count, then reveal the mapped caret.
        scrollTo(sx0, Math.max(minScrollY(), Math.min(sy0, mMaxScrollY)));
        ensureCursorVisible();
        traceDiag((withSpacing ? "format " : "reindent ") + firstLine + ".." + lastLine
                + " scroll=" + sy0 + "->" + getScrollY());
    }

    /**
     * 选中 [startLine,startCol) ~ [endLine,endCol) 之间的文本(自动钳制与排序)。
     * Select the text from [startLine,startCol) to
     * [endLine,endCol) with automatic clamping and ordering.
     */
    public void setSelection(int startLine, int startCol, int endLine, int endCol) {
        dismissCaretMagnifier(true);
        cancelPendingCaretCenter();
        int n = lineCount();
        if (n == 0) return;
        startLine = Math.max(0, Math.min(startLine, n - 1));
        endLine = Math.max(0, Math.min(endLine, n - 1));
        startCol = Math.max(0, Math.min(startCol, lineLength(startLine)));
        endCol = Math.max(0, Math.min(endCol, lineLength(endLine)));
        if (startLine > endLine || (startLine == endLine && startCol > endCol)) {
            int tl = startLine, tc = startCol;
            startLine = endLine;
            startCol = endCol;
            endLine = tl;
            endCol = tc;
        }
        expandFoldsContaining(startLine);
        expandFoldsContaining(endLine);
        mSelectionActionsAnchor = 1;
        mAnchorLine = startLine;
        mAnchorCol = startCol;
        mCurLine = endLine;
        mCurCol = endCol;
        mCaretOn = true;
        mLastBlink = SystemClock.uptimeMillis();
        ensureCursorVisible();
        invalidate();
        notifyIME();
        notifyListener();
    }

    /**
     * 选区起始(左端)行。
     * Selection start (left end) line.
     */
    public int getSelectionStartLine() {
        int[] sel = sortedSelection();
        return sel[0];
    }

    /**
     * 选区起始(左端)列。
     * Selection start (left end) column.
     */
    public int getSelectionStartColumn() {
        int[] sel = sortedSelection();
        return sel[1];
    }

    /**
     * 选区结束(右端)行。
     * Selection end (right end) line.
     */
    public int getSelectionEndLine() {
        int[] sel = sortedSelection();
        return sel[2];
    }

    /**
     * 选区结束(右端)列。
     * Selection end (right end) column.
     */
    public int getSelectionEndColumn() {
        int[] sel = sortedSelection();
        return sel[3];
    }

    /**
     * 光标绝对偏移(UTF-16 单元)。
     * Caret as an absolute offset in UTF-16 units.
     */
    public int getCursorOffset() {
        return cursorAbs();
    }

    public int getSelectionAnchorOffset() { return offsetOf(mAnchorLine, mAnchorCol); }

    /**
     * 异步编辑的源码标识; 之后撤销回同一文本也仍可区分。
     * Source identity for asynchronous edits, including edits later undone back to the same text.
     */
    public long getTextRevision() { return mTextRevision; }

    /**
     * 按绝对偏移设置光标(钳制到文档范围内)。
     * Set the caret from an absolute offset, clamped to the document.
     */
    public void setCursorOffset(int offset) {
        dismissCaretMagnifier(true);
        int o = Math.max(0, Math.min(offset, mTotalLength));
        int l = lineOf(o);
        setCursor(l, o - mLineStart[l], true);
    }

    /**
     * 按绝对偏移选中 [start, end) 区间(自动钳制与排序)。
     * Select the range [start, end) from absolute offsets, with automatic clamping and ordering.
     */
    public void setSelectionOffsets(int start, int end) {
        int a = Math.max(0, Math.min(start, mTotalLength));
        int b = Math.max(0, Math.min(end, mTotalLength));
        if (a > b) {
            int t = a;
            a = b;
            b = t;
        }
        int al = lineOf(a), bl = lineOf(b);
        setSelection(al, a - mLineStart[al], bl, b - mLineStart[bl]);
    }

    public void gotoLine(int line) {
        dismissCaretMagnifier(true);
        setCursor(line - 1, 0, true);
    }

    public void selectLine(int line) {
        dismissCaretMagnifier(true);
        cancelPendingCaretCenter();
        int n = lineCount();
        if (line < 0 || line >= n) return;
        mSelectionActionsAnchor = 1;
        mAnchorLine = line;
        mAnchorCol = 0;
        mCurLine = line;
        mCurCol = lineLength(line);
        ensureCursorVisible();
        invalidate();
        notifyIME();
        notifyListener();
    }

    public void selectAll() {
        dismissCaretMagnifier(true);
        cancelPendingCaretCenter();
        int n = lineCount();
        if (n == 0) return;
        mSelectionActionsAnchor = 1;
        mAnchorLine = 0;
        mAnchorCol = 0;
        mCurLine = n - 1;
        mCurCol = lineLength(n - 1);
        ensureCursorVisible();
        invalidate();
        notifyIME();
        notifyListener();
    }

    public boolean hasSelection() {
        return SelectionModel.hasSelection(mCurLine, mCurCol, mAnchorLine, mAnchorCol);
    }

    public String getSelectedText() {
        if (!hasSelection()) return "";
        int[] sel = sortedSelection();
        return getTextRange(offsetOf(sel[0], sel[1]), offsetOf(sel[2], sel[3]));
    }

    public void insertTextAtCursor(String text) {
        InlineCompletionSupport inlineInput = mInlineCompletion;
        if (inlineInput != null) inlineInput.beginInput();
        try {
            if (mReadOnly) return;
            if (text == null || text.length() == 0) return;
            clearComposing();
            long revisionBefore = mTextRevision;
            replaceSelection(text, UndoGroup.OTHER);
            scheduleInlineCompletionAfterInput(revisionBefore, text);
        } finally {
            if (inlineInput != null) inlineInput.endInput();
        }
    }

    /**
     * 固定快捷键在没有行内预览占用它时保持字面 Tab 行为。
     * The fixed shortcut keeps its literal Tab behavior when no inline preview owns it.
     */
    public void insertQuickTab() {
        if (mReadOnly) return;
        if (!handleInlineCompletionTab()) insertTextAtCursor("\t");
    }

    private boolean handleInlineCompletionTab() {
        return mInlineCompletion != null && mInlineCompletion.handleTab();
    }

    /**
     * 复制选区到剪贴板; 成功后取消选区, 光标停在选区末尾。
     * Copy the selection to the clipboard, then clear it and leave the caret at the selection end.
     */
    public boolean copySelection() {
        if (!copySelectionToClipboard()) return false;
        int[] sel = sortedSelection();
        setCursor(sel[2], sel[3], true);
        return true;
    }

    /**
     * 查找: 从 fromOffset 起(不含)向 forward 方向找, 返回匹配绝对偏移并选中, 无则 -1。
     * Find: search from fromOffset (exclusive) in the forward direction, select
     * the match and return its absolute offset, or -1 when there is none.
     */
    public int find(String query, int fromOffset, boolean forward, boolean caseSensitive) {
        return find(query, fromOffset, forward, caseSensitive, false);
    }

    /**
     * 正则使用逐行锚点；已有当前选区按索引导航，零长度命中也会前进。
     * Regular expressions use per-line anchors; an existing current
     * match navigates by index, and a zero-length hit still advances.
     */
    public int find(String query, int fromOffset, boolean forward, boolean caseSensitive, boolean regex) {
        return find(query, fromOffset, forward, caseSensitive, regex, false);
    }

    public int find(String query, int fromOffset, boolean forward, boolean caseSensitive,
            boolean regex, boolean wholeWord) {
        refreshSearch(query, caseSensitive, regex, wholeWord);
        if (mFindMatches.isEmpty()) return -1;
        int next = -1;
        if (mFindIndex >= 0 && mFindIndex < mFindMatches.size()) {
            int[] current = mFindMatches.get(mFindIndex);
            if (selStartAbs() == current[0] && selEndAbs() == current[1]
                    && (fromOffset == cursorAbs() || fromOffset == cursorAbs() - 1))
                next = mFindResult.adjacentIndex(mFindIndex, forward);
        }
        if (next < 0) next = mFindResult.nextIndex(fromOffset, forward);
        mFindIndex = next;
        mFindError = mFindResult.error;
        int[] match = mFindMatches.get(next);
        selectSearchMatch(match);
        updateFindDecorations();
        invalidate();
        return match[0];
    }

    /**
     * 只更新计数和高亮，不改变光标、选区或焦点。错误通过 getSearchError 读取。
     * Updates only the count and the highlights, never the caret,
     * selection or focus. Errors are read through getSearchError.
     */
    public int refreshSearch(String query, boolean caseSensitive, boolean regex) {
        return refreshSearch(query, caseSensitive, regex, false);
    }

    public int refreshSearch(String query, boolean caseSensitive, boolean regex, boolean wholeWord) {
        String needle = query == null ? "" : query;
        String text = getText();
        if (mFindResult == null || !mFindResult.isFor(text, needle, caseSensitive, regex, wholeWord)) {
            if (mCaretCenterSearchResult != null) cancelPendingCaretCenter();
            mFindResult = SearchEngine.search(text, needle, caseSensitive, regex, wholeWord);
            mFindQuery = needle;
            mFindCaseSensitive = caseSensitive;
            mFindRegex = regex;
            mFindWholeWord = wholeWord;
            mFindError = mFindResult.error;
            mFindIndex = -1;
            mFindMatches.clear();
            for (SearchEngine.Match match : mFindResult.matches)
                mFindMatches.add(new int[] {match.start, match.end});
        }
        mFindError = mFindResult.error;
        updateFindDecorations();
        invalidate();
        return mFindMatches.size();
    }

    public int getSearchMatchCount() { return mFindMatches.size(); }
    public int getSearchMatchPosition() { return isCurrentSearchMatchSelected() ? mFindIndex + 1 : 0; }
    public String getSearchError() { return mFindError; }

    /**
     * 导航过的命中只在快照与选区仍然一致时才算当前命中。
     * A navigated hit stays eligible only while its snapshot and selection still agree.
     */
    public boolean isCurrentSearchMatchSelected() {
        if (mFindResult == null || !mFindResult.source.equals(getText())
                || mFindIndex < 0 || mFindIndex >= mFindMatches.size()) return false;
        int[] current = mFindMatches.get(mFindIndex);
        return selStartAbs() == current[0] && selEndAbs() == current[1];
    }

    /**
     * 把选中的匹配在两轴上居中, 不改变它的光标、选区或焦点。
     * Center the selected match on both axes without changing its caret, selection or focus.
     */
    public void centerCurrentSearchMatch() {
        cancelPendingCaretCenter();
        if (!isCurrentSearchMatchSelected()) return;
        int[] match = mFindMatches.get(mFindIndex);
        int start = match[0];
        int line = lineOf(start), col = start - mLineStart[line];
        // 折叠起始花括号之后的一行命中, 必须露出它的真实源码文本。
        // A one-line hit after the folded opening brace must expose its real source text.
        int endCol = lineOf(match[1]) == line ? match[1] - mLineStart[line] : col;
        if (mFolds.isFolded(line) && Math.max(col, endCol) > lastOpenBraceCol(line)) {
            mFolds.toggle(line);
            mFolds.rebuild(lineCount());
            updateScrollRange();
            if (mFoldChangedListener != null) mFoldChangedListener.onFoldChanged();
        }
        mScroller.forceFinished(true);
        mPendingScrollX = mPendingScrollY = NO_PENDING_SCROLL;
        mCaretCenterSearchResult = mFindResult;
        mCaretCenterSearchIndex = mFindIndex;
        // 光标停在选区末尾; 一旦移动, 这个请求就失效。
        // The caret stays at the selection end and still invalidates this request when moved.
        mPendingCaretCenter.begin(mCurLine, mCurCol, SystemClock.uptimeMillis());
        applyPendingCaretCenter();
    }

    /**
     * 不编辑地确认第一个命中, 与当前光标位置无关。
     * Confirm the first hit without editing, independent of the current caret position.
     */
    public int selectFirstSearchMatch() {
        refreshSearch(mFindQuery, mFindCaseSensitive, mFindRegex, mFindWholeWord);
        if (mFindMatches.isEmpty()) return -1;
        mFindIndex = 0;
        int[] match = mFindMatches.get(0);
        selectSearchMatch(match);
        updateFindDecorations();
        invalidate();
        return match[0];
    }

    /**
     * 先选中, 再让查找面板从当前视口开始动画。
     * Select first, then let the search panel animate from the current viewport.
     */
    private void selectSearchMatch(int[] match) {
        boolean previous = mSuppressScrollSync;
        mSuppressScrollSync = true;
        try { setSelectionOffsets(match[0], match[1]); }
        finally { mSuppressScrollSync = previous; }
    }

    /**
     * 替换当前仍选中的匹配，返回替换后光标偏移；失效或错误时返回 -1。
     * Replace the match that is still selected and return the caret
     * offset after replacement, or -1 when it is stale or fails.
     */
    public int replaceCurrent(String replacement) {
        if (mReadOnly) return -1;
        if (mFindResult == null || !mFindResult.source.equals(getText())) {
            refreshSearch(mFindQuery, mFindCaseSensitive, mFindRegex, mFindWholeWord);
            return -1;
        }
        if (!isCurrentSearchMatchSelected()) return -1;
        SearchEngine.Replacement change = mFindResult.replaceCurrent(mFindIndex, replacement);
        mFindError = change.error;
        if (change.count == 0) return -1;
        if (mFindResult.source.substring(change.start, change.end).equals(change.text))
            return change.end;
        closeCompletion();
        clearComposing();
        mSkipAutoCompleteOnce = true;
        replaceRangeAbs(change.start, change.end, change.text, UndoGroup.OTHER);
        return cursorAbs();
    }

    /**
     * 全部替换(单撤销点), 返回替换次数。
     * Replace all matches as a single undo step and return the replacement count.
     */
    public int replaceAll(String query, String replacement, boolean caseSensitive) {
        if (mReadOnly) return 0;
        return replaceAll(query, replacement, caseSensitive, false);
    }

    public int replaceAll(String query, String replacement, boolean caseSensitive, boolean regex) {
        return replaceAll(query, replacement, caseSensitive, regex, false);
    }

    public int replaceAll(String query, String replacement, boolean caseSensitive, boolean regex,
            boolean wholeWord) {
        if (mReadOnly) return 0;
        refreshSearch(query, caseSensitive, regex, wholeWord);
        SearchEngine.Replacement change = mFindResult.replaceAll(replacement);
        mFindError = change.error;
        if (change.count == 0) return 0;
        if (!mFindResult.source.substring(change.start, change.end).equals(change.text)) {
            closeCompletion();
            clearComposing();
            mSkipAutoCompleteOnce = true;
            // 整批替换先校验, 然后才做一次编辑/撤销快照/回调。
            // The complete replacement is validated before one edit, undo snapshot and callback.
            replaceRangeAbs(change.start, change.end, change.text, UndoGroup.OTHER);
        }
        return change.count;
    }

    /**
     * 清除查找状态与高亮。
     * Clear the search state and its highlights.
     */
    public void clearSearch() {
        mFindQuery = "";
        mFindWholeWord = false;
        mFindError = "";
        resetSearchMatches();
        invalidate();
    }

    private void resetSearchMatches() {
        if (mCaretCenterSearchResult != null) cancelPendingCaretCenter();
        mFindResult = null;
        mFindMatches.clear();
        mFindIndex = -1;
        mFindDecoByLine.clear();
        mFindCurrentLine = -1;
        mFindCurrentCol = -1;
    }

    // 折叠。
    // Folding.
    public void setFoldingEnabled(boolean enabled) {
        if (mFoldingEnabled == enabled) return;
        pauseInlineCompletion();
        mFoldingEnabled = enabled;
        if (!enabled) mFolds.clearFolds();
        recomputeFolds();
        // 行号栏宽度随折叠开关切换(箭头列空间归还)。
        // Gutter width follows the fold toggle, returning the arrow column space.
        updateGutter();
    }

    public boolean isFoldingEnabled() {
        return mFoldingEnabled;
    }

    public void setBlockGuidesEnabled(boolean enabled) {
        if (mBlockGuidesEnabled == enabled) return;
        mBlockGuidesEnabled = enabled;
        mBlockGuideRanges.clear();
        mBlockGuideIndex = null;
        if (enabled) recomputeFolds(false);
        else if (!mFoldingEnabled) removeCallbacks(mFoldRunnable);
        invalidate();
    }

    public boolean isBlockGuidesEnabled() {
        return mBlockGuidesEnabled;
    }

    /**
     * 从块起始行到收尾花括号行的源码行(含两端)。
     * Source lines from the block header through its closing brace, inclusive.
     */
    public void setBlockGuideMinLines(int lines) {
        int value = Math.max(3, lines);
        if (mBlockGuideMinLines == value) return;
        mBlockGuideMinLines = value;
        invalidate();
    }

    public int getBlockGuideMinLines() {
        return mBlockGuideMinLines;
    }

    public boolean isFoldable(int line) {
        return mFolds.isFoldable(line);
    }

    public boolean isFolded(int line) {
        return mFolds.isFolded(line);
    }

    /**
     * 折叠/展开 line 行开头的块(仅跨行块可折叠); 视口在块下方时补偿滚动保持可见内容不动。
     * Fold or expand the block that starts on line; only blocks spanning
     * several lines fold. When the viewport is below the block,
     * scrolling is compensated so the visible content keeps its place.
     */
    public void toggleFold(int line) {
        pauseInlineCompletion();
        if (!mFoldingEnabled) return;
        int[] r = mFolds.rangeAt(line);
        if (r == null) return;
        int oldVisibleRows = visibleCount();
        boolean wasFolded = mFolds.toggle(line);
        mFolds.rebuild(lineCount());
        int hidden = Math.abs(visibleCount() - oldVisibleRows);
        if (!wasFolded) {
            // 刚折叠: 光标若落在被折起来的这一段里, 移到块末尾 `}` 之后。
            // 不这么做的话, 会话还原时"光标在折叠区内"会把折叠自动展开 —— 表现为"折叠状态没恢复"。
            // After folding, a caret inside the folded range moves to just after the block's
            // closing }. Otherwise restoring a session with the caret inside a folded range
            // expands the fold automatically, so the fold state appears not to be restored.
            int braceCol = lastOpenBraceCol(line);
            if (FoldCaret.caretInsideFold(mCurLine, mCurCol, r[0], r[1], braceCol)) {
                placeFoldEndCaret(line);
            }
            // 占位区右侧多出的尾段: 计入横向滚动范围。
            // The extra tail beyond the placeholder counts toward the horizontal scroll range.
            noteFoldWidth(new int[] { line });
        } else if (mFoldEndCaret && mFoldEndCaretLine == line) {
            // 展开: 折叠末尾的虚拟光标落回真实位置(收尾 `}` 之后)。
            // On expansion the virtual caret at the folded end
            // returns to its real position, after the closing }.
            mFoldEndCaret = false;
            mFoldEndCaretLine = -1;
        }
        updateScrollRange();
        int row = rowOf(line);
        if (row >= 0 && row * mLineHeight < getScrollY()) {
            // 折叠块在视口上方: 反向补偿, 让折叠块前面的可见代码保持不动。
            // When the folded block is above the viewport, compensate in the
            // opposite direction so the visible code before the block stays put.
            float delta = (wasFolded ? 1 : -1) * hidden * mLineHeight;
            scrollToPosition(scrollXPosition(), Math.max(minScrollY(), Math.min(scrollYPosition() + delta, mMaxScrollY)));
        }
        // 立刻落盘(会话)。
        // Persist immediately for the session.
        if (mFoldChangedListener != null) mFoldChangedListener.onFoldChanged();
        // 箭头旋转动画: 折叠(▸=0°) <-> 展开(▾=90°) —— 只动画这一行。
        // Arrow rotation animation from collapsed (▸ =
        // 0°) to expanded (▾ = 90°), for this row only.
        mFoldArrowAnimLine = line;
        mFoldArrowAnimFrom = wasFolded ? 0f : 90f;
        mFoldArrowAnimTo = wasFolded ? 90f : 0f;
        mFoldArrowAnimStart = SystemClock.uptimeMillis();
        // 注意: 不调用 ensureCursorVisible, 否则光标在块下方时会把补偿滚动拉回去。
        // ensureCursorVisible is not called here, since it would pull
        // the compensated scroll back when the caret is below the block.
        updateBracketMatch();
        invalidate();
        postInvalidateOnAnimation();
    }

    /**
     * 某行折叠箭头当前应画的角度(度): 无动画时 折叠=0(▸)/展开=90(▾), 动画中按时间插值。
     * Angle in degrees at which a row's fold arrow is drawn: 0 (▸) collapsed and
     * 90 (▾) expanded without animation, interpolated over time while animating.
     */
    private float foldArrowRotation(int line) {
        if (line != mFoldArrowAnimLine) return isFolded(line) ? 0f : 90f;
        long el = SystemClock.uptimeMillis() - mFoldArrowAnimStart;
        float t = (el >= FOLD_ARROW_ANIM_MS) ? 1f : (el / (float) FOLD_ARROW_ANIM_MS);
        t = 1f - (1f - t) * (1f - t);   // 减速。 / Ease out.
        return mFoldArrowAnimFrom + (mFoldArrowAnimTo - mFoldArrowAnimFrom) * t;
    }

    /**
     * 已折叠块的起始行(会话保存用; 升序)。
     * Header lines of the folded blocks, in ascending order, for saving the session.
     */
    public void setOnFoldChangedListener(OnFoldChangedListener l) {
        mFoldChangedListener = l;
    }

    public int[] foldedLines() {
        return mFolds.foldedStarts();
    }

    /**
     * 还原折叠状态(会话还原用): 失效的折叠丢弃(块没了/挪走了), 不补偿滚动 ——
     * 还原顺序是"字号 -> 折叠 -> 光标 -> 滚动", 滚动最后落, 压过前面所有会动视口的动作。
     * Restore the fold state for session restore: stale folds are dropped when their block is gone
     * or moved, and scrolling is not compensated because the order is text size, folds, caret,
     * then scroll. Scroll lands last and overrides every earlier step that touches the viewport.
     */
    public void setFoldedLines(int[] lines) {
        pauseInlineCompletion();
        // 折叠关着就不还原(开着才看得见)。
        // Nothing is restored while folding is off, since the state is only visible when folding is on.
        if (!mFoldingEnabled) return;
        mFolds.setFoldedStarts(lines);
        mFolds.rebuild(lineCount());
        // 光标本该在这之前落位: 若它正好落在刚折起来的段里(旧会话可能这样), 按"折叠块末尾 } 之后"
        // 处理, 否则光标会在隐藏行上(看不见)且一动就把折叠展开。
        // The caret is positioned before this point: one that falls inside a range just
        // folded is treated as being after the block's closing }, since it would otherwise
        // sit on a hidden line, invisible, and expand the fold as soon as it moves.
        int[] fr = mFolds.rangeContaining(mCurLine);
        if (fr != null && isFolded(fr[0])
                && FoldCaret.caretInsideFold(mCurLine, mCurCol, fr[0], fr[1],
                lastOpenBraceCol(fr[0]))) {
            // 按保存下来的列锚进折叠块末尾(收尾行有尾段时就是尾段里那一列), 还原时不弹键盘。
            // Anchor to the block end using the saved column, inside the tail
            // when the closing line has one, without raising the keyboard.
            placeFoldEndCaret(fr[0], anchoredEndCol(fr[0]), false);
        }
        noteFoldWidth(lines != null ? lines : new int[0]);
        updateScrollRange();
        updateBracketMatch();
        invalidate();
    }

    /**
     * 编辑之后: 光标若落在某个折叠块内部的隐藏行上(比如刚在尾段里就地打了字), 让它按
     * "折叠末尾虚拟光标"显示, 别变成一个看不见的光标。可见行上的光标则清掉这个虚拟状态。
     * After an edit, a caret on a hidden line inside a folded block, for example right
     * after typing in the tail, is shown as the virtual end-of-fold caret instead of
     * an invisible one. A caret on a visible line clears that virtual state.
     */
    private void reanchorFoldEndCaret() {
        if (mFoldEndCaret || mFolds.rowOf(mCurLine) >= 0) return;
        int[] r = mFolds.rangeContaining(mCurLine);
        if (r == null) return;
        if (!FoldCaret.caretInsideFold(mCurLine, mCurCol, r[0], r[1], lastOpenBraceCol(r[0]))) return;
        placeFoldEndCaret(r[0], anchoredEndCol(r[0]), false);
    }

    /**
     * 会话还原用: 把保存下来的光标列夹进折叠块末尾的合法区间(有尾段就是尾段区间)。
     * For session restore, clamp the saved caret column into the legal
     * end-of-block range, which is the tail range when there is one.
     */
    private int anchoredEndCol(int startLine) {
        int[] r = mFolds.rangeAt(startLine);
        if (r == null) return -1;
        int endLine = r[1];
        int closeCol = FoldTail.closeBraceCol(mLines.get(endLine), skipOf(endLine));
        int tailLen = (closeCol < 0) ? 0
                : FoldTail.tailAfterClose(mLines.get(endLine), skipOf(endLine)).length();
        if (tailLen <= 0) return lineLength(endLine);
        // 光标保存的是收尾行上的真实列(mCurLine 可能正是那行), 夹进尾段即可。
        // The saved caret holds a real column on the closing line, possibly
        // the current line, so clamping it into the tail is enough.
        int col = (mCurLine == endLine) ? mCurCol : FoldTail.tailStart(closeCol);
        return FoldTail.clampToTail(col, FoldTail.tailStart(closeCol), tailLen);
    }

    /**
     * 折叠占位区右侧还要接着显示收尾行 `}` 之后的内容: 把它的宽度计入横向滚动范围。
     * The content after the closing line's } is still shown to the right of
     * the placeholder, so its width counts toward the horizontal scroll range.
     */
    private void noteFoldWidth(int[] foldedLines) {
        for (int i = 0; i < foldedLines.length; i++) {
            int line = foldedLines[i];
            int[] r = mFolds.rangeAt(line);
            if (r == null) continue;
            int close = FoldTail.closeBraceCol(mLines.get(r[1]), skipOf(r[1]));
            int start = FoldTail.tailStart(close);
            int length = FoldTail.tailAfterClose(mLines.get(r[1]), skipOf(r[1])).length();
            int tail = close < 0 ? 0 : textColToVisualCol(r[1], start + length)
                    - textColToVisualCol(r[1], start);
            int w = lineVisualWidth(line) + 4 + tail;
            if (w > mMaxVisualWidth) {
                mMaxVisualWidth = w;
                mMaxVisualLine = line;
            }
        }
    }

    /**
     * 字符串/注释判定适配器(给纯类 FoldTail 用: 词法在这里, 规则在纯类)。
     * String and comment detection adapter for the pure FoldTail
     * class: lexing lives here, the rules live in the pure class.
     */
    private FoldTail.Skip skipOf(final int line) {
        final LineEntry e = getLineEntry(line);
        return new FoldTail.Skip() {
            @Override public boolean skip(int col) {
                return isSkippable(e, col);
            }
        };
    }

    public void expandAllFolds() {
        if (mFolds.isEmpty()) return;
        pauseInlineCompletion();
        int totalAbove = 0;
        for (int s : mFolds.foldedStarts()) {
            int row = rowOf(s);
            if (row >= 0 && row * mLineHeight < getScrollY()) {
                int[] r = mFolds.rangeAt(s);
                if (r != null) totalAbove += r[1] - r[0];
            }
        }
        mFolds.clearFolds();
        mFolds.rebuild(lineCount());
        // 立刻落盘(会话)。
        // Persist immediately for the session.
        if (mFoldChangedListener != null) mFoldChangedListener.onFoldChanged();
        updateScrollRange();
        if (totalAbove > 0) {
            scrollToPosition(scrollXPosition(),
                    Math.max(minScrollY(), Math.min(scrollYPosition() + totalAbove * mLineHeight, mMaxScrollY)));
        }
        // 不调用 ensureCursorVisible, 避免补偿被拉回。
        // ensureCursorVisible is not called, so the compensation is not pulled back.
        updateBracketMatch();
        invalidate();
    }

    /**
     * 若 line 位于某折叠块内部(不含开行), 展开该折叠。
     * Expand the fold whose interior contains line, excluding its header line.
     */
    private void expandFoldsContaining(int line) {
        if (mFolds.expandContaining(line)) {
            pauseInlineCompletion();
            mFolds.rebuild(lineCount());
            updateScrollRange();
        }
    }

    /**
     * 扫描全文档跨行 {} 配对(跳过字符串/注释), 更新折叠区间并清理失效折叠。
     * Scan the whole document for multi-line {} pairs, skipping strings
     * and comments, then update the fold ranges and drop stale folds.
     */
    private void recomputeFolds() {
        recomputeFolds(true);
    }

    private void recomputeFolds(boolean revealCaret) {
        installStructure(EditorStructure.scan(mLines, mLangSpec, mTabSize,
                mBlockGuidesEnabled, null), revealCaret);
    }

    private void installStructure(EditorStructure structure, boolean revealCaret) {
        mBlockGuideRanges.clear();
        mBlockGuideIndex = mBlockGuidesEnabled ? structure.guideIndex : null;
        if (mBlockGuidesEnabled) mBlockGuideRanges.addAll(structure.guides);
        mFolds.setRanges(structure.folds);
        mFolds.rebuild(lineCount());
        if (mInlinePreviewLayout == null) updateScrollRange();
        else {
            updateInlinePreviewLayout();
            mInlineCompletion.positionChanged();
        }
        if (revealCaret) ensureCursorVisible();
        invalidate();
    }

    private void requestStructure() {
        if (mBackgroundDisposed || mAnalysisDetached
                || !(mFoldingEnabled || mBlockGuidesEnabled)) return;
        // 编辑会替换行对象, 因此浅快照对工作线程而言是不可变的。
        // Edits replace line objects, so a shallow snapshot is immutable to the worker.
        final ArrayList<StringBuilder> lines = new ArrayList<>(mLines);
        final long revision = mTextRevision;
        final LanguageSpec language = mLangSpec;
        final int tabSize = mTabSize;
        final boolean guides = mBlockGuidesEnabled;
        if (mStructureWorker == null) mStructureWorker = new LatestAnalysisWorker("JIDE-editor-structure");
        mStructureWorker.submit(cancellation -> {
            final EditorStructure structure = EditorStructure.scan(lines, language, tabSize, guides, cancellation);
            if (cancellation.isCancelled()) return;
            post(() -> {
                if (!cancellation.isCancelled() && !mBackgroundDisposed && !mAnalysisDetached
                        && revision == mTextRevision && language == mLangSpec
                        && tabSize == mTabSize && guides == mBlockGuidesEnabled
                        && (mFoldingEnabled || guides)) {
                    installStructure(structure, mFoldingEnabled);
                }
            });
        });
    }

    /**
     * 正文编辑保留已有的参考线, 共用的结构扫描按防抖进行。
     * Body edits preserve existing guides while the shared structural scan is debounced.
     */
    private void rebaseBlockGuides(int firstLine, int oldSpan, int newSpan) {
        if (oldSpan == 1 && newSpan == 1 && mBlockGuideIndex != null
                && !mBlockGuideIndex.isBoundary(firstLine)) return;
        int after = firstLine + oldSpan, delta = newSpan - oldSpan;
        for (int i = mBlockGuideRanges.size() - 1; i >= 0; i--) {
            int[] range = mBlockGuideRanges.get(i);
            if ((range[0] >= firstLine && range[0] < after)
                    || (range[1] >= firstLine && range[1] < after)) {
                mBlockGuideRanges.remove(i);
                mBlockGuideIndex = null;
                continue;
            }
            if (delta != 0 && range[1] >= after) {
                if (range[0] >= after) range[0] += delta;
                range[1] += delta;
                mBlockGuideIndex = null;
            }
        }
    }

    private java.util.List<int[]> blockGuidesCrossing(int firstLine, int lastLine) {
        if (mBlockGuideIndex == null) mBlockGuideIndex = new EditorStructure.GuideIndex(mBlockGuideRanges);
        return mBlockGuideIndex.crossing(firstLine, lastLine);
    }

    /**
     * 安装不可变锚点并只重建显示几何, 保持视口的源码位置不变。
     * Install immutable anchors and rebuild only display
     * geometry, keeping the viewport's source position.
     */
    private void setMethodUsages(java.util.List<MethodUsage> usages) {
        if (usages.isEmpty() && mMethodUsages.isEmpty() && mMethodUsageHeaders.isEmpty()) return;
        int oldRow = mLineHeight <= 0 ? 0 : Math.max(0,
                Math.min(visibleCount() - 1, (int) ((scrollYPosition() - mPaddingTop) / mLineHeight)));
        int anchorLine = mFolds.sourceLineNearRow(oldRow);
        int anchorRow = mFolds.rowOf(anchorLine);
        java.util.Map<Integer, java.util.List<MethodUsage>> headers = new java.util.TreeMap<Integer, java.util.List<MethodUsage>>();
        java.util.List<MethodUsage> accepted = new java.util.ArrayList<MethodUsage>();
        for (MethodUsage usage : usages) {
            if (usage.header < 0 || usage.header > usage.start || usage.start < 0
                    || usage.end <= usage.start || usage.end > mTotalLength) continue;
            accepted.add(usage);
            addMethodUsage(headers, lineOf(usage.header), usage);
        }
        mMethodUsages = java.util.Collections.unmodifiableList(accepted);
        mMethodUsageHeaders = headers;
        mMethodUsagePressed = null;
        int[] lines = new int[headers.size()];
        int index = 0;
        for (Integer line : headers.keySet()) lines[index++] = line;
        mFolds.setInlayLines(lines);
        mFolds.rebuild(lineCount());
        mMagnifierSampleDirty = true;
        updateInlinePreviewLayout();
        int nextRow = mFolds.rowOf(anchorLine);
        if (anchorRow >= 0 && nextRow >= 0 && scrollYPosition() > mPaddingTop && nextRow != anchorRow)
            scrollToPosition(scrollXPosition(), scrollYPosition() + (nextRow - anchorRow) * mLineHeight);
        scheduleSelectionActionsUpdate();
        if (mParamInfoOpen) layoutParameterInfo();
        invalidate();
    }

    private void setUnusedMembers(java.util.List<MethodUsage> members) {
        java.util.List<MethodUsage> accepted = new java.util.ArrayList<MethodUsage>();
        java.util.Map<Integer, java.util.List<MethodUsage>> names = new java.util.HashMap<Integer, java.util.List<MethodUsage>>();
        for (MethodUsage member : members) {
            if (member.start < 0 || member.end <= member.start || member.end > mTotalLength) continue;
            accepted.add(member);
            addMethodUsage(names, lineOf(member.start), member);
        }
        mUnusedMembers = java.util.Collections.unmodifiableList(accepted);
        mUnusedMemberNames = names;
        mMagnifierSampleDirty = true;
        invalidate();
    }

    private void markMethodUsagesPending() {
        java.util.List<MethodUsage> usages = MethodUsage.pending(mMethodUsages);
        java.util.List<MethodUsage> unused = MethodUsage.pending(mUnusedMembers);
        if (usages != mMethodUsages) setMethodUsages(usages);
        if (unused != mUnusedMembers) setUnusedMembers(unused);
    }

    public boolean isMethodUsageAnalysisEnabled() {
        return mMethodUsageAnalysisEnabled;
    }

    public void setMethodUsageAnalysisEnabled(boolean enabled) {
        if (mMethodUsageAnalysisEnabled == enabled) return;
        mMethodUsageAnalysisEnabled = enabled;
        cancelMethodUsageWork();
        mMethodUsagesDirty = enabled && "Java".equalsIgnoreCase(mLangSpec.name);
        if (!enabled) setMethodUsages(java.util.Collections.<MethodUsage>emptyList());
        if (mAnalysisDirty) scheduleDiagnostics();
        else scheduleMethodUsageAnalysis();
    }

    public boolean isUnusedMemberHighlightEnabled() {
        return mUnusedMemberHighlightEnabled;
    }

    public void setUnusedMemberHighlightEnabled(boolean enabled) {
        if (mUnusedMemberHighlightEnabled == enabled) return;
        mUnusedMemberHighlightEnabled = enabled;
        cancelMethodUsageWork();
        mUnusedMembersDirty = enabled && "Java".equalsIgnoreCase(mLangSpec.name);
        if (!enabled) setUnusedMembers(java.util.Collections.<MethodUsage>emptyList());
        if (mAnalysisDirty) scheduleDiagnostics();
        else scheduleMethodUsageAnalysis();
    }

    private void cancelMethodUsageWork() {
        removeCallbacks(mMethodUsageRunnable);
        if (mDiagnosticsWorker != null) mDiagnosticsWorker.cancel(mMethodUsageCancellation);
        mMethodUsageCancellation = null;
    }

    private void invalidateMethodUsageAnalysis() {
        cancelMethodUsageWork();
        boolean java = "Java".equalsIgnoreCase(mLangSpec.name);
        mMethodUsagesDirty = mMethodUsageAnalysisEnabled && java;
        mUnusedMembersDirty = mUnusedMemberHighlightEnabled && java;
    }

    /**
     * 可选的检查与 Code Vision 共用后台线程的防抖与串行工作队列。
     * Optional inspection and Code Vision share the daemon's debounce and serial worker.
     */
    private void scheduleMethodUsageAnalysis() {
        removeCallbacks(mMethodUsageRunnable);
        if (!(mMethodUsageAnalysisEnabled && mMethodUsagesDirty
                || mUnusedMemberHighlightEnabled && mUnusedMembersDirty) || mAnalysisDirty
                || mBackgroundDisposed || mAnalysisPaused || mAnalysisDetached
                || !"Java".equalsIgnoreCase(mLangSpec.name) || analysisProvider() == null
                || mMethodUsageCancellation != null) return;
        post(mMethodUsageRunnable);
    }

    private boolean acceptsMemberAnalysis(long generation, DiagnosticsProvider provider,
            LatestAnalysisWorker.Cancellation cancellation) {
        return mMethodUsageCancellation == cancellation && acceptsDiagnostics(generation, provider, cancellation);
    }

    private void runMethodUsageAnalysis() {
        final DiagnosticsProvider provider = analysisProvider();
        if (mAnalysisDirty || mBackgroundDisposed || mAnalysisPaused || mAnalysisDetached || provider == null
                || !"Java".equalsIgnoreCase(mLangSpec.name) || mMethodUsageCancellation != null) return;
        final boolean inspect = mUnusedMemberHighlightEnabled && mUnusedMembersDirty;
        final boolean count = mMethodUsageAnalysisEnabled && mMethodUsagesDirty;
        if (!inspect && !count) return;
        final String text = getText();
        final long generation = mDiagnosticsGeneration;
        if (mDiagnosticsWorker == null) mDiagnosticsWorker = new LatestAnalysisWorker("JIDE-diagnostics");
        mMethodUsageCancellation = mDiagnosticsWorker.submit(new LatestAnalysisWorker.Task() {
            @Override public void run(final LatestAnalysisWorker.Cancellation cancellation) {
                try {
                    if (count) {
                        cancellation.throwIfCancelled();
                        try {
                            final java.util.List<MethodUsage> usages = provider.analyzeMethodUsagesCancelable(text, cancellation,
                                    new java.util.function.Consumer<java.util.List<MethodUsage>>() {
                                @Override public void accept(final java.util.List<MethodUsage> progress) {
                                    cancellation.throwIfCancelled();
                                    post(new Runnable() {
                                        @Override public void run() {
                                            if (!mMethodUsageAnalysisEnabled || !acceptsMemberAnalysis(generation, provider, cancellation)) return;
                                            publishMethodUsages(progress);
                                        }
                                    });
                                }
                            });
                            cancellation.throwIfCancelled();
                            post(new Runnable() {
                                @Override public void run() {
                                    if (!mMethodUsageAnalysisEnabled || !acceptsMemberAnalysis(generation, provider, cancellation)) return;
                                    publishMethodUsages(usages);
                                    mMethodUsagesDirty = false;
                                }
                            });
                        } catch (java.util.concurrent.CancellationException cancelled) { throw cancelled; }
                        catch (final Throwable failure) {
                            cancellation.throwIfCancelled();
                            post(new Runnable() {
                                @Override public void run() {
                                    if (!mMethodUsageAnalysisEnabled || !acceptsMemberAnalysis(generation, provider, cancellation)) return;
                                    traceDiag("method usages EX " + failure);
                                    setMethodUsages(MethodUsage.pending(mMethodUsages));
                                    mMethodUsagesDirty = false;
                                }
                            });
                        }
                    }
                    if (inspect) {
                        cancellation.throwIfCancelled();
                        try {
                            final java.util.List<MethodUsage> members = provider.analyzeUnusedMembersCancelable(text, cancellation);
                            cancellation.throwIfCancelled();
                            post(new Runnable() {
                                @Override public void run() {
                                    if (!mUnusedMemberHighlightEnabled || !acceptsMemberAnalysis(generation, provider, cancellation)) return;
                                    setUnusedMembers(MethodUsage.reconcile(mUnusedMembers, members));
                                    mUnusedMembersDirty = false;
                                }
                            });
                        } catch (java.util.concurrent.CancellationException cancelled) { throw cancelled; }
                        catch (final Throwable failure) {
                            cancellation.throwIfCancelled();
                            post(new Runnable() {
                                @Override public void run() {
                                    if (!mUnusedMemberHighlightEnabled || !acceptsMemberAnalysis(generation, provider, cancellation)) return;
                                    traceDiag("unused inspection EX " + failure);
                                    setUnusedMembers(MethodUsage.pending(mUnusedMembers));
                                    mUnusedMembersDirty = false;
                                }
                            });
                        }
                    }
                    post(new Runnable() {
                        @Override public void run() {
                            if (!acceptsMemberAnalysis(generation, provider, cancellation)) return;
                            mMethodUsageCancellation = null;
                            scheduleMethodUsageAnalysis();
                        }
                    });
                } catch (java.util.concurrent.CancellationException cancelled) {
                    final java.util.concurrent.CancellationException failure = cancelled;
                    if (!cancellation.isCancelled()) post(new Runnable() {
                        @Override public void run() {
                            if (!acceptsMemberAnalysis(generation, provider, cancellation)) return;
                            handleDiagnosticsFailure(generation, failure);
                        }
                    });
                }
            }
        });
    }

    private void publishMethodUsages(java.util.List<MethodUsage> usages) {
        java.util.List<MethodUsage> visible = new java.util.ArrayList<MethodUsage>();
        for (MethodUsage usage : usages) if (usage.count >= 0) visible.add(usage);
        setMethodUsages(visible);
    }

    private static void addMethodUsage(java.util.Map<Integer, java.util.List<MethodUsage>> target,
            int line, MethodUsage usage) {
        java.util.List<MethodUsage> values = target.get(line);
        if (values == null) { values = new java.util.ArrayList<MethodUsage>(); target.put(line, values); }
        values.add(usage);
    }

    private void prepareMethodUsagePaint() {
        mMethodUsagePaint.set(mTextPaint);
        mMethodUsagePaint.setTextSize(mTextSize * .72f);
        mMethodUsagePaint.setFakeBoldText(false);
        mMethodUsagePaint.setTextSkewX(0);
        mMethodUsagePaint.setColor(mTheme.syntaxStyle(EditorSyntaxStyle.Kind.UNUSED_IMPORT).color);
    }

    private String methodUsageLabel(MethodUsage usage, boolean multiple) {
        String label = usage.count < 0 ? getResources().getString(R.string.method_usage_pending)
                : !usage.complete && usage.count == 0 ? getResources().getString(R.string.method_usage_unknown)
                : getResources().getString(usage.complete ? R.string.method_usage_count
                        : R.string.method_usage_at_least, usage.count);
        return multiple ? getTextRange(usage.start, usage.end) + ": " + label : label;
    }

    private float methodUsageLeft(int line, float contentLeft) {
        CharSequence text = mLines.get(line);
        int indent = 0;
        while (indent < text.length() && (text.charAt(indent) == ' ' || text.charAt(indent) == '\t')) indent++;
        return contentLeft + textColToVisualCol(line, indent) * mCharWidth;
    }

    private void drawMethodUsages(Canvas canvas, int first, int last, float contentLeft) {
        if (mMethodUsages.isEmpty()) return;
        prepareMethodUsagePaint();
        Paint.FontMetrics metrics = mMethodUsagePaint.getFontMetrics();
        float baseline = (mLineHeight - metrics.bottom - metrics.top) * .5f;
        for (int row = first; row <= last; row++) {
            int line = mFolds.inlayLineOfRow(row);
            java.util.List<MethodUsage> usages = mMethodUsageHeaders.get(line);
            if (usages == null) continue;
            float x = methodUsageLeft(line, contentLeft);
            for (MethodUsage usage : usages) {
                String label = methodUsageLabel(usage, usages.size() > 1);
                if (mMethodUsagePressed == usage && !mTouchMoved) {
                    float density = getResources().getDisplayMetrics().density;
                    float top = mPaddingTop + row * mLineHeight;
                    float inset = Math.min(2 * density, mLineHeight * .15f);
                    float radius = Math.min(4 * density, (mLineHeight - inset * 2) * .5f);
                    int color = mMethodUsagePaint.getColor();
                    mMethodUsagePaint.setColor((mTheme.textColor & 0x00ffffff) | 0x18000000);
                    canvas.drawRoundRect(x - 3 * density, top + inset,
                            x + mMethodUsagePaint.measureText(label) + 3 * density,
                            top + mLineHeight - inset, radius, radius, mMethodUsagePaint);
                    mMethodUsagePaint.setColor(color);
                }
                canvas.drawText(label, x, mPaddingTop + row * mLineHeight + baseline, mMethodUsagePaint);
                x += mMethodUsagePaint.measureText(label) + mCharWidth * 2;
            }
        }
    }

    private int methodUsageRowAt(float y) {
        if (mLineHeight <= 0 || y < stickyContentTop()) return -1;
        int row = (int) Math.floor((y - mPaddingTop + scrollYPosition()) / mLineHeight);
        return mFolds.inlayLineOfRow(row);
    }

    private MethodUsage methodUsageAt(float x, float y) {
        int line = methodUsageRowAt(y);
        java.util.List<MethodUsage> usages = mMethodUsageHeaders.get(line);
        if (usages == null || mGutterPinned && x < mPaddingLeft + mGutterWidth) return null;
        prepareMethodUsagePaint();
        float left = methodUsageLeft(line, contentLeftPx()) - scrollXPosition();
        for (MethodUsage usage : usages) {
            float right = left + mMethodUsagePaint.measureText(methodUsageLabel(usage, usages.size() > 1));
            if (x >= left && x <= right && usage.count >= 0) return usage;
            left = right + mCharWidth * 2;
        }
        return null;
    }

    private boolean beginMethodUsageTouch(float x, float y) {
        mMethodUsageTouch = methodUsageRowAt(y) >= 0;
        mMethodUsagePressed = mMethodUsageTouch ? methodUsageAt(x, y) : null;
        if (mMethodUsageTouch) invalidate();
        return mMethodUsageTouch;
    }

    private void updateMethodUsageTouch(float x, float y) {
        if (mMethodUsagePressed != null && (mTouchMoved || methodUsageAt(x, y) != mMethodUsagePressed)) {
            mMethodUsagePressed = null;
            invalidate();
        }
    }

    private void finishMethodUsageTouch(float x, float y) {
        MethodUsage usage = mMethodUsagePressed;
        mMethodUsageTouch = false;
        mMethodUsagePressed = null;
        invalidate();
        if (!mTouchMoved && usage != null && usage == methodUsageAt(x, y)) openMethodUsages(usage);
    }

    private void openMethodUsages(MethodUsage usage) {
        if (mSymbolNavigationListener == null || usage.count < 0 || !mMethodUsages.contains(usage)
                || mBackgroundDisposed || mAnalysisPaused || mAnalysisDetached) return;
        performClick();
        dismissSelectionActions(true);
        closeCompletion();
        mSymbolNavigationListener.onFindUsages(this, usage.start, usage.end);
    }

    private int visibleCount() {
        return mFolds.visibleRowCount();
    }

    /**
     * 逻辑行 -> 可见行号, 折叠隐藏返回 -1。
     * Map a logical line to a visible row; a line hidden by folding returns -1.
     */
    private int rowOf(int line) {
        return mFolds.rowOf(line);
    }

    /**
     * 光标显示行: 普通返回 rowOf(mCurLine); 折叠末尾虚拟光标映射到折叠起始行。
     * Row where the caret is drawn: rowOf(mCurLine) normally,
     * and the fold header row for the virtual end-of-fold caret.
     */
    private int caretRow() {
        // 折叠块的收尾行被藏起来了, 但它的 `}`/尾段显示在折叠行上 —— 光标也跟着显示在那一行。
        // The folded block's closing line is hidden, but its } and tail
        // are shown on the header row, so the caret is drawn there too.
        int[] p = displayPosOf(mCurLine, mCurCol);
        if (p != null) return p[0];

        int row = rowOf(mCurLine);
        if (row < 0 && mFoldEndCaret) row = rowOf(mFoldEndCaretLine);
        return row;
    }

    /**
     * `(line, col)` 的显示位置: 折叠块的收尾行虽然被藏起来, 但它的 `}` 与之后的尾段
     * 就显示在折叠行 `{...}` 右侧。返回 {显示行号, 视觉列}; 返回 null 表示这个位置根本没被显示
     * (比如折叠块中间那些隐藏行)。光标、选区把手、命中都走这一处, 免得各有各的算法。
     * Display position of `(line, col)`: the closing line of a folded block is hidden, yet its `}`
     * and tail are shown to the right of the header row's `{...}`. Returns {display row, visual
     * column}, or null when the position is not displayed at all, as with the hidden rows inside a
     * folded block. Caret, selection handles and hit testing all go through this one place.
     */
    private int[] displayPosOf(int line, int col) {
        int row = rowOf(line);
        if (row >= 0) {
            return new int[] { row, textColToVisualCol(line, Math.min(col, lineLength(line))) };
        }
        int[] r = mFolds.rangeContaining(line);
        // 中间那些隐藏行没有显示位置。
        // The hidden rows inside a fold have no display position.
        if (r == null || line != r[1]) return null;
        int endLine = line;
        // 占位符 "...}" 之后那一格。
        // The cell right after the "...}" placeholder.
        int base = lineVisualWidth(r[0]) + 4;
        int closeCol = FoldTail.closeBraceCol(mLines.get(endLine), skipOf(endLine));
        int tailLen = (closeCol < 0) ? 0
                : FoldTail.tailAfterClose(mLines.get(endLine), skipOf(endLine)).length();
        if (tailLen <= 0) return new int[] { rowOf(r[0]), base };
        int tailStart = FoldTail.tailStart(closeCol);
        int c = FoldTail.clampToTail(col, tailStart, tailLen);
        return new int[] { rowOf(r[0]),
                base + textColToVisualCol(endLine, c) - textColToVisualCol(endLine, tailStart) };
    }

    /**
     * 光标显示视觉列: 折叠末尾虚拟光标画在 {...} 的 } 之后(尾段内再按真实列偏移, tab/宽字符都算准)。
     * Visual column of the drawn caret: the virtual end-of-fold caret is drawn after the } of
     * {...}, offset by the real column inside the tail and counting tabs and wide characters.
     */
    private int caretVisualCol() {
        int[] p = displayPosOf(mCurLine, mCurCol);
        return (p != null) ? p[1]
                : textColToVisualCol(mCurLine, Math.min(mCurCol, lineLength(mCurLine)));
    }

    /**
     * 当前是否有查找结果。
     * Whether there are current search matches.
     */
    public boolean hasSearchResults() {
        return mFindIndex >= 0 && mFindIndex < mFindMatches.size();
    }

    /**
     * 重建查找高亮索引(按行)。
     * Rebuild the search highlight index per line.
     */
    private void updateFindDecorations() {
        mFindDecoByLine.clear();
        for (int k = 0; k < mFindMatches.size(); k++) {
            int[] m = mFindMatches.get(k);
            int first = lineOf(m[0]), last = lineOf(m[1]);
            for (int l = first; l <= last; l++) {
                if (l > first && m[1] == mLineStart[l]) break;
                int c1 = l == first ? m[0] - mLineStart[l] : 0;
                int c2 = Math.min(lineLength(l), m[1] - mLineStart[l]);
                ArrayList<int[]> list = mFindDecoByLine.get(l);
                if (list == null) {
                    list = new ArrayList<int[]>();
                    mFindDecoByLine.put(l, list);
                }
                list.add(new int[] {c1, c2});
            }
        }
        mFindCurrentLine = mFindCurrentCol = -1;
        if (mFindIndex >= 0 && mFindIndex < mFindMatches.size()) {
            int[] cm = mFindMatches.get(mFindIndex);
            mFindCurrentLine = lineOf(cm[0]);
            mFindCurrentCol = cm[0] - mLineStart[mFindCurrentLine];
        }
    }

    /**
     * 剪切选区到剪贴板。
     * Cut the selection to the clipboard.
     */
    public boolean cutSelection() {
        return cutSelectionToClipboard();
    }

    /**
     * 粘贴: 有选区替换选区, 无选区插入光标处。
     * Paste: replace the selection when there is one, otherwise insert at the caret.
     */
    public boolean paste() {
        return pasteFromClipboard();
    }

    /**
     * 删除当前选区，遵守只读设置。
     * Delete the current selection, honoring the read-only setting.
     */
    public void deleteSelectedText() {
        if (mReadOnly) return;
        clearComposing();
        deleteSelection();
    }

    /**
     * 应用仍与编辑器源码一致的纠错结果；整个操作只压入一次撤销快照。
     * Apply a fix result that still matches the editor source,
     * pushing one undo snapshot for the whole operation.
     */
    public boolean applyQuickFix(String expectedSource, String replacement, int cursorOffset) {
        if (mReadOnly || expectedSource == null || replacement == null
                || !expectedSource.equals(getText()) || expectedSource.equals(replacement)) {
            return false;
        }
        QuickFixEdit.Change change = QuickFixEdit.minimal(expectedSource, replacement);
        int startLine = lineOf(change.start), endLine = lineOf(change.end);
        int startCol = change.start - mLineStart[startLine];
        int endCol = change.end - mLineStart[endLine];
        int scrollX = getScrollX(), scrollY = getScrollY();
        boolean suppressScroll = mSuppressScrollSync;
        clearComposing();
        // applyReplace 会临时把光标放到改动区间的末尾。
        // 在设定纠错的最终光标之前保持视口不变; 先露出中间光标会把后面的目标拉到屏幕顶部。
        // applyReplace temporarily places the caret at the end of the changed range. The
        // viewport is preserved until the fix's final caret is set, because revealing the
        // intermediate caret first would pull a later target to the top of the screen.
        mSuppressScrollSync = true;
        try {
            applyReplace(startLine, startCol, endLine, endCol, change.text, UndoGroup.OTHER);
            closeCompletion();
            mCaretOn = true;
            mLastBlink = SystemClock.uptimeMillis();
            requestFocus();
            setCursorOffset(Math.max(0, Math.min(cursorOffset, mTotalLength)));
        } finally {
            mSuppressScrollSync = suppressScroll;
        }
        scrollTo(Math.max(0, Math.min(scrollX, mMaxScrollX)),
                Math.max(minScrollY(), Math.min(scrollY, mMaxScrollY)));
        ensureCursorVisible();
        notifyIME();
        return true;
    }

    /**
     * 把 import 移除作为一步撤销应用, 保留选区方向与视口。
     * Apply import removal as one undo step, preserving the selection direction and the viewport.
     */
    public boolean applyImportCleanup(String expectedSource, String replacement,
            int anchorOffset, int cursorOffset) {
        if (mReadOnly || expectedSource == null || replacement == null
                || !expectedSource.equals(getText()) || expectedSource.equals(replacement)) return false;
        QuickFixEdit.Change change = QuickFixEdit.minimal(expectedSource, replacement);
        int first = lineOf(change.start), last = lineOf(change.end);
        int firstCol = change.start - mLineStart[first], lastCol = change.end - mLineStart[last];
        int scrollX = getScrollX(), scrollY = getScrollY();
        boolean suppressScroll = mSuppressScrollSync;
        clearComposing();
        mSuppressScrollSync = true;
        mSkipAutoCompleteOnce = true;
        try {
            applyReplace(first, firstCol, last, lastCol, change.text, UndoGroup.OTHER);
            closeCompletion();
            closeParameterInfo();
            int anchor = Math.max(0, Math.min(anchorOffset, mTotalLength));
            int cursor = Math.max(0, Math.min(cursorOffset, mTotalLength));
            mAnchorLine = lineOf(anchor);
            mAnchorCol = anchor - mLineStart[mAnchorLine];
            mCurLine = lineOf(cursor);
            mCurCol = cursor - mLineStart[mCurLine];
            mCaretOn = true;
            mLastBlink = SystemClock.uptimeMillis();
            updateBracketMatch();
        } finally {
            mSuppressScrollSync = suppressScroll;
            mSkipAutoCompleteOnce = false;
        }
        scrollTo(Math.max(0, Math.min(scrollX, mMaxScrollX)),
                Math.max(minScrollY(), Math.min(scrollY, mMaxScrollY)));
        invalidate();
        notifyIME();
        notifyListener();
        scheduleSelectionActionsUpdate();
        return true;
    }

    public void setOnCursorChangeListener(OnCursorChangeListener l) {
        mCursorListener = l;
    }

    /**
     * 设置文本变更监听(IDE 的"未保存"标记挂在这里)。
     * Set the text-change listener; the IDE hooks its "unsaved" marker here.
     */
    public void setOnTextChangedListener(OnTextChangedListener l) {
        mTextChangeListener = l;
    }

    public boolean undo() {
        if (mReadOnly) return false;
        if (mUndoStack.isEmpty()) return false;
        boolean previousSuppression = mSuppressUndo;
        mSuppressUndo = true;
        try {
            mRedoStack.push(makeSnapshot());
            Snapshot previous = mUndoStack.pop();
            mUndoChars -= previous.chars;
            restoreSnapshot(previous);
            return true;
        } finally {
            mSuppressUndo = previousSuppression;
            mLastEditTime = SystemClock.uptimeMillis();
            // 撤销后的下一次编辑另起一步。
            // The edit after an undo starts a new undo step.
            mLastUndoKind = UndoGroup.NONE;
        }
    }

    public boolean redo() {
        if (mReadOnly) return false;
        if (mRedoStack.isEmpty()) return false;
        boolean previousSuppression = mSuppressUndo;
        mSuppressUndo = true;
        try {
            Snapshot current = makeSnapshot();
            mUndoStack.push(current);
            mUndoChars += current.chars;
            restoreSnapshot(mRedoStack.pop());
            return true;
        } finally {
            mSuppressUndo = previousSuppression;
            mLastEditTime = SystemClock.uptimeMillis();
            mLastUndoKind = UndoGroup.NONE;
        }
    }

    public boolean canUndo() { return !mUndoStack.isEmpty(); }

    public boolean canRedo() { return !mRedoStack.isEmpty(); }

    public EditorResumeState.History captureUndoHistory() {
        if (mUndoStack.isEmpty() && mRedoStack.isEmpty()) return null;
        IdentityHashMap<StringBuilder, String> lines = new IdentityHashMap<>();
        return new EditorResumeState.History(captureHistoryFrames(mUndoStack, lines),
                captureHistoryFrames(mRedoStack, lines));
    }

    private static List<EditorResumeState.Frame> captureHistoryFrames(ArrayDeque<Snapshot> stack,
            IdentityHashMap<StringBuilder, String> sharedLines) {
        List<EditorResumeState.Frame> frames = new ArrayList<>(stack.size());
        for (Snapshot snapshot : stack) {
            List<String> lines = new ArrayList<>(snapshot.lines.size());
            for (StringBuilder line : snapshot.lines) {
                String saved = sharedLines.get(line);
                if (saved == null) {
                    saved = line.toString();
                    sharedLines.put(line, saved);
                }
                lines.add(saved);
            }
            frames.add(new EditorResumeState.Frame(lines, snapshot.curLine, snapshot.curCol,
                    snapshot.anchorLine, snapshot.anchorCol, snapshot.scrollX, snapshot.scrollY));
        }
        return frames;
    }

    /**
     * 载入还原的编辑器文本后再恢复历史。
     * Restore history after loading the restored editor text.
     */
    public void restoreUndoHistory(EditorResumeState.History history) {
        if (history == null) return;
        IdentityHashMap<String, StringBuilder> lines = new IdentityHashMap<>();
        mUndoChars = restoreHistoryFrames(history.undo, mUndoStack, lines);
        restoreHistoryFrames(history.redo, mRedoStack, lines);
        mLastUndoKind = UndoGroup.NONE;
    }

    private long restoreHistoryFrames(List<EditorResumeState.Frame> frames, ArrayDeque<Snapshot> stack,
            IdentityHashMap<String, StringBuilder> sharedLines) {
        stack.clear();
        long totalChars = 0;
        for (EditorResumeState.Frame frame : frames) {
            ArrayList<StringBuilder> lines = new ArrayList<>(frame.lines.size());
            long chars = frame.lines.size() - 1;
            for (String line : frame.lines) {
                StringBuilder restored = sharedLines.get(line);
                if (restored == null) {
                    restored = new StringBuilder(line);
                    sharedLines.put(line, restored);
                }
                lines.add(restored);
                chars += line.length();
            }
            stack.addLast(new Snapshot(lines, frame.curLine, frame.curCol, frame.anchorLine, frame.anchorCol,
                    frame.scrollX, frame.scrollY, chars, java.util.Collections.emptyMap(),
                    java.util.Collections.emptyList(), java.util.Collections.emptyList(), mSyntaxEnvironment,
                    StickyLinesModel.empty(), mLangSpec));
            totalChars += chars;
        }
        return totalChars;
    }

    /**
     * 控制是否在聚焦/点击时自动弹出输入法(诊断二分用: 关掉后手动用 showKeyboard)。
     * Whether the input method is raised automatically on focus or tap; for
     * diagnostic bisection, turn it off and call showKeyboard manually.
     */
    public void setAutoShowKeyboard(boolean auto) {
        mAutoShowKeyboard = auto;
    }

    /**
     * 行号列固定钉在左侧(true, 默认)或随内容水平滚动(false)。
     * Gutter pinned to the left edge (true, the default)
     * or scrolled horizontally with the content (false).
     */
    public void setGutterPinned(boolean pinned) {
        if (mGutterPinned == pinned) return;
        mGutterPinned = pinned;
        // 左界随固定态改变: 固定时行号栏会盖住屏幕 [0, gutterRight], 刚切到固定模式时光标
        // 可能正好落在行号栏底下(可见性左界变大), 所以按新左界重新露一次光标。
        // The left limit follows the pinned state: a pinned gutter covers screen [0,
        // gutterRight], so a caret that sat exactly under it when pinning started,
        // where the visibility limit grows, is revealed again against the new limit.
        ensureCursorVisible();
        invalidate();
    }

    public boolean isGutterPinned() {
        return mGutterPinned;
    }

    /**
     * 切换高亮语言(内置 LanguageSpec 或自定义)。
     * Switch the highlight language, either a built-in LanguageSpec or a custom one.
     */
    public void setLanguage(LanguageSpec spec) {
        if (spec == null || spec.sameRules(mLangSpec)) return;
        pauseInlineCompletion();
        if (mLangSpec != spec) invalidateCompletionEnvironment();
        mLangSpec = spec;
        setMethodUsages(java.util.Collections.<MethodUsage>emptyList());
        setUnusedMembers(java.util.Collections.<MethodUsage>emptyList());
        // 为新语言/规则重建词法关键字集合。
        // Rebuild the lexical keyword set for the new language and rules.
        mCompleter = null;
        invalidateStickySource();
        invalidateDiagnosticsForTextChange();
        clearSyntaxHighlights();
        rehighlight();
        scheduleStickyAnalysis();
        scheduleDiagnostics();
        scheduleSelectionActionsUpdate();
    }

    /**
     * 按内置语言名切换(Java/C/C++/Python/JavaScript/JSON/纯文本), 未知返回 false。
     * Switch by built-in language name (Java, C, C++, Python,
     * JavaScript, JSON, plain text); an unknown name returns false.
     */
    public boolean setLanguageByName(String name) {
        LanguageSpec spec = LanguageSpec.byName(name);
        if (spec == null) return false;
        setLanguage(spec);
        return true;
    }

    public LanguageSpec getLanguage() {
        return mLangSpec;
    }

    /**
     * 覆盖单个 token 类型的颜色(Android 颜色值), -1 恢复主题默认。
     * Override the color of one token type with an
     * Android color value; -1 restores the theme default.
     */
    public void setTokenColor(int tokenType, int color) {
        if (tokenType < 0 || tokenType >= mTokenColorOverride.length) return;
        mTokenColorOverride[tokenType] = color;
        mMagnifierSampleDirty = true;
        invalidate();
    }

    /**
     * 清空 token 颜色覆盖, 恢复主题默认配色。
     * Clear all token color overrides and restore the theme palette.
     */
    public void clearTokenColorOverrides() {
        for (int i = 0; i < mTokenColorOverride.length; i++) mTokenColorOverride[i] = -1;
        mSyntaxColors.clear();
        mSyntaxFontMasks.clear();
        mSyntaxFontValues.clear();
        mMagnifierSampleDirty = true;
        invalidate();
    }

    /**
     * 从 JSON 配置导入语言与配色(本地导入配置入口)。解析失败返回 false。
     * Import a language and its colors from a JSON configuration,
     * the local import entry point; a parse failure returns false.
     *
     * 示例:
     * Example:
     * {"language":"python","keywords":["def","class"],"lineComment":"#",
     * "colors":{"keyword":"#CC7832","string":"#6A8759","comment":"#808080"}}
     */
    public boolean applyConfigJson(String json) {
        try {
            LanguageSpec previousLanguage = mLangSpec;
            JSONObject o = new JSONObject(json);
            if (o.has("language")) {
                LanguageSpec base = LanguageSpec.byName(o.getString("language"));
                mLangSpec = (base != null) ? base : LanguageSpec.plain();
            }
            java.util.HashSet<String> kws = null;
            JSONArray kw = o.optJSONArray("keywords");
            if (kw != null) {
                kws = new java.util.HashSet<String>();
                for (int i = 0; i < kw.length(); i++) kws.add(kw.getString(i));
            }
            String lc = o.has("lineComment")
                    ? (o.isNull("lineComment") ? "" : o.getString("lineComment")) : null;
            String dc = o.has("docComment")
                    ? (o.isNull("docComment") ? "" : o.getString("docComment")) : null;
            String ap = o.has("annotation")
                    ? (o.isNull("annotation") ? "" : o.getString("annotation")) : null;
            String bo = null, bc = null;
            JSONArray bca = o.optJSONArray("blockComment");
            if (bca != null && bca.length() == 2) {
                bo = bca.getString(0);
                bc = bca.getString(1);
            }
            Boolean ch = o.has("charLiteral") ? Boolean.valueOf(o.getBoolean("charLiteral")) : null;
            mLangSpec = mLangSpec.copyWith(lc, bo, bc, dc, ap, ch, kws);
            JSONObject colors = o.optJSONObject("colors");
            if (colors != null) {
                applyColor(colors, "text", JavaHighlighter.T_PLAIN);
                applyColor(colors, "keyword", JavaHighlighter.T_KEYWORD);
                applyColor(colors, "number", JavaHighlighter.T_NUMBER);
                applyColor(colors, "string", JavaHighlighter.T_STRING);
                applyColor(colors, "char", JavaHighlighter.T_CHAR);
                applyColor(colors, "comment", JavaHighlighter.T_COMMENT);
                applyColor(colors, "javadoc", JavaHighlighter.T_JAVADOC);
                applyColor(colors, "annotation", JavaHighlighter.T_ANNOTATION);
                for (EditorSyntaxStyle.Kind kind : EditorSyntaxStyle.Kind.values()) {
                    String key = kind.name().toLowerCase(java.util.Locale.US);
                    String value = colors.optString(key, null);
                    if (value != null && value.startsWith("#")) {
                        int color = (int) Long.parseLong(value.substring(1), 16);
                        if (value.length() == 7) color |= 0xFF000000;
                        mSyntaxColors.put(kind, color);
                    }
                }
            }
            JSONObject styles = o.optJSONObject("styles");
            if (styles != null) for (EditorSyntaxStyle.Kind kind : EditorSyntaxStyle.Kind.values()) {
                JSONObject style = styles.optJSONObject(kind.name().toLowerCase(java.util.Locale.US));
                if (style == null) continue;
                String[] keys = { "bold", "italic", "strike" };
                int mask = mSyntaxFontMasks.containsKey(kind) ? mSyntaxFontMasks.get(kind) : 0;
                int value = mSyntaxFontValues.containsKey(kind) ? mSyntaxFontValues.get(kind) : 0;
                for (int i = 0; i < keys.length; i++) if (style.has(keys[i])) {
                    int flag = 1 << i;
                    mask |= flag;
                    if (style.getBoolean(keys[i])) value |= flag; else value &= ~flag;
                }
                mSyntaxFontMasks.put(kind, mask);
                mSyntaxFontValues.put(kind, value);
            }
            mMagnifierSampleDirty = true;
            if (!previousLanguage.sameRules(mLangSpec)) {
                invalidateCompletionEnvironment();
                invalidateDiagnosticsForTextChange();
                clearSyntaxHighlights();
                rehighlight();
                invalidateStickySource();
                scheduleStickyAnalysis();
                scheduleDiagnostics();
            } else {
                // 配色/字体覆盖只改变绘制；相同语言规则无需丢弃已有语义角色或重跑 ECJ。
                // Color and font overrides change drawing only; the same language
                // rules keep existing semantic roles, with no ECJ rerun.
                mLangSpec = previousLanguage;
                invalidate();
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void applyColor(JSONObject colors, String key, int tokenType) {
        String v = colors.optString(key, null);
        if (v == null || !v.startsWith("#")) return;
        try {
            int c = (int) Long.parseLong(v.substring(1), 16);
            if (v.length() == 7) c |= 0xFF000000;
            setTokenColor(tokenType, c);
        } catch (NumberFormatException ignore) { }
    }

    // 装饰层 / 括号匹配。
    // Decoration layer and bracket matching.
    /**
     * 清空全部区间装饰。
     * Clear all range decorations.
     */
    public void clearDecorations() {
        mDecoByLine.clear();
        mMagnifierSampleDirty = true;
        scheduleSelectionActionsUpdate();
        invalidate();
        if (mDiagnosticsChangedListener != null) mDiagnosticsChangedListener.onDiagnosticsChanged();
    }

    /**
     * 追加一条区间装饰。
     * Append one range decoration.
     */
    public void addDecoration(Decoration d) {
        if (d == null) return;
        ArrayList<Decoration> list = mDecoByLine.get(d.line);
        if (list == null) {
            list = new ArrayList<Decoration>();
            mDecoByLine.put(d.line, list);
        }
        list.add(d);
        mMagnifierSampleDirty = true;
        scheduleSelectionActionsUpdate();
        invalidate();
    }

    /**
     * 当前全部区间装饰(按行号升序、行内保持加入顺序); 供"复制全部纠错"等导出用途。
     * All current range decorations, ascending by line and in insertion
     * order within a line, for exports such as "copy all fixes".
     */
    public java.util.List<Decoration> allDecorations() {
        java.util.List<Decoration> out = new ArrayList<Decoration>();
        for (int i = 0; i < mDecoByLine.size(); i++) {
            ArrayList<Decoration> list = mDecoByLine.valueAt(i);
            if (list != null) out.addAll(list);
        }
        return out;
    }

    /**
     * 替换全部区间装饰(先清空再批量加入)。
     * Replace all range decorations: clear first, then add the new ones in one batch.
     */
    public void setDecorations(java.util.List<Decoration> decorations) {
        mDecoByLine.clear();
        mMagnifierSampleDirty = true;
        if (decorations != null) {
            for (Decoration d : decorations) addDecoration(d);
        }
        scheduleSelectionActionsUpdate();
        invalidate();
        if (mDiagnosticsChangedListener != null) mDiagnosticsChangedListener.onDiagnosticsChanged();
    }

    /**
     * 括号匹配高亮开关(默认开)。
     * Bracket-match highlighting switch, on by default.
     */
    public void setBracketMatchEnabled(boolean enabled) {
        if (mBracketMatchEnabled == enabled) return;
        mBracketMatchEnabled = enabled;
        if (!enabled) {
            mBracketLine1 = mBracketCol1 = mBracketLine2 = mBracketCol2 = -1;
        } else {
            updateBracketMatch();
        }
        invalidate();
    }

    private static boolean isBracket(char c) {
        return c == '(' || c == ')' || c == '[' || c == ']' || c == '{' || c == '}';
    }

    private static char closeOf(char c) {
        if (c == '(') return ')';
        if (c == '[') return ']';
        return '}';
    }

    private static char openOf(char c) {
        if (c == ')') return '(';
        if (c == ']') return '[';
        return '{';
    }

    /**
     * 刷新光标附近括号与其配对位置(光标处优先, 其次光标前一字符)。
     * Refresh the bracket near the caret and its mate, preferring the
     * caret position and falling back to the character before it.
     */
    private void updateBracketMatch() {
        mBracketLine1 = mBracketCol1 = mBracketLine2 = mBracketCol2 = -1;
        mBracketVLine = mBracketVVCol = -1;
        if (!mBracketMatchEnabled) return;
        // 折叠末尾虚拟光标(位于块末 } 之后): 高亮折叠开行 { 与占位符虚拟 }。
        // Virtual end-of-fold caret, placed after the block-end }: highlight
        // the header row's { together with the placeholder's virtual }.
        if (mFoldEndCaret && isFolded(mFoldEndCaretLine)) {
            int bc = lastOpenBraceCol(mFoldEndCaretLine);
            if (bc >= 0) {
                mBracketLine1 = mFoldEndCaretLine;
                mBracketCol1 = bc;
                mBracketVLine = mFoldEndCaretLine;
                mBracketVVCol = lineVisualWidth(mFoldEndCaretLine) + 3;
                return;
            }
        }
        CharSequence t = mLines.get(mCurLine);
        // 折叠起始行的收尾 { : 高亮该 { 与占位符末尾的虚拟 }, 与 IDEA 折叠后的括号匹配一致。
        // 光标在 { 之前也算(判定收在纯类 FoldBrace): 要求 mCurCol > bc 会让"光标正好在
        // { 之前"落到通用分支, 找到的是被折叠藏起来的真实 }; 绘制时该行 rowOf<0 被跳过,
        // 表现为"只有 { 亮, 移到 { 之后 } 才亮"。
        // The header row's trailing {: highlight that brace together with the placeholder's
        // virtual }, matching bracket matching after a fold in IDEA. A caret placed before {
        // counts too, and the check lives in the pure FoldBrace class. Otherwise such a caret
        // takes the generic branch, which finds the real } hidden by the fold, and drawing skips
        // that row because rowOf < 0, so only { appears highlighted until the caret passes it.
        if (isFolded(mCurLine)) {
            int bc = lastOpenBraceCol(mCurLine);
            int lastNs = t.length() - 1;
            while (lastNs >= 0 && (t.charAt(lastNs) == ' ' || t.charAt(lastNs) == '\t')) lastNs--;
            if (FoldBrace.useVirtualClose(mCurCol, bc, lastNs)) {
                mBracketLine1 = mCurLine;
                mBracketCol1 = bc;
                mBracketVLine = mCurLine;
                // "...}" 中 } 所在单元格。
                // Cell holding the } of "...}".
                mBracketVVCol = lineVisualWidth(mCurLine) + 3;
                return;
            }
        }
        int pos = -1;
        if (mCurCol < t.length() && isBracket(t.charAt(mCurCol))) {
            pos = mCurCol;
        } else if (mCurCol > 0 && mCurCol <= t.length() && isBracket(t.charAt(mCurCol - 1))) {
            pos = mCurCol - 1;
        }
        if (pos < 0) return;
        // 光标所在括号位于字符串/字符/注释内时不参与匹配,
        // 否则会被字符串外的无关平衡括号误配。
        // A bracket under the caret inside a string, character literal or
        // comment takes no part in matching, because an unrelated balanced
        // bracket outside the string would otherwise pair with it.
        if (isSkippable(getLineEntry(mCurLine), pos)) return;
        int target = findMatchBracket(mCurLine, pos, t.charAt(pos));
        if (target < 0) return;
        mBracketLine1 = mCurLine;
        mBracketCol1 = pos;
        mBracketLine2 = lineOf(target);
        mBracketCol2 = target - mLineStart[mBracketLine2];
    }

    /**
     * 行内最后一个不在字符串/注释中的 { 的列; 无则 -1。
     * Column of the last { on the row outside strings and comments; -1 when there is none.
     */
    private int lastOpenBraceCol(int line) {
        CharSequence t = mLines.get(line);
        LineEntry e = getLineEntry(line);
        int col = -1;
        for (int c = 0; c < t.length(); c++) {
            if (t.charAt(c) == '{' && !isSkippable(e, c)) col = c;
        }
        return col;
    }

    /**
     * 在行 line 列 col 处找括号 b 的配对绝对偏移; 找不到返回 -1。
     * Absolute offset of the bracket that pairs with b at line and col; -1 when there is none.
     */
    private int findMatchBracket(int line, int col, char b) {
        boolean isOpen = (b == '(' || b == '[' || b == '{');
        char self = b;
        char match = isOpen ? closeOf(b) : openOf(b);
        int dir = isOpen ? 1 : -1;
        int depth = 0;
        int l = line;
        int c = col;
        int n = lineCount();
        while (l >= 0 && l < n) {
            CharSequence t = mLines.get(l);
            LineEntry e = getLineEntry(l);
            if (dir < 0 && c >= t.length()) c = t.length() - 1;
            while ((dir > 0 && c < t.length()) || (dir < 0 && c >= 0)) {
                char ch = t.charAt(c);
                if ((ch == self || ch == match) && !isSkippable(e, c)) {
                    if (ch == self) {
                        depth++;
                    } else if (ch == match) {
                        depth--;
                        if (depth == 0) return offsetOf(l, c);
                    }
                }
                c += dir;
            }
            l += dir;
            c = (dir > 0) ? 0 : Integer.MAX_VALUE;
        }
        return -1;
    }

    /**
     * 该列是否位于字符串/字符/注释 token 内(括号匹配时跳过)。
     * Whether the column lies inside a string, character
     * or comment token, which bracket matching skips.
     */
    private boolean isSkippable(LineEntry e, int c) {
        return RuleHighlighter.isNonCodeAtColumn(e.tokens, e.count, c);
    }

    private void drawBgDecorations(Canvas canvas, int first, int last, float contentLeft) {
        for (int row = first; row <= last; row++) {
            int i = mFolds.lineOfRow(row);
            if (i < 0) continue;
            ArrayList<Decoration> ds = mDecoByLine.get(i);
            if (ds != null) {
                for (int k = 0; k < ds.size(); k++) {
                    Decoration d = ds.get(k);
                    if (d.type != DECO_BG) continue;
                    int c1 = Math.min(d.startCol, lineLength(i));
                    int c2 = Math.min(d.endCol, lineLength(i));
                    if (c2 <= c1) continue;
                    float x1 = contentLeft + textColToVisualCol(i, c1) * mCharWidth;
                    float x2 = contentLeft + textColToVisualCol(i, c2) * mCharWidth;
                    float y = mPaddingTop + row * mLineHeight;
                    mDecoBgPaint.setColor(d.color);
                    canvas.drawRect(x1, y, x2, y + mLineHeight, mDecoBgPaint);
                }
            }
            // 查找匹配高亮(淡黄), 当前匹配(橙)。
            // Search matches are highlighted pale yellow and the current match orange.
            ArrayList<int[]> fs = mFindDecoByLine.get(i);
            if (fs == null) continue;
            for (int k = 0; k < fs.size(); k++) {
                int[] m = fs.get(k);
                int c1 = Math.min(m[0], lineLength(i));
                int c2 = Math.min(m[1], lineLength(i));
                if (c2 <= c1) continue;
                float x1 = contentLeft + textColToVisualCol(i, c1) * mCharWidth;
                float x2 = contentLeft + textColToVisualCol(i, c2) * mCharWidth;
                float y = mPaddingTop + row * mLineHeight;
                boolean cur = (i == mFindCurrentLine && c1 == mFindCurrentCol);
                mDecoBgPaint.setColor(cur ? 0x88FFA000 : 0x55FFD54F);
                canvas.drawRect(x1, y, x2, y + mLineHeight, mDecoBgPaint);
            }
        }
    }

    private void drawLineDecorations(Canvas canvas, int first, int last, float contentLeft) {
        float density = getResources().getDisplayMetrics().density;
        float scale = mTextSize / (14f * getResources().getDisplayMetrics().scaledDensity);
        int warningColor = warningDecorationColor(mTheme.background);
        for (int row = first; row <= last; row++) {
            int i = mFolds.lineOfRow(row);
            if (i < 0) continue;
            ArrayList<Decoration> ds = mDecoByLine.get(i);
            if (ds == null) continue;
            for (int k = 0; k < ds.size(); k++) {
                Decoration d = ds.get(k);
                if (d.type == DECO_BG) continue;
                int c1 = Math.min(d.startCol, lineLength(i));
                int c2 = Math.min(d.endCol, lineLength(i));
                if (c2 <= c1) continue;
                float x1 = contentLeft + textColToVisualCol(i, c1) * mCharWidth;
                float x2 = contentLeft + textColToVisualCol(i, c2) * mCharWidth;
                float y = mPaddingTop + row * mLineHeight + mBaselineOffset
                        + mDescentOffset + SQUIGGLE_GAP_DP * density;
                mDecoPaint.setColor(d.isWarning() ? warningColor : d.color);
                if (d.type == DECO_UNDERLINE) {
                    canvas.drawLine(x1, y, x2, y, mDecoPaint);
                } else {
                    Path p = new Path();
                    float wave = 4 * density * scale;
                    float amplitude = 2 * density * scale;
                    y += SQUIGGLE_GAP_DP * density * (scale - 1f);
                    float xx = x1;
                    p.moveTo(xx, y);
                    while (xx < x2) {
                        float nx = Math.min(xx + wave, x2);
                        p.quadTo((xx + nx) / 2f, y - amplitude, nx, y);
                        xx = nx;
                    }
                    float strokeWidth = mDecoPaint.getStrokeWidth();
                    mDecoPaint.setStrokeWidth(strokeWidth * scale);
                    try {
                        canvas.drawPath(p, mDecoPaint);
                    } finally {
                        mDecoPaint.setStrokeWidth(strokeWidth);
                    }
                }
            }
        }
    }

    private void drawBracketMatch(Canvas canvas, int first, int last, float contentLeft) {
        if (mBracketLine1 < 0) return;
        drawBracketBox(canvas, first, last, contentLeft, mBracketLine1, mBracketCol1);
        drawBracketBox(canvas, first, last, contentLeft, mBracketLine2, mBracketCol2);
        if (mBracketVLine >= 0 && isFolded(mBracketVLine)) {
            int row = rowOf(mBracketVLine);
            if (row >= first && row <= last) {
                float x = contentLeft + mBracketVVCol * mCharWidth;
                float y = mPaddingTop + row * mLineHeight;
                canvas.drawRect(x, y, x + mCharWidth, y + mLineHeight, mBracketPaint);
            }
        }
    }

    private void drawBracketBox(Canvas canvas, int first, int last,
            float contentLeft, int line, int col) {
        if (line >= lineCount()) return;
        if (col < 0 || col >= lineLength(line)) return;
        // 隐藏的收尾行(它的 `}`/尾段)按显示位置画。
        // The hidden closing line, its `}` and tail, is drawn at its display position.
        int[] p = displayPosOf(line, col);
        if (p == null) return;
        int row = p[0];
        if (row < first || row > last) return;
        float x = contentLeft + p[1] * mCharWidth;
        float y = mPaddingTop + row * mLineHeight;
        canvas.drawRect(x, y, x + mCharWidth, y + mLineHeight, mBracketPaint);
    }

    // 补全。
    // Completion.
    /**
     * 弹窗打开时回车键是否确认补全(true, 默认); false 时回车正常换行。
     * Whether Enter confirms a completion while the popup is
     * open, true by default; when false Enter inserts a newline.
     */
    public void setCompletionEnterConfirms(boolean confirms) {
        mCompletionEnterConfirms = confirms;
    }

    public boolean isCompletionEnterConfirms() {
        return mCompletionEnterConfirms;
    }

    /**
     * 诊断链路日志(Download/jide-diag-view.txt), 便于无 logcat 排查。
     * Diagnostic trace log at Download/jide-diag-view.txt, readable without logcat.
     */
    /**
     * 诊断落盘: 单条截断(避免把整段文本写进去), 文件超限则重开。
     * Write the trace: truncate each entry so whole texts never land
     * in the file, and reopen the file once it exceeds the limit.
     */
    private void traceDiag(String msg) {
        /* try {
            java.io.File f = new java.io.File(
                    android.os.Environment.getExternalStoragePublicDirectory(
                            android.os.Environment.DIRECTORY_DOWNLOADS),
                    "jide-diag-view.txt");
            // 超过 2MB 重开, 防止无限增长。
            // Reopen the file past 2MB so it cannot grow without bound.
            if (f.length() > MAX_TRACE_BYTES) f.delete();
            String line = new java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.US)
                    .format(new java.util.Date()) + " | " + truncate(msg, MAX_TRACE_LINE) + "\n";
            java.io.FileWriter fw = new java.io.FileWriter(f, true);
            fw.write(line);
            fw.close();
        } catch (Throwable ignore) { }*/
    }

    private static String truncate(String s, int max) {
        if (s == null) return "null";
        if (s.length() <= max) return s;
        return s.substring(0, max) + "...(len=" + s.length() + ")";
    }

    /**
     * 设置诊断提供器(null 清除诊断); 设置后立即异步分析一次, 编辑后 400ms 防抖重分析。
     * Set the diagnostics provider; null clears diagnostics. Setting one analyses
     * once asynchronously, and later edits re-analyse after a 400ms debounce.
     */
    public void setDiagnosticsProvider(DiagnosticsProvider provider) {
        setAnalysisProviders(provider, mSyntaxProvider);
    }

    public void setAnalysisProviders(DiagnosticsProvider diagnostics, DiagnosticsProvider syntax) {
        setAnalysisProviders(diagnostics, syntax, false);
    }

    /**
     * 提供器失效与同文本的 Java 绘制样式互不影响。
     * Provider invalidation is independent from same-text Java drawing styles.
     */
    public void setAnalysisProviders(DiagnosticsProvider diagnostics, DiagnosticsProvider syntax,
            boolean retainSyntax) {
        if (mBackgroundDisposed) diagnostics = syntax = null;
        // 设置可能重复应用相同的绑定。工程/选项失效已经排队的脏任务保持脏且继续排队,
        // 这个 setter 不额外复位。
        // Settings may reapply the same bindings unchanged. Dirty work already scheduled by project
        // or options invalidation stays dirty and scheduled, and this setter adds no reset.
        if (!mBackgroundDisposed && mDiagnosticsProvider == diagnostics && mSyntaxProvider == syntax) return;
        cancelDiagnosticsWork();
        mDiagnosticsProvider = diagnostics;
        mSyntaxProvider = syntax;
        invalidateMethodUsageAnalysis();
        if ((diagnostics != null || syntax != null) && "Java".equalsIgnoreCase(mLangSpec.name))
            markMethodUsagesPending();
        else {
            setMethodUsages(java.util.Collections.<MethodUsage>emptyList());
            setUnusedMembers(java.util.Collections.<MethodUsage>emptyList());
        }
        mAnalysisDirty = true;
        mDiagnosticsGeneration++;
        // retainSyntax 重载保持兼容; 每次同文本的 Java 重绑都保留语义角色直到重新绑定,
        // 不再只有选择加入的保存时调用者如此。
        // The retainSyntax overload stays compatible, and every same-text Java rebind now
        // keeps roles until fresh binding, not only the save-time callers that opted in.
        if ((diagnostics != null || syntax != null) && "Java".equalsIgnoreCase(mLangSpec.name)) {
            mSyntaxProvisional = !mSyntaxByLine.isEmpty();
            // 撤销快照和旧工作线程属于上一个环境。
            // Undo snapshots and old workers belong to the previous environment.
            mSyntaxEnvironment++;
        } else clearSyntaxHighlights();
        clearDecorations();
        removeCallbacks(mDiagnosticsRunnable);
        traceDiag("setProvider=" + (diagnostics != null));
        if (analysisProvider() != null) {
            // 挂载即首跑(预热 ECJ 解析器), 后续编辑走防抖。
            // Mounting runs it once to warm up the ECJ parser; later edits go through the debounce.
            runDiagnostics();
        } else setDiagnosticsState(DiagnosticsState.DISABLED, null);
    }

    private DiagnosticsProvider analysisProvider() {
        if (mBackgroundDisposed) return null;
        // 导入非 Java 配置时，仍保留 provider 供切回 Java，但不把它用于其它语言。
        // Importing a non-Java configuration keeps the provider for
        // switching back to Java but never uses it for other languages.
        if (!"Java".equalsIgnoreCase(mLangSpec.name) && mSyntaxProvider != null
                && (mDiagnosticsProvider == null || mDiagnosticsProvider == mSyntaxProvider)) return null;
        return mDiagnosticsProvider != null ? mDiagnosticsProvider : mSyntaxProvider;
    }

    private void clearSyntaxHighlights() {
        mSyntaxByLine = java.util.Collections.emptyMap();
        mSyntaxProvisional = false;
        mSyntaxEnvironment++;
        invalidate();
    }

    private void discardProvisionalSyntaxOnFailure() {
        if (mSyntaxProvisional) clearSyntaxHighlights();
    }

    public DiagnosticsProvider getDiagnosticsProvider() {
        return mDiagnosticsProvider;
    }

    /**
     * 失效后为空的装饰并不代表已完成的无错快照。
     * Empty decorations after invalidation are not a completed error-free snapshot.
     */
    public boolean hasCurrentDiagnostics() {
        return mDiagnosticsProvider != null && !mAnalysisDirty
                && mDiagnosticsState == DiagnosticsState.COMPLETE;
    }

    /**
     * 隐藏的标签页保留最后一次快照, 激活之前推迟新的分析。
     * Hidden tabs retain their last snapshot and defer new analysis until activated.
     */
    public void setAnalysisPaused(boolean paused) {
        if (mAnalysisPaused == paused) return;
        mAnalysisPaused = paused;
        cancelStickyWork(false);
        if (!paused && mStickyDirty) scheduleStickyAnalysis();
        if (paused) {
            closeCompletion();
            closeParameterInfo();
            cancelDiagnosticsWork();
            mDiagnosticsGeneration++;
            removeCallbacks(mDiagnosticsRunnable);
            if (mAnalysisDirty && analysisProvider() != null) {
                setDiagnosticsState(DiagnosticsState.PAUSED, null);
            }
        }
        else if (mAnalysisDirty && analysisProvider() != null) runDiagnostics();
        else scheduleMethodUsageAnalysis();
    }

    /**
     * 同级缓冲区或工程依赖发生变化: 保留临时样式, 刷新诊断。
     * A sibling buffer or project dependency changed:
     * keep provisional styles and refresh diagnostics.
     */
    public void invalidateProjectDiagnostics() {
        invalidateDiagnosticsForTextChange();
        scheduleDiagnostics();
    }

    /**
     * 内置与自定义编辑器背景下, 严重级别配色保持一致。
     * Severity colors stay the same across built-in and custom editor backgrounds.
     */
    public static int warningDecorationColor(int background) {
        return DiagnosticColors.WARNING;
    }

    // 参数提示: 上下文判定在纯类 ParameterInfo, 解析复用补全的成员收集路径。
    // Parameter info: context detection lives in the pure ParameterInfo
    // class, and resolution reuses the member collection path of completion.

    /**
     * 光标移动/编辑后刷新参数提示。单一入口: 上下文不成立就关, 成立则按需(方法名/接收者/括号变了)
     * 后台解析一次, 只改实参下标时只重排版(不重复解析)。
     * Refresh parameter info after a caret move or an edit. One entry point: close it when the
     * context does not hold, otherwise resolve once in the background when the method name,
     * receiver or parens changed, and only re-layout when just the argument index changed.
     */
    private String mParamInfoSource;

    private void updateParameterInfo() {
        int column = Math.min(mCurCol, lineLength(mCurLine));
        if (mBackgroundDisposed || mAnalysisPaused || !mParamInfoEnabled || mReadOnly
                || hasSelection() || mCompletionOpen
                || ("Java".equals(mLangSpec.name)
                    && !ParameterInfo.mayHaveContext(mLines, mBlockState, mCurLine, column))) {
            closeParameterInfo();
            return;
        }
        final String text = getText();
        final int caret = offsetOf(mCurLine, column);
        final ParameterInfo.Context previous = mParamInfoOpen ? mParamInfoCtxHolder[0] : null;
        final boolean sameSource = text == mParamInfoSource;
        final long gen = ++mParamInfoGen;
        cancelCompletionTask(true);
        final long revision = mTextRevision;
        final long environment = mCompletionEnvironment;
        final String filePath = mCompletionFilePath;
        final ProjectSourceModel.Snapshot project = completionProjectSnapshot();
        final String[] roots = mCompletionRoots;
        final String cpKey = ProjectClasspath.keyOf(roots);
        java.util.concurrent.ExecutorService executor = completionExecutor();
        if (executor == null) return;
        mParamInfoTask = executor.submit(new Runnable() {
            @Override public void run() {
                EcjCompletionCore.Cancel cancel = new EcjCompletionCore.Cancel() {
                    @Override public boolean isCancelled() {
                        return gen != mParamInfoGen || Thread.currentThread().isInterrupted();
                    }
                };
                if (cancel.isCancelled()) return;
                final ParameterInfo.Context ctx = ParameterInfo.contextAt(text, caret);
                if (cancel.isCancelled()) return;
                final boolean same = ctx != null && previous != null && sameSource
                        && previous.openParen == ctx.openParen && previous.methodName.equals(ctx.methodName)
                        && java.util.Objects.equals(previous.qualifier, ctx.qualifier)
                        && previous.argCount == ctx.argCount && previous.completed == ctx.completed;
                final java.util.List<EcjCompletionCore.Entry> found = ctx == null || same ? null
                        : EcjCompletionCore.parameterInfo(text, ctx, roots, cancel, filePath, project);
                if (cancel.isCancelled()) return;
                post(new Runnable() {
                    @Override public void run() {
                        if (gen != mParamInfoGen || revision != mTextRevision
                                || environment != mCompletionEnvironment || mAnalysisPaused
                                || mBackgroundDisposed || !mParamInfoEnabled || mReadOnly
                                || hasSelection() || mCompletionOpen
                                || caret != offsetOf(mCurLine, Math.min(mCurCol, lineLength(mCurLine)))
                                || project != completionProjectSnapshot()
                                || !cpKey.equals(ProjectClasspath.keyOf(mCompletionRoots))) return;
                        if (ctx == null || found != null && found.isEmpty()) {
                            closeParameterInfo();
                            return;
                        }
                        mParamInfoCtxHolder[0] = ctx;
                        mParamInfoSource = text;
                        if (!same) {
                            setParameterInfoEntries(found);
                            mParamInfoIndex = 0;
                            mParamInfoScrollPx = 0;
                        } else if (mParamInfoEntries.size() > 1 && previous.argIndex != ctx.argIndex) {
                            setParameterInfoEntries(ParameterInfo.sortForContext(mParamInfoEntries, ctx));
                            mParamInfoIndex = 0;
                            mParamInfoScrollPx = 0;
                        }
                        mParamInfoOpen = true;
                        layoutParameterInfo();
                        invalidate();
                    }
                });
            }
        });
    }

    private void setParameterInfoEntries(java.util.List<EcjCompletionCore.Entry> entries) {
        java.util.List<CompletionPresentation.Row> rows = new java.util.ArrayList<CompletionPresentation.Row>();
        for (EcjCompletionCore.Entry e : entries) {
            rows.add(new CompletionPresentation.Row(e.text, e.detail, e.params, e.kind,
                    e.owner, e.staticMember, e.directMember, e.presentationDetail, e.presentationParams));
        }
        rows = CompletionPresentation.compactTypes(rows);
        mParamInfoEntries.clear();
        mParamInfoEntries.addAll(entries);
        mParamInfoPresentations.clear();
        for (int i = 0; i < entries.size(); i++) {
            mParamInfoPresentations.put(entries.get(i), rows.get(i));
        }
    }

    private String parameterInfoParams(EcjCompletionCore.Entry e) {
        CompletionPresentation.Row row = mParamInfoPresentations.get(e);
        return row == null || row.parameters.length() < 2 ? e.params
                : row.parameters.substring(1, row.parameters.length() - 1);
    }

    private void closeParameterInfo() {
        mParamInfoGen++;
        cancelCompletionTask(true);
        mParamInfoCtxHolder[0] = null;
        mParamInfoSource = null;
        mParamInfoScrollPx = 0;
        mParamInfoPresentations.clear();
        if (!mParamInfoOpen && mParamInfoEntries.isEmpty()) return;
        mParamInfoOpen = false;
        mParamInfoEntries.clear();
        mParamInfoIndex = 0;
        invalidate();
    }

    /**
     * 切换显示的重载(点提示框或按键)。
     * Switch the displayed overload, by tapping the popup or pressing a key.
     */
    private void cycleParameterInfo() {
        if (!mParamInfoOpen || mParamInfoEntries.size() < 2) return;
        mParamInfoIndex = (mParamInfoIndex + 1) % mParamInfoEntries.size();
        mParamInfoScrollPx = 0;
        layoutParameterInfo();
        invalidate();
    }

    /**
     * 是否允许斜向滚动(关闭后一次手势只作用于竖直或水平其中之一)。
     * Whether diagonal scrolling is allowed; when off, one
     * gesture drives either the vertical or the horizontal axis.
     */
    public void setDiagonalScroll(boolean allow) {
        mDiagonalScroll = allow;
    }

    public boolean isDiagonalScroll() { return mDiagonalScroll; }

    /**
     * 松手初速度强度；100 不缩放，0 关闭惯性，拖动速度不受影响。
     * Release velocity strength; 100 applies no scaling,
     * 0 disables inertia, and drag speed is unaffected.
     */
    public void setScrollInertiaPercent(int percent) {
        int next = Math.max(0, Math.min(percent, 200));
        if (next == mScrollInertiaPercent) return;
        mScrollInertiaPercent = next;
        mScroller.forceFinished(true);
    }

    public int getScrollInertiaPercent() { return mScrollInertiaPercent; }

    public void setSystemScrollInertia(boolean enabled) { mScroller.setSystemInertia(enabled); }

    public boolean isSystemScrollInertia() { return mScroller.isSystemInertia(); }

    /**
     * 松手惯性减速度，单位 dp/s²；不影响手指拖动和查找动画。
     * Release inertia deceleration in dp/s²; it affects
     * neither finger dragging nor search animations.
     */
    public void setScrollDeceleration(int dpPerSecondSquared) {
        mScroller.setDeceleration(dpPerSecondSquared);
    }

    public int getScrollDeceleration() { return mScroller.getDeceleration(); }

    public void setParameterInfoEnabled(boolean enabled) {
        mParamInfoEnabled = enabled;
        if (!enabled) closeParameterInfo();
    }

    public boolean isParameterInfoEnabled() { return mParamInfoEnabled; }

    public boolean isParameterInfoOpen() { return mParamInfoOpen; }

    /**
     * 当前提示的一行文本(供断言/调试)。
     * One line of the current hint text, for assertions and debugging.
     */
    public String getParameterInfoText() {
        EcjCompletionCore.Entry e = currentParamEntry();
        if (e == null) return null;
        String s = signaturePrefix(e) + ParameterInfo.display(e.text, parameterInfoParams(e));
        if (mParamInfoEntries.size() > 1) {
            s = s + "  " + (mParamInfoIndex + 1) + "/" + mParamInfoEntries.size();
        }
        return s;
    }

    private EcjCompletionCore.Entry currentParamEntry() {
        if (mParamInfoIndex < 0 || mParamInfoIndex >= mParamInfoEntries.size()) return null;
        return mParamInfoEntries.get(mParamInfoIndex);
    }

    /**
     * 滚动/视口变化时参数提示的处置: 跟着光标行重排(锚点与文本一起走); 光标行滚出视口则收起。
     * 只在光标/编辑时排版会让滑动编辑器后的提示框停在原屏幕位置不动。
     * Handling of parameter info on scroll or viewport change: re-layout with the
     * caret row, moving anchor and text together, and close it once the caret row
     * leaves the viewport. Laying out only on caret or edit changes would leave
     * the popup at its original screen position after the editor scrolls.
     */
    @Override
    protected void onScrollChanged(int l, int t, int oldl, int oldt) {
        super.onScrollChanged(l, t, oldl, oldt);
        if (mInlineCompletion != null) mInlineCompletion.positionChanged();
        mStickyMotion.observeScroll(oldt, t, SystemClock.uptimeMillis(), mStickyUserScroll);
        // 缓存的固定行区间即使没有参数提示也跟随滚动。
        // Cached sticky ranges follow scrolling even with no parameter popup.
        invalidate();
        scheduleSelectionActionsUpdate();
        if (mCompletionOpen) layoutCompletionPopup();
        if (!mParamInfoOpen) return;
        layoutParameterInfo();
        invalidate();
    }

    private String parameterInfoCounter() {
        return mParamInfoEntries.size() > 1
                ? (mParamInfoIndex + 1) + "/" + mParamInfoEntries.size() : "";
    }

    private String[] parameterInfoParts(EcjCompletionCore.Entry e) {
        ParameterInfo.Context ctx = mParamInfoCtxHolder[0];
        return ParameterInfo.splitHighlight(parameterInfoParams(e), ctx == null ? -1 : ctx.argIndex);
    }

    /**
     * 用与实际绘制相同的画笔测量, 包括加粗的当前实参。
     * Measure with the same paints as drawing, including the bold current argument.
     */
    private float parameterInfoContentWidth(EcjCompletionCore.Entry e) {
        String[] parts = parameterInfoParts(e);
        float width = mSignatureNamePaint.measureText(signaturePrefix(e) + e.text)
                + mSignatureParamPaint.measureText("(" + parts[0])
                + mParamInfoCurrentPaint.measureText(parts[1])
                + mSignatureParamPaint.measureText(parts[2] + ")");
        return width;
    }

    /**
     * 提示框按内容定宽，超出视口的签名横向滚动；锚点不可见则收起。
     * The popup sizes to its content and a signature wider than the viewport
     * scrolls horizontally; it closes when the anchor is not visible.
     */
    private void layoutParameterInfo() {
        EcjCompletionCore.Entry e = currentParamEntry();
        if (e == null) return;
        float density = getResources().getDisplayMetrics().density;
        mParamInfoContentW = parameterInfoContentWidth(e);
        String counter = parameterInfoCounter();
        float counterW = counter.length() == 0 ? 0
                : mSignatureParamPaint.measureText(counter) + 12 * density;
        float pw = CompletionPopupGeometry.width(false, mParamInfoContentW + counterW + 24 * density,
                getWidth(), density);
        mParamInfoViewportW = Math.max(1, pw - 24 * density - counterW);
        mParamInfoScrollPx = CompletionPopupGeometry.horizontalScrollPx(
                mParamInfoScrollPx, mParamInfoContentW, mParamInfoViewportW);
        // 提示框字体比编辑器正文更早停止放大, 故测量它自己的字形范围(含加粗的当前实参), 而不是源码行。
        // Popup fonts stop growing before the editor text does, so measure their own
        // ink envelope, including the bold active parameter, instead of the source row.
        mSignatureNamePaint.getFontMetrics(mParamInfoFontMetrics);
        float top = mParamInfoFontMetrics.top, bottom = mParamInfoFontMetrics.bottom;
        mSignatureParamPaint.getFontMetrics(mParamInfoFontMetrics);
        top = Math.min(top, mParamInfoFontMetrics.top);
        bottom = Math.max(bottom, mParamInfoFontMetrics.bottom);
        mParamInfoCurrentPaint.getFontMetrics(mParamInfoFontMetrics);
        top = Math.min(top, mParamInfoFontMetrics.top);
        bottom = Math.max(bottom, mParamInfoFontMetrics.bottom);
        mParamInfoBaselineOffset = 4 * density - top;
        float ph = bottom - top + 8 * density;
        int col = Math.min(mCurCol, lineLength(mCurLine));
        float ax = mPaddingLeft + mGutterWidth + mTextLeftGap
                + textColToVisualCol(mCurLine, col) * mCharWidth - scrollXPosition();
        // 折叠块的收尾行显示在折叠行上。
        // The folded block's closing line is displayed on the header row.
        int caretRow = caretRow();
        if (caretRow < 0) { closeParameterInfo(); return; }
        float rowTop = mPaddingTop + caretRow * mLineHeight - scrollYPosition();
        int contentTop = stickyContentTop();
        if (rowTop + mLineHeight <= contentTop || rowTop > getHeight()) {
            // 光标行已滚出视口: 提示框跟着收起。
            // The caret row left the viewport, so the popup closes as well.
            closeParameterInfo();
            return;
        }
        // 优先放在光标行上方(同 IDEA)。
        // Placed above the caret row when possible, as in IDEA.
        float y = rowTop - ph - 4 * density;
        if (y < contentTop + 4 * density) y = rowTop + mLineHeight + 4 * density;
        float x = ax + 4 * density;
        if (x + pw > getWidth() - 4 * density) x = getWidth() - pw - 4 * density;
        if (x < 4 * density) x = 4 * density;
        mParamInfoX = x;
        mParamInfoY = y;
        mParamInfoW = pw;
        mParamInfoH = ph;
    }

    private boolean paramInfoHitTest(float x, float y) {
        return mParamInfoOpen && x >= mParamInfoX && x <= mParamInfoX + mParamInfoW
                && y >= mParamInfoY && y <= mParamInfoY + mParamInfoH;
    }

    /**
     * 提示框绘制: 名字(条目色) + 参数表(注释色), 当前实参加粗; 多重重载显示 i/n。
     * Popup drawing: the name in the entry color plus the parameter list in the
     * comment color, with the current argument bold; multiple overloads show i/n.
     */
    private void drawParameterInfo(Canvas canvas) {
        EcjCompletionCore.Entry e = currentParamEntry();
        if (!mParamInfoOpen || e == null) return;
        float density = getResources().getDisplayMetrics().density;
        boolean darkTheme = mThemeKind == EditorTheme.THEME_DARK;
        mPopupBgPaint.setColor(EditorTheme.popupBackground(darkTheme));
        canvas.drawRoundRect(mParamInfoX, mParamInfoY, mParamInfoX + mParamInfoW,
                mParamInfoY + mParamInfoH, 6 * density, 6 * density, mPopupBgPaint);
        mPopupBorderPaint.setColor(mTheme.gutterDivider);
        canvas.drawRoundRect(mParamInfoX, mParamInfoY, mParamInfoX + mParamInfoW,
                mParamInfoY + mParamInfoH, 6 * density, 6 * density, mPopupBorderPaint);
        canvas.save();
        float contentLeft = mParamInfoX + 12 * density;
        canvas.clipRect(contentLeft, mParamInfoY, contentLeft + mParamInfoViewportW,
                mParamInfoY + mParamInfoH);
        float baseline = mParamInfoY + mParamInfoBaselineOffset;
        float x = contentLeft - mParamInfoScrollPx;
        mSignatureNamePaint.setColor(mTheme.textColor);
        String name = signaturePrefix(e) + e.text;
        canvas.drawText(name, x, baseline, mSignatureNamePaint);
        x += mSignatureNamePaint.measureText(name);
        mSignatureParamPaint.setColor(mTheme.commentColor);
        canvas.drawText("(", x, baseline, mSignatureParamPaint);
        x += mSignatureParamPaint.measureText("(");
        String[] parts = parameterInfoParts(e);
        mSignatureParamPaint.setColor(mTheme.commentColor);
        canvas.drawText(parts[0], x, baseline, mSignatureParamPaint);
        x += mSignatureParamPaint.measureText(parts[0]);
        if (parts[1].length() > 0) {
            mParamInfoCurrentPaint.setColor(mTheme.textColor);
            canvas.drawText(parts[1], x, baseline, mParamInfoCurrentPaint);
            x += mParamInfoCurrentPaint.measureText(parts[1]);
        }
        mSignatureParamPaint.setColor(mTheme.commentColor);
        canvas.drawText(parts[2] + ")", x, baseline, mSignatureParamPaint);
        x += mSignatureParamPaint.measureText(parts[2] + ")");
        canvas.restore();
        if (mParamInfoContentW > mParamInfoViewportW) {
            float thumbW = Math.min(mParamInfoViewportW, Math.min(24 * density,
                    Math.max(12 * density,
                            mParamInfoViewportW * mParamInfoViewportW / mParamInfoContentW)));
            float thumbX = contentLeft + (mParamInfoViewportW - thumbW) * mParamInfoScrollPx
                    / (mParamInfoContentW - mParamInfoViewportW);
            mSignatureParamPaint.setColor(mTheme.commentColor);
            canvas.drawRoundRect(thumbX, mParamInfoY + mParamInfoH - 3 * density,
                    thumbX + thumbW, mParamInfoY + mParamInfoH - 1 * density,
                    density, density, mSignatureParamPaint);
        }
        String idx = parameterInfoCounter();
        if (idx.length() > 0) {
            float dw = mSignatureParamPaint.measureText(idx);
            mSignatureParamPaint.setColor(mTheme.commentColor);
            canvas.drawText(idx, mParamInfoX + mParamInfoW - 12 * density - dw,
                    baseline, mSignatureParamPaint);
        }
    }

    /**
     * 主动触发一次诊断分析。
     * Trigger one diagnostic analysis.
     */
    public void runDiagnosticsNow() {
        if (analysisProvider() == null) return;
        removeCallbacks(mDiagnosticsRunnable);
        runDiagnostics();
    }

    private void scheduleDiagnostics() {
        if (analysisProvider() == null) {
            setDiagnosticsState(DiagnosticsState.DISABLED, null);
            return;
        }
        if (mAnalysisPaused || mAnalysisDetached) {
            setDiagnosticsState(DiagnosticsState.PAUSED, null);
            return;
        }
        removeCallbacks(mDiagnosticsRunnable);
        setDiagnosticsState(DiagnosticsState.PENDING, null);
        postDelayed(mDiagnosticsRunnable, DIAGNOSTICS_DELAY_MS);
    }

    private void cancelDiagnosticsWork() {
        cancelMethodUsageWork();
        if (mDiagnosticsWorker != null) mDiagnosticsWorker.cancel();
    }

    /**
     * 编辑会立即取消昂贵的工作; 只有最新快照能通过防抖。
     * Editing cancels expensive work immediately; only the latest snapshot survives the debounce.
     */
    private void invalidateDiagnosticsForTextChange() {
        cancelDiagnosticsWork();
        mDiagnosticsGeneration++;
        mAnalysisDirty = true;
        invalidateMethodUsageAnalysis();
        mSyntaxProvisional = !mSyntaxByLine.isEmpty();
        markMethodUsagesPending();
        setDiagnosticsState(analysisProvider() == null ? DiagnosticsState.DISABLED
                : (mAnalysisPaused || mAnalysisDetached) ? DiagnosticsState.PAUSED
                : DiagnosticsState.PENDING, null);
        if (mDecoByLine.size() > 0) clearDecorations();
        else scheduleSelectionActionsUpdate();
    }

    private boolean acceptsDiagnostics(long generation, DiagnosticsProvider provider,
            LatestAnalysisWorker.Cancellation cancellation) {
        return !cancellation.isCancelled() && !mBackgroundDisposed
                && !mAnalysisPaused && !mAnalysisDetached
                && generation == mDiagnosticsGeneration && analysisProvider() == provider;
    }

    /**
     * 在途请求可以拒绝过期的环境, 而不取消自己的工作线程令牌。
     * A live request may reject an outdated environment without cancelling its worker token.
     */
    private void handleDiagnosticsFailure(long generation, Throwable failure) {
        mAnalysisDirty = true;
        invalidateMethodUsageAnalysis();
        markMethodUsagesPending();
        if (failure instanceof java.util.concurrent.CancellationException
                && mDiagnosticsEnvironmentRetryGeneration != generation) {
            mDiagnosticsEnvironmentRetryGeneration = generation + 1;
            scheduleDiagnostics();
            return;
        }
        // 失败的替换不能把过期的依赖角色永久留在界面上。
        // A failed replacement cannot leave stale dependency roles visible forever.
        discardProvisionalSyntaxOnFailure();
        setDiagnosticsState(DiagnosticsState.FAILED, diagnosticFailureDetail(failure));
    }

    /**
     * 保留真实的绑定/链接原因, 同时避免消息无界增长与原因循环。
     * Keep the real binding or linkage cause visible without unbounded messages or cause cycles.
     */
    private static String diagnosticFailureDetail(Throwable failure) {
        StringBuilder detail = new StringBuilder();
        java.util.IdentityHashMap<Throwable, Boolean> seen = new java.util.IdentityHashMap<Throwable, Boolean>();
        for (int depth = 0; failure != null && depth < 5 && detail.length() < 768; depth++) {
            if (seen.put(failure, Boolean.TRUE) != null) break;
            if (detail.length() > 0) detail.append(" <- ");
            String type = failure.getClass().getSimpleName();
            detail.append(type.length() == 0 ? failure.getClass().getName() : type);
            String message = failure.getMessage();
            if (message != null && message.length() > 0) {
                detail.append(": ");
                detail.append(message, 0, Math.min(message.length(), 240));
            }
            failure = failure.getCause();
        }
        return detail.length() <= 768 ? detail.toString() : detail.substring(0, 768);
    }

    /**
     * 单个工作线程持有可替换的最新请求, 并支持可取消的 ECJ 类型绑定。
     * A single worker holds a replaceable latest request and supports cancellable ECJ type binding.
     */
    private void runDiagnostics() {
        final DiagnosticsProvider provider = analysisProvider();
        if (provider == null) {
            setDiagnosticsState(DiagnosticsState.DISABLED, null);
            return;
        }
        if (mAnalysisPaused || mAnalysisDetached) {
            if (mAnalysisDirty) setDiagnosticsState(DiagnosticsState.PAUSED, null);
            return;
        }
        if (mDiagnosticsWorker == null) mDiagnosticsWorker = new LatestAnalysisWorker("JIDE-diagnostics");
        cancelMethodUsageWork();
        final String text = getText();
        final boolean javaStyles = "Java".equalsIgnoreCase(mLangSpec.name);
        final long gen = ++mDiagnosticsGeneration;
        mAnalysisDirty = true;
        setDiagnosticsState(DiagnosticsState.RUNNING, null);
        traceDiag("run start len=" + text.length());
        mDiagnosticsWorker.submit(new LatestAnalysisWorker.Task() {
            private LatestAnalysisWorker.Cancellation token;

            @Override public void run(final LatestAnalysisWorker.Cancellation cancellation) {
                token = cancellation;
                final java.util.List<Decoration> list = new java.util.ArrayList<Decoration>();
                final java.util.List<SyntaxHighlightModel.Span> syntax =
                        new java.util.ArrayList<SyntaxHighlightModel.Span>();
                final long t0 = android.os.SystemClock.uptimeMillis();
                cancellation.throwIfCancelled();
                if (javaStyles) {
                    try {
                        provider.analyzeLexicalSyntax(text, syntax);
                        cancellation.throwIfCancelled();
                        postSyntaxSnapshot(text, syntax, gen, provider, cancellation);
                    } catch (java.util.concurrent.CancellationException cancelled) {
                        throw cancelled;
                    } catch (Throwable failure) {
                        cancellation.throwIfCancelled();
                        traceDiag("lexical syntax EX " + failure);
                    }
                    syntax.clear();
                    cancellation.throwIfCancelled();
                    try {
                        provider.analyzeInitialSyntax(text, syntax);
                        cancellation.throwIfCancelled();
                        postSyntaxSnapshot(text, syntax, gen, provider, cancellation);
                    } catch (java.util.concurrent.CancellationException cancelled) {
                        throw cancelled;
                    } catch (Throwable failure) {
                        cancellation.throwIfCancelled();
                        traceDiag("initial syntax EX " + failure);
                    }
                    syntax.clear();
                    cancellation.throwIfCancelled();
                    provider.analyzeWithSyntaxCancelable(text, list, syntax, cancellation);
                } else provider.analyzeCancelable(text, list, cancellation);
                cancellation.throwIfCancelled();
                final java.util.Map<Integer, java.util.List<SyntaxHighlightModel.Span>> byLine =
                        SyntaxHighlightModel.index(text, syntax);
                cancellation.throwIfCancelled();
                traceDiag("analyze done n=" + list.size()
                        + " 耗时=" + (android.os.SystemClock.uptimeMillis() - t0) + "ms");
                post(new Runnable() {
                    @Override public void run() {
                        if (!acceptsDiagnostics(gen, provider, cancellation)) return;
                        mAnalysisDirty = false;
                        mSyntaxByLine = SyntaxHighlightModel.replaceLines(mSyntaxByLine, byLine);
                        mSyntaxProvisional = false;
                        if (mDiagnosticsProvider != null) setDecorations(list);
                        else invalidate();
                        setDiagnosticsState(DiagnosticsState.COMPLETE, null);
                        scheduleMethodUsageAnalysis();
                    }
                });
            }

            @Override public void onFailure(final Throwable failure) {
                final LatestAnalysisWorker.Cancellation cancellation = token;
                traceDiag("analyze EX " + failure);
                post(new Runnable() {
                    @Override public void run() {
                        if (cancellation == null || !acceptsDiagnostics(gen, provider, cancellation)) return;
                        handleDiagnosticsFailure(gen, failure);
                    }
                });
            }
        });
    }

    private void postSyntaxSnapshot(String text, java.util.List<SyntaxHighlightModel.Span> spans,
            final long generation, final DiagnosticsProvider provider,
            final LatestAnalysisWorker.Cancellation cancellation) {
        if (spans.isEmpty()) return;
        cancellation.throwIfCancelled();
        final java.util.Map<Integer, java.util.List<SyntaxHighlightModel.Span>> byLine =
                SyntaxHighlightModel.index(text, spans);
        post(new Runnable() {
            @Override public void run() {
                if (acceptsDiagnostics(generation, provider, cancellation)) {
                    mSyntaxByLine = SyntaxHighlightModel.mergeLines(mSyntaxByLine, byLine);
                    invalidate();
                }
            }
        });
    }

    public void setCompletionEnabled(boolean enabled) {
        if (mCompletionEnabled == enabled) return;
        mCompletionEnabled = enabled;
        if (!enabled) closeCompletion();
    }

    public boolean isCompletionEnabled() {
        return mCompletionEnabled;
    }

    public boolean isCompletionOpen() {
        return mCompletionOpen;
    }

    /**
     * 设置外部补全提供器(可空, 空则用内置词法引擎)。
     * Set an external completion provider; when null the built-in lexical engine is used.
     */
    public void setCompletionProvider(CompletionProvider provider) {
        if (mCompletionProvider != provider) invalidateCompletionEnvironment();
        mCompletionProvider = provider;
    }

    /**
     * 智能补全开关(ECJ 作用域/成员补全; 仅 Java 语言生效, 关闭回退词法词频)。
     * Smart completion switch for ECJ scope and member completion,
     * Java only; turning it off falls back to lexical word frequency.
     */
    public void setSmartCompletion(boolean on) {
        if (mSmartCompletion == on) return;
        mSmartCompletion = on;
        invalidateCompletionEnvironment();
    }

    /**
     * 选择官方 Java 引擎; 原有实现仍然可用。
     * Selects the official Java engine; the original implementation remains available.
     */
    public void setOfficialJavaCompletion(boolean enabled) {
        if (mOfficialJavaCompletion == enabled) return;
        mOfficialJavaCompletion = enabled;
        invalidateCompletionEnvironment();
    }

    public boolean isOfficialJavaCompletion() { return mOfficialJavaCompletion; }

    public boolean isSmartCompletion() {
        return mSmartCompletion;
    }

    public void setCompletionMatchMode(String mode) {
        String next = com.jide.app.lang.jdt.JdtCompletionSettings.normalize(mode);
        if (mCompletionMatchMode.equals(next)) return;
        mCompletionMatchMode = next;
        invalidateCompletionEnvironment();
    }

    public String getCompletionMatchMode() { return mCompletionMatchMode; }

    public void setCompletionAutoImport(boolean enabled) {
        if (mCompletionAutoImport == enabled) return;
        mCompletionAutoImport = enabled;
        invalidateCompletionEnvironment();
    }

    public boolean isCompletionAutoImport() { return mCompletionAutoImport; }

    /**
     * 补全前缀匹配是否区分大小写(默认不敏感)。
     * Whether the completion prefix match is case sensitive; insensitive by default.
     */
    public void setCompletionCaseSensitive(boolean sensitive) {
        if (mCompletionCaseSensitive == sensitive) return;
        mCompletionCaseSensitive = sensitive;
        invalidateCompletionEnvironment();
    }

    /**
     * 补全弹窗宽度模式: true = 固定铺满(留边距、与字号无关)。
     * Completion popup width mode: true = fill the available
     * width with margins, independent of text size.
     */
    public void setCompletionFixedWidth(boolean fixed) {
        if (mCompletionFixedWidth == fixed) return;
        mCompletionFixedWidth = fixed;
        if (mCompletionOpen) layoutCompletionPopup();
        invalidate();
    }

    public boolean isCompletionFixedWidth() { return mCompletionFixedWidth; }

    public boolean isCompletionCaseSensitive() {
        return mCompletionCaseSensitive;
    }

    /**
     * 独立版本不沿用旧名字统计，防止同名重载、类和不同接收者之间互相污染。
     * The standalone version keeps separate name statistics so that overloads,
     * classes and different receivers sharing a name cannot pollute each other.
     */
    private void ensureUsageLoaded() {
        if (mUsageLoaded) return;
        mUsageLoaded = true;
        try {
            android.content.SharedPreferences sp = getContext()
                    .getSharedPreferences("jide", android.content.Context.MODE_PRIVATE);
            mCompletionUsage.putAll(CompletionStatistics.load(sp.getString("completion_usage_v2", "")));
        } catch (Throwable ignore) { }
    }

    /**
     * 仅完整符号可被学习；采纳后新的相关性必须使复用快照失效。
     * Only complete symbols are learned, and adopting one must
     * invalidate the reuse snapshot so relevance is recomputed.
     */
    private void recordCompletionUsage(String key) {
        if (key == null || key.length() == 0) return;
        ensureUsageLoaded();
        CompletionStatistics.record(mCompletionUsage, key);
        mCompletionSnapshot = null;
        if (++mUsageDirty >= 10) saveCompletionUsage();
    }

    private void saveCompletionUsage() {
        if (mUsageDirty == 0) return;
        try {
            getContext().getSharedPreferences("jide", android.content.Context.MODE_PRIVATE)
                    .edit().putString("completion_usage_v2", CompletionStatistics.save(mCompletionUsage)).apply();
            mUsageDirty = 0;
        } catch (Throwable ignore) { }
    }

    /**
     * 后台计算用独立快照，避免与 UI 线程并发读写。
     * Background computation uses an independent snapshot,
     * avoiding concurrent access with the UI thread.
     */
    private java.util.Map<String, Integer> usageSnapshot() {
        ensureUsageLoaded();
        return CompletionStatistics.snapshot(mCompletionUsage);
    }

    /**
     * 设置单根类路径(如 assets 解出的 java-core.jar); 非空时补全走真实类型绑定。
     * Set a single classpath root such as a java-core.jar extracted
     * from assets; when non-empty, completion uses real type binding.
     */
    public void setClasspathJar(String jarPath) {
        setClasspathRoots(jarPath == null ? null : new String[] { jarPath });
    }

    /**
     * 设置工程级补全/参数提示类路径；工程源码与依赖变化时在途候选必须作废。
     * Set the project-level classpath for completion and parameter info; in-flight
     * candidates must be discarded when project sources or dependencies change.
     */
    public void setCompletionRoots(String[] roots) {
        mCompletionRoots = (roots == null || roots.length == 0) ? null : roots.clone();
        invalidateCompletionEnvironment();
    }

    /**
     * 补全用类路径(没有则 null; 此时补全走词法引擎)。
     * Classpath used for completion, null when absent,
     * in which case completion uses the lexical engine.
     */
    public String[] getCompletionRoots() {
        return (mCompletionRoots == null) ? null : mCompletionRoots.clone();
    }

    public void setClasspathRoots(String[] roots) {
        mClasspathRoots = (roots == null || roots.length == 0) ? null : roots.clone();
        invalidateCompletionEnvironment();
    }

    /**
     * 绑定与诊断相同的不可变工程工作副本。
     * Bind the same immutable project working copies used by diagnostics.
     */
    public void setCompletionProject(String filePath, ProjectSourceModel project) {
        String path = ProjectSourceModel.normalizePath(filePath);
        if (mCompletionProject == project && java.util.Objects.equals(mCompletionFilePath, path)) return;
        mCompletionFilePath = path;
        mCompletionProject = project;
        invalidateCompletionEnvironment();
    }

    public String getCompletionFilePath() { return mCompletionFilePath; }

    private ProjectSourceModel.Snapshot completionProjectSnapshot() {
        return mCompletionProject == null ? null : mCompletionProject.snapshot();
    }

    /**
     * 同级缓冲区变化会让候选失效; 自身编辑保留窗口以等待新的结果。
     * A sibling change invalidates candidates; own edits retain the window for a fresh result.
     */
    public void invalidateProjectCompletion() {
        pauseInlineCompletion();
        CompletionReuse.Snapshot previous = mCompletionSnapshot;
        ProjectSourceModel.Snapshot current = completionProjectSnapshot();
        // 官方候选带有各自的依赖快照; 在修订/代际守卫下它们的旧编辑区间一直不可用, 直到新结果到达。
        // Official rows carry their own dependency snapshot, and their old edit ranges stay
        // unusable under the revision and generation guards until fresh results arrive.
        boolean ownOfficialEdit = mJdtCompletionResult != null
                && mJdtCompletionJdkRevision == EcjOptions.projectJdkRevision()
                && java.util.Objects.equals(mJdtCompletionClasspathKey, ProjectClasspath.keyOf(mCompletionRoots))
                && CompletionReuse.sameDependencies(
                mJdtCompletionProject, current, mCompletionFilePath);
        if (!ownOfficialEdit && (previous == null || !CompletionReuse.sameDependencies(previous.project,
                current, mCompletionFilePath))) {
            mCompletionSnapshot = null;
            closeCompletion();
        }
        closeParameterInfo();
    }

    private void invalidateCompletionForTextChange() {
        ++mTextRevision;
        ++mCompletionAsyncGen;
        cancelCompletionTask(false);
        // 保留窗口做就地更新; 修订/代际守卫会拒绝它的旧行。
        // The window is kept for an in-place update, and the
        // revision and generation guards reject its old rows.
        closeParameterInfo();
    }

    /**
     * 清除前缀复用快照，并让环境变化前提交的补全和参数提示结果失效。
     * Clear the prefix reuse snapshot and invalidate completion and
     * parameter info results submitted before the environment change.
     */
    public void invalidateCompletionEnvironment() {
        pauseInlineCompletion();
        ++mCompletionEnvironment;
        mCompletionSnapshot = null;
        closeCompletion();
        closeParameterInfo();
    }

    /**
     * 补全与参数提示共用单线程任务队列，首次查询时才创建。
     * Completion and parameter info share a single-thread task queue, created on the first query.
     */
    private java.util.concurrent.ExecutorService completionExecutor() {
        if (mBackgroundDisposed) return null;
        if (mCompletionExecutor == null) {
            mCompletionExecutor = new java.util.concurrent.ThreadPoolExecutor(1, 1, 0L,
                    java.util.concurrent.TimeUnit.MILLISECONDS,
                    new java.util.concurrent.LinkedBlockingQueue<Runnable>(),
                    new java.util.concurrent.ThreadFactory() {
                        @Override public Thread newThread(Runnable r) {
                            return new Thread(r, "jide-completion");
                        }
                    });
        }
        return mCompletionExecutor;
    }

    /**
     * 既拒绝过期结果也停止过期工作, 被取消的任务不留在队列里。
     * Stop obsolete work as well as rejecting its result; keep cancelled jobs out of the queue.
     */
    private void cancelCompletionTask(boolean parameterInfo) {
        java.util.concurrent.Future<?> task = parameterInfo ? mParamInfoTask : mCompletionTask;
        if (parameterInfo) mParamInfoTask = null;
        else mCompletionTask = null;
        if (task != null) task.cancel(true);
        if (mCompletionExecutor instanceof java.util.concurrent.ThreadPoolExecutor)
            ((java.util.concurrent.ThreadPoolExecutor) mCompletionExecutor).purge();
    }

    /**
     * 视图离开窗口时请求停止正在解析的任务，并丢弃队列中尚未开始的任务。
     * When the view leaves its window, request cancellation of running
     * resolutions and drop queued tasks that have not started.
     */
    private void stopCompletionTasks() {
        invalidateCompletionEnvironment();
        java.util.concurrent.ExecutorService executor = mCompletionExecutor;
        mCompletionExecutor = null;
        if (executor != null) executor.shutdownNow();
    }

    /**
     * 编辑器被永久关闭时释放后台任务；仍可作为设置来源读取显示参数。
     * Release background tasks when the editor is closed
     * permanently; display parameters remain readable as settings.
     */
    public void disposeBackgroundWork() {
        if (mBackgroundDisposed) return;
        pauseInlineCompletion();
        if (mInlineCompletion != null) mInlineCompletion.release();
        mBackgroundDisposed = true;
        mStickyMotion.clear();
        cancelStickyWork(true);
        removeCallbacks(mFoldRunnable);
        if (mStructureWorker != null) { mStructureWorker.close(); mStructureWorker = null; }
        mStickyModel = StickyLinesModel.empty();
        stopCompletionTasks();
        setAnalysisProviders(null, null);
        if (mDiagnosticsWorker != null) mDiagnosticsWorker.close();
    }

    public String[] getClasspathRoots() {
        return (mClasspathRoots == null) ? null : mClasspathRoots.clone();
    }

    public String getClasspathJar() {
        return (mClasspathRoots == null) ? null : mClasspathRoots[0];
    }

    /**
     * 手动打开补全(内置引擎按当前前缀查询; 外部提供器优先)。
     * Open completion manually: the built-in engine queries the
     * current prefix and an external provider takes precedence.
     */
    public void showCompletion() {
        if (mBackgroundDisposed || !mCompletionEnabled) return;
        updateCompletion(true);
    }

    public void closeCompletion() {
        // 弹窗尚未打开时也取消在途查询。
        // In-flight queries are cancelled even before the popup opens.
        mCompletionAsyncGen++;
        cancelCompletionTask(false);
        mCompletionRows = null;
        mJdtCompletionResult = null;
        boolean wasOpen = mCompletionOpen;
        mCompletionOpen = false;
        if (mCompletionPopup != null) mCompletionPopup.dismiss();
        if (!wasOpen) return;
        mCompletionItems.clear();
        mCompletionDetails.clear();
        mCompletionPresentationDetails.clear();
        mCompletionPresentationParams.clear();
        mCompletionOwners.clear();
        mCompletionStaticMembers.clear();
        mCompletionDirectMembers.clear();
        mCompletionKinds.clear();
        mCompletionParams.clear();
        mCompletionUsageKeys.clear();
        mCompletionIndex = 0;
        invalidate();
    }

    /**
     * 光标处的词法 token 类型(-1 表示代码区)。
     * Lexical token type at the caret; -1 means code.
     */
    private int cursorTokenType() {
        int col = Math.min(mCurCol, lineLength(mCurLine));
        LineEntry e = getLineEntry(mCurLine);
        for (int k = 0; k < e.count; k++) {
            JavaHighlighter.Token tk = e.tokens[k];
            if (col >= tk.start && col < tk.end) return tk.type;
        }
        return -1;
    }

    /**
     * 光标是否位于块注释内(行注释不算; 未闭合块注释的末尾也算在内)。
     * Whether the caret is inside a block comment, excluding line
     * comments and counting the end of an unclosed block comment.
     */
    /**
     * 块注释起始行的行首空白(即这条注释所属代码的缩进)。
     * 本行是注释续行时, 新行缩进必须以它为基准: 续行里常有 ` * ` 或对齐空格,
     * 拿本行行首空白当基准就会多一个/多三个空格。
     * 非续行时返回 null(交给 SmartEnter 用本行缩进)。
     * Leading whitespace of the block comment's first line, which is the indentation of the
     * code it belongs to. For a continuation line the new row must be indented from that
     * base, because continuation lines carry ` * ` markers or alignment spaces and using
     * the current row's own whitespace would add one or three extra spaces. Returns null
     * for a non-continuation line, leaving SmartEnter to use the row's own indentation.
     */
    private String commentOwnerIndent(int line, boolean lineStartsInComment) {
        if (!lineStartsInComment) return null;
        int openLine = line;
        while (openLine > 0 && mBlockState[openLine] == RuleHighlighter.STATE_BLOCK_COMMENT) openLine--;
        CharSequence t = mLines.get(openLine);
        int w = 0;
        while (w < t.length() && (t.charAt(w) == ' ' || t.charAt(w) == '\t')) w++;
        return t.subSequence(0, w).toString();
    }

    private boolean cursorInBlockComment() {
        int col = Math.min(mCurCol, lineLength(mCurLine));
        LineEntry e = getLineEntry(mCurLine);
        CharSequence line = mLines.get(mCurLine);
        for (int k = 0; k < e.count; k++) {
            JavaHighlighter.Token tk = e.tokens[k];
            if (tk.type != JavaHighlighter.T_COMMENT && tk.type != JavaHighlighter.T_JAVADOC) {
                continue;
            }
            boolean atEnd = (col == tk.end);
            if (!(col >= tk.start && col < tk.end) && !atEnd) continue;
            if (tk.start + 1 < line.length() && line.charAt(tk.start) == '/'
                    && line.charAt(tk.start + 1) == '/') {
                return false; // 行注释。 / Line comment.
            }
            if (atEnd) {
                // 只有未闭合的块注释才把"末尾"视为内部。
                // Only an unclosed block comment treats its end as inside the comment.
                for (int i = tk.start; i + 1 < tk.end; i++) {
                    if (line.charAt(i) == '*' && line.charAt(i + 1) == '/') return false;
                }
            }
            return true;
        }
        return false;
    }

    private boolean cursorInStringOrChar() {
        int type = cursorTokenType();
        return type == JavaHighlighter.T_STRING || type == JavaHighlighter.T_CHAR;
    }

    /**
     * 当前光标前缀(光标左侧连续标识符)。
     * Current caret prefix, the run of identifier characters to the left of the caret.
     */
    private String computePrefix() {
        CharSequence t = mLines.get(mCurLine);
        int s = Math.min(mCurCol, t.length());
        while (s > 0 && Character.isJavaIdentifierPart(t.charAt(s - 1))) s--;
        return t.subSequence(s, s + (Math.min(mCurCol, t.length()) - s)).toString();
    }

    /**
     * 编辑后的自动触发: 非空标识符前缀弹窗; 光标入字符串/注释则不弹。
     * Automatic trigger after an edit: open the popup for a non-empty
     * identifier prefix, and never inside a string or comment.
     */
    private void maybeAutoComplete() {
        if (!mCompletionEnabled) { closeCompletion(); return; }
        if (mSkipAutoCompleteOnce) {
            // 即使这次编辑结束在字面量或注释里, 也要消耗它的跳过标记。
            // Consume this edit's skip flag even when it ends inside a literal or comment.
            mSkipAutoCompleteOnce = false;
            closeCompletion();
            return;
        }
        int col = Math.min(mCurCol, lineLength(mCurLine));
        LineEntry entry = getLineEntry(mCurLine);
        if (RuleHighlighter.isNonCodeAtCaret(entry.tokens, entry.count, mBlockState[mCurLine], col)) {
            closeCompletion();
            return;
        }
        String prefix = computePrefix();
        // 声明/引用位置交给完整源码上下文判定; 行内 Type+name 猜测会误拦 x > value、yield value。
        // 智能路径在后台判定, 避免输入线程每键额外解析全文。
        // 成员触发判定收敛到核心(支持 标识符/)/]/引号 结尾的接收者, 双点不触发)。
        // Declaration and reference positions are decided from the full source context,
        // because a row-local Type+name guess wrongly rejects x > value and yield value. The
        // smart path decides in the background, keeping the input thread from parsing the
        // whole text on every key. Member triggering is decided in the core class and supports
        // receivers ending with an identifier, ), ] or a quote; a double dot does not trigger.
        boolean afterDot = EcjCompletionCore.isMemberTrigger(mLines.get(mCurLine), col);
        // import/package 语句: 即使还没敲字母(`import |`)也应弹出候选(顶层包名) —— 与 IDEA 一致。
        // 这里的任何异常都不允许冒到输入路径上, 故单独兜底。
        // import and package statements show candidates, the top-level package
        // names, even before a letter is typed, as in IDEA. No exception may
        // escape onto the input path here, so this case has its own safety net.
        boolean inImport = false;
        try {
            inImport = ImportCompletion.contextAt(mLines.get(mCurLine).toString(), col) != null;
        } catch (Throwable ignore) { }
        boolean sqlBoundary = "SQL".equals(mLangSpec.name) && col > 0
                && Character.isWhitespace(mLines.get(mCurLine).charAt(col - 1));
        if (prefix.length() >= 1 || afterDot || inImport || sqlBoundary) {
            if (!mCompletionOpen || !prefix.equals(mCompletionPrefix)
                    || mCompletionLine != mCurLine || mCompletionPopupRevision != mTextRevision
                    || mCompletionPopupGeneration != mCompletionAsyncGen) {
                updateCompletion(false);
            }
        } else {
            closeCompletion();
        }
    }

    /**
     * ECJ 智能补全候选(仅 Java 且开关开启): 作用域/成员候选 + 语言关键字。
     * 解析成功时哪怕候选为空也返回空表(智能模式不并入全文词频, 块外标识符不出现);
     * 仅解析异常/开关关闭/非 Java 时返回 null 表示回退词法。
     * ECJ smart completion candidates, only for Java with the switch on: scope and member
     * candidates plus language keywords. A successful parse returns an empty list even when
     * there are no candidates, because smart mode never merges whole-text word frequency
     * and identifiers outside the block never appear. Only a parse failure, a disabled
     * switch or a non-Java language returns null to fall back to the lexical engine.
     */
    /**
     * ECJ 智能补全候选(仅 Java 且开关开启): 作用域/成员候选 + 关键字。
     * 关键字由核心按上下文追加(仅标识符位置), 视图只做前缀过滤;
     * 解析成功但候选为空返回空表(不并入全文词频); 异常/开关关/非 Java 返回 null 回退词法。
     * ECJ smart completion candidates, only for Java with the switch on: scope and member
     * candidates plus keywords. The core class appends keywords by context, only at identifier
     * positions, and the view only filters by prefix. A successful parse with no candidates
     * returns an empty list and never merges whole-text word frequency; a parse failure, a
     * disabled switch or a non-Java language returns null to fall back to the lexical engine.
     */
    private java.util.List<EcjCompletionCore.Entry> smartItems(String prefix) {
        if (!mSmartCompletion || !"Java".equals(mLangSpec.name)) return null;
        try {
            int off = offsetOf(mCurLine, Math.min(mCurCol, lineLength(mCurLine)));
            java.util.List<EcjCompletionCore.Entry> es =
                    EcjCompletionCore.complete(getText(), off, mCompletionCaseSensitive,
                            mLangSpec.keywords, mCompletionRoots, EcjCompletionCore.Cancel.NEVER,
                            usageSnapshot(), mCompletionFilePath, completionProjectSnapshot(), mCompletionMatchMode);
            return CompletionReuse.filterByPrefix(es, prefix, mCompletionCaseSensitive, mCompletionMatchMode);
        } catch (Throwable ignore) {
            return null;
        }
    }

    /**
     * 智能模式填充: 只用 ECJ 作用域/成员候选 + 关键字, 不并入全文词频
     * (否则块外/别的方法里的标识符会混进弹窗, 违背作用域语义)。
     * 返回 true=已按智能路径填充(可能为空), false=回退词法。
     * Smart-mode fill: only ECJ scope and member candidates plus keywords, never whole-text
     * word frequency, which would mix identifiers from outside the block or from other
     * methods into the popup and break scope semantics. Returns true when the smart path
     * filled the lists, possibly empty, and false to fall back to the lexical path.
     */
    private boolean fillSmartCompletion(String prefix) {
        java.util.List<EcjCompletionCore.Entry> smart = smartItems(prefix);
        if (smart == null) return false;
        fillSmartEntries(smart);
        return true;
    }

    /**
     * 词法模式填充: 全文词频 + 关键字。
     * Lexical-mode fill: whole-text word frequency plus keywords.
     */
    private void fillLexicalCompletion(String prefix, boolean force) {
        if (mCompleter == null) {
            mCompleter = new CodeCompleter(new ArrayList<String>(mLangSpec.keywords));
        }
        if (force || !mCompletionOpen) {
            // 打开时用 token 缓存重建词频索引(O(文档) 但零词法重扫)。
            // On open the word-frequency index is rebuilt from the
            // token cache in O(document) time with no re-lexing.
            mCompleter.clear();
            int n = lineCount();
            int skipEnd = -1;
            if (prefix.length() > 0 && mCurCol > 0
                    && Character.isJavaIdentifierPart(
                            mLines.get(mCurLine).charAt(mCurCol - 1))) {
                // 光标处正在输入的半个词不进候选。
                // The half-typed word at the caret is excluded from the candidates.
                skipEnd = mCurCol;
            }
            for (int i = 0; i < n; i++) {
                LineEntry e = getLineEntry(i);
                mCompleter.addLine(e.tokens, e.count, mLines.get(i),
                        (i == mCurLine) ? skipEnd : -1);
            }
        }
        java.util.List<CodeCompleter.Item> lexical =
                mCompleter.query(prefix, 50, mCompletionCaseSensitive, mCompletionMatchMode);
        JavaCompletionContext javaContext = null;
        if ("Java".equals(mLangSpec.name)) {
            String source = getText();
            int caret = offsetOf(mCurLine, Math.min(mCurCol, lineLength(mCurLine)));
            javaContext = JavaCompletionContext.atLexical(source, caret);
            if (javaContext.place == JavaCompletionContext.Place.NONE
                    || javaContext.place == JavaCompletionContext.Place.NAME) return;
        }
        if (javaContext != null && javaContext.place == JavaCompletionContext.Place.TOP_LEVEL) {
            java.util.Collections.sort(lexical, new java.util.Comparator<CodeCompleter.Item>() {
                @Override public int compare(CodeCompleter.Item a, CodeCompleter.Item b) {
                    if ("import".equals(a.text)) return -1;
                    if ("import".equals(b.text)) return 1;
                    return 0;
                }
            });
        }
        for (CodeCompleter.Item it : lexical) {
            if (javaContext != null && it.keyword && !javaContext.allowsKeyword(it.text)) continue;
            mCompletionItems.add(it.text);
            mCompletionDetails.add("");
            mCompletionKinds.add(Integer.valueOf(-1));
            mCompletionParams.add(null);
            mCompletionUsageKeys.add(null);
        }
    }

    /**
     * 查询并打开/刷新弹窗; force=true 强制重建索引。
     * Query and open or refresh the popup; force=true rebuilds the index.
     */
    private void updateCompletion(boolean force) {
        if (mBackgroundDisposed || !mCompletionEnabled) return;
        String prefix = computePrefix();
        // 外部提供器: 同步(线程由外部实现自行管理)。
        // An external provider runs synchronously; the implementation manages its own threads.
        if (mCompletionProvider != null) {
            mCompletionItems.clear();
            mCompletionDetails.clear();
            mCompletionPresentationDetails.clear();
            mCompletionPresentationParams.clear();
            mCompletionOwners.clear();
            mCompletionStaticMembers.clear();
            mCompletionDirectMembers.clear();
            mCompletionKinds.clear();
            mCompletionParams.clear();
            mCompletionUsageKeys.clear();
            java.util.List<String> ps = mCompletionProvider.complete(prefix, mCurLine, mCurCol);
            if (ps != null) {
                for (String t : ps) {
                    mCompletionItems.add(t);
                    mCompletionDetails.add("");
                    mCompletionKinds.add(Integer.valueOf(-1));
                    mCompletionParams.add(null);
                    mCompletionUsageKeys.add(null);
                }
            } else if (mOfficialJavaCompletion && mSmartCompletion && "Java".equals(mLangSpec.name)) {
                requestAsyncJdtCompletion(prefix);
                return;
            } else if (!fillSmartCompletion(prefix)) {
                fillLexicalCompletion(prefix, force);
            }
            mJdtCompletionResult = null;
            applyCompletionResult(prefix);
            return;
        }
        if (mOfficialJavaCompletion && mSmartCompletion && "Java".equals(mLangSpec.name)) {
            requestAsyncJdtCompletion(prefix);
            return;
        }
        // 智能模式 + 设备端类路径: 后台 resolve+绑定, 代际守卫回填(不阻塞 UI)。
        // Smart mode with an on-device classpath resolves and binds in the
        // background and fills in under a generation guard, never blocking the UI.
        if (mSmartCompletion && "Java".equals(mLangSpec.name) && mCompletionRoots != null) {
            requestAsyncSmartCompletion(prefix);
            return;
        }
        // 其余(词法/无类路径智能): 同步。
        // Everything else, lexical mode or smart mode without a classpath, runs synchronously.
        mCompletionItems.clear();
        mCompletionDetails.clear();
        mCompletionPresentationDetails.clear();
        mCompletionPresentationParams.clear();
        mCompletionOwners.clear();
        mCompletionStaticMembers.clear();
        mCompletionDirectMembers.clear();
        mCompletionKinds.clear();
        mCompletionParams.clear();
        mCompletionUsageKeys.clear();
        if (!fillSmartCompletion(prefix)) {
            fillLexicalCompletion(prefix, force);
        }
        applyCompletionResult(prefix);
    }

    /**
     * 后台计算补全(resolve+绑定), 回填时按代际丢弃过期结果。
     * 纯前缀增长(同一标识符后继续输入)直接过滤上次候选, 不再解析(对齐 IDEA CompletionResultSet)。
     * Compute completion in the background and drop stale results by generation when
     * filling in. Pure prefix growth, typing on inside the same identifier, filters the
     * previous candidates instead of resolving again, matching IDEA's CompletionResultSet.
     */
    private void requestAsyncSmartCompletion(final String prefix) {
        if (mBackgroundDisposed || mAnalysisPaused || mReadOnly) return;
        // 在途的提示不能延迟本次补全请求。
        // A pending hint must not delay the requested completion.
        closeParameterInfo();
        final int line = mCurLine;
        final int col = Math.min(mCurCol, lineLength(mCurLine));
        final String text = getText();
        final int off = offsetOf(line, col);
        final boolean cs = mCompletionCaseSensitive;
        final String matchMode = mCompletionMatchMode;
        final java.util.Collection<String> kws = mLangSpec.keywords;
        final String[] roots = mCompletionRoots;
        final String cpKey = ProjectClasspath.keyOf(roots);
        final java.util.Map<String, Integer> usage = usageSnapshot();
        // 复用也必须顶掉更早的在途查询。
        // Reuse must supersede any older in-flight query too.
        final long gen = ++mCompletionAsyncGen;
        cancelCompletionTask(false);
        final long revision = mTextRevision;
        final long environment = mCompletionEnvironment;
        final String filePath = mCompletionFilePath;
        final ProjectSourceModel.Snapshot project = completionProjectSnapshot();
        java.util.List<EcjCompletionCore.Entry> reused =
                CompletionReuse.reuse(mCompletionSnapshot, text, off, cpKey, cs, prefix, filePath, project, matchMode);
        if (reused != null) {
            fillSmartEntries(reused);
            applyCompletionResult(prefix);
            return;
        }
        java.util.concurrent.ExecutorService executor = completionExecutor();
        if (executor == null) return;
        mCompletionTask = executor.submit(new Runnable() {
            @Override
            public void run() {
                // 队列中已有更新请求: 本任务不做事, 只让最新的那次真正计算。
                // A newer request is already queued, so this task
                // does no work and only the latest one computes.
                if (gen != mCompletionAsyncGen || Thread.currentThread().isInterrupted()) return;
                final java.util.List<EcjCompletionCore.Entry> es =
                        EcjCompletionCore.complete(text, off, cs, kws, roots,
                                new EcjCompletionCore.Cancel() {
                                    @Override public boolean isCancelled() {
                                        return gen != mCompletionAsyncGen
                                                || Thread.currentThread().isInterrupted();
                                    }
                                }, usage, filePath, project, matchMode);
                if (gen != mCompletionAsyncGen || Thread.currentThread().isInterrupted()) return;
                post(new Runnable() {
                    @Override
                    public void run() {
                        if (gen != mCompletionAsyncGen || revision != mTextRevision
                                || environment != mCompletionEnvironment || mAnalysisPaused
                                || mBackgroundDisposed || mReadOnly
                                || line != mCurLine || col != mCurCol || hasSelection()
                                || project != completionProjectSnapshot()
                                || !cpKey.equals(ProjectClasspath.keyOf(mCompletionRoots))) return;
                        mCompletionSnapshot = new CompletionReuse.Snapshot(text, off, cpKey, cs, es,
                                filePath, project, matchMode);
                        fillSmartEntries(CompletionReuse.filterByPrefix(es, prefix, cs, matchMode));
                        applyCompletionResult(prefix);
                    }
                });
            }
        });
    }

    /**
     * 官方候选在采纳之前保留其原始区间与依赖编辑。
     * Official proposals retain their original ranges and dependency edits until accepted.
     */
    private void requestAsyncJdtCompletion(final String prefix) {
        if (mBackgroundDisposed || mAnalysisPaused || mReadOnly) return;
        closeParameterInfo();
        final int line = mCurLine;
        final int col = Math.min(mCurCol, lineLength(mCurLine));
        final String text = getText();
        final int off = offsetOf(line, col);
        final boolean cs = mCompletionCaseSensitive;
        final String[] roots = mCompletionRoots == null ? new String[0] : mCompletionRoots.clone();
        final String cpKey = ProjectClasspath.keyOf(mCompletionRoots);
        final String filePath = mCompletionFilePath;
        final ProjectSourceModel.Snapshot project = completionProjectSnapshot();
        final java.util.Map<String, String> options = com.jide.app.lang.jdt.JdtCompletionSettings.configure(
                EcjOptions.create().getMap(), mCompletionMatchMode);
        options.put(com.jide.app.lang.jdt.JdtCompletionSettings.AUTO_IMPORT_OPTION,
                Boolean.toString(mCompletionAutoImport));
        final long jdkRevision = EcjOptions.projectJdkRevision();
        final long revision = mTextRevision;
        final long environment = mCompletionEnvironment;
        final long gen = ++mCompletionAsyncGen;
        cancelCompletionTask(false);
        java.util.concurrent.ExecutorService executor = completionExecutor();
        if (executor == null) return;
        mCompletionTask = executor.submit(new Runnable() {
            @Override public void run() {
                if (gen != mCompletionAsyncGen || Thread.currentThread().isInterrupted()) return;
                JdtEditorCompletion.Result result;
                try {
                    result = JdtEditorCompletion.complete(text, off, roots, filePath, project, cs,
                            options, new JdtCompletionAdapter.Cancel() {
                                @Override public boolean isCancelled() {
                                    return gen != mCompletionAsyncGen || Thread.currentThread().isInterrupted();
                                }
                            });
                } catch (Exception | LinkageError failure) {
                    reportJdtCompletionFailure(failure);
                    result = null;
                }
                if (gen != mCompletionAsyncGen || Thread.currentThread().isInterrupted()) return;
                final JdtEditorCompletion.Result ready = result;
                post(new Runnable() {
                    @Override public void run() {
                        if (gen != mCompletionAsyncGen || revision != mTextRevision
                                || environment != mCompletionEnvironment || mAnalysisPaused
                                || mBackgroundDisposed || mReadOnly || !mCompletionEnabled
                                || !mOfficialJavaCompletion || !mSmartCompletion || !"Java".equals(mLangSpec.name)
                                || line != mCurLine || col != mCurCol || hasSelection()
                                || project != completionProjectSnapshot()
                                || jdkRevision != EcjOptions.projectJdkRevision()
                                || !cpKey.equals(ProjectClasspath.keyOf(mCompletionRoots))) return;
                        if (ready == null || ready.cancelled) { closeCompletion(); return; }
                        mJdtCompletionProject = project;
                        mJdtCompletionClasspathKey = cpKey;
                        mJdtCompletionJdkRevision = jdkRevision;
                        fillJdtCompletion(ready);
                        applyCompletionResult(prefix);
                    }
                });
            }
        });
    }

    private void reportJdtCompletionFailure(Throwable failure) {
        android.util.Log.e("CodeEditor", "Official JDT completion failed", failure);
    }

    private void fillJdtCompletion(JdtEditorCompletion.Result result) {
        fillSmartEntries(null);
        mJdtCompletionResult = result;
        for (JdtEditorCompletion.Item item : result.items) {
            mCompletionItems.add(item.name);
            mCompletionDetails.add(item.detail);
            mCompletionPresentationDetails.add(item.detail);
            mCompletionPresentationParams.add(item.params);
            mCompletionOwners.add(item.owner);
            mCompletionStaticMembers.add(item.staticMember);
            mCompletionDirectMembers.add(item.directMember);
            mCompletionKinds.add(item.kind);
            mCompletionParams.add(item.params);
            mCompletionUsageKeys.add(null);
        }
    }

    private void insertJdtCompletion(int idx) {
        JdtEditorCompletion.Result result = mJdtCompletionResult;
        if (result == null || idx < 0 || idx >= result.items.size() || mReadOnly || mAnalysisPaused
                || mJdtCompletionProject != completionProjectSnapshot()
                || mJdtCompletionJdkRevision != EcjOptions.projectJdkRevision()
                || !java.util.Objects.equals(mJdtCompletionClasspathKey, ProjectClasspath.keyOf(mCompletionRoots))) {
            closeCompletion();
            return;
        }
        JdtEditorCompletion.Item item = result.items.get(idx);
        String source = getText();
        JdtEditorCompletion.EditPlan plan = item.plan(source);
        if (plan == null) { closeCompletion(); return; }
        String replacement = plan.replacement;
        int caret = plan.caret;
        if (item.kind == EcjCompletionCore.K_KEYWORD) {
            int start = item.proposal.replaceStart, end = item.proposal.replaceEnd;
            String inserted = item.name;
            AutoPair.Skeleton skeleton = null;
            if (AutoPair.isHeadKeyword(item.name)) {
                CharSequence line = mLines.get(mCurLine);
                int whitespace = 0;
                while (whitespace < line.length() && (line.charAt(whitespace) == ' ' || line.charAt(whitespace) == '\t')) whitespace++;
                skeleton = AutoPair.skeleton(item.name,
                        mCodeStyle.visualWidth(line.subSequence(0, whitespace).toString()), mCodeStyle);
            }
            if (skeleton != null) {
                inserted = skeleton.text;
                int relative = 0;
                for (int n = 0; n < skeleton.caretLine; n++) relative = inserted.indexOf('\n', relative) + 1;
                caret = start + relative + skeleton.caretCol;
            } else {
                if (AutoPair.needsTrailingSpace(item.name)) {
                    String suffix = "return".equals(item.name) && returnIsVoidContext() ? ";" : " ";
                    inserted += EditorTextOps.missingSuffix(suffix, source.substring(end));
                }
                caret = start + inserted.length();
            }
            replacement = source.substring(0, start) + inserted + source.substring(end);
        }
        closeCompletion();
        clearComposing();
        mSkipAutoCompleteOnce = true;
        try {
            applyQuickFix(source, replacement, caret);
        } finally {
            mSkipAutoCompleteOnce = false;
        }
    }

    /**
     * 智能候选落地到四个列表(先清空)。
     * Fill the four candidate lists from the smart results after clearing them.
     */
    private void fillSmartEntries(java.util.List<EcjCompletionCore.Entry> es) {
        mJdtCompletionResult = null;
        mCompletionItems.clear();
        mCompletionDetails.clear();
        mCompletionPresentationDetails.clear();
        mCompletionPresentationParams.clear();
        mCompletionOwners.clear();
        mCompletionStaticMembers.clear();
        mCompletionDirectMembers.clear();
        mCompletionKinds.clear();
        mCompletionParams.clear();
        mCompletionUsageKeys.clear();
        if (es == null) return;
        for (EcjCompletionCore.Entry e : es) {
            mCompletionItems.add(e.text);
            mCompletionDetails.add(e.detail == null ? "" : e.detail);
            mCompletionPresentationDetails.add(e.presentationDetail);
            mCompletionPresentationParams.add(e.presentationParams);
            mCompletionOwners.add(memberAnnotation(e));
            mCompletionStaticMembers.add(e.staticMember);
            mCompletionDirectMembers.add(e.directMember);
            mCompletionKinds.add(Integer.valueOf(e.kind));
            mCompletionParams.add(e.params);
            mCompletionUsageKeys.add(e.statisticsKey);
        }
    }

    /**
     * 弹窗结果落地(三个候选列表已填好): 空则关闭, 否则打开/刷新。
     * Apply the popup results with the three candidate lists
     * already filled: close when empty, otherwise open or refresh.
     */
    private void applyCompletionResult(String prefix) {
        if (prefix == null || mCurCol < prefix.length()
                || mCurCol > lineLength(mCurLine)
                || !prefix.contentEquals(mLines.get(mCurLine).subSequence(mCurCol - prefix.length(), mCurCol))) {
            closeCompletion();
            return;
        }
        if (mCompletionItems.isEmpty()) {
            closeCompletion();
            return;
        }
        mCompletionPrefix = prefix;
        mCompletionLine = mCurLine;
        mCompletionStartCol = mCurCol - prefix.length();
        mCompletionIndex = 0;
        mCompletionRows = null;
        mCompletionOpen = true;
        mCompletionPopupRevision = mTextRevision;
        mCompletionPopupGeneration = mCompletionAsyncGen;
        // 两个框不叠: 补全优先(IDEA 亦如此)。
        // The two popups never overlap; completion wins, as in IDEA.
        closeParameterInfo();
        layoutCompletionPopup();
        traceDiag("openComp line=" + mCurLine + " col=" + mCurCol
                + " prefix=" + prefix + " n=" + mCompletionItems.size());
        invalidate();
    }

    private void moveCompletion(int delta) {
        if (mCompletionPopupRevision != mTextRevision
                || mCompletionPopupGeneration != mCompletionAsyncGen) return;
        int n = mCompletionItems.size();
        if (n == 0) return;
        mCompletionIndex = Math.max(0, Math.min(n - 1, mCompletionIndex + delta));
        if (mCompletionPopup != null) mCompletionPopup.select(mCompletionIndex);
    }

    /**
     * 插入第 idx 条候选(替换光标前缀), 一次补全合并为一个撤销点。
     * Insert candidate idx, replacing the caret prefix,
     * with one completion merged into a single undo point.
     */
    private void insertCompletion(int idx) {
        if (!mCompletionOpen || idx < 0 || idx >= mCompletionItems.size()
                || mCompletionPopupRevision != mTextRevision
                || mCompletionPopupGeneration != mCompletionAsyncGen) return;
        if (mCompletionLine != mCurLine || mCompletionStartCol < 0
                || mCurCol < mCompletionStartCol || mCurCol > lineLength(mCurLine)
                || !mCompletionPrefix.contentEquals(mLines.get(mCurLine)
                        .subSequence(mCompletionStartCol, mCurCol))) {
            closeCompletion();
            return;
        }
        if (mJdtCompletionResult != null) {
            insertJdtCompletion(idx);
            return;
        }
        String item = mCompletionItems.get(idx);
        int kind = idx < mCompletionKinds.size() ? mCompletionKinds.get(idx).intValue() : -1;
        String detail = idx < mCompletionDetails.size() ? mCompletionDetails.get(idx) : null;
        String params = (idx < mCompletionParams.size()) ? mCompletionParams.get(idx) : null;
        String usageKey = idx < mCompletionUsageKeys.size() ? mCompletionUsageKeys.get(idx) : null;
        closeCompletion();
        clearComposing();
        int endCol = Math.min(mCurCol, lineLength(mCompletionLine));
        int startCol = mCompletionStartCol;
        // 插入动作本身不再触发弹窗。
        // The insertion itself does not reopen the popup.
        mSkipAutoCompleteOnce = true;
        recordCompletionUsage(usageKey);
        // 语句头关键字(if/while/for/switch/catch/synchronized): 选中即展开成
        // `kw () {` + 缩进好的空体 + 对齐的 `}`, 光标落在 `()` 内。
        // A statement-head keyword (if, while, for, switch, catch,
        // synchronized) expands on selection into `kw () {` plus an indented
        // empty body and an aligned `}`, with the caret inside `()`.
        AutoPair.Skeleton sk = null;
        if ("Java".equals(mLangSpec.name) && AutoPair.isHeadKeyword(item)) {
            CharSequence line = mLines.get(mCompletionLine);
            int w = 0;
            while (w < line.length() && (line.charAt(w) == ' ' || line.charAt(w) == '\t')) w++;
            sk = AutoPair.skeleton(item,
                    mCodeStyle.visualWidth(line.subSequence(0, w).toString()), mCodeStyle);
        }
        if (sk != null) {
            try {
                applyReplace(mCompletionLine, startCol, mCompletionLine, endCol, sk.text,
                        UndoGroup.OTHER);
            } finally {
                // 多行骨架跳过单行的自动补全回调。
                // Multiline skeletons skip the single-line auto-completion callback.
                mSkipAutoCompleteOnce = false;
            }
            if (sk.caretLine == 0) {
                setCursor(mCompletionLine, startCol + sk.caretCol, true);
            } else {
                setCursor(mCompletionLine + sk.caretLine, sk.caretCol, true);
            }
            traceDiag("insComp kw=" + item + " skeleton=1 caretCol=" + mCurCol);
            return;
        }
        if (kind == EcjCompletionCore.K_KEYWORD && AutoPair.needsTrailingSpace(item)) {
            String suffix = " ";
            if ("return".equals(item) && returnIsVoidContext()) suffix = ";";
            suffix = EditorTextOps.missingSuffix(suffix,
                    mLines.get(mCompletionLine).subSequence(endCol, lineLength(mCompletionLine)));
            EditorTextOps.Result kw = EditorTextOps.keywordInsert(item, startCol, suffix);
            applyReplace(mCompletionLine, startCol, mCompletionLine, endCol, kw.text,
                    UndoGroup.OTHER);
            setCursor(EditorTextOps.caretLine(kw, mCompletionLine), kw.caretCol, true);
            traceDiag("insComp keyword=" + item + " suffix=" + suffix);
            return;
        }
        String source = getText();
        EcjCompletionCore.TypeInsertionPlan typePlan = kind == EcjCompletionCore.K_TYPE
                ? EcjCompletionCore.typeInsertionPlan(source, item, detail,
                        offsetOf(mCompletionLine, startCol), mCompletionRoots,
                        completionProjectSnapshot(), mCompletionAutoImport) : null;
        String insertedName = typePlan == null ? item : typePlan.referenceText;
        String callSuffix = (params != null && "void".equals(detail)) ? ";" : "";
        callSuffix = EditorTextOps.missingSuffix(callSuffix,
                mLines.get(mCompletionLine).subSequence(endCol, lineLength(mCompletionLine)));
        EditorTextOps.Result ins = EditorTextOps.completionInsert(insertedName, params, startCol,
                callSuffix, mLines.get(mCompletionLine).subSequence(endCol, lineLength(mCompletionLine)));
        if (typePlan != null && typePlan.importOffset >= 0) {
            int start = offsetOf(mCompletionLine, startCol);
            int end = offsetOf(mCompletionLine, endCol);
            String replacement = source.substring(0, start) + ins.text + source.substring(end);
            int caret = start - startCol + ins.caretCol;
            int importOffset = typePlan.importOffset;
            // 计划里的偏移基于原始源码, 第二次编辑必须与之一致。
            // The plan uses offsets in the original source,
            // so the second edit must stay aligned with them.
            int shiftedImport = importOffset <= start ? importOffset
                    : importOffset + ins.text.length() - (end - start);
            replacement = replacement.substring(0, shiftedImport) + typePlan.importText
                    + replacement.substring(shiftedImport);
            if (shiftedImport <= caret) caret += typePlan.importText.length();
            try {
                // 一次原子编辑, 一个撤销点。
                // One atomic edit and one undo point.
                applyQuickFix(source, replacement, caret);
            } finally {
                // 多行编辑可能跳过 maybeAutoComplete, 不要连下一次按键也抑制掉。
                // A multiline edit may skip maybeAutoComplete;
                // do not suppress the next keystroke as well.
                mSkipAutoCompleteOnce = false;
            }
            return;
        }
        applyReplace(mCompletionLine, startCol, mCompletionLine, endCol, ins.text,
                UndoGroup.OTHER);
        // 有参方法光标落在括号中间; 无参方法落在 ')' 之后。
        // For a method with parameters the caret lands
        // between the parentheses, otherwise after ')'.
        setCursor(EditorTextOps.caretLine(ins, mCompletionLine), ins.caretCol, true);
        traceDiag("insComp item=" + item + " params=" + params
                + " ins=" + ins.text + " caretLine=" + mCurLine + " caretCol=" + mCurCol);
    }

    /**
     * 只有外层可执行结构允许裸 return 时才补上分号。
     * Add a return semicolon only when its enclosing executable allows a bare return.
     */
    private boolean returnIsVoidContext() {
        int cursor = offsetOf(mCompletionLine, Math.min(mCurCol, lineLength(mCompletionLine)));
        return JavaReturnContext.allowsBareReturn(getText(), cursor);
    }

    /**
     * 按当前光标及其不可变显示行定位原生查找。
     * Position the native lookup from the current caret and its immutable display rows.
     */
    private void layoutCompletionPopup() {
        if (!mCompletionOpen) return;
        if (mAnalysisPaused || mAnalysisDetached || mBackgroundDisposed || mReadOnly
                || mCompletionItems.isEmpty()) { closeCompletion(); return; }
        int col = Math.min(mCurCol, lineLength(mCurLine));
        float caretTop = mPaddingTop + caretRow() * mLineHeight - scrollYPosition();
        if (caretTop + mLineHeight <= mTopOverlayHeight || caretTop >= getHeight()) {
            closeCompletion();
            return;
        }
        // 滚动/布局变化不能让在途结果归属于新的文本修订。
        // Scrolling and layout cannot make a pending result belong to the new text revision.
        if (mCompletionPopupRevision != mTextRevision
                || mCompletionPopupGeneration != mCompletionAsyncGen) return;
        if (mCompletionPopup == null) {
            mCompletionPopup = new CompletionPopupWindow(getContext(), new CompletionPopupWindow.Listener() {
                @Override public void interacting() { pauseInlineCompletion(); }
                @Override public void choose(int position) {
                    if (mCompletionOpen && mCompletionPopupRevision == mTextRevision
                            && mCompletionPopupGeneration == mCompletionAsyncGen
                            && !mAnalysisPaused && !mAnalysisDetached && !mBackgroundDisposed && !mReadOnly)
                        insertCompletion(position);
                }
                @Override public void dismissed() { if (mCompletionOpen) closeCompletion(); }
            });
        }
        if (mCompletionRows == null) {
            ArrayList<CompletionPresentation.Row> rows = new ArrayList<CompletionPresentation.Row>();
            for (int i = 0; i < mCompletionItems.size(); i++) {
                rows.add(new CompletionPresentation.Row(mCompletionItems.get(i),
                        i < mCompletionDetails.size() ? mCompletionDetails.get(i) : "",
                        i < mCompletionParams.size() ? mCompletionParams.get(i) : null,
                        i < mCompletionKinds.size() ? mCompletionKinds.get(i) : EcjCompletionCore.K_VAR,
                        i < mCompletionOwners.size() ? mCompletionOwners.get(i) : "",
                        i < mCompletionStaticMembers.size() && mCompletionStaticMembers.get(i),
                        i < mCompletionDirectMembers.size() && mCompletionDirectMembers.get(i),
                        i < mCompletionPresentationDetails.size() ? mCompletionPresentationDetails.get(i) : null,
                        i < mCompletionPresentationParams.size() ? mCompletionPresentationParams.get(i) : null));
            }
            mCompletionRows = rows;
        }
        float caretX = mPaddingLeft + mGutterWidth + mTextLeftGap
                + textColToVisualCol(mCurLine, col) * mCharWidth - scrollXPosition();
        mCompletionPopup.show(this, mCompletionRows, mCompletionIndex, mCompletionPrefix,
                mCompletionCaseSensitive, mCompletionFixedWidth, mThemeKind == EditorTheme.THEME_DARK, mTheme,
                caretX, Math.max(mTopOverlayHeight, caretTop), caretTop + mLineHeight);
        if (!mCompletionPopup.isShowing()) closeCompletion();
    }

    /**
     * 滚动条可见带宽(dp)。
     * Visible scrollbar width in dp.
     */
    private static final float SCROLLBAR_BAND_DP = 10f;
    /**
     * 命中容差(dp)：扩大右缘触摸区域至28dp，可见条带仍为10dp。
     * Hit tolerance in dp: the right-edge touch target
     * grows to 28dp while the visible band stays 10dp.
     */
    private static final float SCROLLBAR_HIT_PAD_DP = 9f;

    /**
     * 滚动条命中区宽度(px): 与可见条带同源(同一常量), 避免命中与绘制各写一份再漂移。
     * Scrollbar hit-area width in px, taken from the same constant as
     * the visible band so hit testing and drawing cannot drift apart.
     */
    private float scrollBarHitWidth() {
        float density = getResources().getDisplayMetrics().density;
        return Math.max(SCROLLBAR_BAND_DP + 2 * SCROLLBAR_HIT_PAD_DP, 16f) * density;
    }

    private boolean scrollBarHitTest(float x) {
        if (!scrollBarVisible()) return false;
        return x >= getWidth() - scrollBarHitWidth();
    }

    private boolean scrollBarVisible() {
        float contentH = mPaddingTop + inlineVisualRowCount() * mLineHeight + mPaddingBottom
                + mKeyboardInset;
        return (mTopOverlayHeight > 0 ? mMaxScrollY > minScrollY() : contentH > getHeight())
                && scrollBarTrackTop() < getHeight();
    }

    private float scrollBarTrackTop() {
        // 固定行动画期间轨道保持不动, 只跟随面板边缘。
        // The track stays fixed during sticky-row animation and follows only the panel edge.
        return Math.min(getHeight(), mTopOverlayHeight);
    }

    /**
     * 拖动滚动条: 手指作为滑块中心, 按比例映射到滚动位置。
     * Drag the scrollbar: the finger becomes the thumb center
     * and maps proportionally onto the scroll position.
     */
    private void dragScrollBarTo(float y) {
        float trackTop = scrollBarTrackTop();
        float trackH = Math.max(0f, getHeight() - trackTop);
        if (trackH <= 0f) return;
        float density = getResources().getDisplayMetrics().density;
        float thumbH = Math.min(56 * density, trackH);
        float range = Math.max(1f, (float) mMaxScrollY - minScrollY());
        float frac = (y - trackTop - thumbH / 2f) / Math.max(1f, trackH - thumbH);
        frac = Math.max(0f, Math.min(1f, frac));
        scrollToFromGesture(getScrollX(), minScrollY() + Math.round(frac * range));
        invalidate();
    }

    /**
     * 右侧竖向滚动条(仅滚动/拖动中及停止后短暂淡出期显示)。
     * Vertical scrollbar on the right, shown while scrolling
     * or dragging and during a brief fade after it stops.
     */
    private void drawScrollBar(Canvas canvas) {
        if (!scrollBarVisible()) return;
        int viewH = getHeight();
        float trackTop = scrollBarTrackTop();
        float trackH = viewH - trackTop;
        boolean scrolling = mScrollBarDrag || !mScroller.isFinished();
        long now = SystemClock.uptimeMillis();
        if (mLastScrollY != scrollYPosition()) {
            mLastScrollY = scrollYPosition();
            // 滚动停止后再显示 1.2s。
            // Stays visible for 1.2s after scrolling stops.
            mScrollBarShowUntil = now + 1200;
        }
        int alpha = 255;
        if (!scrolling) {
            if (now >= mScrollBarShowUntil) return;
            alpha = (int) (255 * Math.min(1f, (mScrollBarShowUntil - now) / 300f));
            if (alpha <= 0) return;
            // 淡出期持续重绘, 到点自动停止。
            // Keeps redrawing through the fade and stops at the deadline.
            postInvalidateDelayed(50);
        }
        float density = getResources().getDisplayMetrics().density;
        canvas.save();
        canvas.translate(scrollXPosition(), 0);
        // 固定高度滑块(拖动条, 无圆角): 列背景与滑块同宽, 右缘贴屏幕边, 无间距。
        // Fixed-height thumb, a drag bar without rounded corners: the column background
        // matches the thumb width, touches the screen edge and leaves no gap.
        float bw = SCROLLBAR_BAND_DP * density;
        float x = getWidth() - bw;
        // 列背景: 半透明灰, 整列贴屏幕右缘。
        // Column background: translucent grey, flush with the right screen edge.
        mScrollBarPaint.setColor(withAlpha(0x22000000, alpha));
        canvas.drawRect(x, scrollYPosition() + trackTop, getWidth(), scrollYPosition() + viewH, mScrollBarPaint);
        // 深色普通滑块用浅灰; 浅色的普通和拖动滑块提高亮度。
        // On dark backgrounds the idle thumb uses light grey; on light
        // backgrounds both idle and dragging thumbs are brightened.
        float thumbH = Math.min(56 * density, trackH);
        float range = Math.max(1f, (float) mMaxScrollY - minScrollY());
        float frac = Math.max(0f, Math.min(1f, (scrollYPosition() - (float) minScrollY()) / range));
        float ty = trackTop + frac * (trackH - thumbH);
        boolean dark = mThemeKind == EditorTheme.THEME_DARK;
        int thumbColor = mScrollBarDrag ? (dark ? 0xFF2675BF : 0xFF4B8BF5)
                : (dark ? 0xB39AA0A6 : 0xB38A8F98);
        mScrollBarPaint.setColor(withAlpha(thumbColor, alpha));
        canvas.drawRect(x, scrollYPosition() + ty, getWidth(), scrollYPosition() + ty + thumbH,
                mScrollBarPaint);
        canvas.restore();
    }

    /**
     * 颜色整体透明度缩放(alpha 0-255)。
     * Overall color alpha scale from 0 to 255.
     */
    private static int withAlpha(int argb, int alpha) {
        int a = ((argb >>> 24) * alpha) / 255;
        return (a << 24) | (argb & 0x00FFFFFF);
    }

    private String signaturePrefix(EcjCompletionCore.Entry e) {
        if (e.kind == EcjCompletionCore.K_TYPE) return "";
        CompletionPresentation.Row row = mParamInfoPresentations.get(e);
        String type = row == null ? (e.detail == null ? "" : e.detail) : row.type;
        return (e.staticMember ? "static " : "") + (type.length() == 0 ? "" : type + " ");
    }

    private static String memberAnnotation(EcjCompletionCore.Entry e) {
        return e.owner == null ? "" : e.owner;
    }

    /**
     * 全文重走高亮(语言/配色变更时): 重建块注释状态并清空 token 缓存。
     * Re-highlight the whole text on a language or color change:
     * rebuild block-comment state and clear the token cache.
     */
    private void rehighlight() {
        closeCompletion();
        mBlockGuideRanges.clear();
        mBlockGuideIndex = null;
        int n = lineCount();
        mBlockState = new byte[Math.max(1, n)];
        mTokenCache.clear();
        byte carry = 0;
        for (int i = 0; i < n; i++) {
            byte end = (byte) computeLine(i, carry, false).endState;
            carry = end;
            if (i + 1 < n) mBlockState[i + 1] = end;
        }
        updateBracketMatch();
        if (mBlockGuidesEnabled || mFoldingEnabled) {
            removeCallbacks(mFoldRunnable);
            postDelayed(mFoldRunnable, 300);
        }
        invalidate();
    }

    public void showKeyboard() {
        if (getWindowToken() == null) return;
        InputMethodManager imm = (InputMethodManager) getContext()
                .getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm == null) return;
        try {
            // flag 0: 强制显示; SHOW_IMPLICIT 会被部分输入法忽略。
            // Flag 0 forces the soft keyboard to show; some input methods ignore SHOW_IMPLICIT.
            imm.showSoftInput(this, 0);
        } catch (Throwable ignore) { }
    }

    public void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getContext()
                .getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null && getWindowToken() != null) {
            imm.hideSoftInputFromWindow(getWindowToken(), 0);
        }
    }

    // 模型辅助。
    // Model helpers.
    private int lineCount() { return mLines.size(); }

    private int lineLength(int line) { return mLines.get(line).length(); }

    private int offsetOf(int line, int col) { return mLineStart[line] + col; }

    private int lineOf(int off) {
        int lo = 0, hi = mLineStart.length - 1, ans = 0;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (mLineStart[mid] <= off) { ans = mid; lo = mid + 1; }
            else hi = mid - 1;
        }
        return ans;
    }

    private int cursorAbs() { return offsetOf(mCurLine, mCurCol); }

    private int selStartAbs() {
        int a = offsetOf(mAnchorLine, mAnchorCol);
        int b = offsetOf(mCurLine, mCurCol);
        return Math.min(a, b);
    }

    private int selEndAbs() {
        int a = offsetOf(mAnchorLine, mAnchorCol);
        int b = offsetOf(mCurLine, mCurCol);
        return Math.max(a, b);
    }

    /**
     * 选区归一化：返回 {起始行, 起始列, 结束行, 结束列}。
     * Normalize the selection and return {start line, start column, end line, end column}.
     */
    private int[] sortedSelection() {
        return SelectionModel.normalize(mCurLine, mCurCol, mAnchorLine, mAnchorCol);
    }

    private void rebuildLineStarts() {
        mTextSnapshot = null;
        int n = lineCount();
        if (mLineStart == null || mLineStart.length != n) mLineStart = new int[n];
        int off = 0;
        for (int i = 0; i < n; i++) {
            mLineStart[i] = off;
            off += mLines.get(i).length() + 1;
        }
        mTotalLength = n == 0 ? 0 : off - 1;
    }

    /**
     * 取绝对区间 [start, end) 的文本（含换行拼接）。
     * 偏移模型给每行分配 len+1 个偏移：多出的 1 是隐式换行槽。
     * 光标停在行首(上一行换行槽)或行尾换行槽时，end-1 会落在换行槽上，
     * 必须钳制列范围并补出 '\n'，否则越界。
     * Text of the absolute range [start, end), joining lines with newlines. The offset model gives
     * each line len+1 offsets, the extra one being an implicit newline slot. With the caret at a
     * line start, the previous line's newline slot, or at a trailing newline slot, end-1 lands on
     * a newline slot, so the column range must be clamped and the '\n' appended to stay in bounds.
     */
    private String getTextRange(int start, int end) {
        if (end <= start) return "";
        int sl = lineOf(start);
        int sc = Math.min(start - mLineStart[sl], mLines.get(sl).length());
        int el = lineOf(end - 1);
        int lenEl = mLines.get(el).length();
        int ecRaw = (end - 1) - mLineStart[el] + 1;
        int ec = Math.min(ecRaw, lenEl);
        // 区间末尾含隐式换行符。
        // The range ends with an implicit newline.
        boolean tailNewline = (ecRaw > lenEl);
        StringBuilder sb = new StringBuilder(end - start + 16);
        if (sl == el) {
            sb.append(mLines.get(sl), sc, ec);
            if (tailNewline) sb.append('\n');
        } else {
            sb.append(mLines.get(sl), sc, mLines.get(sl).length()).append('\n');
            for (int i = sl + 1; i < el; i++) sb.append(mLines.get(i)).append('\n');
            sb.append(mLines.get(el), 0, ec);
            if (tailNewline) sb.append('\n');
        }
        return sb.toString();
    }

    // 编辑引擎。
    // Edit engine.
    /**
     * 把 [sl,sc) ~ [el,ec) 的行列区间替换为 text（可含 \n）。
     * 完成后光标停在插入文本末尾，选区折叠。
     * Replace the line and column range [sl,sc) to [el,ec) with text, which may contain \n.
     * Afterwards the caret sits at the end of the inserted text and the selection is collapsed.
     */
    private void applyReplace(int sl, int sc, int el, int ec, String text, int undoKind) {
        if (mReadOnly) return;
        if (sl > el || (sl == el && sc > ec)) return;
        String normalized = text.replace("\r\n", "\n");
        if (sameReplacement(sl, sc, el, ec, normalized)) {
            mSkipAutoCompleteOnce = false;
            if (mCurLine != el || mCurCol != ec || mAnchorLine != el || mAnchorCol != ec) {
                setCursorRaw(el, ec);
                mGoalCol = -1;
                reanchorFoldEndCaret();
                updateBracketMatch();
                ensureCursorVisible();
                invalidate();
                notifyIME();
                notifyListener();
                updateParameterInfo();
            }
            return;
        }
        mInlineComposingRevision = -1;
        pauseInlineCompletion();
        final boolean hadCompletion = mCompletionOpen;
        invalidateCompletionForTextChange();
        if (mStructureWorker != null) mStructureWorker.cancel();
        final long editedRevision = mTextRevision;
        invalidateDiagnosticsForTextChange();
        // 折叠末尾虚拟光标处编辑: 就地编辑, 一律不展开折叠。落点都看得见 —— 打字就成了
        // `}` 之后的尾段(显示在 {...} 右侧), 回车则换到块后的新行; 编辑完由
        // reanchorFoldEndCaret() 重新锚定光标状态。
        // Editing at the virtual end-of-fold caret edits in place and never expands
        // the fold, because every landing point is visible: typing continues the
        // tail after `}` shown right of {...}, while Enter opens a new line after
        // the block. reanchorFoldEndCaret() re-anchors the caret state afterwards.
        maybePushUndo(undoKind);
        String[] ins = normalized.indexOf('\n') < 0
                ? new String[] { normalized } : normalized.split("\n", -1);
        mMethodUsages = MethodUsage.rebase(mMethodUsages, mLineStart[sl] + sc,
                mLineStart[el] + ec, normalized,
                sl == el ? mLines.get(sl) : null, mLineStart[sl]);
        mUnusedMembers = MethodUsage.rebase(mUnusedMembers, mLineStart[sl] + sc,
                mLineStart[el] + ec, normalized,
                sl == el ? mLines.get(sl) : null, mLineStart[sl]);
        rebaseStickySource(mLineStart[sl] + sc, mLineStart[el] + ec,
                normalized);
        // 在新的绑定快照算出之前, 保留未受影响的语义区间。
        // Keep unaffected semantic ranges while the new binding snapshot is computed.
        mSyntaxByLine = SyntaxHighlightModel.rebaseLines(mSyntaxByLine, mLines,
                sl, sc, el, ec, ins, mBlockState[sl]);
        int oldSpan = el - sl + 1;
        int newSpan = ins.length;
        boolean maxInOldRange = (mMaxVisualLine >= sl && mMaxVisualLine <= el);
        spliceTokenCache(sl, oldSpan, newSpan);

        if (newSpan == 1) {
            StringBuilder nb = new StringBuilder(sc + ins[0].length()
                    + (mLines.get(el).length() - ec) + 1);
            nb.append(mLines.get(sl), 0, sc).append(ins[0])
              .append(mLines.get(el), ec, mLines.get(el).length());
            mLines.set(sl, nb);
            if (el > sl) mLines.subList(sl + 1, el + 1).clear();
            spliceBlockState(sl, oldSpan, 1);
            setCursorRaw(sl, sc + ins[0].length());
        } else {
            StringBuilder nbFirst = new StringBuilder(sc + ins[0].length() + 1);
            nbFirst.append(mLines.get(sl), 0, sc).append(ins[0]);
            StringBuilder nbLast = new StringBuilder(ins[ins.length - 1].length()
                    + (mLines.get(el).length() - ec) + 1);
            nbLast.append(ins[ins.length - 1])
                  .append(mLines.get(el), ec, mLines.get(el).length());
            mLines.set(sl, nbFirst);
            for (int k = el; k > sl; k--) mLines.remove(k);
            for (int k = 1; k <= ins.length - 2; k++) mLines.add(sl + k, new StringBuilder(ins[k]));
            mLines.add(sl + ins.length - 1, nbLast);
            spliceBlockState(sl, oldSpan, newSpan);
            setCursorRaw(sl + ins.length - 1, ins[ins.length - 1].length());
        }

        if (oldSpan == 1 && newSpan == 1) {
            mTextSnapshot = null;
            int delta = ins[0].length() - (ec - sc);
            mTotalLength += delta;
            if (delta != 0) for (int i = sl + 1; i < mLineStart.length; i++) mLineStart[i] += delta;
        } else {
            rebuildLineStarts();
        }
        setMethodUsages(mMethodUsages);
        setUnusedMembers(mUnusedMembers);

        // 最大行宽维护（避免每键全量重扫）。
        // Maintaining the maximum row width avoids a full rescan on every key.
        if (maxInOldRange) {
            int wMax = -1, wLine = -1;
            for (int i = sl; i < sl + newSpan; i++) {
                int w = lineVisualWidth(i);
                if (w > wMax) { wMax = w; wLine = i; }
            }
            if (wMax >= mMaxVisualWidth) {
                mMaxVisualWidth = wMax;
                mMaxVisualLine = wLine;
            } else {
                rescanMax();
            }
        } else {
            if (mMaxVisualLine >= sl + oldSpan) mMaxVisualLine += (newSpan - oldSpan);
            for (int i = sl; i < sl + newSpan; i++) {
                int w = lineVisualWidth(i);
                if (w > mMaxVisualWidth) { mMaxVisualWidth = w; mMaxVisualLine = i; }
            }
        }

        mGoalCol = -1;   // 文本变了: 目标列重置。 / The text changed, so the goal column resets.
        rebaseBlockGuides(sl, oldSpan, newSpan);
        onEditAfter(sl, newSpan);
        // 光标若还在折叠块的隐藏行上(尾段里就地编辑过), 保持虚拟显示。
        // A caret still on a hidden line of a fold, after an in-place edit in the tail, keeps its virtual display.
        reanchorFoldEndCaret();
        updateBracketMatch();
        // 保留查询内容, 绝不保留旧源码里的偏移。
        // Preserve the query, never retain offsets from the old source.
        resetSearchMatches();
        // "逻辑行 ↔ 可见行"映射与折叠开关无关: 关掉折叠后它依然是绘制/命中/光标行号用的映射,
        // 行数一变就必须同步重建。放进 `if (mFoldingEnabled)` 就会在关折叠时出问题:
        // 全选删除 -> 映射仍是旧长度, lineOfRow 返回已不存在的行号 -> mLines.get(越界) 崩溃;
        // 单行回车 -> 新行没有映射(rowOf = -1) -> 新行不绘制、caretRow = -1 -> 看起来"换行无效、光标丢失"。
        // The logical-line to visible-row mapping is independent of the fold switch and still
        // drives drawing, hit testing and caret rows when folding is off, so it must be
        // rebuilt whenever the line count changes. Guarding it with `if (mFoldingEnabled)`
        // breaks with folding off: after a select-all delete the mapping keeps the old
        // length, lineOfRow returns a line that no longer exists and mLines.get throws; after
        // a single Enter the new line has no mapping, so rowOf = -1 and the row is neither
        // drawn nor found, and caretRow = -1 makes the line break look lost with the caret.
        mFolds.rebuild(lineCount());
        updateScrollRange();
        // 文本变化就地更新, 不发生隐藏/显示切换。
        // Text changes update in place, without a hide/show cycle.
        mStickyMotion.snap(stickyLayout(scrollYPosition()));
        // 用新的折叠行映射配合重定基准的固定行区间。
        // Use the new folded-row map with the rebased sticky ranges.
        ensureCursorVisible();
        if (mFoldingEnabled || mBlockGuidesEnabled) {
            removeCallbacks(mFoldRunnable);
            // 只有"区间重算"需要防抖(它要扫全文)。
            // Only the range recomputation needs a debounce, because it scans the whole text.
            postDelayed(mFoldRunnable, 300);
        }
        // 补全自动触发: 仅"插入单行文本"时触发(删除/粘贴多行不触发);
        // 弹窗已开时任何编辑都走一次刷新(保留退格实时过滤)。
        // Completion triggers automatically only when single-line text is
        // inserted, not on deletion or multi-line pastes. While the popup is
        // open every edit refreshes it, so backspace keeps filtering live.
        invalidate();
        notifyIME();
        notifyListener();
        // 提交补全/诊断请求之前先发布工作副本。
        // Publish working copies before submitting completion or diagnostic requests.
        notifyTextChanged();
        // 监听器可能同步地再应用一次编辑(例如 SQL 草稿纠错)。
        // A listener may synchronously apply another edit, for example a SQL draft correction.
        if (editedRevision != mTextRevision) return;
        if (hadCompletion || (text.length() > 0 && text.indexOf('\n') < 0)) maybeAutoComplete();
        updateParameterInfo();
        scheduleDiagnostics();
    }

    private boolean sameReplacement(int sl, int sc, int el, int ec, String text) {
        if (mLineStart[el] + ec - (mLineStart[sl] + sc) != text.length()) return false;
        int offset = 0;
        for (int line = sl; line <= el; line++) {
            CharSequence current = mLines.get(line);
            int start = line == sl ? sc : 0;
            int end = line == el ? ec : current.length();
            for (int col = start; col < end; col++) {
                if (current.charAt(col) != text.charAt(offset++)) return false;
            }
            if (line < el && text.charAt(offset++) != '\n') return false;
        }
        return true;
    }

    private void setCursorRaw(int line, int col) {
        cancelPendingCaretCenter();
        mFoldEndCaret = false;
        mFoldEndCaretLine = -1;
        mCurLine = line;
        mCurCol = col;
        mAnchorLine = line;
        mAnchorCol = col;
    }

    /**
     * 高亮缓存随行数组同步手术: 被删行丢弃, 其后行索引整体平移(对齐 IDEA 用标记跟随编辑)。
     * 平移后再由 onEditAfter 只失效状态/内容真正变化的区间, 其余行 token 继续复用。
     * The highlight caches are edited together with the line array: deleted
     * rows are dropped and later row indices shift, following edits with
     * markers as IDEA does. onEditAfter then invalidates only the ranges whose
     * state or content actually changed, reusing the tokens of every other row.
     */
    private void spliceTokenCache(int start, int removeCount, int insertCount) {
        int delta = insertCount - removeCount;
        if (delta == 0) {
            for (int line = start; line < start + removeCount; line++) mTokenCache.delete(line);
            return;
        }
        int size = mTokenCache.size();
        if (size == 0) return;
        SparseArray<LineEntry> na = new SparseArray<LineEntry>(size);
        for (int k = 0; k < size; k++) {
            int line = mTokenCache.keyAt(k);
            LineEntry e = mTokenCache.valueAt(k);
            int nl = IncrementalLex.remapLine(line, start, removeCount, insertCount);
            if (nl >= 0) na.put(nl, e);
        }
        mTokenCache.clear();
        for (int k = 0; k < na.size(); k++) mTokenCache.put(na.keyAt(k), na.valueAt(k));
    }

    /**
     * 块注释状态数组与行数组同步手术。
     * Edit the block-comment state array together with the line array.
     */
    private void spliceBlockState(int start, int removeCount, int insertCount) {
        if (removeCount == insertCount) return;
        if (mBlockState == null) mBlockState = new byte[1];
        byte[] na = new byte[mBlockState.length - removeCount + insertCount];
        System.arraycopy(mBlockState, 0, na, 0, Math.min(start, na.length));
        // 保留被替换首行的"进入状态": 该行前缀未变, 进入它的块注释状态不变。
        // Keep the entering state of the first replaced row: its prefix is
        // unchanged, so the block-comment state entering it is unchanged too.
        if (start < mBlockState.length && start < na.length) {
            na[start] = mBlockState[start];
        }
        int srcFrom = start + removeCount;
        if (srcFrom < mBlockState.length) {
            int copy = mBlockState.length - srcFrom;
            System.arraycopy(mBlockState, srcFrom, na, start + insertCount, copy);
        }
        mBlockState = na;
    }

    /**
     * 编辑后的高亮状态级联：
     * 第一遍强制重算整个被替换区间（覆盖新插入行），
     * 第二遍从区间末尾向后传播直到块注释状态收敛。
     * Highlight state cascade after an edit: the first pass recomputes the
     * whole replaced range, covering the newly inserted rows, and the second
     * propagates from the range end until the block-comment state converges.
     */
    private void onEditAfter(int firstLine, int spanLines) {
        int n = lineCount();
        if (firstLine >= n) { mTokenCache.clear(); return; }
        // 状态传播与"失效到哪一行"收敛到 IncrementalLex(纯逻辑, 断言锁定)。
        // State propagation and the invalidation boundary live in
        // IncrementalLex, the pure logic class covered by assertions.
        int invalidateEnd = IncrementalLex.propagateStates(mBlockState, n, firstLine, spanLines,
                new IncrementalLex.StateScan() {
                    @Override public int endState(int line, int state) {
                        return computeLine(line, state, false).endState;
                    }
                });
        // 这些后缀行被扫描, 只因为它们进入的上下文变了。
        // 特别是删除文本块起始符时, 必须去掉旧的字符串覆盖层。
        // These suffix rows are scanned only because their entering context changed. In
        // particular, deleting a text-block opener must remove the old string overlays.
        mSyntaxByLine = SyntaxHighlightModel.discardLines(mSyntaxByLine,
                firstLine + spanLines, invalidateEnd);
        // 只失效 [firstLine, invalidateEnd): 收敛点之后的行内容与进入状态都没变, token 继续复用。
        // Only [firstLine, invalidateEnd) is invalidated: rows after the convergence
        // point keep their content and entering state, so their tokens are reused.
        if (invalidateEnd - firstLine <= 16) {
            for (int line = firstLine; line < invalidateEnd; line++) mTokenCache.delete(line);
        } else {
            for (int k = mTokenCache.size() - 1; k >= 0; k--) {
                int line = mTokenCache.keyAt(k);
                if (line >= firstLine && line < invalidateEnd) mTokenCache.removeAt(k);
            }
        }
    }

    /**
     * 全文重建：行偏移、块注释状态、最大行宽、行号栏。
     * Rebuild everything: line offsets, block-comment state, maximum row width and the gutter.
     */
    private void rebuildAll() {
        invalidateStickySource();
        rebuildLineStarts();
        mBlockState = new byte[Math.max(1, lineCount())];
        mTokenCache.clear();
        int n = lineCount();
        byte carry = 0;
        for (int i = 0; i < n; i++) {
            byte end = (byte) computeLine(i, carry, false).endState;
            carry = end;
            if (i + 1 < n) mBlockState[i + 1] = end;
        }
        rescanMax();
        updateGutter();
        updateScrollRange();
        updateBracketMatch();
        // 同上: 映射同步与折叠开关无关; recomputeFolds() 内部已含 rebuild。
        // As above, the mapping edit is independent of the fold
        // switch, and recomputeFolds() already rebuilds internally.
        if (mFoldingEnabled || mBlockGuidesEnabled) recomputeFolds();
        else mFolds.rebuild(lineCount());
        scheduleStickyAnalysis();
        invalidate();
    }

    private void rescanMax() {
        int wMax = 0, wLine = 0;
        for (int i = 0; i < lineCount(); i++) {
            int w = lineVisualWidth(i);
            if (w > wMax) { wMax = w; wLine = i; }
        }
        mMaxVisualWidth = wMax;
        mMaxVisualLine = wLine;
    }

    private LineEntry computeLine(int line, int startState, boolean cache) {
        LineEntry e = cache ? mTokenCache.get(line) : null;
        if (e != null) return e;
        JavaHighlighter.Token[] buf = (e != null) ? e.tokens : null;
        JavaHighlighter.LineTokens lt =
                RuleHighlighter.highlightState(mLines.get(line), startState, buf, mLangSpec);
        if (e == null) e = new LineEntry();
        e.tokens = lt.tokens;
        e.count = lt.count;
        e.endState = lt.endState;
        if (cache) {
            if (mTokenCache.size() >= MAX_TOKEN_CACHE && mTokenCache.get(line) == null) {
                mTokenCache.clear();
            }
            mTokenCache.put(line, e);
        }
        return e;
    }

    private LineEntry getLineEntry(int line) {
        return computeLine(line, mBlockState[line], true);
    }

    // 度量。
    // Metrics.
    /**
     * 参数提示的排版独立于原生补全行。
     * Parameter-info typography remains independent of native completion rows.
     */
    private void applyPopupTextSizes() {
        float sd = getResources().getDisplayMetrics().scaledDensity;
        mSignatureNamePaint.setTextSize(CompletionPopupGeometry.textSizePx(false, mTextSize, sd));
        mSignatureParamPaint.set(mSignatureNamePaint);
        mParamInfoCurrentPaint.setTextSize(mSignatureNamePaint.getTextSize());
    }

    private void updateMetrics() {
        if (!mStickyZoomUpdating) mStickyMotion.clear();
        mTextPaint.setTextSize(mTextSize);
        mCellMeasurePaint.set(mTextPaint);
        mCellMeasurePaint.setFakeBoldText(false);
        mCellMeasurePaint.setTextSkewX(0f);
        Paint.FontMetrics fm = mTextPaint.getFontMetrics();
        // 即使开着 linear/subpixel 标志, measureText() 也会向上取整。
        // 改用原生的小数步进, 让分开绘制的语法片段共享同一套字形网格。
        // measureText() rounds up even with linear and subpixel flags, so the native fractional
        // advance is used instead and separate syntax runs share the same glyph grid.
        mCellMeasurePaint.getTextWidths("M", mCellAdvance);
        mCharWidth = mCellAdvance[0];
        mLineHeight = Math.max(1f, mTextSize * LINE_HEIGHT_FACTOR);
        float zoomScale = mTextSize / (14f * getResources().getDisplayMetrics().scaledDensity);
        updateBlockGuideMetrics(zoomScale);
        mFoldIndicatorGeometry = new FoldIndicatorGeometry(mLineHeight,
                getResources().getDisplayMetrics().density, zoomScale);
        mFoldIndicatorPaint.setStrokeWidth(mFoldIndicatorGeometry.strokeWidth);
        mBaselineOffset = (mLineHeight - (fm.descent - fm.ascent)) / 2f - fm.ascent;
        mDescentOffset = fm.descent;
        mCaretWidth = Math.max(1, Math.round(mTextSize / 12f));
        mGutterPaint.setTextSize(mTextSize * 0.9f);
        applyPopupTextSizes();
        Paint.FontMetrics gf = mGutterPaint.getFontMetrics();
        mGutterBaselineOffset = (mLineHeight - (gf.descent - gf.ascent)) / 2f - gf.ascent;
        mWideCache.clear();
        mItalicFits.clear();
        mItalicMetricsVersion++;
    }

    private void updateBlockGuideMetrics(float zoomScale) {
        float unit = getResources().getDisplayMetrics().density * zoomScale;
        mBlockGuidePaint.setStrokeWidth(.75f * unit);
    }

    /**
     * 折叠列是否占位: 开着折叠功能、且当前代码确实有可折叠区域时才占。
     * 否则（例如一段没有块结构的代码）会在行号右侧留一条空白列, 很难看。
     * 宽度/行号对齐/三角绘制/命中判定四处共用这一个条件。
     * Whether the fold column takes space: only when folding is on and the
     * current code really has foldable regions. Otherwise code without block
     * structure would leave an empty column right of the gutter. Width, gutter
     * alignment, triangle drawing and hit testing all share this one condition.
     */
    private boolean foldColumnShown() {
        return mFoldingEnabled && mFolds.hasRegions();
    }

    private void updateGutter() {
        // 预留宽度跟着实际行数位数走(最少 1 位): 于是 ≤9 行时行号左右边距都是 6dp(对称),
        // 与"总行数两位数时, 一位数行号左边多一个占位符宽"是同一套规则的自然结果。
        // 代价(已知且接受): 行数跨过 10 / 100 时, 行号列加宽一个字宽、文本左缘随之右移一次
        // (与 VS Code 同款行为)。
        // The reserved width follows the digit count of the actual line count, at least
        // one digit, so up to 9 lines the gutter margins are 6dp on both sides and a
        // one-digit number still gets one digit of padding when the total has two digits.
        // The accepted cost is one extra character width for the gutter, and one shift of
        // the text left edge, each time the line count crosses 10 or 100, as in VS Code.
        int digits = Math.max(1, Integer.toString(lineCount()).length());
        float density = getResources().getDisplayMetrics().density;
        mGutterPaint.getTextWidths("0", mCellAdvance);
        mGutterDigitWidth = mCellAdvance[0];
        if (foldColumnShown()) {
            // 箭头列随行高缩放，最小点击宽度由统一几何保留。
            // The arrow column scales with the row height, and
            // the shared geometry keeps a minimum touch width.
            mGutterWidth = digits * mGutterDigitWidth + mFoldIndicatorGeometry.reservedWidth;
        } else {
            // 折叠关闭(或没有可折叠块): [6dp 左(视图 padding)][行号][6dp 右], 无箭头列。
            // With folding off, or with no foldable blocks: 6dp left of the
            // view padding, the line number, 6dp right, and no arrow column.
            float zoomScale = mTextSize / (14f * getResources().getDisplayMetrics().scaledDensity);
            mGutterWidth = digits * mGutterDigitWidth
                    + 6f * density * Math.max(0.35f, Math.min(3f, zoomScale));
        }
        ensureNumberCache();
    }

    private void ensureNumberCache() {
        int need = Math.max(lineCount() + 1, 64);
        if (mNumberCache.length < need) {
            String[] nc = new String[Math.max(need * 2, 64)];
            for (int i = 0; i < nc.length; i++) nc[i] = String.valueOf(i + 1);
            mNumberCache = nc;
        }
    }

    /**
     * 末行仍能停在手势条上方, 同时内容绘制到窗口边缘。
     * Keep the last line reachable above the gesture bar while drawing to the window edge.
     */
    public void setNavigationBarInset(int inset) {
        inset = Math.max(0, inset);
        if (inset == mNavigationBarInset) return;
        mPaddingBottom += inset - mNavigationBarInset;
        mNavigationBarInset = inset;
        updateScrollRange();
        scheduleDragAutoScrollFrame();
        scheduleSelectionActionsUpdate();
        invalidate();
    }

    /**
     * 浮动 UI 遮挡视口, 但不改变源码原点和编辑器尺寸。
     * Floating UI occludes the viewport without changing the source origin or the editor size.
     */
    public void setTopOverlayHeight(int height) {
        height = Math.max(0, height);
        if (height == mTopOverlayHeight) return;
        cancelPendingCaretCenter();
        dismissCaretMagnifier(true);
        dismissSelectionActions(false);
        if (height < mTopOverlayHeight) mScroller.forceFinished(true);
        mTopOverlayHeight = height;
        // 显示/调整面板时源码像素不变; 只有关闭面板才去掉这段临时余量,
        // 会话重启时已把保存的负 Y 归一化。
        // Showing or resizing the panel keeps the same source pixels, and only closing it removes
        // the ephemeral headroom, since a session restart already normalizes a saved negative Y.
        if (height == 0 && scrollYPosition() < 0) scrollToPosition(scrollXPosition(), 0);
        mStickyMotion.snap(stickyLayout(scrollYPosition()));
        scheduleDragAutoScrollFrame();
        scheduleSelectionActionsUpdate();
        invalidate();
    }

    private int minScrollY() { return -mTopOverlayHeight; }

    private int topOverlayContentTop() { return Math.max(mPaddingTop, mTopOverlayHeight); }

    private int stickyViewportTop() { return mTopOverlayHeight; }

    private void updateScrollRange() {
        updateScrollRange(true);
    }

    private void updateScrollRange(boolean clamp) {
        updateGutter();
        // 为末尾的插入边界以及贴在它旁边抓取的把手留出空间。
        // Keep room for the final insertion boundary and for a handle grabbed beside its tip.
        int handleSpace = (int) Math.ceil(32f * getResources().getDisplayMetrics().density);
        int visualWidth = mMaxVisualWidth;
        if (mInlinePreviewLayout != null) visualWidth = Math.max(visualWidth,
                mInlinePreviewLayout.maxVisualColumn(inlineSourceEndColumn(mInlinePreviewLayout.anchorRow)));
        if (!mMethodUsageHeaders.isEmpty() && mCharWidth > 0) {
            prepareMethodUsagePaint();
            for (java.util.Map.Entry<Integer, java.util.List<MethodUsage>> entry : mMethodUsageHeaders.entrySet()) {
                if (mFolds.rowOf(entry.getKey()) < 0) continue;
                float width = methodUsageLeft(entry.getKey(), 0);
                for (MethodUsage usage : entry.getValue())
                    width += mMethodUsagePaint.measureText(methodUsageLabel(usage, entry.getValue().size() > 1))
                            + mCharWidth * 2;
                visualWidth = Math.max(visualWidth, (int) Math.ceil(width / mCharWidth));
            }
        }
        double contentW = contentLeftPx() + visualWidth * (double) mCharWidth
                + mPaddingRight + handleSpace + 1;
        double contentH = mPaddingTop + inlineVisualRowCount() * (double) mLineHeight + mPaddingBottom;
        // 底部冗余高度(scroll-past-end): 末行下方多留 60% 视口,
        // 折叠/展开时内容缩短后原滚动位置仍合法, 前面代码不会跳变。
        // Bottom overscroll: 60% of the viewport below the last line keeps the scroll position
        // valid after folding or expansion shortens the content, so the code above does not jump.
        int slack = (getHeight() > 0) ? (int) (getHeight() * 0.6f) : 0;
        mMaxScrollPositionX = Math.max(0, contentW - getWidth());
        mMaxScrollPositionY = Math.max(0, contentH + mKeyboardInset + slack - getHeight());
        mMaxScrollX = (int) Math.ceil(mMaxScrollPositionX);
        mMaxScrollY = (int) Math.ceil(mMaxScrollPositionY);
        if (clamp) clampScroll();
    }

    private int inlineVisualRowCount() {
        return mInlinePreviewLayout == null ? visibleCount()
                : mInlinePreviewLayout.visualRowCount(visibleCount());
    }

    /**
     * 每次滚动/布局(含键盘 pan)之后重算被裁剪的文本视口。
     * Recalculate the clipped text viewport after every scroll and layout, including keyboard pan.
     */
    private boolean updateDragScrollViewport() {
        if (!getLocalVisibleRect(mDragScrollViewport)) return false;
        // getLocalVisibleRect 包含本 View 自身的内容滚动, 触点坐标则不含。
        // getLocalVisibleRect includes this View's own content scroll, while touch points do not.
        mDragScrollViewport.offset(-getScrollX(), -getScrollY());
        getLocationOnScreen(mDragScrollScreen);
        getWindowVisibleDisplayFrame(mDragScrollWindow);
        mDragScrollViewport.left = Math.max(mDragScrollViewport.left,
                Math.max(caretLeftLimitPx(), mDragScrollWindow.left - mDragScrollScreen[0]));
        mDragScrollViewport.right = Math.min(mDragScrollViewport.right,
                Math.min(getWidth() - mPaddingRight, mDragScrollWindow.right - mDragScrollScreen[0]));
        mDragScrollViewport.top = Math.max(mDragScrollViewport.top,
                Math.max(stickyContentTop(), mDragScrollWindow.top - mDragScrollScreen[1]));
        mDragScrollViewport.bottom = Math.min(mDragScrollViewport.bottom,
                Math.min(getHeight() - mPaddingBottom - mKeyboardInset,
                        mDragScrollWindow.bottom - mDragScrollScreen[1]));
        return !mDragScrollViewport.isEmpty();
    }

    private boolean rememberDragPointer(MotionEvent ev) {
        if (ev.getPointerCount() != 1) { stopDragAutoScroll(); return false; }
        mDragScrollRawX = ev.getRawX(); mDragScrollRawY = ev.getRawY();
        if (!mTouchMoved && !mLongPressed) mDragAutoScroll.cancel();
        mDragAutoScroll.update(ev.getX(), ev.getY(), SystemClock.uptimeMillis());
        // 整个手势期间保留的工具栏空间保持不变, 同时消除它的遮挡。
        // Keep the reserved toolbar space fixed through the gesture while removing its obstruction.
        dismissSelectionActions(false);
        if (!updateDragScrollViewport()) { stopDragAutoScroll(); return false; }
        scheduleDragAutoScrollFrame();
        return true;
    }

    private void scheduleDragAutoScrollFrame() {
        if (mDragAutoScroll.isActive() && (mTouchMoved || mLongPressed)
                && (mCaretDrag || mDragHandle != 0 || mInSelectionDrag) && !mDragScrollFramePosted) {
            mDragScrollFramePosted = true;
            postOnAnimation(mDragScrollFrame);
        }
    }

    /**
     * 抓取偏移以屏幕像素保存; 只有命中测试使用被裁剪的文本视口。
     * Grab offsets stay in screen pixels; only hit testing uses the clipped text viewport.
     */
    private int[] dragSelectionPoint(boolean handle) {
        float x = dragEndpointScreenX(handle);
        // 把手相对 lineBottomScreenY 抓取: 它的精确边界在 hitTest 里属于下一行,
        // 故偏移一个像素, 让横向拖动留在原来那一行。
        // Handles are grabbed relative to lineBottomScreenY, whose exact boundary belongs to the
        // next row in hitTest, so bias by one pixel to keep horizontal drags on their own row.
        float y = EdgeAutoScroll.hitCoordinate(mDragAutoScroll.y(), handle ? mGrabDy + 1f : 0,
                mDragScrollViewport.top, mDragScrollViewport.bottom);
        return hitTest(x, y, true);
    }

    private float dragEndpointScreenX(boolean handle) {
        return EdgeAutoScroll.hitCoordinate(mDragAutoScroll.x(), handle ? mGrabDx : 0,
                mDragScrollViewport.left, mDragScrollViewport.right);
    }

    /**
     * 可见行最右侧的可选边界, 包含折叠收尾的尾段。
     * Rightmost selectable boundary of the visible row, including any folded closing tail.
     */
    private int[] dragRowEndPoint(int line) {
        int[] containing = mFolds.rangeContaining(line);
        if (rowOf(line) < 0 && containing != null) line = containing[0];
        if (!isFolded(line)) return new int[] { line, lineLength(line) };
        int[] range = mFolds.rangeAt(line);
        if (range == null) return new int[] { line, lineLength(line) };
        int closingLine = range[1];
        int close = FoldTail.closeBraceCol(mLines.get(closingLine), skipOf(closingLine));
        int tailLength = FoldTail.tailAfterClose(mLines.get(closingLine), skipOf(closingLine)).length();
        int end = tailLength > 0 ? FoldTail.tailStart(close) + tailLength : lineLength(closingLine);
        return new int[] { closingLine, end };
    }

    private void runDragAutoScrollFrame() {
        if (!mDragAutoScroll.isActive() || (!mCaretDrag && mDragHandle == 0 && !mInSelectionDrag)
                || !isFocused() || !hasWindowFocus() || !isShown() || !updateDragScrollViewport()) {
            stopDragAutoScroll();
            return;
        }
        long now = SystemClock.uptimeMillis();
        // 尺寸变化/pan 让编辑器在按下的手指下移动时, 保持物理触点的位置。
        // Preserve the physical pointer when resize or pan moves the editor under a held finger.
        mDragAutoScroll.update(mDragScrollRawX - mDragScrollScreen[0],
                mDragScrollRawY - mDragScrollScreen[1], now);
        float density = getResources().getDisplayMetrics().density;
        boolean edge = mDragAutoScroll.advance(mDragScrollViewport.left, mDragScrollViewport.top,
                mDragScrollViewport.right, mDragScrollViewport.bottom, 48f * density,
                Math.max(mCharWidth, 6f * density), Math.max(mLineHeight * .5f, 6f * density), now);
        if (!edge) return;
        int[] point = dragSelectionPoint(mCaretDrag || mDragHandle != 0);
        if (!mCaretDrag) point = foldSafeSelectionPoint(point);
        int[] end = dragRowEndPoint(point[0]);
        int[] displayedEnd = displayPosOf(end[0], end[1]);
        boolean atRowEnd = point[0] == end[0] && point[1] >= end[1];
        float endX = displayedEnd == null ? contentLeftPx()
                : contentLeftPx() + displayedEnd[1] * mCharWidth;
        int x = EditorDragGeometry.scrollX(getScrollX(), mDragAutoScroll.dx(), mMaxScrollX,
                atRowEnd, endX, dragEndpointScreenX(mCaretDrag || mDragHandle != 0),
                mDragScrollViewport.right);
        int y = EdgeAutoScroll.clamp(getScrollY(), mDragAutoScroll.dy(), minScrollY(), mMaxScrollY);
        if (x != getScrollX() || y != getScrollY()) {
            scrollToFromGesture(x, y);
            if (!updateDragScrollViewport()) { stopDragAutoScroll(); return; }
            if (mDragHandle != 0) moveSelectionHandleToDragPoint();
            else if (mInSelectionDrag) extendSelectionToDragPoint();
            else moveCaretToDragPoint();
            refreshAutoScrollMagnifier();
        }
        // 手指停住不动时仍会在两个边缘之外继续扩选, 不需要新的 MOVE。
        // A stationary finger keeps selecting beyond both edges without another MOVE.
        scheduleDragAutoScrollFrame();
    }

    private void refreshAutoScrollMagnifier() {
        if (!mMagnifierTouch.isActive()) return;
        int line = mDragHandle == 1 ? mAnchorLine : mCurLine;
        int col = mDragHandle == 1 ? mAnchorCol : mCurCol;
        int[] position = displayPosOf(line, col);
        if (position == null) { dismissCaretMagnifier(true); return; }
        mMagnifierRow = position[0];
        mMagnifierCaretX = contentLeftPx() + position[1] * mCharWidth;
        mMagnifierSampleDirty = true;
        mMagnifierMotion.target(mDragAutoScroll.x(), mDragAutoScroll.y(), SystemClock.uptimeMillis());
        scheduleCaretMagnifierFrame();
    }

    private void stopDragAutoScroll() {
        // View 构造期间, 可见性/焦点回调可能早于字段初始化。
        // Visibility and focus callbacks can precede field initialization during View construction.
        if (mDragAutoScroll != null) mDragAutoScroll.cancel();
        if (mDragScrollFrame != null) removeCallbacks(mDragScrollFrame);
        mDragScrollFramePosted = false;
    }

    private float scrollXPosition() { return (float) (getScrollX() + mScrollRemainderX); }

    private float scrollYPosition() { return (float) (getScrollY() + mScrollRemainderY); }

    @Override
    public void scrollTo(int x, int y) {
        scrollToPosition(x, y);
    }

    private void scrollToPosition(double x, double y) {
        int ix = (int) Math.round(x), iy = (int) Math.round(y);
        int oldX = getScrollX(), oldY = getScrollY();
        double rx = x - ix, ry = y - iy;
        boolean fractionChanged = rx != mScrollRemainderX || ry != mScrollRemainderY;
        mScrollRemainderX = rx;
        mScrollRemainderY = ry;
        super.scrollTo(ix, iy);
        // 只有亚像素位置变化时, View 不会发出回调。
        // View does not issue a callback when only the subpixel position changed.
        if (oldX == ix && oldY == iy && fractionChanged) onScrollChanged(ix, iy, oldX, oldY);
    }

    private void clampScroll() {
        double x = Math.max(0, Math.min(getScrollX() + mScrollRemainderX, mMaxScrollPositionX));
        // 纵向只钳制下限, 不钳制上限: 折叠/编辑使内容缩短后允许滚动位置暂时超出
        // (底部留白), 下次用户手势(onScroll/fling 按 mMaxScrollY 约束)自然回夹,
        // 这样任意折叠量都不会让前面的代码跳变。
        // Vertical scrolling clamps only the lower bound, so after folding or an edit
        // shortens the content the position may stay past the end, inside the bottom
        // padding, and the next user gesture, onScroll or fling bounded by mMaxScrollY,
        // pulls it back. Any amount of folding then leaves the code above in place.
        double y = Math.max(minScrollY(), getScrollY() + mScrollRemainderY);
        if (x != getScrollX() + mScrollRemainderX || y != getScrollY() + mScrollRemainderY)
            scrollToPosition(x, y);
    }

    // 会话还原: 滚动位置。
    // Session restore: scroll position.
    /**
     * 未挂起的还原请求(大小正常滚动位置不可能为它)。
     * Pending restore request; no regular scroll position can equal it.
     */
    private static final int NO_PENDING_SCROLL = Integer.MIN_VALUE;
    private int mPendingScrollX = NO_PENDING_SCROLL;
    private int mPendingScrollY = NO_PENDING_SCROLL;
    private final CaretViewportCenter.Pending mPendingCaretCenter = new CaretViewportCenter.Pending();
    private SearchEngine.Result mCaretCenterSearchResult;
    private int mCaretCenterSearchIndex = -1;
    private final Rect mCaretCenterFrame = new Rect();
    private final int[] mCaretCenterScreen = new int[2];
    private final RectF mSearchCenterBounds = new RectF();
    private final Runnable mCaretCenterRunnable = new Runnable() {
        @Override public void run() { applyPendingCaretCenter(); }
    };

    private void cancelPendingCaretCenter() {
        // 构造时的可见性回调可能早于字段初始化。
        // A visibility callback fired during construction
        // may run before the fields are initialized.
        if (mPendingCaretCenter != null) mPendingCaretCenter.cancel();
        if (mCaretCenterRunnable != null) removeCallbacks(mCaretCenterRunnable);
        if (mSearchScrollAnimating) {
            mSearchScrollAnimating = false;
            mScroller.forceFinished(true);
        }
        mCaretCenterSearchResult = null;
        mCaretCenterSearchIndex = -1;
    }

    private void applyPendingCaretCenter() {
        if (!mPendingCaretCenter.isActive()) return;
        if (mCaretCenterSearchResult != null && (mFindResult != mCaretCenterSearchResult
                || mFindIndex != mCaretCenterSearchIndex || !isCurrentSearchMatchSelected())) {
            cancelPendingCaretCenter();
            return;
        }
        if (!mPendingCaretCenter.accepts(mCurLine, mCurCol, SystemClock.uptimeMillis())) {
            cancelPendingCaretCenter();
            return;
        }
        boolean measured = getWidth() > 0 && getHeight() > 0 && isShown() && hasWindowFocus();
        if (measured) {
            getLocationOnScreen(mCaretCenterScreen);
            getWindowVisibleDisplayFrame(mCaretCenterFrame);
            CaretViewportCenter.Viewport viewport = CaretViewportCenter.viewport(
                    mCaretCenterScreen[1], getHeight(), mCaretCenterFrame.top, mCaretCenterFrame.bottom,
                    mPaddingTop, mPaddingBottom, mKeyboardInset);
            int row = caretRow();
            int visualCol = caretVisualCol();
            if (mCaretCenterSearchResult != null) {
                int start = mFindMatches.get(mCaretCenterSearchIndex)[0];
                int line = lineOf(start), col = start - mLineStart[line];
                int[] position = displayPosOf(line, col);
                row = position == null ? rowOf(line) : position[0];
                visualCol = position == null ? textColToVisualCol(line, col) : position[1];
            }
            int visibleTop = Math.max(viewport.top, stickyContentTop());
            if (viewport.visible && visibleTop < viewport.bottom && row >= 0) {
                int targetY = CaretViewportCenter.scrollY(row, mLineHeight, mPaddingTop,
                        visibleTop, viewport.bottom, minScrollY(), mMaxScrollY);
                int caretX = (int) (contentLeftPx() + visualCol * mCharWidth);
                int left = Math.max(caretLeftLimitPx(), mCaretCenterFrame.left - mCaretCenterScreen[0]);
                int right = Math.min(getWidth() - mPaddingRight,
                        mCaretCenterFrame.right - mCaretCenterScreen[0]);
                int targetX = CaretViewportCenter.scrollRange(caretX, caretX + mCaretWidth,
                        left, right, 0, mMaxScrollX);
                if (mCaretCenterSearchResult != null && searchMatchDisplayBounds(mSearchCenterBounds)) {
                    targetX = CaretViewportCenter.scrollRange(mSearchCenterBounds.left, mSearchCenterBounds.right,
                            left, right, 0, mMaxScrollX);
                    targetY = CaretViewportCenter.scrollRange(mSearchCenterBounds.top, mSearchCenterBounds.bottom,
                            visibleTop, viewport.bottom, minScrollY(), mMaxScrollY);
                }
                if (mCaretCenterSearchResult != null) animateSearchScrollTo(targetX, targetY);
                else if (targetX != getScrollX() || targetY != getScrollY()) scrollTo(targetX, targetY);
                mPendingCaretCenter.observe(Math.max(viewport.top, stickyContentTop()), viewport.bottom, row, mLineHeight,
                        mPaddingTop, SystemClock.uptimeMillis());
                invalidate();
            }
        }
        removeCallbacks(mCaretCenterRunnable);
        if (mPendingCaretCenter.isActive()) postDelayed(mCaretCenterRunnable, 48L);
    }

    private void animateSearchScrollTo(int x, int y) {
        if (mSearchScrollAnimating && !mScroller.isFinished()
                && mScroller.getFinalX() == x && mScroller.getFinalY() == y) return;
        mScroller.forceFinished(true);
        mSearchScrollAnimating = false;
        if (x == getScrollX() && y == getScrollY()) return;
        mScroller.startScroll(getScrollX(), getScrollY(), x - getScrollX(), y - getScrollY(), 300);
        mSearchScrollAnimating = true;
        postInvalidateOnAnimation();
    }

    /**
     * 边界与选中文字一样, 按 tab/宽字符和折叠行的位置计算。
     * Bounds follow the same tab, wide-character and folded-row positions as the selected text.
     */
    private boolean searchMatchDisplayBounds(RectF bounds) {
        int[] match = mFindMatches.get(mCaretCenterSearchIndex);
        int first = lineOf(match[0]), endLine = lineOf(match[1]), last = endLine;
        // 结束端位于下一行第 0 列时不额外算入选中行。
        // An exclusive end at the next line's column zero adds no selected row.
        if (last > first && match[1] == mLineStart[last]) last--;
        boolean found = false;
        for (int line = first; line <= last; line++) {
            int from = line == first ? match[0] - mLineStart[line] : 0;
            int to = line == endLine ? match[1] - mLineStart[line] : lineLength(line);
            int[] start = displayPosOf(line, from), end = displayPosOf(line, to);
            if (start == null || end == null || start[0] < 0) continue;
            float left = contentLeftPx() + start[1] * mCharWidth;
            float right = contentLeftPx() + end[1] * mCharWidth;
            // 只有换行或为空的选中行仍然计入纵向范围。
            // Newline-only and empty selected rows still contribute to the vertical extent.
            if (right <= left) right = left + mCaretWidth;
            float top = mPaddingTop + start[0] * mLineHeight;
            float bottom = mPaddingTop + (end[0] + 1) * mLineHeight;
            if (!found) bounds.set(left, top, right, bottom);
            else bounds.union(left, top, right, bottom);
            found = true;
        }
        return found;
    }

    /**
     * 恢复到保存的滚动位置(会话还原用)。
     * Restore the saved scroll position for a session restore.
     *
     * 上限只有视图自己算得准({@link #updateScrollRange()} 依赖测量后的宽高与行高), 所以:
     * 已经布局过就直接落(夹在自身范围内, 与手势同一套上限); 还没布局(启动还原时 onCreate 里
     * 视图宽度为 0)就先挂起, 等 {@code onSizeChanged} 落 —— 那时按 0 宽度算出来的
     * mMaxScrollX 会把位置算错(在 onCreate 里直接 scrollTo 就会这样)。
     * Only the view computes the limits accurately, because {@link #updateScrollRange()}
     * depends on the measured size and row height. A laid-out view applies the position
     * directly, clamped to its own range like gestures do. Before layout, when the view
     * width is 0 inside onCreate at startup restore, the request is suspended until {@code
     * onSizeChanged}, since mMaxScrollX computed from a zero width would misplace it.
     */
    public void restoreScroll(int x, int y) {
        cancelPendingCaretCenter();
        if (getWidth() <= 0 || getHeight() <= 0) {
            mPendingScrollX = Math.max(0, x);
            mPendingScrollY = Math.max(minScrollY(), y);
            return;
        }
        applyScrollClamped(x, y);
    }

    private void applyScrollClamped(int x, int y) {
        updateScrollRange();
        scrollTo(Math.max(0, Math.min(x, mMaxScrollX)),
                Math.max(minScrollY(), Math.min(y, mMaxScrollY)));
        invalidate();
    }

    // 视觉列换算（含 tab 与宽字符）。
    // Visual column conversion, counting tabs and wide characters.
    /**
     * 字符单元格宽度(列数)：
     * - 代理对(emoji 等)固定 2 列;
     * - ASCII 固定 1 列;
     * - 其余按当前字体真实测量: 字宽 > 1.25 倍 ASCII 宽度计 2 列, 否则 1 列,
     * 混排时单元格与实际字形不漂移。结果按字符缓存, 字号变化时清空。
     * Character cell width in columns:
     * - surrogate pairs such as emoji always take 2 columns;
     * - ASCII always takes 1 column;
     * - everything else is measured with the current font at 2 columns when wider than
     * 1.25 times the ASCII advance and 1 otherwise, so cells track the real glyphs in
     * mixed text. Results are cached per character and cleared when the text size changes.
     */
    private int charVisualWidth(char c, char next) {
        if (Character.isHighSurrogate(c) && Character.isLowSurrogate(next)) return 2;
        if (Character.isLowSurrogate(c)) return 1;
        if (c < 0x80) return 1;
        Integer w = mWideCache.get(c);
        if (w == null) {
            mCellMeasurePaint.getTextWidths(String.valueOf(c), mCellAdvance);
            float aw = mCellAdvance[0];
            w = (aw > mCharWidth * 1.25f) ? 2 : 1;
            if (mWideCache.size() < 512) mWideCache.put(c, w);
        }
        return w;
    }

    private int textColToVisualCol(int line, int col) {
        CharSequence t = mLines.get(line);
        int v = 0;
        int n = Math.min(col, t.length());
        for (int i = 0; i < n; i++) {
            char c = t.charAt(i);
            if (c == '\t') {
                v += mTabSize - (v % mTabSize);
            } else {
                v += charVisualWidth(c, i + 1 < t.length() ? t.charAt(i + 1) : '\0');
                if (Character.isHighSurrogate(c) && i + 1 < t.length()
                        && Character.isLowSurrogate(t.charAt(i + 1))) i++;
            }
        }
        return v;
    }

    private int visualColToTextCol(int line, int vcol) {
        CharSequence t = mLines.get(line);
        int v = 0;
        for (int i = 0; i < t.length(); i++) {
            if (v >= vcol) return i;
            char c = t.charAt(i);
            if (c == '\t') {
                v += mTabSize - (v % mTabSize);
            } else {
                v += charVisualWidth(c, i + 1 < t.length() ? t.charAt(i + 1) : '\0');
                if (Character.isHighSurrogate(c) && i + 1 < t.length()
                        && Character.isLowSurrogate(t.charAt(i + 1))) i++;
            }
            if (v > vcol) return i;
        }
        return t.length();
    }

    private int advanceVisual(CharSequence t, int from, int to) {
        int v = 0;
        for (int i = from; i < to; i++) {
            char c = t.charAt(i);
            if (c == '\t') {
                v += mTabSize - (v % mTabSize);
            } else {
                v += charVisualWidth(c, i + 1 < t.length() ? t.charAt(i + 1) : '\0');
                if (Character.isHighSurrogate(c) && i + 1 < t.length()
                        && Character.isLowSurrogate(t.charAt(i + 1))) i++;
            }
        }
        return v;
    }

    private int lineVisualWidth(int line) {
        return textColToVisualCol(line, lineLength(line));
    }

    private static int indexOfTab(CharSequence t, int s, int e) {
        for (int i = s; i < e; i++) {
            if (t.charAt(i) == '\t') return i;
        }
        return -1;
    }

    /**
     * 找第一个非 ASCII 字符的下标, 无则 -1(非 ASCII 一律按单元格钉位绘制)。
     * Index of the first non-ASCII character, or -1 when there
     * is none; non-ASCII text is always drawn snapped to cells.
     */
    private static int indexOfNonAscii(CharSequence t, int s, int e) {
        for (int i = s; i < e; i++) {
            if (t.charAt(i) >= 0x80) return i;
        }
        return -1;
    }

    // 绘制。
    // Drawing.
    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        scheduleSelectionActionsUpdate();
        // 停手后异步语义/诊断仍可能到达，只在内容变化时重采样，普通光标闪烁不重复绘制镜片。
        // Asynchronous semantic and diagnostic results may still arrive
        // after typing stops, so the sample is retaken only when the
        // content changed and ordinary caret blinks do not redraw the lens.
        if (mMagnifierTouch.isActive()) {
            trackCaretMagnifierDrawing();
            if (mMagnifierSampleDirty) scheduleCaretMagnifierFrame();
        }
        // 框架绘制滚动视图时已把 canvas 平移 (-scrollX,-scrollY)，故内容直接用内容坐标，
        // 固定元素（行号栏等）水平方向 save/translate 钉回屏幕；hitTest 也按同一约定换算。
        // The framework already translates the canvas by (-scrollX, -scrollY) for
        // a scrolling view, so content uses content coordinates directly, while
        // pinned elements such as the gutter save and translate horizontally back
        // to the screen. Hit testing converts by the same convention.
        EditorTheme th = mTheme;
        canvas.drawColor(th.background);
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;

        int vn = visibleCount();
        if (vn <= 0) return;
        int first = (int) Math.floor((scrollYPosition() - mPaddingTop) / mLineHeight);
        // 滚动进入底部冗余区时行号会超过内容: 画最后一行而不是整帧空白,
        // 否则缩放每帧重算滚动会在边界来回跨越, 表现为文本闪动。
        // Scrolling into the bottom padding pushes the row index past the content, so the
        // last row is drawn instead of a blank frame; otherwise the zoom recalculating scroll
        // every frame would cross that boundary back and forth and the text would flicker.
        if (first >= vn) first = vn - 1;
        if (first < 0) first = 0;
        int last = Math.min(vn - 1, (int) Math.floor((scrollYPosition() + h - mPaddingTop) / mLineHeight) + 1);
        canvas.save();
        canvas.translate((float) -mScrollRemainderX, (float) -mScrollRemainderY);
        float contentLeft = mPaddingLeft + mGutterWidth + mTextLeftGap;
        float gutterRight = mPaddingLeft + mGutterWidth;

        // 当前行高亮（水平钉住屏幕，垂直跟随内容）。
        // Current-row highlight, pinned horizontally to
        // the screen and following the content vertically.
        canvas.save();
        canvas.translate(scrollXPosition(), 0);
        int curRow = caretRow();
        if (curRow >= first && curRow <= last) {
            mCurrentLinePaint.setColor(th.currentLineBg);
            float top = mPaddingTop + curRow * mLineHeight;
            canvas.drawRect(0, top, w, top + mLineHeight, mCurrentLinePaint);
        }
        canvas.restore();

        InlinePreviewLayout preview = mInlinePreviewLayout;
        if (preview == null) drawSourceLayers(canvas, first, last, contentLeft);
        else drawInlinePreview(canvas, preview, contentLeft);

        // 行号栏背景（必须画在文本之后, 盖住水平滚动时文本/选区溢入 gutter 的部分;
        // 固定模式钉住屏幕, 滚动模式随内容水平滚动）。
        // Gutter background, drawn after the text so it covers text and selection
        // spilling into the gutter while scrolling horizontally; pinned to the
        // screen in fixed mode and scrolled with the content otherwise.
        canvas.save();
        if (mGutterPinned) canvas.translate(scrollXPosition(), 0);
        mGutterPaint.setColor(th.gutterBackground);
        // 钉住空间仍带 -scrollY 垂直平移, 背景须画 scrollY..scrollY+h 才能铺满可视高度。
        // The pinned coordinate space still carries the -scrollY vertical translation,
        // so the background covers scrollY to scrollY+h to fill the visible height.
        canvas.drawRect(0, scrollYPosition(), gutterRight, scrollYPosition() + h, mGutterPaint);
        canvas.restore();

        // 行号 + 分隔线（固定模式钉住, 滚动模式随内容）。
        // Line numbers and the divider: pinned in fixed mode, following the content otherwise.
        canvas.save();
        if (mGutterPinned) canvas.translate(scrollXPosition(), 0);
        if (preview == null) {
            drawLineNumbers(canvas, first, last, contentLeft);
            drawFoldIndicators(canvas, first, last, gutterRight);
        } else drawInlineGutter(canvas, preview, contentLeft, gutterRight);
        mGutterPaint.setColor(th.gutterDivider);
        canvas.drawRect(gutterRight, scrollYPosition(), gutterRight + 1, scrollYPosition() + h, mGutterPaint);
        canvas.restore();

        // 输入法组合下划线 / 光标 / 选区把手（内容坐标），不能覆盖行号栏。
        // IME composition underline, caret and selection handles
        // in content coordinates, never covering the gutter.
        int overlaySave = clipEditingOverlays(canvas);
        drawComposingUnderline(canvas, first, last, contentLeft);
        drawCaret(canvas, contentLeft);
        drawCaretHandle(canvas, contentLeft);
        drawSelectionHandles(canvas, contentLeft);
        canvas.restoreToCount(overlaySave);
        drawStickyLines(canvas);
        // 补全弹窗: 屏幕坐标定位, 先取消框架的滚动平移再绘制。
        // Completion popup: positioned in screen coordinates, so the
        // framework's scroll translation is undone before drawing.
        canvas.save();
        canvas.translate(scrollXPosition(), scrollYPosition());
        drawParameterInfo(canvas);
        canvas.restore();

        // 右侧竖向滚动条(屏幕右侧固定, 水平方向钉住)。
        // Vertical scrollbar on the right, fixed to the screen edge horizontally.
        drawScrollBar(canvas);

        canvas.restore();

        // 折叠箭头动画推进(到点就收尾, 只在本行还在视口内时重绘)。
        // Advance the fold-arrow animation, finishing at its deadline
        // and redrawing only while the row is still in the viewport.
        if (mFoldArrowAnimLine >= 0) {
            if (SystemClock.uptimeMillis() - mFoldArrowAnimStart >= FOLD_ARROW_ANIM_MS) {
                // 动画结束: 之后按折叠状态静态绘制。
                // The animation ended, so the arrow is drawn statically from the fold state.
                mFoldArrowAnimLine = -1;
            } else {
                postInvalidateOnAnimation();
            }
        }

        // 光标闪烁调度。
        // Caret blink scheduling.
        if (isFocused()) {
            long now = SystemClock.uptimeMillis();
            if (now - mLastBlink > BLINK_INTERVAL_MS) {
                mCaretOn = !mCaretOn;
                mLastBlink = now;
            }
            postInvalidateDelayed((long) (BLINK_INTERVAL_MS * 1.1f));
        }
    }

    /**
     * 各层真实源码一起绘制, 样式、诊断与括号不会互相错位。
     * Draw every real source layer together so styles, diagnostics and brackets cannot drift.
     */
    private void drawSourceLayers(Canvas canvas, int first, int last, float contentLeft) {
        if (first > last) return;
        drawMethodUsages(canvas, first, last, contentLeft);
        drawSyntaxBackgrounds(canvas, first, last, contentLeft);
        drawSelection(canvas, first, last, contentLeft);
        drawBgDecorations(canvas, first, last, contentLeft);
        drawBlockGuides(canvas, first, last, contentLeft);
        for (int row = first; row <= last; row++)
            drawLineTokens(canvas, mFolds.lineOfRow(row), row, contentLeft);
        drawLineDecorations(canvas, first, last, contentLeft);
        drawBracketMatch(canvas, first, last, contentLeft);
    }

    /**
     * 与源码排版一致, 并测量小数级的字形边界, 而不是字符单元格。
     * Match source typography and measure fractional ink bounds rather than the character cell.
     */
    private float blockGuideInkOffset(int line, int col) {
        LineEntry entry = styledLine(line);
        CharSequence text = mLines.get(line);
        if (col < 0 || col >= text.length()) return 0;
        int font = 0;
        for (SyntaxHighlightModel.Run run : entry.styledRuns) {
            if (col < run.start || col >= run.end) continue;
            font = mTheme.syntaxStyle(run.kind).fontStyle | run.flags;
            Integer mask = mSyntaxFontMasks.get(run.kind);
            if (mask != null) font = (font & ~mask) | mSyntaxFontValues.get(run.kind);
            break;
        }
        mBlockGuideGlyphPaint.set(mTextPaint);
        mBlockGuideGlyphPaint.setFakeBoldText((font & EditorSyntaxStyle.BOLD) != 0);
        boolean italic = (font & EditorSyntaxStyle.ITALIC) != 0;
        mBlockGuideGlyphPaint.setTextSkewX(italic ? -.25f : 0f);
        if (entry.glyphChars == null) entry.glyphChars = text.toString().toCharArray();
        int count = Character.charCount(Character.codePointAt(text, col));
        mBlockGuideGlyphPath.rewind();
        mBlockGuideGlyphPaint.getTextPath(entry.glyphChars, col, count, 0, 0, mBlockGuideGlyphPath);
        if (mBlockGuideGlyphPath.isEmpty()) return 0;
        mBlockGuideGlyphPath.computeBounds(mBlockGuideGlyphBounds, true);
        // drawItalicCells 对每个字形使用同一套水平适配。
        // drawItalicCells uses the same uniform horizontal fit for every glyph.
        return mBlockGuideGlyphBounds.left * (italic ? .92f : 1f);
    }

    /**
     * 生成连续的可见参考线, 只在源码文本占用该列处断开。
     * Build continuous visible guides, breaking only where source text occupies the column.
     */
    private void drawBlockGuides(Canvas canvas, int first, int last, float contentLeft) {
        if (!mBlockGuidesEnabled || mBlockGuideRanges.isEmpty() || first > last
                || mLineHeight <= 0 || mCharWidth <= 0) return;
        first = Math.max(0, first);
        last = Math.min(visibleCount() - 1, last);
        if (first > last) return;
        int firstLine = mFolds.sourceLineNearRow(first), lastLine = mFolds.sourceLineNearRow(last);
        mBlockGuidePath.rewind();
        for (int[] range : blockGuidesCrossing(firstLine, lastLine)) {
            if (range[0] >= lastLine || range[1] <= firstLine || range[1] >= lineCount()) continue;
            if (range[1] - range[0] + 1 < mBlockGuideMinLines) continue;
            int start = rowOf(range[0]), end = rowOf(range[1]);
            if (start < 0 || end <= start + 1) continue;
            int column = textColToVisualCol(range[0], range[2]);
            if (column != textColToVisualCol(range[1], range[3])) continue;
            // 直线的右缘贴着起始字形可见的左缘。
            // The stroke's right edge touches the header glyph's visible left edge.
            float x = contentLeft + column * mCharWidth + blockGuideInkOffset(range[0], range[2])
                    - mBlockGuidePaint.getStrokeWidth() * .5f;
            boolean connected = false;
            for (int row = Math.max(first, start + 1); row <= Math.min(last, end - 1); row++) {
                int line = mFolds.lineOfRow(row);
                CharSequence text = line < 0 ? "" : mLines.get(line);
                int indent = 0;
                while (indent < text.length() && (text.charAt(indent) == ' ' || text.charAt(indent) == '\t'))
                    indent++;
                // 续行起始符与外凸的注释可能占用参考线所在列。
                // Continuation headers and outdented comments can occupy the guide column.
                if (indent < text.length() && textColToVisualCol(line, indent) <= column) {
                    connected = false;
                    continue;
                }
                float top = (float) (mPaddingTop + row * (double) mLineHeight);
                float bottom = (float) (mPaddingTop + (row + 1) * (double) mLineHeight);
                if (!connected) mBlockGuidePath.moveTo(x, top);
                mBlockGuidePath.lineTo(x, bottom);
                connected = true;
            }
        }
        mBlockGuidePaint.setColor(mTheme.gutterText);
        canvas.drawPath(mBlockGuidePath, mBlockGuidePaint);
    }

    private int inlineFirstSourceRow(float translationY) {
        return Math.max(0, (int) Math.floor((scrollYPosition() - mPaddingTop - translationY) / mLineHeight));
    }

    private int inlineLastSourceRow(float translationY) {
        return Math.min(visibleCount() - 1,
                (int) Math.floor((scrollYPosition() + getHeight() - mPaddingTop - translationY) / mLineHeight) + 1);
    }

    private void drawInlinePreview(Canvas canvas, InlinePreviewLayout preview, float contentLeft) {
        drawInlineSourceLayers(canvas, preview, contentLeft);
        mInlineCompletion.draw(canvas, mTextPaint, preview,
                mPaddingTop + preview.anchorRow * mLineHeight + mBaselineOffset,
                mLineHeight, contentLeft,
                scrollYPosition() + Math.max(mTopOverlayHeight, 0),
                scrollXPosition() + getWidth(), scrollYPosition() + getHeight(),
                mTheme.textColor, mTabSize, mCharWidth);
        drawInlineProgress(canvas, preview, contentLeft);
    }

    private void drawInlineSourceLayers(Canvas canvas, InlinePreviewLayout preview, float contentLeft) {
        int anchor = preview.anchorRow;
        float top = mPaddingTop + anchor * mLineHeight;
        float caretX = contentLeft + preview.anchorColumn * mCharWidth;
        float left = scrollXPosition(), right = left + getWidth();
        float viewportTop = scrollYPosition(), bottom = viewportTop + getHeight();
        // 插入点上方的行保持原有坐标。
        // Rows above the insertion keep their original coordinates.
        drawInlineSourceRegion(canvas, inlineFirstSourceRow(0),
                Math.min(anchor - 1, inlineLastSourceRow(0)), contentLeft,
                left, viewportTop, right, Math.min(top, bottom), 0, 0);
        // 锚点前缀留在真实光标处; 它的后缀保留真实 token 与装饰。
        // The anchor prefix stays at the actual caret, and
        // its suffix keeps real tokens and decorations.
        drawInlineSourceRegion(canvas, anchor, anchor, contentLeft,
                left, top, caretX, top + mLineHeight, 0, 0);
        float dy = preview.extraRows * mLineHeight;
        if (preview.hasSuffix) {
            float dx = (preview.suffixColumn - preview.anchorColumn) * mCharWidth;
            drawInlineSourceRegion(canvas, anchor, anchor, contentLeft,
                    caretX, top, right - dx, top + mLineHeight, dx, dy);
        }
        drawInlineSourceRegion(canvas, Math.max(anchor + 1, inlineFirstSourceRow(dy)),
                inlineLastSourceRow(dy), contentLeft,
                left, Math.max(top + mLineHeight, viewportTop - dy), right, bottom - dy, 0, dy);
    }

    private void drawInlineSourceRegion(Canvas canvas, int first, int last, float contentLeft,
            float left, float top, float right, float bottom, float dx, float dy) {
        if (first > last || left >= right || top >= bottom) return;
        int saved = canvas.save();
        float previousOffset = mInlineDrawOffsetX;
        try {
            canvas.clipRect(left + dx, top + dy, right + dx, bottom + dy);
            canvas.translate(dx, dy);
            mInlineDrawOffsetX = dx;
            drawSourceLayers(canvas, first, last, contentLeft);
        } finally {
            mInlineDrawOffsetX = previousOffset;
            canvas.restoreToCount(saved);
        }
    }

    /**
     * 仅用于预览的行没有源码行号, 也没有折叠控件。
     * Preview-only rows have no source line number and no folding control.
     */
    private void drawInlineGutter(Canvas canvas, InlinePreviewLayout preview,
            float contentLeft, float gutterRight) {
        drawInlineGutterRows(canvas, inlineFirstSourceRow(0),
                Math.min(preview.anchorRow, inlineLastSourceRow(0)), contentLeft, gutterRight, 0);
        float dy = preview.extraRows * mLineHeight;
        drawInlineGutterRows(canvas, Math.max(preview.anchorRow + 1, inlineFirstSourceRow(dy)),
                inlineLastSourceRow(dy), contentLeft, gutterRight, dy);
    }

    private void drawInlineGutterRows(Canvas canvas, int first, int last,
            float contentLeft, float gutterRight, float dy) {
        if (first > last) return;
        int saved = canvas.save();
        canvas.translate(0, dy);
        drawLineNumbers(canvas, first, last, contentLeft);
        drawFoldIndicators(canvas, first, last, gutterRight);
        canvas.restoreToCount(saved);
    }

    private void cancelStickyWork(boolean close) {
        mStickyGeneration++;
        removeCallbacks(mStickyRunnable);
        if (mStickyWorker != null) {
            if (close) { mStickyWorker.close(); mStickyWorker = null; }
            else mStickyWorker.cancel();
        }
    }

    private void invalidateStickySource() {
        cancelStickyWork(false);
        mStickyModel = StickyLinesModel.empty();
        mStickyMotion.clear();
        mStickyDirty = true;
        mStickyPressedLine = -1;
        // 在途的点击不能用旧文本的偏移来跳转。
        // An in-flight tap must not jump using offsets from the old text.
        mStickyTargetLine = -1;
        invalidate();
    }

    /**
     * 声明与实时文本保持对齐, 直到下一次后台语法快照。
     * Keep declarations aligned with the live text until the next background syntax snapshot.
     */
    private void rebaseStickySource(int start, int end, String inserted) {
        cancelStickyWork(false);
        mStickyModel = mStickyModel.rebase(start, end, inserted);
        mStickyDirty = true;
        mStickyPressedLine = -1;
        mStickyTargetLine = -1;
    }

    private void scheduleStickyAnalysis() {
        removeCallbacks(mStickyRunnable);
        if (mBackgroundDisposed || mAnalysisPaused || mAnalysisDetached
                || !"Java".equalsIgnoreCase(mLangSpec.name)) return;
        if (mStickyDirty) postDelayed(mStickyRunnable, DIAGNOSTICS_DELAY_MS);
    }

    private void runStickyAnalysis() {
        if (mBackgroundDisposed || mAnalysisPaused || mAnalysisDetached || !mStickyDirty
                || !"Java".equalsIgnoreCase(mLangSpec.name)) return;
        final long generation = mStickyGeneration;
        final String source = getText();
        final LanguageSpec language = mLangSpec;
        if (mStickyWorker == null) mStickyWorker = new LatestAnalysisWorker("JIDE-sticky-lines");
        mStickyWorker.submit(new LatestAnalysisWorker.Task() {
            @Override public void run(final LatestAnalysisWorker.Cancellation cancellation) {
                final StickyLinesModel model = StickyLinesModel.parse(source);
                if (cancellation.isCancelled()) return;
                post(new Runnable() {
                    @Override public void run() {
                        if (cancellation.isCancelled() || generation != mStickyGeneration
                                || language != mLangSpec || mBackgroundDisposed
                                || mAnalysisPaused || mAnalysisDetached) return;
                        int row = caretRow();
                        float caretTop = mPaddingTop + row * mLineHeight - scrollYPosition();
                        boolean caretWasVisible = row >= 0 && caretTop >= stickyContentTop()
                                && caretTop + mLineHeight <= getHeight() - mPaddingBottom - mKeyboardInset;
                        mStickyModel = model;
                        mStickyDirty = false;
                        if (mPendingCaretCenter.isActive()) applyPendingCaretCenter();
                        else if (caretWasVisible && isFocused() && caretTop < stickyContentTop())
                            ensureCursorVisible();
                        if (mParamInfoOpen) layoutParameterInfo();
                        invalidate();
                    }
                });
            }
        });
    }

    private StickyLinesGeometry.Layout stickyLayout(float scrollY) {
        return StickyLinesGeometry.layout(mStickyModel, mStickyRows, scrollY, mPaddingTop,
                stickyViewportTop(), getHeight() - mPaddingBottom - mKeyboardInset, mLineHeight);
    }

    private StickyLinesMotion.Frame stickyFrame() {
        long now = SystemClock.uptimeMillis();
        if (mStickyZoomUpdating)
            return mStickyMotion.frameForZoom(stickyViewportTop(), mLineHeight, now);
        mStickyMotion.update(stickyLayout(scrollYPosition()), now);
        return mStickyMotion.frame(now);
    }

    private void beginStickyZoom() {
        // 改动度量或滚动锚点之前先记下旧的身份。
        // Capture the old identities before changing metrics or the scroll anchor.
        stickyFrame();
        mStickyZoomUpdating = true;
    }

    private void finishStickyZoom() {
        mStickyZoomUpdating = false;
        mStickyMotion.updateForZoom(stickyLayout(scrollYPosition()), SystemClock.uptimeMillis());
    }

    private int stickyContentTop() {
        // 进入的行预留最终高度; 离开的行保留它实际占用的遮挡高度。
        // Incoming rows reserve their final height, and
        // outgoing rows retain their actual obstruction.
        StickyLinesMotion.Frame frame = stickyFrame();
        return (int) Math.ceil(Math.max(mPaddingTop, Math.max(frame.targetBottom, frame.bottom)));
    }

    /**
     * 在固定行已有的动画裁剪区内复用源码参考线。
     * Reuse source guides within the sticky row's existing animated clip.
     */
    private void drawStickyBlockGuides(Canvas canvas, int sourceLine, float contentLeft, float y) {
        if (!mBlockGuidesEnabled) return;
        int row = rowOf(sourceLine);
        if (row < 0) return;
        float sourceTop = (float) (mPaddingTop + row * (double) mLineHeight);
        int saved = canvas.save();
        canvas.translate(0, y - sourceTop);
        drawBlockGuides(canvas, row, row, contentLeft);
        canvas.restoreToCount(saved);
    }

    /**
     * 画在正文与把手之上、弹窗和滚动条之下, 复用常规的语法绘制段。
     * Draw above the body and handles, below popups and
     * the scrollbar, reusing the normal syntax runs.
     */
    private void drawStickyLines(Canvas canvas) {
        StickyLinesMotion.Frame frame = stickyFrame();
        if (frame.moving) postInvalidateOnAnimation();
        if (frame.rows.isEmpty()) return;
        float density = getResources().getDisplayMetrics().density;
        float gutterRight = mPaddingLeft + mGutterWidth;
        float contentLeft = gutterRight + mTextLeftGap;
        canvas.save();
        canvas.translate(scrollXPosition(), scrollYPosition());
        canvas.save();
        canvas.clipRect(0, frame.top, getWidth(), frame.bottom);
        mStickyPaint.setColor(mTheme.background);
        canvas.drawRect(0, frame.top, getWidth(), frame.bottom, mStickyPaint);
        for (StickyLinesMotion.Row line : frame.rows) {
            if (line.sourceLine >= lineCount()) continue;
            canvas.save();
            canvas.clipRect(0, line.clipTop, getWidth(), line.clipBottom);
            if (line.target && mStickyTouch && !mStickyTouchMoved && line.sourceLine == mStickyPressedLine) {
                mStickyPaint.setColor(mTheme.currentLineBg);
                canvas.drawRect(0, line.clipTop, getWidth(), line.clipBottom, mStickyPaint);
            }
            canvas.save();
            canvas.translate(-scrollXPosition(), 0);
            drawSyntaxLineBackground(canvas, line.sourceLine, 0, contentLeft, line.y);
            drawStickyBlockGuides(canvas, line.sourceLine, contentLeft, line.y);
            drawLineTokensFrom(canvas, line.sourceLine, 0, contentLeft, line.y + mBaselineOffset);
            canvas.restore();
            canvas.restore();
        }
        canvas.save();
        if (!mGutterPinned) canvas.translate(-scrollXPosition(), 0);
        mStickyPaint.setColor(mTheme.gutterBackground);
        canvas.drawRect(0, frame.top, gutterRight, frame.bottom, mStickyPaint);
        float zoneRight = gutterRight
                - (foldColumnShown() ? mFoldIndicatorGeometry.reservedWidth : 6f * density);
        for (StickyLinesMotion.Row line : frame.rows) {
            if (line.sourceLine >= lineCount()) continue;
            canvas.save();
            canvas.clipRect(0, line.clipTop, gutterRight, line.clipBottom);
            mGutterPaint.setColor(mTheme.gutterText);
            String number = mNumberCache[line.sourceLine];
            canvas.drawText(number, zoneRight - number.length() * mGutterDigitWidth,
                    line.y + mGutterBaselineOffset, mGutterPaint);
            canvas.restore();
        }
        mStickyPaint.setColor(mTheme.gutterDivider);
        canvas.drawRect(gutterRight, frame.top, gutterRight + 1, frame.bottom, mStickyPaint);
        canvas.restore();
        mStickyDividerPaint.setColor(EditorTheme.stickyDivider(mThemeKind == EditorTheme.THEME_DARK));
        canvas.drawRect(0, frame.bottom - density * .3f,
                getWidth(), frame.bottom, mStickyDividerPaint);
        canvas.restore();
        drawStickyShadow(canvas, frame, density);
        canvas.restore();
    }

    private void drawStickyShadow(Canvas canvas, StickyLinesMotion.Frame frame, float density) {
        float height = density;
        int color = mThemeKind == EditorTheme.THEME_DARK ? 0x48000000 : 0x20000000;
        if (height != mStickyShadowHeight || color != mStickyShadowColor) {
            mStickyShadowPaint.setShader(new LinearGradient(0, 0, 0, height,
                    color, 0x00000000, Shader.TileMode.CLAMP));
            mStickyShadowHeight = height;
            mStickyShadowColor = color;
        }
        mStickyShadowPaint.setAlpha(Math.round(255f * Math.min(1f, frame.height() / mLineHeight)));
        canvas.save();
        canvas.translate(0, frame.bottom);
        canvas.drawRect(0, 0, getWidth(), height, mStickyShadowPaint);
        canvas.restore();
    }

    private void jumpToStickyDeclaration(int declarationLine, int sourceLine, float screenX) {
        if (declarationLine < 0 || declarationLine >= lineCount()
                || sourceLine < 0 || sourceLine >= lineCount()) return;
        int row = mFolds.rowOf(sourceLine);
        if (row < 0) return;
        // 在滚动改变横向命中坐标之前, 先确定被点击的那份副本。
        // Resolve the tapped copy before scrolling changes the horizontal hit coordinates.
        int column = mGutterPinned && screenX < mPaddingLeft + mGutterWidth ? 0 : textColumnAt(sourceLine, screenX);
        int target = StickyLinesGeometry.declarationScroll(mStickyModel, mStickyRows, declarationLine,
                minScrollY(), mMaxScrollY, mPaddingTop, stickyViewportTop(),
                getHeight() - mPaddingBottom - mKeyboardInset, mLineHeight);
        scrollTo(getScrollX(), target);
        mStickyMotion.snap(stickyLayout(scrollYPosition()));
        setCursor(sourceLine, column, true);
        requestFocus();
        mLastTapUpTime = 0;
        mLastTapLine = -1;
        postDelayed(mShowKeyboardRunnable, 50);
        invalidate();
    }

    private void drawLineTokens(Canvas canvas, int line, int row, float contentLeft) {
        if (line < 0) return;
        drawLineTokensFrom(canvas, line, 0, contentLeft,
                mPaddingTop + row * mLineHeight + mBaselineOffset);
    }

    private LineEntry styledLine(int line) {
        LineEntry e = getLineEntry(line);
        java.util.List<SyntaxHighlightModel.Span> spans = mSyntaxByLine.get(line);
        java.util.List<MethodUsage> usages = mUnusedMemberNames.get(line);
        if (e.syntaxSpans != spans || e.methodUsages != usages || e.styledRuns == null) {
            e.styledRuns = SyntaxHighlightModel.merge(e.tokens, e.count, spans,
                    mLines.get(line), "Java".equalsIgnoreCase(mLangSpec.name));
            e.styledRuns = MethodUsage.style(e.styledRuns, usages, mLineStart[line]);
            e.syntaxSpans = spans;
            e.methodUsages = usages;
        }
        return e;
    }

    private void drawSyntaxBackgrounds(Canvas canvas, int first, int last, float contentLeft) {
        for (int row = first; row <= last; row++) {
            int line = mFolds.lineOfRow(row);
            if (line < 0) continue;
            float top = mPaddingTop + row * mLineHeight;
            drawSyntaxLineBackground(canvas, line, 0, contentLeft, top);
            if (!isFolded(line)) continue;
            int[] range = mFolds.rangeAt(line);
            if (range == null || range[1] == line) continue;
            int close = FoldTail.closeBraceCol(mLines.get(range[1]), skipOf(range[1]));
            if (close >= 0 && FoldTail.tailAfterClose(mLines.get(range[1]), skipOf(range[1])).length() > 0)
                drawSyntaxLineBackground(canvas, range[1], close + 1,
                        contentLeft + (lineVisualWidth(line) + 4) * mCharWidth, top);
        }
    }

    private void drawSyntaxLineBackground(Canvas canvas, int line, int fromCol, float x, float top) {
        int base = textColToVisualCol(line, fromCol);
        for (SyntaxHighlightModel.Run run : styledLine(line).styledRuns) {
            EditorSyntaxStyle.Style style = mTheme.syntaxStyle(run.kind);
            if (style.backgroundColor == 0 || run.end <= fromCol) continue;
            int start = Math.max(run.start, fromCol), end = Math.min(run.end, lineLength(line));
            if (end <= start) continue;
            mDecoBgPaint.setColor(style.backgroundColor);
            canvas.drawRect(x + (textColToVisualCol(line, start) - base) * mCharWidth, top,
                    x + (textColToVisualCol(line, end) - base) * mCharWidth,
                    top + mLineHeight, mDecoBgPaint);
        }
    }

    /**
     * 从 (line, fromCol) 画到行尾, 起始 x 由调用方给(`startX` 就对应 `fromCol` 那一格)。
     * 折叠块的收尾行尾段就是靠它接在 `{...}` 后面显示的 —— 与整行绘制同一套分词着色, 不另写一份。
     * Draw from (line, fromCol) to the end of the row, with the caller supplying the start
     * x that matches the cell of `fromCol`. This is how a folded block's closing-line tail
     * is shown after `{...}`, using the same token coloring as a full row.
     */
    private void drawLineTokensFrom(Canvas canvas, int line, int fromCol, float startX, float y) {
        LineEntry e = styledLine(line);
        if (e.count == 0) return;
        CharSequence text = mLines.get(line);
        float x = startX;
        int viewW = getWidth();
        int v = 0;
        int baseVisual = textColToVisualCol(line, fromCol);
        for (int k = 0; k < e.styledRuns.size(); k++) {
            SyntaxHighlightModel.Run run = e.styledRuns.get(k);
            int tokenStart = Math.max(run.start, fromCol), tokenEnd = Math.min(run.end, text.length());
            if (tokenEnd <= tokenStart) continue;
            float tx = x + v * mCharWidth;
            // tx 为内容坐标, 与视口右缘比较需补 scrollX;
            // 否则横向滚动后屏幕内的尾部 token 会被提前裁剪(行尾字符缺失)。
            // tx is a content coordinate, so comparing it with the viewport right edge must
            // add scrollX; otherwise trailing tokens inside the screen are clipped early
            // once the view scrolls horizontally and the row-end characters go missing.
            if (tx + mInlineDrawOffsetX > viewW + scrollXPosition()) break;
            EditorSyntaxStyle.Style style = mTheme.syntaxStyle(run.kind);
            int font = style.fontStyle | run.flags;
            Integer fontMask = mSyntaxFontMasks.get(run.kind);
            if (fontMask != null) font = (font & ~fontMask) | mSyntaxFontValues.get(run.kind);
            mTextPaint.setColor((run.flags & MethodUsage.UNUSED_STYLE) != 0
                    ? mTheme.syntaxStyle(EditorSyntaxStyle.Kind.UNUSED_IMPORT).color : syntaxColorOf(run.kind));
            // 合成字重/倾斜保留光标、选区与命中测试所用的单元格度量。
            // 合成斜体在适配固定单元格之后要补足笔画粗细。
            // 下面的边界与字形适配缓存也使用同一个 Paint 字重。
            // Synthetic weight and slant retain the cell metrics used by the caret, selection
            // and hit testing. Synthetic italics get enough ink weight after fitting into
            // fixed cells. The bounds and glyph-fit caches below use the same Paint weight.
            mTextPaint.setFakeBoldText((font & EditorSyntaxStyle.BOLD) != 0);
            mTextPaint.setTextSkewX((font & EditorSyntaxStyle.ITALIC) != 0 ? -0.25f : 0f);
            int before = v;
            boolean hasTab = indexOfTab(text, tokenStart, tokenEnd) >= 0;
            boolean hasWide = indexOfNonAscii(text, tokenStart, tokenEnd) >= 0;
            if ((font & EditorSyntaxStyle.ITALIC) != 0) {
                // 把倾斜后的字形范围适配进同样的源码单元格; 光标、选区、把手与命中测试仍沿用它们原来的 x。
                // Fit the skewed ink into the same source cells, while the caret,
                // selection, handles and hit tests keep using their original x.
                v = drawItalicCells(canvas, e, text, tokenStart, tokenEnd, x, y, v, baseVisual);
            } else if (!hasTab && !hasWide) {
                // 纯 ASCII: 单次绘制(等宽字体真实字宽与单元格一致)。
                // Pure ASCII is drawn in one run, since the real
                // advance of the monospace font matches the cell.
                canvas.drawText(text, tokenStart, tokenEnd, tx, y, mTextPaint);
                v += advanceVisual(text, tokenStart, tokenEnd);
            } else {
                // 含宽字符/tab: 按单元格逐段绘制, 宽字符左对齐自己的 2 列单元格。
                // 光标/选区/命中均按单元格模型计算, 这样光标与字形边界严格对齐,
                // 不会出现"插在中文中间时偏右"的偏差。
                // Text with wide characters or tabs is drawn cell by cell, and a wide
                // character is left-aligned in its own two-column cell. Caret, selection and
                // hit testing all use the cell model, so the caret aligns exactly with glyph
                // boundaries and never drifts right when inserted between Chinese characters.
                int vSeg = v;
                int segStart = tokenStart;
                int j = tokenStart;
                while (j <= tokenEnd) {
                    boolean boundary = (j == tokenEnd);
                    int cnt = 1;
                    if (!boundary) {
                        char c = text.charAt(j);
                        if (c == '\t' || c >= 0x80) {
                            boundary = true;
                            if (Character.isHighSurrogate(c) && j + 1 < tokenEnd
                                    && Character.isLowSurrogate(text.charAt(j + 1))) {
                                cnt = 2;
                            }
                        }
                    }
                    if (boundary) {
                        if (j > segStart) {
                            canvas.drawText(text, segStart, j, x + vSeg * mCharWidth, y, mTextPaint);
                            // 关键: 补上该 ASCII 段占用的单元格数, 否则段后字符全部叠回段起点。
                            // Add the cell count taken by the ASCII run, or every
                            // later character would stack back at the run start.
                            vSeg += (j - segStart);
                        }
                        if (j >= tokenEnd) break;
                        char c = text.charAt(j);
                        if (c == '\t') {
                            vSeg += mTabSize - ((baseVisual + vSeg) % mTabSize);
                            segStart = j + 1;
                            j++;
                        } else {
                            canvas.drawText(text, j, j + cnt, x + vSeg * mCharWidth, y, mTextPaint);
                            vSeg += charVisualWidth(c, j + 1 < tokenEnd ? text.charAt(j + 1) : '\0');
                            segStart = j + cnt;
                            j += cnt;
                        }
                    } else {
                        j++;
                    }
                }
                v = vSeg;
            }
            drawSyntaxEffects(canvas, style, font, x + before * mCharWidth,
                    x + v * mCharWidth, y);
        }
        mTextPaint.setFakeBoldText(false);
        mTextPaint.setTextSkewX(0f);
        // 折叠起始行: 行尾追加灰色省略占位符(行以 { 结尾时补上 }, 显示成 {...}, 同 IDEA)。
        // Fold header row: append a grey ellipsis placeholder at the row end,
        // closing it with } when the row ends in {, shown as {...} as in IDEA.
        if (isFolded(line)) {
            CharSequence lt = mLines.get(line);
            int p = lt.length() - 1;
            while (p >= 0 && (lt.charAt(p) == ' ' || lt.charAt(p) == '\t')) p--;
            mTextPaint.setColor(mTheme.foldIcon);
            if (p >= 0 && lt.charAt(p) == '{') {
                // 行尾 { 重绘为与虚拟 } 同色, 整个 {...} 占位符颜色一致。
                // The trailing { is redrawn in the same color as the
                // virtual }, so the whole {...} placeholder matches.
                int vc = textColToVisualCol(line, p);
                canvas.drawText(lt, p, p + 1, x + vc * mCharWidth, y, mTextPaint);
                canvas.drawText("...}", 0, 4, x + lineVisualWidth(line) * mCharWidth, y, mTextPaint);
            } else {
                canvas.drawText("...", 0, 3, x + lineVisualWidth(line) * mCharWidth, y, mTextPaint);
            }
            // 收尾行 `}` 之后的内容接着显示 —— 折叠区间必须落在合法代码行内,
            // 否则 `}` 后面的代码会被整行藏掉。
            // The content after the closing line's `}` is still shown,
            // so a fold range must end on a legal code line; otherwise
            // the code after the `}` would be hidden with the whole row.
            int[] fr = mFolds.rangeAt(line);
            if (fr != null && fr[1] != line) {
                CharSequence ct = mLines.get(fr[1]);
                int cc = FoldTail.closeBraceCol(ct, skipOf(fr[1]));
                if (cc >= 0 && FoldTail.tailAfterClose(ct, skipOf(fr[1])).length() > 0) {
                    drawLineTokensFrom(canvas, fr[1], cc + 1,
                            x + (lineVisualWidth(line) + 4) * mCharWidth, y);
                }
            }
        }
    }

    private final Rect mItalicInkBounds = new Rect();
    private final SparseArray<ItalicCaretGeometry.Fit> mItalicFits = new SparseArray<>();
    private long mItalicMetricsVersion;
    private static final class ItalicGlyphFit {
        final int end;
        final ItalicCaretGeometry.Fit fit;
        ItalicGlyphFit(int end, ItalicCaretGeometry.Fit fit) { this.end = end; this.fit = fit; }
    }

    private int drawItalicCells(Canvas canvas, LineEntry entry, CharSequence text,
            int start, int end, float x, float y, int visual, int baseVisual) {
        if (entry.glyphChars == null) entry.glyphChars = text.toString().toCharArray();
        if (entry.italicMetricsVersion != mItalicMetricsVersion) {
            if (entry.wideItalicFits != null) entry.wideItalicFits.clear();
            entry.italicMetricsVersion = mItalicMetricsVersion;
        }
        for (int i = start; i < end;) {
            if (text.charAt(i) == '\t') {
                visual += mTabSize - ((baseVisual + visual) % mTabSize);
                i++;
                continue;
            }
            // 绝不拆开代理对, 也不把组合标记与其基字符分开。
            // Never separate a surrogate pair or a combining mark from its base.
            int baseEnd = i + Character.charCount(Character.codePointAt(text, i));
            int next = baseEnd;
            while (next < end) {
                int codePoint = Character.codePointAt(text, next);
                int type = Character.getType(codePoint);
                if (type != Character.NON_SPACING_MARK && type != Character.COMBINING_SPACING_MARK
                        && type != Character.ENCLOSING_MARK) break;
                next += Character.charCount(codePoint);
            }
            next = Math.min(next, end);
            int cells = advanceVisual(text, i, next);
            // 现有编辑器允许光标落在组合簇内部。把这个组合簇的完整字形留在基字符的单元格里,
            // 后面每个标记偏移也就都不重叠, 同时为它们保留排版单元格。
            // The existing editor permits caret offsets inside a combining cluster.
            // Keep the cluster's complete ink inside the base's cells so every
            // later mark offset stays clear too, and reserve their layout cells.
            int inkCells = advanceVisual(text, i, Math.min(baseEnd, end));
            int key = next == i + 1 && text.charAt(i) < 128
                    ? text.charAt(i) | (mTextPaint.isFakeBoldText() ? 256 : 0) : -1;
            ItalicCaretGeometry.Fit fit = key >= 0 ? mItalicFits.get(key) : null;
            int wideKey = i * 2 + (mTextPaint.isFakeBoldText() ? 1 : 0);
            if (key < 0 && entry.wideItalicFits != null) {
                ItalicGlyphFit cached = entry.wideItalicFits.get(wideKey);
                if (cached != null && cached.end == next) fit = cached.fit;
            }
            if (fit == null) {
                // 斜体保持同一套字形: 逐字形适配会让 m/g/W 比 i/t 窄, 看起来像混用了字体。
                // 所有斜体字形共用一个固定比例; 单元格与光标坐标保持不变。
                // Keep one coherent italic face: per-glyph fitting makes m/g/W narrower
                // than i/t and looks like mixed fonts, so every italic glyph shares one
                // fixed ratio while cell and caret coordinates stay unchanged.
                fit = ItalicCaretGeometry.uniform(inkCells * mCharWidth, 0.92f);
                if (key >= 0) mItalicFits.put(key, fit);
                else {
                    if (entry.wideItalicFits == null) entry.wideItalicFits = new SparseArray<>(8);
                    if (entry.wideItalicFits.size() < 128)
                        entry.wideItalicFits.put(wideKey, new ItalicGlyphFit(next, fit));
                }
            }
            float origin = x + visual * mCharWidth;
            if (fit.isIdentity()) {
                canvas.drawText(entry.glyphChars, i, next - i, origin, y, mTextPaint);
            } else {
                canvas.save();
                canvas.translate(origin + fit.offsetX, 0f);
                canvas.scale(fit.scaleX, 1f);
                canvas.drawText(entry.glyphChars, i, next - i, 0f, y, mTextPaint);
                canvas.restore();
            }
            visual += cells;
            i = next;
        }
        return visual;
    }

    private void drawSyntaxEffects(Canvas canvas, EditorSyntaxStyle.Style style, int font,
            float x1, float x2, float baseline) {
        if (x2 <= x1) return;
        if ((font & EditorSyntaxStyle.STRIKE) != 0) {
            mDecoPaint.setColor(mTextPaint.getColor());
            canvas.drawLine(x1, baseline - mTextSize * 0.3f,
                    x2, baseline - mTextSize * 0.3f, mDecoPaint);
        }
        if (style.effectType == EditorSyntaxStyle.EFFECT_NONE) return;
        mDecoPaint.setColor(style.effectColor == 0 ? mTextPaint.getColor() : style.effectColor);
        float density = getResources().getDisplayMetrics().density;
        float y = baseline + mDescentOffset + SQUIGGLE_GAP_DP * density;
        if (style.effectType == EditorSyntaxStyle.EFFECT_UNDERLINE) {
            canvas.drawLine(x1, y, x2, y, mDecoPaint);
        } else {
            Path path = new Path();
            float x = x1, wave = 2f * density;
            path.moveTo(x, y);
            while (x < x2) {
                float next = Math.min(x + wave, x2);
                path.quadTo(x + wave / 2f, y - wave, next, y);
                x = next;
            }
            canvas.drawPath(path, mDecoPaint);
        }
    }

    private int syntaxColorOf(EditorSyntaxStyle.Kind kind) {
        Integer override = mSyntaxColors.get(kind);
        if (override != null) return override;
        for (int type = 0; type < mTokenColorOverride.length; type++) {
            if (SyntaxHighlightModel.lexicalKind(type) == kind && mTokenColorOverride[type] != -1)
                return mTokenColorOverride[type];
        }
        return mTheme.syntaxStyle(kind).color;
    }

    private void drawSelection(Canvas canvas, int first, int last, float contentLeft) {
        if (!hasSelection()) return;
        int[] sel = sortedSelection();
        mSelectionPaint.setColor(mTheme.selectionBg);
        for (int row = first; row <= last; row++) {
            int i = mFolds.lineOfRow(row);
            if (i < 0) continue;
            if (i < sel[0] || i > sel[2]) continue;
            int v1 = 0, v2 = lineVisualWidth(i);
            if (i == sel[0]) v1 = textColToVisualCol(i, sel[1]);
            if (i == sel[2]) v2 = textColToVisualCol(i, sel[3]);
            // 折叠行: 选区跨过这一行时 `{...}` 占位符本身也在选区里, 一起高亮。
            // Folded row: when the selection spans this row the `{...}`
            // placeholder is part of it and is highlighted too.
            if (isFolded(i) && i < sel[2]) v2 = lineVisualWidth(i) + 4;
            if (v1 >= v2) continue;
            float y = mPaddingTop + row * mLineHeight;
            canvas.drawRect(contentLeft + v1 * mCharWidth, y,
                    contentLeft + v2 * mCharWidth, y + mLineHeight,
                    mSelectionPaint);
        }
        // 折叠行右侧的尾段也在选区里时照样要高亮。
        // 尾段的列属于隐藏的收尾行, 上面那圈按可见行画不到它, 所以这里按"占位符之后 + 尾段内偏移"补画。
        // The tail right of the folded row is highlighted as well when it is
        // selected. Its columns belong to the hidden closing line, which the
        // loop above cannot reach because it walks visible rows, so the tail
        // is painted after the placeholder plus its offset inside the tail.
        for (int row = first; row <= last; row++) {
            int i = mFolds.lineOfRow(row);
            if (i < 0) continue;
            if (!isFolded(i)) continue;
            int[] fr = mFolds.rangeAt(i);
            if (fr == null || fr[1] == i || fr[1] < sel[0] || fr[1] > sel[2]) continue;
            int endLine = fr[1];
            int closeCol = FoldTail.closeBraceCol(mLines.get(endLine), skipOf(endLine));
            int tailLen = (closeCol < 0) ? 0
                    : FoldTail.tailAfterClose(mLines.get(endLine), skipOf(endLine)).length();
            if (tailLen <= 0) continue;
            int tailStart = FoldTail.tailStart(closeCol);
            int tailEnd = tailStart + tailLen;
            int c1 = (endLine == sel[0]) ? Math.max(sel[1], tailStart) : tailStart;
            int c2 = (endLine == sel[2]) ? Math.min(sel[3], tailEnd) : tailEnd;
            if (c1 >= c2) continue;
            float base = contentLeft + (lineVisualWidth(i) + 4) * mCharWidth;
            int v1 = textColToVisualCol(endLine, c1) - textColToVisualCol(endLine, tailStart);
            int v2 = textColToVisualCol(endLine, c2) - textColToVisualCol(endLine, tailStart);
            float y = mPaddingTop + row * mLineHeight;
            canvas.drawRect(base + v1 * mCharWidth, y,
                    base + v2 * mCharWidth, y + mLineHeight, mSelectionPaint);
        }
    }

    private void drawLineNumbers(Canvas canvas, int first, int last, float contentLeft) {
        // 行号右对齐(同 IDEA): 贴数字区右缘; 左缘留白 mPaddingLeft(6dp) 对称。
        // Line numbers are right-aligned as in IDEA, flush with the right edge of the
        // number area, and the left margin of mPaddingLeft (6dp) keeps them symmetric.
        float density = getResources().getDisplayMetrics().density;
        float zoneRight = mPaddingLeft + mGutterWidth
                - (foldColumnShown() ? mFoldIndicatorGeometry.reservedWidth : 6f * density);
        float yBase = mPaddingTop + mGutterBaselineOffset;
        for (int row = first; row <= last; row++) {
            int i = mFolds.lineOfRow(row);
            if (i < 0) continue;
            boolean cur = (i == mCurLine);
            mGutterPaint.setColor(cur ? mTheme.gutterTextCurrent : mTheme.gutterText);
            String num = mNumberCache[i];
            float wnum = num.length() * mGutterDigitWidth;
            canvas.drawText(num, zoneRight - wnum, yBase + row * mLineHeight, mGutterPaint);
        }
    }

    /**
     * 折叠指示器: 可折叠行在行号右侧独立列画实心三角(▸/▾), 主题色 foldIcon。
     * Fold indicator: a foldable row draws a solid triangle (▸ or ▾) in its
     * own column right of the line number, using the theme color foldIcon.
     */
    private void drawFoldIndicators(Canvas canvas, int first, int last, float gutterRight) {
        if (!foldColumnShown()) return;
        float cx = mFoldIndicatorGeometry.centerX(gutterRight);
        // 只用一个右向三角(▸), 靠 canvas.rotate 转成展开态(▾) —— 这样才有旋转动画可言
        // (画两个不同形状的三角的话, 形状一变就没法过渡)。Path 在方法外复用, 不在循环里 new。
        // A single right-pointing triangle (▸) is rotated by canvas.rotate into the
        // expanded state (▾), which is what makes the rotation animation possible. The
        // Path is reused outside the loop instead of being allocated per iteration.
        Path path = mFoldArrowPath;
        mFoldIndicatorPaint.setColor(mTheme.foldIcon);
        for (int row = first; row <= last; row++) {
            int line = mFolds.lineOfRow(row);
            if (line < 0) continue;
            if (!isFoldable(line)) continue;
            float cy = mPaddingTop + (row + 0.5f) * mLineHeight;
            float r = mFoldIndicatorGeometry.radius;
            path.reset();
            path.moveTo(-r, -r);
            path.lineTo(r, 0);
            path.lineTo(-r, r);
            path.close();
            canvas.save();
            canvas.translate(cx, cy);
            canvas.rotate(foldArrowRotation(line));
            canvas.drawPath(path, mFoldIndicatorPaint);
            canvas.restore();
        }
    }

    /**
     * 折叠箭头复用同一个 Path(绘制禁每帧分配)。
     * The fold arrow reuses one Path, since drawing must not allocate per frame.
     */
    private final Path mFoldArrowPath = new Path();

    private final Rect mEditingOverlayClip = new Rect();

    /**
     * 行号栏分隔线的右缘, 位于当前内容坐标的画布上。
     * The gutter divider's right edge, in the current content-coordinate canvas.
     */
    private float editingOverlayLeftPx() {
        return mPaddingLeft + mGutterWidth + 1f + (mGutterPinned ? scrollXPosition() : 0f);
    }

    /**
     * 只收紧当前的左裁剪区, 放大镜的缩放采样内部同样如此。
     * Only tighten the current left clip, including inside the scaled magnifier sample.
     */
    private int clipEditingOverlays(Canvas canvas) {
        int saved = canvas.save();
        if (canvas.getClipBounds(mEditingOverlayClip)) {
            canvas.clipRect(Math.max(mEditingOverlayClip.left, editingOverlayLeftPx()),
                    mEditingOverlayClip.top, mEditingOverlayClip.right, mEditingOverlayClip.bottom);
        }
        return saved;
    }

    private void drawCaret(Canvas canvas, float contentLeft) {
        if (!isFocused() || !mCaretOn) return;
        int row = caretRow();
        if (row < 0) return;
        float x = contentLeft + caretVisualCol() * mCharWidth;
        float y = mPaddingTop + row * mLineHeight;
        mSelectionHandleRenderer.drawCaret(canvas, x, y + 2,
                y + mLineHeight - 2, mCaretWidth, mTheme.caretColor);
    }

    /**
     * 光标球位图(资源 draw006f; 缺失时返回 null, 走路径水滴回退)。
     * Caret ball bitmap from the draw006f resource; null
     * when missing, falling back to the path droplet.
     */
    private Bitmap getCaretHandleBitmap() {
        return mSelectionHandleRenderer.caretBitmap();
    }

    /**
     * 选区起始(左)把手位图: draw006e。
     * Selection start (left) handle bitmap: draw006e.
     */
    private Bitmap getSelStartHandleBitmap() {
        return mSelectionHandleRenderer.selectionStartBitmap();
    }

    /**
     * 选区结束(右)把手位图: draw0070。
     * Selection end (right) handle bitmap: draw0070.
     */
    private Bitmap getSelEndHandleBitmap() {
        return mSelectionHandleRenderer.selectionEndBitmap();
    }

    /**
     * 光标下方紧贴的光标球: 优先用 draw006f 位图, 缺失回退路径水滴。
     * Caret ball directly below the caret: the draw006f
     * bitmap when present, otherwise the path droplet.
     */
    private void drawCaretHandle(Canvas canvas, float contentLeft) {
        if (!isFocused() || hasSelection()) return;
        int row = caretRow();
        // 光标行被折叠隐藏: 不画手柄(避免顶部幻影球)。
        // The caret row is hidden by a fold, so no handle is drawn and no phantom ball appears at the top.
        if (row < 0) return;
        float cx = contentLeft + caretVisualCol() * mCharWidth;
        float caretBottom = mPaddingTop + (row + 1) * mLineHeight - 2;
        drawCaretHandleAt(canvas, cx, caretBottom);
    }

    /**
     * 主编辑器和放大镜共用同一位图尺寸与路径水滴，不重复光标可见性判定。
     * The editor and the magnifier share the same bitmap size and
     * path droplet without repeating the caret visibility check.
     */
    private void drawCaretHandleAt(Canvas canvas, float cx, float caretBottom) {
        mSelectionHandleRenderer.drawCaretHandle(canvas, cx, caretBottom, mTheme.selectionHandle);
    }

    /**
     * 光标球命中检测(屏幕坐标)。
     * Caret ball hit test in screen coordinates.
     */
    private boolean caretHandleHitTest(float x, float y) {
        if (!isFocused() || hasSelection()) return false;
        if (x < editingOverlayLeftPx() - scrollXPosition()) return false;
        int row = caretRow();
        // 光标行被折叠隐藏: 无手柄可抓。
        // The caret row is hidden by a fold, so there is no handle to grab.
        if (row < 0) return false;
        float density = getResources().getDisplayMetrics().density;
        float cx = mPaddingLeft + mGutterWidth + mTextLeftGap
                + caretVisualCol() * mCharWidth - scrollXPosition();
        float caretBottom = mPaddingTop + (row + 1) * mLineHeight - 2 - scrollYPosition();
        float top = caretBottom + 1 * density;
        float w, h;
        Bitmap bmp = getCaretHandleBitmap();
        if (bmp != null) {
            float s = 24 * density / bmp.getHeight();
            w = bmp.getWidth() * s;
            h = bmp.getHeight() * s;
        } else {
            w = mHandleRadius * 2f;
            h = mHandleRadius * 2.6f;
        }
        float hit = 8 * density;
        return Math.abs(x - cx) <= w / 2f + hit && y >= top - hit && y <= top + h + hit;
    }

    /**
     * 拖动光标球: 光标跟随手指(带边缘自动滚动)。
     * Drag the caret ball: the caret follows the finger with automatic edge scrolling.
     */
    private void dragCaretTo(MotionEvent ev) {
        if (rememberDragPointer(ev)) moveCaretToDragPoint();
    }

    private void moveCaretToDragPoint() {
        int[] p = dragSelectionPoint(true);
        // 手指下的短行不能把横向滚动中的视口拉回来。
        // A short row under the finger must not pull a horizontally scrolling viewport back.
        boolean suppressed = mSuppressScrollSync;
        mSuppressScrollSync = true;
        try { setCursor(p[0], p[1], true); }
        finally { mSuppressScrollSync = suppressed; }
    }

    /**
     * 触摸分支专用：合法端点负责镜片行锚点和光标，原始触点独立驱动连续取样。
     * Touch-branch only: the legal endpoint drives the lens row anchor and the
     * caret, while the raw touch point drives continuous sampling on its own.
     */
    private void updateCaretMagnifier(MotionEvent ev) {
        boolean dragging = mCaretDrag || mDragHandle != 0 || mInSelectionDrag;
        if (!mMagnifierTouch.move(ev.getPointerCount(), dragging, mTouchMoved)) {
            dismissCaretMagnifier(false);
            return;
        }
        int line = mCurLine, col = mCurCol;
        if (mDragHandle == 1) { line = mAnchorLine; col = mAnchorCol; }
        int[] position = displayPosOf(line, col);
        if (position == null || !isFocused() || !hasWindowFocus() || !isShown()) {
            dismissCaretMagnifier(true);
            return;
        }
        mMagnifierRow = position[0];
        float caretX = contentLeftPx() + position[1] * mCharWidth;
        if (caretX != mMagnifierCaretX
                || mAnchorLine != mMagnifierAnchorLine || mAnchorCol != mMagnifierAnchorCol
                || mCurLine != mMagnifierCurLine || mCurCol != mMagnifierCurCol
                || scrollXPosition() != mMagnifierScrollX || scrollYPosition() != mMagnifierScrollY) {
            mMagnifierSampleDirty = true;
        }
        mMagnifierCaretX = caretX;
        mMagnifierAnchorLine = mAnchorLine; mMagnifierAnchorCol = mAnchorCol;
        mMagnifierCurLine = mCurLine; mMagnifierCurCol = mCurCol;
        mMagnifierScrollX = scrollXPosition(); mMagnifierScrollY = scrollYPosition();
        trackCaretMagnifierDrawing();
        if (mCaretMagnifier == null) mCaretMagnifier = new CaretMagnifierPopup(getContext());
        dismissSelectionActions(false);
        // 每个MOVE只更新最新手指目标；同帧多次MOVE合并，镜片在空白区仍连续跟手。
        // Each MOVE updates only the latest finger target and MOVEs within one frame
        // are merged, so the lens keeps following the finger through blank areas.
        mMagnifierMotion.target(ev.getX(), ev.getY(), SystemClock.uptimeMillis());
        scheduleCaretMagnifierFrame();
    }

    private void scheduleCaretMagnifierFrame() {
        if (mMagnifierFramePosted) return;
        mMagnifierFramePosted = true;
        postOnAnimation(mMagnifierFrame);
    }

    private void renderCaretMagnifierFrame() {
        if (!mMagnifierTouch.isActive() || !isFocused() || !hasWindowFocus() || !isShown()) {
            dismissCaretMagnifier(true);
            return;
        }
        boolean moving = mMagnifierMotion.advance(SystemClock.uptimeMillis());
        float fingerX = mMagnifierMotion.x(), fingerY = mMagnifierMotion.y();
        if (!mMagnifierSampleFingerKnown || fingerX != mMagnifierSampleFingerX
                || fingerY != mMagnifierSampleFingerY) {
            mMagnifierSampleFingerKnown = true;
            mMagnifierSampleFingerX = fingerX; mMagnifierSampleFingerY = fingerY;
            mMagnifierSampleDirty = true;
        }
        trackCaretMagnifierDrawing();
        float lineTop = mPaddingTop + mMagnifierRow * mLineHeight - scrollYPosition();
        int visibleTop = stickyContentTop();
        if (lineTop < visibleTop || lineTop + mLineHeight > getHeight() - mPaddingBottom - mKeyboardInset) {
            mCaretMagnifier.dismiss();
            if (moving) scheduleCaretMagnifierFrame();
            return;
        }
        mCaretMagnifier.show(this, fingerX, lineTop,
                mTopOverlayHeight > 0 ? visibleTop : Integer.MIN_VALUE,
                mTheme.background, mTheme.gutterDivider, mMagnifierSampleDirty, mMagnifierRenderer);
        mMagnifierSampleDirty = false;
        if (moving) scheduleCaretMagnifierFrame();
    }

    private void trackCaretMagnifierDrawing() {
        int handle = caretMagnifierHandleKind();
        if (mMagnifierSyntaxSnapshot != mSyntaxByLine || mMagnifierThemeSnapshot != mTheme
                || mMagnifierDiagnosticsSnapshot != mDiagnosticsGeneration
                || mMagnifierHandleSnapshot != handle
                || mMagnifierScrollX != scrollXPosition() || mMagnifierScrollY != scrollYPosition()) {
            mMagnifierSyntaxSnapshot = mSyntaxByLine;
            mMagnifierThemeSnapshot = mTheme;
            mMagnifierDiagnosticsSnapshot = mDiagnosticsGeneration;
            mMagnifierHandleSnapshot = handle;
            mMagnifierScrollX = scrollXPosition(); mMagnifierScrollY = scrollYPosition();
            mMagnifierSampleDirty = true;
        }
    }

    /**
     * 光标水滴或当前移动的选区端点；长按选区移动端可在起止两侧切换。
     * The caret droplet or the selection endpoint being moved; a long
     * press on a selection endpoint switches it between the two sides.
     */
    private int caretMagnifierHandleKind() {
        if (!isFocused() || !mMagnifierTouch.isActive()) return 0;
        if (!hasSelection()) return 1;
        if (mDragHandle == 1) return 2;
        if (mDragHandle == 2) return 3;
        if (mInSelectionDrag)
            return comparePos(mCurLine, mCurCol, mAnchorLine, mAnchorCol) <= 0 ? 2 : 3;
        return 0;
    }

    private Bitmap caretMagnifierSelectionBitmap(int handle) {
        Bitmap start = getSelStartHandleBitmap(), end = getSelEndHandleBitmap();
        return start != null && end != null ? (handle == 2 ? start : end) : null;
    }

    private void dismissCaretMagnifier(boolean cancelTouch) {
        // View 构造期间也可能派发可见性回调，字段尚未初始化时无需清会话。
        // A visibility callback may fire during View construction, when the
        // fields are not initialized yet and no session needs clearing.
        if (cancelTouch && mMagnifierTouch != null) mMagnifierTouch.cancel();
        if (mMagnifierMotion != null) mMagnifierMotion.cancel();
        if (mMagnifierFrame != null) removeCallbacks(mMagnifierFrame);
        mMagnifierFramePosted = false;
        mMagnifierSampleDirty = true;
        mMagnifierSampleFingerKnown = false;
        if (mCaretMagnifier != null) mCaretMagnifier.dismiss();
    }

    /**
     * 与主编辑画面共用高亮/装饰/折叠绘制，只绘制小采样覆盖的行，不递归调用 draw/onDraw。
     * Shares highlight, decoration and fold drawing with the main editor, painting only
     * the rows the small sample covers and never calling draw or onDraw recursively.
     */
    private void drawCaretMagnifierSample(Canvas canvas, int width, int height, float zoom) {
        float caretTop = mPaddingTop + mMagnifierRow * mLineHeight + 2;
        float caretBottom = mPaddingTop + (mMagnifierRow + 1) * mLineHeight - 2;
        int handle = caretMagnifierHandleKind();
        float density = getResources().getDisplayMetrics().density;
        float sourceX = mMagnifierMotion.x() + scrollXPosition();
        float sourceY = mMagnifierMotion.y() + scrollYPosition();
        if (mCaretDrag || mDragHandle != 0) {
            sourceX -= mGrabDx;
        }
        // 以代码和真实光标约束取样；保持镜片倍率，水滴超出镜片时自然裁切。
        // The sample is bounded by the code and the real caret; the lens scale is
        // preserved and the droplet is clipped naturally when it leaves the lens.
        float inset = 2f * density / zoom;
        mMagnifierSourceX = CaretMagnifierGeometry.sampleCenter(sourceX,
                mMagnifierCaretX, mMagnifierCaretX + mCaretWidth, width / (2f * zoom), inset);
        mMagnifierSourceY = CaretMagnifierGeometry.sampleCenterY(sourceY,
                mCaretDrag || mDragHandle != 0 ? mGrabDy : 0f,
                caretTop, caretBottom, height / (2f * zoom), inset);
        canvas.translate(width / 2f, height / 2f);
        canvas.scale(zoom, zoom);
        canvas.translate(-mMagnifierSourceX, -mMagnifierSourceY);
        float halfHeight = height / (2f * zoom);
        int first = Math.max(0, (int) Math.floor((mMagnifierSourceY - halfHeight
                - mPaddingTop) / Math.max(1, mLineHeight)));
        int last = Math.min(visibleCount() - 1, (int) Math.ceil((mMagnifierSourceY + halfHeight
                - mPaddingTop) / Math.max(1, mLineHeight)));
        float left = contentLeftPx();
        int row = caretRow();
        mCurrentLinePaint.setColor(mTheme.currentLineBg);
        canvas.drawRect(mMagnifierSourceX - width / zoom, mPaddingTop + row * mLineHeight,
                mMagnifierSourceX + width / zoom, mPaddingTop + (row + 1) * mLineHeight,
                mCurrentLinePaint);
        drawMethodUsages(canvas, first, last, left);
        drawSyntaxBackgrounds(canvas, first, last, left);
        drawSelection(canvas, first, last, left);
        drawBgDecorations(canvas, first, last, left);
        drawBlockGuides(canvas, first, last, left);
        for (int r = first; r <= last; r++) drawLineTokens(canvas, mFolds.lineOfRow(r), r, left);
        drawLineDecorations(canvas, first, last, left);
        drawBracketMatch(canvas, first, last, left);
        int saved = canvas.save();
        if (mGutterPinned) canvas.translate(scrollXPosition(), 0);
        float gutterRight = mPaddingLeft + mGutterWidth;
        mGutterPaint.setColor(mTheme.gutterBackground);
        canvas.drawRect(0, mMagnifierSourceY - halfHeight, gutterRight,
                mMagnifierSourceY + halfHeight, mGutterPaint);
        drawLineNumbers(canvas, first, last, left);
        drawFoldIndicators(canvas, first, last, gutterRight);
        mGutterPaint.setColor(mTheme.gutterDivider);
        canvas.drawRect(gutterRight, mMagnifierSourceY - halfHeight, gutterRight + 1,
                mMagnifierSourceY + halfHeight, mGutterPaint);
        canvas.restoreToCount(saved);
        int overlaySave = clipEditingOverlays(canvas);
        drawComposingUnderline(canvas, first, last, left);
        // 拖动端点不受闪烁计时影响；实际水滴沿用主编辑器绘制并由镜片裁切。
        // A dragged endpoint ignores the blink timer, and the droplet
        // comes from the main editor's drawing and is clipped by the lens.
        mSelectionHandleRenderer.drawCaret(canvas, mMagnifierCaretX, caretTop,
                caretBottom, mCaretWidth, mTheme.caretColor);
        if (handle == 1) drawCaretHandleAt(canvas, mMagnifierCaretX, caretBottom);
        else if (handle != 0) {
            Bitmap bitmap = caretMagnifierSelectionBitmap(handle);
            if (bitmap != null)
                drawSelectionHandleBitmapAt(canvas, mMagnifierCaretX, caretBottom + 2f, bitmap, handle == 2);
            else drawSelectionHandleCircleAt(canvas, mMagnifierCaretX, caretBottom + 2f, 6f * density);
        }
        canvas.restoreToCount(overlaySave);
    }

    private void drawComposingUnderline(Canvas canvas, int first, int last, float contentLeft) {
        if (mCompStart < 0 || mCompEnd <= mCompStart) return;
        int l1 = lineOf(mCompStart), l2 = lineOf(mCompEnd - 1);
        int c1 = mCompStart - mLineStart[l1];
        int c2 = (mCompEnd - 1) - mLineStart[l2] + 1;
        mComposePaint.setColor(mTheme.caretColor);
        for (int row = first; row <= last; row++) {
            int i = mFolds.lineOfRow(row);
            if (i < 0) continue;
            if (i < l1 || i > l2) continue;
            int va = (i == l1) ? textColToVisualCol(i, c1) : 0;
            int vb = (i == l2) ? textColToVisualCol(i, c2) : lineVisualWidth(i);
            if (va >= vb) continue;
            float y = mPaddingTop + (row + 1) * mLineHeight - 3;
            canvas.drawRect(contentLeft + va * mCharWidth, y,
                    contentLeft + vb * mCharWidth, y + 2, mComposePaint);
        }
    }

    private void drawSelectionHandles(Canvas canvas, float contentLeft) {
        if (!hasSelection()) return;
        int[] sel = sortedSelection();
        Bitmap startBmp = getSelStartHandleBitmap();
        Bitmap endBmp = getSelEndHandleBitmap();
        if (startBmp != null && endBmp != null) {
            // 起始: 图标右缘对齐选区起始左缘; 末尾: 图标左缘对齐选区末尾右缘。
            // At the selection start the icon's right edge aligns with the start's left
            // edge; at the end the icon's left edge aligns with the end's right edge.
            drawSelHandleBmp(canvas, contentLeft, sel[0], sel[1], startBmp, true);
            drawSelHandleBmp(canvas, contentLeft, sel[2], sel[3], endBmp, false);
        } else {
            float r = 6 * getResources().getDisplayMetrics().density;
            drawHandle(canvas, contentLeft, sel[0], sel[1], r);
            drawHandle(canvas, contentLeft, sel[2], sel[3], r);
        }
    }

    /**
     * 位图选区把手: 行下方绘制(位图已裁剪无透明边距, 直接图边缘对齐)。
     * alignRight=true(起始): 图右缘贴选区起始左缘, 整体在边界左侧;
     * alignRight=false(末尾): 图左缘贴选区末尾右缘, 整体在边界右侧。
     * Bitmap selection handle drawn below the row, with the icon edges aligned directly
     * because the bitmap is cropped without transparent margins. With alignRight=true
     * the start handle's right edge touches the selection start's left edge and the
     * icon sits left of the boundary; with alignRight=false the end handle's left edge
     * touches the selection end's right edge and the icon sits right of it.
     */
    private void drawSelHandleBmp(Canvas canvas, float contentLeft,
            int line, int col, Bitmap bmp, boolean alignRight) {
        int[] p = displayPosOf(line, col);
        // 这个位置没被显示(折叠块中间行): 不画把手。
        // The position is not displayed, being a hidden row inside a fold, so no handle is drawn.
        if (p == null) return;
        float x = contentLeft + p[1] * mCharWidth;
        float lineBottom = mPaddingTop + (p[0] + 1) * mLineHeight;
        drawSelectionHandleBitmapAt(canvas, x, lineBottom, bmp, alignRight);
    }

    private void drawSelectionHandleBitmapAt(Canvas canvas, float x, float lineBottom,
            Bitmap bmp, boolean alignRight) {
        mSelectionHandleRenderer.drawSelectionBitmap(canvas, x, lineBottom, bmp, alignRight);
    }

    private void drawHandle(Canvas canvas, float contentLeft, int line, int col, float r) {
        int[] p = displayPosOf(line, col);
        if (p == null) return;
        float x = contentLeft + p[1] * mCharWidth;
        float y = mPaddingTop + (p[0] + 1) * mLineHeight;
        drawSelectionHandleCircleAt(canvas, x, y, r);
    }

    private void drawSelectionHandleCircleAt(Canvas canvas, float x, float y, float r) {
        mSelectionHandleRenderer.drawSelectionCircle(canvas, x, y, r, mTheme.selectionHandle);
    }

    // 触摸 / 手势。
    // Touch and gestures.
    /**
     * 使用与选区绘制相同的范围，避免多行选区右侧空白被误认成选中内容。
     * Use the same range as selection drawing so trailing whitespace
     * right of a multi-line selection is not taken for selected content.
     */
    private boolean selectionContainsScreenPoint(float x, float y) {
        if (!hasSelection() || mLineHeight <= 0 || mCharWidth <= 0f) return false;
        int row = (int) Math.floor((y - mPaddingTop + scrollYPosition()) / (float) mLineHeight);
        if (row < 0 || row >= visibleCount()) return false;
        int line = mFolds.lineOfRow(row);
        if (line < 0) return false;
        int[] sel = sortedSelection();
        float visualX = (x + scrollXPosition() - contentLeftPx()) / mCharWidth;
        if (line >= sel[0] && line <= sel[2]) {
            int start = line == sel[0] ? textColToVisualCol(line, sel[1]) : 0;
            int end = line == sel[2] ? textColToVisualCol(line, sel[3]) : lineVisualWidth(line);
            if (isFolded(line) && line < sel[2]) end = lineVisualWidth(line) + 4;
            if (start < end && visualX >= start && visualX < end) return true;
        }
        // 折叠块收尾行的代码尾段画在开行右侧，命中范围也须使用那段的可见位置。
        // A folded block's closing-line tail is drawn right of the
        // header row, so hit testing must use that visible position too.
        if (!isFolded(line)) return false;
        int[] fold = mFolds.rangeAt(line);
        if (fold == null || fold[1] == line || fold[1] < sel[0] || fold[1] > sel[2]) return false;
        int endLine = fold[1];
        int closeCol = FoldTail.closeBraceCol(mLines.get(endLine), skipOf(endLine));
        int tailLen = closeCol < 0 ? 0
                : FoldTail.tailAfterClose(mLines.get(endLine), skipOf(endLine)).length();
        if (tailLen <= 0) return false;
        int tailStart = FoldTail.tailStart(closeCol);
        int first = endLine == sel[0] ? Math.max(sel[1], tailStart) : tailStart;
        int last = endLine == sel[2] ? Math.min(sel[3], tailStart + tailLen) : tailStart + tailLen;
        if (first >= last) return false;
        int base = lineVisualWidth(line) + 4 - textColToVisualCol(endLine, tailStart);
        return visualX >= base + textColToVisualCol(endLine, first)
                && visualX < base + textColToVisualCol(endLine, last);
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN && !mInlineTouchTracking) pauseInlineCompletion();
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_UP
                || action == MotionEvent.ACTION_CANCEL || ev.getPointerCount() > 1)
            stopDragAutoScroll();
        if (ev.getActionMasked() == MotionEvent.ACTION_DOWN)
            mStickyMotion.beginScroll(scrollYPosition(), SystemClock.uptimeMillis());
        if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) cancelPendingCaretCenter();
        // 在文本检测器排定选区/长按之前, 先接管整个固定行手势。
        // Capture the entire sticky gesture before text
        // detectors can schedule selection or a long press.
        if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
            mStickyTouch = false;
            StickyLinesMotion.Frame frame = stickyFrame();
            StickyLinesMotion.Row row = frame.hitAt(ev.getY());
            boolean stickyMask = frame.covers(ev.getY())
                    || (!frame.rows.isEmpty() && ev.getY() >= mTopOverlayHeight && ev.getY() < frame.top);
            if (!mInlineSourceTouch && stickyMask && !paramInfoHitTest(ev.getX(), ev.getY())
                    && !scrollBarHitTest(ev.getX())) {
                mStickyTouch = true;
                mStickyTouchMoved = false;
                mStickyPressedLine = row == null ? -1 : row.sourceLine;
                mStickyTargetLine = row == null ? -1 : row.declarationLine;
                mStickyDownX = ev.getX(); mStickyDownY = ev.getY();
                mScroller.forceFinished(true);
                dismissCaretMagnifier(true);
                MotionEvent cancel = MotionEvent.obtain(ev);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                mGestureDetector.onTouchEvent(cancel);
                cancel.recycle();
            }
        }
        if (mStickyTouch) {
            boolean wasScaling = mScaleDetector.isInProgress();
            boolean pinchCaptured = mScaleDetector.onTouchEvent(ev);
            if (pinchCaptured) continueScrollAfterPinch(ev, wasScaling);
            float dx = ev.getX() - mStickyDownX, dy = ev.getY() - mStickyDownY;
            if (ev.getPointerCount() > 1 || dx * dx + dy * dy > mTouchSlopSq)
                mStickyTouchMoved = true;
            if (ev.getActionMasked() == MotionEvent.ACTION_UP) {
                StickyLinesMotion.Row row = stickyFrame().hitAt(ev.getY());
                int target = mStickyTargetLine;
                boolean click = !mStickyTouchMoved && target >= 0 && row != null
                        && row.declarationLine == target && row.sourceLine == mStickyPressedLine;
                mStickyTouch = false;
                mStickyPressedLine = -1;
                if (click) { performClick(); jumpToStickyDeclaration(target, row.sourceLine, ev.getX()); }
            } else if (ev.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                mStickyTouch = false;
                mStickyPressedLine = -1;
            }
            invalidate();
            return true;
        }
        if (ev.getPointerCount() > 1) dismissCaretMagnifier(true);
        boolean wasPinching = mScaleDetector.isCaptured();
        boolean wasScaling = mScaleDetector.isInProgress();
        if (mScaleDetector.onTouchEvent(ev)) {
            // 保持点击/长按处于取消状态, 但让存活下来的指针继续滚动。
            // 原生待处理的长按只取消一次, 不恢复过期的拖动/点击。
            // Keep taps and long presses canceled, but let the surviving pointer scroll.
            // Cancel pending native long presses once instead of resuming a stale drag or tap.
            if (!wasPinching) {
                MotionEvent cancel = MotionEvent.obtain(ev);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                mGestureDetector.onTouchEvent(cancel);
                cancel.recycle();
            }
            stopDragAutoScroll();
            mDragHandle = 0;
            mInSelectionDrag = false;
            mCaretDrag = false;
            mScrollBarDrag = false;
            mParamInfoTouch = false;
            mFoldTap = false;
            mFoldStartTap = -1;
            mFoldEndTap = -1;
            mFoldEndTapCol = -1;
            mSelectionKeyboardTap = false;
            mMethodUsageTouch = false;
            mMethodUsagePressed = null;
            dismissCaretMagnifier(true);
            // 特征手势一直被捕获到 UP/CANCEL, 包括第二根手指; 结束捏合绝不能变成一次文本点击。
            // Keep a signature gesture captured until UP or CANCEL, including
            // a second finger, so finishing a pinch never becomes a text tap.
            mTouchMoved = true;
            continueScrollAfterPinch(ev, wasScaling);
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                mLongPressed = false;
                scheduleSelectionActionsUpdate();
                invalidate();
            }
            return true;
        }
        // 手势检测器要始终喂事件：拖选区、拖把手或弹窗时跳喂，内部状态会和实际不一致
        // (按下时刻、长按定时器)与真实手势脱节, 下一次点击会被当成同一次手势而提前触发长按选词。
        // 现在改为始终喂, 由回调按拖动状态短路。
        // Gesture detectors must always be fed: skipping events while dragging a selection, a
        // handle or a popup desynchronizes their press time and long-press timer from the real
        // gesture, and the next tap is then treated as the same gesture and triggers word selection
        // early. Events are therefore always fed, and callbacks short-circuit on the drag state.
        mGestureDetector.onTouchEvent(ev);

        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                dismissCaretMagnifier(true);
                mMagnifierTouch.beginTouch();
                mScroller.forceFinished(true);
                // 新手势: 重新定向。
                // A new gesture re-decides the axis.
                mScrollLock = ScrollAxisLock.UNDECIDED;
                mDownX = ev.getX();
                mDownY = ev.getY();
                mLastScrollTouchX = mDownX;
                mLastScrollTouchY = mDownY;
                mTouchScrolling = false;
                mTouchMoved = false;
                mLongPressed = false;
                mSelectionKeyboardTap = false;
                mMethodUsageTouch = false;
                mMethodUsagePressed = null;
                // 参数提示框必须消费按下事件: 否则会穿透到后面的文本并把光标点过去。
                // The parameter popup must consume the DOWN event, or
                // it falls through to the text and moves the caret.
                if (!mInlineSourceTouch && mParamInfoOpen && paramInfoHitTest(mDownX, mDownY)) {
                    mParamInfoTouch = true;
                    mParamInfoDownScrollPx = mParamInfoScrollPx;
                    return true;
                }
                mParamInfoTouch = false;
                mGoalCol = -1;   // 点击落点: 目标列重置。 / A tap resets the goal column.
                if (mCompletionOpen) closeCompletion();
                // 选区把手优先于滚动条和折叠热区，尤其是右边缘与下一行行号区。
                // Selection handles take precedence over the scrollbar and the fold hot
                // zone, especially on the right edge and the next row's gutter area.
                int handle = mInlineSourceTouch ? 0 : handleHitTest(mDownX, mDownY);
                if (handle != 0) {
                    int[] sel = sortedSelection();
                    // 长按反向扩选时 cur 在前；拖动算法需要先恢复起点/终点顺序。
                    // A long press selecting backwards leaves cur first, so the
                    // drag algorithm restores the start and end order first.
                    mAnchorLine = sel[0];
                    mAnchorCol = sel[1];
                    mCurLine = sel[2];
                    mCurCol = sel[3];
                    mDragHandle = handle;
                    mSelectionActionsAnchor = handle;
                    scheduleSelectionActionsUpdate();
                    int al = (handle == 1) ? sel[0] : sel[2];
                    int ac = (handle == 1) ? sel[1] : sel[3];
                    mGrabDx = mDownX - boundaryScreenX(al, ac);
                    mGrabDy = mDownY - lineBottomScreenY(al);
                    return true;
                }
                if (!mInlineSourceTouch && scrollBarHitTest(mDownX)) {
                    mScrollBarDrag = true;
                    dragScrollBarTo(mDownY);
                    return true;
                }
                if (beginMethodUsageTouch(mDownX, mDownY)) return true;
                // 键盘收起时轻点已高亮的内容只恢复输入会话；把手仍可拖动。
                // With the keyboard hidden, a tap on highlighted content only
                // resumes the input session, and the handles stay draggable.
                if (!isKeyboardVisibleNow() && hasSelection()
                        && handleHitTest(mDownX, mDownY) == 0
                        && selectionContainsScreenPoint(mDownX, mDownY)) {
                    mSelectionKeyboardTap = true;
                    return true;
                }
                if (captureFoldTap(mDownX, mDownY)) return true;
                if (!mInlineSourceTouch && caretHandleHitTest(mDownX, mDownY)) {
                    mCaretDrag = true;
                    int ccol = Math.min(mCurCol, lineLength(mCurLine));
                    mGrabDx = mDownX - boundaryScreenX(mCurLine, ccol);
                    mGrabDy = mDownY - lineBottomScreenY(mCurLine);
                    return true;
                }
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                float dx = ev.getX() - mDownX, dy = ev.getY() - mDownY;
                if (mParamInfoTouch) {
                    if (dx * dx + dy * dy > mTouchSlopSq) mTouchMoved = true;
                    if (mTouchMoved) {
                        mParamInfoScrollPx = CompletionPopupGeometry.horizontalScrollPx(
                                mParamInfoDownScrollPx - dx, mParamInfoContentW, mParamInfoViewportW);
                        invalidate();
                    }
                    return true;
                }
                if (!mTouchMoved && dx * dx + dy * dy > mTouchSlopSq) {
                    mTouchMoved = true;
                }
                if (mMethodUsageTouch) updateMethodUsageTouch(ev.getX(), ev.getY());
                if (mScrollBarDrag) {
                    dragScrollBarTo(ev.getY());
                    return true;
                }
                if (mDragHandle != 0) {
                    dragHandleTo(ev);
                    updateCaretMagnifier(ev);
                    return true;
                }
                if (mInSelectionDrag) {
                    // 长按只选中内容；本次手势松开后才能通过把手调整选区。
                    // A long press only selects the content, and the selection
                    // is adjustable through the handles once this gesture lifts.
                    if (mLongPressed) return true;
                    extendSelectionTo(ev);
                    updateCaretMagnifier(ev);
                    return true;
                }
                if (mCaretDrag) {
                    dragCaretTo(ev);
                    updateCaretMagnifier(ev);
                    return true;
                }
                scrollByTouch(ev.getX(), ev.getY());
                return true;
            }
            case MotionEvent.ACTION_UP: {
                dismissCaretMagnifier(true);
                if (mInlineSourceTouch && !mInlineTouchTracking && !mTouchMoved && !mLongPressed
                        && mDragHandle == 0 && !mCaretDrag) captureFoldTap(ev.getX(), ev.getY());
                if (mParamInfoTouch) {
                    // 本次手势已被提示框消费。
                    // This gesture has been consumed by the popup.
                    mParamInfoTouch = false;
                    if (!mTouchMoved && paramInfoHitTest(ev.getX(), ev.getY())) cycleParameterInfo();
                    return true;
                }
                if (mScrollBarDrag) {
                    mScrollBarDrag = false;
                    invalidate(); // 滑块从拖动蓝还原为深灰。 / The thumb returns from drag blue to dark grey.
                    return true;
                }
                if (mMethodUsageTouch) {
                    finishMethodUsageTouch(ev.getX(), ev.getY());
                    return true;
                }
                if (!mTouchMoved && mSelectionKeyboardTap && !mLongPressed) {
                    focusSelectionAndShowKeyboard();
                } else if (!mTouchMoved && mFoldStartTap >= 0) {
                    // 点折叠块(已展开): 光标落到 { 之后。
                    // A tap on an expanded block places the caret after {.
                    placeFoldStartCaret(mFoldStartTap);
                } else if (!mTouchMoved && mFoldEndTap >= 0) {
                    // 点折叠行 {...} 之后: 光标放到块末尾 } 之后; 点在尾段里则落在那一列上。
                    // A tap after a folded row's {...} places the caret after the
                    // block-end }; a tap inside the tail lands on that column.
                    placeFoldEndCaret(mFoldEndTap,
                            mFoldEndTapCol >= 0 ? mFoldEndTapCol : foldEndCol(mFoldEndTap), true);
                    mFoldEndTapCol = -1;
                } else if (!mTouchMoved && (mDragHandle != 0 || mCaretDrag) && !mLongPressed
                        && !mFoldTap) {
                    // 落在选区把手/光标球上但没有拖动: 按普通单击处理 —— 定位到点击处并清除选区。
                    // A tap on a selection handle or the caret ball without a drag behaves like an
                    // ordinary click: it positions the caret at the tap and clears the selection.
                    handleTapUp(ev);
                } else if (!mTouchMoved && mDragHandle == 0 && !mInSelectionDrag && !mCaretDrag
                        && !mLongPressed && !mFoldTap) {
                    // 抬手立即定位光标, 不等 GestureDetector 的 300ms 双击超时。
                    // UP places the caret immediately instead of waiting
                    // for the 300ms double-tap timeout of GestureDetector.
                    handleTapUp(ev);
                }
                mDragHandle = 0;
                mInSelectionDrag = false;
                mLongPressed = false;
                mCaretDrag = false;
                mFoldTap = false;
                mSelectionKeyboardTap = false;
                mFoldEndTap = -1;
                mFoldStartTap = -1;
                scheduleSelectionActionsUpdate();
                return true;
            }
            case MotionEvent.ACTION_CANCEL: {
                mMethodUsageTouch = false;
                mMethodUsagePressed = null;
                dismissCaretMagnifier(true);
                mParamInfoTouch = false;
                mDragHandle = 0;
                mInSelectionDrag = false;
                mLongPressed = false;
                mCaretDrag = false;
                mFoldTap = false;
                mSelectionKeyboardTap = false;
                mFoldEndTap = -1;
                mFoldStartTap = -1;
                mScrollBarDrag = false;
                invalidate(); // 拖动中取消: 滑块还原深灰。 / A cancelled drag returns the thumb to dark grey.
                scheduleSelectionActionsUpdate();
                return true;
            }
        }
        return super.onTouchEvent(ev);
    }

    /**
     * 以存活的手指重新定基准, 不复活捏合前的点击或把手拖动。
     * Rebase at the surviving finger, without reviving pre-pinch taps or handle drags.
     */
    private void continueScrollAfterPinch(MotionEvent event, boolean wasScaling) {
        int action = event.getActionMasked();
        if (wasScaling && !mScaleDetector.isInProgress()
                && action == MotionEvent.ACTION_POINTER_UP && event.getPointerCount() == 2) {
            int remaining = event.getActionIndex() == 0 ? 1 : 0;
            mDownX = mLastScrollTouchX = event.getX(remaining);
            mDownY = mLastScrollTouchY = event.getY(remaining);
            mScrollLock = ScrollAxisLock.UNDECIDED;
            mTouchScrolling = true;
            mTouchMoved = true;
            mLongPressed = false;
        } else if (!mScaleDetector.isInProgress() && action == MotionEvent.ACTION_MOVE
                && event.getPointerCount() == 1) {
            scrollByTouch(event.getX(), event.getY());
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            mTouchScrolling = false;
        }
    }

    /**
     * 是否正处于"手势拖动"状态(把手/选区/光标球/滚动条/缩放), 手势回调据此短路。
     * Whether a gesture drag is active (handle, selection, caret ball,
     * scrollbar or zoom), which lets gesture callbacks short-circuit.
     */
    private boolean isGestureDragging() {
        return mStickyTouch || mDragHandle != 0 || mInSelectionDrag || mCaretDrag || mScrollBarDrag
                || mParamInfoTouch || mScaleDetector.isInProgress();
    }

    /**
     * 正文滚动使用很小的抖动阈值, 并保留每一个小数像素。
     * Body scrolling uses a small jitter threshold and retains every fractional pixel.
     */
    private void scrollByTouch(float x, float y) {
        float dx = x - mDownX, dy = y - mDownY;
        if (!mTouchScrolling && dx * dx + dy * dy <= mScrollTouchSlop * mScrollTouchSlop) return;
        mTouchScrolling = true;
        mTouchMoved = true;
        if (mInlineTouchTracking) mInlineTouchScrolled = true;
        if (mCompletionOpen) closeCompletion();
        mScrollLock = ScrollAxisLock.decide(mScrollLock, dx, dy, mDiagonalScroll, mScrollTouchSlop);
        double targetX = getScrollX() + mScrollRemainderX
                + (ScrollAxisLock.allowX(mScrollLock) ? mLastScrollTouchX - x : 0);
        double targetY = getScrollY() + mScrollRemainderY
                + (ScrollAxisLock.allowY(mScrollLock) ? mLastScrollTouchY - y : 0);
        mLastScrollTouchX = x;
        mLastScrollTouchY = y;
        boolean previous = mStickyUserScroll;
        mStickyUserScroll = true;
        try { scrollToPosition(Math.max(0, Math.min(targetX, mMaxScrollPositionX)),
                Math.max(minScrollY(), Math.min(targetY, mMaxScrollPositionY))); }
        finally { mStickyUserScroll = previous; }
        invalidate();
    }

    /**
     * 预览手势把折叠推迟到抬手, 免得行号栏滚动顺带切换了折叠。
     * Preview gestures defer folding until release so a gutter scroll cannot toggle a fold.
     */
    private boolean captureFoldTap(float x, float y) {
        int line = foldChevronAt(x, y);
        if (line >= 0) {
            mFoldTap = true; toggleFold(line);
            return true;
        }
        line = foldPlaceholderAt(x, y);
        if (line >= 0) {
            mFoldTap = true; toggleFold(line); mFoldStartTap = line;
            return true;
        }
        line = foldEndZoneAt(x, y);
        if (line >= 0) { mFoldEndTap = line; return true; }
        return false;
    }

    /**
     * 单击立即放光标; 双击=两次点击落在同一词上(时间/距离/同词三重判定)。
     * A single tap places the caret at once; a double tap means two taps
     * on the same word, judged by time, distance and word identity.
     */
    private void focusSelectionAndShowKeyboard() {
        // 保持锚点和光标不动，IME 仍能读取选区并执行复制、剪切、粘贴。
        // Keep the anchor and caret in place so the IME can
        // still read the selection and copy, cut or paste.
        mLastTapUpTime = 0;
        mLastTapLine = -1;
        mLastTapWordStart = mLastTapWordEnd = -1;
        requestFocus();
        notifyIME();
        removeCallbacks(mShowSelectionKeyboardRunnable);
        postDelayed(mShowSelectionKeyboardRunnable, 50);
    }

    private void handleTapUp(MotionEvent ev) {
        long now = SystemClock.uptimeMillis();
        float x = ev.getX(), y = ev.getY();
        if (!isKeyboardVisibleNow() && selectionContainsScreenPoint(x, y)) {
            focusSelectionAndShowKeyboard();
            return;
        }
        int[] p = hitTest(x, y);
        int[] w = wordRangeAt(p[0], p[1]);
        boolean isDouble = TapGesture.classify(now, mLastTapUpTime, x, y, mLastTapX, mLastTapY,
                p[0], p[1], mLastTapLine, mLastTapWordStart, mLastTapWordEnd,
                ViewConfiguration.getDoubleTapTimeout(), mDoubleTapSlop) == TapGesture.DOUBLE;
        if (isDouble) {
            selectWordAt(p[0], p[1]);
            // 连续第三击回到单击语义。
            // A third tap in a row falls back to single-tap semantics.
            mLastTapUpTime = 0;
            mLastTapLine = -1;
            mLastTapWordStart = mLastTapWordEnd = -1;
        } else {
            setCursor(p[0], p[1], true);
            requestFocus();
            postDelayed(mShowKeyboardRunnable, 50);
            traceDiag("tapUp line=" + p[0] + " col=" + p[1] + " focus=" + isFocused()
                    + " kbVisible=" + mKeyboardVisible);
            mLastTapUpTime = now;
            mLastTapX = x;
            mLastTapY = y;
            mLastTapLine = p[0];
            mLastTapWordStart = w[0];
            mLastTapWordEnd = w[1];
        }
    }

    /**
     * 列 col 所在词区间 [start, end); 非词字符处返回空区间 [col, col]。
     * Word range [start, end) containing column col; a
     * non-word character returns the empty range [col, col].
     */
    private int[] wordRangeAt(int line, int col) {
        CharSequence t = mLines.get(line);
        int n = t.length();
        int c = Math.min(col, n);
        int s = c, e = c;
        while (s > 0 && isWordChar(t.charAt(s - 1))) s--;
        while (e < n && isWordChar(t.charAt(e))) e++;
        return new int[] { s, e };
    }

    /**
     * 某行某列边界在屏幕上的 x。
     * On-screen x of a line and column boundary.
     */
    private float boundaryScreenX(int line, int col) {
        // 隐藏的收尾行按"显示在折叠行上"算。
        // A hidden closing line is measured as it is displayed on the header row.
        int[] p = displayPosOf(line, col);
        int vcol = (p != null) ? p[1] : textColToVisualCol(line, col);
        return mPaddingLeft + mGutterWidth + mTextLeftGap + vcol * mCharWidth - scrollXPosition();
    }

    /**
     * 某行底边在屏幕上的 y(按显示行): 抓取偏移用它锚住手指位置。
     * 直接用 `rowOf(line)`: 折叠块收尾行是隐藏行, `rowOf` 返回 -1 -> 锚点跑到文档顶部,
     * 于是"抓住末尾水滴一拖就跳到前面很多行并选中它们"。
     * On-screen y of a row's bottom edge, measured on the display row, which anchors the finger for
     * grab offsets. Using rowOf(line) on a hidden closing line returns -1 and puts the anchor at
     * the top of the document, so dragging the end droplet jumps to earlier rows and selects them.
     */
    private float lineBottomScreenY(int line) {
        int[] p = displayPosOf(line, 0);
        int row = (p != null) ? p[0] : rowOf(line);
        return mPaddingTop + (row + 1) * mLineHeight - scrollYPosition();
    }

    /**
     * 选区端点的合法化: 端点落在折叠块起始行、且列跑到 `{` 之后时, 一律跨到
     * 块末尾 `}` 之后 —— 拖水滴只能"从 `{` 前到 `}` 后"或反过来, 不许停在 `{...}` 占位区里。
     * 判定在纯类 {@link FoldCaret#selectionSide}; 这里只把"跨过去"换算成真实落点。
     * Normalize a selection endpoint: one that lands on a fold header row with its
     * column past `{` moves beyond the block-end `}`, so dragging a droplet only goes
     * from before `{` to after `}` or the reverse and never stops inside the `{...}`
     * placeholder. The decision lives in the pure class {@link FoldCaret#selectionSide},
     * and only the translation to a real position happens here.
     */
    private int[] foldSafeSelectionPoint(int[] p) {
        int line = p[0], col = p[1];
        if (!isFolded(line)) return p;
        int braceCol = lastOpenBraceCol(line);
        // `{` 之前(含 `{` 处): 合法。
        // Before `{`, and at `{` itself, the position is legal.
        if (FoldCaret.selectionSide(col, braceCol) != 1) return p;
        int[] r = mFolds.rangeAt(line);
        if (r == null) return new int[] { line, Math.max(0, braceCol) };
        // 块末尾 `}` 之后(有尾段就是尾段起点)。
        // After the block-end `}`, which is the tail start when there is a tail.
        return new int[] { r[1], foldEndCol(line) };
    }

    private int[] hitTest(float x, float y) {
        return hitTest(x, y, false);
    }

    private int[] hitTest(float x, float y, boolean nearestBoundary) {
        int vn = visibleCount();
        if (vn == 0) return new int[] { 0, 0 };
        int row = (int) ((y - mPaddingTop + scrollYPosition()) / mLineHeight);
        if (row < 0) row = 0;
        if (row >= vn) row = vn - 1;
        int line = mFolds.sourceLineNearRow(row);
        float vcol = nearestBoundary
                ? Math.max(0, (x - contentLeftPx() + scrollXPosition()) / mCharWidth)
                : screenVisualColumn(x);
        // 折叠行 `{...}` 右侧显示的是收尾行 `}` 之后的尾段: 命中它必须给收尾行的真实列,
        // 否则尾段上的长按/拖选全落到起始行上, 尾段内容等于选不中。
        // What shows right of a folded row's `{...}` is the tail after the closing line's
        // `}`, so a hit must return the real column on the closing line; otherwise a long
        // press or drag on the tail lands on the header row and it cannot be selected.
        if (isFolded(line)) {
            int[] fr = mFolds.rangeAt(line);
            if (fr != null && fr[1] != line) {
                int endLine = fr[1];
                int closeCol = FoldTail.closeBraceCol(mLines.get(endLine), skipOf(endLine));
                int tailLen = (closeCol < 0) ? 0
                        : FoldTail.tailAfterClose(mLines.get(endLine), skipOf(endLine)).length();
                if (tailLen > 0) {
                    int tailStart = FoldTail.tailStart(closeCol);
                    int base = lineVisualWidth(line) + 4;
                    if (vcol >= base) {
                        float vc = textColToVisualCol(endLine, tailStart) + (vcol - base);
                        int col = nearestBoundary ? EditorDragGeometry.nearestColumn(mLines.get(endLine),
                                vc, mTabSize, mDragCellWidths) : visualColToTextCol(endLine, (int) vc);
                        return new int[] { endLine,
                                FoldTail.clampToTail(col, tailStart, tailLen) };
                    }
                }
            }
        }
        int col = nearestBoundary ? EditorDragGeometry.nearestColumn(mLines.get(line), vcol,
                mTabSize, mDragCellWidths) : textColumnAt(line, x);
        return new int[] { line, col };
    }

    private int screenVisualColumn(float x) {
        return Math.max(0, (int) Math.floor((x - contentLeftPx() + scrollXPosition()) / mCharWidth));
    }

    /**
     * 正文与固定行副本共用的文本单元格映射; 绝不拆开代理对。
     * Shared text-cell mapping for the body and sticky copies; never split a surrogate pair.
     */
    private int textColumnAt(int line, float x) {
        int col = visualColToTextCol(line, screenVisualColumn(x));
        CharSequence text = mLines.get(line);
        if (col > 0 && col < text.length() && Character.isHighSurrogate(text.charAt(col - 1))
                && Character.isLowSurrogate(text.charAt(col))) col--;
        return col;
    }

    /**
     * 折叠占位符 {...} 命中: 返回已折叠逻辑行, 否则 -1(点三个点展开, 同 IDEA)。
     * Fold placeholder {...} hit test: returns the folded logical
     * row, or -1; tapping the three dots expands it, as in IDEA.
     */
    private int foldPlaceholderAt(float x, float y) {
        if (mInlineTouchNoFold) return -1;
        if (!mFoldingEnabled) return -1;
        int row = (int) ((y - mPaddingTop + scrollYPosition()) / mLineHeight);
        if (row < 0 || row >= visibleCount()) return -1;
        int line = mFolds.lineOfRow(row);
        if (!isFolded(line)) return -1;
        float x0 = mPaddingLeft + mGutterWidth + mTextLeftGap
                + lineVisualWidth(line) * mCharWidth;
        float contentX = x + scrollXPosition();
        // 只让省略占位符响应展开；左侧的真实代码（含 `{`）仍可放光标。
        // Only the ellipsis placeholder responds with an expansion, and the
        // real code to its left, including `{`, still accepts the caret.
        if (contentX < x0 || contentX > x0 + 4 * mCharWidth) return -1;
        return line;
    }

    /**
     * 折叠行 `{...}` 右侧命中: 返回已折叠逻辑行, 否则 -1(光标放块末尾 `}` 之后)。
     * 同时按点击的横向位置算出尾段里的哪一列(mFoldEndTapCol), 点哪落哪。
     * Hit test right of a folded row's `{...}`: returns the folded logical row, or -1, in which
     * case the caret goes after the block-end `}`. The horizontal tap position also yields the
     * column inside the tail (mFoldEndTapCol), so the caret lands where the finger tapped.
     */
    private int foldEndZoneAt(float x, float y) {
        if (mInlineTouchNoFold) return -1;
        if (!mFoldingEnabled) return -1;
        int row = (int) ((y - mPaddingTop + scrollYPosition()) / mLineHeight);
        if (row < 0 || row >= visibleCount()) return -1;
        int line = mFolds.lineOfRow(row);
        if (!isFolded(line)) return -1;
        float x0 = mPaddingLeft + mGutterWidth + mTextLeftGap
                + lineVisualWidth(line) * mCharWidth;
        float contentX = x + scrollXPosition();
        if (contentX < x0 + 4 * mCharWidth) return -1;
        // 尾段里点第几格: 占位符 "...}" 之后那一格是尾段起点, 之后按点击偏移换算成收尾行上的真实列。
        // Which tail cell was tapped: the cell after the "...}" placeholder starts the
        // tail, and the tap offset beyond it maps to a real column on the closing line.
        int[] r = mFolds.rangeAt(line);
        int endLine = (r == null) ? line : r[1];
        int closeCol = FoldTail.closeBraceCol(mLines.get(endLine), skipOf(endLine));
        int tailLen = (closeCol < 0) ? 0
                : FoldTail.tailAfterClose(mLines.get(endLine), skipOf(endLine)).length();
        if (tailLen > 0) {
            // 尾段是看得见的真实代码: 落在它上面的点击/双击/长按都交给普通路径(命中已能给到真实列),
            // 这里只兜"尾段右侧的空白"(那时把光标放到尾段末尾)。
            // The tail is visible real code, so taps, double taps and long presses on it go
            // through the normal path, which already yields the real column. Only the blank
            // space right of the tail is handled here, placing the caret at the tail end.
            float tailEndX = x0 + (4 + textColToVisualCol(endLine, FoldTail.tailStart(closeCol) + tailLen)
                    - textColToVisualCol(endLine, FoldTail.tailStart(closeCol))) * mCharWidth;
            if (contentX <= tailEndX) {
                mFoldEndTapCol = -1;
                return -1;
            }
            int vOff = (int) ((contentX - (x0 + 4 * mCharWidth)) / mCharWidth);
            int vcol = textColToVisualCol(endLine, FoldTail.tailStart(closeCol)) + vOff;
            mFoldEndTapCol = FoldTail.clampToTail(visualColToTextCol(endLine, vcol),
                    FoldTail.tailStart(closeCol), tailLen);
        } else {
            mFoldEndTapCol = -1;
        }
        return line;
    }

    /**
     * 点占位区后把光标落到展开后的 `{` 之后。
     * Place the caret after the expanded `{` when the placeholder is tapped.
     *
     * 注意顺序: 展开已在 ACTION_DOWN 完成, 这里该行已不再是折叠行 —— 所以走常规 `setCursor`,
     * 列不会再被折叠规则夹回 `{` 处, 而且括号匹配此时能找到可见的真实 `}`。
     * Order matters: the expansion already happened on ACTION_DOWN, so this row is no
     * longer folded and regular `setCursor` applies. The column is then not clamped
     * back to `{` by the fold rules, and bracket matching finds the visible real `}`.
     */
    private void placeFoldStartCaret(int line) {
        if (line < 0 || line >= lineCount()) return;
        int bc = lastOpenBraceCol(line);
        if (bc < 0) return;
        setCursor(line, Math.min(bc + 1, lineLength(line)), true);
        requestFocus();
        postDelayed(mShowKeyboardRunnable, 50);
    }

    /**
     * 把光标放到折叠块末尾 } 之后: 真实位置在隐藏的块末行行尾, 显示在 {...} 右侧。
     * Place the caret after a folded block's closing }: the real position is
     * the end of the hidden block-end line and it is displayed right of {...}.
     */
    private void placeFoldEndCaret(int line) {
        placeFoldEndCaret(line, foldEndCol(line), true);
    }

    /**
     * @param showKeyboard 是否把输入法带出来(用户动作要, 会话还原不要: 进界面不许自动弹键盘) / Whether to raise the input method.
     */
    private void placeFoldEndCaret(int line, boolean showKeyboard) {
        placeFoldEndCaret(line, foldEndCol(line), showKeyboard);
    }

    /**
     * 收尾行上"块末尾"那一列: 有尾段 = 尾段起点(紧跟 `}`), 没有 = 收尾行行尾。
     * 有尾段时"块末尾"就是 `}` 之后 —— 光标画在尾段起点, 真实落点也必须在那儿, 否则
     * "看得见的光标"与"真正的插入点"分家(在那里打字会插错位置)。
     * The block-end column on the closing line: the tail start right after `}`
     * when there is a tail, otherwise the end of the closing line. With a tail
     * the block end is right after `}`, and the caret is drawn at the tail start,
     * so the real position must match; otherwise the visible caret and the actual
     * insertion point diverge and typing there inserts in the wrong place.
     */
    private int foldEndCol(int line) {
        int[] r = mFolds.rangeAt(line);
        if (r == null) return -1;
        int endLine = r[1];
        int closeCol = FoldTail.closeBraceCol(mLines.get(endLine), skipOf(endLine));
        int tailLen = (closeCol < 0) ? 0
                : FoldTail.tailAfterClose(mLines.get(endLine), skipOf(endLine)).length();
        return (tailLen > 0) ? FoldTail.tailStart(closeCol) : lineLength(endLine);
    }

    /**
     * 兼容旧调用: 默认收起选区(锚点跟着走)。
     * Compatibility overload: the selection collapses by default and the anchor follows.
     */
    private void placeFoldEndCaret(int line, int col, boolean showKeyboard) {
        placeFoldEndCaret(line, col, showKeyboard, true);
    }

    /**
     * @param col 收尾行上的真实列(有尾段时应落在尾段区间内) / Real column on the closing line, inside the tail when there is one.
     * @param collapse false = 锚点不动(拖选/Shift 扩选时保住选区, 只移动"头") / Anchor stays put to keep the selection.
     */
    private void placeFoldEndCaret(int line, int col, boolean showKeyboard, boolean collapse) {
        if (line < 0) return;
        int[] r = mFolds.rangeAt(line);
        if (r == null) return;
        int endLine = r[1];
        if (col < 0) col = lineLength(endLine);
        int al = mAnchorLine, ac = mAnchorCol;
        setCursorRaw(endLine, Math.min(col, lineLength(endLine)));
        // 拖选/Shift 扩选: 只动"头", 锚点保持 -> 选区不丢。
        // Drag or Shift extension moves only the head and keeps the anchor, so the selection survives.
        if (!collapse) {
            mAnchorLine = al;
            mAnchorCol = ac;
        }
        traceDiag("foldEndCaret startLine=" + line + " endLine=" + endLine);
        mFoldEndCaret = true;
        mFoldEndCaretLine = line;
        mCaretOn = true;
        mLastBlink = SystemClock.uptimeMillis();
        ensureCursorVisible();
        updateBracketMatch();
        invalidate();
        notifyIME();
        if (!showKeyboard) return;
        requestFocus();
        postDelayed(mShowKeyboardRunnable, 50);
    }

    /**
     * 折叠指示器命中: 返回可折叠逻辑行, 否则 -1。
     * Fold-indicator hit test: returns the foldable logical row, or -1.
     */
    private int foldChevronAt(float x, float y) {
        if (mInlineTouchNoFold) return -1;
        if (!foldColumnShown()) return -1;
        // 横向滚动的行号栏也随文本移动；命中区须跟实际绘制位置一致。
        // A horizontally scrolling gutter moves with the text, so
        // the hit area must match the actual drawing position.
        float gutterRight = mPaddingLeft + mGutterWidth
                - (mGutterPinned ? 0 : scrollXPosition());
        if (!mFoldIndicatorGeometry.hitsColumn(x, gutterRight)) return -1;
        int row = FoldIndicatorGeometry.rowAt(y, mPaddingTop, scrollYPosition(),
                mLineHeight, visibleCount());
        if (row < 0) return -1;
        int line = mFolds.lineOfRow(row);
        return isFoldable(line) ? line : -1;
    }

    private int handleHitTest(float x, float y) {
        if (!hasSelection()) return 0;
        int[] sel = sortedSelection();
        Bitmap startBmp = getSelStartHandleBitmap();
        if (selHandleHit(x, y, sel[0], sel[1], startBmp, true)) return 1;
        if (selHandleHit(x, y, sel[2], sel[3], startBmp, false)) return 2;
        return 0;
    }

    /**
     * 单个选区把手命中检测(与绘制同一对齐规则, 缺失位图时回退圆点几何)。
     * Hit test for one selection handle, using the same alignment rules as
     * drawing and falling back to circle geometry when the bitmap is missing.
     */
    private boolean selHandleHit(float x, float y, int line, int col,
            Bitmap bmp, boolean alignRight) {
        if (x < editingOverlayLeftPx() - scrollXPosition()) return false;
        // 命中判定必须与绘制用同一处显示位置: 选区端点落在折叠块收尾行(隐藏)时, 把手画在折叠行的
        // `}`/尾段上 —— 这里若还按 `rowOf(line)`(= -1) 算, 就永远命不中, 拖水滴会变成滑编辑器。
        // Hit testing must use the same display position as drawing: when a selection
        // endpoint lies on a hidden closing line, the handle is drawn on the header
        // row's `}` or tail, and computing from rowOf(line), which is -1, would never
        // hit it and dragging the droplet would scroll the editor instead.
        int[] dp = displayPosOf(line, col);
        // 这个位置没被显示(折叠块中间行): 没有把手可拖。
        // The position is not displayed, being a hidden row inside a fold, so there is no handle to drag.
        if (dp == null) return false;
        float density = getResources().getDisplayMetrics().density;
        float cx = mPaddingLeft + mGutterWidth + mTextLeftGap
                + dp[1] * mCharWidth - scrollXPosition();
        float lineTop = mPaddingTop + dp[0] * mLineHeight - scrollYPosition();
        if (bmp != null) {
            float s = 24 * density / bmp.getHeight();
            float bw = bmp.getWidth() * s;
            float bh = bmp.getHeight() * s;
            float top = lineTop + mLineHeight + 1 * density;
            float hit = 8 * density;
            float left = alignRight ? cx - bw : cx;
            float right = alignRight ? cx : cx + bw;
            return x >= left - hit && x <= right + hit
                    && y >= top - hit && y <= top + bh + hit;
        }
        float r = 28 * density;
        float cy = lineTop + mLineHeight;
        return Math.abs(x - cx) <= r && Math.abs(y - cy) <= r;
    }

    private int comparePos(int l1, int c1, int l2, int c2) {
        if (l1 != l2) return l1 - l2;
        return c1 - c2;
    }

    private void dragHandleTo(MotionEvent ev) {
        if (rememberDragPointer(ev)) moveSelectionHandleToDragPoint();
    }

    private void moveSelectionHandleToDragPoint() {
        int[] p = foldSafeSelectionPoint(dragSelectionPoint(true));
        if (mDragHandle == 1) {
            if (comparePos(p[0], p[1], mCurLine, mCurCol) > 0) {
                int tl = mCurLine, tc = mCurCol;
                mAnchorLine = tl;
                mAnchorCol = tc;
                mCurLine = p[0];
                mCurCol = p[1];
                mDragHandle = 2;
            } else {
                mAnchorLine = p[0];
                mAnchorCol = p[1];
            }
        } else {
            if (comparePos(p[0], p[1], mAnchorLine, mAnchorCol) < 0) {
                int tl = mAnchorLine, tc = mAnchorCol;
                mCurLine = tl;
                mCurCol = tc;
                mAnchorLine = p[0];
                mAnchorCol = p[1];
                mDragHandle = 1;
            } else {
                mCurLine = p[0];
                mCurCol = p[1];
            }
        }
        mSelectionActionsAnchor = mDragHandle;
        invalidate();
        notifyIME();
    }

    private void extendSelectionTo(MotionEvent ev) {
        if (rememberDragPointer(ev)) extendSelectionToDragPoint();
    }

    private void extendSelectionToDragPoint() {
        int[] p = dragSelectionPoint(false);
        mCurLine = p[0];
        mCurCol = p[1];
        mSelectionActionsAnchor = comparePos(mCurLine, mCurCol, mAnchorLine, mAnchorCol) <= 0 ? 1 : 2;
        invalidate();
        notifyIME();
    }

    private boolean isWordChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    private void selectWordAt(int line, int col) {
        mSelectionActionsAnchor = 1;
        CharSequence t = mLines.get(line);
        int n = t.length();
        int c = Math.min(col, n);
        int s = c, e = c;
        while (s > 0 && isWordChar(t.charAt(s - 1))) s--;
        while (e < n && isWordChar(t.charAt(e))) e++;
        mAnchorLine = line;
        mAnchorCol = s;
        mCurLine = line;
        mCurCol = e;
        ensureCursorVisible();
        invalidate();
        notifyIME();
        notifyListener();
    }

    private class EditorGestureListener extends GestureDetector.SimpleOnGestureListener {
        @Override
        public boolean onDown(MotionEvent e) { return true; }

        @Override
        public boolean onSingleTapConfirmed(MotionEvent e) {
            // 单击/双击判定已移到 onTouchEvent 抬手即判, 这里不再处理。
            // Single and double tap are decided on UP in onTouchEvent, so nothing is handled here.
            return true;
        }

        @Override
        public boolean onDoubleTap(MotionEvent e) {
            return true;
        }

        @Override
        public void onLongPress(MotionEvent e) {
            // 拖动光标球/选区把手/选区时忽略长按定时器(它按下时就已启动, 拖够时长会误触发选词)。
            // Ignore the long-press timer while dragging the caret ball, a selection handle or
            // a selection; it starts on DOWN and would fire word selection during a long drag.
            if (isGestureDragging() || mTouchMoved || mMethodUsageTouch) return;
            // 补全弹窗触摸的长按定时器误触发同样忽略(按下已交给弹窗处理)。
            // A long press started by a completion-popup touch is ignored
            // the same way, since DOWN already went to the popup.
            float x = e.getX(), y = e.getY();
            if (mInlineTouchTracking && mInlineSourceTouch) {
                completeInlineCompletionTouch(x, y);
                x += mInlineTouchOffsetX; y += mInlineTouchOffsetY;
            }
            int[] p = hitTest(x, y);
            if (!hasSelection()) {
                selectWordAt(p[0], p[1]);
            }
            mInSelectionDrag = true;
            mLongPressed = true;
        }

        @Override
        public boolean onScroll(MotionEvent e1, MotionEvent e2,
                float distanceX, float distanceY) {
            // 正在拖动把手/选区/弹窗: 不滚动。
            // A handle, selection or popup drag is in progress, so nothing scrolls.
            if (isGestureDragging()) return true;
            if (mCompletionOpen) closeCompletion();
            // 原始 MOVE 只应用一次正文位移; fling 的时序仍由原生检测器掌握。
            // A raw MOVE applies body motion once, and native detection still owns fling timing.
            return true;
        }

        @Override
        public boolean onFling(MotionEvent e1, MotionEvent e2,
                float velocityX, float velocityY) {
            if (isGestureDragging()) return true;
            if (mScrollInertiaPercent == 0) return true;
            float inertia = mScrollInertiaPercent / 100f;
            mSearchScrollAnimating = false;
            mScroller.fling(getScrollX(), getScrollY(),
                    ScrollAxisLock.allowX(mScrollLock) ? (int) (-velocityX * inertia) : 0,
                    ScrollAxisLock.allowY(mScrollLock) ? (int) (-velocityY * inertia) : 0,
                    0, mMaxScrollX, minScrollY(), mMaxScrollY);
            postInvalidateOnAnimation();
            return true;
        }
    }

    /**
     * 连续字号配合无 hinting 的字形，按焦点逻辑位置锚定滚动。
     * Continuous text sizes with unhinted glyphs anchor scrolling on the logical focus position.
     */
    private class EditorScaleListener implements EditorPinchGesture.Listener {
        private double mZoomScrollX, mZoomScrollY;

        @Override
        public void onScaleBegin() {
            mScroller.forceFinished(true);
            mZoomScrollX = getScrollX() + mScrollRemainderX;
            mZoomScrollY = getScrollY() + mScrollRemainderY;
        }

        @Override
        public void onScale(float scaleFactor, float fx, float fy) {
            // 检测器消费每一段跨度, 到达尺寸上限时也是如此。反向时从当前显示的尺寸开始,
            // 没有隐藏的过冲, 也没有量化余量。
            // The detector consumes every span, even at a size limit. Reversing direction
            // starts from the displayed size, with no hidden overshoot or quantized remainder.
            float ns = Math.max(mMinTextSize, Math.min(mMaxTextSize, mTextSize * scaleFactor));
            if (ns == mTextSize) return;
            float oldLineH = mLineHeight;
            float oldCharW = mCharWidth;
            float oldLeft = contentLeftPx();
            double oldScrollX = getScrollX() + mScrollRemainderX;
            double oldScrollY = getScrollY() + mScrollRemainderY;
            beginStickyZoom();
            try {
                mTextSize = ns;
                updateMetrics();
                if (mInlinePreviewLayout != null) updateInlinePreviewLayout();
                updateScrollRange(false);
                mZoomScrollX = ZoomAnchor.scrollPositionForAnchor(mZoomScrollX, fx, oldCharW, mCharWidth,
                        oldLeft, contentLeftPx(), 0, mMaxScrollPositionX);
                mZoomScrollY = ZoomAnchor.scrollPositionForAnchor(mZoomScrollY, fy, oldLineH, mLineHeight,
                        mPaddingTop, mPaddingTop, minScrollY(), mMaxScrollPositionY);
                scrollToPosition(mZoomScrollX, mZoomScrollY);
            } finally {
                finishStickyZoom();
            }
            // 被钳制的锚点可以在光标几何改变时保持位置不变。
            // A clamped anchor can keep its position while the caret's geometry changes.
            if (oldScrollX == mZoomScrollX && oldScrollY == mZoomScrollY) {
                if (mCompletionOpen) layoutCompletionPopup();
                if (mParamInfoOpen) layoutParameterInfo();
            }
            if (mInlineCompletion != null) mInlineCompletion.positionChanged();
            traceZoom("pinch");
            invalidate();
        }
    }

    @Override
    public void computeScroll() {
        if (mScroller.computeScrollOffset()) {
            if (mSearchScrollAnimating) scrollTo(mScroller.getCurrX(), mScroller.getCurrY());
            else scrollToFromGesture(mScroller.getCurrX(), mScroller.getCurrY());
            postInvalidateOnAnimation();
        }
        if (mScroller.isFinished()) mSearchScrollAnimating = false;
    }

    private void scrollToFromGesture(int x, int y) {
        boolean previous = mStickyUserScroll;
        mStickyUserScroll = true;
        try { scrollToPosition(Math.max(0, Math.min(x + mScrollRemainderX, mMaxScrollPositionX)),
                Math.max(minScrollY(), Math.min(y + mScrollRemainderY, mMaxScrollPositionY))); }
        finally { mStickyUserScroll = previous; }
    }

    private void ensureCursorVisible() {
        // 变换期间不跟随中间态光标(否则视口被拉到底再拉回)。
        // The caret is not followed during a transform, which would drag the viewport to the bottom and back.
        if (mSuppressScrollSync) return;
        if (mCaretCenterSearchResult != null && (mPendingCaretCenter.isActive() || mSearchScrollAnimating)) return;
        if (getWidth() <= 0) return;
        int row = caretRow();
        if (row < 0) return;
        int x = (int) Math.floor(contentLeftPx() + caretVisualCol() * mCharWidth);
        // 水平: 左界取 caretLeftLimitPx()(行号固定时是文本自然左缘), 与绘制/hitTest 同源。
        // 一律用 mPaddingLeft 会让固定模式下"把光标露出来"的落点仍在行号栏底下: 光标移到
        // 行首时光标与行首若干字符都看不见, 还得手动横向滑回。
        // Horizontal limit: the left bound comes from caretLeftLimitPx(), which is the
        // natural text left edge when the gutter is pinned, the same source drawing
        // and hitTest use. Using mPaddingLeft unconditionally leaves the reveal target
        // under the pinned gutter, so a caret at a line start is invisible together
        // with the first characters of the row and has to be scrolled back by hand.
        int sx = CaretReveal.scrollX(getScrollX(), x, mCaretWidth,
                caretLeftLimitPx(), getWidth() - mPaddingRight, mMaxScrollX);
        int visibleBottom = getHeight() - mPaddingBottom - mKeyboardInset;
        if (visibleBottom <= topOverlayContentTop()) return;
        int oldScrollY = getScrollY();
        int sy = StickyLinesGeometry.reveal(mStickyModel, mStickyRows, row, oldScrollY,
                minScrollY(), mMaxScrollY, mPaddingTop, stickyViewportTop(), visibleBottom, mLineHeight);
        if (sy == oldScrollY) {
            // 正在离开的行在消失动画期间仍遮挡部分正文。
            // Outgoing rows still cover part of the body while their disappearance animates.
            float caretY = mPaddingTop + row * mLineHeight;
            if (caretY < sy + stickyContentTop())
                sy = Math.max(minScrollY(), (int) Math.floor(caretY - stickyContentTop()));
        }
        if (sx != getScrollX() || sy != getScrollY()) scrollTo(sx, sy);
        // 光标导航必须立即露出光标, 即使旧的固定行后缀仍在收缩。
        // 手势滚动则继续使用动画帧。
        // Caret navigation must expose the caret immediately, even while an old sticky
        // suffix is still retracting, whereas gesture scrolling keeps using animated frames.
        float caretTop = mPaddingTop + row * mLineHeight - scrollYPosition();
        if (!mStickyZoomUpdating && (sy != oldScrollY || caretTop < stickyContentTop()))
            mStickyMotion.snap(stickyLayout(scrollYPosition()));
    }

    private void setCursor(int line, int col, boolean collapse) {
        cancelPendingCaretCenter();
        mFoldEndCaret = false;
        mFoldEndCaretLine = -1;
        int n = lineCount();
        if (n == 0) return;
        if (line < 0) line = 0;
        else if (line >= n) line = n - 1;
        int len = lineLength(line);
        if (col < 0) col = 0;
        else if (col > len) col = len;
        // 折叠块当整体: 起始行上光标不得停在收尾 { 之后 —— 那里是 {…} 占位区。
        // 规则收在纯类 FoldCaret(点击占位符/查找/跳转等所有路径都适用)。
        // A folded block is one unit, so a caret on the header row may not stay after
        // the trailing {, which is the {…} placeholder area. The rule lives in the pure
        // FoldCaret class and applies to placeholder taps, search and jumps alike.
        if (isFolded(line)) col = FoldCaret.maxColOnFoldedLine(col, lastOpenBraceCol(line));
        // 目标是折叠块的收尾行、而且那个 `}` 后面还有内容(尾段就画在 `{...}` 右侧)时:
        // 光标落到尾段之前(块末尾 `}` 之后那个虚拟位置), 不展开折叠 ——
        // 否则"从 } 下一行移到 } 行(行尾)"会把眼前正显示着的折叠块展开。
        // When the target is a fold's closing line and that `}` is followed by content,
        // the tail drawn right of `{...}`, the caret goes to the virtual position after
        // the block-end `}` without expanding the fold; otherwise moving up from the
        // line below to the end of the `}` line would expand the fold on screen.
        int[] containing = mFolds.rangeContaining(line);
        if (containing != null && isFolded(containing[0]) && line == containing[1]) {
            // 目标是折叠块的收尾行(`}` 所在行): 光标落到块末尾, 不展开折叠 ——
            // 有尾段 = 尾段里那一列(就画在 {...} 右侧); 没尾段 = `}` 之后(收尾行行尾)。
            // collapse=false(拖选/Shift 扩选)时锚点不动 —— 否则选到 `}` 行就把选区弄丢了。
            // When the target is a fold's closing line, the one holding `}`, the caret
            // goes to the block end without expanding the fold: the tail column when there
            // is a tail, drawn right of {...}, otherwise after `}` at the end of the
            // closing line. With collapse=false, for drag or Shift extension, the anchor
            // stays put; otherwise selecting up to the `}` line would lose the selection.
            int closeCol = FoldTail.closeBraceCol(mLines.get(line), skipOf(line));
            int tailLen = (closeCol < 0) ? 0
                    : FoldTail.tailAfterClose(mLines.get(line), skipOf(line)).length();
            int target = foldEndCol(containing[0]);
            if (tailLen > 0) target = FoldTail.clampToTail(col, FoldTail.tailStart(closeCol), tailLen);
            placeFoldEndCaret(containing[0], target, false, collapse);
            return;
        }
        // 目标行在折叠块内部且不是收尾行则展开: 只有程序化跳转才会到这里。
        // A target row inside a fold that is not the closing line expands it; only programmatic jumps reach here.
        expandFoldsContaining(line);
        boolean changed = (mCurLine != line) || (mCurCol != col);
        // (参数提示在方法末尾按新光标刷新)。
        // Parameter info refreshes against the new caret at the end of the method.
        boolean hadSelection = (mAnchorLine != mCurLine || mAnchorCol != mCurCol);
        if (changed) closeCompletion();
        mCurLine = line;
        mCurCol = col;
        if (collapse) {
            mAnchorLine = line;
            mAnchorCol = col;
        }
        mCaretOn = true;
        mLastBlink = SystemClock.uptimeMillis();
        ensureCursorVisible();
        updateBracketMatch();
        invalidate();
        notifyIME();
        // 光标位置变化, 或"折叠了一个已存在的选区"(如点击选区末尾收起)都通知。
        // A caret change and a fold over an existing selection, such as
        // tapping the selection end to collapse it, are both reported.
        if (changed || (collapse && hadSelection)) notifyListener();
        // 光标一动就重判参数提示上下文。
        // Any caret move re-evaluates the parameter-info context.
        updateParameterInfo();
    }

    // 键盘 / 编辑动作。
    // Keyboard and edit actions.
    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (handleKeyEvent(event)) return true;
        return super.onKeyDown(keyCode, event);
    }

    private boolean handleKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getKeyCode() == KeyEvent.KEYCODE_ESCAPE
                && mInlineCompletion != null && mInlineCompletion.dismiss()) return true;
        dismissCaretMagnifier(true);
        cancelPendingCaretCenter();
        // Shift 键的真实按下状态: 有些输入法/外接键盘只发 SHIFT 键本身, 随后的方向键事件不带 meta,
        // 只靠 event.isShiftPressed() 会漏掉 —— 于是"选择键"又变成没用。
        // Track the real Shift state: some input methods and external keyboards send only the
        // SHIFT key, and the following arrow-key events carry no meta state, so relying on
        // event.isShiftPressed() alone misses the extension and the selection key does nothing.
        int code = event.getKeyCode();
        if (code == KeyEvent.KEYCODE_SHIFT_LEFT || code == KeyEvent.KEYCODE_SHIFT_RIGHT) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) mShiftHeld = true;
            else if (event.getAction() == KeyEvent.ACTION_UP) mShiftHeld = false;
            // 不消费(Shift 本身没有编辑语义)。
            // Not consumed, since Shift alone has no editing meaning.
            return false;
        }
        if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
        final boolean shift = event.isShiftPressed() || mShiftHeld;
        if (code == KeyEvent.KEYCODE_TAB && !shift && !event.isCtrlPressed()
                && !event.isAltPressed() && !event.isMetaPressed() && handleInlineCompletionTab()) return true;
        if (mCompletionOpen) {
            switch (event.getKeyCode()) {
                case KeyEvent.KEYCODE_DPAD_UP: moveCompletion(-1); return true;
                case KeyEvent.KEYCODE_DPAD_DOWN: moveCompletion(1); return true;
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_NUMPAD_ENTER:
                    if (mCompletionEnterConfirms) {
                        insertCompletion(mCompletionIndex);
                        return true;
                    }
                    closeCompletion();
                    break; // 按正常换行处理。 / Handled as an ordinary newline.
                case KeyEvent.KEYCODE_TAB:
                    insertCompletion(mCompletionIndex);
                    return true;
                case KeyEvent.KEYCODE_ESCAPE:
                    closeCompletion();
                    return true;
                default:
                    // 其他键按正常逻辑处理; 标识符输入由 maybeAutoComplete 实时过滤,
                    // 非标识符输入由它负责关闭, 这里不再抢先关闭。
                    // Other keys follow the normal path: maybeAutoComplete
                    // filters identifier input live and closes the popup for
                    // non-identifier input, so no early close happens here.
                    break;
            }
        }
        switch (event.getKeyCode()) {
            case KeyEvent.KEYCODE_DEL:
            case KeyEvent.KEYCODE_FORWARD_DEL:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_TAB: {
                long revisionBefore = mTextRevision;
                if (code == KeyEvent.KEYCODE_DEL) deleteBackward();
                else if (code == KeyEvent.KEYCODE_FORWARD_DEL) deleteForward();
                else if (code == KeyEvent.KEYCODE_TAB) insertTab();
                else insertNewline();
                if (code != KeyEvent.KEYCODE_TAB && mTextRevision != revisionBefore) scheduleInlineCompletion();
                return true;
            }
            // Shift + 导航 = 扩选(输入法的"选择"键、外接键盘的 Shift+方向键都走这里)。
            // Shift with navigation extends the selection; the IME selection key
            // and Shift plus an arrow key on an external keyboard both arrive here.
            case KeyEvent.KEYCODE_DPAD_LEFT: moveCursor(-1, 0, shift); return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT: moveCursor(1, 0, shift); return true;
            case KeyEvent.KEYCODE_DPAD_UP: moveCursor(0, -1, shift); return true;
            case KeyEvent.KEYCODE_DPAD_DOWN: moveCursor(0, 1, shift); return true;
            case KeyEvent.KEYCODE_SYSTEM_NAVIGATION_LEFT: moveCursor(-1, 0, shift); return true;
            case KeyEvent.KEYCODE_SYSTEM_NAVIGATION_RIGHT: moveCursor(1, 0, shift); return true;
            case KeyEvent.KEYCODE_SYSTEM_NAVIGATION_UP: moveCursor(0, -1, shift); return true;
            case KeyEvent.KEYCODE_SYSTEM_NAVIGATION_DOWN: moveCursor(0, 1, shift); return true;
            case KeyEvent.KEYCODE_PAGE_UP: moveCursor(0,
                    -(Math.max(1, (int) (getHeight() / mLineHeight) - 1)), shift); return true;
            case KeyEvent.KEYCODE_PAGE_DOWN: moveCursor(0,
                    Math.max(1, (int) (getHeight() / mLineHeight) - 1), shift); return true;
            case KeyEvent.KEYCODE_MOVE_HOME: moveCursorToLineEdge(true, shift); return true;
            case KeyEvent.KEYCODE_MOVE_END: moveCursorToLineEdge(false, shift); return true;
        }
        if (event.isCtrlPressed()) {
            switch (event.getKeyCode()) {
                case KeyEvent.KEYCODE_A: selectAll(); notifyIME(); return true;
                case KeyEvent.KEYCODE_C: copySelectionToClipboard(); return true;
                case KeyEvent.KEYCODE_X: cutSelectionToClipboard(); return true;
                case KeyEvent.KEYCODE_V: pasteFromClipboard(); return true;
            }
        }
        int uc = event.getUnicodeChar(event.getMetaState());
        if (uc != 0 && (uc & ~0xFFFF) == 0) {
            commitText(String.valueOf((char) uc), 1);
            return true;
        }
        return false;
    }

    private void commitText(String text, int newCursorPosition) {
        InlineCompletionSupport inlineInput = mInlineCompletion;
        if (inlineInput != null) inlineInput.beginInput();
        try {
            if (mReadOnly) return;
            long revisionBefore = mTextRevision;
            boolean input = hasInlineInput(text);
            boolean finishTypedWord = false;
            if (hasComposingText()) {
                String previous = getTextRange(mCompStart, mCompEnd);
                String committed = text == null ? "" : text;
                // 正式提交可能重复已输入的组合区而不插入新的增量。
                // A formal commit may repeat the typed composition without inserting a new delta.
                finishTypedWord = committed.equals(previous) && mInlineComposingRevision == mTextRevision
                        && mInlineComposingCaret == cursorAbs();
                input = hasNewInlineInput(previous, committed);
            }
            replaceImeText(text, newCursorPosition, UndoGroup.TYPING);
            if (finishTypedWord) scheduleInlineCompletion();
            else if (input) scheduleInlineCompletionAfterInput(revisionBefore, text);
        } finally {
            if (inlineInput != null) inlineInput.endInput();
        }
    }

    /**
     * undoKind: IME 输入=TYPING, 粘贴/程序化插入=OTHER。
     * undoKind is TYPING for IME input and OTHER for pastes and programmatic inserts.
     */
    private void commitText(String text, int newCursorPosition, int undoKind) {
        if (mReadOnly) return;
        clearComposing();
        if (text == null || text.length() == 0) return;
        replaceSelection(text, undoKind);
        if (newCursorPosition != 1) {
            // 光标移回插入文本之前。
            // Move the caret back before the inserted text.
            int back = Math.min(text.length(), mCurCol);
            if (mCurCol - back >= 0) {
                mCurLine = mCurLine;
                mCurCol -= back;
                mAnchorLine = mCurLine;
                mAnchorCol = mCurCol;
            } else {
                setCursor(mCurLine, 0, true);
            }
            ensureCursorVisible();
            invalidate();
            notifyIME();
        }
    }

    /**
     * 即使光标已经在组合区内移动, 输入法提交仍然替换整个组合区。
     * IME commits replace the composing range even after the caret has moved within it.
     */
    private void replaceImeText(String text, int newCursorPosition, int undoKind) {
        if (mReadOnly) return;
        String inserted = text == null ? "" : text.replace("\r\n", "\n");
        int start = hasComposingText() ? mCompStart : selStartAbs();
        int end = hasComposingText() ? mCompEnd : selEndAbs();
        clearComposing();
        pauseInlineCompletion();
        if (!inserted.equals(getTextRange(start, end))) replaceRangeAbs(start, end, inserted, undoKind);
        setImeCursor(start, inserted.length(), newCursorPosition);
        notifyIME();
    }

    /**
     * Android 把正数的光标按"插入点末尾减一"定位, 其余按插入点起点定位。
     * Android positions positive cursors from the
     * insertion end minus one and others from its start.
     */
    private void setImeCursor(int start, int insertedLength, int newCursorPosition) {
        long position = (long) start + newCursorPosition;
        if (newCursorPosition > 0) position += insertedLength - 1L;
        setCursorAbs((int) Math.max(0L, Math.min((long) mTotalLength, position)));
    }

    /**
     * IME 提交文本(对齐 IDEA: 回车走智能缩进, 粘贴按原文整块插入):
     * - 无换行: 普通输入;
     * - 仅一个行尾换行(软键盘回车): 走智能回车;
     * - 含多个换行(软键盘粘贴整段): 整块插入, 保持原文。
     * 逐行插入会把上一行的缩进累积到下一行, 且每行一次 applyReplace 使整体退化为 O(N²)。
     * Commit text from the IME, matching IDEA: Enter applies smart
     * indentation and a paste inserts the text as one block.
     * - with no newline it is ordinary input;
     * - with a single trailing newline, the soft-keyboard Enter, smart Enter runs;
     * - with several newlines, a pasted paragraph, the whole block is inserted verbatim.
     * Inserting line by line would carry each row's indent into
     * the next and degrade to O(N²) with one applyReplace per row.
     */
    private void commitImeText(String text, int newCursorPosition) {
        int plan = EditorTextOps.commitPlan(text);
        if (plan == EditorTextOps.COMMIT_TEXT) {
            commitText(text, newCursorPosition);
            return;
        }
        if (mReadOnly) return;
        if (plan == EditorTextOps.COMMIT_SMART_ENTER) {
            long revisionBefore = mTextRevision;
            int start = hasComposingText() ? mCompStart : selStartAbs();
            int end = hasComposingText() ? mCompEnd : selEndAbs();
            int oldLength = mTotalLength;
            int bodyEnd = text.length() - 1;
            if (bodyEnd > 0 && text.charAt(bodyEnd - 1) == '\r') bodyEnd--;
            String body = text.substring(0, bodyEnd);
            replaceImeText(body, 1, UndoGroup.TYPING);
            insertNewline();
            if (newCursorPosition != 1) {
                setImeCursor(start, mTotalLength - oldLength + end - start, newCursorPosition);
                notifyIME();
            }
            scheduleInlineCompletionAfterInput(revisionBefore, text);
            return;
        }
        replaceImeText(text, newCursorPosition, UndoGroup.OTHER);
    }

    private void deleteBackward() {
        if (mReadOnly) return;
        clearComposing();
        if (hasSelection()) { deleteSelection(); return; }
        if (mCurCol > 0) {
            applyReplace(mCurLine, mCurCol - 1, mCurLine, mCurCol, "", UndoGroup.DELETING);
        } else if (mCurLine > 0) {
            int prevLen = lineLength(mCurLine - 1);
            applyReplace(mCurLine - 1, prevLen, mCurLine, 0, "", UndoGroup.DELETING);
        }
    }

    private void deleteForward() {
        if (mReadOnly) return;
        clearComposing();
        if (hasSelection()) { deleteSelection(); return; }
        int len = lineLength(mCurLine);
        if (mCurCol < len) {
            applyReplace(mCurLine, mCurCol, mCurLine, mCurCol + 1, "", UndoGroup.DELETING);
        } else if (mCurLine < lineCount() - 1) {
            applyReplace(mCurLine, len, mCurLine + 1, 0, "", UndoGroup.DELETING);
        }
    }

    private void deleteSelection() {
        if (!hasSelection()) return;
        int[] sel = sortedSelection();
        applyReplace(sel[0], sel[1], sel[2], sel[3], "", UndoGroup.DELETING);
    }

    // 选区快捷操作。
    // Selection quick actions.
    /**
     * 严格按实际选区判断，普通代码/相邻错误不显示纠错操作。
     * Judge strictly from the actual selection, so ordinary
     * code and neighbouring errors show no fix action.
     */
    private boolean selectionHasError() {
        if (!hasSelection() || mReadOnly || mSmartFixListener == null
                || !"Java".equals(mLangSpec.name)) return false;
        int start = selStartAbs(), end = selEndAbs();
        for (int i = 0; i < mDecoByLine.size(); i++) {
            int line = mDecoByLine.keyAt(i);
            if (line < 0 || line >= lineCount()) continue;
            if (mLineStart[line] > end) break;
            java.util.List<Decoration> list = mDecoByLine.valueAt(i);
            for (Decoration d : list) {
                if (!d.isError() || d.type != DECO_SQUIGGLE || d.message == null || d.message.length() == 0)
                    continue;
                int errorStart = offsetOf(line, Math.max(0, Math.min(d.startCol, lineLength(line))));
                int errorEnd = offsetOf(line, Math.max(0, Math.min(d.endCol, lineLength(line))));
                if (SelectionDiagnosticRange.overlaps(start, end, errorStart, errorEnd)) return true;
            }
        }
        // 只使用当前真实诊断。编辑会立即清除旧装饰，后台新结果落地后刷新菜单。
        // Use only real current diagnostics; an edit clears the old decorations
        // at once and the menu refreshes when new background results arrive.
        return false;
    }

    private void scheduleSelectionActionsUpdate() {
        if (hasSelection()) closeParameterInfo();
        if (!hasSelection() || !isFocused() || !hasWindowFocus() || !isShown()) {
            dismissSelectionActions(true);
            return;
        }
        if (mSelectionActionsUpdatePosted || !isAttachedToWindow()) return;
        mSelectionActionsUpdatePosted = true;
        post(mSelectionActionsUpdate);
    }

    private void createSelectionActions() {
        final int[] labels = { R.string.selection_action_select_all, R.string.selection_action_copy, R.string.selection_action_cut,
                R.string.selection_action_paste, R.string.selection_action_more };
        mSelectionActionBar = new SelectionActionBar(getContext(), labels, 4,
            new SelectionActionBar.Listener() { @Override public void onAction(int action, View view) {
                if (!hasSelection()) { dismissSelectionActions(true); return; }
                if (action == 0) selectAll(); else if (action == 1) copySelection();
                else if (!mReadOnly && action == 2) cutSelection();
                else if (!mReadOnly && action == 3) paste(); else if (action == 4) showSelectionMore();
                scheduleSelectionActionsUpdate();
            }});
        mSelectionActionsRow = mSelectionActionBar.row();
        mSelectionActionButtons = mSelectionActionBar.buttons();
        mSelectionActionsPopup = mSelectionActionBar.popup();
        mSelectionActionsTheme = -1;
    }

    private boolean selectionIsIdentifier() {
        if (!hasSelection()) return false; int a=selStartAbs(), b=selEndAbs(); String t=getText();
        for (com.jide.app.lang.JavaLexer.Token x: com.jide.app.lang.JavaLexer.tokenize(t))
            if (x.kind==com.jide.app.lang.JavaLexer.T_IDENT && x.start==a && x.end==b) return true;
        return false;
    }

    /**
     * 注释定界符是一次精确的选区替换, 不格式化, 也不添加额外行。
     * Comment delimiters are one exact selection replacement, without formatting or extra lines.
     */
    private void applySelectionComment(int requestedMode) {
        if (mReadOnly || !hasSelection()) return;
        int start = selStartAbs(), end = selEndAbs();
        String source = getText();
        int mode = SelectionCommentActions.mode(source, start, end);
        if (requestedMode != mode || (mode != SelectionCommentActions.COMMENT
                && mode != SelectionCommentActions.UNCOMMENT)) return;
        String changed = SelectionCommentActions.apply(source, start, end, mode);
        if (source.equals(changed)) return;
        int tail = source.length() - end;
        String replacement = changed.substring(start, changed.length() - tail);
        replaceSelection(replacement, UndoGroup.OTHER);
    }

    private void showSelectionMore() {
        if (!hasSelection()) return;
        if (mSelectionMorePopup != null && mSelectionMorePopup.isShowing()) {
            mSelectionMorePopup.dismiss();
            return;
        }
        float d = getResources().getDisplayMetrics().density;
        int mode = SelectionCommentActions.mode(getText(), selStartAbs(), selEndAbs());
        boolean dark = mThemeKind == EditorTheme.THEME_DARK;
        com.jide.app.ui.ThemePopupMenu menu = new com.jide.app.ui.ThemePopupMenu(getContext(), dark);
        final int[] labels = { R.string.selection_action_delete, R.string.selection_action_comment,
                R.string.selection_action_uncomment, R.string.selection_action_smart_fix,
                R.string.selection_action_definition, R.string.selection_action_usages };
        for (int i = 0; i < labels.length; i++) {
            final int action = i;
            if ((action == 1 && mode != SelectionCommentActions.COMMENT)
                    || (action == 2 && mode != SelectionCommentActions.UNCOMMENT)
                    || (action == 3 && !selectionHasError())
                    || ((action == 4 || action == 5) && !selectionIsIdentifier())) continue;
            boolean enabled = action >= 4 || !mReadOnly;
            menu.add(labels[i], new Runnable() {
                @Override public void run() {
                    if (!hasSelection()) return;
                    if (action == 0) deleteSelectedText();
                    else if (action == 3 && selectionHasError())
                        mSmartFixListener.onSmartFixRequested(CodeEditorView.this, selStartAbs(), selEndAbs());
                    else if (action == 4 && mSymbolNavigationListener != null)
                        mSymbolNavigationListener.onGoToDefinition(CodeEditorView.this, selStartAbs(), selEndAbs());
                    else if (action == 5 && mSymbolNavigationListener != null)
                        mSymbolNavigationListener.onFindUsages(CodeEditorView.this, selStartAbs(), selEndAbs());
                    else if (action == 1 || action == 2)
                        applySelectionComment(action == 1 ? SelectionCommentActions.COMMENT : SelectionCommentActions.UNCOMMENT);
                    scheduleSelectionActionsUpdate();
                }
            }, enabled);
        }
        // 这个操作菜单保持编辑器的焦点与定位, 同时沿用工具栏的样式。
        // This action menu keeps the editor's focus and
        // positioning while sharing the toolbar's style.
        mSelectionMorePopup = menu.createWindow(false);
        View box = mSelectionMorePopup.getContentView();
        mSelectionMorePopup.setTouchInterceptor(new OnTouchListener() {
            @Override public boolean onTouch(View view, MotionEvent event) {
                int action = event.getActionMasked();
                boolean outside = action == MotionEvent.ACTION_OUTSIDE
                        || (action == MotionEvent.ACTION_DOWN && (event.getX() < 0 || event.getY() < 0
                        || event.getX() >= view.getWidth() || event.getY() >= view.getHeight()));
                if (!outside) return false;
                View more = mSelectionActionButtons[4];
                if (more == null || !more.isShown()) return false;
                Rect visible = new Rect();
                if (!more.getLocalVisibleRect(visible)) return false;
                int[] screen = new int[2];
                more.getLocationOnScreen(screen);
                visible.offset(screen[0], screen[1]);
                // 弹窗一直开着, 直到这个按钮的点击把它关掉。
                // 否则外部的 DOWN 会在点击之前就把它关掉, 于是又弹出替代菜单。按钮本身仍然收到触摸事件。
                // Keep the popup open until this button's click toggles it closed.
                // Otherwise the outside DOWN dismisses it before the click, which
                // would open a replacement. The button still gets the touch.
                return event.getRawX() >= visible.left && event.getRawX() < visible.right
                        && event.getRawY() >= visible.top && event.getRawY() < visible.bottom;
            }
        });
        // 操作栏本身属于另一个 PopupWindow。把第二个窗口锚定到它的子视图上,
        // 会让第一个窗口把这次点击当成外部触摸并立刻关闭菜单。
        // 改用屏幕坐标把它定位在编辑器窗口里。
        // The action row itself belongs to a different PopupWindow. Anchoring a
        // second window to that child lets the first window treat the click as an
        // outside touch and immediately dismiss the menu, so the second window is
        // positioned in the editor window with screen coordinates instead.
        box.measure(MeasureSpec.makeMeasureSpec(mSelectionMorePopup.getWidth(), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        int[] rowScreen = new int[2], editorScreen = new int[2], editorWindow = new int[2];
        mSelectionActionButtons[4].getLocationOnScreen(rowScreen);
        getLocationOnScreen(editorScreen);
        getLocationInWindow(editorWindow);
        int originX = editorScreen[0] - editorWindow[0];
        int originY = editorScreen[1] - editorWindow[1];
        Rect bounds = new Rect(); getWindowVisibleDisplayFrame(bounds);
        // 使用完整的 PopupWindow 边界, 而不是滚动后的行或内部内容视图,
        // 让两个浮动界面的右缘保持对齐。
        // Use the full PopupWindow bounds, rather than the scrolled row or an
        // inner content view, to keep both floating surfaces' right edges aligned.
        int right = Math.min(bounds.right, originX + mSelectionActionsX + mSelectionActionsWidth);
        int menuWidth = Math.min(box.getMeasuredWidth(), Math.max(1, right - bounds.left));
        int left = right - menuWidth;
        if (left < bounds.left) left = bounds.left;
        int menuX = left - originX;
        int menuY = rowScreen[1] - originY + mSelectionActionsRow.getHeight() + Math.round(6*d);
        Rect frame = new Rect(); getWindowVisibleDisplayFrame(frame);
        if (mTopOverlayHeight > 0)
            frame.top = Math.max(frame.top, editorScreen[1] + stickyContentTop());
        if (rowScreen[1] + mSelectionActionsRow.getHeight() + Math.round(6*d) + box.getMeasuredHeight() > frame.bottom)
            menuY = rowScreen[1] - originY - box.getMeasuredHeight() - Math.round(6*d);
        if (mTopOverlayHeight > 0) {
            menuY = Math.max(menuY, frame.top - originY);
            if (menuY + originY + box.getMeasuredHeight() > frame.bottom) {
                mSelectionMorePopup.dismiss();
                return;
            }
        }
        mSelectionMorePopup.setWidth(menuWidth);
        mSelectionMorePopup.showAtLocation(this, android.view.Gravity.TOP | android.view.Gravity.LEFT,
                menuX, menuY);
    }

    private void updateSelectionActions() {
        if (mMagnifierTouch.isActive() || mDragAutoScroll.isActive()) {
            dismissSelectionActions(false);
            return;
        }
        if (!hasSelection() || !isFocused() || !hasWindowFocus() || !isShown()
                || getWindowToken() == null) {
            dismissSelectionActions(true);
            return;
        }
        float density = getResources().getDisplayMetrics().density;
        int height = Math.round(40f * density), margin = Math.round(6f * density);
        int gap = Math.round(6f * density);
        Rect viewport = new Rect();
        getWindowVisibleDisplayFrame(viewport);
        Rect editorVisible = new Rect();
        if (!getGlobalVisibleRect(editorVisible) || viewport.isEmpty()) {
            dismissSelectionActions(false);
            return;
        }
        int[] screen = new int[2];
        getLocationOnScreen(screen);
        // 应用工具栏/tab上方空间通常已足够。无顶部栏的全屏布局才预留空间；
        // 整个拖动过程中该内边距保持不动，避免把手跳行。
        // The space above the app toolbar or tabs usually suffices, so padding is
        // reserved only in full-screen layouts without a top bar. That padding
        // stays fixed throughout the drag so the handle cannot jump rows.
        if (mTopOverlayHeight == 0 && mDragHandle == 0 && !mInSelectionDrag && mSelectionActionsReservedTop == 0) {
            int reserve = SelectionActionGeometry.topReserve(viewport.top, screen[1],
                    mPaddingTop, height, margin, gap);
            if (reserve > 0) {
                mSelectionActionsReservedTop = reserve;
                mPaddingTop += reserve;
                updateScrollRange();
                // 去掉首个可见行的局部滚动余量，使它完整落在固定预留空间下方。
                // Remove the first visible row's local scroll remainder
                // so it falls entirely below the reserved space.
                scrollToPosition(scrollXPosition(), scrollYPosition() - scrollYPosition() % Math.max(1, mLineHeight));
                invalidate();
            }
        }
        int visibleTop = screen[1] + stickyContentTop();
        editorVisible.top = Math.max(editorVisible.top, visibleTop);
        editorVisible.bottom = Math.min(editorVisible.bottom, viewport.bottom);
        if (mTopOverlayHeight > 0) viewport.top = Math.max(viewport.top, visibleTop);
        if (editorVisible.isEmpty() || viewport.isEmpty()) { dismissSelectionActions(false); return; }
        int[] selection = sortedSelection();
        int anchor = mDragHandle != 0 ? mDragHandle : mSelectionActionsAnchor;
        int line = anchor == 2 ? selection[2] : selection[0];
        int col = anchor == 2 ? selection[3] : selection[1];
        int[] position = displayPosOf(line, col);
        if (position == null) { dismissSelectionActions(false); return; }
        float lineTop = screen[1] + mPaddingTop + position[0] * mLineHeight - scrollYPosition();
        int anchorX = Math.round(screen[0] + contentLeftPx()
                + position[1] * mCharWidth - scrollXPosition());
        if (mDragHandle == 0 && !mInSelectionDrag
                && (lineTop + mLineHeight <= editorVisible.top || lineTop >= editorVisible.bottom)) {
            // 全选或长选区滚动后端点可能不在屏幕中，操作栏跟随仍可见的选中内容。
            // After select-all or a long selection scroll an endpoint may be off screen,
            // so the action bar follows the selected content that is still visible.
            int[] start = displayPosOf(selection[0], selection[1]);
            int[] end = displayPosOf(selection[2], selection[3]);
            int firstVisible = Math.max(0, (int) Math.floor((editorVisible.top - screen[1]
                    - mPaddingTop + scrollYPosition()) / Math.max(1, mLineHeight)));
            int row = start == null ? firstVisible : Math.max(start[0], firstVisible);
            if (end == null || row <= end[0]) {
                lineTop = screen[1] + mPaddingTop + row * mLineHeight - scrollYPosition();
                anchorX = Math.round(screen[0] + contentLeftPx());
            }
        }
        if (mDragHandle == 0 && !mInSelectionDrag) {
            anchorX = Math.max(editorVisible.left, Math.min(anchorX, editorVisible.right));
        }
        if (lineTop + mLineHeight <= editorVisible.top || lineTop >= editorVisible.bottom
                || anchorX < editorVisible.left || anchorX > editorVisible.right) {
            dismissSelectionActions(false);
            return;
        }
        if (mSelectionActionsPopup == null) createSelectionActions();
        boolean dark = mThemeKind == EditorTheme.THEME_DARK;
        if (mSelectionActionsTheme != mThemeKind) {
            if (mSelectionMorePopup != null) mSelectionMorePopup.dismiss();
            mSelectionActionBar.applyTheme(dark);
            mSelectionActionsTheme = mThemeKind;
        }
        ClipboardManager clipboard = (ClipboardManager) getContext()
                .getSystemService(Context.CLIPBOARD_SERVICE);
        boolean canPaste = clipboard != null && clipboard.hasPrimaryClip();
        boolean canFix = selectionHasError();

        for (int i = 0; i < mSelectionActionButtons.length; i++) {
            boolean enabled = i == 0 || i == 1 || i == 4 || (!mReadOnly && (i != 3 || canPaste));
            mSelectionActionButtons[i].setEnabled(enabled);
            mSelectionActionButtons[i].setAlpha(enabled ? 1f : 0.38f);
        }
        mSelectionActionsRow.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
        SelectionActionGeometry.Placement placement = SelectionActionGeometry.above(
                viewport.left, viewport.top, viewport.right, viewport.bottom, anchorX, Math.round(lineTop),
                mSelectionActionsRow.getMeasuredWidth(), height, margin, gap);
        if (!placement.visible) { dismissSelectionActions(false); return; }
        int[] window = new int[2];
        getLocationInWindow(window);
        int x = placement.left - (screen[0] - window[0]);
        int y = placement.top - (screen[1] - window[1]);
        if (!mSelectionActionsPopup.isShowing()) {
            mSelectionActionsPopup.setWidth(placement.width);
            mSelectionActionsPopup.showAtLocation(this, android.view.Gravity.TOP
                    | android.view.Gravity.LEFT, x, y);
        } else if (x != mSelectionActionsX || y != mSelectionActionsY
                || placement.width != mSelectionActionsWidth) {
            // 展开的菜单使用点击时操作栏的边界。
            // 拖动或滚动使该操作栏移动时关闭菜单。
            // The expanded menu uses the action bar's bounds from the
            // click and closes when dragging or scrolling moves that bar.
            if (mSelectionMorePopup != null) mSelectionMorePopup.dismiss();
            mSelectionActionsPopup.update(x, y, placement.width, height);
        }
        mSelectionActionsX = x;
        mSelectionActionsY = y;
        mSelectionActionsWidth = placement.width;
    }

    private void dismissSelectionActions(boolean releaseSpace) {
        if (mSelectionActionsPopup != null) mSelectionActionsPopup.dismiss();
        if (mSelectionMorePopup != null) mSelectionMorePopup.dismiss();
        if (releaseSpace && mTopOverlayHeight == 0 && mSelectionActionsReservedTop > 0) {
            int reserve = mSelectionActionsReservedTop;
            mSelectionActionsReservedTop = 0;
            mPaddingTop -= reserve;
            updateScrollRange();
            scrollTo(getScrollX(), Math.max(minScrollY(), getScrollY() - reserve));
            invalidate();
        }
        removeCallbacks(mSelectionActionsUpdate);
        mSelectionActionsUpdatePosted = false;
    }

    // 剪贴板。
    // Clipboard.
    private boolean copySelectionToClipboard() {
        String sel = getSelectedText();
        if (sel == null || sel.length() == 0) return false;
        ClipboardManager cm = (ClipboardManager) getContext()
                .getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null) return false;
        cm.setPrimaryClip(ClipData.newPlainText("jide", sel));
        return true;
    }

    private boolean cutSelectionToClipboard() {
        if (mReadOnly) return false;
        if (!copySelectionToClipboard()) return false;
        deleteSelection();
        notifyIME();
        return true;
    }

    private boolean pasteFromClipboard() {
        if (mReadOnly) return true;
        ClipboardManager cm = (ClipboardManager) getContext()
                .getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null || !cm.hasPrimaryClip()) return false;
        ClipData clip = cm.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) return false;
        CharSequence t = clip.getItemAt(0).coerceToText(getContext());
        if (t == null) return false;
        commitText(t.toString(), 1, UndoGroup.OTHER);
        return true;
    }

    private void replaceSelection(String text, int undoKind) {
        if (hasSelection()) {
            int[] sel = sortedSelection();
            // 用一次编辑替换整个区间, 让粘贴/输入法替换只产生一个撤销快照,
            // 而不是删除加插入两个快照。
            // Replace the complete range in one edit so a paste or IME replacement
            // creates one undo snapshot instead of delete and insert snapshots.
            applyReplace(sel[0], sel[1], sel[2], sel[3], text, undoKind);
        } else applyReplace(mCurLine, mCurCol, mCurLine, mCurCol, text, undoKind);
    }

    /**
     * 回车(硬件/软键盘同一入口)：复制当前行缩进；
     * 光标前以 '{' 结尾时增加一级缩进；光标位于 {...} 之间时空行缩进一层、'}' 另起一行对齐。
     * Enter through one entry point for hardware and soft keyboards: copy the current
     * row's indent, add one level when the text before the caret ends with '{', and
     * between {...} indent the empty line one level and put '}' on its own aligned line.
     */
    private void insertNewline() {
        if (mReadOnly) return;
        clearComposing();
        if (hasSelection()) deleteSelection();
        int col = Math.min(mCurCol, lineLength(mCurLine));
        boolean inComment = cursorInBlockComment();
        boolean lineStartsInComment = mBlockState[mCurLine] == RuleHighlighter.STATE_BLOCK_COMMENT;
        boolean javaSyntax = "Java".equals(mLangSpec.name) && !cursorInStringOrChar();
        EditorTextOps.Result ins = SmartEnter.insert(mLines.get(mCurLine).toString(), col,
                mCodeStyle, javaSyntax, inComment, lineStartsInComment,
                commentOwnerIndent(mCurLine, lineStartsInComment));
        applyReplace(mCurLine, col, mCurLine, col, ins.text, UndoGroup.OTHER);
        // applyReplace 后光标在插入文本末行; 花括号场景需回到上一行(空行缩进处)。
        // After applyReplace the caret is on the last inserted row, and
        // the brace cases move it back up to the indented empty row.
        int caretLine = EditorTextOps.caretLine(ins, mCurLine);
        traceDiag("insNL from=" + col + " insLen=" + ins.text.length()
                + " ins=" + truncate(ins.text.replace("\n", "\\n"), 40)
                + " caretLine=" + caretLine + " caretCol=" + ins.caretCol);
        setCursor(caretLine, ins.caretCol, true);
    }

    private void insertTab() {
        if (mReadOnly) return;
        clearComposing();
        if (hasSelection()) deleteSelection();
        int vc = textColToVisualCol(mCurLine, mCurCol);
        int spaces = mTabSize - (vc % mTabSize);
        applyReplace(mCurLine, mCurCol, mCurLine, mCurCol, repeatSpaces(spaces),
                UndoGroup.TYPING);
    }

    private static String repeatSpaces(int n) {
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++) sb.append(' ');
        return sb.toString();
    }

    private void moveCursor(int dCol, int dLine) { moveCursor(dCol, dLine, false); }

    /**
     * 光标移动。
     * Caret movement.
     *
     * @param extend 按住 Shift 的导航: 只移动光标、锚点不动, 选区扩展或收缩; 垂直移动保留目标列 / Shift navigation keeps the anchor and goal column.
     */
    private void moveCursor(int dCol, int dLine, boolean extend) {
        if (hasSelection() && !extend) {
            // 不扩选: 先把光标折到选区的一端(原有行为)。
            // Without extension the caret first collapses to one end of the selection.
            int[] sel = sortedSelection();
            if (dCol > 0 || dLine > 0) setCursor(sel[2], sel[3], true);
            else setCursor(sel[0], sel[1], true);
            return;
        }
        if (dLine == 0) {
            mGoalCol = -1;
            // 折叠块: 从收尾 { 右移 -> 直接到 } 之后; 从 } 之后(折叠末尾虚拟光标)左移 -> 回到 { 之前。
            // 折叠块是一个整体, 光标不允许停在 { 与 } 之间。
            // Folds move as one unit: from the trailing { a right move goes straight
            // after }, and from the virtual end-of-fold caret after } a left move
            // returns to before {, so the caret never stops between { and }.
            if (FoldCaret.shouldJumpToFoldEnd(dCol, isFolded(mCurLine), mCurCol,
                    lastOpenBraceCol(mCurLine))) {
                int al = mAnchorLine, ac = mAnchorCol;
                placeFoldEndCaret(mCurLine);
                if (extend) {          // Shift 扩选: 锚点不动。 / Shift extension keeps the anchor.
                    mAnchorLine = al;
                    mAnchorCol = ac;
                }
                notifyListener();
                return;
            }
            if (FoldCaret.shouldStepOutToBrace(dCol, isFolded(mCurLine), mCurCol,
                    lastOpenBraceCol(mCurLine))) {
                // 光标停在 { 之后(点击折叠块的落点): 左移退出到 { 处, 不往占位区里走。
                // A caret placed after {, the landing point of a fold tap,
                // moves left out to { instead of entering the placeholder area.
                setCursor(mCurLine, lastOpenBraceCol(mCurLine), !extend);
                return;
            }
            // 折叠末尾的虚拟光标落在收尾行尾段里时: 左右在尾段内逐列走,
            // 走到两端才跨出去 —— 左端回到 `{` 处(折叠块当整体), 右端落到块后第一个可见行行首。
            // When the virtual end-of-fold caret sits in the closing line's tail,
            // horizontal moves step through the tail column by column and only leave
            // it at either end: the left end returns to `{`, since the block is one
            // unit, and the right end reaches the first visible row after the block.
            if (mFoldEndCaret) {
                int[] tr = mFolds.rangeAt(mFoldEndCaretLine);
                int closeCol = (tr == null) ? -1
                        : FoldTail.closeBraceCol(mLines.get(tr[1]), skipOf(tr[1]));
                int tailLen = (closeCol < 0) ? 0
                        : FoldTail.tailAfterClose(mLines.get(tr[1]), skipOf(tr[1])).length();
                if (tailLen > 0) {
                    int start = FoldTail.tailStart(closeCol);
                    int end = start + tailLen;
                    int nc = mCurCol + dCol;
                    if (nc >= start && nc <= end) {
                        int al = mAnchorLine, ac = mAnchorCol;
                        placeFoldEndCaret(mFoldEndCaretLine, nc, false);
                        // Shift 扩选: 锚点不动。
                        // Shift extension keeps the anchor.
                        if (extend) {
                            mAnchorLine = al;
                            mAnchorCol = ac;
                        }
                        notifyListener();
                        return;
                    }
                    if (dCol < 0) {
                        int startLine = mFoldEndCaretLine;
                        mFoldEndCaret = false;
                        mFoldEndCaretLine = -1;
                        setCursor(startLine, lastOpenBraceCol(startLine), !extend);
                        return;
                    }
                    int after = tr[1] + 1;
                    mFoldEndCaret = false;
                    mFoldEndCaretLine = -1;
                    setCursor(Math.min(after, lineCount() - 1), 0, !extend);
                    return;
                }
            }
            if (FoldCaret.shouldJumpToFoldStart(dCol, mFoldEndCaret)) {
                int startLine = mFoldEndCaretLine;
                mFoldEndCaret = false;
                mFoldEndCaretLine = -1;
                setCursor(startLine, lastOpenBraceCol(startLine), !extend);
                return;
            }
            // 水平移动: 到行首/行尾继续走跨行(行尾右移 -> 下一行行首; 行首左移 -> 上一行行尾),
            // 否则扩选到行末就停住、选不到下一行。口径收在纯类 CaretStep。
            // Horizontal moves continue across rows at a row start or end, going from the row end
            // to the next row start and from the row start to the previous row end, so extension
            // does not stop at the last column. The rule lives in the pure CaretStep class.
            int[] p = CaretStep.step(mCaretLines, mCurLine, mCurCol, dCol);
            setCursor(p[0], p[1], !extend);
            return;
        }
        // 垂直移动按可见行走: 折叠块在屏幕上只占一行, 所以上下移动要整块跨过(而不是落进隐藏行)。
        // 用 `mCurLine + dLine` 做逻辑行算术, 折叠时会把光标送进隐藏行 -> 触发展开。
        // Vertical moves follow visible rows, so a folded block counts as
        // the single row it occupies and the caret crosses it whole instead
        // of landing on a hidden line. Logical row arithmetic on `mCurLine +
        // dLine` would put the caret on a hidden line and expand the fold.
        int row = caretRow();
        if (row < 0) row = rowOf(mCurLine);
        int lastRow = Math.max(0, mFolds.visibleRowCount() - 1);
        int target = Math.max(0, Math.min(row + dLine, lastRow));
        while (target >= 0 && target <= lastRow && mFolds.lineOfRow(target) < 0)
            target += dLine > 0 ? 1 : -1;
        int line = mFolds.lineOfRow(target);
        if (line < 0) line = mCurLine;
        if (mGoalCol < 0) mGoalCol = mCurCol;
        int col = Math.min(mGoalCol, lineLength(line));
        if (isFolded(line)) col = FoldCaret.maxColOnFoldedLine(col, lastOpenBraceCol(line));
        // collapse=false 即"保留锚点" -> 扩选。
        // collapse=false keeps the anchor, which extends the selection.
        setCursor(line, col, !extend);
    }

    /**
     * Home/End(可带 Shift 扩选到行首/行尾)。
     * Home and End, with Shift extending to the row start or end.
     */
    private void moveCursorToLineEdge(boolean home, boolean extend) {
        mGoalCol = -1;
        setCursor(mCurLine, home ? 0 : lineLength(mCurLine), !extend);
    }

    // 撤销 / 重做。
    // Undo and redo.
    private Snapshot makeSnapshot() {
        // 行对象一旦插入实时行列表就不可变。
        // Line objects are immutable once inserted into the live line list.
        ArrayList<StringBuilder> copy = new ArrayList<>(mLines);
        return new Snapshot(copy, mCurLine, mCurCol, mAnchorLine, mAnchorCol,
                getScrollX(), getScrollY(), mTotalLength, mSyntaxByLine, mMethodUsages, mUnusedMembers, mSyntaxEnvironment,
                mStickyModel, mLangSpec);
    }

    private void restoreSnapshot(Snapshot s) {
        mInlineComposingRevision = -1;
        pauseInlineCompletion();
        invalidateCompletionForTextChange();
        closeCompletion();
        cancelPendingCaretCenter();
        mFoldEndCaret = false;
        mFoldEndCaretLine = -1;
        setMethodUsages(java.util.Collections.<MethodUsage>emptyList());
        setUnusedMembers(java.util.Collections.<MethodUsage>emptyList());
        // 整体换文本(撤销/重做走这里): 必须重新调度诊断, 否则撤销后仍显示旧波浪线。
        // Whole-text replacement, the path used by undo and redo, must reschedule
        // diagnostics; otherwise undo keeps showing the old squiggles.
        invalidateDiagnosticsForTextChange();
        if (analysisProvider() != null) scheduleDiagnostics();
        // 快照只为它自己的文本携带样式。这些样式在提供器重绑(例如保存)之后仍然有效,
        // 所以即使分析环境代际已经改变, 撤销/重做也必须恢复它们;
        // 新的代际随后仍会异步复查恢复的文本。
        // A snapshot carries styles for exactly its own text. They remain valid
        // across a provider rebind such as a save, so undo and redo must restore
        // them even when the analysis environment generation changed, and the
        // new generation still rechecks the restored text asynchronously.
        mSyntaxByLine = s.syntax;
        mLines = s.lines;
        mCompStart = mCompEnd = -1;
        closeCompletion();
        int n = lineCount();
        mCurLine = Math.min(s.curLine, n - 1);
        mCurCol = Math.min(s.curCol, lineLength(mCurLine));
        mAnchorLine = Math.min(s.anchorLine, n - 1);
        mAnchorCol = Math.min(s.anchorCol, lineLength(mAnchorLine));
        rebuildAll();
        if (mMethodUsageAnalysisEnabled && s.stickyLanguage.sameRules(mLangSpec) && analysisProvider() != null)
            setMethodUsages(MethodUsage.pending(s.methodUsages));
        if (mUnusedMemberHighlightEnabled && s.stickyLanguage.sameRules(mLangSpec) && analysisProvider() != null)
            setUnusedMembers(MethodUsage.pending(s.unusedMembers));
        if (s.stickyLanguage.sameRules(mLangSpec)) mStickyModel = s.sticky;
        scrollTo(Math.min(s.scrollX, mMaxScrollX), Math.max(minScrollY(), Math.min(s.scrollY, mMaxScrollY)));
        mStickyMotion.snap(stickyLayout(scrollYPosition()));
        mCaretOn = true;
        mLastBlink = SystemClock.uptimeMillis();
        ensureCursorVisible();
        invalidate();
        notifyIME();
        notifyListener();
        mRestoringHistory = true;
        // 保留脏标记/诊断回调, 跳过自动草稿重写。
        // Keep dirty and diagnostic callbacks, skip automatic draft rewrites.
        try { notifyTextChanged(); }
        finally { mRestoringHistory = false; }
    }

    /**
     * 按命令类型决定是否与上一次编辑合并(IDEA UndoManager 语义)。
     * Decide from the command kind whether to merge with
     * the previous edit, following IDEA's UndoManager.
     */
    private void maybePushUndo(int kind) {
        if (mSuppressUndo || kind == UndoGroup.NONE) return;
        long now = SystemClock.uptimeMillis();
        if (UndoGroup.shouldPush(mLastUndoKind, mLastEditTime, kind, now, UNDO_COALESCE_MS)) {
            pushUndoSnapshot();
        }
        mLastEditTime = now;
        mLastUndoKind = kind;
    }

    private void pushUndoSnapshot() {
        Snapshot s = makeSnapshot();
        mUndoStack.push(s);
        mUndoChars += s.chars;
        while (mUndoStack.size() > MAX_UNDO_STACK) {
            mUndoChars -= mUndoStack.removeLast().chars;
        }
        while (mUndoChars > MAX_UNDO_CHARS && mUndoStack.size() > 1) {
            mUndoChars -= mUndoStack.removeLast().chars;
        }
        mRedoStack.clear();
    }

    // 输入法。
    // Input method.
    @Override
    public boolean onCheckIsTextEditor() {
        return true;
    }

    @Override
    public InputConnection onCreateInputConnection(EditorInfo outAttrs) {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
                | EditorInfo.IME_FLAG_NO_FULLSCREEN
                | EditorInfo.IME_FLAG_NO_ENTER_ACTION;
        outAttrs.initialSelStart = selStartAbs();
        outAttrs.initialSelEnd = selEndAbs();
        if (mInputConnection == null) {
            mInputConnection = new EditorInputConnection();
        }
        return mInputConnection;
    }

    private void notifyIME() {
        if (hasComposingText()) pauseInlineCompletion();
        scheduleSelectionActionsUpdate();
        InputMethodManager imm = (InputMethodManager) getContext()
                .getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm == null || !imm.isActive(this)) return;
        int s1 = selStartAbs(), s2 = selEndAbs();
        int cs = mCompStart, ce = mCompEnd;
        if (cs < 0 || ce < 0 || cs > ce) { cs = -1; ce = -1; }
        try {
            // 框架会校验范围合法性, 非法直接抛 IllegalArgumentException。
            // The framework validates the range and throws
            // IllegalArgumentException when it is invalid.
            imm.updateSelection(this, Math.min(s1, s2), Math.max(s1, s2), cs, ce);
        } catch (RuntimeException e) {
            android.util.Log.w("CodeEditor", "updateSelection failed, fallback", e);
            try {
                imm.updateSelection(this, Math.min(s1, s2), Math.max(s1, s2), -1, -1);
            } catch (Throwable ignore) { }
        }
    }

    private void clearComposing() {
        mInlineComposingRevision = -1;
        mInlineComposingCaret = -1;
        if (mCompStart >= 0) {
            mCompStart = -1;
            mCompEnd = -1;
            invalidate();
        }
    }

    private void notifyListener() {
        if (mInlineCompletion != null) mInlineCompletion.positionChanged();
        scheduleSelectionActionsUpdate();
        if (mCursorListener != null) mCursorListener.onCursorChanged(mCurLine, mCurCol);
    }

    /**
     * 文本真的变了才回调(纯光标移动不触发), 两个换文本入口与增量编辑漏斗各调一次。
     * Report only when the text really changed, never for a bare caret move; the two
     * whole-text entry points and the incremental edit funnel each call it once.
     */
    private void notifyTextChanged() {
        scheduleStickyAnalysis();
        if (!mFindQuery.isEmpty()) refreshSearch(mFindQuery, mFindCaseSensitive, mFindRegex, mFindWholeWord);
        if (mTextChangeListener != null) mTextChangeListener.onTextChanged();
    }

    /**
     * 直接实现 InputConnection：所有文本操作路由到本 View 的行列模型。
     * Implement InputConnection directly, routing every
     * text operation to this View's line and column model.
     */
    private class EditorInputConnection implements InputConnection {

        @Override
        public boolean commitText(CharSequence text, int newCursorPosition) {
            CodeEditorView.this.commitImeText(text == null ? "" : text.toString(),
                    newCursorPosition);
            return true;
        }

        @Override
        public boolean deleteSurroundingText(int beforeLength, int afterLength) {
            if (mReadOnly) return true;
            long revisionBefore = mTextRevision;
            clearComposing();
            if (hasSelection()) { deleteSelection(); if (mTextRevision != revisionBefore) scheduleInlineCompletion(); return true; }
            int cur = cursorAbs();
            int start = Math.max(0, cur - beforeLength);
            int end = Math.min(mTotalLength, cur + afterLength);
            if (end > start) replaceRangeAbs(start, end, "", UndoGroup.DELETING);
            if (mTextRevision != revisionBefore) scheduleInlineCompletion();
            return true;
        }

        @Override
        public boolean deleteSurroundingTextInCodePoints(int beforeLength, int afterLength) {
            return deleteSurroundingText(beforeLength, afterLength);
        }

        @Override
        public boolean setComposingText(CharSequence text, int newCursorPosition) {
            if (mReadOnly) return true;
            long revisionBefore = mTextRevision;
            String s = text == null ? "" : text.toString().replace("\r\n", "\n");
            int start = hasComposingText() ? mCompStart : selStartAbs();
            int end = hasComposingText() ? mCompEnd : selEndAbs();
            String previous = hasComposingText() ? getTextRange(start, end) : "";
            boolean newInput = hasNewInlineInput(previous, s);
            clearComposing();
            pauseInlineCompletion();
            if (!s.equals(getTextRange(start, end))) replaceRangeAbs(start, end, s, UndoGroup.TYPING);
            if (!s.isEmpty()) {
                mCompStart = start;
                mCompEnd = start + s.length();
            }
            setImeCursor(start, s.length(), newCursorPosition);
            if (newInput && mTextRevision != revisionBefore && hasComposingText()) {
                mInlineComposingRevision = mTextRevision;
                mInlineComposingCaret = cursorAbs();
            }
            invalidate();
            notifyIME();
            return true;
        }

        @Override
        public boolean commitCompletion(android.view.inputmethod.CompletionInfo text) {
            return false;
        }

        @Override
        public boolean commitCorrection(android.view.inputmethod.CorrectionInfo correctionInfo) {
            if (mReadOnly) return true;
            if (correctionInfo == null) return false;
            CharSequence t = correctionInfo.getNewText();
            if (t == null) return false;
            if (mCompStart >= 0) {
                boolean result = setComposingText(t, 1);
                mInlineComposingRevision = -1;
                return result;
            }
            CodeEditorView.this.commitText(t.toString(), 1, UndoGroup.TYPING);
            return true;
        }

        @Override
        public boolean performContextMenuAction(int id) {
            if (id == android.R.id.selectAll) {
                selectAll();
                notifyIME();
                return true;
            }
            if (id == android.R.id.copy) {
                return copySelectionToClipboard();
            }
            if (id == android.R.id.cut) {
                return cutSelectionToClipboard();
            }
            if (id == android.R.id.paste || id == android.R.id.pasteAsPlainText) {
                return pasteFromClipboard();
            }
            return false;
        }

        @Override
        public boolean setComposingRegion(int start, int end) {
            if (mReadOnly) return true;
            mInlineComposingRevision = -1;
            pauseInlineCompletion();
            if (end <= start) {
                clearComposing();
            } else {
                mCompStart = Math.max(0, Math.min(start, mTotalLength));
                mCompEnd = Math.max(0, Math.min(end, mTotalLength));
                if (mCompEnd <= mCompStart) clearComposing();
            }
            notifyIME();
            return true;
        }

        @Override
        public boolean finishComposingText() {
            if (mReadOnly) return true;
            boolean manualChange = hasComposingText() && mInlineComposingRevision == mTextRevision
                    && mInlineComposingCaret == cursorAbs();
            clearComposing();
            if (manualChange) scheduleInlineCompletion();
            notifyIME();
            return true;
        }

        @Override
        public CharSequence getTextBeforeCursor(int n, int flags) {
            int cur = selStartAbs();
            return getTextRange(Math.max(0, cur - n), cur);
        }

        @Override
        public CharSequence getTextAfterCursor(int n, int flags) {
            int cur = selEndAbs();
            return getTextRange(cur, Math.min(mTotalLength, cur + n));
        }

        @Override
        public CharSequence getSelectedText(int flags) {
            if (!hasSelection()) return null;
            int[] sel = sortedSelection();
            return getTextRange(offsetOf(sel[0], sel[1]), offsetOf(sel[2], sel[3]));
        }

        @Override
        public ExtractedText getExtractedText(ExtractedTextRequest request, int flags) {
            ExtractedText et = new ExtractedText();
            et.partialStartOffset = -1;
            et.partialEndOffset = -1;
            et.startOffset = 0;
            et.selectionStart = selStartAbs();
            et.selectionEnd = selEndAbs();
            if (request != null && request.hintMaxChars > 0
                    && mTotalLength > request.hintMaxChars) {
                int from = Math.max(0, et.selectionStart - request.hintMaxChars / 2);
                int to = Math.min(mTotalLength, from + request.hintMaxChars);
                from = Math.max(0, to - request.hintMaxChars);
                et.text = getTextRange(from, to);
                et.partialStartOffset = from;
                et.partialEndOffset = to;
            } else {
                et.text = getTextRange(0, mTotalLength);
            }
            return et;
        }

        @Override
        public boolean setSelection(int start, int end) {
            dismissCaretMagnifier(true);
            if (!isFocused()) {
                // 失焦后输入法会话收尾可能发送折叠选区的调用, 忽略以保住用户选区。
                // After a focus loss the ending input method session may send a call that
                // collapses the selection, which is ignored to keep the user's selection.
                return false;
            }
            int a = Math.max(0, Math.min(start, mTotalLength));
            int b = Math.max(0, Math.min(end, mTotalLength));
            boolean selectionChanged = a != mLineStart[mAnchorLine] + mAnchorCol || b != cursorAbs();
            if (selectionChanged) cancelPendingCaretCenter();
            if (mCompletionOpen && (mCurLine != lineOf(b) || mCurCol != b - mLineStart[lineOf(b)])) {
                closeCompletion();
            }
            mAnchorLine = lineOf(a);
            mAnchorCol = a - mLineStart[mAnchorLine];
            mCurLine = lineOf(b);
            mCurCol = b - mLineStart[mCurLine];
            if (selectionChanged) ensureCursorVisible();
            else if (mPendingCaretCenter.isActive()) applyPendingCaretCenter();
            updateBracketMatch();
            invalidate();
            notifyListener();
            return true;
        }

        @Override
        public boolean performEditorAction(int editorAction) {
            return false;
        }

        @Override
        public boolean sendKeyEvent(KeyEvent event) {
            return handleKeyEvent(event);
        }

        @Override
        public boolean beginBatchEdit() { return true; }

        @Override
        public boolean endBatchEdit() { return true; }

        @Override
        public boolean requestCursorUpdates(int cursorUpdateMode) {
            return false;
        }

        @Override
        public boolean clearMetaKeyStates(int states) {
            return false;
        }

        @Override
        public int getCursorCapsMode(int reqModes) {
            return 0;
        }

        @Override
        public android.os.Handler getHandler() {
            return null;
        }

        @Override
        public void closeConnection() {
            clearComposing();
            notifyIME();
        }

        @android.annotation.TargetApi(25)
        @Override
        public boolean commitContent(InputContentInfo inputContentInfo, int flags,
                Bundle opts) {
            return false;
        }

        @Override
        public boolean performPrivateCommand(String action, Bundle data) {
            return false;
        }

        @Override
        public boolean reportFullscreenMode(boolean enabled) {
            return false;
        }
    }

    private void replaceRangeAbs(int start, int end, String text, int undoKind) {
        if (end <= start) {
            int l = lineOf(start), c = start - mLineStart[l];
            applyReplace(l, c, l, c, text, undoKind);
        } else {
            int sl = lineOf(start), sc = start - mLineStart[sl];
            // End 是排他位置: 位于换行之后时属于下一行。
            // End is an exclusive position: after a newline it belongs to the next line.
            int el = lineOf(end), ec = end - mLineStart[el];
            applyReplace(sl, sc, el, ec, text, undoKind);
        }
    }

    private void setCursorAbs(int off) {
        cancelPendingCaretCenter();
        int l = lineOf(off);
        int c = off - mLineStart[l];
        mCurLine = l;
        mCurCol = c;
        mAnchorLine = l;
        mAnchorCol = c;
        ensureCursorVisible();
        invalidate();
        notifyListener();
    }

    // 焦点 / 状态。
    // Focus and state.
    @Override
    protected void onFocusChanged(boolean gainFocus, int direction,
            Rect previouslyFocusedRect) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect);
        if (!gainFocus) pauseInlineCompletion();
        if (!gainFocus) stopDragAutoScroll();
        if (!gainFocus) cancelPendingCaretCenter();
        if (!gainFocus) dismissCaretMagnifier(true);
        mCaretOn = gainFocus;
        mLastBlink = SystemClock.uptimeMillis();
        if (!gainFocus) dismissSelectionActions(true);
        else scheduleSelectionActionsUpdate();
        invalidate();
        // 不再因获得焦点自动弹键盘: 只有用户点击编辑器才弹(见 handleTapUp)。
        // Gaining focus no longer raises the keyboard; only a
        // user tap on the editor does, as handled in handleTapUp.
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        // 输入法高度变化只改变视口尺寸; 只让过期的输入快照失效。
        // IME height changes only resize the viewport,
        // so only a stale input snapshot is invalidated.
        if (mInlineCompletion != null) mInlineCompletion.positionChanged();
        dismissCaretMagnifier(true);
        updateScrollRange();
        mStickyMotion.snap(stickyLayout(scrollYPosition()));
        // 关闭输入法会放大视口; 保持用户当前的阅读位置。
        // Closing the IME enlarges the viewport, so the user's reading position is kept.
        if ((oldh <= 0 || h < oldh || w != oldw)
                && (mTopOverlayHeight == 0 || isFocused())) ensureCursorVisible();
        // 会话还原请求的滚动位置: 等尺寸就绪后最后落 —— 排在 ensureCursorVisible 之后,
        // 否则"把光标露出来"会把刚还原的位置又拉走。
        // A session-restore scroll request is applied last, once the size
        // is ready and after ensureCursorVisible; otherwise revealing the
        // caret would pull the restored position away again.
        if (mPendingScrollX != NO_PENDING_SCROLL) {
            int px = mPendingScrollX, py = mPendingScrollY;
            mPendingScrollX = mPendingScrollY = NO_PENDING_SCROLL;
            applyScrollClamped(px, py);
        }
        if (mParamInfoOpen) layoutParameterInfo();
        if (mCompletionOpen) layoutCompletionPopup();
        scheduleSelectionActionsUpdate();
        // 先完成常规光标可见性/会话恢复，再按本次显式跳转的可见区域最后定位。
        // Finish ordinary caret visibility and session restore first,
        // then position by the visible area of this explicit jump.
        applyPendingCaretCenter();
        scheduleDragAutoScrollFrame();
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility != VISIBLE) pauseInlineCompletion();
        if (visibility != VISIBLE) closeCompletion();
        if (visibility != VISIBLE) stopDragAutoScroll();
        if (visibility != VISIBLE) cancelPendingCaretCenter();
        if (visibility != VISIBLE) dismissCaretMagnifier(true);
        if (visibility != VISIBLE) dismissSelectionActions(true);
        else scheduleSelectionActionsUpdate();
    }

    @Override
    public void onWindowFocusChanged(boolean hasWindowFocus) {
        super.onWindowFocusChanged(hasWindowFocus);
        if (!hasWindowFocus) pauseInlineCompletion();
        if (!hasWindowFocus) stopDragAutoScroll();
        if (!hasWindowFocus) cancelPendingCaretCenter();
        if (!hasWindowFocus) dismissCaretMagnifier(true);
        if (!hasWindowFocus) dismissSelectionActions(true);
        else scheduleSelectionActionsUpdate();
        if (!hasWindowFocus) {
            boolean visNow = isKeyboardVisibleNow();
            if (!visNow) {
                // 键盘收起状态离开: 隐藏标记拦不住系统/输入法按会话恢复,
                // 直接清焦点掐断输入会话; 返回时没有文本目标可恢复键盘,
                // 用户点击编辑器时 handleTapUp 会 requestFocus 重新弹出。
                // Leaving with the keyboard hidden: a hidden flag does not stop the system
                // or the input method from restoring it with the session, so clearing the
                // focus ends the input session. Nothing then restores the keyboard on
                // return, and a user tap brings it back through requestFocus in handleTapUp.
                hideKeyboard();
                clearFocus();
            }
            // 键盘展开状态离开: 保持焦点, 交给系统/输入法随任务恢复(无二次弹出动画)。
            // Leaving with the keyboard shown keeps the focus and lets the system or
            // input method restore it with the task, without a second show animation.
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        getViewTreeObserver().addOnGlobalLayoutListener(mLayoutListener);
        mAnalysisDetached = false;
        if (mStickyDirty) scheduleStickyAnalysis();
        if (mFoldingEnabled || mBlockGuidesEnabled) postDelayed(mFoldRunnable, 300);
        if (mAnalysisDirty && analysisProvider() != null) scheduleDiagnostics();
        else scheduleMethodUsageAnalysis();
    }

    @Override
    protected void onDetachedFromWindow() {
        pauseInlineCompletion();
        if (mInlineCompletion != null) mInlineCompletion.release();
        stopDragAutoScroll();
        cancelPendingCaretCenter();
        dismissCaretMagnifier(true);
        if (mCaretMagnifier != null) { mCaretMagnifier.release(); mCaretMagnifier = null; }
        mAnalysisDetached = true;
        mMethodUsageTouch = false;
        mMethodUsagePressed = null;
        mStickyMotion.clear();
        cancelStickyWork(true);
        removeCallbacks(mFoldRunnable);
        if (mStructureWorker != null) { mStructureWorker.close(); mStructureWorker = null; }
        mStickyTouch = false;
        mStickyPressedLine = -1;
        cancelDiagnosticsWork();
        mDiagnosticsGeneration++;
        removeCallbacks(mDiagnosticsRunnable);
        if (mAnalysisDirty && analysisProvider() != null) setDiagnosticsState(DiagnosticsState.PAUSED, null);
        dismissSelectionActions(true);
        mSelectionActionsPopup = null;
        mSelectionActionBar = null;
        mSelectionActionsRow = null;
        for (int i = 0; i < mSelectionActionButtons.length; i++) mSelectionActionButtons[i] = null;
        stopCompletionTasks();
        saveCompletionUsage();
        getViewTreeObserver().removeOnGlobalLayoutListener(mLayoutListener);
        super.onDetachedFromWindow();
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (visibility != VISIBLE) pauseInlineCompletion();
        if (visibility != VISIBLE) closeCompletion();
        if (visibility != VISIBLE) stopDragAutoScroll();
        if (visibility != VISIBLE) cancelPendingCaretCenter();
        if (visibility != VISIBLE) dismissCaretMagnifier(true);
    }

    /**
     * 键盘遮挡补偿：adjustResize 正常时窗口随键盘缩小、r.top 不动(shift=0 不生效)；
     * 个别 ROM/悬浮键盘走 pan/覆盖模式时窗口被顶起 shift 像素，
     * 把这段高度计入滚动范围，保证最后一行仍可滚进可见区。
     * Keyboard occlusion compensation: with adjustResize working normally the window shrinks with
     * the keyboard and r.top stays put, so shift=0 and nothing applies. Some ROMs and floating
     * keyboards use pan or overlay mode and lift the window by shift pixels, so that height is
     * added to the scroll range and the last line can still scroll into the visible area.
     */
    private void updateKeyboardInset() {
        Rect r = new Rect();
        getWindowVisibleDisplayFrame(r);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        if (mScreenH != dm.heightPixels) {
            // 旋转/分屏等屏幕尺寸变化时重新定基线。
            // Re-baseline on screen size changes such as rotation or split screen.
            mScreenH = dm.heightPixels;
            mBaseVisibleTop = r.top;
            mBaseBottomInset = -1;
        }
        if (mBaseVisibleTop < 0) {
            mBaseVisibleTop = r.top;
        }
        if (mBaseBottomInset < 0) {
            mBaseBottomInset = Math.max(0, dm.heightPixels - r.bottom);
        }
        int shift = Math.max(0, mBaseVisibleTop - r.top);
        if (shift != mKeyboardInset) {
            boolean moreObscured = shift > mKeyboardInset;
            mKeyboardInset = shift;
            updateScrollRange();
            if (moreObscured && (mTopOverlayHeight == 0 || isFocused())) ensureCursorVisible();
        }
        // 键盘可见性: 底部遮挡增量(屏高-可见底 减基线)超过屏高 5% 视为键盘可见,
        // pan 与 resize 两种模式通用。
        // Keyboard visibility: a bottom occlusion delta, screen height minus
        // visible bottom minus the baseline, above 5% of the screen height
        // means the keyboard is visible, in both pan and resize modes.
        int kb = Math.max(0, (dm.heightPixels - r.bottom) - mBaseBottomInset);
        boolean vis = kb > dm.heightPixels / 20;
        if (mKeyboardVisible && !vis && hasWindowFocus()) {
            // 用户在应用内收起键盘(back 键/键盘按钮): 把窗口的输入法请求态固化为隐藏,
            // 防止切走再回来时系统按默认策略重新弹出。
            // 注意: 切后台导致的收起发生在失焦之后, hasWindowFocus()=false 不会打标,
            // 因此"展开态切走"仍由系统随任务无缝恢复。
            // When the user hides the keyboard inside the app, with the back key or the keyboard
            // button, the window's input method request state is pinned to hidden so the system
            // cannot show it again by default after leaving and returning. A hide caused by going
            // to the background happens after the focus loss, and hasWindowFocus()=false skips the
            // flag, so leaving with the keyboard shown is still restored seamlessly with the task.
            hideKeyboard();
        }
        mKeyboardVisible = vis;
        if (mCompletionOpen) layoutCompletionPopup();
        if (mInlineCompletion != null) mInlineCompletion.positionChanged();
        // frame/pan 变化不一定触发 onSizeChanged，因此窗口可见帧变化也在最后重算。
        // Frame and pan changes do not always trigger onSizeChanged, so a change
        // of the window's visible frame also triggers the final recalculation.
        applyPendingCaretCenter();
        scheduleDragAutoScrollFrame();
    }

    /**
     * 现场判定键盘是否可见: 直接读当前窗口可见帧, 不依赖布局回调缓存。
     * Decide on the spot whether the keyboard is visible by reading the current
     * window visible frame instead of relying on cached layout callbacks.
     */
    private boolean isKeyboardVisibleNow() {
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            android.view.WindowInsets insets = getRootWindowInsets();
            if (insets != null && insets.isVisible(android.view.WindowInsets.Type.ime())) return true;
        }
        if (mBaseBottomInset < 0) return mKeyboardVisible;
        Rect r = new Rect();
        getWindowVisibleDisplayFrame(r);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int kb = Math.max(0, (dm.heightPixels - r.bottom) - mBaseBottomInset);
        return kb > dm.heightPixels / 20;
    }


    @Override
    protected Parcelable onSaveInstanceState() {
        Bundle b = new Bundle();
        b.putParcelable("super", super.onSaveInstanceState());
        b.putString("text", getText());
        b.putInt("cur", mCurLine);
        b.putInt("cc", mCurCol);
        b.putInt("al", mAnchorLine);
        b.putInt("ac", mAnchorCol);
        b.putInt("theme", mThemeKind);
        b.putFloat("ts", mTextSize);
        b.putInt("sx", getScrollX());
        b.putInt("sy", getScrollY());
        return b;
    }

    @Override
    protected void onRestoreInstanceState(Parcelable state) {
        if (!(state instanceof Bundle)) {
            super.onRestoreInstanceState(state);
            return;
        }
        Bundle b = (Bundle) state;
        setText(b.getString("text"));
        setThemeKind(b.getInt("theme", EditorTheme.THEME_LIGHT));
        setTextSizePx(b.getFloat("ts", mTextSize));
        setCursor(b.getInt("cur", 0), b.getInt("cc", 0), true);
        mAnchorLine = b.getInt("al", mCurLine);
        mAnchorCol = b.getInt("ac", mCurCol);
        restoreScroll(b.getInt("sx", 0), b.getInt("sy", 0));
        super.onRestoreInstanceState(b.getParcelable("super"));
        invalidate();
    }
}
