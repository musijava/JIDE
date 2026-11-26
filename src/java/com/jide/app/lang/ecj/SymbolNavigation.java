package com.jide.app.lang.ecj;

import java.util.*;
import com.jide.app.project.ProjectSourceModel;
import org.eclipse.jdt.internal.compiler.ASTVisitor;
import org.eclipse.jdt.internal.compiler.ast.*;
import org.eclipse.jdt.internal.compiler.lookup.*;

public final class SymbolNavigation {
    /**
     * 符号拼写之后的目标光标偏移，基于原始 UTF-16 源码。
     * Target caret offset in original UTF-16 source, after the symbol spelling.
     */
    public static int symbolEndOffset(String source, int offset) {
        if (source == null) return Math.max(0, offset);
        int end = Math.max(0, Math.min(offset, source.length()));
        if (source.indexOf("\\u", end) >= 0) {
            // 让 ECJ 所用的同一个 Java scanner 把 Unicode 转义映射到原始
            // 拼写范围，而不是在第一个斜杠处停止。
            // Let the same Java scanner used by ECJ map Unicode escapes to the
            // original spelling range instead of stopping at the first slash.
            org.eclipse.jdt.internal.compiler.parser.Scanner scanner =
                    new org.eclipse.jdt.internal.compiler.parser.Scanner();
            scanner.setSource(source.toCharArray());
            scanner.currentPosition = end;
            scanner.startPosition = end;
            try {
                int token = scanner.getNextToken();
                if (token == org.eclipse.jdt.internal.compiler.parser.TerminalTokens.TokenNameIdentifier
                        && scanner.startPosition == end) return scanner.currentPosition;
            } catch (org.eclipse.jdt.core.compiler.InvalidInputException ignored) { }
        }
        while (end < source.length()) {
            int codePoint = source.codePointAt(end);
            if (!Character.isJavaIdentifierPart(codePoint)) break;
            end += Character.charCount(codePoint);
        }
        return end;
    }
    public static final class Location {
        public final String path; public final int offset; public final boolean declaration;
        final String key;
        final Set<String> usageKeys;
        final boolean comment;
        Location(String path, int offset, boolean declaration, String key) {
            this(path, offset, declaration, key, Collections.singleton(key), false);
        }
        Location(String path, int offset, boolean declaration, String key,
                Set<String> usageKeys, boolean comment) {
            this.path=path; this.offset=offset; this.declaration=declaration; this.key=key;
            this.usageKeys=usageKeys; this.comment=comment;
        }
    }

    /**
     * 会像 IDEA 一样搜索每个最深层的父方法；binding 之后只保留不可变的标识。
     * IDEA searches each deepest super method; retain only immutable identities after binding.
     */
    static Set<String> usageKeys(MethodBinding method, LookupEnvironment environment,
            EcjCompletionCore.Cancel cancel) {
        return Collections.unmodifiableSet(new LinkedHashSet<String>(usageScopes(method,environment,cancel).keySet()));
    }

    static final class UsageScope {
        final String key,packageName;
        final boolean fileLocal,publicOrProtected;
        UsageScope(String key,boolean fileLocal,boolean publicOrProtected,String packageName) {
            this.key=key;this.fileLocal=fileLocal;this.publicOrProtected=publicOrProtected;this.packageName=packageName;
        }
        String signature(){return key+":"+fileLocal+":"+publicOrProtected+":"+packageName;}
    }

    static Map<String,UsageScope> usageScopes(MethodBinding method,LookupEnvironment environment,
            EcjCompletionCore.Cancel cancel) {
        LinkedHashMap<String,UsageScope> result=new LinkedHashMap<String,UsageScope>();
        deepestMethods(method, environment, cancel, result, new HashSet<String>());
        return Collections.unmodifiableMap(result);
    }

