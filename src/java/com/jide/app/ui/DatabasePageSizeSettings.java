package com.jide.app.ui;

import com.jide.app.database.DatabaseTableData;

public final class DatabasePageSizeSettings {
    public static final String PREFS="database.table",KEY="page_size";
    public static final int DEFAULT_SIZE=200;
    private DatabasePageSizeSettings(){}
    public static boolean valid(int value){return value>=1&&value<=DatabaseTableData.MAX_PAGE_SIZE;}
    public static int restore(int value){return valid(value)?value:DEFAULT_SIZE;}
    public static int parse(String text){
        if(text==null||!text.matches("[0-9]{1,5}"))throw new IllegalArgumentException();
        int value=Integer.parseInt(text);
        if(!valid(value))throw new IllegalArgumentException();
        return value;
    }
}
