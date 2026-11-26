package com.jide.app.database;

import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class DatabaseTableEdits {
    public enum Kind { INSERT, UPDATE, DELETE }
    public static final class Change {
        public final Kind kind;
        public final DatabaseTableData.Row original;
        public final Map<String, Object> values;
        Change(Kind kind, DatabaseTableData.Row row, Map<String, Object> values) {
            this.kind = kind; original = row;
            this.values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
        }
    }
    public final DatabaseEngine.Table table;
    public final List<DatabaseEngine.Column> columns;
    public final boolean readOnly;
    final Object sessionToken;
    private final List<DatabaseTableData.Row> originalRows;
    private final List<Change> staged = new ArrayList<>();
    private final ArrayDeque<Undo> history = new ArrayDeque<>();
    private final ArrayDeque<Undo> redos = new ArrayDeque<>();
    /**
     * 每次操作只改动一行草稿；保留它原来的对象与精确位置。
     * Only one row draft changes per operation; keep its prior object and exact position.
     */
    private static final class Undo {
        final Change before,after;
        final int beforeIndex, afterIndex;
        Undo(Change before, int beforeIndex, Change after, int afterIndex) {
            this.before = before; this.after=after; this.beforeIndex = beforeIndex; this.afterIndex = afterIndex;
        }
    }
    private long revision;
    private boolean submitting;
    public DatabaseTableEdits(DatabaseTableData.Page page) {
        if (page == null) throw new IllegalArgumentException("请先加载表数据");
        table = page.table; columns = page.columns; readOnly = page.readOnly;
        sessionToken = page.sessionToken;
        originalRows = page.rows;
    }
    private void writable() {
        if (submitting) throw new IllegalArgumentException("正在提交，请等待事务结束");
        if (readOnly) throw new IllegalArgumentException("视图或没有可用主键的表仅支持查看");
    }
    private DatabaseEngine.Column column(String name) {
        for (DatabaseEngine.Column column : columns) if (column.name.equals(name)) return column;
        throw new IllegalArgumentException("未知列: " + name);
    }
    private void row(DatabaseTableData.Row row) {
        writable();
        if (row == null || !originalRows.contains(row) || !row.editable || !DatabaseTableData.sameTable(table, row.table) || row.cells.size() != columns.size())
            throw new IllegalArgumentException("此行包含截断值、无法编辑的数据或无效主键，仅支持查看");
    }
    public synchronized boolean stageUpdate(DatabaseTableData.Row row, String name, String input, boolean nullValue) {
        row(row);
        DatabaseEngine.Column column = column(name);
        if (!column.editable) throw new IllegalArgumentException(column.readOnlyReason);
        int index = columns.indexOf(column);
        if (!row.cells.get(index).editable) throw new IllegalArgumentException("此单元格仅支持查看");
        Object parsed = DatabaseTableData.parse(column, input, nullValue);
        Map<String, Object> values = new LinkedHashMap<>();
        Change previous=null;int previousIndex=-1;
        for (int i = staged.size() - 1; i >= 0; i--) {
            Change change = staged.get(i);
            if (change.original == row) {
                if (change.kind == Kind.DELETE) throw new IllegalArgumentException("此行已暂存删除");
                values.putAll(change.values);previous=change;previousIndex=i;break;
            }
        }
        if(sameValue(parsed,row.cells.get(index).value))values.remove(name);
        else values.put(name,parsed);
        if(previous==null&&values.isEmpty()||previous!=null&&sameValues(previous.values,values))return false;
        Change next=values.isEmpty()?null:new Change(Kind.UPDATE,row,values);
        stage(previous,previousIndex,next,next==null?-1:previousIndex<0?staged.size():previousIndex);
        return true;
    }
    private static boolean sameValue(Object one,Object two){
        if(one==null||two==null)return one==two;
        if(one instanceof Number&&two instanceof Number)
            return new java.math.BigDecimal(one.toString()).compareTo(new java.math.BigDecimal(two.toString()))==0;
        return one.equals(two);
    }
    private static boolean sameValues(Map<String,Object> one,Map<String,Object> two){
        if(!one.keySet().equals(two.keySet()))return false;
        for(String key:one.keySet())if(!sameValue(one.get(key),two.get(key)))return false;
        return true;
    }
    public synchronized void stageDelete(DatabaseTableData.Row row) {
        row(row);
        Change previous=null;int previousIndex=-1;
        for (int i = staged.size() - 1; i >= 0; i--) if (staged.get(i).original == row) {
            previous=staged.get(i);previousIndex=i;break;
        }
        if(previous!=null&&previous.kind==Kind.DELETE)return;
        stage(previous,previousIndex,new Change(Kind.DELETE,row,Collections.emptyMap()),
                staged.size()-(previous==null?0:1));
    }
    public synchronized void stageInsert(Map<String, String> inputs, Set<String> nullColumns) {
        writable();
        Change insertion=new Change(Kind.INSERT,null,insertValues(inputs,nullColumns));
        stage(null,-1,insertion,staged.size());
    }
    /**
     * 只替换对话框选中的、仍然有效的插入项，不丢失其他草稿。
     * Replaces only the still-current insertion selected by the dialog, without losing other
     * drafts.
     */
    public synchronized boolean replaceInsert(Change insertion, Map<String, String> inputs, Set<String> nullColumns) {
        writable();
        int index = staged.indexOf(insertion);
        if (insertion == null || insertion.kind != Kind.INSERT || index < 0)
            throw new IllegalArgumentException("此新增行已更改或已撤销，请重新打开");
        Map<String, Object> values = insertValues(inputs, nullColumns);
        if (sameValues(insertion.values, values)) return false;
        stage(insertion,index,new Change(Kind.INSERT,null,values),index);
        return true;
    }
    private void stage(Change before,int beforeIndex,Change after,int afterIndex) {
        if(before!=null)staged.remove(beforeIndex);
        if(after!=null)staged.add(afterIndex,after);
        history.push(new Undo(before,beforeIndex,after,afterIndex));
        redos.clear();
        revision++;
    }
    private Map<String, Object> insertValues(Map<String, String> inputs, Set<String> nullColumns) {
        Map<String, Object> values = new LinkedHashMap<>();
        if (inputs != null) for (Map.Entry<String, String> input : inputs.entrySet()) {
            DatabaseEngine.Column column = column(input.getKey());
            if (!column.editable) throw new IllegalArgumentException(column.name + " 由数据库生成或仅支持预览");
            values.put(column.name, DatabaseTableData.parse(column, input.getValue(), nullColumns != null && nullColumns.contains(column.name)));
        }
        if (nullColumns != null) for (String name : nullColumns) {
            DatabaseEngine.Column column = column(name);
            if (!column.editable) throw new IllegalArgumentException(column.name + " 由数据库生成或仅支持预览");
            values.put(name, DatabaseTableData.parse(column, null, true));
        }
        // 省略表示 DEFAULT，而不是空字符串或客户端求值的表达式。
        // 没有显式默认值的可空列可以省略，NULL 由服务端补上。
        // Omission is DEFAULT, not an empty string or client-evaluated expression. A nullable
        // column without an explicit default may be omitted; the server supplies its NULL.
        for(DatabaseEngine.Column column:columns)if(column.requiredForInsert&&!values.containsKey(column.name))
            throw new IllegalArgumentException(column.name+" 不允许 NULL 且没有默认值，请填写该字段");
        return values;
    }
    public synchronized int pendingCount() { return staged.size(); }
    public synchronized List<Change> changes() { return Collections.unmodifiableList(new ArrayList<>(staged)); }
    public synchronized boolean canUndo() { return !submitting&&!history.isEmpty(); }
    public synchronized boolean canRedo() { return !submitting&&!redos.isEmpty(); }
    /**
     * 精确还原最近一次成功的本地操作，包括回到原始值。
     * Restore exactly the last successful local operation, including a return to original values.
     */
    public synchronized boolean undo() {
        if (submitting) throw new IllegalArgumentException("正在提交，请等待事务结束");
        if(history.isEmpty())return false;
        Undo undo=history.pop();
        if(undo.afterIndex>=0)staged.remove(undo.afterIndex);
        if(undo.before!=null)staged.add(undo.beforeIndex,undo.before);
        redos.push(undo);
        revision++;
        return true;
    }
    /**
     * 用原来的草稿标识与位置重新应用最近撤销的操作。
     * Reapply the last undone operation with its original draft identity and position.
     */
    public synchronized boolean redo() {
        if (submitting) throw new IllegalArgumentException("正在提交，请等待事务结束");
        if(redos.isEmpty())return false;
        Undo redo=redos.pop();
        if(redo.before!=null)staged.remove(redo.beforeIndex);
        if(redo.after!=null)staged.add(redo.afterIndex,redo.after);
        history.push(redo);
        revision++;
        return true;
    }
    public synchronized void revert() {
        if (submitting) throw new IllegalArgumentException("正在提交，请等待事务结束");
        staged.clear(); history.clear(); redos.clear(); revision++;
    }
    synchronized long revision() { return revision; }
    synchronized List<Change> beginSubmission() {
        writable(); submitting = true;
        return new ArrayList<>(staged);
    }
    synchronized void finishSubmission(boolean success) {
        if (success) { staged.clear(); history.clear(); redos.clear(); revision++; }
        submitting = false;
    }
}
