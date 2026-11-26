package com.jide.app.ui;

import com.jide.app.editor.DiagnosticColors;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ReplacementSpan;
import android.view.ContextThemeWrapper;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import com.jide.app.R;
import com.jide.app.database.DatabaseEngine;
import com.jide.app.database.DatabaseSqlLanguage;
import com.jide.app.editor.CodeEditorView;
import com.jide.app.editor.EditorTheme;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class DatabaseSqlConsole {
    interface Actions {
        void execute(); void cancel(); void changed(); void completeMetadata(); void selectSchema();
        void page(int delta); void firstPage(); void lastPage(); void setPageSize(int size);
        default void setPageSize(int size,boolean remember){setPageSize(size);}
    }
    final View root;
    final CodeEditorView editor;
    final TextView note;
    private final Activity activity;
    private final Actions actions;
    private final TextView breadcrumb,output;
    private final LinearLayout header;
    private final ListView results;
    private final DatabaseResultScrollbars scrollbars;
    private Map<String,List<String>> metadata=Collections.emptyMap();
    private DatabaseEngine.Result result;
    private boolean dark,closed,running,cancelled,busy,paging,outputSelected;
    private volatile int diagnosticColor;
    private AlertDialog issueDialog;
    private AlertDialog valueDialog;
    private AlertDialog pageSizeDialog;
    private ThemePopupMenu pageMenu;
    private int pageSizeRequest;
    private Runnable automaticEdit;
    private String previousText="";

    DatabaseSqlConsole(Activity activity,boolean dark,Actions actions) {
        this.activity=activity;this.dark=dark;this.actions=actions;
        root=LayoutInflater.from(context()).inflate(R.layout.database_workspace_sql,null,false);
        editor=(CodeEditorView)root.findViewById(R.id.database_workspace_sql_editor);
        note=(TextView)root.findViewById(R.id.database_workspace_sql_status);
        breadcrumb=(TextView)root.findViewById(R.id.database_workspace_sql_source);
        output=(TextView)root.findViewById(R.id.database_sql_output);
        header=(LinearLayout)root.findViewById(R.id.database_workspace_sql_header);
        results=(ListView)root.findViewById(R.id.database_workspace_sql_results);
        scrollbars=(DatabaseResultScrollbars)root.findViewById(R.id.database_sql_result_scrollbars);
        scrollbars.bind((DatabaseResultScrollView)root.findViewById(R.id.database_sql_result_scroll),results);
        editor.setSaveEnabled(false);editor.setLanguageByName("SQL");editor.setGutterPinned(true);editor.setParameterInfoEnabled(false);
        editor.setTextSizePx(13*activity.getResources().getDisplayMetrics().scaledDensity);
        // 在第一次按键之前先建好首个空行与行号槽。
        // Build the first empty line and gutter before the first keystroke.
        editor.setText("");
        editor.setCompletionEnabled(true);editor.setCompletionCaseSensitive(false);
        editor.setCompletionProvider((prefix,line,col)->DatabaseSqlLanguage.complete(editor.getText(),editor.getCursorOffset(),metadata));
        editor.setDiagnosticsProvider((text,sink)->{
            for(DatabaseSqlLanguage.Issue issue:DatabaseSqlLanguage.analyze(text)){
                int[] pos=position(text,issue.start);int end=issue.end;
                int newline=text.indexOf('\n',issue.start);if(newline>=0)end=Math.min(end,newline);
                sink.add(new CodeEditorView.Decoration(pos[0],pos[1],pos[1]+Math.max(1,end-issue.start),
                        CodeEditorView.DECO_SQUIGGLE,diagnosticColor,issue.message));
            }
        });
        editor.setOnSmartFixListener((view,start,end)->showIssues());
        bindEditorActions();click(R.id.database_workspace_sql_cancel,actions::cancel);
        click(R.id.database_sql_undo,()->{editor.undo();controls();});click(R.id.database_sql_redo,()->{editor.redo();controls();});
        click(R.id.database_workspace_sql_source,actions::selectSchema);
        bindPagingActions();
        click(R.id.database_sql_result_tab,()->selectOutput(false));click(R.id.database_sql_output_tab,()->selectOutput(true));
        note.setText(R.string.database_sql_ready);output.setText(R.string.database_result_empty);applyTheme(dark);
    }
    private void bindEditorActions(){
        editor.setOnTextChangedListener(this::textChanged);
        editor.setOnDiagnosticsChangedListener(()->{if(!closed)controls();});
        editor.setOnCursorChangeListener((line,column)->{if(!closed)controls();});
        editor.setOnKeyListener((v,key,event)->{
            if(closed||event.getAction()!=KeyEvent.ACTION_DOWN||!event.isCtrlPressed())return false;
            if(key==KeyEvent.KEYCODE_ENTER){execute();return true;}
            if(key==KeyEvent.KEYCODE_SPACE){actions.completeMetadata();editor.showCompletion();return true;}
            return false;
        });
        click(R.id.database_workspace_sql_run,this::execute);
    }
    private void bindPagingActions(){
        click(R.id.database_sql_page_first,actions::firstPage);click(R.id.database_sql_page_last,actions::lastPage);
        click(R.id.database_sql_page_previous,()->actions.page(-1));click(R.id.database_sql_page_next,()->actions.page(1));
        click(R.id.database_sql_page_more,this::showPageMenu);
    }
    private void execute(){
        controls();
        if(root.findViewById(R.id.database_workspace_sql_run).isEnabled())actions.execute();
    }
    private void textChanged(){
        if(closed)return;
        final String before=previousText,snapshot=editor.getText();previousText=snapshot;
        if(automaticEdit!=null)editor.removeCallbacks(automaticEdit);
        if(editor.isRestoringHistory()){
            automaticEdit=null;controls();actions.changed();return;
        }
        automaticEdit=()->{
            automaticEdit=null;
            if(closed||!editor.isShown()||!editor.isFocused()||editor.hasSelection()
                    ||editor.hasComposingText()||!snapshot.equals(editor.getText()))return;
            int cursor=editor.getCursorOffset();
            DatabaseSqlLanguage.Issue fix=DatabaseSqlLanguage.automaticCorrection(before,snapshot,cursor);
            if(fix==null)return;
            String replacement=snapshot.substring(0,fix.start)+fix.replacement+snapshot.substring(fix.end);
            if(editor.applyQuickFix(snapshot,replacement,cursor+fix.replacement.length()-(fix.end-fix.start)))
                previousText=editor.getText();
        };
        editor.post(automaticEdit);controls();actions.changed();
    }
    void restoreText(String text){
        if(closed)return;
        if(automaticEdit!=null)editor.removeCallbacks(automaticEdit);automaticEdit=null;
        editor.setText(text);previousText=editor.getText();controls();
    }
    String executionSql(){return executionSql(editor.getText(),editor.hasSelection()?editor.getSelectedText():null,editor.getCursorOffset());}
    static String executionSql(String text,String selection,int cursor){
        if(selection!=null&&!selection.isEmpty())return selection.trim();
        int[] range=DatabaseSqlLanguage.statementAt(text,cursor);return text.substring(range[0],range[1]).trim();
    }
    static int[] position(String text,int offset){
        int line=0,start=0,limit=Math.min(Math.max(offset,0),text.length());
        for(int i=0;i<limit;i++)if(text.charAt(i)=='\n'){line++;start=i+1;}
        return new int[]{line,limit-start};
    }
    void setContext(String source,String schema){
        SpannableString text=new SpannableString(source+"  /  "+(schema==null||schema.isEmpty()?activity.getString(R.string.database_sql_select_schema):schema)+"  ▾");
        text.setSpan(new ExpandMarkerSpan(),text.length()-1,text.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        breadcrumb.setText(text);
    }
    private static final class ExpandMarkerSpan extends ReplacementSpan {
        private static final String MARKER="▾";
        private final Paint markerPaint=new Paint();
        private final android.graphics.Rect bounds=new android.graphics.Rect();
        private void prepare(Paint paint){markerPaint.set(paint);markerPaint.setTextSize(paint.getTextSize()*1.5f);}
        @Override public int getSize(Paint paint,CharSequence text,int start,int end,Paint.FontMetricsInt metrics){
            // 为更宽的标记留出空间，同时不改变文本的行高与基线。
            // Reserve the wider marker without changing the text's line height or baseline.
            if(metrics!=null)paint.getFontMetricsInt(metrics);
            prepare(paint);return (int)Math.ceil(markerPaint.measureText(MARKER));
        }
        @Override public void draw(Canvas canvas,CharSequence text,int start,int end,float x,int top,int y,int bottom,Paint paint){
            prepare(paint);markerPaint.getTextBounds(MARKER,0,MARKER.length(),bounds);
            Paint.FontMetricsInt metrics=paint.getFontMetricsInt();
            float center=y+(metrics.ascent+metrics.descent)/2f;
            canvas.drawText(MARKER,x,center-(bounds.top+bounds.bottom)/2f,markerPaint);
        }
    }
    void setMetadata(Map<String,List<String>> values){
        Map<String,List<String>> copy=new LinkedHashMap<>();
        for(Map.Entry<String,List<String>> entry:values.entrySet())copy.put(entry.getKey(),Collections.unmodifiableList(new ArrayList<>(entry.getValue())));
        metadata=Collections.unmodifiableMap(copy);
        if(!closed&&editor.isCompletionOpen()&&editor.isShown()&&editor.isFocused())editor.showCompletion();
    }
    void setRunning(boolean busy,boolean cancelling){if(closed)return;if(busy)dismissPageSizeDialog();running=busy;cancelled=cancelling;controls();}
    void setBusy(boolean busy){if(closed)return;if(busy)dismissPageSizeDialog();this.busy=busy;controls();}
    void setPaging(boolean paging){if(closed)return;if(paging)dismissPageSizeDialog();this.paging=paging;controls();}
    private void controls(){
        boolean available=!closed&&!running&&!busy;
        enabled(R.id.database_workspace_sql_run,available&&!executionSql().isEmpty());
        enabled(R.id.database_workspace_sql_cancel,!closed&&running&&!cancelled);
        enabled(R.id.database_workspace_sql_source,available);
        enabled(R.id.database_sql_undo,!closed&&editor.canUndo());enabled(R.id.database_sql_redo,!closed&&editor.canRedo());
        boolean paged=result!=null&&result.updateCount<0&&result.paged&&result.pageCount>0;
        root.findViewById(R.id.database_sql_paging).setVisibility(paged&&!outputSelected?View.VISIBLE:View.GONE);
        enabled(R.id.database_sql_page_first,available&&!paging&&paged&&result.hasPrevious);
        enabled(R.id.database_sql_page_previous,available&&!paging&&paged&&result.hasPrevious);
        enabled(R.id.database_sql_page_next,available&&!paging&&paged&&result.hasNext);
        enabled(R.id.database_sql_page_last,available&&!paging&&paged&&result.hasNext);
        enabled(R.id.database_sql_page_more,available&&!paging&&paged);
        if(paged){
            ((TextView)root.findViewById(R.id.database_sql_page_label)).setText(activity.getString(R.string.database_sql_page_position,result.pageIndex+1,Math.max(1,result.pageCount)));
        }
    }
    private void showPageMenu(){
        if(closed||running||busy||paging||result==null||!result.paged||result.updateCount>=0||result.pageCount==0
                ||!root.isShown()||activity.isFinishing()||activity.isDestroyed())return;
        final DatabaseEngine.Result shown=result;
        dismissPageSizeDialog();final int request=pageSizeRequest;
        pageMenu=new ThemePopupMenu(activity,dark)
            .add(R.string.database_table_rows_count,()->{if(request==pageSizeRequest&&result==shown)choosePageSize();});
        pageMenu.showAbove(root.findViewById(R.id.database_sql_page_more),true);
    }
    private void choosePageSize(){
        if(closed||running||busy||paging||result==null||!result.paged||result.updateCount>=0||result.pageCount==0
                ||!root.isShown()||activity.isFinishing()||activity.isDestroyed())return;
        final DatabaseEngine.Result shown=result;
        dismissPageSizeDialog();final int request=pageSizeRequest;
        pageSizeDialog=DatabasePageSizeDialog.show(activity,dark,shown.pageSize,(size,remember)->{
            if(request!=pageSizeRequest||closed||running||busy||paging||result!=shown||!DatabasePageSizeSettings.valid(size)
                    ||!root.isShown()||activity.isFinishing()||activity.isDestroyed())return;
            dismissPageSizeDialog();
            if(size!=shown.pageSize||remember)actions.setPageSize(size,remember);
        });
    }
    private void dismissPageSizeDialog(){++pageSizeRequest;if(pageSizeDialog!=null){pageSizeDialog.dismiss();pageSizeDialog=null;}if(pageMenu!=null){pageMenu.dismiss();pageMenu=null;}}
    void appendOutput(String text,boolean show){
        String before=output.getText().toString();String value=before+"\n\n"+text;
        output.setText(value.length()>32768?value.substring(value.length()-32768):value);
        if(show)selectOutput(true);
    }
    private void selectOutput(boolean selected){
        outputSelected=selected;root.findViewById(R.id.database_sql_output_scroll).setVisibility(selected?View.VISIBLE:View.GONE);
        root.findViewById(R.id.database_sql_result_scroll).setVisibility(selected?View.GONE:View.VISIBLE);
        scrollbars.setVisibility(selected?View.GONE:View.VISIBLE);
        for(int id:new int[]{R.id.database_sql_result_tab,R.id.database_sql_output_tab}){
            boolean active=(id==R.id.database_sql_output_tab)==selected;
            TextView tab=(TextView)root.findViewById(id);tab.setSelected(active);
            tab.setTextColor(active?color(R.color.database_table_cell_focus,R.color.database_table_cell_focus_dark):color(R.color.database_table_muted,R.color.database_table_muted_dark));
            tab.setTypeface(null,active?Typeface.BOLD:Typeface.NORMAL);
            tab.setBackground(new RippleDrawable(ColorStateList.valueOf((color(R.color.database_table_cell_focus,R.color.database_table_cell_focus_dark)&0x00ffffff)|0x22000000),
                    null,new ColorDrawable(android.graphics.Color.WHITE)));
        }
        ((AnimatedTabBar)root.findViewById(R.id.database_sql_result_tabs)).setSelection(selected?1:0,
                color(R.color.database_table_cell_focus,R.color.database_table_cell_focus_dark),color(R.color.database_table_border,R.color.database_table_border_dark));
        controls();
    }
    private void showIssues(){
        if(closed)return;final String snapshot=editor.getText();final List<DatabaseSqlLanguage.Issue> issues=DatabaseSqlLanguage.analyze(snapshot);
        if(issueDialog!=null)issueDialog.dismiss();
        if(issues.isEmpty()){issueDialog=AppDialogs.builder(context()).setMessage(R.string.database_sql_no_issues).setPositiveButton(android.R.string.ok,null).show();return;}
        String[] labels=new String[issues.size()];for(int i=0;i<labels.length;i++)labels[i]=activity.getString(R.string.database_sql_issue_line,position(snapshot,issues.get(i).start)[0]+1,issues.get(i).message);
        issueDialog=AppDialogs.builder(context()).setTitle(R.string.database_sql_problems).setItems(labels,(dialog,which)->{
            if(closed)return;DatabaseSqlLanguage.Issue issue=issues.get(which);
            if(!snapshot.equals(editor.getText())){note.setText(R.string.database_sql_stale_fix);return;}
            editor.setSelectionOffsets(issue.start,issue.end);editor.requestFocus();
            if(issue.replacement==null)return;
            issueDialog=AppDialogs.builder(context()).setMessage(issue.message)
                .setNegativeButton(R.string.database_cancel,null)
                .setPositiveButton(R.string.database_sql_apply_fix,(d,w)->applyFix(snapshot,issue)).show();
        }).setNegativeButton(R.string.database_cancel,null).show();
    }
    void applyFix(String snapshot,DatabaseSqlLanguage.Issue issue){
        if(closed)return;
        if(!snapshot.equals(editor.getText())||issue.start<0||issue.end>snapshot.length()||issue.start>issue.end||issue.replacement==null){note.setText(R.string.database_sql_stale_fix);return;}
        String replacement=snapshot.substring(0,issue.start)+issue.replacement+snapshot.substring(issue.end);
        if(!editor.applyQuickFix(snapshot,replacement,issue.start+issue.replacement.length()))note.setText(R.string.database_sql_stale_fix);
        editor.requestFocus();
    }
    void showResult(DatabaseEngine.Result value){dismissPageSizeDialog();result=value;renderResult();selectOutput(value.updateCount>=0||value.paged&&value.pageCount==0);appendOutput(note.getText().toString(),false);ensureResultHeight();}
    void showResultPage(DatabaseEngine.Result value){dismissPageSizeDialog();result=value;renderResult();controls();}
    void ensureResultHeight(){
        if(closed)return;
        View split=root.findViewById(R.id.database_sql_split_layout);
        if(split instanceof DatabaseSqlSplitLayout)((DatabaseSqlSplitLayout)split).ensureResultMinimumHeight();
    }
    private void renderResult(){
        header.removeAllViews();results.setAdapter(null);scrollbars.contentChanged();if(result==null)return;
        if(valueDialog!=null){valueDialog.dismiss();valueDialog=null;}
        if(result.updateCount>=0){note.setText(activity.getString(R.string.database_updated,result.updateCount,result.elapsedMillis));return;}
        if(result.paged&&result.pageCount==0){note.setText(activity.getString(R.string.database_sql_completed,result.elapsedMillis));return;}
        long first=result.rows.isEmpty()?0:result.rowOffset+1,last=result.rowOffset+result.rows.size();
        note.setText(activity.getString(R.string.database_sql_page_summary,first,last,result.totalRows,result.elapsedMillis)
                +(result.truncated?activity.getString(R.string.database_sql_value_preview):""));
        final DatabaseEngine.Result data=result;final int[] widths=new int[data.columns.size()+1];
        Paint measure=new Paint(Paint.ANTI_ALIAS_FLAG);measure.setTypeface(Typeface.MONOSPACE);measure.setTextSize(12*activity.getResources().getDisplayMetrics().scaledDensity);
        long largest=Math.max(1,Math.max(last,data.totalRows));
        widths[0]=Math.max(dp(28),(int)Math.ceil(measure.measureText(String.valueOf(largest)))+2*dp(4)+Math.max(1,dp(1)));
        for(int c=0;c<data.columns.size();c++){
            float width=measure.measureText(data.columns.get(c));for(List<String> row:data.rows){String text=row.get(c);if(text==null)text="NULL";width=Math.max(width,measure.measureText(text.substring(0,Math.min(512,text.length())).replace('\n','↵')));}
            widths[c+1]=Math.min(dp(280),Math.max(dp(80),(int)Math.ceil(width)+dp(16)));
        }
        List<String> labels=new ArrayList<>();labels.add("#");labels.addAll(data.columns);header.addView(row(labels,widths,true,null,data.columns));
        int total=0;for(int width:widths)total+=width;ViewGroup.LayoutParams params=results.getLayoutParams();params.width=total;results.setLayoutParams(params);
        results.setDivider(new android.graphics.drawable.ColorDrawable(color(R.color.database_table_border,R.color.database_table_border_dark)));results.setDividerHeight(Math.max(1,dp(1)));
        results.setAdapter(new BaseAdapter(){
            public int getCount(){return data.rows.size();}public Object getItem(int p){return data.rows.get(p);}public long getItemId(int p){return p;}
            public View getView(int p,View recycled,ViewGroup parent){List<String> values=new ArrayList<>();values.add(String.valueOf(data.rowOffset+p+1));values.addAll(data.rows.get(p));return row(values,widths,false,recycled,data.columns);}
        });
        root.findViewById(R.id.database_sql_result_scroll).scrollTo(0,0);results.setSelection(0);scrollbars.contentChanged();
    }
    private View row(List<String> values,int[] widths,boolean headings,View recycled,List<String> columns){
        LinearLayout row=recycled instanceof LinearLayout?(LinearLayout)recycled:new LinearLayout(activity);row.setOrientation(LinearLayout.HORIZONTAL);
        if(row.getChildCount()!=widths.length){row.removeAllViews();for(int width:widths)row.addView(new TextView(context()),new LinearLayout.LayoutParams(width,dp(28)));}
        for(int i=0;i<widths.length;i++){
            TextView cell=(TextView)row.getChildAt(i);String text=values.get(i);cell.setText(text==null?"NULL":text.replace('\n','↵'));
            cell.setLayoutParams(new LinearLayout.LayoutParams(widths[i],dp(28)));cell.setSingleLine(true);cell.setTextSize(12);
            cell.setEllipsize(i==0?null:android.text.TextUtils.TruncateAt.END);
            cell.setGravity(android.view.Gravity.CENTER_VERTICAL|(i==0?android.view.Gravity.RIGHT:android.view.Gravity.LEFT));
            int padding=dp(i==0?4:8);cell.setPadding(padding,0,padding,0);
            final String field=i>0?columns.get(i-1):null,value=text==null?"NULL":text;
            cell.setOnClickListener(headings||i==0?null:v->showValue(field,value));
            cell.setTypeface(Typeface.MONOSPACE,headings?Typeface.BOLD:text==null?Typeface.ITALIC:Typeface.NORMAL);
            cell.setTextColor(color(text==null?R.color.database_table_muted:R.color.database_table_text,text==null?R.color.database_table_muted_dark:R.color.database_table_text_dark));
            cell.setBackground(new ResultBackground(headings||i==0));
        }return row;
    }
    private void showValue(String field,String value){
        if(closed)return;if(valueDialog!=null)valueDialog.dismiss();
        valueDialog=AppDialogs.builder(context()).setTitle(field).setMessage(value)
                .setNeutralButton(android.R.string.copy,(dialog,which)->{
                    if(closed)return;
                    ClipboardManager clipboard=(ClipboardManager)activity.getSystemService(Context.CLIPBOARD_SERVICE);
                    if(clipboard!=null)clipboard.setPrimaryClip(ClipData.newPlainText(field,value));
                }).setPositiveButton(android.R.string.ok,null).show();
        TextView text=(TextView)valueDialog.findViewById(android.R.id.message);if(text!=null)text.setTextIsSelectable(true);
    }
    void applyTheme(boolean dark){
        if(closed)return;
        this.dark=dark;diagnosticColor=DiagnosticColors.ERROR;
        if(issueDialog!=null){issueDialog.dismiss();issueDialog=null;}
        if(valueDialog!=null){valueDialog.dismiss();valueDialog=null;}dismissPageSizeDialog();
        editor.setThemeKind(dark?EditorTheme.THEME_DARK:EditorTheme.THEME_LIGHT);
        root.setBackgroundColor(color(R.color.database_table_surface,R.color.database_table_surface_dark));tint(root);
        for(int id:new int[]{R.id.database_sql_actions,R.id.database_sql_result_tabs,R.id.database_sql_paging,R.id.database_workspace_sql_status,R.id.database_sql_splitter})root.findViewById(id).setBackgroundColor(color(R.color.database_table_toolbar,R.color.database_table_toolbar_dark));
        for(int id:new int[]{R.id.database_sql_top_line,R.id.database_sql_split_line,R.id.database_sql_result_line,R.id.database_sql_status_line})root.findViewById(id).setBackgroundColor(color(R.color.database_table_border,R.color.database_table_border_dark));
        GradientDrawable handle=new GradientDrawable();handle.setColor(color(R.color.database_table_muted,R.color.database_table_muted_dark));handle.setCornerRadius(dp(2));root.findViewById(R.id.database_sql_split_handle).setBackground(handle);
        IconButtonStyle.applyTree(root,dark);scrollbars.setTheme(dark);
        if(result!=null)renderResult();selectOutput(outputSelected);controls();
    }
    void close(){if(closed)return;closed=true;controls();if(automaticEdit!=null)editor.removeCallbacks(automaticEdit);automaticEdit=null;if(issueDialog!=null)issueDialog.dismiss();if(valueDialog!=null)valueDialog.dismiss();dismissPageSizeDialog();scrollbars.close();editor.closeCompletion();editor.disposeBackgroundWork();}
    private void tint(View view){
        if(view.getId()==R.id.database_workspace_sql_source)
            view.setBackgroundResource(dark?R.drawable.bg_search_button_dark:R.drawable.bg_search_button);
        if("sql_toolbar_divider".equals(view.getTag()))view.setBackgroundColor(color(R.color.database_table_border,R.color.database_table_border_dark));
        if(view instanceof TextView)((TextView)view).setTextColor(color(R.color.database_table_text,R.color.database_table_text_dark));
        tintEnabled(view);
        if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++)tint(((ViewGroup)view).getChildAt(i));
    }
    private void enabled(int id,boolean enabled){
        View view=root.findViewById(id);view.setEnabled(enabled);view.setAlpha(enabled?1f:ToolbarTheme.DISABLED_ALPHA);
        tintEnabled(view);
    }
    private void tintEnabled(View view){
        if(view instanceof ImageView){
            boolean enabled=view.isEnabled();int id=view.getId();
            int light=enabled?R.color.database_table_text:R.color.database_table_muted,dark=enabled?R.color.database_table_text_dark:R.color.database_table_muted_dark;
            if(id==R.id.database_workspace_sql_run){
                light=enabled?R.color.database_sql_run:R.color.database_sql_run_disabled;
                dark=enabled?R.color.database_sql_run_dark:R.color.database_sql_run_disabled_dark;
                // 禁用着色已经表达了状态，不要再额外淡化一次。
                // The disabled tint already expresses its state; avoid fading it a second time.
                view.setAlpha(1f);
            }
            ((ImageView)view).setImageTintList(ColorStateList.valueOf(color(light,dark)));
        }
    }
    private void click(int id,Runnable action){root.findViewById(id).setOnClickListener(v->{if(!closed)action.run();});}
    private Context context(){return AppDialogs.context(activity,dark);}
    private int dp(int value){return(int)(value*activity.getResources().getDisplayMetrics().density+.5f);}
    private int color(int light,int dark){return activity.getResources().getColor(this.dark?dark:light);}
    private final class ResultBackground extends Drawable {
        final Paint paint=new Paint();final boolean heading;ResultBackground(boolean heading){this.heading=heading;}
        public void draw(Canvas canvas){paint.setColor(color(heading?R.color.database_table_header:R.color.database_table_surface,heading?R.color.database_table_header_dark:R.color.database_table_surface_dark));canvas.drawRect(getBounds(),paint);paint.setColor(color(R.color.database_table_border,R.color.database_table_border_dark));canvas.drawRect(getBounds().right-Math.max(1,dp(1)),getBounds().top,getBounds().right,getBounds().bottom,paint);}
        public void setAlpha(int value){}public void setColorFilter(ColorFilter filter){}public int getOpacity(){return PixelFormat.OPAQUE;}
    }
}
