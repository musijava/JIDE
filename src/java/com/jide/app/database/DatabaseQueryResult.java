package com.jide.app.database;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.*;

public final class DatabaseQueryResult implements AutoCloseable {
    public static final int PAGE_CHARACTER_BUDGET=2*1024*1024;
    private static final int INDEX_ENTRY_BYTES=21;
    public final List<String> columns;
    public final long totalRows,elapsedMillis;
    public final int updateCount;
    private final File data;
    private final Map<Integer,Index> indices=new HashMap<>();
    private boolean closed;
    private static final class Index{final File file;final long count;Index(File file,long count){this.file=file;this.count=count;}}
    private DatabaseQueryResult(List<String>columns,long totalRows,int updateCount,long elapsedMillis,File data){
        this.columns=Collections.unmodifiableList(new ArrayList<>(columns));this.totalRows=totalRows;this.updateCount=updateCount;this.elapsedMillis=elapsedMillis;this.data=data;
    }
    public static void checkPageSize(int size){if(size<1||size>DatabaseTableData.MAX_PAGE_SIZE)throw new IllegalArgumentException("每页行数应为 1–"+DatabaseTableData.MAX_PAGE_SIZE);}
    static DatabaseQueryResult update(int count,long started,int pageSize){return new DatabaseQueryResult(Collections.emptyList(),0,count,elapsed(started),null);}
    private static long elapsed(long started){return Math.max(0,(System.nanoTime()-started)/1000000L);}
    private static void checkCancelled()throws IOException{if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("读取查询结果已取消");}
    public synchronized DatabaseEngine.Result page(long pageIndex,int pageSize)throws SQLException{
        checkPageSize(pageSize);if(closed)throw new SQLException("查询结果已关闭，请重新执行查询");
        if(data==null)return new DatabaseEngine.Result(columns,Collections.emptyList(),updateCount,false,elapsedMillis,0,0,0,0,pageSize,true);
        try{
            checkCancelled();Index index=indices.get(pageSize);if(index==null){index=buildIndex(pageSize);indices.put(pageSize,index);}
            if(pageIndex<0||pageIndex>=index.count)throw new IllegalArgumentException("查询页超出结果范围");
            long position,offset;int count;boolean truncated;
            try(RandomAccessFile pages=new RandomAccessFile(index.file,"r")){
                pages.seek(Math.multiplyExact(pageIndex,(long)INDEX_ENTRY_BYTES));position=pages.readLong();offset=pages.readLong();count=pages.readInt();truncated=pages.readBoolean();
            }
            List<List<String>> rows=new ArrayList<>();
            try(RandomAccessFile values=new RandomAccessFile(data,"r")){
                values.seek(position);
                for(int row=0;row<count;row++){
                    checkCancelled();int bytes=values.readInt();int chars=values.readInt();values.readBoolean();
                    if(bytes<columns.size()*4||chars<0||chars>PAGE_CHARACTER_BUDGET)throw new IOException("结果缓存行格式无效");
                    long end=values.getFilePointer()+bytes;List<String> cells=new ArrayList<>();
                    for(int c=0;c<columns.size();c++){
                        checkCancelled();int length=values.readInt();if(length==-1){cells.add(null);continue;}
                        if(length<0||length>DatabaseEngine.MAX_CELL_CHARS*4+4||length>end-values.getFilePointer())throw new IOException("结果缓存单元格无效");
                        byte[] encoded=new byte[length];values.readFully(encoded);cells.add(new String(encoded,StandardCharsets.UTF_8));
                    }
                    if(values.getFilePointer()!=end)throw new IOException("结果缓存行长度无效");rows.add(cells);
                }
            }
            checkCancelled();return new DatabaseEngine.Result(columns,rows,-1,truncated,elapsedMillis,offset,totalRows,pageIndex,index.count,pageSize,true);
        }catch(IOException|ArithmeticException error){throw new SQLException("无法读取查询结果缓存: "+error.getMessage(),error);}
    }
    private Index buildIndex(int pageSize)throws IOException{
        File file=File.createTempFile("query-pages-",".tmp",data.getParentFile());boolean complete=false;long pageCount=0;
        try{
          try(RandomAccessFile values=new RandomAccessFile(data,"r");DataOutputStream pages=new DataOutputStream(new BufferedOutputStream(new FileOutputStream(file)))){
            long row=0,pageStart=0,pageOffset=0;int pageRows=0,pageChars=0;boolean clipped=false;
            while(row<totalRows){
                checkCancelled();long start=values.getFilePointer();int bytes=values.readInt(),chars=values.readInt();boolean truncated=values.readBoolean();
                if(bytes<columns.size()*4||chars<0||chars>PAGE_CHARACTER_BUDGET||bytes>values.length()-values.getFilePointer())throw new IOException("查询结果缓存不完整");
                if(pageRows>0&&(pageRows>=pageSize||pageChars+chars>PAGE_CHARACTER_BUDGET)){
                    writeIndex(pages,pageStart,pageOffset,pageRows,clipped);pageCount++;pageRows=0;pageChars=0;clipped=false;
                }
                if(pageRows==0){pageStart=start;pageOffset=row;}
                pageRows++;pageChars+=chars;clipped|=truncated;row++;values.seek(values.getFilePointer()+bytes);
            }
            if(pageRows>0||totalRows==0){writeIndex(pages,pageStart,pageOffset,pageRows,clipped);pageCount++;}
          }
            complete=true;return new Index(file,pageCount);
        }finally{if(!complete)file.delete();}
    }
    private static void writeIndex(DataOutputStream out,long position,long offset,int count,boolean clipped)throws IOException{out.writeLong(position);out.writeLong(offset);out.writeInt(count);out.writeBoolean(clipped);}
    @Override public synchronized void close(){if(closed)return;closed=true;for(Index index:indices.values())index.file.delete();indices.clear();if(data!=null)data.delete();}

