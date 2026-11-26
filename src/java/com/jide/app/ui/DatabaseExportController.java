package com.jide.app.ui;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import com.jide.app.R;
import com.jide.app.database.DatabaseExport;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class DatabaseExportController {
    public static final int SAVE_EXPORT=132;
    public interface Callback { void complete(DatabaseExport.Report report,Throwable failure); }
    public interface Listener {
        void prepare(File file,Callback callback);void finished(String message);void saving();
        default void cancelled(){}
    }
    private final Activity activity;
    private final Listener listener;
    private final boolean dark;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final String suggestedName;
    private File file;
    private String summary;
    private boolean prepared,choosing,saving;
    private volatile boolean closed,saved;
    private Uri destination;
    private DatabaseExportProgressDialog progress;

    public DatabaseExportController(Activity activity,String objectName,boolean data,Listener listener){
        this(activity,AppDialogs.isDark(activity),objectName,data,listener);
    }
    public DatabaseExportController(Activity activity,boolean dark,String objectName,boolean data,Listener listener){
        this.activity=activity;this.dark=dark;this.listener=listener;
        String name=objectName==null?"database":objectName.replaceAll("[^\\p{L}\\p{N}._-]","_");
        if(name.isEmpty())name="database";if(name.length()>80)name=name.substring(0,80);
        suggestedName=name+(data?"-data.sql":"-structure.sql");
    }
    private DatabaseExportController(Activity activity,boolean dark,Bundle state,Listener listener)throws IOException{
        this.activity=activity;this.dark=dark;this.listener=listener;suggestedName=state.getString("name","database.sql");
        File directory=directory(activity);String local=state.getString("file","");
        file=new File(directory,local);
        if(!local.startsWith("database-export-")||!local.endsWith(".sql")||!file.getCanonicalFile().getParentFile().equals(directory.getCanonicalFile())||!file.isFile())throw new IOException("导出缓存已失效");
        summary=state.getString("summary","");prepared=true;choosing=true;
    }
    public static DatabaseExportController restore(Activity activity,Bundle state,Listener listener){
        return restore(activity,AppDialogs.isDark(activity),state,listener);
    }
    public static DatabaseExportController restore(Activity activity,boolean dark,Bundle state,Listener listener){
        if(state==null)return null;
        try{return new DatabaseExportController(activity,dark,state,listener);}catch(IOException|RuntimeException error){return null;}
    }
    public Bundle saveState(){
        if(closed||!prepared||!choosing||saving||file==null)return null;
        Bundle state=new Bundle();state.putString("file",file.getName());state.putString("name",suggestedName);state.putString("summary",summary);return state;
    }
    public void start(){
        if(closed||file!=null)return;
        try{
            showProgress(R.string.database_export_preparing);
            if(closed)return;
            File directory=directory(activity);if(!directory.isDirectory()&&!directory.mkdirs()&&!directory.isDirectory())throw new IOException("不能创建导出缓存目录");
            file=File.createTempFile("database-export-",".sql",directory);
            listener.prepare(file,(report,failure)->{
                if(closed){file.delete();return;}
                if(prepared||choosing||saving)return;
                if(failure!=null){
                    finish(failure instanceof java.util.concurrent.CancellationException?activity.getString(R.string.database_export_cancelled)
                            :activity.getString(R.string.database_export_failed,error(failure)));return;
                }
                summary=activity.getString(R.string.database_export_saved,report.tables,report.views,report.rows);prepared=true;chooseDestination();
            });
        }catch(Exception failure){finish(activity.getString(R.string.database_export_failed,error(failure)));}
    }
    private static File directory(Activity activity){return new File(activity.getCacheDir(),"database/exports");}
    private void chooseDestination(){
        if(closed||!prepared)return;
        hideProgress();
        Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/sql").putExtra(Intent.EXTRA_TITLE,suggestedName);
        try{choosing=true;activity.startActivityForResult(intent,SAVE_EXPORT);}
        catch(RuntimeException failure){choosing=false;finish(activity.getString(R.string.database_export_failed,error(failure)));}
    }
    public boolean onActivityResult(int requestCode,int resultCode,Intent data){
        if(requestCode!=SAVE_EXPORT)return false;
        if(closed||saving||!choosing)return true;choosing=false;
        Uri uri=data==null?null:data.getData();
        if(resultCode!=Activity.RESULT_OK||uri==null){finish(activity.getString(R.string.database_export_cancelled));return true;}
        destination=uri;saving=true;showProgress(R.string.database_export_saving);listener.saving();
        try{worker.execute(()->copy(uri));}
        catch(RuntimeException failure){deleteDocument(uri);finish(activity.getString(R.string.database_export_failed,error(failure)));}
        return true;
    }
    private void copy(Uri uri){
        Throwable failure=null;
        try{
            try(InputStream input=new FileInputStream(file);OutputStream output=activity.getContentResolver().openOutputStream(uri,"wt")){
                if(output==null)throw new IOException("无法打开导出目标");
                byte[] buffer=new byte[32768];int count;
                while((count=input.read(buffer))>=0){if(closed||Thread.currentThread().isInterrupted())throw new IOException("保存已取消");output.write(buffer,0,count);}
                output.flush();
            }
            if(closed||Thread.currentThread().isInterrupted())throw new IOException("保存已取消");saved=true;
        }catch(Throwable error){failure=error;deleteDocument(uri);}
        finally{if(file!=null)file.delete();}
        final Throwable error=failure;handler.post(()->{
            if(closed)return;
            finish(error==null?summary:activity.getString(R.string.database_export_failed,error(error)));
        });
    }
    public void close(boolean preserveReady){
        if(closed)return;closed=true;worker.shutdownNow();hideProgress();
        if(!(preserveReady&&prepared&&choosing&&!saving)&&file!=null)file.delete();
        if(destination!=null&&!saved){final Uri uri=destination;Thread cleanup=new Thread(()->deleteDocument(uri),"database-export-cleanup");cleanup.setDaemon(true);cleanup.start();}
    }
    private void finish(String message){
        if(closed)return;closed=true;worker.shutdown();hideProgress();if(file!=null)file.delete();listener.finished(message);
    }
    public void cancel(){
        if(closed)return;
        if(saved){finish(summary);return;}
        close(false);
        try{listener.cancelled();}finally{listener.finished(activity.getString(R.string.database_export_cancelled));}
    }
    private void showProgress(int message){
        hideProgress();progress=DatabaseExportProgressDialog.show(activity,dark,message,this::cancel);
    }
    private void hideProgress(){if(progress!=null){progress.close();progress=null;}}
    private void deleteDocument(Uri uri){
        try{DocumentsContract.deleteDocument(activity.getContentResolver(),uri);}catch(Exception ignored){}
    }
    private static String error(Throwable error){return error.getMessage()==null?error.getClass().getSimpleName():error.getMessage();}
}
