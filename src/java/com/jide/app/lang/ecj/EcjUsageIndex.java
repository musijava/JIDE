package com.jide.app.lang.ecj;

import com.jide.app.editor.MethodUsage;
import com.jide.app.lang.completion.ProjectClasspath;
import com.jide.app.project.ProjectFiles;
import com.jide.app.project.ProjectSourceModel;
import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;
import org.eclipse.jdt.core.compiler.InvalidInputException;
import org.eclipse.jdt.internal.compiler.parser.Scanner;
import org.eclipse.jdt.internal.compiler.parser.TerminalTokens;

final class EcjUsageIndex {
    private static final int MAX_BOUND_FILES=128, MAX_OWNERS=64;
    private static final int PROGRESS_FILES=4;
    private static final long PROGRESS_NANOS=100000000L;
    private static final Map<ProjectSourceModel,EcjUsageIndex> PROJECTS=new WeakHashMap<ProjectSourceModel,EcjUsageIndex>();

    static EcjUsageIndex forProject(ProjectSourceModel model) {
        if (model == null) return new EcjUsageIndex();
        synchronized (PROJECTS) {
            EcjUsageIndex index=PROJECTS.get(model);
            if (index == null) {index=new EcjUsageIndex();PROJECTS.put(model,index);}
            return index;
        }
    }

    private static final class Words {
        final Set<String> names;
        final String packageName;
        final boolean unknown;
        Words(Set<String> names,String packageName,boolean unknown) {
            this.names=Collections.unmodifiableSet(names);this.packageName=packageName;this.unknown=unknown;
        }
    }

    private static Words words(String source,EcjCompletionCore.Cancel cancel) {
        Set<String> names=new HashSet<String>();
        Scanner scanner=new Scanner();
        scanner.tokenizeComments=true;
        scanner.sourceLevel=EcjOptions.create().sourceLevel;
        scanner.complianceLevel=scanner.sourceLevel;
        scanner.setSource(source.toCharArray());
        StringBuilder packageName=new StringBuilder();
        boolean inPackage=false,unknown=false;
        try {
            while (true) {
                check(cancel);
                int token=scanner.getNextToken();
                if (token == TerminalTokens.TokenNameEOF) break;
                String spelling=new String(scanner.getCurrentTokenSource());
                if (token == TerminalTokens.TokenNamepackage) {inPackage=true;continue;}
                if (inPackage) {
                    if (token == TerminalTokens.TokenNameSEMICOLON) inPackage=false;
                    else if (token == TerminalTokens.TokenNameIdentifier || token == TerminalTokens.TokenNameDOT)
                        packageName.append(spelling);
                }
                // IDEA 的开销索引会查询所有上下文，包括注释和字符串内容。
                // IDEA's cost index queries all contexts, including comments and string contents.
                // 这些词只用于挑选候选文件；实际计数需要解析绑定。
                // These words select candidate files only; actual counts require resolved bindings.
                for (int i=0;i<spelling.length();) {
                    int first=spelling.codePointAt(i);
                    if (!Character.isJavaIdentifierStart(first)) {i+=Character.charCount(first);continue;}
                    int start=i;i+=Character.charCount(first);
                    while(i<spelling.length() && Character.isJavaIdentifierPart(spelling.codePointAt(i)))
                        i+=Character.charCount(spelling.codePointAt(i));
                    names.add(spelling.substring(start,i));
                }
            }
        } catch (InvalidInputException brokenSource) {
            // 有问题的转义或字符串不得让未扫描的后缀被当作已知。
            // A malformed escape/string must never mark the unscanned suffix as scanned.
            unknown=true;
        }
        return new Words(names,packageName.toString(),unknown || inPackage);
    }

