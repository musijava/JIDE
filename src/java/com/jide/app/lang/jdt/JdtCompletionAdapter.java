package com.jide.app.lang.jdt;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.jdt.core.CompletionContext;
import org.eclipse.jdt.core.CompletionProposal;
import org.eclipse.jdt.core.CompletionRequestor;
import org.eclipse.jdt.core.IClasspathEntry;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IModuleDescription;
import org.eclipse.jdt.core.IPackageFragmentRoot;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.JavaModelException;
import org.eclipse.jdt.core.WorkingCopyOwner;
import org.eclipse.jdt.core.compiler.CharOperation;
import org.eclipse.jdt.core.compiler.IProblem;
import org.eclipse.jdt.internal.codeassist.CompletionEngine;
import org.eclipse.jdt.internal.codeassist.ISearchRequestor;
import org.eclipse.jdt.internal.codeassist.InternalCompletionContext;
import org.eclipse.jdt.internal.codeassist.complete.CompletionOnMemberAccess;
import org.eclipse.jdt.internal.codeassist.complete.CompletionOnMessageSendName;
import org.eclipse.jdt.internal.codeassist.complete.CompletionOnQualifiedNameReference;
import org.eclipse.jdt.internal.compiler.ast.ASTNode;
import org.eclipse.jdt.internal.compiler.ast.Expression;
import org.eclipse.jdt.internal.compiler.batch.CompilationUnit;
import org.eclipse.jdt.internal.compiler.env.IBinaryType;
import org.eclipse.jdt.internal.compiler.env.ICompilationUnit;
import org.eclipse.jdt.internal.compiler.env.IModule;
import org.eclipse.jdt.internal.compiler.env.IUpdatableModule;
import org.eclipse.jdt.internal.compiler.env.NameEnvironmentAnswer;
import org.eclipse.jdt.internal.compiler.impl.CompilerOptions;
import org.eclipse.jdt.internal.compiler.lookup.Binding;
import org.eclipse.jdt.internal.compiler.lookup.ModuleBinding;
import org.eclipse.jdt.internal.compiler.lookup.TypeBinding;
import org.eclipse.jdt.internal.compiler.lookup.VariableBinding;
import org.eclipse.jdt.internal.core.JavaProject;
import org.eclipse.jdt.internal.core.NameLookup;
import org.eclipse.jdt.internal.core.SearchableEnvironment;
import org.eclipse.jdt.internal.core.util.HashtableOfArrayToObject;

public final class JdtCompletionAdapter implements AutoCloseable {
    public interface Cancel { boolean isCancelled(); }

    public static final class Snapshot {
        public final String currentPath, currentSource;
        public final List<JdtSearchIndex.Source> sources;

        public Snapshot(String currentPath, String currentSource, List<JdtSearchIndex.Source> sources) {
            if (currentPath == null || currentPath.length() == 0 || currentSource == null)
                throw new IllegalArgumentException("Current source path and text are required");
            this.currentPath = currentPath;
            this.currentSource = currentSource;
            List<JdtSearchIndex.Source> copies = new ArrayList<JdtSearchIndex.Source>();
            if (sources != null) for (JdtSearchIndex.Source source : sources) {
                if (source == null || source.filePath == null || source.source == null)
                    throw new IllegalArgumentException("Invalid source snapshot");
                copies.add(new JdtSearchIndex.Source(source.qualifiedName, source.filePath, source.source));
            }
            this.sources = Collections.unmodifiableList(copies);
        }

        public Snapshot withCurrentSource(String source) { return new Snapshot(currentPath, source, sources); }
        public Snapshot withSources(List<JdtSearchIndex.Source> sources) {
            return new Snapshot(currentPath, currentSource, sources);
        }
    }