    private static void deepestMethods(MethodBinding method, LookupEnvironment environment,
            EcjCompletionCore.Cancel cancel, Map<String,UsageScope> result, Set<String> visited) {
        checkCancelled(cancel);
        if (method == null || !method.isValidBinding()) return;
        char[] own = method.original().computeUniqueKey();
        if (own == null) return;
        String identity = new String(own);
        if (!visited.add(identity)) return;
        boolean parentFound = false;
        if (!method.isConstructor() && !method.isStatic() && !method.isPrivate()
                && method.declaringClass != null && environment != null) {
            ArrayDeque<ReferenceBinding> parents = new ArrayDeque<ReferenceBinding>();
            ReferenceBinding superclass = method.declaringClass.superclass();
            if (superclass != null) parents.add(superclass);
            for (ReferenceBinding parent : method.declaringClass.superInterfaces())
                if (parent != null) parents.add(parent);
            Set<String> seenTypes = new HashSet<String>();
            while (!parents.isEmpty()) {
                checkCancelled(cancel);
                ReferenceBinding parent = parents.removeFirst();
                if (!parent.isValidBinding()) continue;
                String typeKey = new String(parent.computeUniqueKey());
                if (!seenTypes.add(typeKey)) continue;
                boolean declared = false;
                for (MethodBinding candidate : parent.getMethods(method.selector)) {
                    if (candidate.isValidBinding()
                            && MethodVerifier.doesMethodOverride(method, candidate, environment)) {
                        declared = true;
                        parentFound = true;
                        deepestMethods(candidate, environment, cancel, result, visited);
                    }
                }
                if (!declared) {
                    superclass = parent.superclass();
                    if (superclass != null) parents.add(superclass);
                    for (ReferenceBinding next : parent.superInterfaces()) if (next != null) parents.add(next);
                }
            }
        }
        if (!parentFound) {
            boolean local=method.isPrivate();
            for(ReferenceBinding type=method.declaringClass;type!=null;type=type.enclosingType())
                local |= type.isPrivate() || type.isLocalType() || type.isAnonymousType();
            StringBuilder pkg=new StringBuilder();
            if(method.declaringClass!=null && method.declaringClass.fPackage!=null)
                for(char[] part:method.declaringClass.fPackage.compoundName) {
                    if(pkg.length()>0)pkg.append('.');pkg.append(part);
                }
            result.put(identity,new UsageScope(identity,local,method.isPublic() || method.isProtected(),pkg.toString()));
        }
    }

    static int matchingUsageKeys(Set<String> first, Set<String> second) {
        int matches = 0;
        for (String key : first) if (second.contains(key)) matches++;
        return matches;
    }

    static boolean intersects(Set<String> first, Set<String> second) {
        return matchingUsageKeys(first, second) > 0;
    }