    private static final class Source {
        final String path,text;
        final long modified,size;
        final boolean disk;
        final Words words;
        Source(String path,String text,long modified,long size,boolean disk,Words words) {
            this.path=path;this.text=text;this.modified=modified;this.size=size;this.disk=disk;this.words=words;
        }
        boolean stable() {
            if (!disk) return true;
            File file=new File(path);
            return file.isFile() && modified==file.lastModified() && size==file.length();
        }
    }

    private static final class Catalog {
        final Map<String,Source> files;
        final Map<String,Set<String>> inverted;
        final Set<String> unknown;
        final Map<String,Long> directories;
        final boolean complete;
        Catalog(Map<String,Source> files,Map<String,Set<String>> inverted,Set<String> unknown,
                Map<String,Long> directories,boolean complete) {
            this.files=Collections.unmodifiableMap(files);this.inverted=Collections.unmodifiableMap(inverted);
            this.unknown=Collections.unmodifiableSet(unknown);this.directories=Collections.unmodifiableMap(directories);
            this.complete=complete;
        }
        boolean stable() {
            for (Source source:files.values()) if (!source.stable()) return false;
            for (Map.Entry<String,Long> entry:directories.entrySet()) {
                File directory=new File(entry.getKey());
                if (!directory.isDirectory() || directory.lastModified()!=entry.getValue()) return false;
            }
            return true;
        }
    }

    private static final class Work {
        long diskReads,indexedFiles,resolvedFiles,externalHits,wordQueries;
    }

    private static final class Loader {
        final Catalog previous;
        final EcjCompletionCore.Cancel cancel;
        final Work work;
        final Map<String,Source> files=new LinkedHashMap<String,Source>();
        final Map<String,Long> directories=new LinkedHashMap<String,Long>();
        final Set<String> visited=new HashSet<String>();
        boolean complete=true;
        Loader(Catalog previous,EcjCompletionCore.Cancel cancel,Work work) {
            this.previous=previous;this.cancel=cancel;this.work=work;
        }
        void overlay(String path,String text) {
            if (path == null || text == null) return;
            Source old=previous == null ? null : previous.files.get(path);
            boolean same=old != null && old.text.equals(text);
            Words data=same ? old.words : words(text,cancel);
            if (old == null || data!=old.words) work.indexedFiles++;
            // 内容相同的工作副本可保留上次校验的磁盘时间戳，无需重新读取。
            // A same-content working copy can keep the last verified disk stamp unread.
            files.put(path,new Source(path,text,same ? old.modified : -1,same ? old.size : -1,false,data));
        }
        void read(File file) {
            check(cancel);
            String path=ProjectSourceModel.normalizePath(file.getPath());
            if (!visited.add(path)) return;
            if (file.isDirectory()) {
                long modified=file.lastModified();
                directories.put(path,modified);
                File[] children=file.listFiles();
                if (children == null) {complete=false;return;}
                Arrays.sort(children,new Comparator<File>() {
                    @Override public int compare(File a,File b){return a.getName().compareTo(b.getName());}
                });
                for (File child:children) read(child);
                if (modified!=file.lastModified()) throw new CancellationException("Usage source directory changed");
            } else if (file.getName().endsWith(".java") && !files.containsKey(path)) {
                long modified=file.lastModified(),size=file.length();
                Source old=previous == null ? null : previous.files.get(path);
                if (old != null && old.modified>=0 && old.modified==modified && old.size==size && file.isFile()) {
                    files.put(path,old.disk ? old : new Source(path,old.text,modified,size,true,old.words));return;
                }
                try {
                    String text=ProjectFiles.readText(file);work.diskReads++;
                    if (!file.isFile() || modified!=file.lastModified() || size!=file.length())
                        throw new CancellationException("Usage source changed while reading");
                    Words data=old != null && old.text.equals(text) ? old.words : words(text,cancel);
                    if (old == null || data!=old.words) work.indexedFiles++;
                    files.put(path,new Source(path,text,modified,size,true,data));
                } catch (IOException unreadable) {complete=false;}
            }
        }
        Catalog finish() {
            Map<String,Set<String>> inverted=previous == null ? new HashMap<String,Set<String>>()
                    : new HashMap<String,Set<String>>(previous.inverted);
            Set<String> mutable=new HashSet<String>();
            Set<String> unknown=new HashSet<String>();
            if (previous != null) {
                unknown.addAll(previous.unknown);
                for (Source old:previous.files.values()) {
                    Source current=files.get(old.path);
                    if (current != null && current.words==old.words) continue;
                    for (String name:old.words.names) {
                        Set<String> paths=inverted.get(name);
                        if (paths != null) {
                            if (mutable.add(name)) {paths=new LinkedHashSet<String>(paths);inverted.put(name,paths);}
                            paths.remove(old.path);if(paths.isEmpty())inverted.remove(name);
                        }
                    }
                    unknown.remove(old.path);
                }
            }
            for (Source source:files.values()) {
                Source old=previous == null ? null : previous.files.get(source.path);
                if (old != null && old.words==source.words) continue;
                for (String name:source.words.names) {
                    Set<String> paths=inverted.get(name);
                    if (paths == null) {paths=new LinkedHashSet<String>();inverted.put(name,paths);mutable.add(name);}
                    else if (mutable.add(name)) {paths=new LinkedHashSet<String>(paths);inverted.put(name,paths);}
                    paths.add(source.path);
                }
                if (source.words.unknown) unknown.add(source.path);
            }
            Map<String,Set<String>> frozen=new HashMap<String,Set<String>>();
            for (Map.Entry<String,Set<String>> entry:inverted.entrySet()) frozen.put(entry.getKey(),
                    mutable.contains(entry.getKey()) ? Collections.unmodifiableSet(entry.getValue()) : entry.getValue());
            return new Catalog(files,frozen,unknown,directories,complete);
        }
    }

