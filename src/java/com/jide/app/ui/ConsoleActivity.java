package com.jide.app.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.res.Configuration;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputFilter;
import android.text.Spanned;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import com.jide.app.R;
import com.jide.app.editor.EditorTheme;
import com.jide.app.editor.SelectionActionBar;
import com.jide.app.editor.SelectionActionGeometry;
import com.jide.app.project.ProjectConfig;
import com.jide.app.project.ProjectRunner;
import com.jide.app.project.RunLogDump;
import com.jide.app.toolchain.DexCache;
import com.jide.app.toolchain.JavaToolchain;
import com.jide.app.toolchain.ProgramRunnerClient;
import com.jide.app.toolchain.ProgramRunProtocol;
import com.jide.app.toolchain.ProjectRunFiles;

public class ConsoleActivity extends Activity implements RunConsoleSession.Host {
    public static final String EXTRA_PROJECT = "project";
    public static final String EXTRA_CLASSES = "classes";
    public static final String EXTRA_SOURCE = "source";
    public static final String EXTRA_DEPS = "dependencies";
    public static final String EXTRA_RUN_LEASE = "run_lease";
    public static final String EXTRA_CURRENT_FILE = "current_file";
    public static final String EXTRA_MAIN = "main_class";
    public static final String EXTRA_VM_OPTIONS = "vm_options";
    public static final String EXTRA_PRESERVE_VARIABLE_NAMES = "preserve_variable_names";
    private static final int FLUSH_MS = 40;
    private static final String STATE_TEXT = "terminal_text", STATE_PENDING = "terminal_pending",
            STATE_HIDDEN_INPUT = "terminal_hidden_input";

    private ConsoleEditText mOut;
    private HorizontalScrollView mHScroll;
    private ConsoleSelectionHandles mSelectionHandles;
    private ConsoleScrollbars mScrollbars;
    private SelectionActionBar mSelectionActions;
    private boolean mSelectionActionsPosted;
    private final Runnable mUpdateSelectionActions = new Runnable() {
        @Override public void run() { mSelectionActionsPosted = false; updateSelectionActions(); }
    };
    private float mBlankDownX, mBlankDownY;
    private TextView mBufferNote;
    private ConsoleScrollView mScroll;
    private android.widget.Toolbar mToolbar;
    private android.view.MenuItem mStopItem;
    private ThemePopupMenu mConsoleMenu;
    private AlertDialog mExitDialog;
    private String mTranscriptStateFile;
    private final TerminalTranscript mTranscript = new TerminalTranscript();
    private final StringBuilder mLog = new StringBuilder();
    private final ConsolePendingInput mPending = new ConsolePendingInput();
    private String mSubmitted;
    private int mRenderedOutputLength, mRenderedPendingStart, mRenderedPendingLength;
    private int mQueuedInputSelection = -1, mRestoredHiddenInput;
    private boolean mPendingScreenDirty, mInputNoteDirty, mWindowShiftPending, mExecutionFinished;
    private boolean mControlsInitialized, mControlsDark, mLastStopEnabled, mLastInputEnabled;
    private boolean mUpdatingText, mFlushPosted, mDark, mInputReady, mEofRequested;
    private boolean mFollowingOutput = true, mRestoringScroll, mScrollbarPausedOutput;
    private boolean mInputTapPending;
    private boolean mInputEdited;
    private android.view.ViewTreeObserver.OnPreDrawListener mFollowScroll;
    private long mScrollGeneration, mNextInputId, mInFlightId;
    private Handler mHandler;
    private ProgramRunnerClient mClient;
    private ProjectErrorsDialog mFailureSheet;
    private android.app.ProgressDialog mPreparationDialog;
    private String mPreparationMessage;
    private final ConsolePreparation mPreparation = new ConsolePreparation(new Runnable() {
        @Override public void run() { stopRun(); finish(); }
    });
    private volatile boolean mRunning, mClosed, mStopRequested, mPrepFinished = true;
    private volatile boolean mRunnerReleased = true;
    private Thread mPreparationThread;
    private ProjectRunFiles.Lease mRunLease;
    private boolean mWorkspaceReleased, mFinished;
    private boolean mMinimized, mResumed;
    private String mDeferredFailureTitle, mDeferredFailureMessage;
    private Runnable mRestartAfterRelease;

