package com.jide.app.ui;

import com.jide.app.database.DatabaseTableStructure;
import java.util.ArrayList;
import java.util.List;

final class DatabaseStructureObjectEdits {
    static final class Draft {
        final DatabaseTableStructure.SchemaObject original;
        DatabaseTableStructure.SchemaObject value;
        boolean deleted;
        Draft(DatabaseTableStructure.SchemaObject original,DatabaseTableStructure.SchemaObject value){this.original=original;this.value=value;}
        boolean changed(){return original==null||deleted||!value.definition.equals(original.definition);}
        boolean editable(){return value.readOnlyReason==null||value.readOnlyReason.isEmpty();}
        String label(){return (deleted?"− ":"")+value.name;}
    }
    private final List<Draft> drafts=new ArrayList<>();
    private DatabaseTableStructure snapshot;
    void install(DatabaseTableStructure value){
        snapshot=value;drafts.clear();
        for(DatabaseTableStructure.SchemaObject object:value.keys)include(object);
        for(DatabaseTableStructure.SchemaObject object:value.indexes)include(object);
    }
    private void include(DatabaseTableStructure.SchemaObject object){
        for(Draft draft:drafts)if(draft.original.kind==object.kind&&draft.original.name.equals(object.name))return;
        drafts.add(new Draft(object,object));
    }
    static boolean key(DatabaseTableStructure.SchemaObject object){
        return object.kind==DatabaseTableStructure.SchemaObject.Kind.PRIMARY_KEY
                ||object.kind==DatabaseTableStructure.SchemaObject.Kind.FOREIGN_KEY;
    }
    List<Draft> rows(boolean keys){
        List<Draft> result=new ArrayList<>();
        for(Draft draft:drafts)if(keys?key(draft.value):draft.value.kind!=DatabaseTableStructure.SchemaObject.Kind.FOREIGN_KEY)result.add(draft);
        return result;
    }
    Draft find(boolean keys,String name){for(Draft draft:rows(keys))if(draft.value.name.equals(name)||draft.original!=null&&draft.original.name.equals(name))return draft;return null;}
    boolean contains(Draft draft){return drafts.contains(draft);}
    List<Draft> copyDrafts(){
        List<Draft> result=new ArrayList<>();
        for(Draft draft:drafts){Draft copy=new Draft(draft.original,draft.value);copy.deleted=draft.deleted;result.add(copy);}
        return result;
    }
    void restoreDrafts(List<Draft> values){
        drafts.clear();
        for(Draft value:values){Draft copy=new Draft(value.original,value.value);copy.deleted=value.deleted;drafts.add(copy);}
    }
    int indexOf(Draft draft){return drafts.indexOf(draft);}
    Draft at(int index){return index<0||index>=drafts.size()?null:drafts.get(index);}
    boolean dirty(){for(Draft draft:drafts)if(draft.changed())return true;return false;}
    int count(boolean keys){int count=0;for(Draft draft:rows(keys))if(!draft.deleted)count++;return count;}
    Draft stage(Draft draft,String definition,boolean keys){
        if(snapshot==null||draft!=null&&(!drafts.contains(draft)||draft.deleted||!draft.editable()))throw new IllegalArgumentException("该对象已失效或为只读，请重新读取表结构");
        DatabaseTableStructure.SchemaObject value=snapshot.parseObject(definition);
        if(value.readOnlyReason!=null&&!value.readOnlyReason.isEmpty())throw new IllegalArgumentException(value.readOnlyReason);
        if(keys&&!key(value)||!keys&&value.kind==DatabaseTableStructure.SchemaObject.Kind.FOREIGN_KEY)throw new IllegalArgumentException("请在相应的键或索引列表中增加此对象");
        if(draft!=null&&(key(draft.value)||key(value))&&draft.value.kind!=value.kind)throw new IllegalArgumentException("切换键类型请分别删除和增加，避免改变原有约束");
        if(draft==null){draft=new Draft(null,value);drafts.add(draft);}else draft.value=value;
        return draft;
    }
    void toggleDrop(Draft draft){if(!drafts.contains(draft)||!draft.editable())return;if(draft.original==null)drafts.remove(draft);else draft.deleted=!draft.deleted;}
    void revert(Draft draft){if(!drafts.contains(draft))return;if(draft.original==null)drafts.remove(draft);else{draft.value=draft.original;draft.deleted=false;}}
    List<DatabaseTableStructure.ObjectChange> changes(){
        List<DatabaseTableStructure.ObjectChange> result=new ArrayList<>();
        for(Draft draft:drafts)if(draft.original==null)result.add(DatabaseTableStructure.ObjectChange.add(draft.value));
        else if(draft.deleted)result.add(DatabaseTableStructure.ObjectChange.drop(draft.original));
        else if(draft.changed())result.add(DatabaseTableStructure.ObjectChange.modify(draft.original,draft.value));
        return result;
    }
}
