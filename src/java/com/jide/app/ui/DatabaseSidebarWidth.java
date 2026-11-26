package com.jide.app.ui;

public final class DatabaseSidebarWidth {
    private DatabaseSidebarWidth(){}
    public static int rowWidthPx(int depth,int indent,int start,int end,int mark,int icon,int name,int state,int action){
        long value=(long)Math.max(0,depth)*Math.max(0,indent);
        for(int part:new int[]{start,end,mark,icon,name,state,action})value+=Math.max(0,part);
        return (int)Math.min(Integer.MAX_VALUE,value);
    }
}