    private final Runnable mFlush = new Runnable() {
        @Override public void run() {
            mFlushPosted = false;
            if (!mClosed) renderTranscript();
        }
    };

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_console);
        mHandler = new Handler(Looper.getMainLooper());
        mOut = (ConsoleEditText) findViewById(R.id.console_out);
        mHScroll = (HorizontalScrollView) findViewById(R.id.console_hscroll);
        mSelectionHandles = (ConsoleSelectionHandles) findViewById(R.id.console_selection_handles);
        mScrollbars = (ConsoleScrollbars) findViewById(R.id.console_scrollbars);
        mBufferNote = (TextView) findViewById(R.id.console_buffer_note);
        mScroll = (ConsoleScrollView) findViewById(R.id.console_scroll);
        mToolbar = (android.widget.Toolbar) findViewById(R.id.console_toolbar);
        mDark = getSharedPreferences(MainActivity.PREFS_NAME, MODE_PRIVATE).getBoolean("set_dark", true);
        mToolbar.setNavigationIcon(R.drawable.ic_back);
        mToolbar.setNavigationOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) { requestExit(); }
        });
        mToolbar.setTitle(R.string.console_title_short);
        mToolbar.inflateMenu(R.menu.console_toolbar);
        mStopItem = mToolbar.getMenu().findItem(R.id.action_stop);
        mToolbar.setOnMenuItemClickListener(new android.widget.Toolbar.OnMenuItemClickListener() {
            @Override public boolean onMenuItemClick(android.view.MenuItem item) {
                if (item.getItemId() == R.id.action_stop) stopRun();
                else if (item.getItemId() == R.id.action_more) showConsoleMenu();
                else return false;
                return true;
            }
        });
        installInput();
        installScrollTracking();
        applyTheme();
        refreshControls();
        if (savedInstanceState != null && savedInstanceState.containsKey(STATE_TEXT)) {
            restoreTranscriptState(savedInstanceState);
            mPending.restore(savedInstanceState.getString(STATE_PENDING, ""));
            mRestoredHiddenInput = savedInstanceState.getInt(STATE_HIDDEN_INPUT, 0);
            mPendingScreenDirty = true;
            mFinished = true;
            flushNow();
            // 恢复屏幕时不得再次执行程序。
            // Restoring a screen must not execute the program a second time.
            return;
        }
        String rootPath = getIntent() == null ? null : getIntent().getStringExtra(EXTRA_PROJECT);
        if (rootPath == null) {
            alert(getString(R.string.run_failed_title), getString(R.string.no_project));
            return;
        }
        try {
            mRunLease = ProjectRunFiles.claim(new File(rootPath), getIntent().getLongExtra(EXTRA_RUN_LEASE, 0));
        } catch (java.io.IOException invalid) {
            alert(getString(R.string.run_failed_title), invalid.toString());
            return;
        }
        if (mRunLease == null) {
            alert(getString(R.string.run_failed_title), getString(R.string.run_preparation_expired));
            return;
        }
        runProject(new File(rootPath), getIntent().getStringExtra(EXTRA_CLASSES));
    }

    private void installInput() {
        mSelectionHandles.attach(mOut, mScroll, mHScroll, new Runnable() {
            @Override public void run() {
                if (mSelectionHandles.isDragging()) {
                    pauseOutputFollowing();
                    dismissSelectionActions();
                } else if (!mClosed) scheduleSelectionActions();
            }
        });
        mOut.setListener(new ConsoleEditText.Listener() {
            @Override public boolean canEditAt(int offset) {
                return canEditInput() && !mWindowShiftPending && offset >= 0 && offset <= mOut.length()
                        && ConsolePendingInput.isEditablePosition(offset, mRenderedOutputLength,
                                mRenderedPendingStart, mSubmitted == null ? 0 : mSubmitted.length());
            }
            @Override public void onSelectionChanged() {
                if (mSelectionHandles != null) mSelectionHandles.invalidate();
                scheduleSelectionActions();
                if (!mUpdatingText && (mSelectionHandles.isDragging() || mOut.getSelectionStart() != mOut.getSelectionEnd())) {
                    pauseOutputFollowing();
                }
            }
            @Override public void onSelectionMenu() { mSelectionHandles.resetActionAnchor(); scheduleSelectionActions(); }
            @Override public void afterClipboardAction() { returnToInputTail(); }
            @Override public boolean canRevealSelection() {
                return !mUpdatingText && mFollowingOutput && !mScroll.isTouching()
                        && mOut.getSelectionStart() == mOut.getSelectionEnd()
                        && !mSelectionHandles.isDragging() && !mScrollbars.isDragging();
            }
            @Override public void onInputTap() { mInputTapPending = true; }
        });
        mOut.setFilters(new InputFilter[] { new InputFilter() {
            @Override public CharSequence filter(CharSequence source, int start, int end,
                    Spanned dest, int dstart, int dend) {
                if (mUpdatingText) return null;
                int protectedTail = ConsolePendingInput.protectedTail(mRenderedPendingStart,
                        mSubmitted == null ? 0 : mSubmitted.length());
                int boundary = mRenderedOutputLength + protectedTail;
                if (!mInputReady || mEofRequested || mWindowShiftPending || dstart < boundary)
                    return dest.subSequence(dstart, dend);
                String original = source.subSequence(start, end).toString();
                String normalized = ConsoleInput.normalizeNewlines(original);
                int visibleLength = dest.length() - mRenderedOutputLength;
                if (normalized.length() > 1024 || visibleLength + normalized.length() - (dend - dstart)
                        > ConsolePendingInput.MAX_VISIBLE_CHARS) {
                    // 在 TextView 布局前保存整段粘贴内容；只显示有界的尾部。
                    // Store the entire paste before TextView lays it out; only a bounded tail is displayed.
                    mPending.replace(ConsolePendingInput.pendingPosition(dstart, mRenderedOutputLength, mRenderedPendingStart),
                            ConsolePendingInput.pendingPosition(dend, mRenderedOutputLength, mRenderedPendingStart), normalized);
                    mQueuedInputSelection = ConsolePendingInput.pendingPosition(dstart, mRenderedOutputLength,
                            mRenderedPendingStart) + normalized.length();
                    mPendingScreenDirty = mWindowShiftPending = true;
                    final long generation = mScrollGeneration;
                    mHandler.post(new Runnable() {
                        @Override public void run() {
                            if (mClosed) return;
                            if (generation == mScrollGeneration && !mScrollbars.isDragging()) followToTail();
                            drainInput();
                        }
                    });
                    return dest.subSequence(dstart, dend);
                }
                return original.equals(normalized) ? null : normalized;
            }
        }});
        mOut.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {
                if (!mUpdatingText) mInputEdited = false;
            }
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                if (mUpdatingText) return;
                // InputFilter 已保护输出。只读取被编辑的尾部，绝不复制历史内容。
                // InputFilter already protects output. Read only the edited tail, never copy history.
                if (mWindowShiftPending) return;
                // 被拒绝的相同替换仍可能通知 watcher；隐藏输入的偏移量为正。
                // A rejected equal replacement may still notify the watcher; hidden input offsets are positive.
                if (start < mRenderedOutputLength) return;
                int relative = ConsolePendingInput.pendingPosition(start, mRenderedOutputLength, mRenderedPendingStart);
                if (!ConsolePendingInput.isEditablePosition(start, mRenderedOutputLength, mRenderedPendingStart,
                        mSubmitted == null ? 0 : mSubmitted.length())) return;
                mPending.replace(relative, relative + before, text.subSequence(start, start + count));
                mRenderedPendingLength += count - before;
                mInputEdited = true;
                mInputNoteDirty = true;
            }
            @Override public void afterTextChanged(Editable text) {
                if (mUpdatingText || !mInputEdited) return;
                mInputEdited = false;
                followToTail();
                if (mPending.hasNewline()) {
                    drainInput();
                }
                postFlush();
            }
        });
        mOut.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override public boolean onEditorAction(TextView view, int action, KeyEvent event) {
                if (action == EditorInfo.IME_ACTION_SEND || action == EditorInfo.IME_ACTION_DONE
                        || action == EditorInfo.IME_ACTION_GO
                        || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                    if (event == null || event.getAction() == KeyEvent.ACTION_DOWN) submitLine();
                    return true;
                }
                return false;
            }
        });
        mOut.setOnKeyListener(new View.OnKeyListener() {
            @Override public boolean onKey(View view, int key, KeyEvent event) {
                boolean enter = key == KeyEvent.KEYCODE_ENTER;
                boolean interrupt = event.isCtrlPressed() && key == KeyEvent.KEYCODE_C;
                boolean eof = event.isCtrlPressed() && key == KeyEvent.KEYCODE_D;
                if (!enter && !interrupt && !eof) return false;
                if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                    if (interrupt) stopRun();
                    else if (eof) endInput();
                    else submitLine();
                }
                return true;
            }
        });
        mOut.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View view, MotionEvent event) {
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN
                        || event.getActionMasked() == MotionEvent.ACTION_MOVE) {
                    if (event.getActionMasked() == MotionEvent.ACTION_DOWN) mScrollbarPausedOutput = false;
                    pauseOutputFollowing();
                }
                return false;
            }
        });
    }

    private void submitLine() {
        if (!mInputReady || mClosed || mEofRequested) return;
        BaseInputConnection.removeComposingSpans(mOut.getText());
        if (!mPending.hasNewline()) {
            mPending.replace(mPending.length(), mPending.length(), "\n");
            mPendingScreenDirty = true;
        }
        followToTail();
        mOut.setSelection(mOut.length());
        drainInput();
    }

    /**
     * 同一时刻只有一个输入请求在处理中；已确认的前缀在接受前保持受保护状态。
     * Only one input request is in flight; the acknowledged prefix stays protected until accepted.
     */
    private void drainInput() {
        if (mClosed || mExecutionFinished || !mInputReady || mClient == null || mSubmitted != null) return;
        boolean line = mPending.hasNewline();
        if (!line && (!mEofRequested || mPending.isEmpty())) {
            if (mEofRequested && mPending.isEmpty()) {
                if (mClient.endInput()) mInputReady = false;
                else {
                    mEofRequested = false;
                    mInputReady = mClient.isInputOpen();
                }
                refreshControls();
            }
            return;
        }
        mSubmitted = mPending.requestBatch(mEofRequested, ProgramRunProtocol.MAX_INPUT_CHARS);
        mInFlightId = ++mNextInputId;
        boolean sent = mClient.sendText(mInFlightId, mSubmitted);
        // 已提交的输入在选区栏中立即变为只读。
        // Submitted input immediately becomes read-only in the selection bar.
        refreshControls();
        if (!sent) {
            mSubmitted = null;
            mEofRequested = false;
            mInputReady = mClient.isInputOpen();
            // runner 无法接受输入时保留每个待处理字符。
            // Preserve every pending character when the runner cannot accept input.
            refreshControls();
        }
    }

    private void endInput() {
        if (!mInputReady || mClosed || mEofRequested) return;
        BaseInputConnection.removeComposingSpans(mOut.getText());
        mEofRequested = true;
        refreshControls();
        // Ctrl-D 发送不含 LF 的非空尾部，等待 ACK，然后关闭 stdin。
        // Ctrl-D sends a nonempty tail without LF, waits for ACK, then closes stdin.
        drainInput();
    }

    private void installScrollTracking() {
        mScroll.setListener(new ConsoleScrollView.Listener() {
            @Override public void onTouchChanged(boolean touching) {
                if (touching) {
                    mInputTapPending = false;
                    mScrollbarPausedOutput = false;
                    pauseOutputFollowing();
                } else if (mInputTapPending) {
                    mInputTapPending = false;
                    followToTail();
                } else updateOutputFollowing();
            }
            @Override public void onPositionChanged() {
                mSelectionHandles.invalidate();
                scheduleSelectionActions();
                updateOutputFollowing();
            }
        });
        mScrollbars.attach(mScroll, mHScroll, new Runnable() {
            @Override public void run() {
                if (mScrollbars.isDragging()) {
                    mScrollbarPausedOutput = true;
                    pauseOutputFollowing();
                    mSelectionHandles.cancelDrag();
                    dismissSelectionActions();
                } else if (!mClosed) {
                    mScrollbarPausedOutput = false;
                    updateOutputFollowing();
                    scheduleSelectionActions();
                }
            }
        });
        mScroll.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View view, MotionEvent event) {
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    mBlankDownX = event.getRawX(); mBlankDownY = event.getRawY();
                } else if (event.getActionMasked() == MotionEvent.ACTION_UP && canEditInput()) {
                    int[] position = new int[2]; mOut.getLocationOnScreen(position);
                    int slop = android.view.ViewConfiguration.get(ConsoleActivity.this).getScaledTouchSlop();
                    if (event.getRawY() >= position[1] + mOut.getHeight()
                            && Math.abs(event.getRawX() - mBlankDownX) <= slop
                            && Math.abs(event.getRawY() - mBlankDownY) <= slop) {
                        returnToInputTail();
                        mOut.requestFocus();
                        android.view.inputmethod.InputMethodManager keyboard =
                                (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                        if (keyboard != null) keyboard.showSoftInput(mOut,
                                android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
                    }
                }
                return false;
            }
        });
        mHScroll.getViewTreeObserver().addOnScrollChangedListener(
                new android.view.ViewTreeObserver.OnScrollChangedListener() {
            @Override public void onScrollChanged() { mSelectionHandles.invalidate(); scheduleSelectionActions(); }
        });
        mScroll.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View view, int left, int top, int right, int bottom,
                    int oldLeft, int oldTop, int oldRight, int oldBottom) {
                scheduleSelectionActions();
                if (bottom - top != oldBottom - oldTop && mFollowingOutput) postScroll(true, mScroll.getScrollY());
            }
        });
    }

    private int scrollContentHeight() {
        return mScroll.getChildCount() == 0 ? 0 : mScroll.getChildAt(0).getHeight();
    }

    private void pauseOutputFollowing() {
        mFollowingOutput = false;
        ++mScrollGeneration;
        cancelFollowScroll();
    }

    private void updateOutputFollowing() {
        if (mClosed || mRestoringScroll || mUpdatingText || mScroll.isTouching()) return;
        if (mSelectionHandles.isDragging() || mScrollbars.isDragging() || mScrollbarPausedOutput
                || mOut.getSelectionStart() != mOut.getSelectionEnd()) {
            mFollowingOutput = false;
            return;
        }
        boolean follow = ConsoleScroll.shouldFollow(mScroll.getScrollY(), mScroll.getHeight(), scrollContentHeight(), dp(24));
        if (follow && !mFollowingOutput) followToTail();
        else mFollowingOutput = follow;
    }

    private void followToTail() {
        if (mClosed || mOut == null) return;
        cancelFollowScroll();
        mScrollbarPausedOutput = false;
        mFollowingOutput = true;
        flushNow();
        postScroll(true, mScroll.getScrollY());
    }

    private boolean canEditInput() {
        return !mClosed && mInputReady && !mEofRequested && !mExecutionFinished;
    }

    /**
     * 剪贴板操作止于可编辑尾部；是否允许编辑仍由 InputFilter 决定。
     * Clipboard actions finish at the editable tail; the InputFilter still decides whether edits are allowed.
     */
    private void returnToInputTail() {
        if (mClosed || mOut == null) return;
        dismissSelectionActions();
        mSelectionHandles.cancelDrag();
        followToTail();
        mOut.setSelection(mOut.length());
        final long generation = mScrollGeneration;
        mOut.post(new Runnable() {
            @Override public void run() {
                if (mClosed || generation != mScrollGeneration || mScrollbars.isDragging()
                        || mSelectionHandles.isDragging() || mOut.getLayout() == null) return;
                float x = mOut.getLayout().getPrimaryHorizontal(mOut.length()) + mOut.getTotalPaddingLeft();
                mHScroll.scrollTo(Math.max(0, Math.round(x) - mHScroll.getWidth() + dp(24)), 0);
                mOut.bringPointIntoView(mOut.length());
            }
        });
    }

    private void dismissSelectionActions() {
        if (mSelectionActions != null) mSelectionActions.popup().dismiss();
        if (mOut != null) mOut.removeCallbacks(mUpdateSelectionActions);
        mSelectionActionsPosted = false;
    }

    private void scheduleSelectionActions() {
        if (mOut == null || mClosed || mUpdatingText || mSelectionActionsPosted) return;
        mSelectionActionsPosted = true;
        mOut.post(mUpdateSelectionActions);
    }

    /**
     * 输出保持只读；未发送的输入尾部同样支持剪切和删除。
     * Output stays read-only; the unsent input tail also supports Cut and Delete.
     */
    private boolean canEditSelectedInput() {
        return canEditInput() && !mWindowShiftPending
                && ConsolePendingInput.isEditableRange(mOut.getSelectionStart(), mOut.getSelectionEnd(),
                        mOut.length(), mRenderedOutputLength, mRenderedPendingStart,
                        mSubmitted == null ? 0 : mSubmitted.length(), mPending.length());
    }

    private void performSelectionAction(int action) {
        if (mClosed || mOut.getSelectionStart() < 0 || mOut.getSelectionStart() == mOut.getSelectionEnd()) return;
        if (action == 0) {
            mSelectionHandles.resetActionAnchor();
            mOut.setSelection(0, mOut.length());
            scheduleSelectionActions();
        } else if (action == 1) mOut.onTextContextMenuItem(android.R.id.copy);
        else if (action == 2 || action == 3) {
            // 任何排队的输出/ACK 改变显示的输入范围后都要重新校验。
            // Revalidate after any queued output/ACK changes the displayed input range.
            flushNow();
            if (!canEditSelectedInput()) { scheduleSelectionActions(); return; }
            BaseInputConnection.removeComposingSpans(mOut.getText());
            if (action == 2) mOut.onTextContextMenuItem(android.R.id.cut);
            else if (action == 3) {
                int start = Math.min(mOut.getSelectionStart(), mOut.getSelectionEnd());
                int end = Math.max(mOut.getSelectionStart(), mOut.getSelectionEnd());
                // InputFilter 和 watcher 更新待处理的 FIFO。
                // InputFilter and the watcher update the pending FIFO.
                mOut.getText().delete(start, end);
                returnToInputTail();
            }
        }
    }

    /**
     * 与编辑器相同的共享操作栏和位置。
     * Same shared action bar and placement as the editor.
     */
    private void updateSelectionActions() {
        if (mClosed || isFinishing() || isDestroyed() || !mOut.isFocused() || !mOut.hasWindowFocus()
                || !mOut.isShown() || mOut.getWindowToken() == null || mOut.getLayout() == null
                || mOut.getSelectionStart() < 0 || mOut.getSelectionStart() == mOut.getSelectionEnd()
                || mSelectionHandles.isDragging() || mScrollbars.isDragging()) { dismissSelectionActions(); return; }
        android.graphics.Rect viewport = new android.graphics.Rect(), visible = new android.graphics.Rect();
        mOut.getWindowVisibleDisplayFrame(viewport);
        if (!mScroll.getGlobalVisibleRect(visible) || !visible.intersect(viewport)) {
            dismissSelectionActions(); return;
        }
        int[] screen = new int[2], window = new int[2];
        mOut.getLocationOnScreen(screen); mOut.getLocationInWindow(window);
        android.text.Layout layout = mOut.getLayout();
        int anchor = mSelectionHandles.actionAnchorOffset();
        int line = layout.getLineForOffset(Math.max(0, Math.min(mOut.length(), anchor)));
        int originY = screen[1] + mOut.getTotalPaddingTop() - mOut.getScrollY();
        int lineTop = originY + layout.getLineTop(line);
        int anchorX = Math.round(screen[0] + mOut.getTotalPaddingLeft() - mOut.getScrollX()
                + layout.getPrimaryHorizontal(anchor));
        if (originY + layout.getLineBottom(line) <= visible.top || lineTop >= visible.bottom) {
            int firstLine = layout.getLineForVertical(Math.max(0, visible.top - originY));
            int firstSelected = layout.getLineForOffset(Math.min(mOut.getSelectionStart(), mOut.getSelectionEnd()));
            int lastSelected = layout.getLineForOffset(Math.max(mOut.getSelectionStart(), mOut.getSelectionEnd()));
            line = Math.max(firstSelected, firstLine);
            if (line > lastSelected || originY + layout.getLineTop(line) >= visible.bottom) {
                dismissSelectionActions(); return;
            }
            lineTop = originY + layout.getLineTop(line);
            anchorX = visible.left + dp(12);
        }
        anchorX = Math.max(visible.left, Math.min(anchorX, visible.right));
        if (mSelectionActions == null) mSelectionActions = new SelectionActionBar(this,
                new int[] { R.string.selection_action_select_all, R.string.selection_action_copy,
                        R.string.selection_action_cut, R.string.selection_action_delete }, -1, new SelectionActionBar.Listener() {
            @Override public void onAction(int action, View view) { performSelectionAction(action); }
        });
        boolean editable = canEditSelectedInput();
        mSelectionActions.buttons()[2].setVisibility(editable ? View.VISIBLE : View.GONE);
        mSelectionActions.buttons()[3].setVisibility(editable ? View.VISIBLE : View.GONE);
        mSelectionActions.applyTheme(mDark);
        int height = mSelectionActions.height();
        mSelectionActions.row().measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        SelectionActionGeometry.Placement placement = SelectionActionGeometry.above(viewport.left,
                viewport.top, viewport.right, viewport.bottom, anchorX, lineTop,
                mSelectionActions.row().getMeasuredWidth(), height, dp(6), dp(6));
        if (!placement.visible) { dismissSelectionActions(); return; }
        int x = placement.left - (screen[0] - window[0]);
        int y = placement.top - (screen[1] - window[1]);
        android.widget.PopupWindow popup = mSelectionActions.popup();
        if (popup.isShowing()) popup.update(x, y, placement.width, height);
        else {
            popup.setWidth(placement.width);
            popup.showAtLocation(mOut, android.view.Gravity.TOP | android.view.Gravity.LEFT, x, y);
        }
    }

    private void postScroll(final boolean follow, final int oldY) {
        // 历史阅读和原生快速滑动保持当前位置。在此处重放
        // 渲染前的 oldY 会撤销回调运行前已发生的移动。
        // History reading and native flings keep their current position. Replaying
        // a pre-render oldY here would undo movement made before the callback ran.
        if (!follow || mFollowScroll != null) return;
        final long generation = mScrollGeneration;
        mFollowScroll = new android.view.ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                if (mFollowScroll != this) return true;
                cancelFollowScroll();
                if (mClosed || generation != mScrollGeneration || !mFollowingOutput || mScroll.isTouching()
                        || mSelectionHandles.isDragging() || mScrollbars.isDragging()) return true;
                mRestoringScroll = true;
                try {
                    mScroll.stopFling();
                    int viewport = Math.max(0, mScroll.getHeight() - mScroll.getPaddingTop() - mScroll.getPaddingBottom());
                    mScroll.scrollTo(mScroll.getScrollX(), Math.max(0, scrollContentHeight() - viewport));
                } finally { mRestoringScroll = false; }
                return true;
            }
        };
        mScroll.getViewTreeObserver().addOnPreDrawListener(mFollowScroll);
        mScroll.invalidate();
    }

    private void cancelFollowScroll() {
        if (mFollowScroll == null || mScroll == null) return;
        android.view.ViewTreeObserver observer = mScroll.getViewTreeObserver();
        if (observer.isAlive()) observer.removeOnPreDrawListener(mFollowScroll);
        mFollowScroll = null;
    }

    /**
     * 应用已知的输出补丁；普通按键从不比较或复制历史。
     * Apply the known output patch; normal keystrokes never compare or copy the history.
     */
    private void renderTranscript() {
        // 在阅读或拖动时保持所显示的快照（及其布局、范围和选区）稳定。实时模型继续
        // 接收并确认输出。到达该快照尾部时一次补丁即可追赶，因此底部
        // 不会以快于用户手指或快速滑动的速度移开。
        // Keep the displayed snapshot (and its layout/range/selection) stable while
        // reading or dragging. The live model continues receiving/ACKing
        // output. Reaching this snapshot's tail catches up in one patch, so the
        // bottom cannot move away faster than the user's finger or fling.
        if (!mFollowingOutput || mScroll.isTouching()
                || mSelectionHandles.isDragging() || mScrollbars.isDragging()) return;
        TerminalTranscript.Change change = mTranscript.takeChange();
        int visibleStart = mPending.visibleStart();
        boolean pendingChanged = mPendingScreenDirty || visibleStart != mRenderedPendingStart;
        if (change == null && !pendingChanged && !mInputNoteDirty) return;
        Editable editable = mOut.getText();
        int oldLength = mRenderedOutputLength;
        int selectionStart = mOut.getSelectionStart(), selectionEnd = mOut.getSelectionEnd();
        boolean inputSelection = selectionStart >= oldLength && selectionEnd >= oldLength;
        int inputStart = mRenderedPendingStart + selectionStart - oldLength;
        int inputEnd = mRenderedPendingStart + selectionEnd - oldLength;
        if (mQueuedInputSelection >= 0) {
            inputStart = inputEnd = mQueuedInputSelection;
            inputSelection = true;
        }
        boolean follow = mFollowingOutput;
        int oldY = mScroll.getScrollY();
        mUpdatingText = true;
        mOut.beginBatchEdit();
        try {
            if (change != null) {
                mSelectionHandles.rebase(change.start, oldLength - change.start, change.suffix.length());
                editable.replace(change.start, oldLength, change.suffix);
                mRenderedOutputLength = change.length;
            }
            if (pendingChanged) {
                String visible = mPending.visibleText(visibleStart);
                // 已确认或隐藏的前缀消失时，匹配后缀保留 composing span。
                // Matching suffix keeps the composing span when an acknowledged/hidden prefix disappears.
                int length = editable.length() - mRenderedOutputLength;
                int common = 0, limit = Math.min(length, visible.length());
                while (common < limit && editable.charAt(mRenderedOutputLength + common) == visible.charAt(common)) common++;
                int suffix = 0;
                while (suffix < limit - common && editable.charAt(editable.length() - suffix - 1)
                        == visible.charAt(visible.length() - suffix - 1)) suffix++;
                if (common > 0 && common < visible.length() && Character.isLowSurrogate(visible.charAt(common))) common--;
                if (suffix > 0 && suffix < visible.length()
                        && Character.isLowSurrogate(visible.charAt(visible.length() - suffix))) suffix--;
                if (length != visible.length() || common != visible.length())
                    mSelectionHandles.rebase(mRenderedOutputLength + common, length - suffix - common,
                            visible.length() - suffix - common);
                if (length != visible.length() || common != visible.length())
                    editable.replace(mRenderedOutputLength + common, editable.length() - suffix,
                            visible.substring(common, visible.length() - suffix));
                mRenderedPendingLength = visible.length();
                mPendingScreenDirty = false;
            }
            mRenderedPendingStart = visibleStart;
            mWindowShiftPending = false;
            mQueuedInputSelection = -1;
            if (inputSelection) mOut.setSelection(
                    mRenderedOutputLength + ConsolePendingInput.selectionInWindow(inputStart, visibleStart, mRenderedPendingLength),
                    mRenderedOutputLength + ConsolePendingInput.selectionInWindow(inputEnd, visibleStart, mRenderedPendingLength));
        } finally {
            mOut.endBatchEdit();
            mUpdatingText = false;
        }
        mInputNoteDirty = false;
        mBufferNote.setVisibility(visibleStart + mRestoredHiddenInput > 0 ? View.VISIBLE : View.GONE);
        if (visibleStart + mRestoredHiddenInput > 0) mBufferNote.setText(getString(mInputReady
                ? R.string.console_pending_tail : R.string.console_pending_tail_closed, mPending.length() + mRestoredHiddenInput));
        refreshControls();
        scheduleSelectionActions();
        postScroll(follow, oldY);
    }

    private void refreshControls() {
        if (mStopItem == null) return;
        boolean stop = mRunning && !mStopRequested;
        boolean input = mInputReady && !mEofRequested && !mExecutionFinished;
        if (mControlsInitialized && (stop != mLastStopEnabled || input != mLastInputEnabled)
                && mConsoleMenu != null) mConsoleMenu.dismiss();
        if (!mControlsInitialized || mControlsDark != mDark || stop != mLastStopEnabled)
            ToolbarTheme.applyItemState(this, mStopItem, stop, mDark);
        if (!mControlsInitialized || input != mLastInputEnabled) {
            mOut.setCursorVisible(false);
            mOut.setShowSoftInputOnFocus(input);
        }
        int protectedTail = ConsolePendingInput.protectedTail(mRenderedPendingStart,
                mSubmitted == null ? 0 : mSubmitted.length());
        mSelectionHandles.setInputState(input, mRenderedOutputLength + protectedTail);
        mControlsInitialized = true;
        mControlsDark = mDark;
        mLastStopEnabled = stop;
        mLastInputEnabled = input;
        scheduleSelectionActions();
    }

    /**
     * 清空显示的历史记录，不改变排队的输入或正在运行的程序。
     * Clear displayed history without changing queued input or the running program.
     */
    private void clearConsole() {
        if (mClosed || mOut == null) return;
        mScrollbars.cancelDrag();
        BaseInputConnection.removeComposingSpans(mOut.getText());
        // 使为旧输出/选区排队的滚动失效。
        // Invalidate any scroll queued for the old output/selection.
        ++mScrollGeneration;
        mTranscript.clear();
        mQueuedInputSelection = mPending.length();
        mPendingScreenDirty = mInputNoteDirty = true;
        returnToInputTail();
    }

    private void showConsoleMenu() {
        if (mClosed || isFinishing() || isDestroyed()) return;
        if (mConsoleMenu != null && mConsoleMenu.isShowing()) { mConsoleMenu.dismiss(); return; }
        if (mConsoleMenu != null) mConsoleMenu.dismiss();
        mConsoleMenu = new ThemePopupMenu(this, mDark);
        mConsoleMenu.add(R.string.console_clear, new Runnable() {
            @Override public void run() { clearConsole(); }
        });
        mConsoleMenu.add(R.string.console_tail, new Runnable() {
            @Override public void run() { if (!mClosed) followToTail(); }
        });
        View anchor = mToolbar.findViewById(R.id.action_more);
        mConsoleMenu.show(anchor == null ? mToolbar : anchor, true);
    }

    private void stopRun() {
        if (!mRunning || mStopRequested) return;
        mStopRequested = true;
        mInputReady = false;
        refreshControls();
        RunConsoleSession.changed(this);
        Thread preparation = mPreparationThread;
        if (preparation != null) preparation.interrupt();
        if (mClient != null) mClient.stop();
        else finishRun(true, null, "用户停止准备运行\n");
    }

    private void runProject(final File root, String classesPath) {
        final String selectedMain = getIntent().getStringExtra(EXTRA_MAIN);
        final String vmOptions = getIntent().getStringExtra(EXTRA_VM_OPTIONS);
        final boolean preserveVariableNames = getIntent().getBooleanExtra(
                EXTRA_PRESERVE_VARIABLE_NAMES, false);
        final ProjectConfig cfg = ProjectConfig.read(root);
        String sourcePath = getIntent().getStringExtra(EXTRA_SOURCE);
        final File src = sourcePath != null ? new File(sourcePath)
                : cfg != null ? cfg.srcDir(root) : new File(root, ProjectConfig.DEFAULT_SRC);
        String[] compiledDeps = getIntent().getStringArrayExtra(EXTRA_DEPS);
        final List<String> deps = compiledDeps != null ? Arrays.asList(compiledDeps)
                : cfg != null ? cfg.libJars(root) : new ArrayList<String>();
        final File classes = classesPath == null ? null : new File(classesPath);
        if (!src.isDirectory() || classes == null || !classes.isDirectory()) {
            alert(getString(R.string.run_failed_title), !src.isDirectory()
                    ? getString(R.string.console_no_src, src.getAbsolutePath()) : getString(R.string.run_no_classes));
            tryReleaseWorkspace();
            return;
        }
        final File work = classes.getParentFile();
        mRunning = true;
        mPrepFinished = false;
        refreshControls();
        try { showPreparationDialog(); }
        catch (RuntimeException failure) {
            mPrepFinished = true;
            finishRun(false, failure.toString(), "无法显示运行准备窗口。\n");
            return;
        }
        mPreparationThread = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    if (cancelled()) return;
                    reportPreparation("准备运行: 查找 main 入口\n");
                    postFlush();
                    final File inputs = com.jide.app.toolchain.ProjectBuildCache.runClasses(root, classes);
                    final List<String> mains = ProjectRunner.findRunMainClasses(inputs);
                    reportPreparation("准备运行: 找到 " + mains.size() + " 个 main 入口\n");
                    postFlush();
                    if (mains.isEmpty()) {
                        finishOnUi(false, getString(R.string.run_no_main_msg), "没有 main 入口\n");
                        return;
                    }
                    if (selectedMain == null || !mains.contains(selectedMain)) {
                        finishOnUi(false,getString(R.string.project_main_changed),"预选入口与编译产物不匹配\n");
                        return;
                    }
                    final String main = selectedMain;
                    if (cancelled()) return;
                    reportPreparation("准备运行: 入口 " + main + "，开始转换项目 DEX\n");
                    postFlush();
                    File projectDex = new File(work, "classes.dex");
                    JavaToolchain.Step converted = com.jide.app.toolchain.ProjectBuildCache.dex(
                            root, classes, projectDex, preserveVariableNames);
                    appendLog(converted.log);
                    if (cancelled()) return;
                    if (!converted.ok) { finishOnUi(false, converted.log, null); return; }
                    File projectArchive = new File(work, "project.jar");
                    com.jide.app.toolchain.ProjectBuildCache.runArchive(root, classes, projectDex, projectArchive);
                    if (cancelled()) return;
                    final StringBuilder dexPath = new StringBuilder(projectArchive.getAbsolutePath());
                    for (String dependency : deps) {
                        if (cancelled()) return;
                        reportPreparation("准备运行: 检查/转换依赖 " + new File(dependency).getName() + "\n");
                        postFlush();
                        DexCache.Result result = DexCache.dexFor(ConsoleActivity.this, new File(dependency), work,
                                new File(root, "out/dexcache"));
                        appendLog(result.log);
                        if (cancelled()) return;
                        if (result.dex == null) { finishOnUi(false, result.log, null); return; }
                        dexPath.append(':').append(result.dex.getAbsolutePath());
                    }
                    mHandler.post(new Runnable() {
                        @Override public void run() {
                            if (mClosed || mStopRequested || mFinished) return;
                            startRunner(dexPath.toString(), new File(work, "opt"), main, vmOptions);
                        }
                    });
                } catch (InterruptedException cancelled) {
                    Thread.currentThread().interrupt();
                    finishOnUi(true, null, "运行准备已取消\n");
                } catch (Throwable failure) {
                    java.io.StringWriter stack = new java.io.StringWriter();
                    failure.printStackTrace(new java.io.PrintWriter(stack));
                    appendLog("运行准备异常: " + failure + "\n" + stack);
                    finishOnUi(mStopRequested || mClosed, mStopRequested || mClosed ? null : String.valueOf(failure), null);
                } finally {
                    mPrepFinished = true;
                    tryReleaseWorkspace();
                }
            }
        }, "console-prepare");
        mPreparationThread.start();
    }

    private boolean cancelled() {
        return mClosed || mStopRequested || Thread.currentThread().isInterrupted();
    }

    private void startRunner(String dexPath, File opt, String main, String vmOptions) {
        dismissPreparationDialog();
        mRunnerReleased = false;
        try {
            mClient = new ProgramRunnerClient(this, new ProgramRunnerClient.Listener() {
                @Override public void onStarted() {
                    if (mClosed || mStopRequested || mFinished || mExecutionFinished) { if (mClient != null) mClient.stop(); return; }
                    mInputReady = true;
                    refreshControls();
                }
                @Override public void onOutput(String rawText) {
                    if (mClosed || mFinished) return;
                    mTranscript.append(rawText);
                    postFlush();
                }
                @Override public void onInputResult(long requestId, boolean accepted) {
                    if (mClosed || mFinished || mSubmitted == null || requestId != mInFlightId) return;
                    String submitted = mSubmitted;
                    mSubmitted = null;
                    if (accepted && mPending.consume(submitted)) {
                        mRenderedPendingStart -= submitted.length();
                        if (mQueuedInputSelection >= 0) mQueuedInputSelection -= submitted.length();
                        mPendingScreenDirty = true;
                        // 在响应前回显；布局是批量进行的。
                        // Echo before the response; layout is batched.
                        mTranscript.appendInput(submitted);
                        postFlush();
                        drainInput();
                    } else {
                        mEofRequested = false;
                        mInputReady = !mExecutionFinished && mClient.isInputOpen();
                        refreshControls();
                    }
                }
                @Override public void onInputClosed() {
                    if (mClosed || mFinished) return;
                    mInputReady = false;
                    mInputNoteDirty = true;
                    refreshControls();
                    postFlush();
                }
                @Override public void onExecutionFinished() {
                    if (mClosed || mFinished || mExecutionFinished) return;
                    mExecutionFinished = true;
                    mRunning = mInputReady = false;
                    dismissExitDialog();
                    mInputNoteDirty = true;
                    refreshControls();
                    RunConsoleSession.changed(ConsoleActivity.this);
                    // 最终输出仍会继续排空；此回调不关闭会话。
                    // Final output still drains; this callback does not close the session.
                    postFlush();
                }
                @Override public void onFinished(boolean stopped, String error, String log) {
                    if (!mClosed) finishRun(stopped, error, log);
                    else releaseRunner();
                }
            });
            mClient.start(dexPath, opt, main, new String[0], vmOptions);
        } catch (Throwable failure) {
            finishRun(false, String.valueOf(failure), "启动运行失败: " + failure + "\n");
        }
    }

    private void finishOnUi(final boolean stopped, final String error, final String log) {
        mHandler.post(new Runnable() {
            @Override public void run() { if (!mClosed) finishRun(stopped, error, log); }
        });
    }

    private void finishRun(boolean stopped, String error, String log) {
        if (mFinished) return;
        dismissExitDialog();
        dismissPreparationDialog();
        mFinished = true;
        mRunning = false;
        mInputReady = false;
        mSubmitted = null;
        mExecutionFinished = true;
        mInputNoteDirty = true;
        refreshControls();
        RunConsoleSession.changed(this);
        appendLog(log);
        flushNow();
        if (error != null && !error.isEmpty() && !stopped) alert(getString(R.string.run_failed_title), error);
        final String screen = mTranscript.snapshot();
        final String full;
        synchronized (mLog) { full = mLog.toString(); }
        new Thread(new Runnable() {
            @Override public void run() {
                RunLogDump.write(ConsoleActivity.this, "==== 屏幕 ====\n" + screen + "\n==== 链路 ====\n" + full);
            }
        }, "console-log").start();
        releaseRunner();
    }

    private void releaseRunner() {
        if (mClient == null) { mRunnerReleased = true; tryReleaseWorkspace(); return; }
        mClient.close(new Runnable() {
            @Override public void run() { mRunnerReleased = true; tryReleaseWorkspace(); }
        });
    }

    /**
     * 保持固定输出完整；只有在所有旧使用者停止后才释放写所有权。
     * Keep fixed output intact; release write ownership only after all old users stop.
     */
    private synchronized void tryReleaseWorkspace() {
        if (mRunLease == null || !mPrepFinished || !mRunnerReleased
                || (!mClosed && mRunning)) return;
        if (!mWorkspaceReleased) {
            mWorkspaceReleased = true;
            mRunLease.close();
        }
        if (mRestartAfterRelease != null) {
            final Runnable ready = mRestartAfterRelease;
            mRestartAfterRelease = null;
            mHandler.post(() -> {
                if (mClosed || isFinishing() || isDestroyed()) return;
                ready.run();
                finish();
            });
        }
    }

    private void postFlush() {
        if (!mClosed && !mFlushPosted) {
            mFlushPosted = true;
            mHandler.postDelayed(mFlush, FLUSH_MS);
        }
    }

    private void flushNow() {
        mHandler.removeCallbacks(mFlush);
        mFlush.run();
    }

    private void showPreparationDialog() {
        mPreparation.begin();
        android.content.Context context = AppDialogs.context(this,mDark);
        mPreparationDialog = new android.app.ProgressDialog(context);
        mPreparationDialog.setTitle(R.string.action_run);
        mPreparationMessage = getString(R.string.console_status_dex);
        mPreparationDialog.setMessage(mPreparationMessage);
        mPreparationDialog.setIndeterminate(true);
        mPreparationDialog.setCancelable(false);
        mPreparationDialog.setCanceledOnTouchOutside(false);
        mPreparationDialog.setOnKeyListener((dialog, key, event) -> {
            if (key != KeyEvent.KEYCODE_BACK) return false;
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) requestExit();
            return true;
        });
        mPreparationDialog.setButton(android.content.DialogInterface.BUTTON_NEGATIVE,
                getString(android.R.string.cancel), new android.content.DialogInterface.OnClickListener() {
            @Override public void onClick(android.content.DialogInterface dialog, int which) {
                cancelPreparationAndExit();
            }
        });
        AppDialogs.show(mPreparationDialog,this,mDark,440);
    }

    private void cancelPreparationAndExit() {
        if (mClosed || mFinished) return;
        mPreparation.cancel();
    }

    private void dismissPreparationDialog() {
        mPreparation.complete();
        android.app.ProgressDialog dialog = mPreparationDialog;
        mPreparationDialog = null;
        if (dialog != null) {
            dialog.setOnCancelListener(null);
            dialog.dismiss();
        }
    }

    private void reportPreparation(final String text) {
        appendLog(text);
        mHandler.post(new Runnable() {
            @Override public void run() {
                if (!mClosed && !mFinished && !mStopRequested && mPreparation.acceptsProgress()
                        && mPreparationDialog != null) {
                    mPreparationMessage = text.trim();
                    mPreparationDialog.setMessage(mPreparationMessage);
                }
            }
        });
    }

    private void appendLog(String text) {
        if (text == null || text.isEmpty()) return;
        synchronized (mLog) { mLog.append(text); if (!text.endsWith("\n")) mLog.append('\n'); }
    }

    private void alert(String title, String message) {
        if (mClosed || isFinishing() || isDestroyed()) return;
        if (mMinimized || !mResumed) {
            mDeferredFailureTitle = title;
            mDeferredFailureMessage = message;
            return;
        }
        if (mFailureSheet != null) mFailureSheet.dismissImmediately();
        mFailureSheet = OperationFailureSheet.show(this, mDark, title, message);
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private void applyTheme() {
        mControlsInitialized = false;
        ToolbarTheme.applyConsole(this, mToolbar, mDark);
        mScroll.setBackgroundColor(getResources().getColor(mDark ? R.color.console_bg_dark : R.color.console_bg));
        mOut.setTextColor(getResources().getColor(mDark ? R.color.console_text_dark : R.color.console_text));
        EditorTheme editorTheme = mDark ? EditorTheme.dark() : EditorTheme.light();
        mSelectionHandles.setColors(editorTheme.caretColor, editorTheme.selectionHandle);
        mScrollbars.setColors(getResources().getColor(mDark ? R.color.console_hint_dark : R.color.console_hint),
                editorTheme.caretColor);
        mOut.setHighlightColor(editorTheme.selectionBg);
        mOut.setHintTextColor(getResources().getColor(mDark ? R.color.console_hint_dark : R.color.console_hint));
        mBufferNote.setTextColor(getResources().getColor(mDark ? R.color.console_hint_dark : R.color.console_hint));
        mBufferNote.setBackgroundColor(getResources().getColor(mDark ? R.color.console_bg_dark : R.color.console_bg));
        mOut.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, getResources().getDimension(R.dimen.console_text));
    }

    @Override public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        if (mConsoleMenu != null) mConsoleMenu.dismiss();
        dismissSelectionActions();
        mSelectionHandles.cancelDrag();
        mScrollbars.cancelDrag();
        mDark = getSharedPreferences(MainActivity.PREFS_NAME, MODE_PRIVATE).getBoolean("set_dark", true);
        applyTheme();
        refreshControls();
        if (mFollowingOutput) followToTail();
    }

    @Override public void onBackPressed() { requestExit(); }

    private void requestExit() {
        if (mClosed || isFinishing() || isDestroyed()) return;
        if (!mRunning || mExecutionFinished || mFinished) { finish(); return; }
        if (mExitDialog != null) return;
        AlertDialog dialog = AppDialogs.builder(this, mDark)
                .setTitle(R.string.console_exit_title)
                .setMessage(R.string.console_exit_running)
                .setNegativeButton(R.string.action_cancel, null)
                .setNeutralButton(R.string.console_minimize, (owner, which) -> {
                    if (mExitDialog != owner || mClosed || isFinishing() || isDestroyed()) return;
                    minimizeConsole();
                })
                .setPositiveButton(R.string.console_stop_and_exit, (owner, which) -> {
                    if (mExitDialog != owner || mClosed || isFinishing() || isDestroyed()) return;
                    stopRun();
                    finish();
                }).create();
        mExitDialog = dialog;
        dialog.setOnDismissListener(owner -> { if (mExitDialog == owner) mExitDialog = null; });
        AppDialogs.show(dialog, this, mDark, 440);
    }

    private void minimizeConsole() {
        if (!RunConsoleSession.remember(this)) return;
        mMinimized = true;
        dismissExitDialog();
        try {
            startActivity(new android.content.Intent(this, MainActivity.class)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
        } catch (RuntimeException failure) {
            mMinimized = false;
            RunConsoleSession.forget(this);
            alert(getString(R.string.run_failed_title), failure.toString());
        }
    }

    @Override public boolean isAvailable() {
        return !mClosed && !isFinishing() && !isDestroyed();
    }

    @Override public boolean isRunning() {
        return mRunning && !mExecutionFinished && !mFinished;
    }

    @Override public void returnToConsole() {
        if (!isAvailable() || RunConsoleSession.isRestarting()) return;
        startActivity(new android.content.Intent(this, ConsoleActivity.class)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
    }

    @Override public void stopFromHome() { if (isAvailable()) stopRun(); }

    @Override public synchronized void releaseForRestart(Runnable ready) {
        if (!isAvailable() || mRestartAfterRelease != null) return;
        mRestartAfterRelease = ready;
        if (mExecutionFinished && !mFinished && mClient != null) {
            // 用户选择替换此会话，即使其最终输出仍在排空。
            // The user chose to replace this session even if its final output is still draining.
            if (!mRunnerReleased && mClient.isProcessAlive()) mClient.stop();
        } else {
            stopRun();
        }
        tryReleaseWorkspace();
    }

    @Override protected void onResume() {
        super.onResume();
        mResumed = true;
        mMinimized = false;
        boolean dark = getSharedPreferences(MainActivity.PREFS_NAME, MODE_PRIVATE).getBoolean("set_dark", true);
        if (mDark != dark) { mDark = dark; applyTheme(); refreshControls(); }
        if (mPreparationDialog != null && !mFinished) mPreparationDialog.show();
        if (mDeferredFailureTitle != null) {
            String title = mDeferredFailureTitle, message = mDeferredFailureMessage;
            mDeferredFailureTitle = mDeferredFailureMessage = null;
            alert(title, message);
        }
        if (mFollowingOutput) { flushNow(); followToTail(); }
    }

    @Override protected void onPause() {
        mResumed = false;
        dismissSelectionActions();
        if (mConsoleMenu != null) mConsoleMenu.dismiss();
        if (mPreparationDialog != null) mPreparationDialog.hide();
        super.onPause();
    }

    private void dismissExitDialog() {
        AlertDialog dialog = mExitDialog;
        mExitDialog = null;
        if (dialog != null) dialog.dismiss();
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.isCtrlPressed() && (event.getKeyCode() == KeyEvent.KEYCODE_C
                || event.getKeyCode() == KeyEvent.KEYCODE_D)) {
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                if (event.getKeyCode() == KeyEvent.KEYCODE_C) stopRun();
                else endInput();
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    private File transcriptStateDirectory() { return new File(getCacheDir(), "console-state"); }

    private void restoreTranscriptState(Bundle state) {
        mTranscriptStateFile = state.getString("terminal_text_file");
        String text = state.getString(STATE_TEXT, "");
        if (mTranscriptStateFile != null) {
            try { text = ConsoleTranscriptStore.load(transcriptStateDirectory(), mTranscriptStateFile); }
            catch (java.io.IOException failure) { text = "控制台记录恢复失败: " + failure.getMessage() + "\n"; }
        }
        mTranscript.restore(text);
    }

    private void saveTranscriptState(Bundle state) {
        state.putString("terminal_text_file", null);
        String text = mTranscript.snapshot();
        String previous = mTranscriptStateFile;
        if (text.length() <= ConsoleTranscriptStore.INLINE_CHARS) {
            state.putString(STATE_TEXT, text);
            mTranscriptStateFile = null;
        } else {
            try {
                mTranscriptStateFile = ConsoleTranscriptStore.save(transcriptStateDirectory(), text);
                state.putString(STATE_TEXT, "");
                state.putString("terminal_text_file", mTranscriptStateFile);
            } catch (java.io.IOException failure) {
                // 保留实时记录；恢复失败时显式报告，而不是将其截断。
                // Preserve the live transcript; explicitly report a failed restoration instead of truncating it.
                state.putString(STATE_TEXT, "控制台记录保存失败: " + failure.getMessage() + "\n");
                return;
            }
        }
        if (previous != null && !previous.equals(mTranscriptStateFile))
            ConsoleTranscriptStore.delete(transcriptStateDirectory(), previous);
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        saveTranscriptState(state);
        int visibleStart = mPending.visibleStart();
        // 剪贴板规模的 FIFO 不得使 Android 已保存状态的 Binder 事务溢出。
        // 恢复过程是只读的；说明中保留未显示的未发送前缀的计数。
        // A clipboard-sized FIFO must not overflow Android's saved-state Binder transaction.
        // Restoring is read-only; the note retains the count of the undisplayed unsent prefix.
        state.putString(STATE_PENDING, mPending.visibleText(visibleStart));
        state.putInt(STATE_HIDDEN_INPUT, visibleStart + mRestoredHiddenInput);
        super.onSaveInstanceState(state);
    }

    @Override protected void onDestroy() {
        if (isFinishing()) ConsoleTranscriptStore.delete(transcriptStateDirectory(), mTranscriptStateFile);
        mClosed = true;
        RunConsoleSession.forget(this);
        mRestartAfterRelease = null;
        mStopRequested = true;
        mInputReady = false;
        dismissExitDialog();
        cancelFollowScroll();
        dismissPreparationDialog();
        if (mConsoleMenu != null) mConsoleMenu.dismiss();
        dismissSelectionActions();
        if (mSelectionHandles != null) mSelectionHandles.cancelDrag();
        if (mScrollbars != null) mScrollbars.cancelDrag();
        if (mFailureSheet != null) mFailureSheet.dismissImmediately();
        Thread preparation = mPreparationThread;
        if (preparation != null) preparation.interrupt();
        releaseRunner();
        if (mHandler != null) mHandler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