    private static final class External {
        final int count,presenceCount;
        final boolean complete,exhaustive,presenceExhaustive;
        External(int count,int presenceCount,boolean complete,boolean exhaustive,boolean presenceExhaustive) {
            this.count=count;this.presenceCount=presenceCount;this.complete=complete;
            this.exhaustive=exhaustive;this.presenceExhaustive=presenceExhaustive;
        }
    }
    private static final class Owner {
        final String surface;
        final Map<String,External> external;
        Owner(String surface,Map<String,External> external) {
            this.surface=surface;this.external=Collections.unmodifiableMap(external);
        }
    }
    private static final class Bound {
        final List<SymbolNavigation.Location> locations;
        final boolean complete;
        Bound(List<SymbolNavigation.Location> locations,boolean complete) {
            this.locations=Collections.unmodifiableList(new ArrayList<SymbolNavigation.Location>(locations));
            this.complete=complete;
        }
    }
    private static final class State {
        final String configuration;
        final long identity,invalidations;
        final Catalog catalog;
        final Map<String,Owner> owners;
        final Map<String,Bound> bound;
        State(String configuration,long identity,long invalidations,Catalog catalog,
                Map<String,Owner> owners,Map<String,Bound> bound) {
            this.configuration=configuration;this.identity=identity;this.invalidations=invalidations;
            this.catalog=catalog;this.owners=Collections.unmodifiableMap(owners);this.bound=Collections.unmodifiableMap(bound);
        }
    }
    private static final class Search {
        final EcjMethodUsages.Declaration declaration;
        final Set<String> remaining;
        final Map<String,Set<String>> allowed;
        int count,presenceCount;
        boolean complete;
        Search(EcjMethodUsages.Declaration declaration,Map<String,Set<String>> candidates,boolean complete) {
            this.declaration=declaration;this.complete=complete;remaining=new LinkedHashSet<String>();
            this.allowed=candidates;remaining.addAll(candidates.keySet());
        }
    }

    private State state;
    private long diskReads,indexedFiles,resolvedFiles,externalHits,wordQueries;