    public static final class Proposal {
        public final int kind, relevance, replaceStart, replaceEnd, tokenStart, tokenEnd, flags;
        public final int additionalFlags, accessibility, completionLocation, receiverStart, receiverEnd, arrayDimensions;
        public final String name, completion, signature, declarationSignature, key, declarationKey, receiverSignature;
        public final boolean constructor;
        public final List<Proposal> requiredProposals;

        private Proposal(CompletionProposal proposal) {
            kind = proposal.getKind();
            name = text(proposal.getName());
            completion = text(proposal.getCompletion());
            signature = text(proposal.getSignature());
            declarationSignature = text(proposal.getDeclarationSignature());
            key = text(proposal.getKey());
            declarationKey = text(proposal.getDeclarationKey());
            relevance = proposal.getRelevance();
            replaceStart = proposal.getReplaceStart();
            replaceEnd = proposal.getReplaceEnd();
            tokenStart = proposal.getTokenStart();
            tokenEnd = proposal.getTokenEnd();
            flags = proposal.getFlags();
            additionalFlags = proposal.getAdditionalFlags();
            accessibility = proposal.getAccessibility();
            completionLocation = proposal.getCompletionLocation();
            receiverSignature = text(proposal.getReceiverSignature());
            receiverStart = proposal.getReceiverStart();
            receiverEnd = proposal.getReceiverEnd();
            arrayDimensions = proposal.getArrayDimensions();
            constructor = proposal.isConstructor();
            List<Proposal> required = new ArrayList<Proposal>();
            CompletionProposal[] dependencies = proposal.getRequiredProposals();
            if (dependencies != null) for (CompletionProposal dependency : dependencies)
                required.add(new Proposal(dependency));
            requiredProposals = Collections.unmodifiableList(required);
        }
    }

    public static final class Failure {
        public final int id, sourceStart, sourceEnd;
        public final String message, fileName;
        public final boolean error, warning;
        private Failure(IProblem problem) {
            id = problem.getID();
            message = problem.getMessage();
            fileName = text(problem.getOriginatingFileName());
            sourceStart = problem.getSourceStart();
            sourceEnd = problem.getSourceEnd();
            error = problem.isError();
            warning = problem.isWarning();
        }
    }

    public static final class Result {
        public final List<Proposal> proposals;
        public final List<Failure> failures;
        public final boolean cancelled;
        final String receiverSignature;
        final String receiverPrefix;
        final boolean valueContext;
        private Result(Collector collector, boolean cancelled) {
            List<Proposal> proposals = cancelled ? Collections.<Proposal>emptyList() : collector.proposals;
            this.proposals = Collections.unmodifiableList(new ArrayList<Proposal>(proposals));
            this.failures = Collections.unmodifiableList(new ArrayList<Failure>(collector.failures));
            this.cancelled = cancelled;
            this.receiverSignature = cancelled ? null : collector.receiverSignature;
            this.receiverPrefix = cancelled ? null : collector.receiverPrefix;
            this.valueContext = !cancelled && collector.valueContext;
        }
    }

    private final Snapshot snapshot;
    private final String[] classpathRoots;
    private final Map<String, String> options;
    private final JdtSearchIndex index;
    private final Set<RequestMonitor> active = new HashSet<RequestMonitor>();
    private volatile boolean closed;

    public JdtCompletionAdapter(Snapshot snapshot, String[] classpathRoots, Map<String, String> options) throws IOException {
        this(snapshot, classpathRoots, options, null);
    }

    /**
     * 构造过程中扫描声明与 classpath 条目时同样响应取消。
     * Construction also observes cancellation while scanning declarations/classpath entries.
     */
    public JdtCompletionAdapter(Snapshot snapshot, String[] classpathRoots, Map<String, String> options,
            Cancel cancel) throws IOException {
        this(snapshot, classpathRoots, options, cancel, null);
    }

