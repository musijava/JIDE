package com.jide.app.lang.ecj;

import com.jide.app.editor.MethodUsage;
import com.jide.app.project.ProjectSourceModel;
import java.util.*;
import org.eclipse.jdt.internal.compiler.ASTVisitor;
import org.eclipse.jdt.internal.compiler.ast.*;
import org.eclipse.jdt.internal.compiler.lookup.*;

public final class EcjMethodUsages {
    private EcjMethodUsages() { }

    static final class Declaration {
        final String key, name, packageName;
        final Set<String> referenceKeys;
        final Map<String,SymbolNavigation.UsageScope> referenceScopes;
        final String cacheKey;
        final int header, start, end;
        final boolean mayBeUnused, field, fileLocal, publicOrProtected;
        Declaration(String key, String name, int header, int start, int end, boolean mayBeUnused,
                boolean field, boolean fileLocal, boolean publicOrProtected, String packageName) {
            this(key,name,header,start,end,mayBeUnused,field,fileLocal,publicOrProtected,packageName,
                    Collections.singletonMap(key,new SymbolNavigation.UsageScope(key,fileLocal,publicOrProtected,packageName)));
        }
        Declaration(String key, String name, int header, int start, int end, boolean mayBeUnused,
                boolean field, boolean fileLocal, boolean publicOrProtected, String packageName,
                Map<String,SymbolNavigation.UsageScope> referenceScopes) {
            this.key=key; this.name=name; this.header=header; this.start=start; this.end=end;
            this.mayBeUnused=mayBeUnused; this.field=field;
            this.fileLocal=fileLocal; this.publicOrProtected=publicOrProtected; this.packageName=packageName;
            this.referenceScopes=referenceScopes;
            this.referenceKeys=Collections.unmodifiableSet(new LinkedHashSet<String>(referenceScopes.keySet()));
            StringBuilder signature=new StringBuilder(key);
            for(SymbolNavigation.UsageScope scope:referenceScopes.values())signature.append('\n').append(scope.signature());
            this.cacheKey=signature.toString();
        }
    }

    public static final class Seed {
        final List<Declaration> declarations;
        final List<SymbolNavigation.Location> locations;
        final boolean complete;
        final String externalSurface;
        Seed(List<Declaration> declarations, List<SymbolNavigation.Location> locations, boolean complete,
                String externalSurface) {
            this.declarations=declarations; this.locations=locations; this.complete=complete;
            this.externalSurface=externalSurface;
        }
    }

