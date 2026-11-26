package com.jide.app.ui;

final class DatabaseResultRowsGeometry {
    final int count,stride,viewport,content,range,offset;
    DatabaseResultRowsGeometry(int count,int rowHeight,int divider,int height,int paddingTop,int paddingBottom,int first,int firstTop){
        this.count=Math.max(0,count);
        stride=(int)Math.min(Integer.MAX_VALUE,(long)Math.max(1,rowHeight)+Math.max(0,divider));
        viewport=Math.max(0,height-Math.max(0,paddingTop)-Math.max(0,paddingBottom));
        long extent=(long)this.count*Math.max(1,rowHeight)+(long)Math.max(0,this.count-1)*Math.max(0,divider);
        content=(int)Math.min(Integer.MAX_VALUE,extent);
        range=(int)Math.min(Integer.MAX_VALUE,Math.max(0L,extent-viewport));
        long position=(long)Math.max(0,first)*stride-(firstTop-Math.max(0,paddingTop));
        offset=(int)Math.max(0L,Math.min(range,position));
    }
    int rowForOffset(int value){return count==0?0:Math.min(count-1,clamp(value)/stride);}
    /**
     * setSelectionFromTop 的 y 参数相对 ListView 的内边距计算。
     * setSelectionFromTop's y argument is relative to ListView's padding.
     */
    int topForOffset(int value){return -(clamp(value)%stride);}
    private int clamp(int value){return Math.max(0,Math.min(range,value));}
}
