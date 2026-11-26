package com.jide.app.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class DatabaseTreeBranchRows<T extends DatabaseTreeBranchRows.Node> {
    interface Node { String key(); int depth(); boolean open(); }
    private List<T> target=new ArrayList<>(),visible=new ArrayList<>();
    private final Map<String,Float> starts=new HashMap<>(),ends=new HashMap<>();
    private final Map<String,Long> ids=new HashMap<>();
    private final Set<String> activeKeys=new HashSet<>();
    private long nextId=1,generation;
    private String branch;
    private float fraction=1f,arrowStart,arrowEnd;
    private boolean animating;

    List<T> rows(){return Collections.unmodifiableList(visible);}
    long generation(){return generation;}
    boolean animating(){return animating;}
    long id(String key){Long id=ids.get(key);if(id==null){id=nextId++;ids.put(key,id);}return id;}
    float factor(String key){Float start=starts.get(key),end=ends.get(key);return start==null?1f:start+(end-start)*fraction;}
    boolean enabled(String key){return activeKeys.contains(key)&&(!ends.containsKey(key)||ends.get(key)>0f);}
    float rotation(T node){return node.key().equals(branch)?arrowStart+(arrowEnd-arrowStart)*fraction:node.open()?90f:0f;}

    /**
     * 返回 false 表示只重新绑定状态；正在进行的分支保持当前进度。
     * False means a status-only rebind; an in-flight branch keeps its current progress.
     */
    boolean update(List<T> next,String requestedBranch,boolean animate){
        activeKeys.clear();for(T node:next)activeKeys.add(node.key());
        if(same(target,next)){
            Map<String,T> latest=index(next);List<T> rebound=new ArrayList<>();
            for(T node:visible)rebound.add(latest.containsKey(node.key())?latest.get(node.key()):node);
            visible=rebound;target=new ArrayList<>(next);
            if(!animate&&animating){generation++;finish(generation);return true;}
            return false;
        }
        List<T> before=new ArrayList<>(visible);
        Map<String,Float> previousFactors=new HashMap<>();
        for(T node:before)previousFactors.put(node.key(),factor(node.key()));
        T previousParent=find(before,requestedBranch);
        float previousArrow=previousParent==null?0f:rotation(previousParent);
        String selected=requestedBranch;
        if(selected==null)selected=changedParent(target,next);
        if(animating&&!equal(branch,selected)){
            before=new ArrayList<>(target);previousFactors.clear();
            for(T node:before)previousFactors.put(node.key(),1f);
        }
        if(!equal(selected,requestedBranch)){
            previousParent=find(before,selected);previousArrow=previousParent==null?0f:rotation(previousParent);
        }
        generation++;starts.clear();ends.clear();animating=false;fraction=1f;branch=null;
        target=new ArrayList<>(next);visible=new ArrayList<>(next);
        T parent=find(next,selected);T oldParent=find(before,selected);
        if(!animate||parent==null||oldParent==null||!outsideSame(before,next,selected))return true;
        Map<String,T> old=index(before),fresh=index(next);
        Set<String> removed=new HashSet<>(),added=new HashSet<>();
        for(T node:descendants(before,selected))if(!fresh.containsKey(node.key()))removed.add(node.key());
        for(T node:descendants(next,selected))if(!old.containsKey(node.key()))added.add(node.key());
        // 元数据替换是原子提交的；展开/折叠只对一个块做动画。
        // A metadata replacement is committed atomically; expansion/collapse animates one block.
        if(!removed.isEmpty()&&!added.isEmpty())return true;
        if(!removed.isEmpty()){
            visible=new ArrayList<>(before);
            for(int i=0;i<visible.size();i++){T node=visible.get(i);if(fresh.containsKey(node.key()))visible.set(i,fresh.get(node.key()));}
        }
        for(T node:descendants(visible,selected)){
            Float value=previousFactors.get(node.key());float start=value==null?0f:value;
            float end=fresh.containsKey(node.key())?1f:0f;
            if(start!=end||!fresh.containsKey(node.key())){starts.put(node.key(),start);ends.put(node.key(),end);}
        }
        branch=selected;arrowStart=previousArrow;arrowEnd=parent.open()?90f:0f;
        animating=!starts.isEmpty()||arrowStart!=arrowEnd;
        fraction=animating?0f:1f;
        return true;
    }
    boolean advance(long token,float value){
        if(token!=generation||!animating)return false;
        fraction=Math.max(0f,Math.min(1f,value));return true;
    }
    boolean finish(long token){
        if(token!=generation)return false;
        visible=new ArrayList<>(target);starts.clear();ends.clear();branch=null;fraction=1f;animating=false;return true;
    }
    private static boolean equal(Object a,Object b){return a==null?b==null:a.equals(b);}
    private static <T extends Node> boolean same(List<T> a,List<T> b){
        if(a.size()!=b.size())return false;
        for(int i=0;i<a.size();i++)if(!a.get(i).key().equals(b.get(i).key())||a.get(i).open()!=b.get(i).open())return false;
        return true;
    }
    private static <T extends Node> Map<String,T> index(List<T> rows){Map<String,T> result=new LinkedHashMap<>();for(T row:rows)result.put(row.key(),row);return result;}
    private static <T extends Node> T find(List<T> rows,String key){if(key!=null)for(T node:rows)if(node.key().equals(key))return node;return null;}
    private static <T extends Node> List<T> descendants(List<T> rows,String key){
        List<T> result=new ArrayList<>();boolean found=false;int depth=0;
        for(T node:rows){if(found){if(node.depth()<=depth)break;result.add(node);}else if(node.key().equals(key)){found=true;depth=node.depth();}}
        return result;
    }
    private static <T extends Node> boolean outsideSame(List<T> before,List<T> after,String key){
        Set<String> children=new HashSet<>();for(T node:descendants(before,key))children.add(node.key());for(T node:descendants(after,key))children.add(node.key());
        List<String> a=new ArrayList<>(),b=new ArrayList<>();for(T node:before)if(!children.contains(node.key()))a.add(node.key());for(T node:after)if(!children.contains(node.key()))b.add(node.key());return a.equals(b);
    }
    private static <T extends Node> String changedParent(List<T> before,List<T> after){
        Map<String,T> old=index(before),fresh=index(after);
        for(int pass=0;pass<2;pass++){
            List<T> rows=pass==0?after:before;Map<String,T> other=pass==0?old:fresh;
            for(int i=0;i<rows.size();i++)if(!other.containsKey(rows.get(i).key())){
                int depth=rows.get(i).depth();
                for(int p=i-1;p>=0;p--)if(rows.get(p).depth()<depth&&other.containsKey(rows.get(p).key()))return rows.get(p).key();
            }
        }
        return null;
    }
}