    public static Seed fromResolved(final String path, final String source, EcjResolveCore.Result result,
            final EcjCompletionCore.Cancel cancel) {
        final List<Declaration> declarations = new ArrayList<Declaration>();
        final List<int[]> methodBodies = new ArrayList<int[]>();
        if (result == null || result.unit == null) return new Seed(declarations,
                Collections.<SymbolNavigation.Location>emptyList(), false, null);
        result.unit.traverse(new ASTVisitor() {
            void method(AbstractMethodDeclaration method) {
                check(cancel);
                MethodBinding binding = method.binding;
                if (binding == null || !binding.isValidBinding() || binding.isImplicit()
                        || method.isDefaultConstructor() || method.isClinit()
                        || method.getRecordComponent() != null) return;
                int start=method.sourceStart;
                int end=SymbolNavigation.symbolEndOffset(source,start);
                if (start < 0 || end <= start || end > source.length()) return;
                char[] key=binding.original().computeUniqueKey();
                if (key == null) return;
                boolean entry=binding.isMain() || binding.isAbstract() || binding.isNative()
                        || binding.isOverriding() || binding.isImplementing()
                        || binding.declaringClass != null && binding.declaringClass.isAnnotationType();
                entry |= frameworkAnnotations(method.annotations);
                String ownKey=new String(key);
                Map<String,SymbolNavigation.UsageScope> scopes=SymbolNavigation.usageScopes(binding,result.unit.scope.environment(),cancel);
                boolean fileLocal=true,publicOrProtected=false;
                for(SymbolNavigation.UsageScope scope:scopes.values()) {
                    fileLocal &= scope.fileLocal;publicOrProtected |= scope.publicOrProtected;
                }
                declarations.add(new Declaration(ownKey, new String(method.selector),
                        header(source, method.declarationSourceStart, start), start, end, !entry, false,
                        fileLocal,publicOrProtected, packageName(binding.declaringClass),scopes));
                if (!binding.isAbstract() && !binding.isNative() && !method.isAnnotationMethod()
                        && method.bodyStart > 0 && method.bodyEnd >= method.bodyStart-1
                        && method.bodyEnd < source.length())
                    methodBodies.add(new int[]{method.bodyStart,method.bodyEnd+1});
            }
            void field(FieldDeclaration field) {
                check(cancel);
                FieldBinding binding=field.binding;
                if (binding == null || !binding.isValidBinding() || binding.isSynthetic()
                        || field.isARecordComponent || binding.isRecordComponent()) return;
                int start=field.sourceStart;
                int end=SymbolNavigation.symbolEndOffset(source,start);
                if (start < 0 || end <= start || end > source.length()) return;
                char[] key=binding.original().computeUniqueKey();
                if (key == null) return;
                // 枚举值仍可通过生成的 values() 方法从外部访问。
                // Enum values remain externally reachable through the generated values() method.
                boolean entry=field.getKind() == AbstractVariableDeclaration.ENUM_CONSTANT
                        || frameworkAnnotations(field.annotations);
                declarations.add(new Declaration(new String(key), new String(field.name),
                        header(source, field.declarationSourceStart, start), start, end, !entry, true,
                        binding.isPrivate() || localType(binding.declaringClass),
                        binding.isPublic() || binding.isProtected(), packageName(binding.declaringClass)));
            }
            @Override public boolean visit(FieldDeclaration x,MethodScope s){field(x);return true;}
            @Override public boolean visit(TypeDeclaration x,BlockScope s){
                // 在这条路径上 ECJ 仍会跳过局部类/匿名类的非 final 静态成员。
                // 这些成员自 Java 16 起合法；其初始化器与声明都要访问。
                // ECJ still skips nonfinal static members of local/anonymous classes in this path.
                // They have been legal since Java 16; visit their initializers as well as declarations.
                if (x.fields != null) for (FieldDeclaration field:x.fields)
                    if (field.isStatic() && !field.isFinal())
                        field.traverse(this,x.staticInitializerScope);
                return true;
            }
            @Override public boolean visit(MethodDeclaration x,ClassScope s){method(x);return true;}
            @Override public boolean visit(ConstructorDeclaration x,ClassScope s){method(x);return true;}
            @Override public boolean visit(CompactConstructorDeclaration x,ClassScope s){method(x);return true;}
            @Override public boolean visit(AnnotationMethodDeclaration x,ClassScope s){method(x);return true;}
            @Override public boolean visit(Javadoc x,BlockScope s){return false;}
            @Override public boolean visit(Javadoc x,ClassScope s){return false;}
        }, result.unit.scope);
        Collections.sort(declarations, new Comparator<Declaration>() {
            @Override public int compare(Declaration a, Declaration b) {return Integer.compare(a.start,b.start);}
        });
        boolean complete=result.compilationResult != null && !result.compilationResult.hasErrors();
        return new Seed(Collections.unmodifiableList(declarations),
                SymbolNavigation.collectResolved(path,result,cancel), complete,
                complete ? externalSurface(source,methodBodies) : null);
    }

    private static boolean localType(ReferenceBinding type) {
        for (ReferenceBinding current=type;current!=null;current=current.enclosingType())
            if (current.isPrivate() || current.isLocalType() || current.isAnonymousType()) return true;
        return false;
    }

    private static String packageName(ReferenceBinding type) {
        if (type == null || type.fPackage == null) return "";
        StringBuilder name=new StringBuilder();
        for (char[] part:type.fPackage.compoundName) {
            if (name.length()>0) name.append('.');
            name.append(part);
        }
        return name.toString();
    }

    /**
     * 保留所有对外可见的声明/常量/import，仅排除已确证的方法体。
     * Preserve every externally visible declaration, constant and import, excluding only proven
     * method bodies.
     */
    private static String externalSurface(String source, List<int[]> bodies) {
        Collections.sort(bodies,new Comparator<int[]>() {
            @Override public int compare(int[] a,int[] b){return Integer.compare(a[0],b[0]);}
        });
        StringBuilder surface=new StringBuilder();
        int cursor=0;
        for (int[] body:bodies) {
            // 局部类/匿名类方法已在被擦除的方法体内部。
            // local/anonymous methods are already inside an erased body.
            if (body[0]<cursor) continue;
            surface.append(source,cursor,body[0]).append("\u0000");
            cursor=body[1];
        }
        return surface.append(source,cursor,source.length()).toString();
    }