    synchronized EcjMethodUsages.Statistics statistics() {
        return new EcjMethodUsages.Statistics(diskReads,indexedFiles,resolvedFiles,externalHits,wordQueries);
    }

    private static String configuration(String[] roots) {
        return EcjOptions.projectJdk()+"\n"+EcjOptions.projectJdkRevision()+"\n"
                +EcjOptions.warningsRevision()+"\n"+ProjectClasspath.keyOf(roots);
    }

    private static void validate(String configuration,String[] roots,ProjectSourceModel model,
            ProjectSourceModel.Snapshot snapshot,String path,String source,EcjCompletionCore.Cancel cancel) {
        check(cancel);
        if (!configuration.equals(configuration(roots)))
            throw new CancellationException("Usage classpath/options changed");
        if (model != null && (snapshot == null || !snapshot.environmentKey().equals(
                model.snapshot().withCurrentSource(path,source).environmentKey())))
            throw new CancellationException("Usage project snapshot changed");
        check(cancel);
    }

    private static Map<String,Integer> localCounts(EcjMethodUsages.Seed seed,boolean presence) {
        Map<String,Integer> counts=new HashMap<String,Integer>();
        for (EcjMethodUsages.Declaration declaration:seed.declarations) {
            Set<String> seen=new HashSet<String>();int count=0;
            for (SymbolNavigation.Location location:seed.locations) {
                if (location.declaration || presence && location.comment
                        || !seen.add(location.offset+":"+location.key)) continue;
                int matches=SymbolNavigation.matchingUsageKeys(declaration.referenceKeys,location.usageKeys);
                if (matches>0) {count+=presence ? 1 : matches;if(presence)break;}
            }
            counts.put(declaration.key,count);
        }
        return counts;
    }

    private static int localCount(Map<String,Integer> counts,EcjMethodUsages.Declaration declaration) {
        Integer value=counts.get(declaration.key);return value == null ? 0 : value;
    }

    private static List<Source> candidates(Catalog catalog,EcjMethodUsages.Declaration declaration,
            SymbolNavigation.UsageScope scope,
            String active,Work work) {
        work.wordQueries++;
        Set<String> found=new LinkedHashSet<String>();
        Set<String> indexed=catalog.inverted.get(declaration.name);
        if (indexed != null) found.addAll(indexed);
        found.addAll(catalog.unknown);
        List<Source> result=new ArrayList<Source>();
        for (String path:found) {
            if (path.equals(active)) continue;
            Source source=catalog.files.get(path);
            if (source != null && (scope.publicOrProtected || source.words.unknown
                    || scope.packageName.equals(source.words.packageName))) result.add(source);
        }
        return result;
    }

    private static Set<String> changed(Catalog before,Catalog after) {
        Set<String> result=new HashSet<String>();
        if (before == null) {result.addAll(after.files.keySet());return result;}
        for (Source source:before.files.values()) {
            Source current=after.files.get(source.path);
            if (current == null || !source.text.equals(current.text)) result.add(source.path);
        }
        for (Source source:after.files.values()) if (!before.files.containsKey(source.path)) result.add(source.path);
        return result;
    }

    synchronized List<MethodUsage> analyze(EcjMethodUsages.Seed seed,String source,String filePath,String[] inputRoots,
            ProjectSourceModel.Snapshot workingCopies,ProjectSourceModel model,EcjCompletionCore.Cancel cancel,
            boolean presence) {
        return analyze(seed,source,filePath,inputRoots,workingCopies,model,cancel,presence,null);
    }

