package com.jide.app.lang.ecj;

import com.jide.app.lang.completion.ProjectClasspath;
import com.jide.app.project.ProjectSourceModel;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import org.eclipse.jdt.core.compiler.CategorizedProblem;
import org.eclipse.jdt.internal.compiler.ASTVisitor;
import org.eclipse.jdt.internal.compiler.CompilationResult;
import org.eclipse.jdt.internal.compiler.Compiler;
import org.eclipse.jdt.internal.compiler.DefaultErrorHandlingPolicies;
import org.eclipse.jdt.internal.compiler.ICompilerRequestor;
import org.eclipse.jdt.internal.compiler.ast.*;
import org.eclipse.jdt.internal.compiler.env.ICompilationUnit;
import org.eclipse.jdt.internal.compiler.env.INameEnvironment;
import org.eclipse.jdt.internal.compiler.impl.CompilerOptions;
import org.eclipse.jdt.internal.compiler.lookup.*;
import org.eclipse.jdt.internal.compiler.problem.DefaultProblemFactory;
import org.eclipse.jdt.core.compiler.CompilationProgress;

public final class JavaTypeRename {
    private JavaTypeRename() { }

    public static final class Plan {
        public final String oldPath, newPath, oldName, newName, qualifiedName;
        /**
         * 完整的 Java 输入快照；事务代码必须拒绝过期的磁盘或缓冲区内容。
         * Complete Java input snapshot; transaction code must reject stale disk/buffer contents.
         */
        public final Map<String, String> sources;
        /**
         * 按原始路径索引的替换内容，包括路径将要改变的文件。
         * Replacements keyed by ORIGINAL paths, including the file whose path will change.
         */
        public final Map<String, String> changes;
        /**
         * 非 null 表示不允许应用任何修改。
         * Non-null means no edits may be applied.
         */
        public final String error;
        private Plan(String oldPath, String newPath, String oldName, String newName,
                String qualifiedName, Map<String, String> sources, Map<String, String> changes,
                String error) {
            this.oldPath = oldPath; this.newPath = newPath;
            this.oldName = oldName; this.newName = newName; this.qualifiedName = qualifiedName;
            this.sources = immutable(sources); this.changes = immutable(changes); this.error = error;
        }
        public boolean isReady() { return error == null; }
    }

