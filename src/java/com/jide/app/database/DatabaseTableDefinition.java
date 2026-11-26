package com.jide.app.database;

import java.util.*;

public final class DatabaseTableDefinition {
    public final String schema,name;
    public final List<Field> fields;
    private final String sql;
    public static final class Field {
        public final String name,type,attributes,defaultExpression;
        public final boolean nullable,primaryKey,autoIncrement;
        final boolean completeAttributes;
        public Field(String name,String type,boolean nullable,String defaultExpression,boolean primaryKey,boolean autoIncrement){
            this.name=name;this.type=type;this.nullable=nullable;this.defaultExpression=defaultExpression;this.primaryKey=primaryKey;this.autoIncrement=autoIncrement;
            String value=defaultExpression==null?"":defaultExpression.trim();
            attributes=(nullable?"NULL":"NOT NULL")+(value.isEmpty()?"":" DEFAULT "+value)+(autoIncrement?" AUTO_INCREMENT":"");
            completeAttributes=false;
        }
        /**
         * 整条单列属性后缀，与结构编辑器共用，无需重建。
         * The entire single-column suffix, shared with the structure editor without reconstruction.
         */
        public Field(String name,String type,String attributes,boolean primaryKey){
            DatabaseTableStructure.ColumnAttributes parsed=attributeContext().columnAttributes(attributes);
            this.name=name;this.type=type;this.attributes=parsed.sql;this.primaryKey=primaryKey;
            nullable=parsed.nullable;defaultExpression=parsed.defaultExpression;autoIncrement=parsed.autoIncrement;completeAttributes=true;
        }
    }
    /**
     * 新建表草稿没有连接级 SQL 模式；CREATE 只校验其中与模式无关的部分。
     * New-table drafts have no connection SQL mode; CREATE validates their mode-independent subset.
     */
    public static DatabaseTableStructure attributeContext(){return AttributeContext.VALUE;}
    private static final class AttributeContext {
        static final DatabaseTableStructure VALUE=DatabaseTableStructure.parse(
                new DatabaseEngine.Table("__jide_create",null,"__jide_create","TABLE"),
                "CREATE TABLE `__jide_create` (`__jide_column` int)",true);
    }
    public DatabaseTableDefinition(String schema,String name,List<Field> fields){
        validateObjectName(schema);validateObjectName(name);
        if(fields==null||fields.isEmpty()||fields.size()>DatabaseEngine.MAX_COLUMNS)throw new IllegalArgumentException("请添加 1–"+DatabaseEngine.MAX_COLUMNS+" 个字段");
        this.schema=schema;this.name=name;this.fields=Collections.unmodifiableList(new ArrayList<>(fields));
        sql=DatabaseTableStructure.createTableSql(table(),this.fields);
    }
    public DatabaseEngine.Table table(){return new DatabaseEngine.Table(schema,null,name,"TABLE");}
    public String sql(){return sql;}
    static void validateObjectName(String name){
        if(name==null||name.isEmpty()||name.codePointCount(0,name.length())>64||name.endsWith(" "))throw new IllegalArgumentException("数据库和数据表名称应为 1–64 个字符且不能以空格结尾");
        for(int i=0;i<name.length();i++)if(Character.isISOControl(name.charAt(i))||"./\\".indexOf(name.charAt(i))>=0)throw new IllegalArgumentException("数据库和数据表名称不能包含控制字符、点或路径分隔符");
    }
}