    JdtCompletionAdapter(Snapshot snapshot, String[] classpathRoots, Map<String, String> options,
            Cancel cancel, JdtSearchIndex.Cache cache) throws IOException {
        if (snapshot == null || options == null) throw new IllegalArgumentException("Snapshot and options are required");
        RequestMonitor monitor = new RequestMonitor(cancel);
        monitor.check();
        validateLevel(options.get(CompilerOptions.OPTION_Source));
        validateLevel(options.get(CompilerOptions.OPTION_Compliance));
        validateLevel(options.get(CompilerOptions.OPTION_TargetPlatform));
        this.snapshot = snapshot;
        this.options = Collections.unmodifiableMap(new HashMap<String, String>(options));
        this.classpathRoots = classpathRoots == null ? new String[0] : classpathRoots.clone();
        List<File> roots = new ArrayList<File>();
        for (String path : this.classpathRoots) {
            monitor.check();
            if (path == null || !new File(path).exists()) throw new IOException("Missing classpath root: " + path);
            roots.add(new File(path));
        }
        List<JdtSearchIndex.Source> sources = new ArrayList<JdtSearchIndex.Source>();
        String currentPath = normalize(snapshot.currentPath);
        for (JdtSearchIndex.Source source : snapshot.sources) {
            monitor.check();
            if (!currentPath.equals(normalize(source.filePath))) sources.add(source);
        }
        // 当前缓冲区是权威来源，即使较旧的依赖快照包含同一路径或不再声明相同类型。
        // The current buffer is authoritative, including when an older dependency
        // snapshot contains the same path or no longer declares the same types.
        sources.add(new JdtSearchIndex.Source("", snapshot.currentPath, snapshot.currentSource));
        index = new JdtSearchIndex(sources, roots, monitor, cache);
        monitor.check();
    }

    /**
     * 默认值沿用调用方给定的、受支持的项目源码/合规级别。
     * Defaults keep the caller's exact supported project source/compliance level.
     */
    public static Map<String, String> defaultOptions(String sourceLevel) {
        validateLevel(sourceLevel);
        Map<String, String> options = new CompilerOptions().getMap();
        options.put(CompilerOptions.OPTION_Source, sourceLevel);
        options.put(CompilerOptions.OPTION_Compliance, sourceLevel);
        options.put(CompilerOptions.OPTION_TargetPlatform, sourceLevel);
        options.put(CompilerOptions.OPTION_ReportForbiddenReference, CompilerOptions.IGNORE);
        options.put(CompilerOptions.OPTION_ReportDiscouragedReference, CompilerOptions.IGNORE);
        options.put(JavaCore.CODEASSIST_VISIBILITY_CHECK, JavaCore.ENABLED);
        return options;
    }

    /**
     * 供编辑器在采纳补全时做 import 绑定检查的不可变声明输入。
     * Immutable declaration inputs for the editor's acceptance-time import binding check.
     */
    JdtSearchIndex index() { return index; }

    /**
     * 可并发调用；每次调用拥有自己的绑定、取消状态和资源。
     * May run concurrently; each call has its own bindings, cancellation and resources.
     */
    public Result complete(int cursor, Cancel cancel) throws JavaModelException {
        return complete(cursor, cancel, false);
    }

    Result complete(int cursor, Cancel cancel, boolean inspectReceiver) throws JavaModelException {
        if (cursor < 0 || cursor > snapshot.currentSource.length()) throw new IllegalArgumentException("Cursor outside source");
        RequestMonitor monitor = new RequestMonitor(cancel);
        synchronized (active) {
            if (closed) throw new IllegalStateException("Completion adapter is closed");
            active.add(monitor);
        }
        Collector collector = new Collector(monitor, inspectReceiver);
        Environment environment = null;
        try {
            monitor.check();
            Project project = new Project(options);
            environment = new Environment(project, monitor);
            monitor.check();
            CompletionEngine engine = new CompletionEngine(environment, collector, options, project,
                    new WorkingCopyOwner() {}, monitor);
            JdtCompletionSettings.apply(engine.options, options);
            engine.complete(new CompilationUnit(snapshot.currentSource.toCharArray(), snapshot.currentPath, "UTF-8"),
                    cursor, 0, null);
            monitor.check();
            return new Result(collector, false);
        } catch (OperationCanceledException cancelled) {
            if (!monitor.isCanceled()) throw cancelled;
            return new Result(collector, true);
        } finally {
            try { if (environment != null) environment.cleanup(); }
            finally { synchronized (active) { active.remove(monitor); } }
        }
    }