    synchronized List<MethodUsage> analyze(EcjMethodUsages.Seed seed,String source,String filePath,String[] inputRoots,
            ProjectSourceModel.Snapshot workingCopies,ProjectSourceModel model,EcjCompletionCore.Cancel cancel,
            boolean presence,Consumer<List<MethodUsage>> progress) {
        check(cancel);
        String active=filePath == null ? "<current>" : ProjectSourceModel.normalizePath(filePath);
        String[] roots=inputRoots == null ? null : inputRoots.clone();
        String configuration=configuration(roots);
        validate(configuration,roots,model,workingCopies,filePath,source,cancel);
        if (seed == null || seed.declarations.isEmpty()) return Collections.emptyList();
        Map<String,Integer> local=localCounts(seed,presence);
        long lastProgress=0;
        if (!presence && progress != null) {
            publishProgress(progress,seed,local,null,null,null,configuration,roots,model,
                    workingCopies,filePath,source,cancel);
            lastProgress=System.nanoTime();
        }
        boolean externalNeeded=false;
        for (EcjMethodUsages.Declaration declaration:seed.declarations)
            if (!declaration.fileLocal && (!presence || declaration.mayBeUnused
                    && localCount(local,declaration)==0)) {externalNeeded=true;break;}
        if (!externalNeeded) {
            List<MethodUsage> result=new ArrayList<MethodUsage>();
            for (EcjMethodUsages.Declaration declaration:seed.declarations) {
                int count=localCount(local,declaration);
                result.add(new MethodUsage(declaration.header,declaration.start,declaration.end,
                        presence && count>0 ? 1 : count,seed.complete || presence && count>0,
                        declaration.mayBeUnused,declaration.field));
            }
            validate(configuration,roots,model,workingCopies,filePath,source,cancel);
            return Collections.unmodifiableList(result);
        }
        Work work=new Work();
        long identity=workingCopies == null ? 0 : workingCopies.identity();
        long invalidations=workingCopies == null ? 0 : workingCopies.invalidations();
        boolean context=state != null && configuration.equals(state.configuration)
                && identity==state.identity && invalidations==state.invalidations;
        Loader loader=new Loader(context ? state.catalog : null,cancel,work);
        if (workingCopies != null) for (Map.Entry<String,String> entry:workingCopies.sources().entrySet())
            loader.overlay(entry.getKey(),entry.getValue());
        loader.overlay(active,source);
        if (roots != null) for (String root:roots) if (root != null) {
            File file=new File(root);if (file.isDirectory()) loader.read(file);
        }
        Catalog catalog=loader.finish();
        Set<String> changed=changed(context ? state.catalog : null,catalog);
        Map<String,Owner> owners=new LinkedHashMap<String,Owner>();
        if (context && state.catalog.complete==catalog.complete) {
            if (changed.isEmpty()) owners.putAll(state.owners);
            else if (changed.size()==1) {
                String edited=changed.iterator().next();
                Owner retained=state.owners.get(edited);
                if (retained != null) owners.put(edited,retained);
            }
        }
        Owner previous=owners.get(active);
        boolean sameSurface=previous != null && seed.externalSurface != null
                && seed.externalSurface.equals(previous.surface);
        Map<String,External> external=new LinkedHashMap<String,External>();
        if (sameSurface) external.putAll(previous.external);
        Map<String,Bound> bound=new LinkedHashMap<String,Bound>();
        if (context && state.catalog.complete==catalog.complete
                && (changed.isEmpty() || changed.size()==1 && changed.contains(active) && sameSurface))
            bound.putAll(state.bound);
        bound.remove(active);
        Map<String,Search> searches=new LinkedHashMap<String,Search>();
        Map<String,List<Search>> byFile=new LinkedHashMap<String,List<Search>>();
        Map<String,External> answers=new HashMap<String,External>();
        for (EcjMethodUsages.Declaration declaration:seed.declarations) {
            check(cancel);
            if (declaration.fileLocal || presence && (!declaration.mayBeUnused
                    || localCount(local,declaration)>0)) continue;
            External cached=external.get(declaration.cacheKey);
            if (seed.complete && cached != null && (presence
                    ? cached.presenceExhaustive || cached.presenceCount>0 : cached.exhaustive)) {
                answers.put(declaration.key,cached);work.externalHits++;continue;
            }
            Map<String,Set<String>> files=new LinkedHashMap<String,Set<String>>();
            for(SymbolNavigation.UsageScope scope:declaration.referenceScopes.values()) {
                if(scope.fileLocal)continue;
                List<Source> candidates=candidates(catalog,declaration,scope,active,work);
                for(Source file:candidates) {
                    Set<String> keys=files.get(file.path);
                    if(keys==null){keys=new LinkedHashSet<String>();files.put(file.path,keys);}
                    keys.add(scope.key);
                }
            }
            Search search=new Search(declaration,files,catalog.complete);
            searches.put(declaration.key,search);
            for (String file:files.keySet()) {
                List<Search> values=byFile.get(file);
                if (values == null) {values=new ArrayList<Search>();byFile.put(file,values);}
                values.add(search);
            }
        }
        ProjectSourceModel.Snapshot allSources=null;
        int progressFiles=0;
        for (Map.Entry<String,List<Search>> file:byFile.entrySet()) {
            check(cancel);
            boolean needed=false;
            for (Search search:file.getValue()) if (!presence || search.presenceCount==0) {needed=true;break;}
            if (!needed) continue;
            Bound locations=bound.get(file.getKey());
            if (!seed.complete) locations=null;
            if (locations == null) {
                if (allSources == null) {
                    Map<String,String> texts=new LinkedHashMap<String,String>();
                    for (Source indexed:catalog.files.values()) texts.put(indexed.path,indexed.text);
                    ProjectSourceModel all=new ProjectSourceModel();all.update(texts);allSources=all.snapshot();
                }
                Source input=catalog.files.get(file.getKey());
                EcjResolveCore.Result resolved=EcjResolveCore.resolve(input.text,roots,input.path,allSources,cancel,true);
                check(cancel);work.resolvedFiles++;
                locations=new Bound(SymbolNavigation.collectResolved(input.path,resolved,cancel),
                        resolved != null && resolved.unit != null && resolved.compilationResult != null
                        && !resolved.compilationResult.hasErrors());
                bound.put(input.path,locations);
            }
            Set<String> seen=new HashSet<String>();
            Map<String,Integer> found=new HashMap<String,Integer>();
            Set<String> presenceFound=new HashSet<String>();
            for (SymbolNavigation.Location location:locations.locations) {
                if (location.declaration || !seen.add(location.offset+":"+location.key)) continue;
                for (Search search:file.getValue()) {
                    int matches=SymbolNavigation.matchingUsageKeys(search.allowed.get(file.getKey()),location.usageKeys);
                    if(matches==0)continue;
                    String key=search.declaration.key;
                    Integer count=found.get(key);
                    if(!presence)found.put(key,(count == null ? 0 : count)+matches);
                    if(!location.comment)presenceFound.add(key);
                }
            }
            for (Search search:file.getValue()) {
                if (presence && search.presenceCount>0) continue;
                Integer count=found.get(search.declaration.key);
                if (count != null) search.count+=count;
                if(presenceFound.contains(search.declaration.key))search.presenceCount=1;
                search.complete &= locations.complete;
                search.remaining.remove(file.getKey());
            }
            if (!presence && progress != null && ++progressFiles>=PROGRESS_FILES
                    && System.nanoTime()-lastProgress>=PROGRESS_NANOS) {
                publishProgress(progress,seed,local,answers,searches,catalog,configuration,roots,model,
                        workingCopies,filePath,source,cancel);
                progressFiles=0;
                lastProgress=System.nanoTime();
            }
        }
        for (Search search:searches.values()) {
            External result=new External(search.count,search.presenceCount,search.complete,
                    !presence,search.presenceCount>0 || search.remaining.isEmpty());
            answers.put(search.declaration.key,result);external.put(search.declaration.cacheKey,result);
        }
        List<MethodUsage> result=new ArrayList<MethodUsage>();
        for (EcjMethodUsages.Declaration declaration:seed.declarations) {
            int count=localCount(local,declaration);
            boolean complete=seed.complete;
            if (presence && (!declaration.mayBeUnused || count>0)) {
                if (count>0) {count=1;complete=true;}
            } else if (!declaration.fileLocal) {
                External found=answers.get(declaration.key);
                if (found != null) {
                    count+=presence ? found.presenceCount : found.count;complete &= found.complete;
                }
                if (presence && count>0) {count=1;complete=true;}
            }
            result.add(new MethodUsage(declaration.header,declaration.start,declaration.end,count,
                    complete,declaration.mayBeUnused,declaration.field));
        }
        Set<String> currentQueries=new HashSet<String>();
        for(EcjMethodUsages.Declaration declaration:seed.declarations)currentQueries.add(declaration.cacheKey);
        external.keySet().retainAll(currentQueries);
        if (seed.externalSurface != null) owners.put(active,new Owner(seed.externalSurface,external));
        // 恢复的活动声明不能证明任何同级绑定可复用。
        // Recovered active declarations cannot prove any sibling binding reusable.
        else bound.clear();
        while (owners.size()>MAX_OWNERS) owners.remove(owners.keySet().iterator().next());
        while (bound.size()>MAX_BOUND_FILES) bound.remove(bound.keySet().iterator().next());
        validate(configuration,roots,model,workingCopies,filePath,source,cancel);
        if (!catalog.stable()) throw new CancellationException("Usage source index changed before publication");
        check(cancel);
        // 每次输入检查之后，索引、外部计数和引用位置一起提交。
        // Index, external counts and reference locations commit together after every input check.
        state=new State(configuration,identity,invalidations,catalog,owners,bound);
        diskReads+=work.diskReads;indexedFiles+=work.indexedFiles;resolvedFiles+=work.resolvedFiles;
        externalHits+=work.externalHits;wordQueries+=work.wordQueries;
        return Collections.unmodifiableList(result);
    }