    public static Plan plan(Map<String, String> sources, String oldPath, String newPath,
            String[] roots, EcjCompletionCore.Cancel cancel) {
        if (cancel == null) cancel = EcjCompletionCore.Cancel.NEVER;
        Map<String, String> originals = new LinkedHashMap<String, String>();
        String beforePath = null, afterPath = null, beforeName = null, afterName = null, target = null;
        try {
            checkCancelled(cancel);
            if (!javaFile(oldPath) || !javaFile(newPath))
                throw new Refused("同步类型重命名要求原文件和新文件都使用 .java 扩展名");
            beforePath = ProjectSourceModel.normalizePath(oldPath);
            afterPath = ProjectSourceModel.normalizePath(newPath);
            beforeName = typeName(beforePath); afterName = typeName(afterPath);
            if (!validTypeName(afterName)) throw new Refused("新文件名不是合法的 Java 类型名");
            if (beforeName.equals(afterName)) throw new Refused("新类型名与原类型名相同");
            if (!new File(beforePath).getParent().equals(new File(afterPath).getParent()))
                throw new Refused("同步类型重命名只能更改文件名，不能同时移动目录");
            if (sources == null) throw new Refused("没有提供项目源码快照");
            for (Map.Entry<String, String> entry : sources.entrySet()) {
                checkCancelled(cancel);
                if (!javaFile(entry.getKey())) continue;
                if (entry.getValue() == null) throw new Refused("项目源码快照包含空内容");
                String path = ProjectSourceModel.normalizePath(entry.getKey());
                String previous = originals.put(path, entry.getValue());
                if (previous != null && !previous.equals(entry.getValue()))
                    throw new Refused("同一个文件存在不一致的源码快照");
            }
            String source = originals.get(beforePath);
            if (source == null) throw new Refused("源码快照中没有待重命名的文件");
            if (originals.containsKey(afterPath)) throw new Refused("目标文件名已被项目源码使用");
            CompilationUnitDeclaration parsed = EcjDiagnosticsCore.parseAst(source);
            TypeDeclaration primary = null;
            if (parsed != null && parsed.types != null) for (TypeDeclaration type : parsed.types)
                if (type != null && Arrays.equals(type.name, beforeName.toCharArray())) primary = type;
            if (primary == null) throw new Refused("文件中没有与原文件名一致的顶层类型，无法安全同步重命名");
            String pkg = packageOf(parsed);
            target = pkg.length() == 0 ? beforeName : pkg + "." + beforeName;
            String renamedTarget = pkg.length() == 0 ? afterName : pkg + "." + afterName;
            ProjectSourceModel model = new ProjectSourceModel();
            model.update(originals);
            INameEnvironment environment = ProjectClasspath.open(roots, model.snapshot());
            if (environment == null) throw new Refused("Java 类路径不可用，无法可靠解析类型引用");
            if (environment.findType(compoundName(renamedTarget)) != null)
                throw new Refused("目标包中已存在类型 " + renamedTarget);
            Analysis before = analyze(originals, roots, null, target, beforeName, cancel);
            if (!before.errors.isEmpty()) throw new Refused("项目当前存在 Java 错误，无法安全同步重命名："
                    + before.errors.get(0));
            Collector main = before.units.get(beforePath);
            if (main == null || !main.tokens.containsKey(primary.sourceStart)
                    || !target.equals(main.tokens.get(primary.sourceStart).identity))
                throw new Refused("无法确认待重命名的顶层类型绑定");
            Map<String, String> changes = new LinkedHashMap<String, String>();
            Map<String, String> transformed = new LinkedHashMap<String, String>();
            for (Map.Entry<String, String> entry : originals.entrySet()) {
                checkCancelled(cancel);
                Collector collector = before.units.get(entry.getKey());
                if (collector == null) throw new Refused("未完整解析项目源码：" + entry.getKey());
                String replacement = collector.replace(afterName);
                if (!replacement.equals(entry.getValue())) changes.put(entry.getKey(), replacement);
                transformed.put(entry.getKey().equals(beforePath) ? afterPath : entry.getKey(), replacement);
            }
            if (!changes.containsKey(beforePath)) throw new Refused("未生成顶层类型声明的修改");
            Analysis after = analyze(transformed, roots, beforePath, renamedTarget, afterName, cancel);
            if (!after.errors.isEmpty()) throw new Refused("重命名会产生 Java 错误：" + after.errors.get(0));
            for (Map.Entry<String, Collector> entry : before.units.entrySet()) {
                checkCancelled(cancel);
                String path = entry.getKey().equals(beforePath) ? afterPath : entry.getKey();
                Collector replacement = after.units.get(path);
                if (replacement == null) throw new Refused("未完整验证重命名后的源码：" + path);
                for (Token token : entry.getValue().tokens.values()) {
                    Token next = replacement.tokens.get(entry.getValue().translated(token.start, afterName));
                    String expected = renamedIdentity(token.identity, target, renamedTarget);
                    if (next == null || !expected.equals(next.identity))
                        throw new Refused("新类型名会改变或遮蔽已有符号绑定：" + new File(path).getName());
                }
            }
            checkCancelled(cancel);
            return new Plan(beforePath, afterPath, beforeName, afterName, target, originals, changes, null);
        } catch (CancellationException ex) {
            return failed(beforePath, afterPath, beforeName, afterName, target, originals, "Java 重命名已取消");
        } catch (Refused ex) {
            return failed(beforePath, afterPath, beforeName, afterName, target, originals, ex.getMessage());
        } catch (Throwable ex) {
            return failed(beforePath, afterPath, beforeName, afterName, target, originals,
                    "Java 语义解析失败，未生成任何修改（" + ex.getClass().getSimpleName() + "）");
        }
    }