    /**
     * 拒绝新请求并取消进行中的调用；每个进行中的调用自行释放资源。
     * Rejects new requests and cancels active calls; each active call releases its own resources.
     */
    @Override public void close() {
        synchronized (active) {
            closed = true;
            for (RequestMonitor monitor : active) monitor.setCanceled(true);
        }
    }

    private final class RequestMonitor extends NullProgressMonitor {
        private final Cancel cancel;
        private boolean observed;
        RequestMonitor(Cancel cancel) { this.cancel = cancel; }
        @Override public boolean isCanceled() {
            observed |= super.isCanceled() || closed || Thread.currentThread().isInterrupted()
                    || cancel != null && cancel.isCancelled();
            return observed;
        }
        void check() { if (isCanceled()) throw new OperationCanceledException(); }
    }

    private static final class Collector extends CompletionRequestor {
        final List<Proposal> proposals = new ArrayList<Proposal>();
        final List<Failure> failures = new ArrayList<Failure>();
        final IProgressMonitor monitor;
        String receiverSignature, receiverPrefix;
        boolean valueContext;
        Collector(IProgressMonitor monitor, boolean inspectReceiver) {
            this.monitor = monitor;
            if (inspectReceiver) setRequireExtendedContext(true);
            setAllowsRequiredProposals(CompletionProposal.TYPE_REF, CompletionProposal.TYPE_REF, true);
            setAllowsRequiredProposals(CompletionProposal.FIELD_REF, CompletionProposal.TYPE_REF, true);
            setAllowsRequiredProposals(CompletionProposal.METHOD_REF, CompletionProposal.TYPE_REF, true);
            setAllowsRequiredProposals(CompletionProposal.CONSTRUCTOR_INVOCATION, CompletionProposal.TYPE_REF, true);
            setAllowsRequiredProposals(CompletionProposal.ANONYMOUS_CLASS_CONSTRUCTOR_INVOCATION, CompletionProposal.TYPE_REF, true);
        }
        @Override public void accept(CompletionProposal proposal) {
            if (monitor.isCanceled()) throw new OperationCanceledException();
            proposals.add(new Proposal(proposal));
        }
        @Override public void acceptContext(CompletionContext context) {
            if (!context.isExtended() || context.isInJavadoc() || !(context instanceof InternalCompletionContext))
                return;
            ASTNode node = ((InternalCompletionContext) context).getCompletionNode();
            TypeBinding receiver = null;
            if (node instanceof CompletionOnQualifiedNameReference) {
                Binding binding = ((CompletionOnQualifiedNameReference) node).binding;
                if (binding instanceof VariableBinding) receiver = ((VariableBinding) binding).type;
                else if (binding instanceof TypeBinding) receiver = (TypeBinding) binding;
            } else if (node instanceof CompletionOnMemberAccess) {
                Expression expression = ((CompletionOnMemberAccess) node).receiver;
                if (expression != null) receiver = expression.resolvedType;
            } else if (node instanceof CompletionOnMessageSendName) {
                Expression expression = ((CompletionOnMessageSendName) node).receiver;
                if (expression != null) receiver = expression.resolvedType;
            }
            if (receiver == null || !receiver.isValidBinding()) return;
            // 补全提案的声明签名用点号作为包分隔符。
            // Proposal declaration signatures use dots for package separators.
            receiverSignature = new String(receiver.erasure().signature()).replace('/', '.');
            receiverPrefix = text(context.getToken());
            char[][] expected = context.getExpectedTypesSignatures();
            valueContext = expected != null && expected.length > 0;
        }
        @Override public void completionFailure(IProblem problem) { failures.add(new Failure(problem)); }
    }