    private static void checkCancelled(EcjCompletionCore.Cancel cancel) {
        if (Thread.currentThread().isInterrupted() || cancel != null && cancel.isCancelled())
            throw new java.util.concurrent.CancellationException("Symbol search cancelled");
    }
    public static List<Location> find(Map<String,String> sources, String active, int start,
            int end, String[] roots, boolean definitions) {
        return find(sources, active, start, end, roots, definitions, EcjCompletionCore.Cancel.NEVER);
    }
    public static List<Location> find(Map<String,String> sources, String active, int start,
            int end, String[] roots, boolean definitions, EcjCompletionCore.Cancel cancel) {
        if (cancel.isCancelled() || Thread.currentThread().isInterrupted()) return Collections.emptyList();
        String current=sources.get(active);
        if(current==null) return Collections.emptyList();
        ProjectSourceModel model = new ProjectSourceModel();
        model.update(sources);
        ProjectSourceModel.Snapshot snapshot = model.snapshot();
        List<Location> here=collect(active,current,roots,snapshot,cancel);
        Location selected=null;
        for(Location x:here) if(x.offset==start) { selected=x; break; }
        if(selected==null) return Collections.emptyList();
        List<Location> result=new ArrayList<Location>();
        for(Map.Entry<String,String> file:sources.entrySet()) {
            if (cancel.isCancelled() || Thread.currentThread().isInterrupted()) return Collections.emptyList();
            List<Location> locations=file.getKey().equals(active)?here:collect(file.getKey(),file.getValue(),roots,snapshot,cancel);
            for(Location x:locations) if((definitions ? selected.key.equals(x.key)
                    : intersects(selected.usageKeys,x.usageKeys)) && x.declaration==definitions
                    && !(file.getKey().equals(active)&&x.offset==start&&!definitions)) result.add(x);
        }
        return cancel.isCancelled() || Thread.currentThread().isInterrupted()
                ? Collections.<Location>emptyList() : result;
    }
    static List<Location> collect(final String path, final String source, String[] roots) {
        return collect(path, source, roots, EcjCompletionCore.Cancel.NEVER);
    }
    static List<Location> collect(final String path, final String source, String[] roots,
            final EcjCompletionCore.Cancel cancel) {
        return collect(path, source, roots, null, cancel);
    }
    static List<Location> collect(final String path, final String source, String[] roots,
            ProjectSourceModel.Snapshot snapshot, final EcjCompletionCore.Cancel cancel) {
        if (cancel.isCancelled() || Thread.currentThread().isInterrupted()) return Collections.emptyList();
        return collectResolved(path, EcjResolveCore.resolve(source, roots, path, snapshot, cancel, true), cancel);
    }
    /**
     * 只返回普通位置：调用方可以复用诊断用的 AST，而无需一直持有它。
     * Plain locations only: callers may reuse the diagnostics AST without retaining it.
     */
    static List<Location> collectResolved(final String path, EcjResolveCore.Result r,
            final EcjCompletionCore.Cancel cancel) {
        final List<Location> out=new ArrayList<Location>();
        if(r==null||r.unit==null || cancel.isCancelled() || Thread.currentThread().isInterrupted()) return out;
        ASTVisitor visitor=new ASTVisitor() {
            void add(int offset,Binding binding,boolean declaration) {
                add(offset,binding,declaration,false);
            }
            void add(int offset,Binding binding,boolean declaration,boolean comment) {
                if(cancel.isCancelled() || Thread.currentThread().isInterrupted() || binding==null||!binding.isValidBinding())return;
                Set<String> usages = binding instanceof MethodBinding
                        ? usageKeys((MethodBinding) binding,r.unit.scope.environment(),cancel) : null;
                if(binding instanceof MethodBinding)binding=((MethodBinding)binding).original();
                if(binding instanceof FieldBinding)binding=((FieldBinding)binding).original();
                char[] key=binding.computeUniqueKey();
                if(key==null)return;
                String identity=new String(key);
                if(binding instanceof LocalVariableBinding) identity=path+":"+identity;
                out.add(new Location(path,offset,declaration,identity,
                        usages == null ? Collections.singleton(identity) : usages,comment));
            }
            void qualified(QualifiedNameReference x) {
                int first=Math.max(0,x.indexOfFirstFieldBinding-1);
                if(first<x.sourcePositions.length) add((int)(x.sourcePositions[first]>>>32),x.binding,false);
                if(x.otherBindings!=null)for(int i=0;i<x.otherBindings.length;i++) {
                    int n=first+1+i;if(n<x.sourcePositions.length)add((int)(x.sourcePositions[n]>>>32),x.otherBindings[i],false);
                }
            }
            public boolean visit(LocalDeclaration x,BlockScope s){add(x.sourceStart,x.binding,true);return true;}
            public boolean visit(Argument x,BlockScope s){add(x.sourceStart,x.binding,true);return true;}
            public boolean visit(FieldDeclaration x,MethodScope s){add(x.sourceStart,x.binding,true);return true;}
            public boolean visit(TypeDeclaration x,BlockScope s){
                // 对 Java 16+ 的局部 static 字段，保持计数与选择导航一致。
                // Keep counts and selection navigation aligned for Java 16+ local static fields.
                if (x.fields != null) for (FieldDeclaration field:x.fields)
                    if (field.isStatic() && !field.isFinal())
                        field.traverse(this,x.staticInitializerScope);
                return true;
            }
            public boolean visit(MethodDeclaration x,ClassScope s){add(x.sourceStart,x.binding,true);return true;}
            public boolean visit(ConstructorDeclaration x,ClassScope s){
                if (!x.isDefaultConstructor() && x.binding != null && !x.binding.isImplicit()) add(x.sourceStart,x.binding,true);
                return true;
            }
            public boolean visit(CompactConstructorDeclaration x,ClassScope s){add(x.sourceStart,x.binding,true);return true;}
            public boolean visit(AnnotationMethodDeclaration x,ClassScope s){add(x.sourceStart,x.binding,true);return true;}
            public boolean visit(SingleNameReference x,BlockScope s){add(x.sourceStart,x.binding,false);return true;}
            public boolean visit(SingleNameReference x,ClassScope s){add(x.sourceStart,x.binding,false);return true;}
            public boolean visit(QualifiedNameReference x,BlockScope s){qualified(x);return true;}
            public boolean visit(QualifiedNameReference x,ClassScope s){qualified(x);return true;}
            public boolean visit(FieldReference x,BlockScope s){add((int)(x.nameSourcePosition>>>32),x.binding,false);return true;}
            public boolean visit(FieldReference x,ClassScope s){add((int)(x.nameSourcePosition>>>32),x.binding,false);return true;}
            public boolean visit(MessageSend x,BlockScope s){add((int)(x.nameSourcePosition>>>32),x.binding,false);return true;}
            public boolean visit(ReferenceExpression x,BlockScope s){add(x.nameSourceStart,x.getMethodBinding(),false);return true;}
            void allocation(AllocationExpression x) {
                if (x.type == null) return;
                int offset = x.type.sourceStart;
                if (x.type instanceof QualifiedTypeReference) {
                    long[] positions = ((QualifiedTypeReference) x.type).sourcePositions;
                    if (positions.length > 0) offset = (int) (positions[positions.length - 1] >>> 32);
                }
                add(offset, x.binding, false);
            }
            public boolean visit(AllocationExpression x,BlockScope s){allocation(x);return true;}
            public boolean visit(QualifiedAllocationExpression x,BlockScope s){allocation(x);return true;}
            public boolean visit(ExplicitConstructorCall x,BlockScope s){
                if (x.accessMode != ExplicitConstructorCall.ImplicitSuper) add(x.sourceStart,x.binding,false);
                return true;
            }
            public boolean visit(Javadoc x,BlockScope s){return true;}
            public boolean visit(Javadoc x,ClassScope s){return true;}
            void docMethod(JavadocMessageSend x) { add((int)(x.nameSourcePosition>>>32),x.binding,false,true); }
            public boolean visit(JavadocMessageSend x,BlockScope s){docMethod(x);return true;}
            public boolean visit(JavadocMessageSend x,ClassScope s){docMethod(x);return true;}
            void docField(JavadocFieldReference x) {
                add((int)(x.nameSourcePosition>>>32),x.binding == null ? x.methodBinding : x.binding,false,true);
            }
            public boolean visit(JavadocFieldReference x,BlockScope s){docField(x);return true;}
            public boolean visit(JavadocFieldReference x,ClassScope s){docField(x);return true;}
            void docConstructor(JavadocAllocationExpression x) { add(x.memberStart,x.binding,false,true); }
            public boolean visit(JavadocAllocationExpression x,BlockScope s){docConstructor(x);return true;}
            public boolean visit(JavadocAllocationExpression x,ClassScope s){docConstructor(x);return true;}
        };
        try {r.unit.traverse(visitor,r.unit.scope);}
        catch(java.util.concurrent.CancellationException cancelled){throw cancelled;}
        catch(Throwable failure){checkCancelled(cancel);throw new IllegalStateException("Symbol collection failed",failure);}
        return out;
    }
}