    private static int header(String source, int declarationStart, int nameStart) {
        int header=Math.max(0,Math.min(nameStart,declarationStart));
        // ECJ 的 declarationSourceStart 包含 Javadoc；引用计数徽标应置于其下。
        // ECJ's declarationSourceStart includes Javadoc; the lens belongs below it.
        if (source.startsWith("/**",header)) {
            int close=source.indexOf("*/",header+3);
            if (close >= 0 && close+2 <= nameStart) header=close+2;
        }
        while (header < nameStart && Character.isWhitespace(source.charAt(header))) header++;
        return header;
    }

    private static boolean frameworkAnnotations(Annotation[] annotations) {
        // 框架回调与注入字段通常经注解/反射访问。
        // Framework callbacks and injected fields are often accessed through annotations/reflection.
        if (annotations != null) for (Annotation annotation:annotations) {
            TypeBinding type=annotation.resolvedType;
            if (type == null || !type.isValidBinding()) return true;
            String name=new String(type.readableName());
            if (!"java.lang.Deprecated".equals(name) && !"java.lang.SuppressWarnings".equals(name)) return true;
        }
        return false;
    }

    public static final class Manager {
        private final EcjUsageIndex index;
        private final ProjectSourceModel model;
        public Manager() {this(null);}
        public Manager(ProjectSourceModel model) {
            this.model=model;
            this.index=EcjUsageIndex.forProject(model);
        }
        public List<MethodUsage> count(Seed seed, String source, String filePath, String[] roots,
                ProjectSourceModel.Snapshot workingCopies, EcjCompletionCore.Cancel cancel) {
            return count(seed,source,filePath,roots,workingCopies,cancel,null);
        }
        /**
         * 进度只包含不可变的下界；只有返回的列表才是最终计数。
         * Progress contains immutable lower bounds; only the returned list is the final count.
         */
        public List<MethodUsage> count(Seed seed, String source, String filePath, String[] roots,
                ProjectSourceModel.Snapshot workingCopies, EcjCompletionCore.Cancel cancel,
                java.util.function.Consumer<List<MethodUsage>> progress) {
            return index.analyze(seed,source,filePath,roots,workingCopies,model,cancel,false,progress);
        }
        /**
         * 仅表示存在：正数只作布尔证据，从不是展示用的引用总数。
         * Presence only: a positive count is a boolean witness, never a displayed usage total.
         */
        public List<MethodUsage> inspectUnused(Seed seed, String source, String filePath, String[] roots,
                ProjectSourceModel.Snapshot workingCopies, EcjCompletionCore.Cancel cancel) {
            return index.analyze(seed,source,filePath,roots,workingCopies,model,cancel,true);
        }
        public Statistics statistics() {return index.statistics();}
    }

    public static final class Statistics {
        public final long diskReads, indexedFiles, resolvedFiles, externalHits, wordQueries;
        Statistics(long diskReads,long indexedFiles,long resolvedFiles,long externalHits,long wordQueries) {
            this.diskReads=diskReads;this.indexedFiles=indexedFiles;this.resolvedFiles=resolvedFiles;
            this.externalHits=externalHits;this.wordQueries=wordQueries;
        }
    }

    /**
     * 供一次性调用方使用的兼容入口。编辑器为其工程保留一个 Manager。
     * Compatibility for one-shot callers. Editors retain a Manager for their project.
     */
    public static List<MethodUsage> count(Seed seed, String source, String filePath, String[] roots,
            ProjectSourceModel.Snapshot workingCopies, EcjCompletionCore.Cancel cancel) {
        return new Manager().count(seed,source,filePath,roots,workingCopies,cancel);
    }

    private static void check(EcjCompletionCore.Cancel cancel) {
        if (cancel.isCancelled() || Thread.currentThread().isInterrupted())
            throw new java.util.concurrent.CancellationException("Method usage analysis cancelled");
    }
}