    /**
     * 下界只用于展示；不会替代已提交的索引或精确缓存。
     * Lower bounds are presentation only; they never replace the committed index or exact cache.
     */
    private static void publishProgress(Consumer<List<MethodUsage>> progress,EcjMethodUsages.Seed seed,
            Map<String,Integer> local,Map<String,External> answers,Map<String,Search> searches,Catalog catalog,
            String configuration,String[] roots,ProjectSourceModel model,ProjectSourceModel.Snapshot snapshot,
            String path,String source,EcjCompletionCore.Cancel cancel) {
        List<MethodUsage> values=new ArrayList<MethodUsage>(seed.declarations.size());
        for (EcjMethodUsages.Declaration declaration:seed.declarations) {
            int count=localCount(local,declaration);
            boolean complete=seed.complete && declaration.fileLocal;
            if (!declaration.fileLocal) {
                External cached=answers == null ? null : answers.get(declaration.key);
                Search search=searches == null ? null : searches.get(declaration.key);
                if (cached != null) {
                    count+=cached.count;complete=seed.complete && cached.complete && cached.exhaustive;
                } else if (search != null) {
                    count+=search.count;
                    complete=seed.complete && search.complete && search.remaining.isEmpty();
                }
            }
            values.add(new MethodUsage(declaration.header,declaration.start,declaration.end,count,
                    complete,declaration.mayBeUnused,declaration.field));
        }
        validate(configuration,roots,model,snapshot,path,source,cancel);
        if (catalog != null && !catalog.stable())
            throw new CancellationException("Usage source index changed before progress publication");
        check(cancel);
        progress.accept(Collections.unmodifiableList(values));
        check(cancel);
    }

    private static void check(EcjCompletionCore.Cancel cancel) {
        if (cancel.isCancelled() || Thread.currentThread().isInterrupted())
            throw new CancellationException("Usage index analysis cancelled");
    }
}