    private static Plan failed(String oldPath, String newPath, String oldName, String newName,
            String target, Map<String, String> sources, String error) {
        return new Plan(oldPath, newPath, oldName, newName, target, sources,
                Collections.<String, String>emptyMap(), error);
    }
    private static Map<String, String> immutable(Map<String, String> source) {
        return Collections.unmodifiableMap(new LinkedHashMap<String, String>(source));
    }
    private static boolean javaFile(String path) {
        return path != null && path.toLowerCase(Locale.ROOT).endsWith(".java");
    }
    private static String typeName(String path) {
        String file = new File(path).getName();
        return file.substring(0, file.length() - 5);
    }
    private static boolean validTypeName(String name) {
        if (name == null || name.length() == 0) return false;
        for (int offset = 0; offset < name.length();) {
            int codePoint = name.codePointAt(offset);
            if (offset == 0 ? !Character.isJavaIdentifierStart(codePoint)
                    : !Character.isJavaIdentifierPart(codePoint)) return false;
            offset += Character.charCount(codePoint);
        }
        String reserved = " abstract assert boolean break byte case catch char class const continue "
                + "default do double else enum extends final finally float for goto if implements import "
                + "instanceof int interface long native new package private protected public return short "
                + "static strictfp super switch synchronized this throw throws transient try void volatile "
                + "while true false null _ var yield record sealed permits ";
        return !reserved.contains(" " + name + " ");
    }
    private static String packageOf(CompilationUnitDeclaration unit) {
        if (unit.currentPackage == null || unit.currentPackage.tokens == null) return "";
        StringBuilder out = new StringBuilder();
        for (char[] token : unit.currentPackage.tokens) {
            if (out.length() > 0) out.append('.');
            out.append(token);
        }
        return out.toString();
    }
    private static char[][] compoundName(String qualified) {
        String[] parts = qualified.split("\\.");
        char[][] out = new char[parts.length][];
        for (int i = 0; i < parts.length; i++) out[i] = parts[i].toCharArray();
        return out;
    }
    private static String renamedIdentity(String identity, String before, String after) {
        return identity.equals(before) || identity.startsWith(before + "$")
                ? after + identity.substring(before.length()) : identity;
    }
    private static void checkCancelled(EcjCompletionCore.Cancel cancel) {
        if (cancel.isCancelled() || Thread.currentThread().isInterrupted()) throw new CancellationException();
    }
    private static final class Refused extends RuntimeException {
        Refused(String message) { super(message); }
    }
    private static final class Analysis {
        final Map<String, Collector> units = new LinkedHashMap<String, Collector>();
        final List<String> errors = new ArrayList<String>();
    }

    private static Analysis analyze(final Map<String, String> sources, String[] roots,
            String removedPath, final String target, final String oldName,
            final EcjCompletionCore.Cancel cancel) {
        checkCancelled(cancel);
        ProjectSourceModel model = new ProjectSourceModel();
        Map<String, String> overlay = new LinkedHashMap<String, String>(sources);
        // 在改名后的编译中屏蔽旧的磁盘声明。
        // Suppress the old disk declaration during the post-rename compile.
        if (removedPath != null && !overlay.containsKey(removedPath)) overlay.put(removedPath, "");
        model.update(overlay);
        INameEnvironment env = ProjectClasspath.open(roots, model.snapshot());
        if (env == null) throw new Refused("Java 类路径不可用");
        final Analysis analysis = new Analysis();
        List<ICompilationUnit> units = new ArrayList<ICompilationUnit>();
        for (final Map.Entry<String, String> file : sources.entrySet()) {
            checkCancelled(cancel);
            units.add(new ICompilationUnit() {
                public char[] getFileName() { return file.getKey().toCharArray(); }
                public char[] getContents() { return file.getValue().toCharArray(); }
                public char[] getMainTypeName() { return typeName(file.getKey()).toCharArray(); }
                public char[][] getPackageName() { return null; }
                public boolean ignoreOptionalProblems() { return false; }
            });
        }
        CompilerOptions options = EcjOptions.create();
        options.generateClassFiles = false;
        ICompilerRequestor requestor = new ICompilerRequestor() {
            public void acceptResult(CompilationResult result) {
                checkCancelled(cancel);
                CategorizedProblem[] problems = result.getProblems();
                if (problems != null) for (CategorizedProblem problem : problems)
                    if (problem != null && problem.isError()) analysis.errors.add(
                            new File(new String(result.getFileName())).getName() + ": " + problem.getMessage());
            }
        };
        CompilationProgress progress = new CompilationProgress() {
            public void begin(int remainingWork) { }
            public void done() { }
            public boolean isCanceled() { return cancel.isCancelled() || Thread.currentThread().isInterrupted(); }
            public void setTaskName(String name) { }
            public void worked(int increment, int remainingWork) { }
        };
        Compiler compiler = new Compiler(env, DefaultErrorHandlingPolicies.proceedWithAllProblems(),
                options, requestor, new DefaultProblemFactory(Locale.US), null, progress) {
            @Override public void process(CompilationUnitDeclaration unit, int index) {
                super.process(unit, index);
                checkCancelled(cancel);
                String path = ProjectSourceModel.normalizePath(new String(unit.compilationResult.getFileName()));
                String source = sources.get(path);
                if (source == null) return;
                unit.ignoreFurtherInvestigation = false;
                Collector collector = new Collector(source, target, oldName, cancel);
                collector.imports(unit);
                unit.traverse(collector, unit.scope);
                analysis.units.put(path, collector);
            }
        };
        compiler.compile(units.toArray(new ICompilationUnit[units.size()]));
        checkCancelled(cancel);
        return analysis;
    }