    private static final class Project extends JavaProject {
        final Map<String, String> options;
        Project(Map<String, String> options) { super(null, null); this.options = options; }
        @Override public String getElementName() { return "jide-jdt-completion"; }
        @Override public String getOption(String name, boolean inherit) { return options.get(name); }
        @Override public Map<String, String> getOptions(boolean inherit) { return new HashMap<String, String>(options); }
        @Override public IPackageFragmentRoot[] getAllPackageFragmentRoots() { return new IPackageFragmentRoot[0]; }
        @Override public IClasspathEntry[] getRawClasspath() { return new IClasspathEntry[0]; }
        @Override public IClasspathEntry[] getExpandedClasspath() { return new IClasspathEntry[0]; }
        @Override public IModuleDescription getModuleDescription() { return null; }
        @Override public NameLookup newNameLookup(org.eclipse.jdt.core.ICompilationUnit[] copies, boolean excludeTests) {
            return new NameLookup(this, new IPackageFragmentRoot[0], new HashtableOfArrayToObject(), null, Collections.emptyMap());
        }
    }

    private final class Environment extends SearchableEnvironment {
        final RequestMonitor monitor;
        final Map<String, CompilationUnit> requestUnits = new LinkedHashMap<String, CompilationUnit>();
        final Map<String, IBinaryType> requestBinaries = new HashMap<String, IBinaryType>();
        boolean cleaned;
        Environment(Project project, RequestMonitor monitor) throws JavaModelException {
            super(project, (org.eclipse.jdt.core.ICompilationUnit[]) null, false);
            this.monitor = monitor;
        }
        @Override public NameEnvironmentAnswer findType(char[][] name, char[] module) {
            monitor.check();
            if (!unnamedLookup(module)) return null;
            String qualified = new String(CharOperation.concatWith(name, '.'));
            JdtSearchIndex.Source source = index.sourcesByType().get(qualified);
            if (source == null) {
                if (!requestBinaries.containsKey(qualified))
                    requestBinaries.put(qualified, index.binaryType(qualified, monitor));
                IBinaryType binary = requestBinaries.get(qualified);
                return binary == null ? null : new NameEnvironmentAnswer(binary, null);
            }
            String path = normalize(source.filePath);
            CompilationUnit unit = requestUnits.get(path);
            if (unit == null) {
                // CompilationUnit.module(env) 会缓存一个 ModuleBinding；跨引擎复用同一个
                // unit 会在 9+ 上泄漏上一次的 LookupEnvironment。
                // CompilationUnit.module(env) caches a ModuleBinding. Reusing a
                // unit across engines leaks the previous LookupEnvironment on 9+.
                unit = new CompilationUnit(source.source.toCharArray(), source.filePath, "UTF-8");
                requestUnits.put(path, unit);
            }
            return new NameEnvironmentAnswer(unit, null);
        }
        @Override public NameEnvironmentAnswer findType(char[] name, char[][] pkg, char[] module) {
            return findType(CharOperation.arrayConcat(pkg, name), module);
        }
        @Override public NameEnvironmentAnswer findTypeInModules(char[][] name, ModuleBinding module) {
            return findType(name, module == null ? null : module.moduleName);
        }
        @Override public char[][] getModulesDeclaringPackage(char[][] pkg, char[] module) {
            monitor.check();
            return unnamedLookup(module) && index.hasPackage(new String(CharOperation.concatWith(pkg, '.')))
                    ? new char[][] { ModuleBinding.UNNAMED } : null;
        }
        @Override public boolean hasCompilationUnit(char[][] pkg, char[] module, boolean check) {
            monitor.check();
            return unnamedLookup(module) && index.hasPackage(new String(CharOperation.concatWith(pkg, '.')));
        }
        @Override public IModule getModule(char[] name) { monitor.check(); return null; }
        @Override public char[][] getAllAutomaticModules() { monitor.check(); return CharOperation.NO_CHAR_CHAR; }
        @Override public char[][] listPackages(char[] module) {
            monitor.check();
            if (!unnamedLookup(module)) return CharOperation.NO_CHAR_CHAR;
            char[][] packages = new char[index.packages().size()][];
            int at = 0;
            for (String pkg : index.packages()) { monitor.check(); packages[at++] = pkg.toCharArray(); }
            return packages;
        }
        @Override public void applyModuleUpdates(IUpdatableModule module, IUpdatableModule.UpdateKind kind) {
            // 只支持未命名 classpath；没有模块更新。
            // Only an unnamed classpath is supported; there are no module updates.
            monitor.check();
        }
        @Override public void cleanup() {
            if (!cleaned) { cleaned = true; requestBinaries.clear(); requestUnits.clear(); }
        }
        @Override public void findPackages(char[] prefix, ISearchRequestor requestor) {
            index.findPackages(prefix, requestor, monitor);
        }
        @Override public void findPackages(char[] prefix, ISearchRequestor requestor, IPackageFragmentRoot[] roots, boolean follow) {
            findPackages(prefix, requestor);
        }
        @Override public void findTypes(char[] prefix, boolean members, int matchRule, int searchFor,
                boolean resolve, ISearchRequestor requestor, IProgressMonitor ignored) {
            index.findTypes(prefix, members, matchRule, searchFor, resolve, requestor, monitor);
        }
        @Override public void findTypes(char[] prefix, boolean members, int matchRule, int searchFor,
                ISearchRequestor requestor, IProgressMonitor ignored) {
            findTypes(prefix, members, matchRule, searchFor, false, requestor, monitor);
        }
        @Override public void findTypes(char[] prefix, boolean members, boolean camelCase, int searchFor, ISearchRequestor requestor) {
            int rule = org.eclipse.jdt.core.search.SearchPattern.R_PREFIX_MATCH;
            if (camelCase) rule |= org.eclipse.jdt.core.search.SearchPattern.R_CAMELCASE_MATCH;
            findTypes(prefix, members, rule, searchFor, false, requestor, monitor);
        }
        @Override public void findExactTypes(char[] name, boolean members, int searchFor, ISearchRequestor requestor) {
            index.findExactTypes(name, members, searchFor, requestor, monitor);
        }
        @Override public void findConstructorDeclarations(char[] prefix, int rule, boolean resolve,
                ISearchRequestor requestor, IProgressMonitor ignored) {
            index.findConstructorDeclarations(prefix, rule, resolve, requestor, monitor);
        }
        @Override public void findModules(char[] prefix, ISearchRequestor requestor, IJavaProject project) {
            // 这个独立适配器当前只描述未命名模块的源码。
            // This standalone adapter currently describes only unnamed-module sources.
            monitor.check();
        }
    }

    private static boolean unnamedLookup(char[] module) {
        return module == null || CharOperation.equals(module, ModuleBinding.UNNAMED)
                || CharOperation.equals(module, ModuleBinding.ANY)
                || CharOperation.equals(module, ModuleBinding.ALL_UNNAMED);
    }

    private static String normalize(String path) { return path.replace('\\', '/'); }
    private static String text(char[] chars) { return chars == null ? null : new String(chars); }
    private static void validateLevel(String sourceLevel) {
        if (!"1.8".equals(sourceLevel) && !"11".equals(sourceLevel)
                && !"17".equals(sourceLevel) && !"21".equals(sourceLevel))
            throw new IllegalArgumentException("Unsupported source/compliance level: " + sourceLevel);
    }
}
