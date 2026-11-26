package com.jide.app.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.AbsListView;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.jide.app.R;
import com.jide.app.database.DatabaseEngine;
import com.jide.app.database.DatabaseTableData;
import com.jide.app.database.DatabaseTableEdits;
import com.jide.app.database.DatabaseTableFilter;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class DatabaseTableView {
    public interface Listener {
        void onChanged();
        void onBusyChanged(boolean busy);
        default void onOperationFailed(Throwable error) {}
        default void onEditStructure() {}
    }
    private interface Task<T> { T run() throws Exception; }
    private interface Completion<T> { void accept(T result); }
    private static final class Ticket { boolean started, completed, cancelled; Thread thread; }
    private final Activity activity;
    private final DatabaseEngine engine;
    private final ExecutorService worker;
    private final ExecutorService cancellation = Executors.newSingleThreadExecutor();
    private final DatabaseEngine.Table table;
    private final Listener listener;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final View root;
    private final TextView breadcrumb, ddlText, corner;
    private final EditText where;
    private final LinearLayout header;
    private final ListView rows, numbers;
    private final DatabaseGridScrollView headerScroll;
    private final DatabaseGridScrollView bodyScroll;
    private final DatabaseTableGridLayout gridLayout;
    private final DatabaseTableScrollBar verticalBar;
    private int navigationBarInset;
    private final TextView pageSizeLabel, orderLabel;
    private DatabaseTableData.Page page;
    private DatabaseTableEdits edits;
    private DatabaseTableData.Row selected;
    private int selectedColumn=-1;
    private DatabaseTableData.Row lastClickRow;
    private int lastClickColumn=-1;
    private long lastClickTime;
    private ListView verticalOwner;
    private boolean synchronizingVertical;
    private int verticalThumbTarget=-1;
    private android.view.ViewTreeObserver verticalObserver;
    private final android.view.ViewTreeObserver.OnPreDrawListener verticalSync=this::synchronizeVerticalScroll;
    private float gridScale=1f;
    private int[] measuredGridWidths;
    private double scaleAnchorX,scaleAnchorY,scaleScrollX,scaleScrollY;
    private boolean gridPinching,scaleAnchorValid,restoringGridScale;
    private int scaleAnchorGestureRevision;
    private android.view.ViewTreeObserver scaleObserver;
    private android.view.ViewTreeObserver.OnPreDrawListener scaleRestore;
    private boolean resetPageScroll;
    private int numberWidth, gridRevision, horizontalGestureRevision;
    private Ticket ticket;
    private boolean dark, busy, closed, ddlMode, ddlLoaded, cancelling;
    private boolean showTableProgress=true;
    private boolean schemaInvalidated, displayedFilterOrSort;
    private String sourceName = "", filter = "", orderColumn;
    private String submittedWhereInput="", successfulWhereInput="";
    private int whereLoadRevision;
    private boolean ascending = true;
    private long offset;
    private int pageSize = DatabasePageSizeSettings.DEFAULT_SIZE;
    private int pageSizeRequest;
    private Runnable closeAfterOperation;
    private GridAdapter adapter;
    private NumberAdapter numberAdapter;
    private final List<Long> pageHistory = new ArrayList<>();
    private final Map<String,DatabaseTableFilter> columnFilters=new LinkedHashMap<>();
    private DatabaseColumnFilterPopup columnPopup;
    private DatabaseCellEditorPopup cellPopup;
    private int cellEditorRevision,navigationRevision;
    private int cellRowsBottomPadding=-1,cellNumbersBottomPadding=-1;

    public DatabaseTableView(Activity activity, boolean dark, DatabaseEngine engine,
            ExecutorService worker, DatabaseEngine.Table table, Listener listener) {
        if (activity == null || engine == null || worker == null || table == null)
            throw new IllegalArgumentException("表页面参数不能为空");
        this.activity = activity; this.dark = dark; this.engine = engine;
        this.worker = worker; this.table = table; this.listener = listener;
        pageSize=DatabasePageSizeSettings.restore(activity.getSharedPreferences(DatabasePageSizeSettings.PREFS,Context.MODE_PRIVATE)
                .getInt(DatabasePageSizeSettings.KEY,DatabasePageSizeSettings.DEFAULT_SIZE));
        root = LayoutInflater.from(activity).inflate(R.layout.database_table, null, false);
        breadcrumb = (TextView) root.findViewById(R.id.database_table_breadcrumb);
        ddlText = (TextView) root.findViewById(R.id.database_table_ddl_text);
        where = (EditText) root.findViewById(R.id.database_table_where);
        where.setSaveEnabled(false);
        where.setFilters(new InputFilter[] {new InputFilter.LengthFilter(8192)});
        header = (LinearLayout) root.findViewById(R.id.database_table_header);
        corner = (TextView) root.findViewById(R.id.database_table_corner);
        rows = (ListView) root.findViewById(R.id.database_table_rows);
        numbers=(ListView)root.findViewById(R.id.database_table_numbers);
        headerScroll=(DatabaseGridScrollView)root.findViewById(R.id.database_table_header_scroll);
        bodyScroll=(DatabaseGridScrollView)root.findViewById(R.id.database_table_body_scroll);
        gridLayout=(DatabaseTableGridLayout)root.findViewById(R.id.database_table_grid_content);
        verticalBar=(DatabaseTableScrollBar)root.findViewById(R.id.database_table_vertical_scrollbar);
        pageSizeLabel=(TextView)root.findViewById(R.id.database_table_page_size);
        orderLabel=(TextView)root.findViewById(R.id.database_table_order);
        installGridScrolling();
        root.getViewTreeObserver().addOnGlobalLayoutListener(this::positionLoadingIndicator);
        click(R.id.database_table_data, () -> showMode(false));
        click(R.id.database_table_ddl, () -> showMode(true));
        click(R.id.database_table_refresh, () -> {
            if (ddlMode) loadDdl(); else navigate(() -> loadPage(offset));
        });
        click(R.id.database_table_first, () -> movePage(0));
        click(R.id.database_table_previous, () -> movePage(pageHistory.isEmpty()
                ? Math.max(0L, offset - pageSize) : pageHistory.get(pageHistory.size() - 1)));
        click(R.id.database_table_next, () -> movePage(offset + (page == null ? pageSize : page.rows.size())));
        click(R.id.database_table_last, () -> { if(page!=null)movePage(page.lastOffset()); });
        click(R.id.database_table_filter, this::applyWhere);
        click(R.id.database_table_clear_filter_sort, this::clearFilterAndSort);
        click(R.id.database_table_insert, this::insert);
        click(R.id.database_table_delete, this::deleteSelected);
        click(R.id.database_table_submit, () -> submit(null));
        click(R.id.database_table_revert, this::undo);
        click(R.id.database_table_redo, this::redo);
        click(R.id.database_table_pending_preview,this::previewPending);
        click(R.id.database_table_edit_structure,()->{if(listener!=null)listener.onEditStructure();});
        click(R.id.database_table_cancel, this::cancelOperation);
        click(R.id.database_table_page_size,this::chooseSize);
        click(R.id.database_table_page_more,this::pageMenu);
        click(R.id.database_table_order,this::chooseSort);
        installWhereEditing();
        where.setOnEditorActionListener((view,action,event)->{
            if(action!=android.view.inputmethod.EditorInfo.IME_ACTION_GO)return false;
            if(!busy&&!ddlMode)applyWhere();return true;
        });
        root.setFocusableInTouchMode(true);
        root.setOnKeyListener((view,key,event)->{
            if(event.getAction()!=android.view.KeyEvent.ACTION_DOWN||busy||selected==null)return false;
            if(key==android.view.KeyEvent.KEYCODE_ENTER&&selectedColumn>=0){editCell(selected,selectedColumn);return true;}
            if(key==android.view.KeyEvent.KEYCODE_DEL){deleteSelected();return true;}
            return false;
        });
        setSourceName("");
        applyTheme(dark);
        controls();
    }

    public View view() { return root; }
    /**
     * 正常的文档切换会在宿主隐藏本视图之前结束本地输入。
     * Normal document switches finish local input before the host hides this view.
     */
    public boolean finishCellEditing() { return finishCellEditor(); }
    public boolean hasPendingChanges() { return edits != null && edits.pendingCount() > 0; }
    public boolean isDirty() { return hasPendingChanges(); }
    /**
     * 可读的恢复副本；绝不能把改动重放给新的会话。
     * A readable recovery copy; it must never replay changes against a new session.
     */
    public String pendingDraft() {
        if(!hasPendingChanges())return "";
        StringBuilder text=new StringBuilder();
        for(DatabaseTableEdits.Change change:edits.changes()) {
            text.append(change.kind==DatabaseTableEdits.Kind.INSERT?"新增":change.kind==DatabaseTableEdits.Kind.UPDATE?"修改":"删除").append(" ").append(table.name).append('\n');
            if(change.original!=null&&page!=null) {
                text.append("原行: ");
                for(int i=0;i<page.columns.size();i++)if(page.columns.get(i).primaryKey)
                    text.append(page.columns.get(i).name).append('=').append(change.original.cells.get(i).display).append(' ');
                text.append('\n');
            }
            for(Map.Entry<String,Object> value:change.values.entrySet())
                text.append(value.getKey()).append(" = ").append(value.getValue()==null?"NULL":value.getValue()).append('\n');
            text.append('\n');
            if(text.length()>65536){text.append("…");break;}
        }
        return text.toString();
    }
    public void setSourceName(String source) {
        sourceName = source == null ? "" : source;
        String owner = table.catalog == null || table.catalog.isEmpty() ? table.schema : table.catalog;
        breadcrumb.setText((sourceName.isEmpty() ? "" : sourceName + "  ›  ")
                + (owner == null || owner.isEmpty() ? "" : owner + "  ›  ") + table.name);
    }
    public void activate() {
        if (!closed && !busy) {
            if (ddlMode && !ddlLoaded) loadDdl();
            else if (!ddlMode && page == null) loadPage(0);
        }
    }

    /**
     * DDL 结果不确定时保留当前可见页，但旧元数据不得再接受写入。
     * An uncertain DDL keeps the visible page, but old metadata must not accept writes.
     */
    public void invalidateStructure() {
        if(closed)return;
        schemaInvalidated=true;ddlLoaded=false;
        closeCellEditor();
        if(columnPopup!=null){columnPopup.close();columnPopup=null;}
        controls();
    }

    public void requestClose(final Runnable approved) {
        if (closed) { if (approved != null) approved.run(); return; }
        if (!finishCellEditor()) return;
        if (busy) {
            AppDialogs.builder(dialogContext()).setMessage(R.string.database_table_busy_close)
                    .setNegativeButton(R.string.database_table_cancel, null)
                    .setPositiveButton(R.string.database_table_cancel_close, (dialog, which) -> {
                        closeAfterOperation = () -> requestClose(approved); cancelOperation();
                    }).show();
        } else if (hasPendingChanges()) {
            AppDialogs.builder(dialogContext())
                    .setMessage(activity.getString(R.string.database_table_close_pending, edits.pendingCount()))
                    .setPositiveButton(R.string.database_table_submit, (dialog, which) -> submit(approved))
                    .setNegativeButton(R.string.database_table_revert, (dialog, which) -> { revert(); if (approved != null) approved.run(); })
                    .setNeutralButton(R.string.database_table_cancel, null).show();
        } else if (approved != null) approved.run();
    }

    /**
     * 会话生命周期归 DatabaseWorkspace 管理；关闭文档从不关闭其引擎。
     * Session lifetime belongs to DatabaseWorkspace; closing a document never closes its engine.
     */
    public void close() {
        if (closed) return;
        closed = true;
        stopObservingVerticalScroll();
        cancelGridScaleRestore();
        if(columnPopup!=null)columnPopup.close();
        closeCellEditor();
        closeAfterOperation = null;
        if (busy) cancelOperation();
        cancellation.shutdown();
    }

    private void click(int id, Runnable action) {
        root.findViewById(id).setOnClickListener(v -> { if (finishCellEditor()) action.run(); });
    }

    private void installGridScrolling() {
        bodyScroll.linkHorizontalScroll(headerScroll);
        verticalBar.setListener(new DatabaseTableScrollBar.Listener(){
            public void onScrollStarted(){beginVerticalGesture(rows);resetClickChain();}
            public void onScrollTo(float fraction){scrollVertically(fraction);}
        });
        rows.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->updateVerticalBar());
        gridLayout.setOnScaleChanged(new DatabaseTableGridLayout.Listener(){
            public void onScaleBegin(float focusX,float focusY){
                beginGridGesture();gridPinching=true;
                bodyScroll.restoreHorizontalScroll(bodyScroll.getScrollX());
                rows.smoothScrollBy(0,0);numbers.smoothScrollBy(0,0);resetClickChain();closeCellEditor();if(columnPopup!=null)columnPopup.close();
                captureGridScaleAnchor(focusX,focusY);
            }
            public void onScaleRebase(float focusX,float focusY){captureGridScaleAnchor(focusX,focusY);}
            public void onScale(float scale,float focusX,float focusY){setGridScale(scale,focusX,focusY);}
            public void onScaleEnd(){gridPinching=false;if(scaleRestore==null)scaleAnchorValid=false;}
        });
        rows.setItemsCanFocus(false);numbers.setItemsCanFocus(false);
        rows.setNestedScrollingEnabled(false);numbers.setNestedScrollingEnabled(false);
        verticalOwner=rows;
        bodyScroll.setOnGestureStarted(()->beginVerticalGesture(rows));
        headerScroll.setOnGestureStarted(this::beginGridGesture);
        rows.setOnTouchListener((v,event)->{if(event.getActionMasked()==android.view.MotionEvent.ACTION_DOWN)beginVerticalGesture(rows);else if(event.getActionMasked()==android.view.MotionEvent.ACTION_MOVE)claimVerticalOwner(rows);return false;});
        numbers.setOnTouchListener((v,event)->{if(event.getActionMasked()==android.view.MotionEvent.ACTION_DOWN)beginVerticalGesture(numbers);else if(event.getActionMasked()==android.view.MotionEvent.ACTION_MOVE)claimVerticalOwner(numbers);return false;});
        AbsListView.OnScrollListener tracking=new AbsListView.OnScrollListener(){
            public void onScrollStateChanged(AbsListView view,int state){if(state==AbsListView.OnScrollListener.SCROLL_STATE_TOUCH_SCROLL)claimVerticalOwner((ListView)view);}
            public void onScroll(AbsListView view,int first,int visible,int total){
                if(restoringGridScale||synchronizingVertical||view.getChildCount()==0)return;
                synchronizeVerticalScroll();
                updateVerticalBar();
            }
        };
        rows.setOnScrollListener(tracking);numbers.setOnScrollListener(tracking);
        root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){
            public void onViewAttachedToWindow(View view){observeVerticalScroll();}
            public void onViewDetachedFromWindow(View view){
                verticalThumbTarget=-1;stopObservingVerticalScroll();rows.smoothScrollBy(0,0);numbers.smoothScrollBy(0,0);
            }
        });
        observeVerticalScroll();
    }
    private void observeVerticalScroll(){
        if(closed||!root.isAttachedToWindow())return;
        android.view.ViewTreeObserver observer=root.getViewTreeObserver();
        if(verticalObserver==observer&&observer.isAlive())return;
        stopObservingVerticalScroll();verticalObserver=observer;
        observer.addOnPreDrawListener(verticalSync);
    }
    private void stopObservingVerticalScroll(){
        if(verticalObserver!=null&&verticalObserver.isAlive())verticalObserver.removeOnPreDrawListener(verticalSync);
        verticalObserver=null;
    }

    private void beginVerticalGesture(ListView owner){
        beginGridGesture();
        rows.smoothScrollBy(0,0);numbers.smoothScrollBy(0,0);
        verticalOwner=owner;
    }

    private void claimVerticalOwner(ListView owner){
        if(verticalOwner==owner)return;
        verticalOwner=owner;
        (owner==rows?numbers:rows).smoothScrollBy(0,0);
    }

    /**
     * 让实际可见的子视图保持对齐，而不只是为下一次布局设置选中位置。
     * Keep actual visible children aligned, not just a selection for the next layout.
     */
    private boolean synchronizeVerticalScroll(){
        if(closed||restoringGridScale||synchronizingVertical||verticalOwner==null||adapter==null||adapter.getCount()==0)return true;
        if(verticalThumbTarget>=0){
            // 原生选中位置等待布局期间，以最新的滑块目标为准；
            // 旧的 onScroll 回调不得把它拉回。
            // Keep the newest thumb target authoritative while native selection
            // waits for layout. Old onScroll callbacks must not pull it back.
            if(rows.isLayoutRequested()||numbers.isLayoutRequested())return false;
            synchronizingVertical=true;
            try{scrollVerticalListTo(rows,verticalThumbTarget);scrollVerticalListTo(numbers,verticalThumbTarget);}
            finally{synchronizingVertical=false;}
            if(rows.isLayoutRequested()||numbers.isLayoutRequested()||!verticalListAtTarget(rows,verticalThumbTarget)
                    ||!verticalListAtTarget(numbers,verticalThumbTarget))return false;
            verticalThumbTarget=-1;
        }
        boolean rowsReady=gridRowsReady(rows),numbersReady=gridRowsReady(numbers);
        if(!rowsReady||!numbersReady)return false;
        ListView source=verticalOwner,other=source==rows?numbers:rows;
        if(source.getChildCount()==0)return true;
        int first=source.getFirstVisiblePosition();
        int top=source.getChildAt(0).getTop()-source.getPaddingTop();
        int desiredTop=top+other.getPaddingTop();
        synchronizingVertical=true;
        try {
            if(other.getChildCount()!=0){
                int delta=(first-other.getFirstVisiblePosition())*(gridDp(30)+source.getDividerHeight())
                        +other.getChildAt(0).getTop()-desiredTop;
                // 原生拖动/惯性滑动每步至多一个视口。
                // 此时直接移动子视图，可避免每次 MOVE 都等 setSelectionFromTop 的一次布局延迟。
                // Native drag/fling steps are at most a viewport. Moving children
                // now avoids setSelectionFromTop's one-layout delay on every MOVE.
                if(delta!=0)other.scrollListBy(delta);
                if(other.getChildCount()!=0&&(first-other.getFirstVisiblePosition())*(gridDp(30)+source.getDividerHeight())
                        +other.getChildAt(0).getTop()-desiredTop==0)return true;
            }
            // 大幅程序化跳转或跟随列表为空时需要一次布局。
            // 在布局落地前否决本次绘制，而不是先露出错位的行。
            // Large programmatic jumps or an empty follower need a layout. Veto
            // this draw until it lands, rather than exposing mismatched rows.
            other.setSelectionFromTop(first,top);
            return false;
        } finally {synchronizingVertical=false;}
    }
    private boolean gridRowsReady(ListView list){
        boolean ready=true;
        for(int i=0;i<list.getChildCount();i++){
            View row=list.getChildAt(i);
            if(row.getLayoutParams().height==gridDp(30)&&row.getHeight()!=gridDp(30)){
                row.forceLayout();ready=false;
            }
        }
        if(!ready)list.requestLayout();
        return ready;
    }
    private <T> void run(Task<T> task, Completion<T> completion) {
        run(task,completion,null);
    }
    private <T> void run(Task<T> task, Completion<T> completion,Completion<Throwable> failed) {
        run(task,completion,failed,true);
    }
    private <T> void run(Task<T> task, Completion<T> completion,Completion<Throwable> failed,boolean showProgress) {
        if (closed || busy) return;
        showTableProgress=showProgress;
        final Ticket current = new Ticket(); ticket = current;
        busy = true; cancelling = false;
        if (listener != null) listener.onBusyChanged(true);
        controls();
        worker.execute(() -> {
            T result = null; Throwable failure = null;
            try {
                synchronized (current) {
                    if (current.cancelled || closed) throw new SQLException("操作已取消");
                    current.started = true;
                    current.thread = Thread.currentThread();
                }
                result = task.run();
            } catch (Throwable error) { failure = error; }
            finally {
                synchronized (current) {
                    current.completed = true; current.started = false; current.thread = null;
                    if (current.cancelled) Thread.interrupted();
                }
            }
            final T value = result; final Throwable error = failure;
            handler.post(() -> {
                if (ticket != current) return;
                ticket = null; busy = false;
                boolean wasCancelled = cancelling; cancelling = false;
                if (listener != null) listener.onBusyChanged(false);
                if (closed) return;
                controls();
                if (error == null) completion.accept(value);
                else {
                    if(failed!=null)failed.accept(error);
                    else if(!wasCancelled)showOperationError(error);
                    if (!wasCancelled && listener != null) listener.onOperationFailed(error);
                }
                Runnable after = closeAfterOperation; closeAfterOperation = null;
                if (after != null) after.run();
            });
        });
    }

    private void cancelOperation() {
        final Ticket current = ticket;
        if (current == null || cancelling) return;
        cancelling = true;
        whereLoadRevision++;
        synchronized (current) { current.cancelled = true; }
        if (!closed) controls();
        // 该锁保证迟到的取消不会碰到下一个文档已排队的查询。
        // The lock prevents a late cancellation from touching the next document's queued query.
        cancellation.execute(() -> {
            synchronized (current) {
                if (current.started && !current.completed) {
                    // 也覆盖 Engine 安装其 Operation 线程之前的那小段时间。
                    // Also covers the small interval before Engine installs its Operation thread.
                    if (current.thread != null) current.thread.interrupt();
                    engine.cancel();
                }
            }
        });
    }

    private void navigate(Runnable action) {
        if (busy || closed) return;
        if (!finishCellEditor()) return;
        final int intent=++navigationRevision;
        if (!hasPendingChanges()) { action.run(); return; }
        final DatabaseTableData.Page openedPage=page;
        final DatabaseTableEdits openedEdits=edits;
        final List<DatabaseTableEdits.Change> changes=edits.changes();
        AppDialogs.builder(dialogContext()).setMessage(R.string.database_table_revert_navigation)
                .setNegativeButton(R.string.database_table_cancel, null)
                .setPositiveButton(R.string.database_table_revert, (dialog, which) -> {
                    if(busy||closed||!root.isShown()||navigationRevision!=intent||page!=openedPage||edits!=openedEdits||!changes.equals(edits.changes()))return;
                    revert();action.run();
                }).show();
    }

    private void loadPage(final long requestedStart) {
        if (busy || closed) return;
        final long start=requestedStart;
        final String appliedWhere=filter,appliedOrder=orderColumn;
        final int appliedPageSize=pageSize;
        final boolean appliedAscending=ascending;
        final List<DatabaseTableFilter> appliedColumns=new ArrayList<>(columnFilters.values());
        final String submittedInput=submittedWhereInput;
        final int whereRevision=whereLoadRevision;
        run(() -> engine.page(table, appliedWhere, appliedColumns, appliedOrder, appliedAscending, start, appliedPageSize), result -> {
            if (start == 0) pageHistory.clear();
            else if (page != null && start > offset) {
                // 只有连续向后翻页的读取才有对应的已访问上一页；
                // 直接跳转不得让“上一页”变成浏览器的“后退”。
                // Only a contiguous forward read has a matching visited previous page.
                // A direct jump must not make Previous behave like browser Back.
                if(start-offset==page.rows.size())pageHistory.add(offset);
                else pageHistory.clear();
            }
            else if (start < offset) {
                while (!pageHistory.isEmpty() && pageHistory.get(pageHistory.size() - 1) >= start)
                    pageHistory.remove(pageHistory.size() - 1);
            }
            if(whereRevision==whereLoadRevision&&appliedColumns.isEmpty()&&appliedWhere.equals(submittedInput.trim()))
                successfulWhereInput=submittedInput;
            page = result; offset = result.rowOffset;
            schemaInvalidated=false;
            displayedFilterOrSort=!appliedWhere.isEmpty()||!appliedColumns.isEmpty()||appliedOrder!=null&&!appliedOrder.isEmpty();
            edits = new DatabaseTableEdits(result); selected = null; selectedColumn=-1;resetClickChain();resetPageScroll=true;
            render(); changed();
        });
    }

    private void loadDdl() {
        if (busy || closed) return;
        run(() -> engine.ddl(table), text -> {
            ddlText.setText(text); ddlLoaded = true;
        });
    }

    private void showMode(boolean ddl) {
        if (!finishCellEditor()) return;
        ddlMode = ddl;
        root.findViewById(R.id.database_table_grid).setVisibility(ddl ? View.GONE : View.VISIBLE);
        root.findViewById(R.id.database_table_ddl_scroll).setVisibility(ddl ? View.VISIBLE : View.GONE);
        root.findViewById(R.id.database_table_filter_row).setVisibility(ddl?View.GONE:View.VISIBLE);
        controls();
        activate();
    }

    private void submit(final Runnable approved) {
        if(schemaInvalidated)return;
        if (!finishCellEditor()) return;
        if (busy || !hasPendingChanges()) { if (!busy && approved != null) approved.run(); return; }
        final DatabaseTableEdits batch = edits;
        run(() -> engine.submit(batch), count -> {
            changed(); render();
            if (approved != null) approved.run(); else loadPage(offset);
        });
    }

    private void revert() {
        if (busy || edits == null) return;
        closeCellEditor();
        edits.revert(); selected = null; render(); changed();
    }

    private void undo() {
        if(busy||closed||ddlMode||edits==null||!finishCellEditor()||!edits.canUndo())return;
        if(edits.undo()){
            selected=null;selectedColumn=-1;resetClickChain();render();changed();
        }
    }
    private void redo() {
        if(busy||closed||ddlMode||edits==null||!finishCellEditor()||!edits.canRedo())return;
        if(edits.redo()){
            selected=null;selectedColumn=-1;resetClickChain();render();changed();
        }
    }

    private void changed() { controls(); if (listener != null) listener.onChanged(); }

    private String pendingPreviewText(){
        if(!hasPendingChanges())return activity.getString(R.string.database_table_pending_empty);
        StringBuilder text=new StringBuilder(activity.getString(R.string.database_table_pending_notice)).append("\n\n");
        for(DatabaseTableEdits.Change change:edits.changes()){
            text.append(change.kind==DatabaseTableEdits.Kind.INSERT?"INSERT":change.kind==DatabaseTableEdits.Kind.UPDATE?"UPDATE":"DELETE").append(" · ").append(table.name);
            if(change.original!=null&&page!=null)text.append(" · ").append(activity.getString(R.string.database_table_pending_row,page.rowOffset+page.rows.indexOf(change.original)+1));
            text.append('\n');
            text.append(pendingChangeText(change));
            text.append('\n');if(text.length()>65536){text.setLength(65536);text.append("\n…");break;}
        }
        return text.toString();
    }
    private String pendingChangeText(DatabaseTableEdits.Change change){
        StringBuilder text=new StringBuilder();
            if(change.kind==DatabaseTableEdits.Kind.DELETE){
                for(int i=0;i<page.columns.size();i++)text.append("  ").append(page.columns.get(i).name).append(" = ").append(previewValue(change.original.cells.get(i).display,page.columns.get(i))).append('\n');
            }else for(DatabaseEngine.Column column:page.columns){
                if(!change.values.containsKey(column.name)){
                    if(change.kind==DatabaseTableEdits.Kind.INSERT)text.append("  ").append(column.name).append(" = DEFAULT\n");
                    continue;
                }
                text.append("  ").append(column.name).append(": ");
                if(change.original!=null)text.append(previewValue(change.original.cells.get(page.columns.indexOf(column)).display,column)).append(" → ");
                text.append(previewValue(change.values.get(column.name),column)).append('\n');
            }
        return text.toString();
    }
    private static String previewValue(Object value,DatabaseEngine.Column column){
        if(value==null)return "NULL";
        String text=value.toString();
        return numeric(column)?text:"\""+text.replace("\\","\\\\").replace("\"","\\\"").replace("\r","\\r").replace("\n","\\n").replace("\t","\\t")+"\"";
    }
    private void previewPending(){
        if(busy||closed||page==null||edits==null)return;
        if(!finishCellEditor())return;
        final DatabaseTableData.Page openedPage=page;
        final DatabaseTableEdits openedEdits=edits;
        final List<DatabaseTableEdits.Change> snapshot=edits.changes();
        List<DatabaseTableDialogs.Entry> entries=new ArrayList<>();
        for(DatabaseTableEdits.Change change:snapshot){
            String title=table.name;
            if(change.original!=null)title+=" · "+activity.getString(R.string.database_table_pending_row,page.rowOffset+page.rows.indexOf(change.original)+1);
            entries.add(new DatabaseTableDialogs.Entry(change.kind,title,pendingChangeText(change)));
        }
        new DatabaseTableDialogs.Pending(activity,dark,entries,pendingPreviewText(),()->{
            if(pendingPreviewCurrent(openedPage,openedEdits,snapshot))revert();else showValue(activity.getString(R.string.database_table_pending_preview),activity.getString(R.string.database_r137_pending_stale));
        },()->{
            if(pendingPreviewCurrent(openedPage,openedEdits,snapshot))submit(null);else showValue(activity.getString(R.string.database_table_pending_preview),activity.getString(R.string.database_r137_pending_stale));
        }).show();
    }
    private boolean pendingPreviewCurrent(DatabaseTableData.Page openedPage,DatabaseTableEdits openedEdits,List<DatabaseTableEdits.Change> snapshot){
        return !busy&&!closed&&root.isShown()&&page==openedPage&&edits==openedEdits&&edits.changes().equals(snapshot);
    }

    private void pageMenu() {
        if(busy||closed||ddlMode||!root.isShown())return;
        if(!finishCellEditor())return;
        new ThemePopupMenu(activity,dark)
                .add(R.string.database_table_rows_count,this::chooseSize)
                .showAbove(root.findViewById(R.id.database_table_page_more),true);
    }

    private void movePage(final long destination) {
        if(busy||closed||ddlMode||page==null||!root.isShown()||activity.isFinishing()||activity.isDestroyed()||destination<0||destination==offset)return;
        final DatabaseTableData.Page openedPage=page;
        navigate(()->{if(!busy&&!closed&&!ddlMode&&root.isShown()&&!activity.isFinishing()&&!activity.isDestroyed()&&page==openedPage)loadPage(destination);});
    }

    private void chooseSize() {
        if(busy||closed||ddlMode||!root.isShown()||activity.isFinishing()||activity.isDestroyed())return;
        if(!finishCellEditor())return;
        final int request=++pageSizeRequest,openedSize=pageSize;
        final DatabaseTableData.Page openedPage=page;
        final DatabaseTableEdits openedEdits=edits;
        DatabasePageSizeDialog.show(activity,dark,pageSize,(size,remember)->{
            if(request!=pageSizeRequest||!DatabasePageSizeSettings.valid(size)||busy||closed||ddlMode||!root.isShown()
                    ||activity.isFinishing()||activity.isDestroyed()||page!=openedPage||edits!=openedEdits||pageSize!=openedSize)return;
            ++pageSizeRequest;
            if(size==pageSize){if(remember)saveDefaultPageSize(size);return;}
            navigate(()->{
                if(busy||closed||ddlMode||!root.isShown()||activity.isFinishing()||activity.isDestroyed()||page!=openedPage)return;
                pageSize=size;
                if(remember)saveDefaultPageSize(size);
                loadPage(0);
            });
        });
    }

    private void saveDefaultPageSize(int size) {
        activity.getSharedPreferences(DatabasePageSizeSettings.PREFS,Context.MODE_PRIVATE).edit()
                .putInt(DatabasePageSizeSettings.KEY,size).apply();
    }

    private void chooseSort() {
        if(page==null||busy||closed||ddlMode)return;
        if(!finishCellEditor())return;
        final DatabaseTableData.Page openedPage=page;
        new DatabaseTableDialogs.Sort(activity,dark,page.columns,orderColumn,ascending,(name,direction)->{
            if(page==openedPage&&!busy&&!closed&&!ddlMode&&root.isShown())setManualOrder(name,direction);
        }).show();
    }
    private void toggleColumnSort(final String name){
        if(busy||closed||ddlMode)return;
        navigate(()->{
            if(!name.equals(orderColumn)){orderColumn=name;ascending=true;}
            else if(ascending)ascending=false;
            else{orderColumn=null;ascending=true;}
            loadPage(0);
        });
    }
    private void installWhereEditing(){
        where.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence value,int start,int count,int after){}
            public void onTextChanged(CharSequence value,int start,int before,int count){}
            public void afterTextChanged(Editable value){controls();}
        });
    }
    private boolean whereChanged(){
        return !where.getText().toString().equals(successfulWhereInput)||!columnFilters.isEmpty();
    }
    private void applyWhere(){
        if(busy||closed||ddlMode||!root.isShown()||activity.isFinishing()||activity.isDestroyed()||!whereChanged())return;
        final DatabaseTableData.Page openedPage=page;
        final String input=where.getText().toString(),expression=input.trim();
        navigate(()->{
            if(busy||closed||ddlMode||!root.isShown()||activity.isFinishing()||activity.isDestroyed()||page!=openedPage)return;
            submittedWhereInput=input;successfulWhereInput=null;
            filter=expression;columnFilters.clear();loadPage(0);
        });
    }
    private void setManualOrder(final String name,final boolean direction){
        if(busy||closed||ddlMode)return;
        navigate(()->{orderColumn=name;ascending=direction;loadPage(0);});
    }

    private boolean hasFilterOrSort() {
        return displayedFilterOrSort||!filter.isEmpty()||!columnFilters.isEmpty()
                ||orderColumn!=null&&!orderColumn.isEmpty()||where.getText().length()>0;
    }
    private void clearFilterAndSort() {
        if(busy||closed||ddlMode||!root.isShown()||activity.isFinishing()||activity.isDestroyed()||!hasFilterOrSort())return;
        if(!finishCellEditor())return;
        root.requestFocus();
        final DatabaseTableData.Page openedPage=page;
        final boolean reload=displayedFilterOrSort||!filter.isEmpty()||!columnFilters.isEmpty()
                ||orderColumn!=null&&!orderColumn.isEmpty();
        Runnable clear=()->{
            if(busy||closed||ddlMode||!root.isShown()||activity.isFinishing()||activity.isDestroyed()||page!=openedPage)return;
            closeCellEditor();
            if(columnPopup!=null){columnPopup.close();columnPopup=null;}
            filter="";columnFilters.clear();orderColumn=null;ascending=true;
            submittedWhereInput="";successfulWhereInput=reload?null:"";whereLoadRevision++;
            where.setText("");
            if(reload)loadPage(0);else controls();
        };
        if(reload)navigate(clear);else clear.run();
    }

    private boolean writable() { return !busy && !closed && !ddlMode && !schemaInvalidated && page != null && !page.readOnly; }

    private void deleteSelected() {
        if(!finishCellEditor())return;
        if (!writable() || selected == null || !selected.editable) { showValue(activity.getString(R.string.database_table_delete),activity.getString(R.string.database_table_select_row)); return; }
        final DatabaseTableData.Row row = selected;
        try { edits.stageDelete(row); render(); changed(); }
        catch (IllegalArgumentException invalid) { showOperationError(invalid); }
    }

    private void editCell(final DatabaseTableData.Row row, final int index) {
        if (page == null || busy || closed || !root.isShown() || row==null || index<0 || index>=page.columns.size() || !page.rows.contains(row)) return;
        if(!finishCellEditor())return;
        closeCellEditor();
        resetClickChain();
        selected = row; selectedColumn=index;updateSelection();
        final DatabaseEngine.Column column = page.columns.get(index);
        final DatabaseTableData.Cell cell = row.cells.get(index);
        Object staged = stagedValue(row, column.name, cell.value);
        boolean canEdit = writable() && row.editable && column.editable && cell.editable && !deleted(row);
        if (!canEdit) {
            AlertDialog dialog = AppDialogs.builder(dialogContext()).setTitle(R.string.database_table_view_cell)
                    .setMessage((cell.display == null ? "NULL" : cell.editable && staged != null ? staged.toString() : cell.display)
                            + "\n\n"+ (schemaInvalidated?activity.getString(R.string.database_table_structure_invalidated):deleted(row)?activity.getString(R.string.database_table_delete_hint):DatabaseTableData.readOnlyReason(page,row,index)))
                    .setPositiveButton(android.R.string.ok, null).show();
            TextView message = (TextView) dialog.findViewById(android.R.id.message);
            if (message != null) message.setTextIsSelectable(true);
            return;
        }
        final DatabaseTableData.Page openedPage=page;
        final DatabaseTableEdits openedEdits=edits;
        final int requestedRevision=cellEditorRevision;
        View anchor=cellAnchor(row,index);
        if(anchor!=null)showCellEditor(anchor,row,index,openedPage,openedEdits);
        else{
            rows.setSelection(page.rows.indexOf(row));
            rows.post(()->{if(cellEditorRevision==requestedRevision&&page==openedPage&&edits==openedEdits&&!busy&&!closed&&root.isShown()&&selected==row&&selectedColumn==index){View visible=cellAnchor(row,index);if(visible!=null)showCellEditor(visible,row,index,openedPage,openedEdits);}});
        }
    }

    private View cellAnchor(DatabaseTableData.Row row,int index){
        int position=page.rows.indexOf(row)-rows.getFirstVisiblePosition();
        View visible=position<0||position>=rows.getChildCount()?null:rows.getChildAt(position);
        return visible instanceof LinearLayout&&index<((LinearLayout)visible).getChildCount()?((LinearLayout)visible).getChildAt(index):null;
    }
    private void showCellEditor(View anchor,DatabaseTableData.Row row,int index,DatabaseTableData.Page openedPage,DatabaseTableEdits openedEdits){
        closeCellEditor();
        final int editorRevision=cellEditorRevision;
        DatabaseEngine.Column column=openedPage.columns.get(index);
        cellPopup=new DatabaseCellEditorPopup(activity,dark,column,stagedValue(row,column.name,row.cells.get(index).value),(text,sqlNull)->{
            if(cellEditorRevision!=editorRevision||page!=openedPage||edits!=openedEdits||selected!=row||selectedColumn!=index
                    ||!openedPage.rows.contains(row)||!writable()||deleted(row)){
                closeCellEditor();throw new IllegalArgumentException(activity.getString(R.string.database_cell_stale));
            }
            View current=cellAnchor(row,index);
            // 输入法或滚动显示的留白可能临时回收该单元格视图，
            // 而此时不可变页、选中行与编辑器意图仍然有效。
            // IME/reveal padding can temporarily recycle the cell view while the
            // immutable page, selected row and editor intent are still current.
            if(!root.isShown()||current!=null&&!DatabaseCellEditorPopup.anchorVisible(current)){
                closeCellEditor();throw new IllegalArgumentException(activity.getString(R.string.database_cell_stale));
            }
            boolean updated=openedEdits.stageUpdate(row,column.name,text,sqlNull);
            // ListView 会在稍后的布局中、notifyDataSetChanged 之后重新绑定。
            // 要在编辑器窗口关闭前，先把最终输入值显示在编辑器下方。
            // ListView rebinds after notifyDataSetChanged on a later layout. Reveal
            // the final typed value under the editor before its window is dismissed.
            if(current instanceof TextView)bindGridCell((TextView)current,row,null,index);
            if(updated){
                render();changed();
            }else closeCellEditor();
        });
        cellPopup.setAnchorScale(gridScale);
        cellPopup.setCellBackground(new CellBackground(color(R.color.database_table_surface,R.color.database_table_surface_dark),true));
        if(anchor instanceof TextView)cellPopup.setCellStyle((TextView)anchor);
        cellPopup.setOnClosed(()->{
            if(cellEditorRevision==editorRevision){cellPopup=null;++cellEditorRevision;restoreCellEditorPadding();}
        });
        cellPopup.setRevealer((previous,expandedHeight)->{
            if(cellEditorRevision!=editorRevision)return null;
            if(page!=openedPage||edits!=openedEdits||selected!=row||selectedColumn!=index||busy||closed||ddlMode||!root.isShown()){
                closeCellEditor();return null;
            }
            return revealCellEditor(row,index,expandedHeight);
        });
        cellPopup.show(anchor);
    }
    private View revealCellEditor(DatabaseTableData.Row row,int index,int expandedHeight){
        View anchor=cellAnchor(row,index);
        if(anchor==null){
            // 修改 ListView 的底部留白会回收正在显示的整行。
            // 此时重新挂载逻辑目标，而不是一直等它出现。
            // Changing ListView's bottom padding can recycle the row that is being
            // revealed. Remount the logical target instead of waiting for it forever.
            int position=page.rows.indexOf(row);
            if(position<0)return null;
            verticalOwner=rows;rows.smoothScrollBy(0,0);numbers.smoothScrollBy(0,0);
            rows.setSelectionFromTop(position,rows.getPaddingTop());
            numbers.setSelectionFromTop(position,numbers.getPaddingTop());
            return null;
        }
        android.graphics.Rect viewport=new android.graphics.Rect(),frame=new android.graphics.Rect();
        if(!bodyScroll.getGlobalVisibleRect(viewport))return null;
        anchor.getWindowVisibleDisplayFrame(frame);
        if(!viewport.intersect(frame))return null;
        if(verticalBar.getVisibility()==View.VISIBLE)viewport.right-=verticalBar.getWidth();
        if(viewport.width()<=0||viewport.height()<=0)return null;
        int[] position=new int[2];anchor.getLocationOnScreen(position);
        int anchorWidth=Math.round(anchor.getWidth()*gridScale),anchorHeight=Math.round(anchor.getHeight()*gridScale);
        // 保持单元格宽度不变。超宽列改为露出其起始边缘，
        // 而不是在两个都不可能成立的“完全可见”位置之间来回跳。
        // Keep the cell's width. An oversized column exposes its leading edge instead
        // of alternating between two impossible "fully visible" positions.
        int dx=anchorWidth>viewport.width()||position[0]<viewport.left?position[0]-viewport.left
                :Math.max(0,position[0]+anchorWidth-viewport.right);
        if(dx!=0){
            int before=bodyScroll.getScrollX();
            bodyScroll.restoreHorizontalScroll(Math.max(0,Math.min(horizontalRange(),before+(dx<0?(int)Math.floor(dx/gridScale):(int)Math.ceil(dx/gridScale)))));
            if(bodyScroll.getScrollX()!=before)anchor.getLocationOnScreen(position);
        }
        View pagination=root.findViewById(R.id.database_table_pagination);
        android.graphics.Rect covered=new android.graphics.Rect();
        if(pagination.isShown()&&pagination.getGlobalVisibleRect(covered)
                &&covered.left<position[0]+anchorWidth&&covered.right>position[0]
                &&covered.top>viewport.top&&covered.top<viewport.bottom)viewport.bottom=covered.top;
        if(cellPopup!=null)cellPopup.setAvailableHeight(viewport.height());
        int needed=Math.min(Math.max(anchorHeight,expandedHeight),viewport.height());
        if(needed<=0)return null;
        if(cellRowsBottomPadding<0){cellRowsBottomPadding=rows.getPaddingBottom();cellNumbersBottomPadding=numbers.getPaddingBottom();}
        int[] rowPosition=new int[2];rows.getLocationOnScreen(rowPosition);
        int occluded=Math.max(0,rowPosition[1]+Math.round(rows.getHeight()*gridScale)-viewport.bottom);
        int extra=(int)Math.ceil((occluded+Math.max(0,needed-anchorHeight))/gridScale);
        int bottom=Math.min(Math.max(cellRowsBottomPadding,extra),Math.max(cellRowsBottomPadding,rows.getHeight()-(int)Math.ceil(Math.min(anchorHeight,viewport.height())/gridScale)));
        int numberBottom=Math.min(Math.max(cellNumbersBottomPadding,extra),Math.max(cellNumbersBottomPadding,numbers.getHeight()-(int)Math.ceil(Math.min(anchorHeight,viewport.height())/gridScale)));
        if(rows.getPaddingBottom()!=bottom||numbers.getPaddingBottom()!=numberBottom){
            rows.smoothScrollBy(0,0);numbers.smoothScrollBy(0,0);
            rows.setPadding(rows.getPaddingLeft(),rows.getPaddingTop(),rows.getPaddingRight(),bottom);
            numbers.setPadding(numbers.getPaddingLeft(),numbers.getPaddingTop(),numbers.getPaddingRight(),numberBottom);
            // 设置留白会请求一次布局；ListView 回收后要重新解析该行。
            // Padding requests a layout; resolve this row again after ListView recycling.
            return null;
        }
        int dy=position[1]<viewport.top?position[1]-viewport.top
                :Math.max(0,position[1]+needed-viewport.bottom);
        if(dy!=0){
            verticalOwner=rows;rows.smoothScrollBy(0,0);numbers.smoothScrollBy(0,0);
            int logicalDy=dy<0?(int)Math.floor(dy/gridScale):(int)Math.ceil(dy/gridScale);
            rows.scrollListBy(logicalDy);numbers.scrollListBy(logicalDy);
            if(rows.getChildCount()!=0){
                int first=rows.getFirstVisiblePosition(),top=rows.getChildAt(0).getTop();
                if(numbers.getFirstVisiblePosition()!=first||numbers.getChildCount()==0||numbers.getChildAt(0).getTop()!=top)numbers.setSelectionFromTop(first,top);
            }
            anchor=cellAnchor(row,index);
            if(anchor==null)return null;
            anchor.getLocationOnScreen(position);
            if(position[1]<viewport.top||position[1]+needed>viewport.bottom)return null;
        }
        return anchor;
    }
    private void closeCellEditor(){
        ++cellEditorRevision;if(cellPopup!=null){cellPopup.close();cellPopup=null;}
        restoreCellEditorPadding();
    }
    private boolean finishCellEditor(){
        DatabaseCellEditorPopup editor=cellPopup;
        return editor==null||editor.finish();
    }
    private void restoreCellEditorPadding(){
        if(cellRowsBottomPadding>=0){
            rows.setPadding(rows.getPaddingLeft(),rows.getPaddingTop(),rows.getPaddingRight(),cellRowsBottomPadding);
            numbers.setPadding(numbers.getPaddingLeft(),numbers.getPaddingTop(),numbers.getPaddingRight(),cellNumbersBottomPadding);
            cellRowsBottomPadding=cellNumbersBottomPadding=-1;
        }
    }

    private void insert() {
        if(!writable()||!root.isShown()||activity.isFinishing()||activity.isDestroyed())return;
        if(!finishCellEditor())return;
        final DatabaseTableData.Page openedPage=page;
        final DatabaseTableEdits openedEdits=edits;
        final List<DatabaseTableEdits.Change> openedChanges=edits.changes();
        new DatabaseInsertRowDialog(activity,dark,page.columns,(values,nullColumns)->{
            if(!writable()||!root.isShown()||activity.isFinishing()||activity.isDestroyed()
                    ||page!=openedPage||edits!=openedEdits||!openedChanges.equals(edits.changes()))
                throw new IllegalArgumentException(activity.getString(R.string.database_cell_stale));
            openedEdits.stageInsert(values,nullColumns);
            render();changed();
        }).show();
    }

    private void editInsert(DatabaseTableEdits.Change insertion) {
        if(!writable()||!root.isShown()||activity.isFinishing()||activity.isDestroyed()
                ||insertion==null||insertion.kind!=DatabaseTableEdits.Kind.INSERT||!edits.changes().contains(insertion))return;
        if(!finishCellEditor())return;
        closeCellEditor();resetClickChain();
        final DatabaseTableData.Page openedPage=page;
        final DatabaseTableEdits openedEdits=edits;
        final List<DatabaseTableEdits.Change> openedChanges=edits.changes();
        Map<String,String> initialValues=new LinkedHashMap<>();Set<String> initialNulls=new HashSet<>();
        for(Map.Entry<String,Object> entry:insertion.values.entrySet()){
            if(entry.getValue()==null)initialNulls.add(entry.getKey());
            else initialValues.put(entry.getKey(),entry.getValue().toString());
        }
        new DatabaseInsertRowDialog(activity,dark,page.columns,initialValues,initialNulls,(values,nullColumns)->{
            if(!writable()||!root.isShown()||activity.isFinishing()||activity.isDestroyed()
                    ||page!=openedPage||edits!=openedEdits||!openedChanges.equals(edits.changes()))
                throw new IllegalArgumentException(activity.getString(R.string.database_cell_stale));
            if(openedEdits.replaceInsert(insertion,values,nullColumns)){render();changed();}
        }).show();
    }

    private Object stagedValue(DatabaseTableData.Row row, String name, Object original) {
        if (edits != null && edits.pendingCount()>0) for (DatabaseTableEdits.Change change : edits.changes())
            if (change.original == row && change.values.containsKey(name)) return change.values.get(name);
        return original;
    }
    private boolean deleted(DatabaseTableData.Row row) {
        if (edits != null && edits.pendingCount()>0) for (DatabaseTableEdits.Change change : edits.changes())
            if (change.original == row && change.kind == DatabaseTableEdits.Kind.DELETE) return true;
        return false;
    }

    private void render() {
        verticalThumbTarget=-1;
        cancelGridScaleRestore();scaleAnchorValid=false;
        closeCellEditor();
        if(page==null)return;
        boolean reset=resetPageScroll;
        resetPageScroll=false;
        int scrollX=bodyScroll.getScrollX();
        final long scrollRevision=bodyScroll.getHorizontalScrollRevision();
        final int revision=++gridRevision;
        final int gestureRevision=horizontalGestureRevision;
        header.removeAllViews();
        for(int i=0;i<page.columns.size();i++) {
            final DatabaseEngine.Column column=page.columns.get(i);
            LinearLayout cell=new LinearLayout(activity);cell.setOrientation(LinearLayout.HORIZONTAL);
            cell.setGravity(android.view.Gravity.CENTER_VERTICAL);cell.setPadding(gridDp(7),0,gridDp(5),0);
            cell.setBackground(new CellBackground(color(R.color.database_table_header,R.color.database_table_header_dark),false));
            ImageView icon=new ImageView(activity);icon.setImageResource(column.primaryKey?R.drawable.ic_database_table_key:R.drawable.ic_database_workspace_column);
            icon.setImageTintList(ColorStateList.valueOf(column.primaryKey?color(R.color.project_warning_yellow,R.color.project_warning_yellow_dark):color(R.color.database_table_muted,R.color.database_table_muted_dark)));
            cell.addView(icon,new LinearLayout.LayoutParams(gridDp(16),gridDp(16)));
            TextView name=gridCell();name.setPadding(gridDp(5),0,0,0);name.setText(column.name);
            cell.addView(name,new LinearLayout.LayoutParams(0,-1,1));
            FrameLayout filterBox=new FrameLayout(activity);
            ImageView filterIcon=new ImageView(activity);filterIcon.setImageResource(R.drawable.ic_database_table_filter);filterIcon.setImageTintList(ColorStateList.valueOf(columnFilters.containsKey(column.name)
                    ?color(R.color.database_table_cell_focus,R.color.database_table_cell_focus_dark)
                    :color(R.color.database_table_muted,R.color.database_table_muted_dark)));
            filterIcon.setContentDescription(activity.getString(R.string.database_table_filter_column,column.name));
            filterBox.addView(filterIcon,new FrameLayout.LayoutParams(gridDp(16),gridDp(16),android.view.Gravity.CENTER));
            if(columnFilters.containsKey(column.name)){
                View dot=new View(activity);GradientDrawable circle=new GradientDrawable();circle.setShape(GradientDrawable.OVAL);
                circle.setColor(color(R.color.database_table_success,R.color.database_table_success_dark));dot.setBackground(circle);
                FrameLayout.LayoutParams dotSize=new FrameLayout.LayoutParams(gridDp(5),gridDp(5),android.view.Gravity.TOP|android.view.Gravity.RIGHT);
                dotSize.topMargin=gridDp(1);dotSize.rightMargin=gridDp(1);filterBox.addView(dot,dotSize);
            }
            filterBox.setContentDescription(filterIcon.getContentDescription());filterBox.setOnClickListener(v->filterColumn(v,column));
            IconButtonStyle.apply(filterBox,dark);
            LinearLayout.LayoutParams filterSize=new LinearLayout.LayoutParams(gridDp(24),gridDp(24));filterSize.leftMargin=gridDp(6);cell.addView(filterBox,filterSize);
            ImageView sort=new ImageView(activity);
            boolean sorted=column.name.equals(orderColumn);
            sort.setImageResource(sorted&&!ascending?R.drawable.ic_database_table_sort_descending:R.drawable.ic_database_table_sort_ascending);
            sort.setImageTintList(ColorStateList.valueOf(color(sorted?R.color.database_table_cell_focus:R.color.database_table_muted,sorted?R.color.database_table_cell_focus_dark:R.color.database_table_muted_dark)));
            sort.setAlpha(sorted?1f:.55f);sort.setContentDescription(activity.getString(R.string.database_table_column_sort,column.name,sorted&&!ascending?"DESC":"ASC"));
            sort.setOnClickListener(v->toggleColumnSort(column.name));
            LinearLayout.LayoutParams sortSize=new LinearLayout.LayoutParams(gridDp(20),gridDp(24));sortSize.leftMargin=gridDp(5);cell.addView(sort,sortSize);
            cell.setContentDescription(column.name+" · "+column.type+(column.primaryKey?" · PK":""));
            cell.setOnLongClickListener(v->{gridLayout.cancelTouchForMenu();showValue(column.name,column.type+(column.primaryKey?" · PK":""));return true;});
            header.addView(cell,new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,gridDp(28)));
        }
        int[] widths=measureColumnWidths();
        measuredGridWidths=widths.clone();
        for(int i=0;i<widths.length;i++) {
            View cell=header.getChildAt(i);ViewGroup.LayoutParams size=cell.getLayoutParams();
            size.width=widths[i];cell.setLayoutParams(size);
        }
        int width=0;for(int value:widths)width+=value;
        ViewGroup.LayoutParams params=rows.getLayoutParams();params.width=Math.max(1,width+rows.getPaddingRight());rows.setLayoutParams(params);
        if(adapter==null){adapter=new GridAdapter(widths);rows.setAdapter(adapter);}
        else {adapter.bind(widths);adapter.notifyDataSetChanged();}
        updateNumberWidth();
        if(numberAdapter==null){numberAdapter=new NumberAdapter();numbers.setAdapter(numberAdapter);}
        else numberAdapter.notifyDataSetChanged();
        if(reset){verticalOwner=rows;header.setTranslationX(0);rows.setTranslationX(0);rows.setTranslationY(0);numbers.setTranslationY(0);rows.setSelectionFromTop(0,0);numbers.setSelectionFromTop(0,0);}
        bodyScroll.post(()->{if(!closed&&revision==gridRevision&&gestureRevision==horizontalGestureRevision&&scrollRevision==bodyScroll.getHorizontalScrollRevision())bodyScroll.restoreHorizontalScroll(scrollX);updateVerticalBar();});
        controls();IconButtonStyle.applyTree(root,dark);
    }

    private int[] measureColumnWidths() {
        TextView sample=gridCell();Paint text=sample.getPaint();
        int[] widths=new int[page.columns.size()];
        int maximum=gridDp(320),padding=sample.getCompoundPaddingLeft()+sample.getCompoundPaddingRight();
        for(int c=0;c<widths.length;c++) {
            DatabaseEngine.Column column=page.columns.get(c);
            View heading=header.getChildAt(c);
            // 在逻辑坐标下测量一次；
            // 由一个祖先统一缩放整个表头与表体，捏合时不再重排文字。
            // Measure once in logical coordinates; one ancestor scales the
            // complete header and body without re-fitting text during a pinch.
            heading.measure(View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED),
                    View.MeasureSpec.makeMeasureSpec(gridDp(28),View.MeasureSpec.EXACTLY));
            int minimum=Math.max(gridDp(80),heading.getMeasuredWidth());
            int width=minimum;
            for(DatabaseTableData.Row row:page.rows) {
                if(width>=maximum)break;
                DatabaseTableData.Cell cell=row.cells.get(c);
                Object value=stagedValue(row,column.name,cell.editable?cell.value:cell.display);
                width=Math.max(width,measuredValueWidth(text,value,padding));
            }
            if(edits!=null&&width<maximum)for(DatabaseTableEdits.Change change:edits.changes()) {
                if(change.kind!=DatabaseTableEdits.Kind.INSERT)continue;
                Object value=change.values.containsKey(column.name)?change.values.get(column.name):"DEFAULT";
                width=Math.max(width,measuredValueWidth(text,value,padding));
                if(width>=maximum)break;
            }
            // 内容宽度保持上限；更长的字段名按单行最小宽度处理，
            // 使表头能保持完整。
            // Content stays capped; a longer field name is the single-line
            // minimum so its header can remain complete.
            widths[c]=Math.max(minimum,Math.min(maximum,width));
        }
        return widths;
    }
    private int measuredValueWidth(Paint text,Object value,int padding) {
        String display=value==null?"NULL":value.toString();
        // 页内单元格与暂存输入都已受 MAX_CELL_CHARS 限制。
        // Page cells and staged input are already bounded by MAX_CELL_CHARS.
        return (int)Math.ceil(text.measureText(display.replace('\n',' ').replace('\r',' ')))+padding;
    }

    private void updateNumberWidth() {
        long last=Math.max(1L,(long)page.rowOffset+page.rows.size());
        String digits=String.valueOf(last).replaceAll("[0-9]","9");
        numberWidth=Math.max(gridDp(20),(int)Math.ceil(corner.getPaint().measureText(digits))+gridDp(8));
        for(View view:new View[]{corner,numbers}) {
            ViewGroup.LayoutParams size=view.getLayoutParams();
            if(size.width!=numberWidth){size.width=numberWidth;view.setLayoutParams(size);}
        }
    }

    private int verticalRange(){
        if(adapter==null||adapter.getCount()==0)return 0;
        int stride=gridDp(30)+rows.getDividerHeight();
        return Math.max(0,adapter.getCount()*stride-rows.getDividerHeight()+rows.getPaddingTop()+rows.getPaddingBottom()-rows.getHeight());
    }
    private void updateVerticalBar(){
        int first=rows.getFirstVisiblePosition();
        int top=rows.getChildCount()==0?rows.getPaddingTop():rows.getChildAt(0).getTop();
        int range=verticalRange();
        verticalBar.setPosition(verticalThumbTarget>=0?Math.min(verticalThumbTarget,range)
                :first*(gridDp(30)+rows.getDividerHeight())-top+rows.getPaddingTop(),range);
        int visibility=range>0?View.VISIBLE:View.GONE;
        if(verticalBar.getVisibility()!=visibility)verticalBar.setVisibility(visibility);
        updateScrollbarClearance(range>0);
    }
    private int horizontalRange(){
        if(adapter==null)return 0;
        int bodyWidth=Math.max(0,bodyScroll.getWidth()-bodyScroll.getPaddingLeft()-bodyScroll.getPaddingRight());
        int headerWidth=Math.max(0,headerScroll.getWidth()-headerScroll.getPaddingLeft()-headerScroll.getPaddingRight());
        return Math.max(0,Math.min(rows.getWidth()-bodyWidth,header.getWidth()-headerWidth));
    }
    private void updateScrollbarClearance(boolean visible){
        if(adapter==null)return;
        // 这是可滚动内容的留白，不是独立的视口列。
        // 在右边缘它让最后一格避开浮层滑块。
        // This is scrollable content padding, never a separate viewport column.
        // At the right edge it brings the final cell clear of the overlay thumb.
        int clearance=visible?(int)Math.ceil(dp(14)/gridScale):0;
        if(header.getPaddingRight()!=clearance)
            header.setPadding(header.getPaddingLeft(),header.getPaddingTop(),clearance,header.getPaddingBottom());
        if(rows.getPaddingRight()!=clearance)
            rows.setPadding(rows.getPaddingLeft(),rows.getPaddingTop(),clearance,rows.getPaddingBottom());
        int width=clearance;for(int value:adapter.widths)width+=value;
        ViewGroup.LayoutParams size=rows.getLayoutParams();
        if(size.width!=Math.max(1,width)){size.width=Math.max(1,width);rows.setLayoutParams(size);}
    }
    private void scrollVertically(float fraction){
        if(closed||adapter==null||adapter.getCount()==0)return;
        int target=Math.round(Math.max(0,Math.min(1,fraction))*verticalRange());
        if(target==verticalThumbTarget)return;
        verticalThumbTarget=target;verticalOwner=rows;
        synchronizingVertical=true;
        try{scrollVerticalListTo(rows,target);scrollVerticalListTo(numbers,target);}
        finally{synchronizingVertical=false;}
        verticalBar.setPosition(target,verticalRange());
    }
    private boolean verticalListAtTarget(ListView list,int target){
        return list.getChildCount()>0&&(long)list.getFirstVisiblePosition()*(gridDp(30)+rows.getDividerHeight())
                -list.getChildAt(0).getTop()+list.getPaddingTop()==target;
    }
    private void scrollVerticalListTo(ListView list,int target){
        if(verticalListAtTarget(list,target)&&!list.isLayoutRequested())return;
        int stride=gridDp(30)+rows.getDividerHeight();
        int current=list.getFirstVisiblePosition()*stride
                -(list.getChildCount()==0?list.getPaddingTop():list.getChildAt(0).getTop())+list.getPaddingTop();
        int distance=target-current;
        // AbsListView 的 scrollListBy 以一次一个视口为上限。
        // 就近移动时直接用已测量的可见行；只有目标不在可见范围内才需要选中。
        // AbsListView caps scrollListBy to one viewport. Keep measured visible
        // rows for nearby moves; only an unseen destination needs selection.
        int limit=Math.max(0,list.getHeight()-list.getPaddingTop()-list.getPaddingBottom()-1);
        if(list.getChildCount()>0&&!list.isLayoutRequested()&&Math.abs((long)distance)<=limit){
            if(distance!=0)list.scrollListBy(distance);
            if(verticalListAtTarget(list,target))return;
        }
        int position=Math.min(adapter.getCount()-1,target/stride);
        list.setSelectionFromTop(position,-(target-position*stride));
    }
    private void setGridScale(float value,float focusX,float focusY){
        if(closed)return;
        float scale=Float.isNaN(value)?1f:Math.max(.7f,Math.min(1f,value));
        if(adapter!=null&&(!scaleAnchorValid||scaleAnchorGestureRevision!=horizontalGestureRevision))
            captureGridScaleAnchor(focusX,focusY);
        cancelGridScaleRestore();gridScale=scale;
        resizeGridScale();
        if(adapter==null)return;
        restoringGridScale=true;verticalOwner=rows;
        scaleScrollX=Math.max(0,scaleAnchorX-Math.max(0,focusX/gridScale-numberWidth));
        scaleScrollY=Math.max(0,scaleAnchorY-Math.max(0,focusY/gridScale-dp(28)-dp(1))+rows.getPaddingTop());
        selectScaleRow(scaleScrollY);
        final int revision=++gridRevision,gestureRevision=horizontalGestureRevision;
        scaleObserver=bodyScroll.getViewTreeObserver();
        scaleRestore=()->{
            if(closed||revision!=gridRevision||gestureRevision!=horizontalGestureRevision){cancelGridScaleRestore();return true;}
            // 原生列表与滚动容器必须在完成钳制之前拿到扩展后的逻辑视口。
            // 跨延迟布局时保留锚点。
            // Native lists and scroll containers must have the expanded logical
            // viewport before clamping. Retain the anchor across delayed layouts.
            if(gridLayout.isLayoutRequested()||bodyScroll.isLayoutRequested()||headerScroll.isLayoutRequested()||rows.isLayoutRequested()||numbers.isLayoutRequested()
                    ||!gridRowsReady(rows)||!gridRowsReady(numbers))return false;
            double x=Math.min(horizontalRange(),scaleScrollX),y=Math.min(verticalRange(),scaleScrollY);
            bodyScroll.restoreHorizontalScroll((int)Math.round(x));
            float remainderX=(float)(bodyScroll.getScrollX()-x);
            header.setTranslationX(remainderX);rows.setTranslationX(remainderX);
            if(adapter.getCount()>0){
                if(rows.getChildCount()==0){selectScaleRow(y);return false;}
                double actual=gridVerticalOffset();
                int delta=(int)(Math.round(y)-Math.round(actual));
                if(delta!=0)rows.scrollListBy(delta);
                actual=gridVerticalOffset();
                if(Math.abs(actual-Math.round(y))>.01){selectScaleRow(y);return false;}
                restoringGridScale=false;
                boolean aligned=synchronizeVerticalScroll();
                restoringGridScale=true;
                if(!aligned)return false;
                float remainderY=(float)(actual-y);
                rows.setTranslationY(remainderY);numbers.setTranslationY(remainderY);
            }
            cancelGridScaleRestore();updateVerticalBar();
            if(!gridPinching)scaleAnchorValid=false;
            return true;
        };
        scaleObserver.addOnPreDrawListener(scaleRestore);
    }
    private double gridVerticalOffset(){
        return (double)rows.getFirstVisiblePosition()*(gridDp(30)+rows.getDividerHeight())
                -(rows.getChildCount()==0?rows.getPaddingTop():rows.getChildAt(0).getTop())+rows.getPaddingTop();
    }
    private void captureGridScaleAnchor(float focusX,float focusY){
        if(adapter==null)return;
        double x=scaleRestore!=null?scaleScrollX:bodyScroll.getScrollX()-rows.getTranslationX();
        double y=scaleRestore!=null?scaleScrollY:gridVerticalOffset()-rows.getTranslationY();
        scaleAnchorX=x+Math.max(0,focusX/gridScale-numberWidth);
        scaleAnchorY=y+Math.max(0,focusY/gridScale-dp(28)-dp(1))-rows.getPaddingTop();
        scaleAnchorGestureRevision=horizontalGestureRevision;scaleAnchorValid=true;
    }
    private void selectScaleRow(double offset){
        int target=(int)Math.round(offset),stride=gridDp(30)+rows.getDividerHeight();
        int first=Math.min(Math.max(0,adapter.getCount()-1),target/stride);
        int top=-(target-first*stride);
        rows.setSelectionFromTop(first,top);numbers.setSelectionFromTop(first,top);
    }
    private void cancelGridScaleRestore(){
        if(scaleRestore!=null&&scaleObserver!=null&&scaleObserver.isAlive())scaleObserver.removeOnPreDrawListener(scaleRestore);
        scaleRestore=null;scaleObserver=null;restoringGridScale=false;
    }
    private void beginGridGesture(){
        verticalThumbTarget=-1;horizontalGestureRevision++;cancelGridScaleRestore();scaleAnchorValid=false;
    }
    private void resizeGridScale(){
        gridLayout.applyGridScale(gridScale);
        // 浮层滚动条与分页控件仍用物理触摸尺寸，
        // 只有它们的留白被换算进表格的逻辑坐标。
        // The overlay bars and pagination retain physical touch sizes. Only
        // their clearance is converted into the table's logical coordinates.
        View viewport=root.findViewById(R.id.database_table_body_viewport);
        ViewGroup.LayoutParams size=viewport.getLayoutParams();
        if(size instanceof ViewGroup.MarginLayoutParams){
            ViewGroup.MarginLayoutParams margins=(ViewGroup.MarginLayoutParams)size;
            int top=Math.round((dp(28)+dp(1))*gridScale);
            if(margins.topMargin!=top){margins.topMargin=top;viewport.setLayoutParams(margins);}
        }
        updatePaginationClearance();
    }
    public void setNavigationBarInset(int inset){
        inset=Math.max(0,inset);
        if(closed||navigationBarInset==inset)return;
        navigationBarInset=inset;
        updatePaginationClearance();
        updateVerticalBar();
    }
    private void updatePaginationClearance(){
        View pagination=root.findViewById(R.id.database_table_pagination);
        ViewGroup.MarginLayoutParams margins=(ViewGroup.MarginLayoutParams)pagination.getLayoutParams();
        int margin=dp(8)+navigationBarInset;
        if(margins.bottomMargin!=margin){margins.bottomMargin=margin;pagination.setLayoutParams(margins);}
        // 36dp 工具栏 + 8dp 外边距 + 10dp 余量，均以物理像素计。
        // 36dp toolbar + 8dp margin + 10dp breathing room, all in physical pixels.
        int bottom=(int)Math.ceil((dp(54)+navigationBarInset)/gridScale);
        boolean editing=cellRowsBottomPadding>=0;
        if(editing){cellRowsBottomPadding=bottom;cellNumbersBottomPadding=bottom;}
        for(ListView list:new ListView[]{rows,numbers}){
            int padding=editing?Math.max(bottom,list.getPaddingBottom()):bottom;
            if(list.getPaddingBottom()!=padding)list.setPadding(list.getPaddingLeft(),list.getPaddingTop(),list.getPaddingRight(),padding);
        }
    }
    // 表格子视图保持逻辑几何；DatabaseTableGridLayout 统一缩放一次。
    // Grid children keep logical geometry; DatabaseTableGridLayout scales it once.
    private int gridDp(int value){return dp(value);}

    private final class NumberAdapter extends BaseAdapter {
        public int getCount(){return adapter==null?0:adapter.getCount();}
        public Object getItem(int p){return adapter.getItem(p);}
        public long getItemId(int p){return p;}
        public View getView(int position,View recycled,ViewGroup parent) {
            TextView number=recycled instanceof TextView?(TextView)recycled:gridCell();
            // ListView 会在该 LayoutParams 实例上记录 scrap/forceAdd 状态。
            // ListView keeps scrap/forceAdd bookkeeping in this LayoutParams instance.
            ViewGroup.LayoutParams size=number.getLayoutParams();
            if(!(size instanceof AbsListView.LayoutParams))number.setLayoutParams(new AbsListView.LayoutParams(numberWidth,gridDp(30)));
            else if(size.width!=numberWidth||size.height!=gridDp(30)){size.width=numberWidth;size.height=gridDp(30);number.setLayoutParams(size);}
            boolean inserted=position>=page.rows.size();
            final DatabaseTableData.Row row=inserted?null:page.rows.get(position);
            final DatabaseTableEdits.Change insertion=inserted?adapter.inserts.get(position-page.rows.size()):null;
            number.setText(inserted?"+":String.valueOf(page.rowOffset+position+1));
            number.setGravity(android.view.Gravity.CENTER);number.setPadding(0,0,0,0);
            number.setTextSize(11);
            number.setTextColor(color(R.color.database_table_muted,R.color.database_table_muted_dark));
            setCellBackground(number,color(row==selected?R.color.database_table_selected:R.color.database_table_number,row==selected?R.color.database_table_selected_dark:R.color.database_table_number_dark),false);
            number.setOnClickListener(v->{if(inserted)editInsert(insertion);else if(!busy&&row!=null&&finishCellEditor()){resetClickChain();selected=row;selectedColumn=-1;updateSelection();}});
            number.setOnLongClickListener(v->{if(!busy&&row!=null&&finishCellEditor()){gridLayout.cancelTouchForMenu();resetClickChain();selected=row;selectedColumn=-1;updateSelection();rowMenu(v);}return true;});
            return number;
        }
    }

    private final class GridAdapter extends BaseAdapter {
        int[] widths;
        final List<DatabaseTableEdits.Change> inserts=new ArrayList<>();
        GridAdapter(int[] widths) {
            bind(widths);
        }
        void bind(int[] widths) {
            this.widths=widths;
            inserts.clear();
            if(edits!=null)for(DatabaseTableEdits.Change change:edits.changes())if(change.kind==DatabaseTableEdits.Kind.INSERT)inserts.add(change);
        }
        public int getCount(){return page.rows.size()+inserts.size();}
        public Object getItem(int p){return p<page.rows.size()?page.rows.get(p):inserts.get(p-page.rows.size());}
        public long getItemId(int p){return p;}
        public View getView(int position,View recycled,ViewGroup parent) {
            LinearLayout row=recycled instanceof LinearLayout?(LinearLayout)recycled:new LinearLayout(activity);
            // 替换已测量 scrap 行的布局参数会丢失 ListView 内部的 forceAdd 标志。
            // Replacing a measured scrap row's params loses ListView's internal forceAdd flag.
            ViewGroup.LayoutParams rowSize=row.getLayoutParams();
            if(!(rowSize instanceof AbsListView.LayoutParams))row.setLayoutParams(new AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,gridDp(30)));
            else if(rowSize.width!=ViewGroup.LayoutParams.MATCH_PARENT||rowSize.height!=gridDp(30)){rowSize.width=ViewGroup.LayoutParams.MATCH_PARENT;rowSize.height=gridDp(30);row.setLayoutParams(rowSize);}
            if(row.getChildCount()!=widths.length){row.removeAllViews();row.setOrientation(LinearLayout.HORIZONTAL);row.setBaselineAligned(false);for(int width:widths)row.addView(new DatabaseTableCellView(activity),new LinearLayout.LayoutParams(width,-1));}
            boolean inserted=position>=page.rows.size();
            final DatabaseTableData.Row value=inserted?null:page.rows.get(position);
            final DatabaseTableEdits.Change insertion=inserted?inserts.get(position-page.rows.size()):null;
            row.setBackgroundColor(color(R.color.database_table_surface,R.color.database_table_surface_dark));
            for(int c=0;c<widths.length;c++) {
                final int index=c;
                final DatabaseEngine.Column column=page.columns.get(c);
                TextView cell=(TextView)row.getChildAt(c);
                LinearLayout.LayoutParams size=(LinearLayout.LayoutParams)cell.getLayoutParams();
                if(size.width!=widths[c]){size.width=widths[c];cell.setLayoutParams(size);}
                bindGridCell(cell,value,insertion,index);
                cell.setOnClickListener(v->{if(!inserted)selectCell(value,index);else editInsert(insertion);});
                cell.setOnLongClickListener(v->{if(!finishCellEditor())return true;gridLayout.cancelTouchForMenu();resetClickChain();if(!inserted){selected=value;selectedColumn=index;updateSelection();cellMenu(v,value,index);}else showValue(column.name,(String)v.getTag());return true;});
            }
            return row;
        }
    }
    /**
     * 适配器与编辑器补全使用同一套规范化取值与样式。
     * The adapter and editor completion use the same canonical value and styling.
     */
    private void bindGridCell(TextView cell,DatabaseTableData.Row row,DatabaseTableEdits.Change insertion,int index){
        DatabaseEngine.Column column=page.columns.get(index);
        boolean inserted=row==null,removed=row!=null&&deleted(row);
        Object display=inserted?insertion.values.containsKey(column.name)?insertion.values.get(column.name):"DEFAULT"
                :stagedValue(row,column.name,row.cells.get(index).editable?row.cells.get(index).value:row.cells.get(index).display);
        cell.setTextSize(12);cell.setPadding(gridDp(7),0,gridDp(7),0);cell.setAlpha(removed?.65f:1f);
        String text=display==null?"NULL":display.toString();
        if(!TextUtils.equals(cell.getText(),text))cell.setText(text);
        cell.setTag(text);
        cell.setTextColor(display==null?color(R.color.database_table_muted,R.color.database_table_muted_dark):color(R.color.database_table_text,R.color.database_table_text_dark));
        cell.setTypeface(Typeface.MONOSPACE,display==null?Typeface.ITALIC:Typeface.NORMAL);
        configureGridCell(cell,index);
        cell.setPaintFlags(removed?cell.getPaintFlags()|Paint.STRIKE_THRU_TEXT_FLAG:cell.getPaintFlags()&~Paint.STRIKE_THRU_TEXT_FLAG);
        cell.setGravity(android.view.Gravity.CENTER_VERTICAL|(numeric(column)?android.view.Gravity.END:android.view.Gravity.START));
        boolean modified=row!=null&&modified(row,column.name);
        int background=color(inserted?R.color.database_table_inserted:removed?R.color.database_table_removed:modified?R.color.database_table_modified:row==selected?R.color.database_table_selected:R.color.database_table_surface,
                inserted?R.color.database_table_inserted_dark:removed?R.color.database_table_removed_dark:modified?R.color.database_table_modified_dark:row==selected?R.color.database_table_selected_dark:R.color.database_table_surface_dark);
        setCellBackground(cell,background,row==selected&&selectedColumn==index);
    }
    private void configureGridCell(TextView cell,int column){
        if(cell instanceof DatabaseTableCellView){
            if(measuredGridWidths!=null&&column<measuredGridWidths.length){
                int referenceWidth=Math.max(1,measuredGridWidths[column]-dp(7)*2);
                ((DatabaseTableCellView)cell).setGridGeometry(1f,referenceWidth,dp(7),dp(30));
            }
            return;
        }
        cell.setFocusable(false);cell.setFocusableInTouchMode(false);cell.setSingleLine(true);
        cell.setEllipsize(TextUtils.TruncateAt.END);
    }
    private boolean modified(DatabaseTableData.Row row,String column) {
        if(edits!=null&&edits.pendingCount()>0)for(DatabaseTableEdits.Change change:edits.changes())if(change.original==row&&change.kind==DatabaseTableEdits.Kind.UPDATE&&change.values.containsKey(column))return true;
        return false;
    }
    private static boolean numeric(DatabaseEngine.Column column) {
        switch(column.jdbcType){case java.sql.Types.TINYINT:case java.sql.Types.SMALLINT:case java.sql.Types.INTEGER:case java.sql.Types.BIGINT:case java.sql.Types.NUMERIC:case java.sql.Types.DECIMAL:case java.sql.Types.FLOAT:case java.sql.Types.REAL:case java.sql.Types.DOUBLE:return true;default:return false;}
    }
    private void selectCell(DatabaseTableData.Row row,int column) {
        if(busy||!finishCellEditor())return;
        long now=android.os.SystemClock.uptimeMillis();
        boolean doubleClick=lastClickTime>0&&lastClickRow==row&&lastClickColumn==column&&now-lastClickTime<android.view.ViewConfiguration.getDoubleTapTimeout();
        lastClickRow=row;lastClickColumn=column;lastClickTime=doubleClick?0:now;
        selected=row;selectedColumn=column;updateSelection();
        root.requestFocus();
        if(doubleClick)editCell(row,column);
    }
    private void resetClickChain(){lastClickRow=null;lastClickColumn=-1;lastClickTime=0;}
    private void updateSelection(){if(adapter!=null)adapter.notifyDataSetChanged();if(numberAdapter!=null)numberAdapter.notifyDataSetChanged();controls();}
    private void cellMenu(View anchor,DatabaseTableData.Row row,int index) {
        if(!finishCellEditor())return;
        new ThemePopupMenu(activity,dark).widthDp(210)
            .add(R.string.database_table_edit_cell,()->editCell(row,index),!busy)
            .add(R.string.database_table_copy_value,()->copyCell(row,index))
            .add(R.string.database_table_delete,this::deleteSelected,writable()&&row.editable&&!deleted(row))
            .show(anchor,true);
    }
    private void rowMenu(View anchor) {
        if(!finishCellEditor())return;
        new ThemePopupMenu(activity,dark).add(R.string.database_table_insert,this::insert,writable())
            .add(R.string.database_table_delete,this::deleteSelected,writable()&&selected!=null&&selected.editable&&!deleted(selected)).show(anchor,true);
    }
    private void copyCell(DatabaseTableData.Row row,int index) {
        if(!finishCellEditor())return;
        DatabaseEngine.Column column=page.columns.get(index);DatabaseTableData.Cell cell=row.cells.get(index);
        Object value=stagedValue(row,column.name,cell.editable?cell.value:cell.display);
        android.content.ClipboardManager clipboard=(android.content.ClipboardManager)activity.getSystemService(Context.CLIPBOARD_SERVICE);
        if(clipboard!=null)clipboard.setPrimaryClip(android.content.ClipData.newPlainText(column.name,value==null?"NULL":value.toString()));
    }
    private void filterColumn(View anchor,DatabaseEngine.Column column) {
        if(busy||closed||ddlMode||page==null||!root.isShown()||activity.isFinishing()||activity.isDestroyed())return;
        if(!finishCellEditor())return;
        if(columnPopup!=null)columnPopup.close();
        final DatabaseTableData.Page openedPage=page;
        final DatabaseTableEdits openedEdits=edits;
        final boolean candidateAscending=!column.name.equals(orderColumn)||ascending;
        columnPopup=new DatabaseColumnFilterPopup(activity,dark,column,columnFilters.get(column.name),new DatabaseColumnFilterPopup.Listener(){
            public void load(String search,DatabaseColumnFilterPopup.Callback callback){
                // 应用字段筛选会清掉手写 WHERE，因此它的候选值只用其它字段筛选，
                // 绝不用那段 WHERE。
                // Applying a field selection clears manual WHERE. Its candidates
                // therefore use only the other field selections, never that WHERE.
                final List<DatabaseTableFilter> values=new ArrayList<>();
                for(DatabaseTableFilter value:columnFilters.values())if(!column.name.equals(value.column))values.add(value);
                run(()->engine.distinctValues(table,column.name,"",values,search,100,candidateAscending),result->callback.complete(result,null),error->callback.complete(null,error),false);
            }
            public void apply(DatabaseTableFilter value){
                if(busy||closed||ddlMode||!root.isShown()||activity.isFinishing()||activity.isDestroyed()||page!=openedPage||edits!=openedEdits)return;
                navigate(()->{
                    if(busy||closed||ddlMode||!root.isShown()||activity.isFinishing()||activity.isDestroyed()||page!=openedPage||edits!=openedEdits)return;
                    Map<String,DatabaseTableFilter> next=new LinkedHashMap<>(columnFilters);
                    if(value==null)next.remove(column.name);else next.put(column.name,value);
                    try{DatabaseTableFilter.toWhere("",new ArrayList<>(next.values()),page.columns);}
                    catch(IllegalArgumentException invalid){showOperationError(invalid);return;}
                    submittedWhereInput="";successfulWhereInput=null;
                    filter="";where.setText("");columnFilters.clear();columnFilters.putAll(next);loadPage(0);
                });
            }
        });columnPopup.setAnchorScale(gridScale);columnPopup.show(anchor);
    }
    private void showOperationError(Throwable error) {
        if(closed||activity.isFinishing()||activity.isDestroyed())return;
        showValue(activity.getString(R.string.database_table_error_title),errorText(error));
    }
    private void showValue(String title,String value) {
        if(closed||activity.isFinishing()||activity.isDestroyed())return;
        AlertDialog dialog=AppDialogs.builder(dialogContext()).setTitle(title).setMessage(value).setPositiveButton(android.R.string.ok,null).show();
        TextView message=(TextView)dialog.findViewById(android.R.id.message);if(message!=null)message.setTextIsSelectable(true);
    }
    private void setCellBackground(View cell,int fill,boolean focused){
        android.graphics.drawable.Drawable current=cell.getBackground();
        if(current instanceof CellBackground){
            CellBackground background=(CellBackground)current;
            if(background.fill!=fill||background.focused!=focused){
                background.fill=fill;background.focused=focused;background.invalidateSelf();
            }
        }else cell.setBackground(new CellBackground(fill,focused));
    }
    private final class CellBackground extends android.graphics.drawable.Drawable {
        int fill;boolean focused;final Paint brush=new Paint(Paint.ANTI_ALIAS_FLAG);
        CellBackground(int fill,boolean focused){this.fill=fill;this.focused=focused;}
        public void draw(android.graphics.Canvas canvas) {
            android.graphics.Rect bounds=getBounds();brush.setStyle(Paint.Style.FILL);brush.setColor(fill);canvas.drawRect(bounds,brush);
            brush.setColor(color(R.color.database_table_border,R.color.database_table_border_dark));brush.setStrokeWidth(1f);canvas.drawLine(bounds.right-1,bounds.top,bounds.right-1,bounds.bottom,brush);
            if(focused){brush.setStyle(Paint.Style.STROKE);float stroke=Math.max(1f,dp(2)*.75f);brush.setStrokeWidth(stroke);brush.setColor(color(R.color.database_table_cell_focus,R.color.database_table_cell_focus_dark));float inset=stroke/2f;canvas.drawRoundRect(bounds.left+inset,bounds.top+inset,bounds.right-inset,bounds.bottom-inset,gridDp(3),gridDp(3),brush);}
        }
        public void setAlpha(int alpha){brush.setAlpha(alpha);}public void setColorFilter(android.graphics.ColorFilter colorFilter){brush.setColorFilter(colorFilter);}public int getOpacity(){return android.graphics.PixelFormat.OPAQUE;}
    }

    private void positionLoadingIndicator() {
        if(!busy||!showTableProgress||closed)return;
        View content=root.findViewById(R.id.database_table_content);
        android.graphics.Rect visible=new android.graphics.Rect();
        if(!content.getLocalVisibleRect(visible))return;
        View progress=root.findViewById(R.id.database_table_progress);
        progress.setTranslationX((visible.left+visible.right-content.getWidth())/2f);
        progress.setTranslationY((visible.top+visible.bottom-content.getHeight())/2f);
    }

    private void controls() {
        if(busy||closed||ddlMode)closeCellEditor();
        boolean idle = !busy && !closed;
        enable(R.id.database_table_data, idle);
        enable(R.id.database_table_ddl, idle);
        enable(R.id.database_table_refresh, idle);
        enable(R.id.database_table_first, idle && !ddlMode && page != null && offset > 0);
        enable(R.id.database_table_last, idle && !ddlMode && page != null && offset < page.lastOffset());
        enable(R.id.database_table_previous, idle && !ddlMode && page != null && offset > 0);
        enable(R.id.database_table_next, idle && !ddlMode && page != null && page.hasMore && !page.rows.isEmpty());
        enable(R.id.database_table_filter, idle && !ddlMode && whereChanged());
        enable(R.id.database_table_clear_filter_sort,idle&&!ddlMode&&hasFilterOrSort());
        enable(R.id.database_table_order,idle&&!ddlMode&&page!=null);
        enable(R.id.database_table_page_size,idle&&!ddlMode);
        enable(R.id.database_table_page_more,idle&&!ddlMode);
        where.setEnabled(idle);
        enable(R.id.database_table_insert, writable());
        enable(R.id.database_table_delete, writable() && selected != null && selected.editable && !deleted(selected));
        enable(R.id.database_table_submit, idle && !schemaInvalidated && hasPendingChanges());
        enable(R.id.database_table_revert, idle && !ddlMode && edits!=null && edits.canUndo());
        enable(R.id.database_table_redo, idle && !ddlMode && edits!=null && edits.canRedo());
        enable(R.id.database_table_pending_preview,idle&&hasPendingChanges());
        enable(R.id.database_table_edit_structure,idle&&!hasPendingChanges()&&"TABLE".equalsIgnoreCase(table.type));
        enable(R.id.database_table_cancel, busy && !cancelling);
        root.findViewById(R.id.database_table_progress).setVisibility(busy&&showTableProgress ? View.VISIBLE : View.GONE);
        if(busy&&showTableProgress)root.post(this::positionLoadingIndicator);
        root.findViewById(R.id.database_table_data).setVisibility(ddlMode?View.VISIBLE:View.GONE);
        root.findViewById(R.id.database_table_ddl).setVisibility(ddlMode?View.GONE:View.VISIBLE);
        pageSizeLabel.setText(pageRange());
        pageSizeLabel.setContentDescription(activity.getString(R.string.database_table_page_size_description,pageSize));
        orderLabel.setText(orderColumn==null?"ORDER BY":"ORDER BY "+orderColumn+(ascending?" ASC":" DESC"));
        orderLabel.setTextColor(color(orderColumn==null?R.color.database_table_muted:R.color.database_table_text,orderColumn==null?R.color.database_table_muted_dark:R.color.database_table_text_dark));
    }

    private String pageRange() {
        long from=page==null||page.rows.isEmpty()?0L:page.rowOffset+1L;
        long to=page==null||page.rows.isEmpty()?0L:page.rowOffset+page.rows.size();
        return activity.getString(R.string.database_table_page_total_range,from,to,page==null?0L:page.totalRows);
    }

    public void applyTheme(boolean dark) {
        this.dark = dark;
        root.setBackgroundColor(color(R.color.database_table_surface,R.color.database_table_surface_dark));
        theme(root);
        ((android.widget.ProgressBar)root.findViewById(R.id.database_table_progress)).setIndeterminateTintList(
                ColorStateList.valueOf(color(R.color.database_table_muted,R.color.database_table_muted_dark)));
        for(int id:new int[]{R.id.database_table_actions_scroll})root.findViewById(id).setBackgroundColor(color(R.color.database_table_toolbar,R.color.database_table_toolbar_dark));
        root.findViewById(R.id.database_table_header_band).setBackgroundColor(color(R.color.database_table_header,R.color.database_table_header_dark));
        root.findViewById(R.id.database_table_corner).setBackground(new CellBackground(color(R.color.database_table_header,R.color.database_table_header_dark),false));
        root.findViewById(R.id.database_table_filter_row).setBackgroundColor(color(R.color.database_table_surface,R.color.database_table_surface_dark));
        for(int id:new int[]{R.id.database_table_top_divider,R.id.database_table_actions_divider,R.id.database_table_header_divider,R.id.database_table_order_divider})root.findViewById(id).setBackgroundColor(color(R.color.database_table_border,R.color.database_table_border_dark));
        root.findViewById(R.id.database_table_pagination).setBackgroundResource(dark?R.drawable.bg_database_table_pagination_dark:R.drawable.bg_database_table_pagination);
        verticalBar.setColors(0x22000000,dark?0xB39AA0A6:0xB38A8F98,dark?0xFF2675BF:0xFF4B8BF5);
        rows.setDivider(new android.graphics.drawable.ColorDrawable(color(R.color.database_table_border,R.color.database_table_border_dark)));rows.setDividerHeight(1);
        numbers.setDivider(new android.graphics.drawable.ColorDrawable(color(R.color.database_table_border,R.color.database_table_border_dark)));numbers.setDividerHeight(1);
        if(page!=null)render();controls();IconButtonStyle.applyTree(root,dark);
    }
    private void theme(View view) {
        if(view.getId()==R.id.database_table_where){view.setBackground(null);view.setBackgroundTintList(null);}
        if(view.getId()==R.id.database_table_order)
            view.setBackgroundResource(dark?R.drawable.bg_database_table_order_dark:R.drawable.bg_database_table_order);
        else if(view.getId()==R.id.database_table_ddl||view.getId()==R.id.database_table_data||view.getId()==R.id.database_table_page_size)
            view.setBackgroundResource(dark?R.drawable.bg_search_button_dark:R.drawable.bg_search_button);
        if (view instanceof TextView) {
            ((TextView) view).setTextColor(color(R.color.database_table_text,R.color.database_table_text_dark));
            ((TextView) view).setHintTextColor(color(R.color.database_table_muted,R.color.database_table_muted_dark));
        }
        if(view instanceof ImageView){
            ImageView icon=(ImageView)view;
            if(view.getId()==R.id.database_table_pending_preview){
                icon.setImageTintList(null);
                icon.setImageResource(dark?R.drawable.ic_database_table_pending_dark:R.drawable.ic_database_table_pending);
            }else if(view.getId()==R.id.database_table_clear_filter_sort){
                icon.setImageTintList(ColorStateList.valueOf(color(R.color.database_table_muted,R.color.database_table_muted_dark)));
                icon.setImageResource(dark?R.drawable.ic_database_table_clear_filter_sort_dark:R.drawable.ic_database_table_clear_filter_sort);
            }else if(view.getId()==R.id.database_table_submit){
                icon.setImageTintList(null);
                icon.setImageResource(dark?R.drawable.ic_database_table_submit_dark:R.drawable.ic_database_table_submit);
            }else icon.setImageTintList(ColorStateList.valueOf(color(R.color.database_table_muted,R.color.database_table_muted_dark)));
        }
        if(view instanceof ViewGroup&&view.getId()==R.id.database_table_actions)for(int i=0;i<((ViewGroup)view).getChildCount();i++)if(((ViewGroup)view).getChildAt(i).getClass()==View.class)((ViewGroup)view).getChildAt(i).setBackgroundColor(color(R.color.database_table_border,R.color.database_table_border_dark));
        if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) theme(((ViewGroup) view).getChildAt(i));
    }
    private void enable(int id, boolean enabled) { View view = root.findViewById(id); view.setEnabled(enabled); view.setAlpha(enabled ? 1f : .45f); }
    private TextView gridCell() {
        TextView cell = new TextView(activity); cell.setTextSize(12); cell.setPadding(gridDp(7), 0, gridDp(7), 0);
        cell.setFocusable(false);cell.setFocusableInTouchMode(false);
        cell.setGravity(android.view.Gravity.CENTER_VERTICAL); cell.setSingleLine(true); cell.setEllipsize(TextUtils.TruncateAt.END);
        cell.setTypeface(Typeface.MONOSPACE); cell.setTextColor(color(R.color.database_table_text,R.color.database_table_text_dark));
        return cell;
    }
    private LinearLayout form() {
        LinearLayout form = new LinearLayout(dialogContext()); form.setOrientation(LinearLayout.VERTICAL); form.setPadding(dp(16), dp(10), dp(16), dp(10)); return form;
    }
    private EditText input() {
        EditText input = new EditText(dialogContext()); input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setSaveEnabled(false); input.setFilters(new InputFilter[] {new InputFilter.LengthFilter(DatabaseEngine.MAX_CELL_CHARS)}); input.setMaxLines(6); return input;
    }
    private CheckBox checkBox(int string) { CheckBox checkbox = new CheckBox(dialogContext()); checkbox.setText(string); return checkbox; }
    private TextView label(String text) { TextView label = new TextView(dialogContext()); label.setText(text); label.setTextSize(12); label.setPadding(0, dp(8), 0, dp(4)); return label; }
    private int dp(int value) { return (int) (activity.getResources().getDisplayMetrics().density * value + .5f); }
    private int color(int light, int darkColor) { return activity.getResources().getColor(dark ? darkColor : light); }
    private Context dialogContext() { return AppDialogs.context(activity,dark); }
    private static String errorText(Throwable error) { String text = error.getMessage(); return text == null || text.isEmpty() ? error.getClass().getSimpleName() : text; }
}