    private static final class Token {
        final int start, end;
        final String identity;
        final boolean rename;
        Token(int start, int end, String identity, boolean rename) {
            this.start = start; this.end = end; this.identity = identity; this.rename = rename;
        }
    }

    private static final class Collector extends ASTVisitor {
        final String source, target, oldName;
        final EcjCompletionCore.Cancel cancel;
        final TreeMap<Integer, Token> tokens = new TreeMap<Integer, Token>();
        Collector(String source, String target, String oldName, EcjCompletionCore.Cancel cancel) {
            this.source = source; this.target = target; this.oldName = oldName; this.cancel = cancel;
        }
        void named(int start, char[] spelling, TypeBinding binding) {
            checkCancelled(cancel);
            if (binding == null || !binding.isValidBinding()) return;
            TypeBinding type = binding.leafComponentType().erasure();
            if (binding.leafComponentType().isTypeVariable() || type.isBaseType()
                    || type.constantPoolName() == null || spelling == null || spelling.length == 0) return;
            int end = identifierEnd(start, spelling);
            if (end <= start) throw new Refused("无法确认源码中的类型名称范围");
            String identity = new String(type.constantPoolName()).replace('/', '.');
            boolean rename = target.equals(identity) && Arrays.equals(spelling, oldName.toCharArray());
            Token previous = tokens.get(start);
            if (previous != null && (!previous.identity.equals(identity) || previous.end != end))
                throw new Refused("类型名称范围存在冲突，无法安全生成修改");
            tokens.put(start, new Token(start, end, identity, rename));
        }
        int identifierEnd(int start, char[] spelling) {
            if (start < 0 || start >= source.length()) return start;
            int cursor = start;
            for (char expected : spelling) {
                if (cursor >= source.length()) return start;
                char actual = source.charAt(cursor++);
                if (actual == '\\' && cursor < source.length() && source.charAt(cursor) == 'u') {
                    while (cursor < source.length() && source.charAt(cursor) == 'u') cursor++;
                    if (cursor + 4 > source.length()) return start;
                    int value = 0;
                    for (int i = 0; i < 4; i++) {
                        int digit = Character.digit(source.charAt(cursor++), 16);
                        if (digit < 0) return start;
                        value = (value << 4) | digit;
                    }
                    actual = (char) value;
                }
                if (actual != expected) return start;
            }
            return cursor;
        }
        String replace(String newName) {
            StringBuilder out = new StringBuilder(source);
            for (Token token : tokens.descendingMap().values())
                if (token.rename) out.replace(token.start, token.end, newName);
            return out.toString();
        }
        int translated(int position, String newName) {
            int result = position;
            for (Token token : tokens.headMap(position, false).values())
                if (token.rename) result += newName.length() - (token.end - token.start);
            return result;
        }
        void type(TypeReference reference, Scope scope) {
            if (reference.isTypeNameVar(scope)) return;
            // ECJ 会插入源范围全为 0 的 java.lang.Record，它没有拼写。
            // ECJ inserts java.lang.Record with an all-zero source range; it has no spelling.
            if (reference instanceof QualifiedTypeReference
                    && reference.sourceStart == 0 && reference.sourceEnd == 0) return;
            if (reference instanceof QualifiedTypeReference) {
                QualifiedTypeReference qualified = (QualifiedTypeReference) reference;
                parts(qualified.tokens, qualified.sourcePositions, qualified.tokens.length,
                        reference.resolvedType, scope);
            } else if (reference instanceof SingleTypeReference) {
                SingleTypeReference single = (SingleTypeReference) reference;
                named(single.sourceStart, single.token, single.resolvedType);
            }
        }
        void parts(char[][] names, long[] positions, int count, TypeBinding binding, Scope scope) {
            if (names == null || positions == null || binding == null || !binding.isValidBinding()) return;
            TypeBinding current = binding.leafComponentType();
            for (int i = Math.min(count, Math.min(names.length, positions.length)) - 1;
                    i >= 0 && current != null && current.isValidBinding(); i--) {
                if (!Arrays.equals(names[i], current.sourceName())) {
                    current = scope == null ? null : scope.getType(Arrays.copyOf(names, i + 1), i + 1);
                    if (current == null || !current.isValidBinding()
                            || !Arrays.equals(names[i], current.sourceName())) break;
                }
                named((int) (positions[i] >>> 32), names[i], current);
                current = current.enclosingType();
            }
        }
        void qualified(QualifiedNameReference name, Scope scope) {
            if (name.binding instanceof TypeBinding) {
                parts(name.tokens, name.sourcePositions, name.tokens.length, (TypeBinding) name.binding, scope);
            } else if (name.binding instanceof FieldBinding) {
                int count = name.indexOfFirstFieldBinding - 1;
                if (count > 0) parts(name.tokens, name.sourcePositions, count, name.actualReceiverType, scope);
            }
        }
        void imports(CompilationUnitDeclaration unit) {
            if (unit.scope == null || unit.scope.imports == null) return;
            for (ImportBinding imported : unit.scope.imports) {
                ImportReference reference = imported.reference;
                Binding binding = imported.resolvedImport;
                if (reference == null || binding == null || !binding.isValidBinding()) continue;
                if (binding instanceof TypeBinding) {
                    parts(reference.tokens, reference.sourcePositions, reference.tokens.length,
                            (TypeBinding) binding, unit.scope);
                } else if (!imported.onDemand && reference.tokens.length > 1
                        && (binding instanceof FieldBinding || binding instanceof MethodBinding)) {
                    int count = reference.tokens.length - 1;
                    parts(reference.tokens, reference.sourcePositions, count,
                            unit.scope.getType(Arrays.copyOf(reference.tokens, count), count), unit.scope);
                }
            }
        }
        void declaration(TypeDeclaration type) {
            if (type.name != null && type.name.length > 0) named(type.sourceStart, type.name, type.binding);
        }
        void constructor(ConstructorDeclaration constructor) {
            if (!constructor.isDefaultConstructor() && !constructor.isClinit()
                    && constructor.sourceEnd >= constructor.sourceStart
                    && constructor.binding != null && !constructor.binding.isImplicit())
                named(constructor.sourceStart, constructor.selector, constructor.binding.declaringClass);
        }
        public boolean visit(TypeDeclaration x, CompilationUnitScope s) { declaration(x); return true; }
        public boolean visit(TypeDeclaration x, ClassScope s) { declaration(x); return true; }
        public boolean visit(TypeDeclaration x, BlockScope s) { declaration(x); return true; }
        public boolean visit(ConstructorDeclaration x, ClassScope s) { constructor(x); return true; }
        public boolean visit(SingleNameReference x, BlockScope s) {
            if (x.binding instanceof TypeBinding) named(x.sourceStart, x.token, (TypeBinding) x.binding); return true;
        }
        public boolean visit(SingleNameReference x, ClassScope s) {
            if (x.binding instanceof TypeBinding) named(x.sourceStart, x.token, (TypeBinding) x.binding); return true;
        }
        public boolean visit(QualifiedNameReference x, BlockScope s) { qualified(x, s); return true; }
        public boolean visit(QualifiedNameReference x, ClassScope s) { qualified(x, s); return true; }
        public boolean visit(SingleTypeReference x, BlockScope s) { type(x, s); return true; }
        public boolean visit(SingleTypeReference x, ClassScope s) { type(x, s); return true; }
        public boolean visit(ArrayTypeReference x, BlockScope s) { type(x, s); return true; }
        public boolean visit(ArrayTypeReference x, ClassScope s) { type(x, s); return true; }
        public boolean visit(ParameterizedSingleTypeReference x, BlockScope s) { type(x, s); return true; }
        public boolean visit(ParameterizedSingleTypeReference x, ClassScope s) { type(x, s); return true; }
        public boolean visit(QualifiedTypeReference x, BlockScope s) { type(x, s); return true; }
        public boolean visit(QualifiedTypeReference x, ClassScope s) { type(x, s); return true; }
        public boolean visit(ArrayQualifiedTypeReference x, BlockScope s) { type(x, s); return true; }
        public boolean visit(ArrayQualifiedTypeReference x, ClassScope s) { type(x, s); return true; }
        public boolean visit(ParameterizedQualifiedTypeReference x, BlockScope s) { type(x, s); return true; }
        public boolean visit(ParameterizedQualifiedTypeReference x, ClassScope s) { type(x, s); return true; }
        public boolean visit(Javadoc x, BlockScope s) { return false; }
        public boolean visit(Javadoc x, ClassScope s) { return false; }
    }
}
