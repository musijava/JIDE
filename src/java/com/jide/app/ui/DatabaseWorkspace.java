package com.jide.app.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import com.jide.app.R;
import com.jide.app.database.DatabaseCatalog;
import com.jide.app.database.DatabaseConsoleSession;
import com.jide.app.database.DatabaseCredentialVault;
import com.jide.app.database.DatabaseDocumentKey;
import com.jide.app.database.DatabaseDriverManager;
import com.jide.app.database.DatabaseEngine;
import com.jide.app.database.DatabaseProfile;
import com.jide.app.database.DatabaseQueryResult;
import com.jide.app.database.DatabaseStore;
import com.jide.app.database.DatabaseTableStructure;
import com.jide.app.database.DatabaseTableDefinition;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class DatabaseWorkspace {
    public interface Listener {
        void onOpenDocument(Document document);
        void onDocumentChanged(Document document);
        void onHideSidebar();
        void onCloseDocument(Document document);
        default boolean onConsoleExecutionSaved(Document document) { onDocumentChanged(document);return true; }
    }
    private interface Task<T> { T run() throws Exception; }
    private interface Completion<T> { void accept(T value); }
    private final Activity activity;
    private final Listener listener;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService storageWorker = Executors.newSingleThreadExecutor();
    private final ExecutorService cancelWorker = Executors.newCachedThreadPool();
    private final DatabaseStore store;
    private final Map<String,Source> sources = new LinkedHashMap<String,Source>();
    private final Map<String,Document> documents = new LinkedHashMap<String,Document>();
    private final Set<String> expanded = new HashSet<String>();
    private final View sidebar;
    private final ListView tree;
    private final int treeBasePaddingBottom;
    private final TextView status;
    private final DatabaseTreeBranchRows<Row> treeRows=new DatabaseTreeBranchRows<>();
    private final Map<String,Long> treeExpansionRevisions=new HashMap<>();
    private TreeAdapter treeAdapter;
    private int sidebarContentWidth;
    private int navigationBarInset;
    private Runnable sidebarContentWidthListener;
    private android.animation.ValueAnimator treeAnimator;
    private String treeRequestedBranch,treeQuery="",selectedTreeKey;
    private boolean treeSearchActive, fromRight;
    private boolean dark, closed, loaded, restoringDocuments,storageLoadFailed;
    private String workspaceMessage="";
    private final List<String> pendingOpenKeys=new ArrayList<String>();
    private List<String> restoreKeys;
    private Runnable restoreComplete;
    private String selectedId;
    private int consoleSequence;
    private Bundle restoration;
    private DatabaseConnectionDialog connectionDialog;
    private DatabaseStructureDialog structureDialog;
    private DatabaseCreateTableDialog createTableDialog;
    private AlertDialog objectPreview;
    private DatabaseDeletionPasswordDialog deletionPasswordDialog;
    private int objectIntent;
    private DatabaseExportController exportController;
    private Intent pendingExportResult;
    private int pendingExportCode;
    private boolean exportResultPending;
    private Intent pendingPickerResult;
    private int pendingPickerCode;
    private boolean pickerResultPending;
    private DatabaseConsoleSession consoleSession=new DatabaseConsoleSession();

    public void setNavigationBarInset(int inset){
        navigationBarInset=Math.max(0,inset);
        int bottom=treeBasePaddingBottom+navigationBarInset;
        if(tree.getPaddingBottom()!=bottom)
            tree.setPadding(tree.getPaddingLeft(),tree.getPaddingTop(),tree.getPaddingRight(),bottom);
        ((DatabaseTreeListView)tree).setNavigationBarInset(navigationBarInset);
        for(Document document:documents.values())
            if(document.tableView!=null)document.tableView.setNavigationBarInset(navigationBarInset);
    }

    public DatabaseWorkspace(Activity activity, boolean dark, File projectRoot, File legacyFile, Listener listener) {
        if(projectRoot==null)throw new IllegalArgumentException("数据库需要打开项目");
        this.activity=activity; this.dark=dark; this.listener=listener;
        store=DatabaseStore.forProject(projectRoot,new DatabaseCredentialVault(activity));
        sidebar=LayoutInflater.from(context()).inflate(R.layout.database_workspace_sidebar,null,false);
        tree=(ListView)sidebar.findViewById(R.id.database_workspace_tree);
        treeBasePaddingBottom=tree.getPaddingBottom();
        tree.setClipToPadding(false);
        status=(TextView)sidebar.findViewById(R.id.database_workspace_status);
        treeAdapter=new TreeAdapter();tree.setAdapter(treeAdapter);
        click(R.id.database_workspace_add,()->showProperties(null,null));
        click(R.id.database_workspace_collapse_all,this::collapseAllTree);
        click(R.id.database_workspace_refresh,()->{ Source s=selected(); if(s!=null) ensureConnected(s,()->loadSchemas(s)); });
        click(R.id.database_workspace_properties,()->{ Source s=selected(); if(s!=null) showProperties(s,null); });
        click(R.id.database_workspace_sql,()->{ Source s=selected(); if(s!=null) openConsole(s,s.currentSchema); });
        applyTheme(dark);
        status.setText(R.string.database_loading);
        storageWorker.execute(()->{
            List<DatabaseProfile> profiles=null; Throwable failure=null;
            Map<String,String> passwords=new HashMap<>();Map<String,Boolean> remembered=new HashMap<>();
            StringBuilder credentialErrors=new StringBuilder();
            try {
                if(legacyFile!=null)store.importLegacy(legacyFile);
                profiles=store.load();
                for(DatabaseProfile p:profiles){
                    try{remembered.put(p.id,store.rememberPassword(p));passwords.put(p.id,store.readPassword(p));}
                    catch(Exception error){credentialErrors.append(p.name).append(": ").append(errorText(error)).append('\n');}
                }
            } catch(Throwable error) { failure=error; }
            final List<DatabaseProfile> values=profiles; final Throwable error=failure;
            handler.post(()->{
                if(closed)return;
                loaded=true;
                storageLoadFailed=error!=null;
                if(error!=null) { workspaceMessage=errorText(error);error(workspaceMessage);renderTree();pendingOpenKeys.clear();finishRestoreKeys();deliverExportResult();return; }
                for(DatabaseProfile p:values){Source source=new Source(p);source.password=passwords.get(p.id);
                    String schema=consoleSession.sourceSchema(p);if(schema!=null)source.currentSchema=schema;
                    source.rememberPassword=!Boolean.FALSE.equals(remembered.get(p.id));sources.put(p.id,source);}
                if(selected()==null) selectedId=sources.isEmpty()?null:sources.keySet().iterator().next();
                if(credentialErrors.length()>0){workspaceMessage=credentialErrors.toString().trim();error(workspaceMessage);}
                renderTree();
                if(restoration!=null) { Bundle state=restoration; restoration=null; restoreState(state); }
                for(String key:new ArrayList<String>(pendingOpenKeys))openDocumentKey(key);
                pendingOpenKeys.clear();
                finishRestoreKeys();
                deliverExportResult();
            });
        });
    }
    public View sidebar() { return sidebar; }
    public boolean hasStorageLoadFailure() { return storageLoadFailed; }
    /**
     * 持久化活动上下文与最近一次 Run 的输出缓冲；恢复过程从不执行 SQL。
     * Persist live contexts and last Run buffers; restoration never executes SQL.
     */
    public String saveConsoleSession(){
        if(!loaded)return consoleSession.toJson();
        DatabaseConsoleSession snapshot=new DatabaseConsoleSession();
        for(Source source:sources.values())if(!source.disposed)snapshot.rememberSource(source.profile,source.currentSchema);
        for(Document document:documents.values())if(!document.disposed&&!document.source.disposed&&document.sqlView!=null){
            snapshot.rememberDocument(document.source.profile,document.key,document.schema);
            if(!snapshot.rememberExecution(document.source.profile,document.key,document.sqlView.lastExecutionSql))
                throw new IllegalStateException(activity.getString(R.string.database_sql_save_failed));
        }
        return snapshot.toJson();
    }
    public void restoreConsoleSession(String json){
        consoleSession=DatabaseConsoleSession.parse(json);
        for(Source source:sources.values()){
            String schema=consoleSession.sourceSchema(source.profile);if(schema!=null)source.currentSchema=schema;
        }
    }
    public void applyTheme(boolean dark) {
        this.dark=dark;
        sidebar.setBackgroundColor(color(R.color.database_workspace_bg,R.color.database_workspace_bg_dark));
        theme(sidebar);
        IconButtonStyle.applyTree(sidebar,dark);
        sidebar.findViewById(R.id.database_workspace_divider).setBackgroundColor(color(R.color.database_table_border,R.color.database_table_border_dark));
        sidebar.findViewById(R.id.database_workspace_actions_divider).setBackgroundColor(color(R.color.database_table_border,R.color.database_table_border_dark));
        ((TextView)sidebar.findViewById(R.id.database_workspace_empty)).setTextColor(color(R.color.database_workspace_muted,R.color.database_workspace_muted_dark));
        ((DatabaseTreeListView)tree).setColors(0x22000000,color(R.color.database_table_muted,R.color.database_table_muted_dark),color(R.color.database_table_cell_focus,R.color.database_table_cell_focus_dark));
        for(Document document:documents.values())document.applyTheme(dark);
        renderTree();
    }
    public void saveState(Bundle state) {
        if(restoration!=null){
            state.putString("database.workspace.selected",restoration.getString("database.workspace.selected"));
            state.remove("database.workspace.filter");
            state.putStringArrayList("database.workspace.expanded",restoration.getStringArrayList("database.workspace.expanded"));
            state.putParcelableArrayList("database.workspace.documents",restoration.getParcelableArrayList("database.workspace.documents"));
            state.putInt("database.workspace.sequence",restoration.getInt("database.workspace.sequence",consoleSequence));
            Bundle form=restoration.getBundle("database.workspace.form");if(form!=null)state.putBundle("database.workspace.form",new Bundle(form));
        }else{
            state.putString("database.workspace.selected",selectedId);
            state.remove("database.workspace.filter");
            state.putStringArrayList("database.workspace.expanded",new ArrayList<String>(expanded));
            ArrayList<Bundle> saved=new ArrayList<Bundle>();
            for(Document document:documents.values()) saved.add(document.saveState());
            state.putParcelableArrayList("database.workspace.documents",saved);
            state.putInt("database.workspace.sequence",consoleSequence);
        }
        if(connectionDialog!=null)state.putBundle("database.workspace.form",connectionDialog.saveState());
        state.remove("database.workspace.export");
        if(exportController!=null){Bundle export=exportController.saveState();if(export!=null)state.putBundle("database.workspace.export",export);}
    }
    public void restoreState(Bundle state) {
        if(state==null)return;
        // 已完成的导出不依赖配置存储与 JDBC。
        // 即使配置仍在加载、或加载失败，也要恢复它的选择器宿主。
        // A completed export is independent of profile storage and JDBC. Restore
        // its picker owner even while loading profiles, or if that load fails.
        restoreExportState(state);
        if(!loaded) { restoration=new Bundle(state);restoration.remove("database.workspace.export");return; }
        selectedId=state.getString("database.workspace.selected",selectedId);
        ArrayList<String> keys=state.getStringArrayList("database.workspace.expanded");
        expanded.clear(); if(keys!=null)expanded.addAll(keys);
        consoleSequence=state.getInt("database.workspace.sequence",consoleSequence);
        ArrayList<Bundle> saved=state.getParcelableArrayList("database.workspace.documents");
        if(saved!=null)for(Bundle value:saved) {
            String key=value.getString("key");
            if(documents.containsKey(key))continue;
            Document document=restoreDocument(value);
            if(document!=null)documents.put(key,document);
        }
        renderTree();
        restoreExpandedTree();
        Bundle form=state.getBundle("database.workspace.form");
        if(form!=null)showProperties(sources.get(form.getString("id")),form);
    }
    private void restoreExportState(Bundle state){
        Bundle export=state.getBundle("database.workspace.export");
        if(export!=null&&exportController==null){
            final DatabaseExportController[] owner=new DatabaseExportController[1];
            owner[0]=DatabaseExportController.restore(activity,dark,export,exportListener(null,null,null,false,owner));exportController=owner[0];
            if(exportController==null){workspaceMessage=activity.getString(R.string.database_export_stale);if(!exportResultPending)error(workspaceMessage);}
        }
        deliverExportResult();
    }
    public boolean onActivityResult(int requestCode,int resultCode,Intent data) {
        if(requestCode==DatabaseExportController.SAVE_EXPORT){
            if(exportController!=null)return exportController.onActivityResult(requestCode,resultCode,data);
            if(!loaded){pendingExportResult=data;pendingExportCode=resultCode;exportResultPending=true;return true;}
            workspaceMessage=activity.getString(R.string.database_export_stale);error(workspaceMessage);renderTree();return true;
        }
        if(requestCode==DatabaseConnectionDialog.IMPORT_DRIVER&&connectionDialog==null&&!loaded) {
            pendingPickerResult=data;pendingPickerCode=resultCode;pickerResultPending=true;return true;
        }
        return connectionDialog!=null&&connectionDialog.onActivityResult(requestCode,resultCode,data);
    }
    public void openDocumentKey(String key) {
        Document document=documents.get(key);
        if(document!=null) { listener.onOpenDocument(document); return; }
        if(!loaded) { if(!pendingOpenKeys.contains(key))pendingOpenKeys.add(key);return; }
        // 保存的页签键包含数据源与对象标识，绝不包含凭据。
        // Saved tab keys include source and object identity, never credentials.
        Document decoded=decodeDocument(key);
        if(decoded!=null) { documents.put(key,decoded); listener.onOpenDocument(decoded); }
    }
    public void restoreDocumentKeys(List<String> keys,Runnable restored) {
        restoreKeys=new ArrayList<String>(keys);restoreComplete=restored;
        if(loaded)finishRestoreKeys();
    }
    private void finishRestoreKeys() {
        if(restoreKeys==null)return;
        List<String> keys=restoreKeys;Runnable completion=restoreComplete;
        restoreKeys=null;restoreComplete=null;
        for(String key:keys)openDocumentKey(key);
        if(completion!=null)completion.run();
    }
    public void close() {
        if(closed)return; closed=true;
        releaseTreeExpandTouches();
        stopTreeAnimation();
        if(connectionDialog!=null)connectionDialog.close();
        if(structureDialog!=null)structureDialog.close();
        if(createTableDialog!=null)createTableDialog.close();
        if(objectPreview!=null)objectPreview.dismiss();objectIntent++;
        if(deletionPasswordDialog!=null)deletionPasswordDialog.dismiss();
        if(exportController!=null)exportController.close(activity.isChangingConfigurations());
        for(Document document:new ArrayList<Document>(documents.values()))document.close();
        documents.clear();
        for(Source source:sources.values())source.close();
        sources.clear();storageWorker.shutdownNow();cancelWorker.shutdown();handler.removeCallbacksAndMessages(null);
    }
    public boolean hasPendingChanges() {
        for(Document document:documents.values())if(document.hasPendingChanges())return true;
        return false;
    }
    /**
     * 只有空闲且已完整加载的工作区才可在替换工程目录前被分离。
     * Only an idle, fully loaded workspace can be detached before replacing its project directory.
     */
    public boolean canReplaceProject() {
        if(closed||!loaded||restoringDocuments||hasPendingChanges()||connectionDialog!=null
                ||structureDialog!=null||createTableDialog!=null||exportController!=null||objectPreview!=null||deletionPasswordDialog!=null)return false;
        for(Source source:sources.values())if(source.busy())return false;
        return true;
    }
    public void requestCloseAll(Runnable approved) {
        confirmNext(new ArrayList<Document>(documents.values()),0,approved);
    }
    private final class Source {
        DatabaseProfile profile;
        String password,currentSchema;
        boolean rememberPassword=true;
        final DatabaseDriverManager drivers=new DatabaseDriverManager(activity);
        final ExecutorService worker=Executors.newSingleThreadExecutor();
        final DatabaseEngine engine;
        DatabaseEngine.ConnectionInfo info;
        final List<String> schemas=new ArrayList<String>();
        final Map<String,List<DatabaseEngine.Table>> tables=new HashMap<String,List<DatabaseEngine.Table>>();
        final Map<String,List<DatabaseEngine.Column>> columns=new HashMap<String,List<DatabaseEngine.Column>>();
        final Map<String,DatabaseTableStructure> structures=new HashMap<String,DatabaseTableStructure>();
        final Set<String> staleSchemas=new HashSet<String>();
        final Map<String,Long> pendingTreeReads=new HashMap<String,Long>();
        int generation,documentsBusy,readIntentRevision,treeRefreshRevision;
        volatile int activityRevision;
        final Set<Object> documentTasks=new HashSet<Object>();
        boolean busy,cancelling,cancelFinished,disposed;
        Runnable completion;
        SourceTicket ticket;
        String message="",treeRefreshFailure="";
        Source(DatabaseProfile profile) {
            this.profile=profile;
            currentSchema=profile.database;
            engine=new DatabaseEngine(drivers,message->sourceProgress(this,message));
        }
        boolean busy() { return busy||documentsBusy>0; }
        void close() {
            if(disposed)return;disposed=true;generation++;activityRevision++;busy=false;documentsBusy=0;documentTasks.clear();pendingTreeReads.clear();ticket=null;completion=null;password=null;worker.shutdownNow();
            cancelWorker.execute(()->{engine.cancel();drivers.cancel();engine.close();});
        }
    }
    private void sourceProgress(Source source,String message) {
        final int token=source.generation,revision=source.activityRevision;
        handler.post(()->{
            if(!closed&&!source.disposed&&token==source.generation&&revision==source.activityRevision
                    &&source.busy()&&!source.cancelling){source.message=message;renderTree();}
        });
    }
    private void documentBusy(Source source,Object owner,boolean busy) {
        boolean changed=busy?source.documentTasks.add(owner):source.documentTasks.remove(owner);
        if(!changed)return;
        source.documentsBusy=source.documentTasks.size();source.activityRevision++;
        source.message="";workspaceMessage="";renderTree();
    }
    private void renderStatus() {
        if(closed)return;
        if(!loaded){status.setText(R.string.database_loading);return;}
        Source source=selected();
        if(source==null||source.disposed){status.setText(sources.isEmpty()?R.string.database_workspace_empty:R.string.database_ready);return;}
        if(source.busy()){
            status.setText(source.cancelling?R.string.database_cancelling:R.string.database_loading);return;
        }
        if(source.info!=null&&source.engine.isConnected())
            status.setText(activity.getString(R.string.database_workspace_connected,source.profile.name,source.info.productName,source.info.productVersion));
        else status.setText(R.string.database_ready);
    }
    private <T> void run(Source source,Task<T> task,Completion<T> accept) {
        run(source,task,accept,null);
    }
    private <T> void run(Source source,Task<T> task,Completion<T> accept,Completion<Throwable> reject) {
        run(source,task,accept,reject,true);
    }
    private <T> void run(Source source,Task<T> task,Completion<T> accept,Completion<Throwable> reject,boolean showTreeProgress) {
        if(closed||source.disposed)return;
        if(source.busy()) { renderTree();
            if(reject!=null)reject.accept(new IllegalStateException(activity.getString(R.string.database_workspace_busy)));return; }
        source.busy=true;source.cancelling=false;source.cancelFinished=false;source.completion=null;source.activityRevision++;workspaceMessage="";
        source.message=activity.getString(R.string.database_loading);final int token=++source.generation;
        final SourceTicket current=new SourceTicket();current.showTreeProgress=showTreeProgress;source.ticket=current;
        renderTree();
        try{source.worker.execute(()->{
            T value=null;Throwable failure=null;
            try{
                synchronized(current){if(current.cancelled)throw new java.sql.SQLException(activity.getString(R.string.database_cancelled));current.started=true;current.thread=Thread.currentThread();}
                value=task.run();
            }catch(Throwable error){failure=error;}
            finally{synchronized(current){current.started=false;current.thread=null;if(current.cancelled)Thread.interrupted();}}
            final T result=value;final Throwable error=failure;
            handler.post(()->{
                if(closed||source.disposed||token!=source.generation)return;
                Runnable finish=()->{
                    if(closed||source.disposed||token!=source.generation)return;
                    source.busy=false;source.activityRevision++;
                    source.ticket=null;
                    boolean cancelled=source.cancelling;source.cancelFinished=false;source.completion=null;
                    Throwable completionError=error!=null?error:cancelled?new java.util.concurrent.CancellationException(activity.getString(R.string.database_cancelled)):null;
                    try{if(completionError!=null) {
                        connectionFailed(source,completionError);
                        source.message=cancelled?activity.getString(R.string.database_cancelled):errorText(completionError);
                        if(reject!=null)reject.accept(completionError);
                        else if(!cancelled)error(errorText(completionError));
                    } else {source.message="";accept.accept(result);}
                    }finally{if(token==source.generation)source.cancelling=false;renderTree();}
                };
                if(source.cancelling&&!source.cancelFinished)source.completion=finish;else finish.run();
            });
        });}catch(java.util.concurrent.RejectedExecutionException error){
            source.busy=false;source.ticket=null;source.activityRevision++;source.message=errorText(error);
            try{if(reject!=null)reject.accept(error);else error(errorText(error));}finally{renderTree();}
        }
    }
    private void cancel(Source source) {
        if(source==null||!source.busy||source.ticket==null||source.cancelling)return;
        source.readIntentRevision++;source.pendingTreeReads.clear();
        source.cancelling=true;source.cancelFinished=false;final int token=source.generation;
        final SourceTicket current=source.ticket;
        if(current!=null)synchronized(current){current.cancelled=true;}
        renderTree();
        cancelWorker.execute(()->{
            try{
                if(current!=null)synchronized(current){if(current.started){if(current.thread!=null)current.thread.interrupt();source.engine.cancel();source.drivers.cancel();}}
            }finally{handler.post(()->{
                if(closed||source.disposed||source.generation!=token)return;
                source.cancelFinished=true;Runnable pending=source.completion;source.completion=null;if(pending!=null)pending.run();
            });}
        });
    }
    private static final class SourceTicket {boolean started,cancelled,showTreeProgress=true;Thread thread;}
    private Source selected(){return sources.get(selectedId);}
    private void connectionFailed(Source source,Throwable failure) {
        // 失败的凭据仍可用于重试，或在连接设置中编辑。
        // Failed credentials remain available for retry or editing in connection settings.
        if(!source.engine.isConnected())source.info=null;
    }
    private void ensureConnected(Source source,Runnable ready) {
        ensureConnected(source,ready,null);
    }
    private void ensureConnected(Source source,Runnable ready,Runnable unavailable) {
        if(source==null||source.disposed||closed){if(unavailable!=null)unavailable.run();return;}
        if(source.busy){renderTree();if(unavailable!=null)unavailable.run();return;}
        if(source.engine.isConnected()||source.engine.hasReconnectSettings()){ready.run();return;}
        if(source.busy()){renderTree();if(unavailable!=null)unavailable.run();return;}
        if(source.password!=null){connect(source,ready,true,unavailable);return;}
        promptPassword(source,ready,unavailable);
    }
    private void promptPassword(Source source,Runnable ready){
        promptPassword(source,ready,null);
    }
    private void promptPassword(Source source,Runnable ready,Runnable unavailable){
        if(source==null||closed||source.disposed){if(unavailable!=null)unavailable.run();return;}
        final boolean[] submitted={false};
        EditText input=new EditText(context());input.setSingleLine(true);input.setSaveEnabled(false);input.setTextSize(12);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setHint(R.string.database_password);input.setPadding(dp(8),dp(4),dp(8),dp(4));
        LinearLayout form=new LinearLayout(context());form.setOrientation(LinearLayout.VERTICAL);form.setPadding(dp(12),dp(4),dp(12),dp(4));form.addView(input);
        AppDialogs.builder(activity,dark).setTitle(activity.getString(R.string.database_password_title,source.profile.name))
            .setView(form).setNegativeButton(R.string.database_cancel,null)
            .setOnDismissListener(dialog->{if(!submitted[0]){submitted[0]=true;if(unavailable!=null)unavailable.run();}})
            .setPositiveButton(R.string.database_connect,(dialog,which)->{
                if(submitted[0])return;submitted[0]=true;
                if(closed||source.disposed||source.busy()||unavailable!=null&&sources.get(source.profile.id)!=source){if(unavailable!=null)unavailable.run();return;}
                final long expansion=treeExpansionRevision(source.profile.id);
                final boolean previousRemember=source.rememberPassword;
                source.password=input.getText().toString();source.rememberPassword=true;
                source.busy=true;source.message="";workspaceMessage="";lockSourceDocuments(source,true);renderTree();
                final DatabaseProfile profile=source.profile;final String password=source.password;
                try{storageWorker.execute(()->{
                    Throwable failure=null;try{store.upsert(profile,password,true);}catch(Throwable error){failure=error;}
                    final Throwable error=failure;handler.post(()->{
                        if(closed||source.disposed||unavailable!=null&&sources.get(profile.id)!=source){source.busy=false;lockSourceDocuments(source,false);if(unavailable!=null)unavailable.run();return;}
                        source.busy=false;lockSourceDocuments(source,false);renderTree();
                        if(error!=null){source.rememberPassword=previousRemember;source.message=errorText(error);renderTree();
                            error(activity.getString(R.string.database_password_settings_unchanged)+"\n"+errorText(error));}
                        connect(source,ready,treeExpansionRevision(source.profile.id)==expansion,unavailable);
                    });
                });}catch(java.util.concurrent.RejectedExecutionException error){
                    source.busy=false;source.rememberPassword=previousRemember;lockSourceDocuments(source,false);source.message=errorText(error);renderTree();
                    try{error(activity.getString(R.string.database_password_settings_unchanged)+"\n"+errorText(error));}finally{if(unavailable!=null)unavailable.run();}
                }
            }).show();
    }
    private void connect(Source source,Runnable ready) {
        connect(source,ready,true);
    }
    private void connect(Source source,Runnable ready,boolean expandOnSuccess) {
        connect(source,ready,expandOnSuccess,null);
    }
    private void connect(Source source,Runnable ready,boolean expandOnSuccess,Runnable unavailable) {
        if(source==null||closed||source.disposed){if(unavailable!=null)unavailable.run();return;}
        final String key=source.profile.id;final long revision=treeExpansionRevision(key);
        final int intent=source.readIntentRevision,refresh=source.treeRefreshRevision;
        run(source,()->source.engine.connect(source.profile,source.password),info->{
            if(sources.get(key)!=source){if(unavailable!=null)unavailable.run();return;}
            source.info=info;if(expandOnSuccess&&source.readIntentRevision==intent&&source.treeRefreshRevision==refresh&&treeExpansionRevision(key)==revision&&expanded.add(key))treeRequestedBranch=key;
            source.message=activity.getString(R.string.database_workspace_connected,source.profile.name,info.productName,info.productVersion);renderTree();
            if(source.readIntentRevision!=intent||source.treeRefreshRevision!=refresh){if(unavailable!=null)unavailable.run();return;}
            ready.run();
            if(expandOnSuccess&&source.readIntentRevision==intent&&source.treeRefreshRevision==refresh&&treeExpansionRevision(key)==revision)restoreExpandedSource(source);
        },failure->{
            source.pendingTreeReads.clear();
            try{if(sources.get(key)==source&&!source.cancelling&&!(failure instanceof java.util.concurrent.CancellationException))error(errorText(failure));}
            finally{if(unavailable!=null)unavailable.run();}
        });
    }
    private void loadSchemas(Source source) {
        if(closed||source.disposed)return;
        if(source.busy()){renderTree();return;}
        final int refresh=++source.treeRefreshRevision;
        source.pendingTreeReads.clear();
        source.treeRefreshFailure="";
        run(source,()->source.engine.schemas(),values->{
            if(source.treeRefreshRevision!=refresh)return;
            source.schemas.clear();source.schemas.addAll(values);
            source.staleSchemas.clear();source.staleSchemas.addAll(values);
            source.columns.clear();
            for(String schema:new ArrayList<>(source.tables.keySet()))if(!values.contains(schema)||!expanded.contains(schemaKey(source,schema))){
                for(DatabaseEngine.Table table:source.tables.remove(schema)){
                    source.columns.remove(tableKey(source,table));source.structures.remove(tableKey(source,table));
                }
            }
            // 在替换结果到达前保留可见快照，
            // 包括用于让被过滤的架构行保持可见的表名。
            // Keep visible snapshots until their replacement arrives, including
            // the table names needed to keep a filtered schema row visible.
            renderTree();
            restoreExpandedTables(source);
        });
    }
    private void restoreExpandedTree(){
        for(Source source:sources.values())restoreExpandedSource(source);
    }
    private void restoreExpandedSource(Source source){
        if(!expanded.contains(source.profile.id)
                ||!source.engine.isConnected()&&!source.engine.hasReconnectSettings()&&source.password==null)return;
        requestTreeRead(new Row(source,source.profile.name,source.profile.id,null,null,0,0,true),()->{
            if(source.schemas.isEmpty())loadSchemas(source);else restoreExpandedTables(source);
        },true);
    }
    private void restoreExpandedTables(Source source){
        if(!expanded.contains(source.profile.id))return;
        for(String schema:source.schemas){
            String key=schemaKey(source,schema);
            if(expanded.contains(key)&&(source.staleSchemas.contains(schema)||!source.tables.containsKey(schema)))
                requestTreeRead(new Row(source,schema,key,schema,null,1,1,true),()->{
                    if(source.staleSchemas.contains(schema)||!source.tables.containsKey(schema))loadTables(source,schema,false);
                },true);
            else if(expanded.contains(key))restoreExpandedStructures(source,schema);
        }
    }
    private void restoreExpandedStructures(Source source,String schema){
        if(!expanded.contains(source.profile.id)||!expanded.contains(schemaKey(source,schema))||!expanded.contains(groupKey(source,schema)))return;
        List<DatabaseEngine.Table> tables=source.tables.get(schema);if(tables==null)return;
        for(DatabaseEngine.Table table:tables){
            String key=tableKey(source,table);
            if(expanded.contains(key)&&"TABLE".equalsIgnoreCase(table.type)&&!source.structures.containsKey(key))
                requestTreeRead(new Row(source,table.name,key,schema,table,3,3,true),()->{
                    if(!source.structures.containsKey(key))loadTableStructure(source,table,true);
                },true);
        }
    }
    private void loadTables(Source source,String schema) {
        loadTables(source,schema,true);
    }
    private void loadTables(Source source,String schema,boolean expand) {
        if(closed||source.disposed||source.busy()){renderTree();return;}
        final String key=schemaKey(source,schema),group=groupKey(source,schema);
        // 新的一次读取拥有新的分支修订号，开关未变化的刷新也一样。
        // A new read owns a fresh branch revision, including a refresh without a toggle.
        final long revision=treeExpansionRevision(key)+1,groupRevision=treeExpansionRevision(group);
        treeExpansionRevisions.put(key,revision);
        final long sourceExpansion=treeExpansionRevision(source.profile.id);
        final int intent=source.readIntentRevision,refresh=source.treeRefreshRevision;
        source.pendingTreeReads.put(key,revision);
        // 加载指示由该节点负责；为串行化继续持有数据源的忙锁。
        // This node owns the loading indicator; keep the source busy lock for serialization.
        run(source,()->source.engine.tables(schema),values->{
            try{
            if(!treeReadCurrent(source,key,revision,intent,refresh))return;
            for(DatabaseEngine.Table previous:source.tables.containsKey(schema)?source.tables.get(schema):java.util.Collections.<DatabaseEngine.Table>emptyList())
                source.structures.remove(tableKey(source,previous));
            source.tables.put(schema,values);
            source.staleSchemas.remove(schema);
            if(expand&&treeExpansionRevision(source.profile.id)==sourceExpansion&&treeRows.enabled(key)){
                if(expanded.add(key))treeRequestedBranch=key;
                if(treeExpansionRevision(group)==groupRevision)expanded.add(group);
            }
            if(!expand)source.message=source.treeRefreshFailure;
            renderTree();
            restoreExpandedStructures(source,schema);
            }finally{finishTreeRead(source,key,revision,intent,refresh);}
        },error->{
            try{
            if(!treeReadCurrent(source,key,revision,intent,refresh))return;
            if(source.cancelling||error instanceof java.util.concurrent.CancellationException)return;
            if(!expand&&source.treeRefreshRevision==refresh){source.treeRefreshFailure=errorText(error);source.message=source.treeRefreshFailure;}
            error(errorText(error));
            }finally{finishTreeRead(source,key,revision,intent,refresh);}
        },false);
    }
    private void loadTableStructure(Source source,DatabaseEngine.Table table) {
        loadTableStructure(source,table,false);
    }
    private void loadTableStructure(Source source,DatabaseEngine.Table table,boolean restoring) {
        if(closed||source.disposed||source.busy()){renderTree();return;}
        // 即使该表仍处于展开状态，也要让延迟的读取失效。
        // Supersede delayed reads even when this table stayed expanded.
        final String key=tableKey(source,table);final long revision=treeExpansionRevision(key)+1;
        treeExpansionRevisions.put(key,revision);
        final long sourceExpansion=treeExpansionRevision(source.profile.id),schemaExpansion=treeExpansionRevision(schemaKey(source,owner(table))),groupExpansion=treeExpansionRevision(groupKey(source,owner(table)));
        final int intent=source.readIntentRevision,refresh=source.treeRefreshRevision;
        source.pendingTreeReads.put(key,revision);
        // 加载指示由该节点负责；为串行化继续持有数据源的忙锁。
        // This node owns the loading indicator; keep the source busy lock for serialization.
        run(source,()->source.engine.tableStructure(table),value->{
            try{
            if(!treeReadCurrent(source,key,revision,intent,refresh))return;
            source.structures.put(key,value);
            if(treeExpansionRevision(source.profile.id)==sourceExpansion&&treeExpansionRevision(schemaKey(source,owner(table)))==schemaExpansion
                    &&treeExpansionRevision(groupKey(source,owner(table)))==groupExpansion&&treeRows.enabled(key)&&expanded.add(key))treeRequestedBranch=key;
            if(restoring)source.message=source.treeRefreshFailure;renderTree();
            }finally{finishTreeRead(source,key,revision,intent,refresh);}
        },error->{
            try{
            if(!treeReadCurrent(source,key,revision,intent,refresh))return;
            if(source.cancelling||error instanceof java.util.concurrent.CancellationException)return;
            if(restoring&&source.treeRefreshRevision==refresh){source.treeRefreshFailure=errorText(error);source.message=source.treeRefreshFailure;}
            error(errorText(error));
            }finally{finishTreeRead(source,key,revision,intent,refresh);}
        },false);
    }
    private boolean sourceConnectionChanged(Source source,DatabaseProfile profile,String password) {
        DatabaseProfile previous=source.profile;
        return previous.type!=profile.type||!previous.driverVersion.equals(profile.driverVersion)
            ||!previous.host.equals(profile.host)||previous.port!=profile.port||!previous.database.equals(profile.database)
            ||!previous.user.equals(profile.user)||previous.tls!=profile.tls
            ||!(source.password==null?"":source.password).equals(password==null?"":password);
    }
    private void showProperties(Source source,Bundle draft) {
        if(connectionDialog!=null||closed)return;
        if(source!=null&&source.busy()){renderTree();return;}
        connectionDialog=new DatabaseConnectionDialog(activity,dark,source==null?null:source.profile,source==null?null:source.password,true,draft,
            new DatabaseConnectionDialog.Listener(){
                public void onDismiss(){connectionDialog=null;}
                public void onSave(DatabaseProfile profile,String password,boolean rememberPassword,DatabaseConnectionDialog.SaveCallback callback){
                    final boolean connectionChanged=source!=null&&sourceConnectionChanged(source,profile,password);
                    Runnable save=()->{
                        if(source!=null&&(source.disposed||sources.get(source.profile.id)!=source||source.busy())){callback.complete(new IllegalStateException(activity.getString(R.string.database_workspace_busy)));return;}
                        final boolean reopen=source!=null&&expanded.contains(source.profile.id);
                        workspaceMessage="";
                        if(source!=null){source.busy=true;if(connectionChanged){source.message="";lockSourceDocuments(source,true);}}
                        renderTree();storageWorker.execute(()->{
                        Throwable failure=null;try{store.upsert(profile,password,true);}catch(Throwable error){failure=error;}
                        final Throwable error=failure;handler.post(()->{
                            if(closed)return;
                            if(source!=null&&(source.disposed||sources.get(profile.id)!=source)){source.busy=false;if(connectionChanged)lockSourceDocuments(source,false);callback.complete(new IllegalStateException(activity.getString(R.string.database_workspace_busy)));return;}
                            if(error!=null){if(source!=null){source.busy=false;if(connectionChanged){source.message=errorText(error);lockSourceDocuments(source,false);}}else workspaceMessage=errorText(error);renderTree();callback.complete(error);return;}
                            Source existing=sources.get(profile.id);
                            final boolean reconnect=existing!=null&&connectionChanged;
                            if(existing==null){existing=new Source(profile);sources.put(profile.id,existing);}
                            else {
                                String previousName=existing.profile.name;
                                if(reconnect){resetSourceConnection(existing);existing.currentSchema=profile.database;}
                                existing.profile=profile;
                                if(!previousName.equals(profile.name))updateSourceDocumentNames(existing,previousName);
                            }
                            existing.busy=false;if(reconnect)existing.message=activity.getString(R.string.database_workspace_reconnect);existing.password=password;existing.rememberPassword=true;selectedId=profile.id;if(connectionChanged)lockSourceDocuments(existing,false);renderTree();callback.complete(null);
                            if(reconnect&&!closed&&!existing.disposed&&sources.get(profile.id)==existing)connect(existing,()->{},reopen);
                        });
                    });};
                    // 重命名会保留本地编辑；重新连接前必须先处理掉这些表编辑。
                    // Renaming preserves local edits; reconnecting requires those table edits to be
                    // resolved first.
                    if(connectionChanged)for(Document document:documents.values())if(document.source==source&&document.table!=null&&document.hasPendingChanges()) {
                        callback.complete(new IllegalStateException(activity.getString(R.string.database_workspace_submit_first)));return;
                    }
                    save.run();
                }
            });
        connectionDialog.show();
        if(pickerResultPending) {
            pickerResultPending=false;Intent data=pendingPickerResult;pendingPickerResult=null;
            connectionDialog.onActivityResult(DatabaseConnectionDialog.IMPORT_DRIVER,pendingPickerCode,data);
        }
    }
    private void confirmChanges(Source source,Runnable approved) {
        List<Document> pending=new ArrayList<Document>();
        for(Document document:documents.values())if(document.source==source)pending.add(document);
        confirmNext(pending,0,approved);
    }
    private void confirmNext(List<Document> pending,int index,Runnable approved) {
        if(index>=pending.size()){approved.run();return;}
        pending.get(index).requestClose(()->confirmNext(pending,index+1,approved));
    }
    private void sourceMenu(View anchor,Source source) {
        if(source==null)return;
        ThemePopupMenu menu=new ThemePopupMenu(activity,dark).widthDp(210);
        if(!source.engine.isConnected())menu.add(R.string.database_connect,()->ensureConnected(source,()->loadSchemas(source)),!source.busy());
        menu.add(R.string.database_workspace_console,()->openConsole(source,source.currentSchema),!source.busy())
            .add(R.string.database_refresh,()->ensureConnected(source,()->loadSchemas(source)),!source.busy())
            .add(R.string.database_workspace_properties,()->showProperties(source,null),!source.busy())
            .add(R.string.database_workspace_delete_source,()->deleteSource(source),!source.busy()).show(anchor,true);
    }
    private void disconnectSource(Source source) {
        if(closed||source.disposed||source.busy())return;
        source.busy=true;resetSourceConnection(source);closeSourceDocuments(source);
        source.busy=false;source.message="";renderTree();
    }
    private void resetSourceConnection(Source source) {
        source.generation++;source.activityRevision++;source.readIntentRevision++;source.treeRefreshRevision++;source.pendingTreeReads.clear();
        source.engine.disconnect();source.info=null;
        String key=source.profile.id;
        expanded.remove(key);treeExpansionRevisions.put(key,treeExpansionRevision(key)+1);treeRequestedBranch=key;
        if(key.equals(selectedId))selectedTreeKey=key;
        source.schemas.clear();source.tables.clear();source.columns.clear();source.structures.clear();source.staleSchemas.clear();source.treeRefreshFailure="";
        invalidateSourceDocumentConnections(source);
    }
    private void invalidateSourceDocumentConnections(Source source) {
        for(Document document:documents.values())if(document.source==source){
            document.cancelPendingDataLoad();
            if(document.tableView!=null)document.tableView.invalidateStructure();
            if(document.sqlView!=null){
                SqlDocument sql=document.sqlView;
                sql.schemaRequest++;sql.choosingSchema=false;
                if(sql.schemaDialog!=null){sql.schemaDialog.dismiss();sql.schemaDialog=null;}
                sql.invalidateMetadata();handler.removeCallbacks(sql.metadataReload);
            }
        }
    }
    private void updateSourceDocumentNames(Source source,String previousName) {
        String suffix=" ["+previousName+"]";
        for(Document document:documents.values())if(document.source==source){
            if(document.title!=null&&document.title.endsWith(suffix))document.title=document.title.substring(0,document.title.length()-suffix.length())+" ["+source.profile.name+"]";
            if(document.tableView!=null)document.tableView.setSourceName(source.profile.name);
            if(document.sqlView!=null)document.sqlView.console.setContext(source.profile.name,document.sqlView.schema);
            listener.onDocumentChanged(document);
        }
    }
    private void deleteSource(Source source) {
        confirmChanges(source,()->AppDialogs.builder(activity,dark).setTitle(R.string.database_workspace_delete_source)
            .setMessage(activity.getString(R.string.database_delete_confirm,source.profile.name)).setNegativeButton(R.string.database_cancel,null)
            .setPositiveButton(R.string.database_workspace_delete_source,(d,w)->{
                source.busy=true;source.message="";workspaceMessage="";lockSourceDocuments(source,true);renderTree();
                storageWorker.execute(()->{
                Throwable failure=null;try{store.remove(source.profile.id);}catch(Throwable error){failure=error;}
                final Throwable error=failure;handler.post(()->{
                    if(closed)return;if(error!=null){source.busy=false;source.message=errorText(error);lockSourceDocuments(source,false);error(errorText(error));renderTree();return;}
                    source.busy=true;closeSourceDocuments(source);source.close();sources.remove(source.profile.id);
                    if(source.profile.id.equals(selectedId))selectedId=sources.isEmpty()?null:sources.keySet().iterator().next();renderTree();
                });
            });}).show());
    }
    private void closeSourceDocuments(Source source) {
        for(Document document:new ArrayList<Document>(documents.values()))if(document.source==source)listener.onCloseDocument(document);
    }
    private void lockSourceDocuments(Source source,boolean locked) {
        for(Document document:documents.values())if(document.source==source)document.setStorageBlocked(locked);
    }
    private boolean pendingTableData(Source source){
        for(Document document:documents.values())
            if(document.source==source&&document.table!=null&&document.hasPendingChanges())return true;
        return false;
    }
    private void showStructure(Source source,DatabaseEngine.Table table){
        showStructure(source,table,DatabaseStructureDialog.Section.COLUMNS,null);
    }
    private void showStructure(Source source,DatabaseEngine.Table table,DatabaseStructureDialog.Section section,String name){
        if(closed||source.disposed||!"TABLE".equalsIgnoreCase(table.type)||structureDialog!=null)return;
        if(source.busy()){renderTree();return;}
        if(pendingTableData(source)){error(activity.getString(R.string.database_structure_pending_data));return;}
        final DatabaseProfile profile=source.profile;final int readIntent=source.readIntentRevision;
        ensureConnected(source,()->{
            if(closed||source.disposed||source.profile!=profile||source.readIntentRevision!=readIntent||structureDialog!=null)return;
            final DatabaseStructureDialog[] owner=new DatabaseStructureDialog[1];
            owner[0]=new DatabaseStructureDialog(activity,dark,table.name,new DatabaseStructureDialog.Listener(){
                public void onDismiss(){
                    if(structureDialog!=owner[0])return;
                    structureDialog=null;
                    if(deletionPasswordDialog!=null)deletionPasswordDialog.dismiss();
                }
                public void load(DatabaseStructureDialog.Callback callback){
                    run(source,()->source.engine.tableStructure(table),value->{source.structures.put(tableKey(source,table),value);renderTree();callback.complete(value,null);},failure->callback.complete(null,failure),false);
                }
                public void apply(DatabaseTableStructure.Plan plan,DatabaseStructureDialog.Callback callback){
                    applyStructure(source,profile,readIntent,owner[0],table,plan,callback);
                }
            });structureDialog=owner[0];structureDialog.selectObject(section,name);structureDialog.show();
        });
    }
    private boolean structureOwnerCurrent(Source source,DatabaseProfile profile,int readIntent,DatabaseStructureDialog owner){
        return !closed&&!source.disposed&&!activity.isFinishing()&&!activity.isDestroyed()
                &&source.profile==profile&&source.readIntentRevision==readIntent&&structureDialog==owner;
    }
    private Throwable structureApplyFailure(Source source,DatabaseProfile profile,int readIntent,DatabaseStructureDialog owner){
        int message=!structureOwnerCurrent(source,profile,readIntent,owner)?R.string.database_deletion_stale
                :source.busy()?R.string.database_workspace_busy:pendingTableData(source)?R.string.database_structure_pending_data:0;
        return message==0?null:new DatabaseEngine.StructureChangeFailure(new IllegalStateException(activity.getString(message)),false);
    }
    private void applyStructure(Source source,DatabaseProfile profile,int readIntent,DatabaseStructureDialog owner,
            DatabaseEngine.Table table,DatabaseTableStructure.Plan plan,DatabaseStructureDialog.Callback callback){
        Throwable blocked=structureApplyFailure(source,profile,readIntent,owner);
        if(blocked!=null){callback.complete(null,blocked);return;}
        if(deletionPasswordDialog!=null){callback.complete(null,new DatabaseStructureDialog.ApplyCancelled());return;}
        Runnable execute=()->{
            Throwable failure=structureApplyFailure(source,profile,readIntent,owner);
            if(failure!=null){callback.complete(null,failure);return;}
            lockSourceDocuments(source,true);
            run(source,()->source.engine.applyTableStructure(plan),value->{
                lockSourceDocuments(source,false);structureChanged(source,table);source.structures.put(tableKey(source,table),value);renderTree();callback.complete(value,null);
            },error->{
                lockSourceDocuments(source,false);
                if(DatabaseEngine.structureRequiresRecheck(error))structureFailed(source,table);
                callback.complete(null,error);
            });
        };
        if(plan.hasDeletions())verifyStructureDeletion(source,profile,readIntent,owner,table.name,callback,execute);
        else execute.run();
    }
    private void verifyStructureDeletion(Source source,DatabaseProfile profile,int readIntent,DatabaseStructureDialog parent,
            String target,DatabaseStructureDialog.Callback completion,Runnable approved){
        final DatabaseDeletionPasswordDialog[] owner=new DatabaseDeletionPasswordDialog[1];
        final boolean[] authenticated={false};
        owner[0]=new DatabaseDeletionPasswordDialog(activity,dark,profile.name,target,new DatabaseDeletionPasswordDialog.Listener(){
            public void onDismiss(){
                if(deletionPasswordDialog!=owner[0])return;
                deletionPasswordDialog=null;
                if(!authenticated[0])completion.complete(null,new DatabaseStructureDialog.ApplyCancelled());
            }
            public void verify(String password,DatabaseDeletionPasswordDialog.Callback callback){
                if(deletionPasswordDialog!=owner[0]||!structureOwnerCurrent(source,profile,readIntent,parent)){
                    owner[0].dismiss();return;
                }
                Throwable blocked=structureApplyFailure(source,profile,readIntent,parent);
                if(blocked!=null){callback.complete(blocked);return;}
                run(source,()->{source.engine.verifyPassword(profile,password);return true;},ignored->{
                    if(deletionPasswordDialog!=owner[0])return;
                    if(!structureOwnerCurrent(source,profile,readIntent,parent)){owner[0].dismiss();return;}
                    Throwable failure=structureApplyFailure(source,profile,readIntent,parent);
                    if(failure!=null){callback.complete(failure);return;}
                    authenticated[0]=true;callback.complete(null);approved.run();
                },failure->{if(deletionPasswordDialog==owner[0])callback.complete(failure);},false);
            }
        });
        deletionPasswordDialog=owner[0];owner[0].show();
    }
    private void structureChanged(Source source,DatabaseEngine.Table table){
        source.columns.remove(tableKey(source,table));source.structures.remove(tableKey(source,table));renderTree();
        for(Document document:new ArrayList<Document>(documents.values())){
            if(document.source==source&&document.sqlView!=null)document.sqlView.invalidateMetadata();
            if(document.source==source&&document.table!=null&&document.key.equals(tableKey(source,table))) {
                document.reset();document.activate();
            }
        }
    }
    private void structureFailed(Source source,DatabaseEngine.Table table){
        source.columns.remove(tableKey(source,table));source.structures.remove(tableKey(source,table));
        for(Document document:new ArrayList<Document>(documents.values())){
            if(document.source==source&&document.sqlView!=null)document.sqlView.invalidateMetadata();
            if(document.source==source&&document.tableView!=null&&document.key.equals(tableKey(source,table)))
                document.tableView.invalidateStructure();
        }
        // 可见页保持不动，只有显式刷新才会重新读取表数据。
        // The visible page stays in place. Only an explicit refresh reads table data again.
        renderTree();
    }
    private void showCreateTable(Source source,String schema){
        if(closed||source.disposed||createTableDialog!=null||schema==null||schema.isEmpty())return;
        if(source.busy()){renderTree();return;}
        if(pendingTableData(source)){error(activity.getString(R.string.database_structure_pending_data));return;}
        final DatabaseProfile profile=source.profile;final int intent=source.readIntentRevision;
        ensureConnected(source,()->{
            if(closed||source.disposed||source.profile!=profile||source.readIntentRevision!=intent||createTableDialog!=null)return;
            if(objectPreview!=null)objectPreview.dismiss();objectIntent++;
            createTableDialog=new DatabaseCreateTableDialog(activity,dark,schema,new DatabaseCreateTableDialog.Listener(){
                public void onDismiss(){createTableDialog=null;}
                public void create(DatabaseTableDefinition definition,DatabaseCreateTableDialog.Callback callback){
                    if(closed||source.disposed||source.profile!=profile||source.readIntentRevision!=intent){callback.complete(null,new IllegalStateException(activity.getString(R.string.database_export_stale)));return;}
                    if(source.busy()||pendingTableData(source)){callback.complete(null,new IllegalStateException(activity.getString(source.busy()?R.string.database_workspace_busy:R.string.database_structure_pending_data)));return;}
                    lockSourceDocuments(source,true);
                    run(source,()->source.engine.createTable(definition),table->{
                        lockSourceDocuments(source,false);invalidateObjectList(source,schema);callback.complete(table,null);
                        run(source,()->source.engine.tables(schema),tables->{source.tables.put(schema,tables);expanded.add(schemaKey(source,schema));expanded.add(groupKey(source,schema));renderTree();openTable(source,table);},failure->{if(!source.cancelling)error(errorText(failure));});
                    },failure->{lockSourceDocuments(source,false);invalidateObjectList(source,schema);callback.complete(null,failure);});
                }
            });createTableDialog.show();
        });
    }
    private void showDropTable(Source source,DatabaseEngine.Table table){
        if(closed||source.disposed||source.busy()||!"TABLE".equalsIgnoreCase(table.type))return;
        if(pendingTableData(source)){error(activity.getString(R.string.database_structure_pending_data));return;}
        final int intent=++objectIntent,readIntent=source.readIntentRevision;final DatabaseProfile profile=source.profile;
        String title=activity.getString(R.string.database_table_drop_title,qualified(table));
        showDeletionPreview(title,"DROP TABLE "+qualified(table)+";",activity.getString(R.string.database_table_drop_notice),activity.getString(R.string.database_table_drop_execute),execution->{
            if(!deletionReady(source,profile,readIntent,intent,execution))return;
            verifyDeletion(source,profile,readIntent,intent,title,execution,()->{
                if(!deletionReady(source,profile,readIntent,intent,execution))return;
                run(source,()->source.engine.tableStructure(table),snapshot->{
                    if(!deletionReady(source,profile,readIntent,intent,execution))return;
                    lockSourceDocuments(source,true);
                    run(source,()->{source.engine.dropTable(snapshot);return true;},ignored->{
                        lockSourceDocuments(source,false);execution.succeed();
                        for(Document document:new ArrayList<Document>(documents.values()))if(document.source==source&&document.table!=null&&document.key.equals(tableKey(source,table)))listener.onCloseDocument(document);
                        invalidateObjectList(source,owner(table));source.message=activity.getString(R.string.database_table_dropped);loadTables(source,owner(table));
                    },failure->{
                        lockSourceDocuments(source,false);structureChanged(source,table);invalidateObjectList(source,owner(table));
                        deletionFailed(source,profile,readIntent,intent,execution,failure);
                    });
                },failure->deletionFailed(source,profile,readIntent,intent,execution,failure));
            });
        });
    }
    private void showDeletionPreview(String title,String sql,String notice,String button,DatabaseSqlPreviewDialog.AsyncAction confirmed){
        if(objectPreview!=null)objectPreview.dismiss();
        if(deletionPasswordDialog!=null)deletionPasswordDialog.dismiss();
        final AlertDialog[] owner=new AlertDialog[1];
        owner[0]=DatabaseSqlPreviewDialog.showAsync(activity,dark,title,sql,notice,button,activity.getString(R.string.database_deletion_executing),confirmed);
        objectPreview=owner[0];
        objectPreview.setOnDismissListener(dialog->{if(objectPreview==owner[0])objectPreview=null;});
    }
    private boolean deletionReady(Source source,DatabaseProfile profile,int readIntent,int intent,DatabaseSqlPreviewDialog.Execution execution){
        if(!execution.isActive())return false;
        if(!objectActionCurrent(source,profile,readIntent,intent)){
            boolean current=objectActionIdentityCurrent(source,profile,readIntent,intent);
            execution.finish(current,activity.getString(current?R.string.database_workspace_busy:R.string.database_deletion_stale));return false;
        }
        if(pendingTableData(source)){
            String message=activity.getString(R.string.database_structure_pending_data);execution.finish(true,message);error(message);return false;
        }
        return true;
    }
    private void deletionFailed(Source source,DatabaseProfile profile,int readIntent,int intent,DatabaseSqlPreviewDialog.Execution execution,Throwable failure){
        boolean unknown=failure instanceof java.sql.SQLException&&"08007".equals(((java.sql.SQLException)failure).getSQLState());
        execution.finish(!unknown&&objectActionIdentityCurrent(source,profile,readIntent,intent),errorText(failure));
        if(!source.cancelling||unknown)error(errorText(failure));
    }
    private void verifyDeletion(Source source,DatabaseProfile profile,int readIntent,int intent,String target,DatabaseSqlPreviewDialog.Execution execution,Runnable approved){
        if(!deletionReady(source,profile,readIntent,intent,execution))return;
        final DatabaseDeletionPasswordDialog[] owner=new DatabaseDeletionPasswordDialog[1];
        final boolean[] authenticated={false};
        owner[0]=new DatabaseDeletionPasswordDialog(activity,dark,profile.name,target,new DatabaseDeletionPasswordDialog.Listener(){
            public void onDismiss(){
                if(deletionPasswordDialog!=owner[0])return;
                deletionPasswordDialog=null;
                if(!authenticated[0]){
                    boolean current=objectActionIdentityCurrent(source,profile,readIntent,intent);
                    if(current)execution.finish(true);else execution.finish(false,activity.getString(R.string.database_deletion_stale));
                }
            }
            public void verify(String password,DatabaseDeletionPasswordDialog.Callback callback){
                if(deletionPasswordDialog!=owner[0]||!execution.isActive()||!objectActionCurrent(source,profile,readIntent,intent)){
                    owner[0].dismiss();return;
                }
                if(pendingTableData(source)){callback.complete(new IllegalStateException(activity.getString(R.string.database_structure_pending_data)));return;}
                run(source,()->{
                    source.engine.verifyPassword(profile,password);
                    // 已断开的数据源可以用这条一次性凭据建立本次会话；
                    // 记住的凭据与连接设置保持不变。
                    // A disconnected source can use this one-time credential for its session;
                    // the remembered credential and connection settings are unchanged.
                    return !source.engine.isConnected()&&!source.engine.hasReconnectSettings()?source.engine.connect(profile,password):null;
                },info->{
                    if(deletionPasswordDialog!=owner[0])return;
                    if(!execution.isActive()||!objectActionCurrent(source,profile,readIntent,intent)){owner[0].dismiss();return;}
                    if(info!=null)source.info=info;
                    if(pendingTableData(source)){callback.complete(new IllegalStateException(activity.getString(R.string.database_structure_pending_data)));return;}
                    authenticated[0]=true;callback.complete(null);
                    if(deletionReady(source,profile,readIntent,intent,execution))approved.run();
                },failure->{if(deletionPasswordDialog==owner[0])callback.complete(failure);},false);
            }
        });
        deletionPasswordDialog=owner[0];owner[0].show();
    }
    private void showDropSchema(Source source,String schema){
        if(closed||source.disposed||source.busy()||schema==null||schema.isEmpty())return;
        if(pendingTableData(source)){error(activity.getString(R.string.database_structure_pending_data));return;}
        final int intent=++objectIntent,readIntent=source.readIntentRevision;final DatabaseProfile profile=source.profile;
        String title=activity.getString(R.string.database_schema_drop_title,schema);
        showDeletionPreview(title,"DROP DATABASE `"+schema.replace("`","``")+"`;",activity.getString(R.string.database_schema_drop_notice),activity.getString(R.string.database_schema_drop),execution->{
            if(!deletionReady(source,profile,readIntent,intent,execution))return;
            verifyDeletion(source,profile,readIntent,intent,title,execution,()->{
                if(!deletionReady(source,profile,readIntent,intent,execution))return;
                lockSourceDocuments(source,true);
                run(source,()->{source.engine.dropSchema(schema);return true;},ignored->{
                    execution.succeed();schemaDropped(source,schema);
                    source.message=activity.getString(R.string.database_schema_dropped);renderTree();
                },failure->{
                    lockSourceDocuments(source,false);invalidateObjectList(source,schema);
                    deletionFailed(source,profile,readIntent,intent,execution,failure);
                });
            });
        });
    }
    private void schemaDropped(Source source,String schema){
        final String previousSchema=source.currentSchema;
        source.readIntentRevision++;source.pendingTreeReads.clear();
        String key=schemaKey(source,schema);treeExpansionRevisions.put(key,treeExpansionRevision(key)+1);
        expanded.remove(key);expanded.remove(groupKey(source,schema));
        List<DatabaseEngine.Table> tables=source.tables.get(schema);
        if(tables!=null)for(DatabaseEngine.Table table:tables)expanded.remove(tableKey(source,table));
        source.schemas.remove(schema);source.staleSchemas.remove(schema);invalidateObjectList(source,schema);
        if(schema.equals(source.currentSchema))source.currentSchema="";
        // 关闭页签会激活相邻页签。先标记所有被删除的表，
        // 使中间态的选择不会对被删库发起读取。
        // Closing a tab can activate its neighbour. Mark every deleted table first
        // so an intermediate selection cannot start a read against the dropped database.
        for(Document document:documents.values())if(document.source==source&&document.table!=null&&schema.equals(owner(document.table)))document.waitingForData=true;
        lockSourceDocuments(source,false);
        for(Document document:new ArrayList<Document>(documents.values()))if(document.source==source){
            if(document.table!=null&&schema.equals(owner(document.table)))listener.onCloseDocument(document);
            else if(document.sqlView!=null&&schema.equals(document.sqlView.schema))document.sqlView.setSchema("");
        }
        source.currentSchema=schema.equals(previousSchema)?"":previousSchema;
        if(key.equals(selectedTreeKey)||groupKey(source,schema).equals(selectedTreeKey))selectedTreeKey=source.profile.id;
        renderTree();
    }
    private boolean objectActionIdentityCurrent(Source source,DatabaseProfile profile,int readIntent,int intent){return !closed&&!source.disposed&&source.profile==profile&&source.readIntentRevision==readIntent&&objectIntent==intent;}
    private boolean objectActionCurrent(Source source,DatabaseProfile profile,int readIntent,int intent){return objectActionIdentityCurrent(source,profile,readIntent,intent)&&!source.busy();}
    private void invalidateObjectList(Source source,String schema){
        source.tables.remove(schema);source.columns.clear();source.structures.clear();
        for(Document document:documents.values())if(document.source==source&&document.sqlView!=null)document.sqlView.invalidateMetadata();renderTree();
    }
    private static String owner(DatabaseEngine.Table table){return table.catalog==null||table.catalog.isEmpty()?table.schema:table.catalog;}
    private void exportMenu(View anchor,Source source,DatabaseEngine.Table table,String schema){
        new ThemePopupMenu(activity,dark).widthDp(210)
                .add(R.string.database_export_structure,()->beginExport(source,table,schema,false),!source.busy()&&exportController==null)
                .add(R.string.database_export_complete,()->beginExport(source,table,schema,true),!source.busy()&&exportController==null).show(anchor,true);
    }
    private void beginExport(Source source,DatabaseEngine.Table table,String schema,boolean data){
        if(closed||source.disposed||source.busy())return;
        if(exportController!=null){error(activity.getString(R.string.database_export_busy));return;}
        final DatabaseExportController[] controller=new DatabaseExportController[1];
        controller[0]=new DatabaseExportController(activity,dark,table==null?schema:table.name,data,exportListener(source,table,schema,data,controller));
        exportController=controller[0];exportController.start();
    }
    private DatabaseExportController.Listener exportListener(Source source,DatabaseEngine.Table table,String schema,boolean data,DatabaseExportController[] owner){
        return new DatabaseExportController.Listener(){
            private SourceTicket task;
            public void prepare(File file,DatabaseExportController.Callback callback){
                if(closed||source==null||source.disposed||exportController!=owner[0]){callback.complete(null,new IllegalStateException(activity.getString(R.string.database_export_stale)));return;}
                final DatabaseProfile profile=source.profile;final int intent=source.readIntentRevision;
                ensureConnected(source,()->{
                if(closed||source.disposed||source.profile!=profile||source.readIntentRevision!=intent||exportController!=owner[0]){callback.complete(null,new IllegalStateException(activity.getString(R.string.database_export_stale)));return;}
                run(source,()->{
                    try(java.io.OutputStream output=new java.io.BufferedOutputStream(new java.io.FileOutputStream(file))){
                        return table==null?source.engine.exportSchema(schema,data,output):source.engine.exportTable(table,data,output);
                    }
                },report->callback.complete(report,null),failure->{
                    if(source.cancelling){
                        java.util.concurrent.CancellationException cancelled=new java.util.concurrent.CancellationException(activity.getString(R.string.database_cancelled));
                        cancelled.initCause(failure);callback.complete(null,cancelled);
                    }else callback.complete(null,failure);
                });
                if(source.busy){task=source.ticket;source.message=activity.getString(R.string.database_export_preparing);}renderTree();
                },()->callback.complete(null,new java.util.concurrent.CancellationException(activity.getString(R.string.database_export_cancelled))));
                if(task==null&&source.busy)task=source.ticket;
            }
            public void cancelled(){if(!closed&&exportController==owner[0]&&source!=null&&!source.disposed&&task!=null&&source.ticket==task&&source.busy)cancel(source);}
            public void saving(){if(!closed&&exportController==owner[0]){workspaceMessage=activity.getString(R.string.database_export_saving);renderTree();}}
            public void finished(String message){
                if(closed||exportController!=owner[0])return;exportController=null;workspaceMessage=message;renderTree();
                if(message!=null&&!message.isEmpty()&&!message.equals(activity.getString(R.string.database_export_cancelled)))error(message);
            }
        };
    }
    private void deliverExportResult(){
        if(!exportResultPending)return;exportResultPending=false;
        Intent result=pendingExportResult;pendingExportResult=null;
        if(exportController!=null)exportController.onActivityResult(DatabaseExportController.SAVE_EXPORT,pendingExportCode,result);
        else{workspaceMessage=activity.getString(R.string.database_export_stale);error(workspaceMessage);renderTree();}
    }
    private void openTable(Source source,DatabaseEngine.Table table) {
        source.currentSchema=table.catalog==null||table.catalog.isEmpty()?table.schema:table.catalog;
        String key=DatabaseDocumentKey.table(source.profile.id,table);
        Document document=documents.get(key);
        if(document==null){document=new Document(key,table.name+" ["+source.profile.name+"]",source,table,null);documents.put(key,document);}
        listener.onOpenDocument(document);
    }
    private void openConsole(Source source,String schema) {
        if(schema==null||schema.isEmpty())schema=source.currentSchema;
        else source.currentSchema=schema;
        String key=DatabaseDocumentKey.console(source.profile.id,String.valueOf(++consoleSequence));
        Document document=new Document(key,activity.getString(R.string.database_workspace_sql_title,consoleSequence)+" ["+source.profile.name+"]",source,null,schema);
        documents.put(key,document);listener.onOpenDocument(document);
    }
    public final class Document {
        public final String key;
        public String title;
        private final Source source;
        private final DatabaseEngine.Table table;
        private String schema;
        private final FrameLayout frame=new FrameLayout(activity);
        private DatabaseTableView tableView;
        private SqlDocument sqlView;
        private boolean disposed;
        private boolean waitingForData;
        private Button loadDataButton;
        private android.widget.ProgressBar loadDataProgress;
        private boolean loadDataPending;
        private long loadDataRequest;
        private String recoveredDraft="";
        private boolean recoveryShown;
        private View storageBlock;
        Document(String key,String title,Source source,DatabaseEngine.Table table,String schema) {
            this(key,title,source,table,schema,false);
        }
        Document(String key,String title,Source source,DatabaseEngine.Table table,String schema,boolean waitingForData) {
            this.key=key;this.title=title;this.source=source;this.table=table;this.schema=schema;
            this.waitingForData=table!=null&&waitingForData;build();
        }
        private void build() {
            cancelPendingDataLoad();frame.removeAllViews();loadDataButton=null;loadDataProgress=null;
            frame.setBackgroundColor(color(R.color.database_table_surface,R.color.database_table_surface_dark));
            if(source.disposed){TextView message=new TextView(context());message.setText(R.string.database_workspace_source_missing);frame.addView(message);return;}
            if(waitingForData){
                loadDataButton=new Button(context(),null,0,dark?R.style.AppDialogButtonDark:R.style.AppDialogButton);
                loadDataButton.setText(R.string.database_table_load_data);
                loadDataButton.setPadding(dp(12),dp(4),dp(12),dp(4));
                themeLoadDataButton();
                loadDataButton.setOnClickListener(view->{if(view==loadDataButton)loadRestoredData();});
                frame.addView(loadDataButton,new FrameLayout.LayoutParams(-2,-2,android.view.Gravity.CENTER));
                loadDataProgress=new android.widget.ProgressBar(context());
                loadDataProgress.setIndeterminateDrawable(activity.getResources().getDrawable(R.drawable.database_table_loading_ring));
                loadDataProgress.setIndeterminateTintList(ColorStateList.valueOf(color(R.color.database_table_muted,R.color.database_table_muted_dark)));
                loadDataProgress.setVisibility(View.GONE);
                frame.addView(loadDataProgress,new FrameLayout.LayoutParams(dp(24),dp(24),android.view.Gravity.CENTER));
                return;
            }
            if(table!=null){
                final Object busyOwner=new Object();
                tableView=new DatabaseTableView(activity,dark,source.engine,source.worker,table,new DatabaseTableView.Listener(){
                    public void onChanged(){listener.onDocumentChanged(Document.this);}
                    public void onBusyChanged(boolean busy){documentBusy(source,busyOwner,busy);}
                    public void onOperationFailed(Throwable failure){connectionFailed(source,failure);source.message=errorText(failure);renderTree();}
                    public void onEditStructure(){showStructure(source,table);}
                });
                tableView.setNavigationBarInset(navigationBarInset);
                tableView.setSourceName(source.profile.name);frame.addView(tableView.view(),new FrameLayout.LayoutParams(-1,-1));
            } else {sqlView=new SqlDocument(this,source,schema);frame.addView(sqlView.view(),new FrameLayout.LayoutParams(-1,-1));}
        }
        private void themeLoadDataButton(){
            if(loadDataButton==null)return;
            loadDataButton.setBackgroundResource(dark?R.drawable.bg_app_dialog_button_dark:R.drawable.bg_app_dialog_button);
            loadDataButton.setBackgroundTintList(null);
            loadDataButton.setTextColor(color(R.color.database_table_text,R.color.database_table_text_dark));
        }
        private void loadRestoredData(){
            if(closed||disposed||source.disposed||storageBlock!=null||!waitingForData||loadDataButton==null||loadDataPending
                    ||documents.get(key)!=this||sources.get(source.profile.id)!=source
                    ||!frame.isShown()||activity.isFinishing()||activity.isDestroyed())return;
            if(source.busy()){AppToast.show(activity,R.string.database_workspace_busy,android.widget.Toast.LENGTH_SHORT);return;}
            final Button requested=loadDataButton;
            final long request=++loadDataRequest;loadDataPending=true;
            requested.setEnabled(false);requested.setVisibility(View.GONE);loadDataProgress.setVisibility(View.VISIBLE);
            ensureConnected(source,()->{
                if(!loadDataPending||loadDataRequest!=request)return;
                if(closed||disposed||source.disposed||storageBlock!=null||!waitingForData||activity.isFinishing()||activity.isDestroyed()
                        ||loadDataButton!=requested||documents.get(key)!=this||sources.get(source.profile.id)!=source){finishPendingDataLoad(request,requested);return;}
                waitingForData=false;build();activate();listener.onDocumentChanged(this);
            },()->finishPendingDataLoad(request,requested));
        }
        private void finishPendingDataLoad(long request,Button requested){
            if(loadDataRequest==request&&loadDataButton==requested)cancelPendingDataLoad();
        }
        private void cancelPendingDataLoad(){
            loadDataPending=false;loadDataRequest++;
            if(loadDataProgress!=null)loadDataProgress.setVisibility(View.GONE);
            if(loadDataButton!=null){loadDataButton.setEnabled(true);loadDataButton.setVisibility(View.VISIBLE);}
        }
        public View view(){return frame;}
        public com.jide.app.editor.CodeEditorView historyEditor(){
            return closed||disposed||source.disposed||storageBlock!=null||sqlView==null||sqlView.disposed?null:sqlView.editor;
        }
        private void setStorageBlocked(boolean blocked) {
            if((storageBlock!=null)==blocked)return;
            if(storageBlock!=null){frame.removeView(storageBlock);storageBlock=null;}
            if(!blocked){listener.onDocumentChanged(this);return;}
            frame.clearFocus();
            TextView shield=new TextView(context());shield.setText(R.string.database_loading);
            shield.setGravity(android.view.Gravity.CENTER);shield.setClickable(true);
            shield.setFocusableInTouchMode(true);shield.setBackgroundColor(color(R.color.database_workspace_bg,R.color.database_workspace_bg_dark));
            storageBlock=shield;frame.addView(shield,new FrameLayout.LayoutParams(-1,-1));shield.requestFocus();
            android.view.inputmethod.InputMethodManager ime=(android.view.inputmethod.InputMethodManager)activity.getSystemService(Context.INPUT_METHOD_SERVICE);
            if(ime!=null)ime.hideSoftInputFromWindow(frame.getWindowToken(),0);
            listener.onDocumentChanged(this);
        }
        public boolean isDirty(){return hasPendingChanges();}
        public boolean hasPendingChanges(){return !recoveredDraft.isEmpty()||(tableView!=null?tableView.hasPendingChanges():sqlView!=null&&sqlView.dirty());}
        public boolean finishCellEditing(){return disposed||tableView==null||tableView.finishCellEditing();}
        public void requestClose(Runnable approved){
            if(disposed){approved.run();return;}
            if(!recoveredDraft.isEmpty()) {
                AppDialogs.builder(activity,dark).setTitle(R.string.database_workspace_recovery_title)
                    .setMessage(recoveredDraft).setNegativeButton(R.string.database_workspace_keep,null)
                    .setPositiveButton(R.string.database_workspace_discard,(d,w)->{recoveredDraft="";requestClose(approved);}).show();
                return;
            }
            if(tableView!=null)tableView.requestClose(approved);else if(sqlView!=null)sqlView.requestClose(approved);else approved.run();
        }
        public void activate(){
            if(closed||disposed||source.disposed||waitingForData)return;
            if(!recoveredDraft.isEmpty()&&!recoveryShown) {
                recoveryShown=true;
                AlertDialog dialog=AppDialogs.builder(activity,dark).setTitle(R.string.database_workspace_recovery_title)
                    .setMessage(activity.getString(R.string.database_workspace_recovery_notice)+"\n\n"+recoveredDraft)
                    .setPositiveButton(android.R.string.ok,null).show();
                TextView message=(TextView)dialog.findViewById(android.R.id.message);if(message!=null)message.setTextIsSelectable(true);
            }
            if(tableView!=null)ensureConnected(source,()->tableView.activate());
            else if(sqlView!=null)sqlView.activate();
        }
        public void applyTheme(boolean dark){
            frame.setBackgroundColor(color(R.color.database_table_surface,R.color.database_table_surface_dark));
            themeLoadDataButton();
            if(loadDataProgress!=null)loadDataProgress.setIndeterminateTintList(ColorStateList.valueOf(color(R.color.database_table_muted,R.color.database_table_muted_dark)));
            if(tableView!=null)tableView.applyTheme(dark);if(sqlView!=null)sqlView.applyTheme();
        }
        public void close(){if(disposed)return;disposed=true;cancelPendingDataLoad();if(tableView!=null)tableView.close();if(sqlView!=null)sqlView.close();documents.remove(key);}
        private void reset(){
            String sql=sqlView==null?null:sqlView.text();
            if(tableView!=null)tableView.close();if(sqlView!=null)sqlView.close();tableView=null;sqlView=null;
            build();if(sql!=null&&sqlView!=null)sqlView.restore(sql);listener.onDocumentChanged(this);
        }
        private Bundle saveState(){Bundle state=new Bundle();state.putString("key",key);state.putString("title",title);state.putString("source",source.profile.id);state.putString("schema",schema);if(table!=null){state.putString("catalog",table.catalog);state.putString("tableSchema",table.schema);state.putString("table",table.name);state.putString("type",table.type);String pending=tableView==null?"":tableView.pendingDraft();state.putString("draft",pending.isEmpty()?recoveredDraft:pending);}if(sqlView!=null){state.putString("sql",sqlView.text());state.putString("lastExecutionSql",sqlView.lastExecutionSql);}return state;}
    }
    private Document restoreDocument(Bundle state){
        Source source=sources.get(state.getString("source"));if(source==null)return null;
        DatabaseEngine.Table table=state.getString("table")==null?null:new DatabaseEngine.Table(state.getString("catalog"),state.getString("tableSchema"),state.getString("table"),state.getString("type"));
        Document document=new Document(state.getString("key"),state.getString("title","SQL"),source,table,state.getString("schema"),table!=null);
        document.recoveredDraft=state.getString("draft","");
        if(document.sqlView!=null){
            document.sqlView.lastExecutionSql=state.containsKey("lastExecutionSql")?state.getString("lastExecutionSql"):consoleSession.documentSql(source.profile,document.key);
            document.sqlView.restore(state.getString("sql",""));
        }return document;
    }
    private Document decodeDocument(String key){
        try {
            DatabaseDocumentKey.Parsed parsed=DatabaseDocumentKey.parse(key);
            Source source=sources.get(parsed.profileId);if(source==null)return null;
            if(parsed.kind==DatabaseDocumentKey.Kind.TABLE) {
                DatabaseEngine.Table table=new DatabaseEngine.Table(parsed.catalog,parsed.schema,parsed.table,parsed.tableType);
                return new Document(key,table.name+" ["+source.profile.name+"]",source,table,null,true);
            }
            int number=0;try{number=Integer.parseInt(parsed.consoleId);}catch(NumberFormatException ignored){}
            consoleSequence=Math.max(consoleSequence,number);
            String schema=consoleSession.documentSchema(source.profile,key);
            if(schema==null)schema=source.currentSchema;
            Document document=new Document(key,activity.getString(R.string.database_workspace_sql_title,number)+" ["+source.profile.name+"]",source,null,schema);
            String sql=consoleSession.documentSql(source.profile,key);
            if(sql!=null){document.sqlView.lastExecutionSql=sql;document.sqlView.restore(sql);}
            return document;
        } catch(RuntimeException invalid){return null;}
    }
    private String schemaKey(Source source,String schema){return DatabaseDocumentKey.console(source.profile.id,"schema:"+schema);}
    private String groupKey(Source source,String schema){return schemaKey(source,schema)+"|tables";}
    private String tableKey(Source source,DatabaseEngine.Table table){return DatabaseDocumentKey.table(source.profile.id,table);}
    private String structureGroupKey(Source source,DatabaseEngine.Table table,int kind){return tableKey(source,table)+"|structure:"+kind;}
    private final class Row implements DatabaseTreeBranchRows.Node {
        static final int COLUMN_GROUP=4,KEY_GROUP=5,INDEX_GROUP=6,COLUMN=7,KEY=8,INDEX=9;
        final Source source;final String label,key,schema,objectName,detail;final DatabaseEngine.Table table;final int depth,kind;final boolean arrow,open;
        Row(Source source,String label,String key,String schema,DatabaseEngine.Table table,int depth,int kind,boolean arrow){this(source,label,key,schema,table,depth,kind,arrow,null,"");}
        Row(Source source,String label,String key,String schema,DatabaseEngine.Table table,int depth,int kind,boolean arrow,String objectName,String detail){this.source=source;this.label=label;this.key=key;this.schema=schema;this.table=table;this.depth=depth;this.kind=kind;this.arrow=arrow;this.objectName=objectName;this.detail=detail;this.open=arrow&&(expanded.contains(key)||treeSearchActive);}
        public String key(){return key;}public int depth(){return depth;}public boolean open(){return open;}
    }
    private static boolean matches(String value,String search){return value!=null&&value.toLowerCase(Locale.ROOT).contains(search);}
    private boolean matchesStructure(DatabaseTableStructure value,String search){
        if(value==null)return false;
        for(DatabaseTableStructure.Field field:value.fields)if(matches(field.name,search))return true;
        for(DatabaseTableStructure.SchemaObject object:value.keys)if(matches(object.name,search))return true;
        for(DatabaseTableStructure.SchemaObject object:value.indexes)if(matches(object.name,search))return true;
        return false;
    }
    private void appendStructureRows(List<Row> rows,Source source,String schema,DatabaseEngine.Table table,DatabaseTableStructure value,String search,boolean matching){
        if(value==null)return;
        String columnsKey=structureGroupKey(source,table,Row.COLUMN_GROUP),keysKey=structureGroupKey(source,table,Row.KEY_GROUP),indexesKey=structureGroupKey(source,table,Row.INDEX_GROUP);
        rows.add(new Row(source,activity.getString(R.string.database_tree_columns_count,value.fields.size()),columnsKey,schema,table,4,Row.COLUMN_GROUP,!value.fields.isEmpty()));
        if(expanded.contains(columnsKey)||treeSearchActive)for(DatabaseTableStructure.Field field:value.fields)
            if(matching||matches(field.name,search))rows.add(new Row(source,field.name,columnsKey+"|"+field.name,schema,table,5,Row.COLUMN,false,field.name,field.type));
        rows.add(new Row(source,activity.getString(R.string.database_tree_keys_count,value.keys.size()),keysKey,schema,table,4,Row.KEY_GROUP,!value.keys.isEmpty()));
        if(expanded.contains(keysKey)||treeSearchActive)for(DatabaseTableStructure.SchemaObject object:value.keys)
            if(matching||matches(object.name,search))rows.add(new Row(source,object.name,keysKey+"|"+object.name,schema,table,5,Row.KEY,false,object.name,""));
        rows.add(new Row(source,activity.getString(R.string.database_tree_indexes_count,value.indexes.size()),indexesKey,schema,table,4,Row.INDEX_GROUP,!value.indexes.isEmpty()));
        if(expanded.contains(indexesKey)||treeSearchActive)for(DatabaseTableStructure.SchemaObject object:value.indexes)
            if(matching||matches(object.name,search))rows.add(new Row(source,object.name,indexesKey+"|"+object.name,schema,table,5,Row.INDEX,false,object.name,""));
    }
    private void renderTree(){
        if(tree==null||closed)return;
        String search="";List<Row> rows=new ArrayList<Row>();
        treeSearchActive=!search.isEmpty();
        for(Source source:sources.values()){
            boolean matching=source.profile.name.toLowerCase(Locale.ROOT).contains(search)||source.profile.host.toLowerCase(Locale.ROOT).contains(search);
            List<Row> children=new ArrayList<Row>();
            if(expanded.contains(source.profile.id)||search.length()>0)for(String schema:source.schemas){
                List<Row> tables=new ArrayList<Row>();List<DatabaseEngine.Table> values=source.tables.get(schema);
                if(values!=null)for(DatabaseEngine.Table table:values){
                    boolean tableMatch=matching||search.isEmpty()||matches(schema,search)||matches(table.name,search);
                    DatabaseTableStructure value=source.structures.get(tableKey(source,table));
                    if(!tableMatch&&!matchesStructure(value,search))continue;
                    boolean expandable="TABLE".equalsIgnoreCase(table.type);
                    tables.add(new Row(source,table.name,tableKey(source,table),schema,table,3,3,expandable));
                    if(expandable&&(expanded.contains(tableKey(source,table))||treeSearchActive))appendStructureRows(tables,source,schema,table,value,search,tableMatch);
                }
                if(search.length()>0&&!matching&&!schema.toLowerCase(Locale.ROOT).contains(search)&&tables.isEmpty())continue;
                children.add(new Row(source,schema,schemaKey(source,schema),schema,null,1,1,true));
                if(expanded.contains(schemaKey(source,schema))||search.length()>0){children.add(new Row(source,activity.getString(R.string.database_workspace_tables),groupKey(source,schema),schema,null,2,2,true));if(expanded.contains(groupKey(source,schema))||search.length()>0)children.addAll(tables);}
            }
            if(search.length()==0||matching||!children.isEmpty()){rows.add(new Row(source,source.profile.name,source.profile.id,null,null,0,0,true));rows.addAll(children);}
        }
        boolean animate=search.equals(treeQuery)&&search.isEmpty();treeQuery=search;
        boolean changed=treeRows.update(rows,treeRequestedBranch,animate);treeRequestedBranch=null;
        if(changed){
            stopTreeAnimation();treeAdapter.notifyDataSetChanged();
            if(treeRows.animating())startTreeAnimation();
        }else treeAdapter.notifyDataSetChanged();
        updateTreeEmptyState();updateSidebarContentWidth(rows);renderStatus();refreshConsoleControls();
    }
    private void updateTreeEmptyState(){
        boolean empty=loaded&&!storageLoadFailed&&sources.isEmpty();
        sidebar.findViewById(R.id.database_workspace_empty).setVisibility(empty?View.VISIBLE:View.GONE);
        tree.setVisibility(empty?View.GONE:View.VISIBLE);
    }
    private boolean treeIsSelected(Row row){
        if(row==null||!row.source.profile.id.equals(selectedId))return false;
        if(row.kind==1&&row.schema!=null&&row.schema.equals(row.source.currentSchema))return true;
        return selectedTreeKey==null?row.kind==0:row.key.equals(selectedTreeKey);
    }
    private String treeLabel(Row row){
        return row.kind==0&&row.source.profile.id.equals(selectedId)
                ?activity.getString(R.string.database_workspace_current_source,row.label):row.label;
    }
    public int sidebarContentWidthPx(){return sidebarContentWidth>0?sidebarContentWidth:dp(184);}
    public void setFromRight(boolean value){
        if(closed||fromRight==value)return;
        fromRight=value;((DatabaseTreeListView)tree).setFromRight(value);
        treeAdapter.notifyDataSetChanged();updateSidebarContentWidth(treeRows.rows());
    }
    private int treeRowPaddingStart(){
        int normal=dp(6);
        boolean laneAtStart=fromRight!=(tree.getLayoutDirection()==View.LAYOUT_DIRECTION_RTL);
        // 给列表保留 12dp 的紧凑触摸通道；调整大小的把手在内容之外。
        // Keep the list's compact 12dp touch lane clear; the resize grip is outside the content.
        return laneAtStart?dp(12):normal;
    }
    private int treeRowPaddingEnd(){
        int normal=dp(6);
        boolean laneAtStart=fromRight!=(tree.getLayoutDirection()==View.LAYOUT_DIRECTION_RTL);
        return laneAtStart?normal:dp(12);
    }
    private int treeRowPaddingEnd(Row row){
        return treeRowPaddingEnd()+(row!=null&&row.kind==Row.COLUMN?dp(8):0);
    }
    public void setSidebarContentWidthListener(Runnable listener){sidebarContentWidthListener=listener;if(listener!=null&&!closed)listener.run();}
    private void updateSidebarContentWidth(List<Row> rows){
        View probe=LayoutInflater.from(context()).inflate(R.layout.item_database_workspace_tree,tree,false);
        TextView name=(TextView)probe.findViewById(R.id.database_workspace_name),state=(TextView)probe.findViewById(R.id.database_workspace_state);
        View icon=probe.findViewById(R.id.database_workspace_icon),expand=probe.findViewById(R.id.database_workspace_expand),progress=probe.findViewById(R.id.database_workspace_progress),actionSlot=probe.findViewById(R.id.database_workspace_action_slot);
        int start=treeRowPaddingStart();
        int indent=activity.getResources().getDimensionPixelSize(R.dimen.panel_indent),mark=activity.getResources().getDimensionPixelSize(R.dimen.panel_mark_size);
        int iconWidth=icon.getLayoutParams().width+treeHorizontalMargins(icon),actionMargin=treeHorizontalMargins(actionSlot);
        int actionWidth=expand.getLayoutParams().width+actionMargin,progressWidth=progress.getLayoutParams().width+actionMargin;
        int width=dp(184);
        for(Row row:rows){
            boolean progressVisible=treeShowsProgress(row),hasAction=treeHasExpandAction(row);
            int stateWidth=progressVisible?(hasAction?measuredTreeTextWidth(state,""):0):measuredTreeTextWidth(state,treeState(row));
            width=Math.max(width,DatabaseSidebarWidth.rowWidthPx(row.depth,indent,start,treeRowPaddingEnd(row),mark,iconWidth,
                    measuredTreeTextWidth(name,treeLabel(row)),stateWidth,hasAction?actionWidth:progressVisible?progressWidth:0));
        }
        if(width==sidebarContentWidth)return;sidebarContentWidth=width;
        if(sidebarContentWidthListener!=null)sidebarContentWidthListener.run();
    }
    private static int treeHorizontalMargins(View view){
        ViewGroup.LayoutParams params=view.getLayoutParams();if(!(params instanceof ViewGroup.MarginLayoutParams))return 0;
        ViewGroup.MarginLayoutParams margins=(ViewGroup.MarginLayoutParams)params;
        return Math.max(margins.leftMargin,margins.getMarginStart())+Math.max(margins.rightMargin,margins.getMarginEnd());
    }
    private static int measuredTreeTextWidth(TextView view,String value){return (int)Math.ceil(view.getPaint().measureText(value==null?"":value))+view.getCompoundPaddingLeft()+view.getCompoundPaddingRight();}
    private boolean treeSourceShowsProgress(Source source){return source.documentsBusy>0||source.busy&&(source.ticket==null||source.ticket.showTreeProgress);}
    private String treeState(Row row){return row.kind==0?(treeSourceShowsProgress(row.source)?"◌":row.source.engine.isConnected()?"●":"○"):row.detail;}
    private boolean treeShowsProgress(Row row){return row!=null&&!closed&&!row.source.disposed
            &&(row.kind==0&&treeSourceShowsProgress(row.source)||row.source.pendingTreeReads.containsKey(row.key)
                    ||row.kind==2&&row.source.pendingTreeReads.containsKey(schemaKey(row.source,row.schema)));}
    private boolean treeHasLeftArrow(Row row){return row.arrow&&row.kind!=3;}
    private boolean treeHasExpandAction(Row row){return row.kind==3&&row.arrow;}
    private void refreshConsoleControls(){
        for(Document document:documents.values())if(document.sqlView!=null)document.sqlView.controls();
    }
    private void collapseAllTree(){
        if(closed)return;
        if(restoration!=null)restoration.putStringArrayList("database.workspace.expanded",new ArrayList<String>());
        Set<String> keys=new HashSet<>(treeExpansionRevisions.keySet());keys.addAll(expanded);
        for(Source source:sources.values()){
            keys.add(source.profile.id);keys.addAll(source.pendingTreeReads.keySet());
            source.pendingTreeReads.clear();
        }
        // 让树的展开意图失效，但不取消连接或文档工作。
        // Invalidate tree opening intents without cancelling connections or document work.
        for(String key:keys)treeExpansionRevisions.put(key,treeExpansionRevision(key)+1);
        expanded.clear();treeRequestedBranch=null;renderTree();
    }
    private long treeExpansionRevision(String key){Long value=treeExpansionRevisions.get(key);return value==null?0:value;}
    private void stopTreeAnimation(){
        android.animation.ValueAnimator previous=treeAnimator;treeAnimator=null;
        if(previous!=null)previous.cancel();
    }
    private void startTreeAnimation(){
        final long token=treeRows.generation();
        final android.animation.ValueAnimator animator=android.animation.ValueAnimator.ofFloat(0f,1f);treeAnimator=animator;
        animator.setDuration(180);animator.setInterpolator(new android.view.animation.DecelerateInterpolator());
        animator.addUpdateListener(value->{
            if(treeAnimator!=animator||closed||!treeRows.advance(token,(Float)value.getAnimatedValue()))return;
            for(int i=0;i<tree.getChildCount();i++)treeAdapter.applyAnimation(tree.getChildAt(i));
        });
        animator.addListener(new android.animation.AnimatorListenerAdapter(){
            @Override public void onAnimationEnd(android.animation.Animator value){
                if(treeAnimator!=animator||closed)return;treeAnimator=null;
                if(treeRows.finish(token))treeAdapter.notifyDataSetChanged();
            }
        });animator.start();
    }
    private final class TreeAdapter extends BaseAdapter {
        public int getCount(){return treeRows.rows().size();}
        public Object getItem(int p){return treeRows.rows().isEmpty()?null:treeRows.rows().get(p);}
        public long getItemId(int p){return treeRows.rows().isEmpty()?0:treeRows.id(treeRows.rows().get(p).key);}
        @Override public boolean hasStableIds(){return true;}
        @Override public boolean areAllItemsEnabled(){return false;}
        @Override public boolean isEnabled(int p){Row item=(Row)getItem(p);return item!=null&&treeRows.enabled(item.key);}
        public View getView(int position,View recycled,ViewGroup parent){
            View row=recycled==null?LayoutInflater.from(context()).inflate(R.layout.item_database_workspace_tree,parent,false):recycled;
            TreeHolder holder=recycled==null?new TreeHolder(row):(TreeHolder)row.getTag();row.setTag(holder);
            TextView name=holder.name,state=holder.state;ImageView arrow=holder.arrow,icon=holder.icon,expand=holder.expand;
            if(holder.dark!=dark||recycled==null){holder.dark=dark;row.setBackgroundResource(dark?R.drawable.bg_tree_row_dark:R.drawable.bg_tree_row);}
            Row item=(Row)getItem(position);bindTreeHolder(row,holder,item);
            row.setPaddingRelative(treeRowPaddingStart()+(item==null?0:item.depth*activity.getResources().getDimensionPixelSize(R.dimen.panel_indent)),0,
                    treeRowPaddingEnd(item),0);
            if(item==null){name.setText(sources.isEmpty()?R.string.database_workspace_empty:R.string.database_workspace_no_match);name.setSingleLine(false);arrow.setVisibility(View.INVISIBLE);state.setText("");icon.setVisibility(View.GONE);expand.setVisibility(View.GONE);clearTreeExpandFeedback(holder);expand.setOnTouchListener(null);expand.setBackground(null);expand.setOnClickListener(null);expand.setClickable(false);expand.setEnabled(false);expand.setRotation(0f);row.setOnClickListener(null);row.setOnLongClickListener(null);arrow.setOnClickListener(null);row.setTouchDelegate(null);row.setSelected(false);theme(row);applyAnimation(row);return row;}
            name.setSingleLine(true);name.setText(treeLabel(item));arrow.setVisibility(treeHasLeftArrow(item)?View.VISIBLE:View.INVISIBLE);
            int resource=item.kind==0?R.drawable.ic_database_workspace_source:item.kind==1?R.drawable.ic_database_workspace_schema:item.kind==3?R.drawable.ic_database_workspace_object:item.kind==Row.COLUMN?R.drawable.ic_database_workspace_column:item.kind==Row.KEY?R.drawable.ic_database_table_key:item.kind==Row.INDEX?R.drawable.ic_database_workspace_index:R.drawable.ic_database_workspace_folder;
            icon.setVisibility(View.VISIBLE);icon.setImageResource(resource);icon.setImageTintList(ColorStateList.valueOf(color(R.color.database_workspace_muted,R.color.database_workspace_muted_dark)));
            state.setText(treeShowsProgress(item)?"":treeState(item));state.setTextColor(item.kind==0&&item.source.engine.isConnected()?activity.getResources().getColor(R.color.database_workspace_connected):color(R.color.database_workspace_muted,R.color.database_workspace_muted_dark));
            row.setSelected(treeIsSelected(item));
            name.setTextColor(color(R.color.database_workspace_text,R.color.database_workspace_text_dark));arrow.setImageTintList(ColorStateList.valueOf(color(R.color.database_workspace_muted,R.color.database_workspace_muted_dark)));
            expand.setContentDescription(activity.getString(item.open?R.string.database_tree_collapse_named:R.string.database_tree_expand_named,item.label));expand.setImageTintList(ColorStateList.valueOf(color(R.color.database_workspace_muted,R.color.database_workspace_muted_dark)));if(treeHasExpandAction(item))IconButtonStyle.apply(expand,dark);
            bindTreeActions(row,arrow,expand,item);applyAnimation(row);return row;
        }
        void applyAnimation(View row){
            TreeHolder holder=(TreeHolder)row.getTag();if(holder==null)return;
            Row item=holder.item;float factor=item==null?1f:treeRows.factor(item.key);
            int natural=Math.max(activity.getResources().getDimensionPixelSize(R.dimen.panel_row_height),holder.name.getLineHeight());
            int height=item==null?ViewGroup.LayoutParams.WRAP_CONTENT:Math.max(1,Math.round(natural*factor));
            ViewGroup.LayoutParams params=row.getLayoutParams();
            if(params==null){params=new android.widget.AbsListView.LayoutParams(-1,height);row.setLayoutParams(params);}
            else if(params.height!=height){params.height=height;row.setLayoutParams(params);}
            row.setAlpha(factor);row.setEnabled(item==null||treeRows.enabled(item.key));
            if(item!=null){holder.arrow.setRotation(treeRows.rotation(item));holder.arrow.setEnabled(treeRows.enabled(item.key));holder.expand.setRotation(treeHasExpandAction(item)?treeRows.rotation(item)*2f:0f);boolean expandEnabled=treeRows.enabled(item.key)&&!item.source.disposed&&!closed;if(!expandEnabled)clearTreeExpandFeedback(holder);holder.expand.setEnabled(expandEnabled);}
        }
    }
    private void bindTreeHolder(View row,TreeHolder holder,Row item){
        Row previous=holder.item;
        boolean same=previous==item||previous!=null&&item!=null&&previous.key.equals(item.key)
                &&previous.source==item.source&&previous.table==item.table
                &&treeHasExpandAction(previous)==treeHasExpandAction(item);
        if(!same){
            holder.expandTouch=false;holder.expandReleaseUntil=0L;
            // 隐藏且不可点的操作可能在 ListView 回收前继承旧行的按下状态。
            // A hidden, non-clickable action can inherit its old row's press before ListView recycles it.
            row.cancelPendingInputEvents();holder.arrow.cancelPendingInputEvents();holder.expand.cancelPendingInputEvents();
            row.setPressed(false);holder.arrow.setPressed(false);holder.expand.setPressed(false);
            row.jumpDrawablesToCurrentState();holder.arrow.jumpDrawablesToCurrentState();holder.expand.jumpDrawablesToCurrentState();
        }else if(!holder.expandTouch){
            // 原生松手涟漪会持续到 ACTION_UP 及其后的分支/状态重绑之后。
            // 解除按下状态但不要结束该动画；未被触碰的按钮
            // 与超出短暂松手窗口的反馈仍会收到回收重置。
            // Native release ripples outlive ACTION_UP and the ensuing branch/status rebinds.
            // Release the pressed state without finishing that animation; untouched buttons
            // and feedback beyond the short release window still receive the recycling reset.
            if(android.os.SystemClock.uptimeMillis()<holder.expandReleaseUntil)holder.expand.setPressed(false);
            else clearTreeExpandFeedback(holder);
        }
        holder.item=item;
        boolean progress=treeShowsProgress(item),hasAction=item!=null&&treeHasExpandAction(item);
        // 当更小的圆环替换箭头时，保留表操作已测量的槽位。
        // Keep the table action's measured slot while its smaller ring replaces the chevron.
        holder.state.setVisibility(progress?(hasAction?View.INVISIBLE:View.GONE):View.VISIBLE);
        holder.actionSlot.setVisibility(hasAction||progress?View.VISIBLE:View.GONE);
        holder.progress.setVisibility(progress?View.VISIBLE:View.GONE);
        holder.expand.setVisibility(hasAction?(progress?View.INVISIBLE:View.VISIBLE):View.GONE);
        holder.progress.setIndeterminateTintList(ColorStateList.valueOf(color(R.color.icon_action,R.color.icon_action_dark)));
    }
    private void clearTreeExpandFeedback(TreeHolder holder){
        holder.expandTouch=false;holder.expandReleaseUntil=0L;holder.expand.setPressed(false);holder.expand.jumpDrawablesToCurrentState();
    }
    private void releaseTreeExpandTouches(){
        for(int i=0;i<tree.getChildCount();i++){
            Object tag=tree.getChildAt(i).getTag();if(!(tag instanceof TreeHolder))continue;
            TreeHolder holder=(TreeHolder)tag;holder.expand.cancelPendingInputEvents();clearTreeExpandFeedback(holder);
        }
    }
    private boolean treeActionCurrent(Row item){
        if(closed||!sidebar.isShown()||activity.isFinishing()||activity.isDestroyed()||item.source.disposed||sources.get(item.source.profile.id)!=item.source||!treeRows.enabled(item.key))return false;
        for(Row current:treeRows.rows())if(current.key.equals(item.key))return current.source==item.source&&current.table==item.table;
        return false;
    }
    private void bindTreeActions(View row,ImageView arrow,ImageView expand,Row item){
            arrow.setOnClickListener(null);arrow.setOnTouchListener(null);arrow.setClickable(false);row.setTouchDelegate(null);
            if(treeHasExpandAction(item))expand.setOnTouchListener((view,event)->{
                Object tag=row.getTag();if(!(tag instanceof TreeHolder))return false;
                TreeHolder holder=(TreeHolder)tag;int action=event.getActionMasked();
                if(action==MotionEvent.ACTION_DOWN){holder.expandReleaseUntil=0L;holder.expandTouch=holder.item==item&&view.isEnabled()&&treeActionCurrent(item);}
                else if(action==MotionEvent.ACTION_UP){
                    // 这是清理宽限期，不是涟漪时长；涟漪由 Android 自行动画。
                    // This is a cleanup grace period, not the ripple duration; Android animates it.
                    holder.expandReleaseUntil=holder.expandTouch?android.os.SystemClock.uptimeMillis()+1000L:0L;
                    holder.expandTouch=false;
                }else if(action==MotionEvent.ACTION_CANCEL){holder.expandTouch=false;holder.expandReleaseUntil=0L;}
                else if(action==MotionEvent.ACTION_MOVE){int slop=android.view.ViewConfiguration.get(activity).getScaledTouchSlop();if(event.getX()<-slop||event.getY()<-slop||event.getX()>=view.getWidth()+slop||event.getY()>=view.getHeight()+slop){holder.expandTouch=false;holder.expandReleaseUntil=0L;}}
                // 交给 ImageButton 自行处理该事件，包括它延迟的按下状态与 PerformClick。
                // Let ImageButton handle the event, including its delayed pressed state and PerformClick.
                return false;
            });
            else{
                Object tag=row.getTag();if(tag instanceof TreeHolder)clearTreeExpandFeedback((TreeHolder)tag);
                expand.setOnTouchListener(null);expand.setPressed(false);expand.jumpDrawablesToCurrentState();expand.setBackground(null);
            }
            expand.setOnClickListener(treeHasExpandAction(item)?v->{
                if(!treeActionCurrent(item)||row.getTag() instanceof TreeHolder&&((TreeHolder)row.getTag()).item!=item)return;
                toggle(item);
            }:null);expand.setClickable(treeHasExpandAction(item));
            row.setOnClickListener(v->{
                if(!treeActionCurrent(item)||row.getTag() instanceof TreeHolder&&((TreeHolder)row.getTag()).item!=item||item.kind==3&&item.source.busy())return;
                selectedId=item.source.profile.id;selectedTreeKey=item.key;
                if(item.schema!=null)item.source.currentSchema=item.schema;
                if(item.kind==3){openTable(item.source,item.table);renderTree();}
                else if(item.arrow)toggle(item);else{renderTree();if(item.kind>=Row.COLUMN_GROUP)requestStructure(item);}
            });
            row.setOnLongClickListener(v->{
                if(!treeActionCurrent(item))return true;
                ((DatabaseTreeListView)tree).cancelTouchForMenu();
                selectedId=item.source.profile.id;selectedTreeKey=item.key;renderTree();
                if(item.kind==3)objectMenu(v,item);else if(item.kind>=Row.COLUMN_GROUP)requestStructure(item);else if(item.kind==1||item.kind==2)schemaMenu(v,item);else sourceMenu(v,item.source);return true;
            });
    }
    private final class TreeHolder {
        final TextView name,state;final View actionSlot;final ImageView arrow,icon,expand;final android.widget.ProgressBar progress;Row item;boolean dark,expandTouch;long expandReleaseUntil;
        TreeHolder(View row){name=(TextView)row.findViewById(R.id.database_workspace_name);state=(TextView)row.findViewById(R.id.database_workspace_state);actionSlot=row.findViewById(R.id.database_workspace_action_slot);arrow=(ImageView)row.findViewById(R.id.database_workspace_arrow);icon=(ImageView)row.findViewById(R.id.database_workspace_icon);expand=(ImageView)row.findViewById(R.id.database_workspace_expand);progress=(android.widget.ProgressBar)row.findViewById(R.id.database_workspace_progress);}
    }
    private void toggle(Row row){
        if(!row.arrow)return;
        selectedId=row.source.profile.id;selectedTreeKey=row.key;
        if(row.schema!=null)row.source.currentSchema=row.schema;
        if(row.kind==0&&!expanded.contains(row.key)&&!row.source.engine.isConnected()&&row.source.busy){renderTree();return;}
        treeExpansionRevisions.put(row.key,treeExpansionRevision(row.key)+1);treeRequestedBranch=row.key;
        if(row.source.pendingTreeReads.remove(row.key)!=null&&!expanded.contains(row.key)){renderTree();return;}
        if(expanded.remove(row.key)){renderTree();return;}
        boolean loading=row.kind==1&&(row.source.staleSchemas.contains(row.schema)||!row.source.tables.containsKey(row.schema))
                ||row.kind==3&&!row.source.structures.containsKey(row.key);
        if(loading)row.source.pendingTreeReads.put(row.key,treeExpansionRevision(row.key));
        else if(row.kind!=0||row.source.engine.isConnected())expanded.add(row.key);
        renderTree();
        if(row.kind==0)requestTreeRead(row,()->{if(row.source.schemas.isEmpty())loadSchemas(row.source);else restoreExpandedTables(row.source);});
        else if(row.kind==1&&(row.source.staleSchemas.contains(row.schema)||!row.source.tables.containsKey(row.schema)))requestTreeRead(row,()->loadTables(row.source,row.schema));
        else if(row.kind==1||row.kind==2)restoreExpandedTables(row.source);
        else if(row.kind==3&&!row.source.structures.containsKey(row.key))requestTreeRead(row,()->loadTableStructure(row.source,row.table));
    }
    private void requestStructure(Row row){
        final int intent=row.source.readIntentRevision;
        Runnable request=new Runnable(){public void run(){
            if(!treeActionCurrent(row)||intent!=row.source.readIntentRevision||!row.key.equals(selectedTreeKey))return;
            if(row.source.busy()){row.source.message=activity.getString(R.string.database_workspace_queued_read);renderTree();handler.postDelayed(this,100);return;}
            DatabaseStructureDialog.Section section=row.kind==Row.KEY||row.kind==Row.KEY_GROUP?DatabaseStructureDialog.Section.KEYS
                    :row.kind==Row.INDEX||row.kind==Row.INDEX_GROUP?DatabaseStructureDialog.Section.INDEXES:DatabaseStructureDialog.Section.COLUMNS;
            showStructure(row.source,row.table,section,row.objectName);
        }};request.run();
    }
    private void requestTreeRead(Row row,Runnable read){
        requestTreeRead(row,read,false);
    }
    private void finishTreeRead(Source source,String key,long revision,int intent,int refresh){
        if(source.readIntentRevision!=intent||source.treeRefreshRevision!=refresh)return;
        Long pending=source.pendingTreeReads.get(key);
        if(pending!=null&&pending.longValue()==revision){source.pendingTreeReads.remove(key);renderTree();}
    }
    private boolean treeReadCurrent(Source source,String key,long revision,int intent,int refresh){
        return !closed&&!source.disposed&&sources.get(source.profile.id)==source&&source.readIntentRevision==intent
                &&source.treeRefreshRevision==refresh&&treeExpansionRevision(key)==revision;
    }
    private boolean treeRequestCurrent(Row row,long revision,int intent,int refresh,long sourceExpansion,long schemaExpansion,long groupExpansion,boolean opening,boolean restoring){
        if(!treeReadCurrent(row.source,row.key,revision,intent,refresh))return false;
        Long pending=row.source.pendingTreeReads.get(row.key);
        if(opening?row.kind!=0&&(pending==null||pending.longValue()!=revision):!expanded.contains(row.key))return false;
        if(restoring)return refreshBranchCurrent(row,sourceExpansion,schemaExpansion,groupExpansion);
        if(row.kind>0&&treeExpansionRevision(row.source.profile.id)!=sourceExpansion
                ||row.kind>1&&treeExpansionRevision(schemaKey(row.source,row.schema))!=schemaExpansion
                ||row.kind>2&&treeExpansionRevision(groupKey(row.source,row.schema))!=groupExpansion)return false;
        return treeRows.enabled(row.key);
    }
    private boolean refreshBranchCurrent(Row row,long sourceRevision,long schemaRevision,long groupRevision){
        if(treeExpansionRevision(row.source.profile.id)!=sourceRevision||!expanded.contains(row.source.profile.id))return false;
        if(row.schema!=null&&(treeExpansionRevision(schemaKey(row.source,row.schema))!=schemaRevision||!expanded.contains(schemaKey(row.source,row.schema))))return false;
        return row.kind<3||treeExpansionRevision(groupKey(row.source,row.schema))==groupRevision&&expanded.contains(groupKey(row.source,row.schema));
    }
    private void requestTreeRead(Row row,Runnable read,boolean restoring){
        final long revision=treeExpansionRevision(row.key);final int sourceRevision=row.source.readIntentRevision,refresh=row.source.treeRefreshRevision;
        final long sourceExpansion=treeExpansionRevision(row.source.profile.id),schemaExpansion=row.schema==null?0:treeExpansionRevision(schemaKey(row.source,row.schema)),groupExpansion=row.schema==null?0:treeExpansionRevision(groupKey(row.source,row.schema));
        final boolean opening=!restoring&&!expanded.contains(row.key);
        final boolean openingSource=row.kind==0&&opening;
        Runnable request=new Runnable(){public void run(){
            if(!treeRequestCurrent(row,revision,sourceRevision,refresh,sourceExpansion,schemaExpansion,groupExpansion,opening,restoring)){
                finishTreeRead(row.source,row.key,revision,sourceRevision,refresh);return;
            }
            if(row.source.busy()){
                row.source.message=activity.getString(R.string.database_workspace_queued_read);renderTree();handler.postDelayed(this,100);return;
            }
            if(restoring&&!row.source.engine.isConnected()&&!row.source.engine.hasReconnectSettings()&&row.source.password==null){finishTreeRead(row.source,row.key,revision,sourceRevision,refresh);return;}
            Runnable connected=()->{
                if(treeRequestCurrent(row,revision,sourceRevision,refresh,sourceExpansion,schemaExpansion,groupExpansion,opening,restoring)
                        &&(!openingSource||row.source.engine.isConnected())){
                    if(openingSource&&expanded.add(row.key)){treeRequestedBranch=row.key;renderTree();}
                    read.run();
                }else finishTreeRead(row.source,row.key,revision,sourceRevision,refresh);
            };
            if(openingSource&&!row.source.engine.isConnected()&&row.source.engine.hasReconnectSettings())connect(row.source,connected);
            else ensureConnected(row.source,connected);
        }};request.run();
    }
    private void objectMenu(View anchor,Row row){new ThemePopupMenu(activity,dark)
        .add(R.string.database_refresh,()->loadTableStructure(row.source,row.table),!row.source.busy()&&"TABLE".equalsIgnoreCase(row.table.type))
        .add(R.string.database_structure_edit,()->showStructure(row.source,row.table),!row.source.busy()&&"TABLE".equalsIgnoreCase(row.table.type))
        .add(R.string.database_export,()->exportMenu(anchor,row.source,row.table,row.schema),!row.source.busy())
        .add(R.string.database_table_drop,()->showDropTable(row.source,row.table),!row.source.busy()&&"TABLE".equalsIgnoreCase(row.table.type)).show(anchor,true);}
    private void schemaMenu(View anchor,Row row){ThemePopupMenu menu=new ThemePopupMenu(activity,dark)
        .add(R.string.database_table_create,()->showCreateTable(row.source,row.schema),!row.source.busy())
        .add(R.string.database_workspace_console,()->openConsole(row.source,row.schema),!row.source.busy())
        .add(R.string.database_export,()->exportMenu(anchor,row.source,null,row.schema),!row.source.busy())
        .add(R.string.database_refresh,()->loadTables(row.source,row.schema),!row.source.busy());
        if(row.kind==1)menu.add(R.string.database_schema_drop,()->showDropSchema(row.source,row.schema),!row.source.busy());menu.show(anchor,true);}
    private static String qualified(DatabaseEngine.Table table){String schema=table.catalog==null||table.catalog.length()==0?table.schema:table.catalog;return(schema==null||schema.length()==0?"":"`"+schema.replace("`","``")+"`.")+"`"+table.name.replace("`","``")+"`";}
    private void click(int id,Runnable callback){sidebar.findViewById(id).setOnClickListener(v->callback.run());}
    private int dp(int value){return(int)(value*activity.getResources().getDisplayMetrics().density+.5f);}
    private int color(int light,int dark){return activity.getResources().getColor(this.dark?dark:light);}
    private Context context(){return new ContextThemeWrapper(activity,dark?R.style.AppThemeDark:R.style.AppTheme);}
    private static String errorText(Throwable error){return error.getMessage()==null?error.getClass().getSimpleName():error.getMessage();}
    private void error(String message){
        if(closed||activity.isFinishing()||activity.isDestroyed())return;
        AlertDialog dialog=AppDialogs.builder(activity,dark).setMessage(message).setPositiveButton(android.R.string.ok,null).show();
        TextView text=(TextView)dialog.findViewById(android.R.id.message);if(text!=null)text.setTextIsSelectable(true);
    }
    private void theme(View view){
        if(view instanceof TextView){((TextView)view).setTextColor(color(R.color.database_workspace_text,R.color.database_workspace_text_dark));((TextView)view).setHintTextColor(color(R.color.database_workspace_muted,R.color.database_workspace_muted_dark));}
        if(view instanceof ImageView)((ImageView)view).setImageTintList(ColorStateList.valueOf(color(R.color.database_workspace_muted,R.color.database_workspace_muted_dark)));
        if(view instanceof android.widget.Button)view.setBackgroundTintList(ColorStateList.valueOf(color(R.color.panel_header_bg,R.color.panel_header_bg_dark)));
        if(view instanceof EditText){view.setBackgroundResource(dark?R.drawable.bg_app_dialog_input_dark:R.drawable.bg_app_dialog_input);view.setBackgroundTintList(null);}
        if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++)theme(((ViewGroup)view).getChildAt(i));
    }
    private final class SqlDocument {
        final Document document;final Source source;String schema;
        final DatabaseSqlConsole console;
        final View root;final com.jide.app.editor.CodeEditorView editor;final TextView note;
        volatile boolean disposed;boolean editing,baselineDirty,freshMetadata;String baseline="",lastExecutionSql;SqlTicket ticket;
        DatabaseQueryResult queryResult;long queryPage,queryPageCount;int queryPageSize=restoreResultPageSize();
        MetadataTicket metadataTicket;
        int metadataGeneration=-1;
        final Map<String,List<DatabaseEngine.Table>> completionTables=new HashMap<>();
        final Map<String,List<DatabaseEngine.Column>> completionColumns=new HashMap<>();
        final Set<String> attemptedSchemas=new HashSet<>(),attemptedColumns=new HashSet<>();
        final Runnable metadataReload=()->loadMetadata();
        Runnable closeAfterOperation;
        boolean choosingSchema;int schemaRequest,schemaSourceRevision;AlertDialog schemaDialog;
        SqlDocument(Document document,Source source,String schema) {
            this.document=document;this.source=source;this.schema=schema;
            console=new DatabaseSqlConsole(activity,dark,new DatabaseSqlConsole.Actions(){
                public void execute(){SqlDocument.this.execute();}
                public void cancel(){cancelQuery();}
                public void changed(){if(!editing)listener.onDocumentChanged(document);scheduleMetadata();}
                public void completeMetadata(){SqlDocument.this.completeMetadata();}
                public void selectSchema(){SqlDocument.this.selectSchema();}
                public void page(int delta){changePage(delta);}
                public void firstPage(){goToPage(0);}
                public void lastPage(){goToPage(queryPageCount-1);}
                public void setPageSize(int size){setResultPageSize(size);}
                public void setPageSize(int size,boolean remember){setResultPageSize(size,remember);}
            });
            root=console.root;editor=console.editor;note=console.note;activate();controls();
        }
        View view(){return root;}
        String text(){return editor.getText();}
        void restore(String text){editing=true;console.restoreText(text);editing=false;baseline="";baselineDirty=!text.isEmpty();}
        boolean dirty(){return baselineDirty||!text().equals(baseline);}
        void activate(){adoptCurrentSchema();console.setContext(source.profile.name,schema);controls();scheduleMetadata();}
        void adoptCurrentSchema(){
            if((schema==null||schema.isEmpty())&&source.currentSchema!=null&&!source.currentSchema.isEmpty())setSchema(source.currentSchema);
            else if(schema!=null&&!schema.isEmpty())source.currentSchema=schema;
        }
        void completeMetadata(){if(schema==null||schema.isEmpty()){selectSchema();return;}attemptedSchemas.clear();attemptedColumns.clear();ensureConnected(source,()->scheduleMetadata());}
        void setSchema(String value){
            schema=value==null?"":value;document.schema=schema;source.currentSchema=schema;
            console.setContext(source.profile.name,schema);controls();invalidateMetadata();listener.onDocumentChanged(document);
        }
        void selectSchema(){
            if(disposed||closed||source.disposed)return;
            supersedeLocalPage();
            if(ticket!=null){note.setText(R.string.database_workspace_busy);return;}
            if(choosingSchema)return;
            choosingSchema=true;controls();schemaSourceRevision=source.readIntentRevision;final int request=++schemaRequest;
            loadSchemaChoices(request);
        }
        void loadSchemaChoices(int request){
            if(disposed||closed||source.disposed||!choosingSchema||request!=schemaRequest)return;
            if(schemaSourceRevision!=source.readIntentRevision){choosingSchema=false;controls();return;}
            if(source.busy()){
                note.setText(R.string.database_workspace_queued_read);handler.postDelayed(()->loadSchemaChoices(request),100);return;
            }
            if(!source.engine.isConnected()&&!source.engine.hasReconnectSettings()){
                // 取消密码/连接流程后，选择器必须仍可再次点击。
                // Password/connect cancellation must leave the selector available for another tap.
                choosingSchema=false;controls();ensureConnected(source,()->{
                    if(!disposed&&!closed&&request==schemaRequest){choosingSchema=true;controls();loadSchemaChoices(request);}
                });return;
            }
            run(source,()->source.engine.schemas(),values->{
                if(disposed||closed||!choosingSchema||request!=schemaRequest)return;
                source.schemas.clear();source.schemas.addAll(values);renderTree();
                if(values.isEmpty()){choosingSchema=false;controls();note.setText(R.string.database_sql_no_schemas);return;}
                String[] names=values.toArray(new String[0]);int checked=values.indexOf(schema);
                schemaDialog=AppDialogs.builder(activity,dark).setTitle(R.string.database_sql_select_schema)
                    .setSingleChoiceItems(names,checked,(dialog,which)->{
                        if(disposed||closed||request!=schemaRequest||which<0||which>=names.length)return;
                        choosingSchema=false;setSchema(names[which]);dialog.dismiss();schemaDialog=null;
                    }).setNegativeButton(R.string.database_cancel,(dialog,which)->{choosingSchema=false;controls();})
                    .setOnCancelListener(dialog->{choosingSchema=false;controls();})
                    .setOnDismissListener(dialog->{if(request==schemaRequest){schemaDialog=null;choosingSchema=false;controls();}}).show();
            },failure->{if(request==schemaRequest){choosingSchema=false;controls();note.setText(errorText(failure));}});
        }
        void applyTheme(){console.applyTheme(dark);activate();}
        void requestClose(Runnable approved){
            if(ticket!=null){
                AppDialogs.builder(activity,dark).setMessage(R.string.database_table_busy_close)
                    .setNegativeButton(R.string.database_cancel,null)
                    .setPositiveButton(R.string.database_table_cancel_close,(d,w)->{closeAfterOperation=()->requestClose(approved);cancelQuery();}).show();
                return;
            }
            if(!dirty()){approved.run();return;}
            AppDialogs.builder(activity,dark).setMessage(R.string.database_workspace_query_close)
                .setNegativeButton(R.string.database_workspace_keep,null)
                .setPositiveButton(R.string.database_workspace_discard,(d,w)->{baseline=text();baselineDirty=false;approved.run();}).show();
        }
        void execute(){
            if(disposed||closed||source.disposed||choosingSchema)return;
            supersedeLocalPage();
            if(ticket!=null)return;
            if(source.busy){note.setText(R.string.database_workspace_busy);return;}
            String previousExecution=lastExecutionSql;lastExecutionSql=text();
            boolean saved;
            try{saved=listener.onConsoleExecutionSaved(document);}catch(RuntimeException failure){saved=false;}
            if(!saved){lastExecutionSql=previousExecution;note.setText(R.string.database_sql_save_failed);return;}
            if(!editor.hasSelection()&&com.jide.app.database.DatabaseSqlLanguage.requiresExplicitSelection(text())){
                note.setText(R.string.database_sql_select_compound);return;
            }
            String sql=console.executionSql();
            if(sql.isEmpty()){note.setText(R.string.database_sql_empty);return;}
            ensureConnected(source,()->executeConnected(sql));
        }
        void executeConnected(String sql){
            if(disposed||closed||source.disposed||choosingSchema||ticket!=null)return;
            if(source.busy){note.setText(R.string.database_workspace_busy);return;}
            adoptCurrentSchema();
            SqlTicket current=new SqlTicket();current.selectedSchema=com.jide.app.database.DatabaseSqlLanguage.selectedSchema(sql);
            ticket=current;documentBusy(source,current,true);controls();note.setText(R.string.database_loading);
            final String executionSchema=schema;final int pageSize=queryPageSize;
            try{source.worker.execute(()->{
                DatabaseEngine.Result value=null;DatabaseQueryResult snapshot=null;Throwable failure=null;
                synchronized(current){if(!current.cancelled){current.started=true;current.thread=Thread.currentThread();}}
                try {
                    if(current.started){snapshot=source.engine.executePaged(sql,pageSize,executionSchema,new File(activity.getCacheDir(),"database/query-results"));value=snapshot.page(0,pageSize);}
                    else throw new java.sql.SQLException(activity.getString(R.string.database_cancelled));
                }catch(Throwable error){failure=error;}
                synchronized(current){current.snapshot=snapshot;current.started=false;current.thread=null;current.finished=true;if(current.cancelled)Thread.interrupted();}
                if(disposed||closed){releaseTicketResult(current);if(closed)return;}
                final DatabaseEngine.Result result=value;final Throwable error=failure;
                handler.post(()->finish(current,result,error));
            });}catch(java.util.concurrent.RejectedExecutionException error){finish(current,null,error);}
        }
        void changePage(int delta){
            if(delta!=0)goToPage(queryPage+delta);
        }
        void supersedeLocalPage(){
            SqlTicket current=ticket;if(current==null||!current.localPage)return;
            synchronized(current){current.cancelled=true;}
            ticket=null;documentBusy(source,current,false);controls();
        }
        void goToPage(long target){
            if(queryResult==null||ticket!=null||disposed||closed||source.disposed||source.busy||choosingSchema
                    ||target<0||target>=queryPageCount||target==queryPage)return;
            loadResultPage(target,queryPageSize);
        }
        void setResultPageSize(int size){
            setResultPageSize(size,false);
        }
        void setResultPageSize(int size,boolean remember){
            DatabaseQueryResult.checkPageSize(size);
            if(disposed||closed||source.disposed||source.busy||choosingSchema||ticket!=null)return;
            if(queryResult==null||size==queryPageSize){queryPageSize=size;if(remember)saveDefaultResultPageSize(size);return;}
            loadResultPage(0,size,remember);
        }
        int restoreResultPageSize(){
            return DatabasePageSizeSettings.restore(activity.getSharedPreferences(DatabasePageSizeSettings.PREFS,Context.MODE_PRIVATE)
                .getInt(DatabasePageSizeSettings.KEY,DatabasePageSizeSettings.DEFAULT_SIZE));
        }
        void saveDefaultResultPageSize(int size){
            activity.getSharedPreferences(DatabasePageSizeSettings.PREFS,Context.MODE_PRIVATE).edit()
                .putInt(DatabasePageSizeSettings.KEY,size).apply();
        }
        void loadResultPage(long page,int size){
            loadResultPage(page,size,false);
        }
        void loadResultPage(long page,int size,boolean remember){
            if(disposed||closed||source.disposed||source.busy||choosingSchema||ticket!=null||queryResult==null)return;
            SqlTicket current=new SqlTicket();current.localPage=true;current.rememberPageSize=remember;current.snapshot=queryResult;
            ticket=current;documentBusy(source,current,true);controls();note.setText(R.string.database_sql_result_loading_page);
            try{source.worker.execute(()->{
                DatabaseEngine.Result value=null;Throwable failure=null;
                synchronized(current){if(!current.cancelled){current.started=true;current.thread=Thread.currentThread();}}
                try{if(current.started)value=current.snapshot.page(page,size);else throw new java.sql.SQLException(activity.getString(R.string.database_cancelled));}
                catch(Throwable error){failure=error;}
                synchronized(current){current.started=false;current.thread=null;current.finished=true;if(current.cancelled)Thread.interrupted();}
                if(closed)return;
                final DatabaseEngine.Result result=value;final Throwable error=failure;handler.post(()->finish(current,result,error));
            });}catch(java.util.concurrent.RejectedExecutionException error){finish(current,null,error);}
        }
        void releaseResult(DatabaseQueryResult result){
            if(result==null)return;Runnable cleanup=()->result.close();
            try{cancelWorker.execute(cleanup);}catch(java.util.concurrent.RejectedExecutionException ignored){Thread worker=new Thread(cleanup,"database-result-cleanup");worker.setDaemon(true);worker.start();}
        }
        void releaseTicketResult(SqlTicket current){
            if(current.localPage)return;DatabaseQueryResult result;
            synchronized(current){result=current.snapshot;current.snapshot=null;}releaseResult(result);
        }
        void finish(SqlTicket current,DatabaseEngine.Result result,Throwable error){
            if(ticket!=current){releaseTicketResult(current);return;}
            synchronized(current){if(current.cancelling&&!current.cancelFinished){current.completion=()->finish(current,result,error);return;}}
            ticket=null;documentBusy(source,current,false);
            if(disposed||closed){releaseTicketResult(current);return;}
            Throwable failure=error;if(current.cancelled&&failure==null)failure=new java.sql.SQLException(activity.getString(R.string.database_cancelled));
            controls();renderTree();
            if(failure!=null){
                releaseTicketResult(current);if(!current.localPage)connectionFailed(source,failure);source.message=current.cancelled?activity.getString(R.string.database_cancelled):errorText(failure);renderTree();
                note.setText(current.cancelled?R.string.database_cancelled:R.string.database_workspace_previous_result);console.appendOutput(source.message,true);
                if(!current.cancelled&&!current.localPage)console.ensureResultHeight();
                if(!current.cancelled){if(!current.localPage&&noDatabaseSelected(failure)){note.setText(R.string.database_sql_schema_required);selectSchema();}else error(errorText(failure));}
            }
            else {
                if(!current.localPage){DatabaseQueryResult old=queryResult;queryResult=current.snapshot;current.snapshot=null;releaseResult(old);if(current.selectedSchema!=null)setSchema(current.selectedSchema);invalidateMetadata();}
                queryPage=result.pageIndex;queryPageCount=result.pageCount;queryPageSize=result.pageSize;if(current.localPage)console.showResultPage(result);else console.showResult(result);
                if(current.localPage&&current.rememberPageSize)saveDefaultResultPageSize(result.pageSize);
            }
            Runnable next=closeAfterOperation;closeAfterOperation=null;if(next!=null)next.run();
        }
        void cancelQuery(){
            SqlTicket current=ticket;if(current==null)return;
            boolean active;
            synchronized(current){if(current.cancelled)return;current.cancelled=true;active=current.started;if(active){current.cancelling=true;current.cancelFinished=false;}}
            note.setText(R.string.database_cancelling);controls();
            if(!active)return;
            cancelWorker.execute(()->{
                try {
                    synchronized(current){if(current.started){if(current.thread!=null)current.thread.interrupt();if(!current.localPage)source.engine.cancel();}}
                } finally {
                    handler.post(()->{
                        synchronized(current){current.cancelFinished=true;Runnable pending=current.completion;current.completion=null;if(pending!=null)pending.run();}
                    });
                }
            });
        }
        void close(){if(disposed)return;disposed=true;closeAfterOperation=null;choosingSchema=false;schemaRequest++;if(schemaDialog!=null){schemaDialog.dismiss();schemaDialog=null;}handler.removeCallbacks(metadataReload);if(metadataTicket!=null)metadataTicket.cancelled=true;cancelQuery();if(ticket!=null)releaseTicketResult(ticket);DatabaseQueryResult old=queryResult;queryResult=null;releaseResult(old);console.close();}
        void controls(){console.setPaging(ticket!=null&&ticket.localPage);console.setBusy(closed||disposed||source.disposed||source.busy||choosingSchema);console.setRunning(ticket!=null&&!ticket.localPage,ticket!=null&&!ticket.localPage&&ticket.cancelled);}
        void resetMetadata(){
            completionTables.clear();completionColumns.clear();attemptedSchemas.clear();attemptedColumns.clear();
            console.setMetadata(java.util.Collections.emptyMap());
        }
        void invalidateMetadata(){freshMetadata=true;if(metadataTicket!=null)metadataTicket.cancelled=true;resetMetadata();scheduleMetadata();}
        void scheduleMetadata(){if(disposed||closed)return;handler.removeCallbacks(metadataReload);handler.postDelayed(metadataReload,300);}
        void loadMetadata(){
            if(disposed||closed||source.disposed||metadataTicket!=null||ticket!=null||source.busy)return;
            if(!source.engine.isConnected()&&!source.engine.hasReconnectSettings())return;
            adoptCurrentSchema();
            if(metadataGeneration!=source.generation){if(metadataGeneration>=0)freshMetadata=true;resetMetadata();metadataGeneration=source.generation;}
            final int generation=source.generation;
            final String currentSchema=schema==null?"":schema;
            final List<String> references=com.jide.app.database.DatabaseSqlLanguage.referencedTables(text());
            final Set<String> scopes=new java.util.LinkedHashSet<>();if(!currentSchema.isEmpty())scopes.add(currentSchema);
            for(String reference:references){int dot=reference.lastIndexOf('.');if(dot>0&&scopes.size()<8)scopes.add(reference.substring(0,dot));}
            // 快照 UI 侧的缓存。补全提供者从不在 UI 线程调用 JDBC。
            // Snapshot UI-owned caches. The completion provider never calls JDBC on the UI thread.
            final Map<String,List<DatabaseEngine.Table>> tables=new HashMap<>(completionTables);
            final Map<String,List<DatabaseEngine.Column>> columns=new HashMap<>(completionColumns);
            for(String scope:scopes)if(!freshMetadata&&!tables.containsKey(scope)&&source.tables.containsKey(scope))tables.put(scope,new ArrayList<>(source.tables.get(scope)));
            final List<String> reads=new ArrayList<>();
            for(String scope:scopes)if(!tables.containsKey(scope)&&attemptedSchemas.add(scope))reads.add(scope);
            final List<DatabaseEngine.Table> columnReads=new ArrayList<>();
            collectColumnReads(references,tables,columns,columnReads);
            publishMetadata(tables,columns,currentSchema);
            if(reads.isEmpty()&&columnReads.isEmpty())return;
            final MetadataTicket current=new MetadataTicket();metadataTicket=current;documentBusy(source,current,true);
            try{source.worker.execute(()->{
                Throwable failure=null;
                try{
                    for(String scope:reads){if(current.cancelled)break;tables.put(scope,source.engine.tables(scope.isEmpty()?null:scope));}
                    // 新发现的表清单也会在首次输入查询时解析字段。
                    // The newly discovered table list also resolves fields on the first typed query.
                    if(!current.cancelled)collectWorkerColumnReads(references,tables,columns,columnReads,currentSchema);
                    for(DatabaseEngine.Table table:columnReads){if(current.cancelled)break;current.columnAttempts.add(tableKey(source,table));columns.put(tableKey(source,table),source.engine.columns(table));}
                }catch(Throwable error){failure=error;}
                final Throwable error=failure;
                handler.post(()->finishMetadata(current,generation,tables,columns,error));
            });}catch(java.util.concurrent.RejectedExecutionException error){finishMetadata(current,generation,tables,columns,error);}
        }
        boolean matchesReference(String reference,DatabaseEngine.Table table,String currentSchema){
            String namespace=table.catalog==null||table.catalog.isEmpty()?table.schema:table.catalog;
            if(reference.indexOf('.')>=0)return reference.equalsIgnoreCase((namespace==null?"":namespace)+"."+table.name);
            return reference.equalsIgnoreCase(table.name)&&(currentSchema.isEmpty()||namespace==null||namespace.isEmpty()||currentSchema.equalsIgnoreCase(namespace));
        }
        void collectColumnReads(List<String> references,Map<String,List<DatabaseEngine.Table>> tables,
                Map<String,List<DatabaseEngine.Column>> columns,List<DatabaseEngine.Table> reads){
            String currentSchema=schema==null?"":schema;
            for(List<DatabaseEngine.Table> values:tables.values())for(DatabaseEngine.Table table:values){
                boolean needed=false;for(String reference:references)if(matchesReference(reference,table,currentSchema)){needed=true;break;}
                String key=tableKey(source,table);
                if(needed&&!freshMetadata&&!columns.containsKey(key)&&source.columns.containsKey(key))columns.put(key,new ArrayList<>(source.columns.get(key)));
                if(needed&&!columns.containsKey(key)&&reads.size()<64&&attemptedColumns.add(key))reads.add(table);
            }
        }
        void collectWorkerColumnReads(List<String> references,Map<String,List<DatabaseEngine.Table>> tables,
                Map<String,List<DatabaseEngine.Column>> columns,List<DatabaseEngine.Table> reads,String currentSchema){
            Set<String> queued=new HashSet<>();for(DatabaseEngine.Table table:reads)queued.add(tableKey(source,table));
            for(List<DatabaseEngine.Table> values:tables.values())for(DatabaseEngine.Table table:values){
                String key=tableKey(source,table);if(columns.containsKey(key)||queued.contains(key)||reads.size()>=64)continue;
                for(String reference:references)if(matchesReference(reference,table,currentSchema)){reads.add(table);queued.add(key);break;}
            }
        }
        void finishMetadata(MetadataTicket current,int generation,Map<String,List<DatabaseEngine.Table>> tables,
                Map<String,List<DatabaseEngine.Column>> columns,Throwable error){
            documentBusy(source,current,false);if(metadataTicket!=current)return;metadataTicket=null;
            if(disposed||closed||source.disposed)return;
            if(current.cancelled||generation!=source.generation){scheduleMetadata();return;}
            completionTables.clear();completionTables.putAll(tables);completionColumns.clear();completionColumns.putAll(columns);
            // 失败的读取由显式补全操作重试，避免形成输入/重试循环。
            // Failed reads are retried by the explicit completion action, avoiding a typing/retry loop.
            attemptedColumns.addAll(current.columnAttempts);
            publishMetadata(tables,columns,schema==null?"":schema);
            if(error!=null){connectionFailed(source,error);console.appendOutput(activity.getString(R.string.database_sql_metadata_unavailable,errorText(error)),false);}
            scheduleMetadata();
        }
        void publishMetadata(Map<String,List<DatabaseEngine.Table>> tables,Map<String,List<DatabaseEngine.Column>> columns,String currentSchema){
            Map<String,List<String>> values=new LinkedHashMap<>();
            for(List<DatabaseEngine.Table> entries:tables.values())for(DatabaseEngine.Table table:entries){
                List<String> names=new ArrayList<>();List<DatabaseEngine.Column> fields=columns.get(tableKey(source,table));if(fields!=null)for(DatabaseEngine.Column field:fields)names.add(field.name);
                String namespace=table.catalog==null||table.catalog.isEmpty()?table.schema:table.catalog;
                if(namespace!=null&&!namespace.isEmpty())values.put(namespace+"."+table.name,names);
                if(currentSchema.isEmpty()||namespace==null||namespace.isEmpty()||currentSchema.equalsIgnoreCase(namespace))values.put(table.name,names);
            }
            console.setMetadata(values);
        }
        void error(String message){AlertDialog dialog=AppDialogs.builder(activity,dark).setMessage(message).setPositiveButton(android.R.string.ok,null).show();TextView text=(TextView)dialog.findViewById(android.R.id.message);if(text!=null)text.setTextIsSelectable(true);}
    }
    private static final class MetadataTicket {volatile boolean cancelled;final Set<String> columnAttempts=new HashSet<>();}
    private static boolean noDatabaseSelected(Throwable error){
        Set<Throwable> seen=java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Throwable,Boolean>());
        while(error!=null&&seen.add(error)){
            if(error instanceof java.sql.SQLException){java.sql.SQLException sql=(java.sql.SQLException)error;if(sql.getErrorCode()==1046||"3D000".equals(sql.getSQLState()))return true;}
            error=error.getCause();
        }return false;
    }
    private static final class SqlTicket {boolean started,finished,cancelled,cancelling,cancelFinished,localPage,rememberPageSize;String selectedSchema;Thread thread;Runnable completion;DatabaseQueryResult snapshot;}
}
