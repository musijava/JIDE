package com.jide.app.database;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public final class DatabaseTableStructure {
    public final DatabaseEngine.Table table;
    public final String createSql;
    public final List<Field> fields;
    public final List<SchemaObject> keys, indexes;
    final boolean noBackslashEscapes;
    private final String fingerprint;

    public static final class Field {
        public final String name, type, attributes, definition;
        public final boolean generated;
        private Field(String name, String type, String attributes, String definition, boolean noBackslashEscapes) {
            this.name = name; this.type = type; this.attributes = attributes; this.definition = definition;
            String upper = unquotedWords(attributes, noBackslashEscapes).toUpperCase(Locale.ROOT);
            generated = upper.matches("(?s).*\\b(?:GENERATED|AS)\\b.*");
        }
    }

    public static final class Change {
        public enum Kind { ADD, MODIFY, DROP }
        public final Kind kind;
        public final String originalName, name, type, defaultExpression, attributes;
        public final boolean nullable;
        private Change(Kind kind, String originalName, String name, String type, boolean nullable, String defaultExpression, String attributes) {
            this.kind = kind; this.originalName = originalName; this.name = name; this.type = type;
            this.nullable = nullable; this.defaultExpression = defaultExpression;
            this.attributes = attributes;
        }
        public static Change add(String name, String type, boolean nullable, String defaultExpression) {
            return new Change(Kind.ADD, null, name, type, nullable, defaultExpression, null);
        }
        /**
         * 完整的单列后缀，含任何服务器专有属性。
         * A complete single-column suffix, including any server-specific attributes.
         */
        public static Change add(String name, String type, String attributes) {
            return new Change(Kind.ADD, null, name, type, true, null, attributes == null ? "" : attributes);
        }
        public static Change modify(String originalName, String name, String type) {
            return new Change(Kind.MODIFY, originalName, name, type, true, null, null);
        }
        public static Change modify(String originalName, String name, String type, String attributes) {
            return new Change(Kind.MODIFY, originalName, name, type, true, null, attributes == null ? "" : attributes);
        }
        public static Change drop(String originalName) {
            return new Change(Kind.DROP, originalName, null, null, true, null, null);
        }
    }

    public static final class SchemaObject {
        public enum Kind { PRIMARY_KEY, FOREIGN_KEY, UNIQUE_INDEX, INDEX, FULLTEXT_INDEX, SPATIAL_INDEX }
        public final Kind kind;
        public final String name, definition, readOnlyReason, referencedSchema, referencedTable;
        public final List<String> columns, referencedColumns;
        private SchemaObject(Kind kind,String name,String definition,List<String> columns,
                String referencedSchema,String referencedTable,List<String> referencedColumns,String reason){
            this.kind=kind;this.name=name;this.definition=definition;this.readOnlyReason=reason;
            this.columns=Collections.unmodifiableList(new ArrayList<>(columns));
            this.referencedSchema=referencedSchema;this.referencedTable=referencedTable;
            this.referencedColumns=Collections.unmodifiableList(new ArrayList<>(referencedColumns));
        }
    }
    public static final class ObjectChange {
        public enum Kind { ADD, MODIFY, DROP }
        public final Kind kind;
        public final SchemaObject original, replacement;
        private ObjectChange(Kind kind,SchemaObject original,SchemaObject replacement){this.kind=kind;this.original=original;this.replacement=replacement;}
        public static ObjectChange add(SchemaObject value){return new ObjectChange(Kind.ADD,null,value);}
        public static ObjectChange modify(SchemaObject original,SchemaObject value){return new ObjectChange(Kind.MODIFY,original,value);}
        public static ObjectChange drop(SchemaObject original){return new ObjectChange(Kind.DROP,original,null);}
    }

    public static final class Plan {
        public final DatabaseTableStructure snapshot;
        public final String sql;
        public final List<Change> changes;
        public final List<ObjectChange> objectChanges;
        private Plan(DatabaseTableStructure snapshot, String sql, List<Change> changes,List<ObjectChange> objectChanges) {
            this.snapshot = snapshot; this.sql = sql;
            this.changes = Collections.unmodifiableList(new ArrayList<>(changes));
            this.objectChanges=Collections.unmodifiableList(new ArrayList<>(objectChanges));
        }
        /**
         * 包含替换用键/索引，它们按先 DROP 再 ADD 执行。
         * Includes replacement keys/indexes, which execute as DROP followed by ADD.
         */
        public boolean hasDeletions() {
            for (Change change : changes) if (change.kind == Change.Kind.DROP) return true;
            for (ObjectChange change : objectChanges) if (change.kind != ObjectChange.Kind.ADD) return true;
            return false;
        }
    }

    private DatabaseTableStructure(DatabaseEngine.Table table, String createSql, List<Field> fields,List<SchemaObject> objects,
            boolean noBackslashEscapes, int close) {
        this.table = table; this.createSql = createSql;
        this.fields = Collections.unmodifiableList(fields);
        List<SchemaObject> keyObjects=new ArrayList<>(),indexObjects=new ArrayList<>();
        for(SchemaObject object:objects){
            if(object.kind==SchemaObject.Kind.PRIMARY_KEY||object.kind==SchemaObject.Kind.FOREIGN_KEY)keyObjects.add(object);
            if(object.kind!=SchemaObject.Kind.FOREIGN_KEY)indexObjects.add(object);
        }
        keys=Collections.unmodifiableList(keyObjects);indexes=Collections.unmodifiableList(indexObjects);
        this.noBackslashEscapes = noBackslashEscapes;
        // 该计数器随 INSERT 变化，而不改变正在审阅的表结构。
        // This counter changes on INSERT, without changing the schema being reviewed.
        fingerprint = createSql.substring(0, close + 1) + normalizeOptions(createSql.substring(close + 1), noBackslashEscapes);
    }

    public static DatabaseTableStructure parse(DatabaseEngine.Table table, String createSql) {
        return parse(table, createSql, false);
    }

    public static DatabaseTableStructure parse(DatabaseEngine.Table table, String createSql, boolean noBackslashEscapes) {
        if (table == null || !"TABLE".equalsIgnoreCase(table.type))
            throw new IllegalArgumentException("只能修改普通数据表的结构，视图或其它数据库对象不支持");
        if (createSql == null || createSql.length() > 1024 * 1024
                || !createSql.trim().matches("(?is)^CREATE\\s+(?:TEMPORARY\\s+)?TABLE\\s+.*"))
            throw new IllegalArgumentException("无法安全解析完整的 SHOW CREATE TABLE 定义");
        Cursor cursor = new Cursor(createSql, noBackslashEscapes);
        int open = cursor.findBody();
        int close = cursor.matchParen(open);
        List<String> definitions = cursor.split(open + 1, close);
        List<Field> fields = new ArrayList<>();
        List<SchemaObject> objects=new ArrayList<>();
        Set<String> names = new HashSet<>();
        for (String definition : definitions) {
            String text = definition.trim();
            if (text.isEmpty()) throw new IllegalArgumentException("建表语句包含空字段定义");
            Cursor fieldCursor = new Cursor(text, noBackslashEscapes);
            String name = fieldCursor.identifier();
            if (name == null) throw new IllegalArgumentException("无法识别字段定义");
            if (text.charAt(0) != '`' && isConstraint(name)) {
                SchemaObject object=parseSchemaObject(text,noBackslashEscapes);
                if(object!=null)objects.add(object);continue;
            }
            validateName(name);
            if (!names.add(key(name))) throw new IllegalArgumentException("字段名称重复");
            fieldCursor.space();
            int typeStart = fieldCursor.position;
            int typeEnd = fieldCursor.typeEnd();
            String type = text.substring(typeStart, typeEnd).trim();
            String attributes = text.substring(typeEnd);
            // 未知列类型按失败处理；绝不允许依据不完整的元数据重写。
            // Unknown column types fail closed; they must never be rewritten from incomplete metadata.
            validateType(type, noBackslashEscapes);
            fields.add(new Field(name, type, attributes, text, noBackslashEscapes));
        }
        if (fields.isEmpty()) throw new IllegalArgumentException("表没有可识别的字段");
        return new DatabaseTableStructure(table, createSql, fields, objects, noBackslashEscapes, close);
    }

    public boolean sameSchema(DatabaseTableStructure current) {
        return fingerprint.equals(current.fingerprint) && noBackslashEscapes == current.noBackslashEscapes;
    }

    public Plan plan(List<Change> changes) {
        return plan(changes,Collections.emptyList());
    }
    public Plan plan(List<Change> changes,List<ObjectChange> objectChanges) {
        if(changes==null||objectChanges==null)throw new IllegalArgumentException("结构修改不能为空");
        if (changes.isEmpty()&&objectChanges.isEmpty()) throw new IllegalArgumentException("尚未修改表结构");
        Set<String> affected = new HashSet<>(), targets = new HashSet<>();
        List<String> clauses = new ArrayList<>();
        int remaining = fields.size();
        for (Change change : changes) {
            if (change == null) throw new IllegalArgumentException("字段修改不能为空");
            Field original = change.kind == Change.Kind.ADD ? null : find(change.originalName);
            if (original != null && !affected.add(key(original.name)))
                throw new IllegalArgumentException("同一字段不能重复修改或删除");
            if (change.kind == Change.Kind.DROP) {
                remaining--;
                clauses.add("DROP COLUMN " + DatabaseEngine.quoteIdentifier(original.name));
                continue;
            }
            validateName(change.name);
            String type = validateType(change.type, noBackslashEscapes);
            if (!targets.add(key(change.name))) throw new IllegalArgumentException("目标字段名称重复");
            for (Field field : fields) if (key(field.name).equals(key(change.name)) && field != original)
                throw new IllegalArgumentException("目标字段名称已存在，请分次完成重命名");
            String definition = DatabaseEngine.quoteIdentifier(change.name) + " " + type;
            if (change.kind == Change.Kind.MODIFY) {
                String attributes = change.attributes == null ? original.attributes : columnAttributes(change.attributes).sql;
                if (change.name.equals(original.name) && type.equalsIgnoreCase(original.type)
                        && attributes.trim().equals(original.attributes.trim()))
                    throw new IllegalArgumentException("字段属性没有改变");
                clauses.add("CHANGE COLUMN " + DatabaseEngine.quoteIdentifier(original.name) + " " + definition + suffix(attributes));
            } else {
                remaining++;
                String attributes;
                if(change.attributes!=null)attributes=columnAttributes(change.attributes).sql;
                else{
                    String defaultValue = validateDefault(change.defaultExpression, noBackslashEscapes);
                    attributes=(change.nullable ? " NULL" : " NOT NULL")+(defaultValue.isEmpty()?"":" DEFAULT "+defaultValue);
                }
                clauses.add("ADD COLUMN " + definition + suffix(attributes));
            }
        }
        if (remaining < 1) throw new IllegalArgumentException("不能删除表的全部字段");
        planObjects(changes,objectChanges,clauses);
        String owner = table.catalog != null && !table.catalog.isEmpty() ? table.catalog : table.schema;
        String tableName = owner == null || owner.isEmpty() ? DatabaseEngine.quoteIdentifier(table.name)
                : DatabaseEngine.quoteIdentifier(owner) + "." + DatabaseEngine.quoteIdentifier(table.name);
        StringBuilder sql = new StringBuilder("ALTER TABLE ").append(tableName).append('\n');
        for (int i = 0; i < clauses.size(); i++) sql.append("  ").append(clauses.get(i)).append(i + 1 == clauses.size() ? ";" : ",\n");
        if (sql.length() > 1024 * 1024) throw new IllegalArgumentException("结构修改语句超过 1 MiB");
        return new Plan(this, sql.toString(), changes,objectChanges);
    }

    /**
     * 校验单条结构化键/索引草案，从不校验 ALTER 语句或子句列表。
     * Validates a single structured key/index draft, never an ALTER statement or a clause list.
     */
    public SchemaObject parseObject(String definition){
        SchemaObject value=parseSchemaObject(definition,noBackslashEscapes);
        if(value==null)throw new IllegalArgumentException("请输入单个 PRIMARY KEY、FOREIGN KEY 或索引定义");
        if(value.readOnlyReason!=null)throw new IllegalArgumentException(value.readOnlyReason);
        return value;
    }
    private List<SchemaObject> objects(){
        List<SchemaObject> values=new ArrayList<>(indexes);
        for(SchemaObject value:keys)if(value.kind==SchemaObject.Kind.FOREIGN_KEY)values.add(value);
        return values;
    }
    private static String objectKey(SchemaObject value){return (value.kind==SchemaObject.Kind.FOREIGN_KEY?"foreign:":"index:")+key(value.name);}
    private void planObjects(List<Change> fieldChanges,List<ObjectChange> changes,List<String> clauses){
        List<SchemaObject> existing=objects();Set<String> removed=new HashSet<>(),names=new HashSet<>(),fieldsAfter=new HashSet<>();
        for(Field field:fields)fieldsAfter.add(key(field.name));
        for(Change change:fieldChanges){if(change.originalName!=null)fieldsAfter.remove(key(change.originalName));if(change.kind!=Change.Kind.DROP)fieldsAfter.add(key(change.name));}
        List<String> drops=new ArrayList<>(),adds=new ArrayList<>();
        for(ObjectChange change:changes){
            if(change==null)throw new IllegalArgumentException("键或索引修改不能为空");
            if(change.kind!=ObjectChange.Kind.ADD){
                SchemaObject original=change.original;
                if(original==null||!existing.contains(original))throw new IllegalArgumentException("原键或索引不属于当前结构快照");
                if(original.readOnlyReason!=null)throw new IllegalArgumentException(original.readOnlyReason);
                if(!removed.add(objectKey(original)))throw new IllegalArgumentException("同一键或索引不能重复修改或删除");
                drops.add(original.kind==SchemaObject.Kind.PRIMARY_KEY?"DROP PRIMARY KEY":(original.kind==SchemaObject.Kind.FOREIGN_KEY?"DROP FOREIGN KEY ":"DROP INDEX ")+DatabaseEngine.quoteIdentifier(original.name));
            }
        }
        for(SchemaObject original:existing)if(!removed.contains(objectKey(original)))names.add(objectKey(original));
        for(ObjectChange change:changes)if(change.kind!=ObjectChange.Kind.DROP){
            if(change.replacement==null)throw new IllegalArgumentException("键或索引定义不能为空");
            SchemaObject value=parseObject(change.replacement.definition);
            if(change.kind==ObjectChange.Kind.MODIFY&&change.original.definition.equals(value.definition))throw new IllegalArgumentException("键或索引定义没有改变");
            if(!names.add(objectKey(value)))throw new IllegalArgumentException("键或索引名称重复");
            for(String column:value.columns)if(!fieldsAfter.contains(key(column)))throw new IllegalArgumentException("键或索引引用的字段不存在："+column);
            adds.add("ADD "+value.definition);
        }
        clauses.addAll(0,drops);clauses.addAll(adds);
    }

    private static SchemaObject parseSchemaObject(String input,boolean mode){
        if(input==null||input.trim().isEmpty()||input.length()>1024*1024)throw new IllegalArgumentException("请输入有效的键或索引定义");
        String definition=input.trim();ObjectParser parser=new ObjectParser(expandObjectComments(definition,mode),mode);
        try{
            SchemaObject parsed=parser.parse();if(parsed==null)return null;
            return new SchemaObject(parsed.kind,parsed.name,definition,parsed.columns,parsed.referencedSchema,parsed.referencedTable,parsed.referencedColumns,null);
        }
        catch(IllegalArgumentException invalid){
            if(parser.kind==null)throw invalid;
            return new SchemaObject(parser.kind,parser.name==null?parser.kind.toString():parser.name,definition,
                    parser.columns,parser.referencedSchema,parser.referencedTable,parser.references,
                    "此键或索引仅支持查看："+invalid.getMessage());
        }
    }
    private static String expandObjectComments(String text,boolean mode){
        Cursor cursor=new Cursor(text,mode);StringBuilder result=new StringBuilder();
        while(cursor.position<text.length()){
            int start=cursor.position;char c=text.charAt(start);
            if(c=='`'||c=='\''||c=='"')cursor.quoted(c);
            else if(text.startsWith("/*!",start)||text.startsWith("/*M!",start)){
                int body=start+(text.startsWith("/*M!",start)?4:3),end=text.indexOf("*/",body);
                if(end<0)throw new IllegalArgumentException("索引版本注释未闭合");
                while(body<end&&Character.isDigit(text.charAt(body)))body++;
                result.append(' ').append(text,body,end).append(' ');cursor.position=end+2;continue;
            }else if(!cursor.comment())cursor.position++;
            result.append(text,start,cursor.position);
        }
        return result.toString();
    }
    /**
     * 保守的文法：完整的定义原样保留；不认识的子句绝不去猜。
     * A conservative grammar: complete definitions survive verbatim; unfamiliar clauses are never
     * guessed.
     */
    private static final class ObjectParser {
        final String text;final Cursor cursor;SchemaObject.Kind kind;String name,referencedSchema,referencedTable;
        final List<String> columns=new ArrayList<>(),references=new ArrayList<>();
        ObjectParser(String text,boolean mode){this.text=text;cursor=new Cursor(text,mode);}
        SchemaObject parse(){
            String constraint=null;
            if(word("CONSTRAINT")){constraint=identifier();}
            if(word("PRIMARY")){kind=SchemaObject.Kind.PRIMARY_KEY;name="PRIMARY";require("KEY");}
            else if(word("FOREIGN")){kind=SchemaObject.Kind.FOREIGN_KEY;name=constraint;require("KEY");}
            else if(word("UNIQUE")){kind=SchemaObject.Kind.UNIQUE_INDEX;word("KEY");word("INDEX");}
            else if(word("FULLTEXT")){kind=SchemaObject.Kind.FULLTEXT_INDEX;word("KEY");word("INDEX");}
            else if(word("SPATIAL")){kind=SchemaObject.Kind.SPATIAL_INDEX;word("KEY");word("INDEX");}
            else if(word("KEY")||word("INDEX"))kind=SchemaObject.Kind.INDEX;
            // CHECK/PERIOD 定义保留在未改动的 SHOW CREATE 快照中。
            // CHECK/PERIOD definitions remain in the untouched SHOW CREATE snapshot.
            else return null;
            if(kind==SchemaObject.Kind.FOREIGN_KEY){
                cursor.space();if(cursor.position<text.length()&&text.charAt(cursor.position)!='(')identifier();
                columns.addAll(parts(false));require("REFERENCES");
                String target=identifier();cursor.space();
                if(symbol('.')){referencedSchema=target;referencedTable=identifier();}else referencedTable=target;
                references.addAll(parts(false));
                if(columns.size()!=references.size())invalid("外键两侧字段数量不一致");
                boolean match=false,deleted=false,updated=false;
                while(!end()){
                    if(word("MATCH")){if(match)invalid("MATCH 重复");match=true;oneOf("FULL","PARTIAL","SIMPLE");}
                    else if(word("ON")){
                        if(word("DELETE")){if(deleted)invalid("ON DELETE 重复");deleted=true;rule();}
                        else if(word("UPDATE")){if(updated)invalid("ON UPDATE 重复");updated=true;rule();}
                        else invalid("ON 后应为 DELETE 或 UPDATE");
                    }else invalid("无法安全识别的外键属性");
                }
                if(name==null)invalid("外键应包含明确的 CONSTRAINT 名称");
            }else{
                if(kind!=SchemaObject.Kind.PRIMARY_KEY)name=identifier();
                if(word("USING"))method();
                columns.addAll(parts(true));
                Set<String> options=new HashSet<>();
                while(!end()){
                    if(word("USING")){once(options,"USING");method();}
                    else if(word("COMMENT")){once(options,"COMMENT");string();}
                    else if(word("KEY_BLOCK_SIZE")){once(options,"KEY_BLOCK_SIZE");symbol('=');number();}
                    else if(word("WITH")){once(options,"WITH PARSER");require("PARSER");identifier();}
                    else if(word("VISIBLE")){once(options,"VISIBILITY");}
                    else if(word("INVISIBLE")){once(options,"VISIBILITY");}
                    else if(word("IGNORED")){once(options,"IGNORED");}
                    else if(word("NOT")){once(options,"IGNORED");require("IGNORED");}
                    else if(word("ENGINE_ATTRIBUTE")){once(options,"ENGINE_ATTRIBUTE");symbol('=');string();}
                    else if(word("SECONDARY_ENGINE_ATTRIBUTE")){once(options,"SECONDARY_ENGINE_ATTRIBUTE");symbol('=');string();}
                    else invalid("无法安全识别的索引属性或表达式");
                }
            }
            validateName(name);
            return new SchemaObject(kind,name,text,columns,referencedSchema,referencedTable,references,null);
        }
        List<String> parts(boolean index){
            cursor.space();if(cursor.position>=text.length()||text.charAt(cursor.position)!='(')invalid("缺少字段列表");
            int open=cursor.position,close=cursor.matchParen(open);
            List<String> fragments=new Cursor(text,cursor.noBackslashEscapes).split(open+1,close),result=new ArrayList<>();
            for(String fragment:fragments){
                ObjectParser part=new ObjectParser(fragment.trim(),cursor.noBackslashEscapes);
                String column=part.identifier();validateName(column);
                if(index&&part.symbol('(')){part.number();if(!part.symbol(')'))invalid("索引前缀长度格式错误");}
                if(index){if(!part.word("ASC"))part.word("DESC");}
                if(!part.end())invalid("暂不支持安全修改表达式索引或字段列表属性");
                if(result.contains(column))invalid("键或索引字段重复");result.add(column);
            }
            cursor.position=close+1;return result;
        }
        void rule(){if(word("SET")){oneOf("NULL","DEFAULT");}else if(word("NO"))require("ACTION");else oneOf("CASCADE","RESTRICT");}
        void method(){oneOf("BTREE","HASH","RTREE");}
        void number(){cursor.space();int start=cursor.position;while(cursor.position<text.length()&&Character.isDigit(text.charAt(cursor.position)))cursor.position++;
            String value=text.substring(start,cursor.position);try{if(Long.parseLong(value)<1)invalid("数字应大于零");}catch(NumberFormatException error){invalid("请输入有效数字");}}
        void string(){cursor.space();if(cursor.position>=text.length()||text.charAt(cursor.position)!='\'')invalid("属性应为单引号字符串");cursor.quoted('\'');}
        String identifier(){String value=cursor.identifier();if(value==null)invalid("缺少明确的对象或字段名称");validateName(value);return value;}
        boolean end(){cursor.space();return cursor.position==text.length();}
        boolean symbol(char symbol){cursor.space();if(cursor.position<text.length()&&text.charAt(cursor.position)==symbol){cursor.position++;return true;}return false;}
        boolean word(String value){cursor.space();if(cursor.position<text.length()&&text.charAt(cursor.position)=='`')return false;return cursor.optionalWord(value);}
        void require(String value){if(!word(value))invalid("缺少 "+value);}
        void oneOf(String...values){for(String value:values)if(word(value))return;invalid("应为 "+join(java.util.Arrays.asList(values)," / "));}
        void once(Set<String> options,String value){if(!options.add(value))invalid(value+" 属性重复");}
        void invalid(String message){throw new IllegalArgumentException(message);}
    }

    /**
     * 结构化新建表预览共用的字段校验；不假定任何会话模式。
     * Shared field validation for the structured new-table preview; no session mode is assumed.
     */
    static String createTableSql(DatabaseEngine.Table table,List<DatabaseTableDefinition.Field> fields){
        Set<String> names=new HashSet<>();List<String> definitions=new ArrayList<>(),keys=new ArrayList<>();int automatic=0;
        for(DatabaseTableDefinition.Field field:fields){
            if(field==null)throw new IllegalArgumentException("字段不能为空");validateName(field.name);
            if(field.name.indexOf('\\')>=0)throw new IllegalArgumentException("字段名称不能包含反斜线");
            if(!names.add(key(field.name)))throw new IllegalArgumentException("字段名称重复");
            if(field.type!=null&&field.type.indexOf('\\')>=0||field.attributes.indexOf('\\')>=0)
                throw new IllegalArgumentException("类型和字段属性不能包含反斜线；字符串中的单引号请写成两个单引号，避免 SQL 模式歧义");
            String type=validateType(field.type,true);
            ColumnAttributes attributes=DatabaseTableDefinition.attributeContext().columnAttributes(field.attributes);
            validateCreateAttributes(attributes.sql);
            // 原便捷 API 保留受限的 DEFAULT 约定；
            // 完整编辑器使用与 ALTER 相同的表达式感知后缀解析器。
            // Keep the original convenience API's restricted DEFAULT contract; the
            // complete editor uses the same expression-aware suffix parser as ALTER.
            String value=field.completeAttributes?attributes.defaultExpression:validateDefault(field.defaultExpression,true);
            if(field.primaryKey&&attributes.nullable)throw new IllegalArgumentException("主键字段不能允许 NULL");
            if(attributes.autoIncrement){
                if(++automatic>1||!field.primaryKey||!type.matches("(?i)(?:TINYINT|SMALLINT|MEDIUMINT|INT|INTEGER|BIGINT)(?:\\s*\\(\\d+\\))?(?:\\s+(?:UNSIGNED|SIGNED|ZEROFILL))*")||!value.isEmpty())
                    throw new IllegalArgumentException("自增字段应为无默认值的整数主键，且每张表只能有一个");
            }
            String quoted=DatabaseEngine.quoteIdentifier(field.name);
            definitions.add(quoted+" "+type+suffix(attributes.sql));
            if(field.primaryKey)keys.add(quoted);
        }
        if(automatic>0&&!fields.get(0).autoIncrement){
            // AUTO_INCREMENT 需要一个以该字段为首列的索引，含复合主键的情形。
            // AUTO_INCREMENT needs an index whose first column is that field, including composite PKs.
            String firstKey=keys.isEmpty()?"":keys.get(0);for(DatabaseTableDefinition.Field field:fields)if(field.autoIncrement&&!firstKey.equals(DatabaseEngine.quoteIdentifier(field.name)))
                throw new IllegalArgumentException("自增字段必须是主键的第一个字段");
        }
        if(!keys.isEmpty())definitions.add("PRIMARY KEY ("+join(keys,", ")+")");
        String sql="CREATE TABLE "+DatabaseEngine.quoteIdentifier(table.catalog)+"."+DatabaseEngine.quoteIdentifier(table.name)+" (\n  "+join(definitions,",\n  ")+"\n) ENGINE=InnoDB;";
        if(sql.length()>1024*1024)throw new IllegalArgumentException("建表语句超过 1 MiB");return sql;
    }
    private static void validateCreateAttributes(String sql){
        String expanded=expandAttributeComments(sql,true);
        Cursor cursor=new Cursor(expanded,true);
        while(cursor.position<expanded.length()){
            char character=expanded.charAt(cursor.position);
            if(character=='\''||character=='`')cursor.quoted(character);
            else if(character=='"')throw new IllegalArgumentException("字段属性请使用单引号字符串或反引号标识符，避免 ANSI_QUOTES 模式歧义");
            else cursor.position++;
        }
        List<AttributeToken> tokens=attributeTokens(expanded,true);
        for(int i=0;i<tokens.size();i++){
            String word=tokens.get(i).word;
            if(word.equals("PRIMARY")||word.equals("KEY")&&(i==0||!tokens.get(i-1).word.equals("UNIQUE")))
                throw new IllegalArgumentException("请使用主键选项设置主键，不要在字段属性中重复声明 PRIMARY KEY");
        }
    }
    private static String join(List<String>parts,String separator){StringBuilder value=new StringBuilder();for(String part:parts){if(value.length()>0)value.append(separator);value.append(part);}return value.toString();}

    private Field find(String name) {
        for (Field field : fields) if (field.name.equals(name)) return field;
        throw new IllegalArgumentException("原字段不存在，请重新读取表结构");
    }

    private static String key(String name) { return name.toLowerCase(Locale.ROOT); }
    private static boolean isConstraint(String word) {
        return word.matches("(?i)PRIMARY|UNIQUE|KEY|INDEX|FULLTEXT|SPATIAL|FOREIGN|CONSTRAINT|CHECK|PERIOD");
    }
    private static void validateName(String name) {
        if (name == null || name.isEmpty() || name.codePointCount(0, name.length()) > 64 || name.endsWith(" "))
            throw new IllegalArgumentException("字段名称应为 1–64 个字符且不能以空格结尾");
        for (int i = 0; i < name.length(); i++) if (Character.isISOControl(name.charAt(i)))
            throw new IllegalArgumentException("字段名称不能包含控制字符");
    }

    private static String validateType(String value, boolean noBackslashEscapes) {
        if (value == null || value.trim().isEmpty() || value.length() > 65536)
            throw new IllegalArgumentException("请输入有效的字段类型");
        String type = value.trim();
        Cursor cursor = new Cursor(type, noBackslashEscapes);
        int end = cursor.typeEnd();
        cursor.position = end; cursor.space();
        if (cursor.position != type.length()) throw new IllegalArgumentException("类型中不能包含字段属性或其它 SQL");
        return type;
    }

    private static String validateDefault(String value, boolean noBackslashEscapes) {
        if (value == null || value.trim().isEmpty()) return "";
        String expression = value.trim();
        if (expression.length() > 65536) throw new IllegalArgumentException("默认值过长");
        if (expression.matches("(?i)NULL|TRUE|FALSE|[-+]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:E[-+]?\\d+)?|CURRENT_TIMESTAMP(?:\\(\\d?\\))?"))
            return expression;
        if (expression.charAt(0) == '\'') {
            Cursor cursor = new Cursor(expression, noBackslashEscapes);
            cursor.quoted('\''); cursor.space();
            if (cursor.position == expression.length()) return expression;
        }
        throw new IllegalArgumentException("默认值请使用数字、NULL、CURRENT_TIMESTAMP 或单引号字符串");
    }

    private static String suffix(String value){return value.isEmpty()?"":Character.isWhitespace(value.charAt(0))?value:" "+value;}

    public final class ColumnAttributes {
        public final String sql, defaultExpression, onUpdate, comment, characterSet, collation;
        public final boolean nullable, autoIncrement;
        private final java.util.Map<String,AttributePart> parts=new java.util.LinkedHashMap<>();
        private ColumnAttributes(String source){
            sql=source==null?"":source;
            if(sql.length()>65536)throw new IllegalArgumentException("字段属性不能超过 65536 个字符");
            if(sql.indexOf(0)>=0)throw new IllegalArgumentException("字段属性不能包含 NUL");
            String expanded=expandAttributeComments(sql,noBackslashEscapes);
            List<AttributeToken> tokens=attributeTokens(expanded,noBackslashEscapes);
            for(int i=0;i<tokens.size();){
                AttributeToken token=tokens.get(i);String word=token.word;
                // 这些独立属性中的 DEFAULT/NULL 不是列默认值/可空性。
                // 其完整写法保留在 SQL 编辑器中。
                // DEFAULT/NULL inside these independent attributes are not column
                // defaults/nullability. Their complete spelling remains in the SQL editor.
                if(word.matches("COLUMN_FORMAT|STORAGE|SRID|REF_SYSTEM_ID|ENGINE_ATTRIBUTE|SECONDARY_ENGINE_ATTRIBUTE")){
                    int next=i+1;if(word(tokens,next,"="))next++;
                    if(next>=tokens.size())throw new IllegalArgumentException(word+" 属性缺少值");
                    i=next+1;continue;
                }
                if(word.equals("REFERENCES")){i=referenceAttributeEnd(tokens,i);continue;}
                String property=null;int value=i+1,end=value;
                if(word.equals("NULL")){property="NULLABLE";end=i+1;value=i;}
                else if(word.equals("NOT")&&word(tokens,i+1,"NULL")){property="NULLABLE";end=i+2;value=i;}
                else if(word.equals("AUTO_INCREMENT")){property="AUTO_INCREMENT";end=i+1;value=i;}
                else if(word.equals("DEFAULT")){property="DEFAULT";end=attributeExpressionEnd(tokens,value);}
                else if(word.equals("ON")&&word(tokens,i+1,"UPDATE")){property="ON UPDATE";value=i+2;end=attributeExpressionEnd(tokens,value);}
                else if(word.equals("COMMENT")){property="COMMENT";end=i+2;}
                else if(word.equals("CHARACTER")&&word(tokens,i+1,"SET")){property="CHARACTER SET";value=i+2;end=value+1;}
                else if(word.equals("CHARSET")){property="CHARACTER SET";end=value+1;}
                else if(word.equals("COLLATE")){property="COLLATE";end=value+1;}
                if(property==null){
                    if(word.matches("ADD|ALTER|DROP|CHANGE|MODIFY|RENAME|TRUNCATE|CREATE|INSERT|SELECT|UNION|ALGORITHM|LOCK|PARTITION|REORGANIZE|CONVERT|ENABLE|DISABLE"))
                        throw new IllegalArgumentException("字段属性中不能包含其他 SQL 操作："+word);
                    i++;continue;
                }
                if((property.equals("CHARACTER SET")||property.equals("COLLATE"))&&word(tokens,value,"=")){value++;end++;}
                if(end>tokens.size()||value>=tokens.size())throw new IllegalArgumentException(property+" 属性缺少值");
                if(property.equals("COMMENT")&&!tokens.get(value).quoted)throw new IllegalArgumentException("COMMENT 请使用单引号字符串");
                if((property.equals("CHARACTER SET")||property.equals("COLLATE"))&&!tokens.get(value).identifier)
                    throw new IllegalArgumentException(property+" 属性需要字符集或排序规则名称");
                if(parts.containsKey(property))throw new IllegalArgumentException("字段属性重复："+property);
                parts.put(property,new AttributePart(token.start,tokens.get(value).start,tokens.get(end-1).end,
                        expanded.substring(tokens.get(value).start,tokens.get(end-1).end).trim()));
                i=end;
            }
            AttributePart nullPart=parts.get("NULLABLE");
            nullable=nullPart==null||!nullPart.value.toUpperCase(Locale.ROOT).startsWith("NOT");
            autoIncrement=parts.containsKey("AUTO_INCREMENT");
            defaultExpression=value("DEFAULT");onUpdate=value("ON UPDATE");
            characterSet=decodeIdentifier(value("CHARACTER SET"));collation=decodeIdentifier(value("COLLATE"));
            String commentSql=value("COMMENT");
            comment=commentSql.isEmpty()?"":decodeColumnString(commentSql,noBackslashEscapes);
            if(!nullable&&defaultExpression.equalsIgnoreCase("NULL"))throw new IllegalArgumentException("不允许 NULL 的字段不能将默认值设为 NULL");
            String words=unquotedWords(expanded,noBackslashEscapes).toUpperCase(Locale.ROOT);
            if(words.matches("(?s).*\\b(?:GENERATED|AS)\\s*(?:ALWAYS\\s*)?\\(.*")
                    &&(autoIncrement||parts.containsKey("DEFAULT")||parts.containsKey("ON UPDATE")))
                throw new IllegalArgumentException("生成字段不能同时设置 DEFAULT、ON UPDATE 或 AUTO_INCREMENT");
            if(autoIncrement&&!onUpdate.isEmpty())throw new IllegalArgumentException("自增字段不能同时设置 ON UPDATE");
        }
        private String value(String name){AttributePart value=parts.get(name);return value==null?"":value.value;}
        /**
         * DEFAULT/ON UPDATE 的值为 SQL，COMMENT/字符集/排序规则的值为纯文本。
         * Value is SQL for DEFAULT/ON UPDATE, plain text for COMMENT/charset/collation.
         */
        public String with(String property,String value){
            if(value==null)value="";String clause;
            switch(property){
                case "NULLABLE":if(Boolean.parseBoolean(value)==nullable)return sql;clause=Boolean.parseBoolean(value)?"NULL":"NOT NULL";break;
                case "AUTO_INCREMENT":if(Boolean.parseBoolean(value)==autoIncrement)return sql;clause=Boolean.parseBoolean(value)?"AUTO_INCREMENT":"";break;
                case "COMMENT":if(value.equals(comment))return sql;clause=value.isEmpty()?"":"COMMENT "+quoteColumnString(value);break;
                case "CHARACTER SET":case "COLLATE":
                    if(value.equalsIgnoreCase(property.equals("COLLATE")?collation:characterSet))return sql;
                    if(!value.isEmpty()&&!value.matches("[A-Za-z0-9_]+"))throw new IllegalArgumentException("字符集或排序规则名称只能包含字母、数字和下划线");
                    clause=value.isEmpty()?"":property+" "+value;break;
                case "DEFAULT":case "ON UPDATE":if(value.trim().equals(value(property)))return sql;clause=value.trim().isEmpty()?"":property+" "+value.trim();break;
                default:throw new IllegalArgumentException("未知常用字段属性："+property);
            }
            AttributePart part=parts.get(property);
            String result;
            if(part==null)result=sql+(clause.isEmpty()?"":" "+clause);
            else if(clause.isEmpty())result=replaceSpan(part.start,part.end,"");
            else if(property.equals("DEFAULT")||property.equals("ON UPDATE"))result=replaceSpan(part.valueStart,part.end,value.trim());
            else if(property.equals("COMMENT"))result=replaceSpan(part.valueStart,part.end,quoteColumnString(value));
            else if(property.equals("CHARACTER SET")||property.equals("COLLATE"))result=replaceSpan(part.valueStart,part.end,value);
            else result=replaceSpan(part.start,part.end,clause);
            // 未完成的草案保留在界面上，但绝不返回不安全的最终后缀。
            // Keep incomplete drafts in the UI, but never return an unsafe final suffix.
            ColumnAttributes edited=columnAttributes(result);
            if((property.equals("DEFAULT")||property.equals("ON UPDATE"))&&!value.trim().isEmpty()
                    &&!edited.value(property).equals(value.trim()))
                throw new IllegalArgumentException(property+" 只接受一个表达式；复杂表达式请放在括号内");
            return edited.sql;
        }
        private String replaceSpan(int start,int end,String replacement){
            String expanded=expandAttributeComments(sql,noBackslashEscapes);
            if(sql.substring(start,end).equals(expanded.substring(start,end)))
                return sql.substring(0,start)+replacement+sql.substring(end);
            // 可执行注释包装可能切开一条合法子句。保留其版本判定
            // 与普通注释，只擦除可执行的源码字符。
            // An executable-comment wrapper may split a legal clause. Keep its version
            // predicate and ordinary comments; erase only executable source characters.
            StringBuilder preserved=new StringBuilder(sql.substring(start,end));
            for(int i=start;i<end;i++)if(!Character.isWhitespace(expanded.charAt(i)))preserved.setCharAt(i-start,' ');
            return sql.substring(0,start)+replacement+preserved+sql.substring(end);
        }
    }
    public ColumnAttributes columnAttributes(String sql){return new ColumnAttributes(sql);}
    /**
     * 字符串字面量遵循快照实际的 NO_BACKSLASH_ESCAPES 模式。
     * String literals follow the snapshot's actual NO_BACKSLASH_ESCAPES mode.
     */
    public String quoteColumnString(String value){
        if(value==null)throw new IllegalArgumentException("属性字符串不能为空");
        for(int i=0;i<value.length();i++)if(value.charAt(i)==0)throw new IllegalArgumentException("属性字符串不能包含 NUL");
        String escaped=noBackslashEscapes?value:value.replace("\\","\\\\");
        return "'"+escaped.replace("'","''")+"'";
    }
    private static String decodeColumnString(String text,boolean noBackslashEscapes){
        char quote=text.charAt(0);StringBuilder value=new StringBuilder();
        for(int i=1;i<text.length()-1;i++){
            char c=text.charAt(i);
            if(c==quote&&i+1<text.length()-1&&text.charAt(i+1)==quote){value.append(quote);i++;}
            else if(c=='\\'&&!noBackslashEscapes&&i+1<text.length()-1){
                char escaped=text.charAt(++i);
                switch(escaped){case '0':value.append('\0');break;case 'b':value.append('\b');break;
                    case 'n':value.append('\n');break;case 'r':value.append('\r');break;case 't':value.append('\t');break;
                    case 'Z':value.append((char)26);break;case '%':case '_':value.append('\\').append(escaped);break;
                    default:value.append(escaped);}
            }else value.append(c);
        }
        return value.toString();
    }
    private static final class AttributePart{
        final int start,valueStart,end;final String value;
        AttributePart(int start,int valueStart,int end,String value){this.start=start;this.valueStart=valueStart;this.end=end;this.value=value;}
    }
    private static final class AttributeToken{
        final int start,end;final String word;final boolean quoted,identifier;
        AttributeToken(String text,int start,int end,boolean quoted,boolean identifier){
            this.start=start;this.end=end;this.word=text.substring(start,end).toUpperCase(Locale.ROOT);this.quoted=quoted;this.identifier=identifier;
        }
    }
    private static boolean word(List<AttributeToken> tokens,int at,String word){return at<tokens.size()&&tokens.get(at).word.equals(word);}
    private static int attributeExpressionEnd(List<AttributeToken> tokens,int start){
        if(start>=tokens.size())throw new IllegalArgumentException("字段属性缺少表达式");
        int end=start+1;
        if(word(tokens,start,"+")||word(tokens,start,"-"))end++;
        if(end>tokens.size())throw new IllegalArgumentException("字段属性缺少表达式");
        // 函数调用、时间精度、带国家/字符集前缀的字符串，或十六进制/位字面量。
        // Function call, temporal precision, national/charset-prefixed string or hex/bit literal.
        if(end<tokens.size()&&(tokens.get(end).word.startsWith("(")||tokens.get(end).quoted))end++;
        return end;
    }
    private static int referenceAttributeEnd(List<AttributeToken> tokens,int start){
        int at=start+1;
        if(at>=tokens.size()||!tokens.get(at).identifier)throw new IllegalArgumentException("REFERENCES 缺少引用表");
        at++;
        if(word(tokens,at,".")){
            at++;if(at>=tokens.size()||!tokens.get(at).identifier)throw new IllegalArgumentException("REFERENCES 引用表无效");at++;
        }
        if(at>=tokens.size()||!tokens.get(at).word.startsWith("("))throw new IllegalArgumentException("REFERENCES 缺少引用字段");at++;
        if(word(tokens,at,"MATCH")){at++;if(!(word(tokens,at,"SIMPLE")||word(tokens,at,"FULL")||word(tokens,at,"PARTIAL")))throw new IllegalArgumentException("REFERENCES MATCH 缺少规则");at++;}
        while(word(tokens,at,"ON")&&(word(tokens,at+1,"DELETE")||word(tokens,at+1,"UPDATE"))){
            at+=2;
            if(word(tokens,at,"SET")&&(word(tokens,at+1,"NULL")||word(tokens,at+1,"DEFAULT")))at+=2;
            else if(word(tokens,at,"NO")&&word(tokens,at+1,"ACTION"))at+=2;
            else if(word(tokens,at,"CASCADE")||word(tokens,at,"RESTRICT"))at++;
            else throw new IllegalArgumentException("REFERENCES ON 缺少有效规则");
        }
        return at;
    }
    private static String decodeIdentifier(String text){return text.startsWith("`")?new Cursor(text,true).quoted('`'):text;}
    /**
     * 只替换注释分隔符/版本数字，保留通用控件所使用的偏移。
     * Replace only comment delimiters/version digits, preserving offsets used by common controls.
     */
    private static String expandAttributeComments(String text,boolean mode){
        char[] expanded=text.toCharArray();Cursor cursor=new Cursor(text,mode);
        while(cursor.position<text.length()){
            int start=cursor.position;char c=text.charAt(start);
            if(c=='\''||c=='"'||c=='`'){cursor.quoted(c);continue;}
            if(text.startsWith("/*",start)){
                int close=text.indexOf("*/",start+2);if(close<0)throw new IllegalArgumentException("字段属性注释未闭合");
                int payload=text.startsWith("/*!",start)?start+3:text.startsWith("/*M!",start)?start+4:-1;
                if(text.indexOf("/*",start+2)>=0&&text.indexOf("/*",start+2)<close)throw new IllegalArgumentException("字段属性不能嵌套 SQL 注释");
                if(payload<0)java.util.Arrays.fill(expanded,start,close+2,' ');
                else{
                    while(payload<close&&Character.isDigit(text.charAt(payload)))payload++;
                    java.util.Arrays.fill(expanded,start,payload,' ');java.util.Arrays.fill(expanded,close,close+2,' ');
                }
                cursor.position=close+2;
            }else cursor.position++;
        }
        return new String(expanded);
    }
    private static List<AttributeToken> attributeTokens(String text,boolean mode){
        Cursor cursor=new Cursor(text,mode);List<AttributeToken> result=new ArrayList<>();
        while(cursor.position<text.length()){
            cursor.space();if(cursor.position==text.length())break;
            int start=cursor.position;char c=text.charAt(start);boolean quoted=false,identifier=false;
            if(c=='\''||c=='"'||c=='`'){cursor.quoted(c);quoted=c!='`';identifier=c=='`';}
            else if(c=='('){
                int close=cursor.matchParen(start);validateAttributeExpression(text.substring(start+1,close),mode);cursor.position=close+1;
            }else if(c==')'||c==','||c==';'||c=='#'||c==0||text.startsWith("--",start)||text.startsWith("*/",start))
                throw new IllegalArgumentException("字段属性只能包含当前字段的定义，不能包含其他 SQL 子句");
            else if(Character.isDigit(c)||c=='.'&&start+1<text.length()&&Character.isDigit(text.charAt(start+1))){
                java.util.regex.Matcher number=java.util.regex.Pattern.compile("(?:0[xX][0-9a-fA-F]+|0[bB][01]+|(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?)").matcher(text);
                number.region(start,text.length());if(!number.lookingAt())throw new IllegalArgumentException("字段属性数字格式无效");cursor.position=number.end();
            }else if(Character.isLetter(c)||c=='_'){
                cursor.position++;while(cursor.position<text.length()&&(Character.isLetterOrDigit(text.charAt(cursor.position))||text.charAt(cursor.position)=='_'||text.charAt(cursor.position)=='.'))cursor.position++;
                identifier=true;
            }else if(c=='='||c=='+'||c=='-'||c=='.')cursor.position++;
            else throw new IllegalArgumentException("无法识别字段属性字符："+c);
            result.add(new AttributeToken(text,start,cursor.position,quoted,identifier));
        }
        return result;
    }
    private static void validateAttributeExpression(String text,boolean mode){
        Cursor cursor=new Cursor(text,mode);int depth=0;
        while(cursor.position<text.length()){
            char c=text.charAt(cursor.position);
            if(c=='\''||c=='"'||c=='`'){cursor.quoted(c);continue;}
            if(c==';'||c=='#'||c==0||text.startsWith("--",cursor.position)||text.startsWith("/*",cursor.position)||text.startsWith("*/",cursor.position))
                throw new IllegalArgumentException("字段表达式中不能包含 SQL 语句或注释");
            if(c=='('&&++depth>64)throw new IllegalArgumentException("字段表达式嵌套过深");
            if(c==')'&&--depth<0)throw new IllegalArgumentException("字段表达式括号不匹配");
            cursor.position++;
        }
        if(depth!=0)throw new IllegalArgumentException("字段表达式括号不匹配");
    }

    private static String normalizeOptions(String value, boolean noBackslashEscapes) {
        StringBuilder result = new StringBuilder();
        Cursor cursor = new Cursor(value, noBackslashEscapes);
        while (cursor.position < value.length()) {
            int start = cursor.position;
            char character = value.charAt(start);
            if (character == '\'' || character == '"' || character == '`') cursor.quoted(character);
            else if (cursor.comment()) { }
            else if (Character.isLetter(character)) {
                String word = cursor.identifier();
                if ("AUTO_INCREMENT".equalsIgnoreCase(word)) {
                    cursor.space();
                    if (cursor.position < value.length() && value.charAt(cursor.position) == '=') {
                        cursor.position++; cursor.space(); int number = cursor.position;
                        while (cursor.position < value.length() && Character.isDigit(value.charAt(cursor.position))) cursor.position++;
                        if (cursor.position > number) { result.append("AUTO_INCREMENT=<counter>"); continue; }
                    }
                }
            } else cursor.position++;
            result.append(value, start, cursor.position);
        }
        return result.toString();
    }

    private static String unquotedWords(String value, boolean noBackslashEscapes) {
        StringBuilder result = new StringBuilder();
        Cursor cursor = new Cursor(value, noBackslashEscapes);
        while (cursor.position < value.length()) {
            char character = value.charAt(cursor.position);
            if (character == '\'' || character == '"' || character == '`') { cursor.quoted(character); result.append(' '); }
            else if (cursor.comment()) result.append(' ');
            else { result.append(character); cursor.position++; }
        }
        return result.toString();
    }

    private static final class Cursor {
        final String text;
        final boolean noBackslashEscapes;
        int position;
        Cursor(String text, boolean noBackslashEscapes) { this.text = text; this.noBackslashEscapes = noBackslashEscapes; }
        void space() { while (position < text.length() && Character.isWhitespace(text.charAt(position))) position++; }
        String identifier() {
            space();
            if (position == text.length()) return null;
            if (text.charAt(position) == '`') return quoted('`');
            int start = position;
            while (position < text.length() && (Character.isLetterOrDigit(text.charAt(position)) || text.charAt(position) == '_')) position++;
            return position == start ? null : text.substring(start, position);
        }
        String quoted(char quote) {
            int start = ++position;
            StringBuilder decoded = new StringBuilder();
            while (position < text.length()) {
                char character = text.charAt(position++);
                if (character == quote) {
                    if (position < text.length() && text.charAt(position) == quote) { decoded.append(quote); position++; }
                    else return decoded.toString();
                } else if (character == '\\' && quote != '`' && !noBackslashEscapes) {
                    if (position == text.length()) break;
                    decoded.append(text.charAt(position++));
                } else decoded.append(character);
            }
            throw new IllegalArgumentException("SQL 引号未闭合（位置 " + start + "）");
        }
        boolean comment() {
            if (!text.startsWith("/*", position)) return false;
            int end = text.indexOf("*/", position + 2);
            if (end < 0) throw new IllegalArgumentException("SQL 注释未闭合");
            position = end + 2; return true;
        }
        int findBody() {
            while (position < text.length()) {
                char character = text.charAt(position);
                if (character == '`' || character == '\'' || character == '"') quoted(character);
                else if (comment()) { }
                else if (character == '(') return position;
                else position++;
            }
            throw new IllegalArgumentException("建表语句没有字段列表");
        }
        int matchParen(int start) {
            position = start + 1; int depth = 1;
            while (position < text.length()) {
                char character = text.charAt(position);
                if (character == '`' || character == '\'' || character == '"') quoted(character);
                else if (comment()) { }
                else {
                    position++;
                    if (character == '(') depth++;
                    if (character == ')' && --depth == 0) return position - 1;
                }
            }
            throw new IllegalArgumentException("建表语句的括号未闭合");
        }
        List<String> split(int start, int end) {
            position = start; int depth = 0, segment = start;
            List<String> result = new ArrayList<>();
            while (position < end) {
                char character = text.charAt(position);
                if (character == '`' || character == '\'' || character == '"') quoted(character);
                else if (comment()) { }
                else {
                    position++;
                    if (character == '(') depth++;
                    else if (character == ')') depth--;
                    else if (character == ',' && depth == 0) { result.add(text.substring(segment, position - 1)); segment = position; }
                }
            }
            result.add(text.substring(segment, end)); return result;
        }
        int typeEnd() {
            space();
            String base = identifier();
            if (base == null) throw new IllegalArgumentException("字段类型不能为空");
            String upper = base.toUpperCase(Locale.ROOT);
            if (!upper.matches("TINYINT|SMALLINT|MEDIUMINT|INT|INTEGER|BIGINT|DECIMAL|DEC|NUMERIC|FIXED|FLOAT|DOUBLE|REAL|BIT|BOOL|BOOLEAN|SERIAL|DATE|TIME|DATETIME|TIMESTAMP|YEAR|CHAR|CHARACTER|VARCHAR|NCHAR|NVARCHAR|NATIONAL|BINARY|VARBINARY|TINYBLOB|BLOB|MEDIUMBLOB|LONGBLOB|TINYTEXT|TEXT|MEDIUMTEXT|LONGTEXT|ENUM|SET|JSON|GEOMETRY|POINT|LINESTRING|POLYGON|MULTIPOINT|MULTILINESTRING|MULTIPOLYGON|GEOMETRYCOLLECTION|INET4|INET6|UUID|VECTOR|LONG"))
                throw new IllegalArgumentException("暂不支持安全修改字段类型：" + base);
            if (upper.equals("DOUBLE")) optionalWord("PRECISION");
            else if (upper.equals("CHARACTER")) optionalWord("VARYING");
            else if (upper.equals("NATIONAL")) {
                String next = identifier();
                if (next == null || !next.matches("(?i)CHAR|CHARACTER|VARCHAR")) throw new IllegalArgumentException("NATIONAL 后应为字符类型");
                optionalWord("VARYING");
            } else if (upper.equals("LONG")) {
                String next = identifier();
                if (next == null || !next.matches("(?i)VARCHAR|VARBINARY")) throw new IllegalArgumentException("LONG 后应为 VARCHAR 或 VARBINARY");
            }
            int end = position;
            space();
            if (position < text.length() && text.charAt(position) == '(') {
                int open = position, close = matchParen(position);
                String arguments = text.substring(open + 1, close).trim();
                if (upper.equals("ENUM") || upper.equals("SET")) {
                    Cursor values = new Cursor(arguments, noBackslashEscapes);
                    while (true) {
                        values.space();
                        if (values.position >= arguments.length() || arguments.charAt(values.position) != '\'')
                            throw new IllegalArgumentException("ENUM/SET 参数应为单引号字符串");
                        values.quoted('\''); values.space();
                        if (values.position == arguments.length()) break;
                        if (arguments.charAt(values.position++) != ',') throw new IllegalArgumentException("ENUM/SET 参数格式错误");
                    }
                } else if (!arguments.matches("\\d+(?:\\s*,\\s*\\d+)?")) throw new IllegalArgumentException("类型参数应为长度或精度数字");
                end = position;
            }
            while (true) {
                int checkpoint = position;
                space(); String modifier = identifier();
                if (modifier != null && modifier.matches("(?i)UNSIGNED|SIGNED|ZEROFILL")) end = position;
                else { position = checkpoint; break; }
            }
            position = end;
            return end;
        }
        boolean optionalWord(String word) {
            int checkpoint = position;
            String found = identifier();
            if (word.equalsIgnoreCase(found)) return true;
            position = checkpoint; return false;
        }
    }
}