    static final class Builder implements AutoCloseable{
        final List<String>columns;final int pageSize;final File data;final DataOutputStream output;long rows;boolean transferred;
        Builder(File directory,List<String>columns,int pageSize)throws IOException{
            if(directory==null||!directory.isDirectory()&&!directory.mkdirs()&&!directory.isDirectory())throw new IOException("不能创建查询结果缓存目录");
            this.columns=new ArrayList<>(columns);this.pageSize=pageSize;data=File.createTempFile("query-",".tmp",directory);
            DataOutputStream stream=null;try{stream=new DataOutputStream(new BufferedOutputStream(new FileOutputStream(data)));}finally{if(stream==null)data.delete();}output=stream;
        }
        void append(List<String>values,boolean truncated)throws IOException{
            checkCancelled();if(values.size()!=columns.size())throw new IOException("结果列数发生变化");
            int length=columns.size()*4,characters=0;List<byte[]>encoded=new ArrayList<>();
            for(String value:values){byte[]bytes=value==null?null:value.getBytes(StandardCharsets.UTF_8);encoded.add(bytes);if(bytes!=null){length+=bytes.length;characters+=value.length();}}
            if(characters>PAGE_CHARACTER_BUDGET)throw new IOException("查询结果单行超过预览预算");
            output.writeInt(length);output.writeInt(characters);output.writeBoolean(truncated);
            for(byte[]bytes:encoded){output.writeInt(bytes==null?-1:bytes.length);if(bytes!=null)output.write(bytes);}rows++;
        }
        DatabaseQueryResult finish(long started)throws IOException{
            checkCancelled();output.close();DatabaseQueryResult result=new DatabaseQueryResult(columns,rows,-1,elapsed(started),data);
            boolean complete=false;try{result.indices.put(pageSize,result.buildIndex(pageSize));complete=true;transferred=true;return result;}finally{if(!complete)result.close();}
        }
        @Override public void close()throws IOException{try{output.close();}finally{if(!transferred)data.delete();}}
    }
}
