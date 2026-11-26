package com.jide.app.database;

import java.io.*;
import java.math.BigInteger;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.util.*;

public final class DatabaseExport {
    private DatabaseExport(){}
    public static final class Report {
        public final long tables,views,rows;
        Report(long tables,long views,long rows){this.tables=tables;this.views=views;this.rows=rows;}
    }
    interface Control {void statement(Statement statement)throws SQLException;void check()throws SQLException;}
    private enum Kind {NUMBER,TEXT,BINARY,BIT,TEMPORAL,TIMESTAMP,SPATIAL}
    private static final class Column {
        final String name,type;final boolean generated;final int bitWidth;
        Column(String name,String type,String extra)throws SQLException{
            if(name==null||name.isEmpty()||type==null||type.isEmpty())throw new SQLException("数据库返回了不完整的导出字段定义");
            this.name=name;this.type=type;generated=extra!=null&&extra.toUpperCase(Locale.ROOT).matches("(?s).*\\b(?:VIRTUAL|STORED|PERSISTENT)\\b.*");
            bitWidth=base().equals("BIT")?parseBitWidth():0;
        }
        String base(){return type.trim().split("[ (]",2)[0].toUpperCase(Locale.ROOT);}
        int parseBitWidth()throws SQLException{
            java.util.regex.Matcher match=java.util.regex.Pattern.compile("(?i)^BIT\\s*(?:\\(\\s*([0-9]{1,2})\\s*\\))?$").matcher(type.trim());
            if(match.matches()){int width=match.group(1)==null?1:Integer.parseInt(match.group(1));if(width>=1&&width<=64)return width;}
            throw new SQLException("字段 "+name+" 的 BIT 长度无效，未生成成功文件");
        }
        Kind kind()throws SQLException{
            String base=base();
            if(base.matches("TINYINT|SMALLINT|MEDIUMINT|INT|INTEGER|BIGINT|DECIMAL|DEC|NUMERIC|FIXED|FLOAT|DOUBLE|REAL|BOOL|BOOLEAN|YEAR"))return Kind.NUMBER;
            if(base.equals("BIT"))return Kind.BIT;
            if(base.matches("BINARY|VARBINARY|TINYBLOB|BLOB|MEDIUMBLOB|LONGBLOB"))return Kind.BINARY;
            if(base.equals("TIMESTAMP"))return Kind.TIMESTAMP;
            if(base.matches("DATE|TIME|DATETIME"))return Kind.TEMPORAL;
            if(base.matches("GEOMETRY|POINT|LINESTRING|POLYGON|MULTIPOINT|MULTILINESTRING|MULTIPOLYGON|GEOMETRYCOLLECTION"))return Kind.SPATIAL;
            if(base.matches("CHAR|VARCHAR|NCHAR|NVARCHAR|TINYTEXT|TEXT|MEDIUMTEXT|LONGTEXT|ENUM|SET|JSON|UUID|INET4|INET6"))return Kind.TEXT;
            throw new SQLException("字段 "+name+" 的类型 "+type+" 暂不支持完整数据导出，未生成成功文件");
        }
    }
    static Report write(Connection connection,DatabaseEngine.Table table,String requestedSchema,boolean includeData,OutputStream output,boolean mysql,Control control)throws SQLException{
        if(output==null)throw new IllegalArgumentException("请选择导出输出流");
        String schema=requestedSchema;
        if(table!=null){schema=owner(table);if(!"TABLE".equalsIgnoreCase(table.type)&&!"VIEW".equalsIgnoreCase(table.type))throw new IllegalArgumentException("只能导出普通数据表或视图");DatabaseTableDefinition.validateObjectName(table.name);}
        DatabaseTableDefinition.validateObjectName(schema);
        Writer writer=new BufferedWriter(new OutputStreamWriter(output,StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)),16384);
        try{
            Context context=new Context(connection,writer,mysql,control);String mode=context.mode();
            List<DatabaseEngine.Table> objects=table==null?context.tables(schema):Collections.singletonList(table);
            context.header(schema,mode,includeData);
            if(table==null)for(DatabaseEngine.Table object:objects)if(isView(object))context.viewPlaceholder(object);
            long tables=0,views=0,rows=0;
            for(DatabaseEngine.Table object:objects)if(!isView(object)){
                context.ddl(object);tables++;
                if(includeData)rows+=context.rows(object);
            }
            for(DatabaseEngine.Table object:objects)if(isView(object)){
                if(table==null)writer.write("DROP TABLE "+qualified(object)+";\n");
                context.ddl(object);views++;
            }
            context.footer();control.check();writer.flush();control.check();return new Report(tables,views,rows);
        }catch(IOException error){throw new SQLException("写入 SQL 导出文件失败: "+error.getMessage(),error);}
    }
    private static String owner(DatabaseEngine.Table table){return table.catalog!=null&&!table.catalog.isEmpty()?table.catalog:table.schema;}
    private static String quote(String value){return DatabaseEngine.quoteIdentifier(value);}
    private static String qualified(DatabaseEngine.Table table){return quote(owner(table))+"."+quote(table.name);}
    private static boolean isView(DatabaseEngine.Table table){return "VIEW".equalsIgnoreCase(table.type);}
    private static final class Context {
        final Connection connection;final Writer writer;final boolean mysql;final Control control;final String charset,asWkb,srid,fromWkb;String ddlMode;
        Context(Connection connection,Writer writer,boolean mysql,Control control)throws SQLException{
            this.connection=connection;this.writer=writer;this.mysql=mysql;this.control=control;
            DatabaseMetaData meta=connection.getMetaData();int major=meta.getDatabaseMajorVersion(),minor=meta.getDatabaseMinorVersion();
            boolean legacy=mysql&&major>0&&(major<5||major==5&&minor<6);
            charset=major>0&&(major<5||major==5&&minor<5)?"utf8":"utf8mb4";
            asWkb=legacy?"AsWKB":"ST_AsWKB";srid=legacy?"SRID":"ST_SRID";fromWkb=legacy?"GeomFromWKB":"ST_GeomFromWKB";
        }
        Statement statement(boolean data)throws SQLException{
            Statement statement=connection.createStatement();boolean ready=false;
            try{
                control.statement(statement);statement.setMaxRows(0);
                try{statement.setQueryTimeout(DatabaseEngine.QUERY_TIMEOUT_SECONDS);}catch(SQLFeatureNotSupportedException ignored){}
                if(data)try{statement.setFetchSize(mysql?Integer.MIN_VALUE:200);}catch(SQLException error){
                    String state=error.getSQLState();if(state!=null&&state.startsWith("08"))throw error;
                    try{statement.setFetchSize(200);}catch(SQLFeatureNotSupportedException ignored){}
                }
                control.check();ready=true;return statement;
            }finally{if(!ready)statement.close();}
        }
        String mode()throws SQLException{
            try(Statement statement=statement(false);ResultSet result=statement.executeQuery("SELECT @@SESSION.sql_mode")){
                if(!result.next())throw new SQLException("无法读取 SQL 模式，未导出");String mode=result.getString(1);
                if(mode==null||!mode.matches("[a-zA-Z0-9_,]*"))throw new SQLException("数据库返回了无法安全保存的 SQL 模式");
                control.check();if(Arrays.asList(mode.toUpperCase(Locale.ROOT).split(",")).contains("NO_AUTO_VALUE_ON_ZERO"))return mode;
                return mode.isEmpty()?"NO_AUTO_VALUE_ON_ZERO":mode+",NO_AUTO_VALUE_ON_ZERO";
            }
        }
        List<DatabaseEngine.Table> tables(String schema)throws SQLException{
            List<DatabaseEngine.Table> result=new ArrayList<>();
            try(Statement statement=statement(false);ResultSet rows=statement.executeQuery("SHOW FULL TABLES FROM "+quote(schema))){
                while(rows.next()){
                    control.check();String name=rows.getString(1),type=rows.getString(2);DatabaseTableDefinition.validateObjectName(name);
                    if("VIEW".equalsIgnoreCase(type))result.add(new DatabaseEngine.Table(schema,null,name,"VIEW"));
                    else if("BASE TABLE".equalsIgnoreCase(type)||"TABLE".equalsIgnoreCase(type)||"SYSTEM VERSIONED".equalsIgnoreCase(type))result.add(new DatabaseEngine.Table(schema,null,name,"TABLE"));
                    else throw new SQLException("数据库对象类型 "+type+" 不在本次表和视图导出范围内");
                }
            }
            return result;
        }
        void header(String schema,String mode,boolean data)throws IOException{
            ddlMode=mode;
            writer.write("-- JIDE MySQL/MariaDB SQL export (UTF-8)\n-- Scope: tables and views; triggers, routines, events and grants are not included.\n");
            writer.write("-- Reads the current session's visible rows; concurrent writes/DDL can change results.\n-- No source transaction/locks/settings were changed; no cross-table snapshot consistency is promised.\n");
            writer.write(data?"-- Structure and all current table rows.\n":"-- Structure only.\n");
            writer.write("SET @JIDE_EXPORT_OLD_SQL_MODE=@@SESSION.SQL_MODE;\nSET @JIDE_EXPORT_OLD_FOREIGN_KEY_CHECKS=@@SESSION.FOREIGN_KEY_CHECKS;\nSET @JIDE_EXPORT_OLD_TIME_ZONE=@@SESSION.TIME_ZONE;\n");
            writer.write("SET @JIDE_EXPORT_OLD_CHARACTER_SET_CLIENT=@@SESSION.CHARACTER_SET_CLIENT;\nSET @JIDE_EXPORT_OLD_CHARACTER_SET_RESULTS=@@SESSION.CHARACTER_SET_RESULTS;\nSET @JIDE_EXPORT_OLD_COLLATION_CONNECTION=@@SESSION.COLLATION_CONNECTION;\n");
            writer.write("SET SQL_MODE='"+mode+"';\nSET FOREIGN_KEY_CHECKS=0;\nSET TIME_ZONE='+00:00';\nSET NAMES "+charset+";\nCREATE DATABASE IF NOT EXISTS "+quote(schema)+";\nUSE "+quote(schema)+";\n\n");
        }
        void footer()throws IOException{
            writer.write("\nSET SQL_MODE=@JIDE_EXPORT_OLD_SQL_MODE;\nSET FOREIGN_KEY_CHECKS=@JIDE_EXPORT_OLD_FOREIGN_KEY_CHECKS;\nSET TIME_ZONE=@JIDE_EXPORT_OLD_TIME_ZONE;\nSET CHARACTER_SET_CLIENT=@JIDE_EXPORT_OLD_CHARACTER_SET_CLIENT;\nSET CHARACTER_SET_RESULTS=@JIDE_EXPORT_OLD_CHARACTER_SET_RESULTS;\nSET COLLATION_CONNECTION=@JIDE_EXPORT_OLD_COLLATION_CONNECTION;\n-- Export completed.\n");
        }
        void ddl(DatabaseEngine.Table table)throws SQLException,IOException{
            writer.write("SET SQL_MODE='"+ddlMode+"';\n");
            try(Statement statement=statement(false);ResultSet result=statement.executeQuery("SHOW CREATE TABLE "+qualified(table))){
                if(!result.next())throw new SQLException("数据库未返回完整对象定义: "+table.name);
                try(Reader reader=result.getCharacterStream(2)){
                    if(reader==null)throw new SQLException("数据库未返回完整对象定义: "+table.name);
                    char[] buffer=new char[4096];int count;long length=0;char last=0;
                    while((count=reader.read(buffer))!=-1){control.check();writer.write(buffer,0,count);length+=count;for(int i=0;i<count;i++)if(!Character.isWhitespace(buffer[i]))last=buffer[i];}
                    if(length==0)throw new SQLException("数据库返回了空的对象定义: "+table.name);
                    if(last!=';')writer.write(';');writer.write("\n\n");control.check();
                }
            }
        }
        List<Column> columns(DatabaseEngine.Table table)throws SQLException{
            List<Column> columns=new ArrayList<>();Set<String> names=new HashSet<>();
            try(Statement statement=statement(false);ResultSet result=statement.executeQuery("SHOW FULL COLUMNS FROM "+qualified(table))){
                while(result.next()){
                    control.check();Column column=new Column(result.getString("Field"),result.getString("Type"),result.getString("Extra"));
                    if(!names.add(column.name))throw new SQLException("数据库返回了重复的导出字段");columns.add(column);
                }
            }
            if(columns.isEmpty())throw new SQLException("未找到完整导出字段: "+table.name);return columns;
        }
        void viewPlaceholder(DatabaseEngine.Table table)throws SQLException,IOException{
            List<Column> columns=columns(table);writer.write("-- Temporary stand-in for a view dependency; replaced by its definition below.\nCREATE TABLE "+qualified(table)+" (\n");
            for(int i=0;i<columns.size();i++){control.check();Column column=columns.get(i);writer.write("  "+quote(column.name)+" "+column.type+(i+1==columns.size()?"\n":",\n"));}
            writer.write(");\n\n");
        }
        long rows(DatabaseEngine.Table table)throws SQLException,IOException{
            List<Column> all=columns(table),columns=new ArrayList<>();List<Kind> kinds=new ArrayList<>();
            StringBuilder projection=new StringBuilder(),names=new StringBuilder();
            for(Column column:all)if(!column.generated){
                Kind kind=column.kind();if(names.length()>0){names.append(", ");projection.append(", ");}names.append(quote(column.name));String q=quote(column.name);
                if(kind==Kind.TIMESTAMP)projection.append("CAST(").append(q).append(" AS CHAR), UNIX_TIMESTAMP(").append(q).append(')');
                // JDBC 驱动对 BIT -> 二进制流或 BIT -> String 的支持并不一致。
                // 让服务端给出确切的无符号值，包括 BIT(64) 的最高位。
                // JDBC drivers do not consistently support BIT -> binary streams or BIT -> String.
                // Let the server expose its exact unsigned value, including the high bit of BIT(64).
                else if(kind==Kind.BIT)projection.append("CAST(").append(q).append(" AS UNSIGNED)");
                else if(kind==Kind.TEMPORAL||column.base().matches("UUID|INET4|INET6"))projection.append("CAST(").append(q).append(" AS CHAR)");
                else if(kind==Kind.SPATIAL)projection.append(asWkb).append('(').append(q).append("), ").append(srid).append('(').append(q).append(')');
                else projection.append(q);columns.add(column);kinds.add(kind);
            }
            String select="SELECT "+(projection.length()==0?"1":projection.toString())+" FROM "+qualified(table),insert="INSERT INTO "+qualified(table)+" ("+names+") VALUES (";
            // 已有行可能含有源端启用严格模式之前产生的零日期。
            // 这里的字面量与模式无关；之后每条 DDL 之前都要恢复源端的模式。
            // Existing rows may contain zero dates created before the source enabled strict modes.
            // Literals here are mode-independent; restore the source's mode before each later DDL.
            writer.write("SET SQL_MODE='NO_AUTO_VALUE_ON_ZERO';\n");
            long rows=0;
            try(Statement statement=statement(true);ResultSet result=statement.executeQuery(select)){
                while(result.next()){
                    control.check();writer.write(insert);int index=1;
                    for(int c=0;c<columns.size();c++){
                        control.check();if(c>0)writer.write(", ");Kind kind=kinds.get(c);
                        if(kind==Kind.NUMBER)number(result.getString(index++));
                        else if(kind==Kind.BIT)bits(result.getString(index++),columns.get(c).bitWidth);
                        else if(kind==Kind.TIMESTAMP){String value=result.getString(index++),epoch=result.getString(index++);timestamp(value,epoch);}
                        else if(kind==Kind.TEXT||kind==Kind.TEMPORAL)text(result.getCharacterStream(index++));
                        else if(kind==Kind.SPATIAL){
                            try(InputStream input=result.getBinaryStream(index++)){
                                String reference=result.getString(index++);
                                if(input==null)writer.write("NULL");else{
                                    if(reference==null||!reference.matches("[0-9]+"))throw new SQLException("无法完整导出空间字段的 SRID");
                                    writer.write(fromWkb+"(");binary(input);writer.write(", "+reference+")");
                                }
                            }
                        }else try(InputStream input=result.getBinaryStream(index++)){if(input==null)writer.write("NULL");else binary(input);}
                    }
                    writer.write(");\n");rows++;
                }
            }
            writer.write('\n');control.check();return rows;
        }
        void number(String value)throws SQLException,IOException{
            if(value==null){writer.write("NULL");return;}
            if(value.equalsIgnoreCase("true")){writer.write('1');return;}if(value.equalsIgnoreCase("false")){writer.write('0');return;}
            if(!value.matches("[-+]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][-+]?[0-9]+)?"))throw new SQLException("无法无损导出数值: "+value);
            writer.write(value);
        }
        void bits(String value,int width)throws SQLException,IOException{
            if(value==null){writer.write("NULL");return;}
            if(!value.matches("[0-9]{1,20}"))throw new SQLException("无法无损读取 BIT 字段的无符号值，未生成成功文件");
            String bits=new BigInteger(value).toString(2);
            if(bits.length()>width)throw new SQLException("BIT 字段值超出声明长度，未生成成功文件");
            writer.write("b'");for(int i=bits.length();i<width;i++)writer.write('0');writer.write(bits);writer.write('\'');control.check();
        }
        void timestamp(String value,String epoch)throws SQLException,IOException{
            if(value==null){if(epoch!=null)throw new SQLException("TIMESTAMP 的 NULL 和时间戳不一致");writer.write("NULL");return;}
            if(value.matches("0000-00-00 00:00:00(?:\\.0{1,6})?")){text(new StringReader(value));return;}
            if(epoch==null||!epoch.matches("[-+]?[0-9]+(?:\\.[0-9]{1,6})?"))throw new SQLException("无法无损读取 TIMESTAMP 的 UTC 时间戳，未生成成功文件");
            writer.write("FROM_UNIXTIME("+epoch+")");
        }
        void text(Reader reader)throws SQLException,IOException{
            if(reader==null){writer.write("NULL");return;}
            writer.write("CONVERT(X'");
            try(Reader input=reader;Writer encoded=new OutputStreamWriter(new HexOutput(writer),StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT))){
                char[] buffer=new char[4096];int count;while((count=input.read(buffer))!=-1){control.check();encoded.write(buffer,0,count);}
            }
            writer.write("' USING "+charset+")");control.check();
        }
        void binary(InputStream input)throws SQLException,IOException{
            writer.write("X'");byte[] buffer=new byte[4096];int count;
            while((count=input.read(buffer))!=-1){control.check();for(int i=0;i<count;i++){
                int value=buffer[i]&255;writer.write(HEX[value>>>4]);writer.write(HEX[value&15]);
            }}writer.write('\'');control.check();
        }
    }
    private static final char[]HEX="0123456789ABCDEF".toCharArray();
    private static final class HexOutput extends OutputStream {
        final Writer writer;HexOutput(Writer writer){this.writer=writer;}
        @Override public void write(int value)throws IOException{writer.write(HEX[value>>>4&15]);writer.write(HEX[value&15]);}
        @Override public void write(byte[]bytes,int start,int count)throws IOException{char[] chars=new char[Math.min(count,4096)*2];int end=start+count;while(start<end){int size=Math.min(chars.length/2,end-start);for(int i=0;i<size;i++){int value=bytes[start+i]&255;chars[i*2]=HEX[value>>>4];chars[i*2+1]=HEX[value&15];}writer.write(chars,0,size*2);start+=size;}}
    }
}
