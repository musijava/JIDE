package com.jide.app.lang.jdt;

import com.jide.app.lang.completion.ProjectClasspath;
import com.jide.app.lang.completion.CompletionRank;
import com.jide.app.lang.ecj.EcjOptions;
import com.jide.app.project.ProjectSourceModel;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.jdt.core.CompletionProposal;
import org.eclipse.jdt.core.Flags;
import org.eclipse.jdt.core.JavaModelException;
import org.eclipse.jdt.core.Signature;

public final class JdtEditorCompletion {
    // 沿用已有的弹出列表分类；这些是界面标签，不是引擎侧的转换。
    // Existing popup presentation categories; these are UI tags, not an engine conversion.
    public static final int VARIABLE = 0, FIELD = 1, METHOD = 2, TYPE = 3, MEMBER = 4, KEYWORD = 5;

    private static final int MAX_SESSIONS = 3, MAX_DISK_FILES = 128;
    private static final int MAX_DISK_CHARS = 2 * 1024 * 1024;
    private static final LinkedHashMap<String, Session> SESSIONS =
            new LinkedHashMap<String, Session>(4, .75f, true);

    /**
     * 一次查询之后只保留不可变的索引输入；不保留编辑器、引擎或已打开的文件。
     * Only immutable index inputs survive a query; no editor, engine or open file is retained.
     */
    private static final class Session {
        final JdtSearchIndex.Cache index = new JdtSearchIndex.Cache();
        final LinkedHashMap<String, DiskSource> disk = new LinkedHashMap<String, DiskSource>(16, .75f, true);
        int diskChars;
        long diskReads;
        synchronized DiskSource cached(String path, long modified, long length) {
            DiskSource source = disk.get(path);
            return source != null && source.modified == modified && source.length == length ? source : null;
        }
        synchronized void read() { diskReads++; }
        synchronized void publish(Map<String, DiskSource> completed) {
            for (Map.Entry<String, DiskSource> entry : completed.entrySet()) {
                DiskSource previous = disk.remove(entry.getKey());
                if (previous != null) diskChars -= previous.text.length();
                DiskSource next = entry.getValue();
                if (next.text.length() <= MAX_DISK_CHARS) {
                    disk.put(entry.getKey(), next);
                    diskChars += next.text.length();
                }
            }
            while (disk.size() > MAX_DISK_FILES || diskChars > MAX_DISK_CHARS) {
                Map.Entry<String, DiskSource> oldest = disk.entrySet().iterator().next();
                diskChars -= oldest.getValue().text.length();
                disk.remove(oldest.getKey());
            }
        }
    }

    private static final class DiskSource {
        final long modified, length;
        final String text;
        DiskSource(long modified, long length, String text) {
            this.modified = modified;
            this.length = length;
            this.text = text;
        }
    }

    private static Session session(String[] roots) {
        String key = ProjectClasspath.keyOf(roots);
        synchronized (SESSIONS) {
            Session session = SESSIONS.get(key);
            if (session == null) {
                session = new Session();
                SESSIONS.put(key, session);
                while (SESSIONS.size() > MAX_SESSIONS)
                    SESSIONS.remove(SESSIONS.entrySet().iterator().next().getKey());
            }
            return session;
        }
    }

    public static final class Result {
        public final String source;
        public final List<Item> items;
        public final List<JdtCompletionAdapter.Failure> failures;
        public final boolean cancelled;
        private Result(String source, List<Item> items, List<JdtCompletionAdapter.Failure> failures, boolean cancelled) {
            this.source = source;
            this.items = Collections.unmodifiableList(new ArrayList<Item>(items));
            this.failures = Collections.unmodifiableList(new ArrayList<JdtCompletionAdapter.Failure>(failures));
            this.cancelled = cancelled;
        }
    }

    public static final class Item {
        public final String name, detail, params, owner;
        public final int kind;
        public final boolean staticMember, directMember;
        public final JdtCompletionAdapter.Proposal proposal;
        private final String source;
        private final JdtImportPlanner imports;

        private Item(String source, JdtCompletionAdapter.Proposal proposal, JdtImportPlanner imports,
                String receiverSignature) {
            this.source = source;
            this.proposal = proposal;
            this.imports = imports;
            kind = category(proposal.kind);
            name = label(proposal);
            params = parameters(proposal);
            detail = detail(proposal);
            owner = typeName(proposal.declarationSignature);
            staticMember = Flags.isStatic(proposal.flags);
            directMember = declaredOnReceiver(this, receiverSignature);
        }

        /**
         * 拒绝过期的缓冲区或互相冲突的官方编辑；绝不猜测前缀范围。
         * Rejects a stale buffer or conflicting official edits; never guesses a prefix range.
         */
        public EditPlan plan(String currentSource) {
            if (!source.equals(currentSource)) return null;
            return editPlan(source, proposal, params, imports);
        }
    }

    public static final class EditPlan {
        public final String source, replacement;
        public final int caret;
        private EditPlan(String source, String replacement, int caret) {
            this.source = source;
            this.replacement = replacement;
            this.caret = caret;
        }
    }

    private JdtEditorCompletion() { }

    public static Result complete(String text, int cursor, String[] roots, String filePath,
            ProjectSourceModel.Snapshot project, boolean caseSensitive, JdtCompletionAdapter.Cancel cancel)
            throws IOException, JavaModelException {
        return complete(text, cursor, roots, filePath, project, caseSensitive, cancel,
                JdtCompletionAdapter.defaultOptions(EcjOptions.sourceLevel()));
    }

    /**
     * 选项由调用方在发起后台请求之前，随文本与环境一起取出。
     * Options are captured by the caller with the text/environment before its background request.
     */
    public static Result complete(String text, int cursor, String[] roots, String filePath,
            ProjectSourceModel.Snapshot project, boolean caseSensitive, Map<String, String> options,
            JdtCompletionAdapter.Cancel cancel) throws IOException, JavaModelException {
        return complete(text, cursor, roots, filePath, project, caseSensitive, cancel, options);
    }

    /**
     * 保留显式传入选项的重载，供独立的调用方使用。
     * Explicit-option overload retained for independent callers.
     */
    public static Result complete(String text, int cursor, String[] roots, String filePath,
            ProjectSourceModel.Snapshot project, boolean caseSensitive, JdtCompletionAdapter.Cancel cancel,
            Map<String, String> options) throws IOException, JavaModelException {
        if (text == null || cursor < 0 || cursor > text.length()) throw new IllegalArgumentException("Invalid source/cursor");
        if (cancelled(cancel)) return cancelledResult(text);
        if (options == null) throw new IllegalArgumentException("Options are required");
        options = Collections.unmodifiableMap(new LinkedHashMap<String, String>(options));
        String path = filePath == null || filePath.length() == 0 ? "Completion.java"
                : ProjectSourceModel.normalizePath(filePath);
        Session session = session(roots);
        Map<String, DiskSource> completedReads = new LinkedHashMap<String, DiskSource>();
        JdtCompletionAdapter.Result result;
        JdtImportPlanner imports = null;
        try {
            Map<String, JdtSearchIndex.Source> files = new LinkedHashMap<String, JdtSearchIndex.Source>();
            Map<String, JdtSearchIndex.Source> overrides = new LinkedHashMap<String, JdtSearchIndex.Source>();
            if (project != null) for (Map.Entry<String, String> entry : project.sources().entrySet()) {
                checkCancelled(cancel);
                String sourcePath = ProjectSourceModel.normalizePath(entry.getKey());
                if (sourcePath != null && sourcePath.endsWith(".java"))
                    overrides.put(sourcePath, new JdtSearchIndex.Source("", sourcePath, entry.getValue()));
            }
            // 已知的工作副本在扫描之前就是权威的，因此从不读它们在磁盘上的文本。
            // Known working copies are authoritative before scanning, so their disk text is never read.
            overrides.put(path, new JdtSearchIndex.Source("", path, text));
            Set<String> visited = new HashSet<String>();
            if (roots != null) for (String root : roots) {
                checkCancelled(cancel);
                if (root != null && new File(root).isDirectory())
                    sourceFiles(new File(root), files, overrides.keySet(), visited, session, completedReads, cancel);
            }
            files.putAll(overrides);
            try (JdtCompletionAdapter adapter = new JdtCompletionAdapter(
                    new JdtCompletionAdapter.Snapshot(path, text,
                            new ArrayList<JdtSearchIndex.Source>(files.values())), roots, options, cancel, session.index)) {
                result = adapter.complete(cursor, cancel, afterMemberDot(text, cursor));
                if (JdtCompletionSettings.autoImport(options))
                    imports = new JdtImportPlanner(adapter.index(), path, options);
            }
        } catch (OperationCanceledException cancelled) { return cancelledResult(text); }
        if (result.cancelled || cancelled(cancel)) return cancelledResult(text);
        List<Item> items = new ArrayList<Item>();
        for (JdtCompletionAdapter.Proposal proposal : result.proposals) {
            if (cancelled(cancel)) return cancelledResult(text);
            // 这个界面模板钩子只能从 JDT 拿到输入的名字。
            // 在支持声明模板之前，接受它等于什么也不做。
            // JDT supplies only the typed name for this UI template hook. Until
            // declaration templates are supported, accepting it would be a no-op.
            if (proposal.kind == CompletionProposal.POTENTIAL_METHOD_DECLARATION) continue;
            Item item = new Item(text, proposal, imports, result.receiverSignature);
            if (item.name.length() == 0 || proposal.completion == null || !validRange(text, proposal.replaceStart, proposal.replaceEnd))
                continue;
            if (options.containsKey(JdtCompletionSettings.MATCH_MODE_OPTION)) {
                // PACKAGE_REF 补全项带着完整的包名，而它的
                // token 范围只覆盖点号之后的最后一段。
                // PACKAGE_REF completion contains the full package, while its
                // token range covers only the last segment after the dot.
                int start = proposal.kind == CompletionProposal.PACKAGE_REF
                        ? proposal.replaceStart : proposal.tokenStart;
                if (start >= 0 && start <= cursor) {
                    String prefix = text.substring(start, cursor);
                    if (proposal.kind != CompletionProposal.PACKAGE_REF)
                        prefix = prefix.substring(prefix.lastIndexOf('.') + 1);
                    if (!JdtCompletionSettings.matches(item.name, prefix, caseSensitive,
                            JdtCompletionSettings.mode(options))) continue;
                }
            } else if (caseSensitive && !caseMatches(item, text, cursor)) continue;
            items.add(item);
        }
        Collections.sort(items, new Comparator<Item>() {
            @Override public int compare(Item left, Item right) {
                return Integer.compare(right.proposal.relevance, left.proposal.relevance);
            }
        });
        if (result.receiverSignature != null) rankMembers(items, result.receiverPrefix, result.valueContext);
        if (cancelled(cancel)) return cancelledResult(text);
        session.publish(completedReads);
        return new Result(text, items, result.failures, false);
    }

    private static boolean afterMemberDot(String text, int cursor) {
        int start = cursor;
        while (start > 0 && Character.isJavaIdentifierPart(text.charAt(start - 1))) start--;
        while (start > 0 && Character.isWhitespace(text.charAt(start - 1))) start--;
        return start > 0 && text.charAt(start - 1) == '.';
    }

    private static boolean isMember(JdtCompletionAdapter.Proposal proposal) {
        return proposal.kind == CompletionProposal.FIELD_REF
                || proposal.kind == CompletionProposal.METHOD_REF && !proposal.constructor;
    }

    private static boolean declaredOnReceiver(Item item, String receiver) {
        if (receiver == null || !isMember(item.proposal)) return false;
        if (receiver.startsWith("["))
            return ("length".equals(item.name) && item.params == null)
                    || ("clone".equals(item.name) && "".equals(item.params));
        return !"Ljava.lang.Object;".equals(receiver) && sameType(receiver, item.proposal.declarationSignature);
    }

    private static void rankMembers(List<Item> items, final String prefix, final boolean valueContext) {
        List<Item> members = new ArrayList<Item>();
        boolean own = false, inherited = false;
        for (Item item : items) if (isMember(item.proposal)) {
            members.add(item);
            own |= item.directMember;
            inherited |= !item.directMember;
        }
        if (!own || !inherited) return;
        Collections.sort(members, new Comparator<Item>() {
            @Override public int compare(Item left, Item right) {
                int comparison = Integer.compare(CompletionRank.nameMatch(left.name, prefix),
                        CompletionRank.nameMatch(right.name, prefix));
                if (comparison != 0) return comparison;
                if (valueContext) {
                    comparison = Boolean.compare(left.params != null && "void".equals(left.detail),
                            right.params != null && "void".equals(right.detail));
                    if (comparison != 0) return comparison;
                }
                return Boolean.compare(right.directMember, left.directMember);
            }
        });
        int index = 0;
        for (int i = 0; i < items.size(); i++) {
            if (isMember(items.get(i).proposal)) items.set(i, members.get(index++));
        }
    }

    private static Result cancelledResult(String text) {
        return new Result(text, Collections.<Item>emptyList(), Collections.<JdtCompletionAdapter.Failure>emptyList(), true);
    }
    private static boolean cancelled(JdtCompletionAdapter.Cancel cancel) {
        return Thread.currentThread().isInterrupted() || cancel != null && cancel.isCancelled();
    }
    private static void checkCancelled(JdtCompletionAdapter.Cancel cancel) {
        if (cancelled(cancel)) throw new OperationCanceledException();
    }
    /**
     * 只有显式给出的目录根算源码路径；规范化标识可避开符号链接成环。
     * Only explicit directory roots are source paths; canonical identities avoid symlink cycles.
     */
    private static void sourceFiles(File file, Map<String, JdtSearchIndex.Source> files,
            Set<String> overrides, Set<String> visited, Session session,
            Map<String, DiskSource> completedReads, JdtCompletionAdapter.Cancel cancel) throws IOException {
        checkCancelled(cancel);
        File canonical = file.getCanonicalFile();
        String path = canonical.getPath();
        if (!visited.add(path)) return;
        if (canonical.isDirectory()) {
            File[] children = canonical.listFiles();
            if (children == null) throw new IOException("Cannot list source directory: " + path);
            // 稳定的文件顺序让重复声明在不同文件系统上得到一致结果。
            // Stable file order makes duplicate declarations deterministic across filesystems.
            java.util.Arrays.sort(children, new Comparator<File>() {
                @Override public int compare(File left, File right) { return left.getName().compareTo(right.getName()); }
            });
            for (File child : children)
                sourceFiles(child, files, overrides, visited, session, completedReads, cancel);
        } else if (canonical.isFile() && path.endsWith(".java") && !overrides.contains(path)) {
            long modified = canonical.lastModified(), length = canonical.length();
            DiskSource cached = session.cached(path, modified, length);
            if (cached != null) {
                files.put(path, new JdtSearchIndex.Source("", path, cached.text));
                return;
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (FileInputStream input = new FileInputStream(canonical)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    checkCancelled(cancel);
                    bytes.write(buffer, 0, read);
                }
            }
            session.read();
            checkCancelled(cancel);
            if (modified != canonical.lastModified() || length != canonical.length())
                throw new IOException("Source changed while reading: " + path);
            String source = new String(bytes.toByteArray(), "UTF-8");
            completedReads.put(path, new DiskSource(modified, length, source));
            files.put(path, new JdtSearchIndex.Source("", path, source));
        }
    }
    private static boolean caseMatches(Item item, String source, int cursor) {
        int start = item.proposal.tokenStart;
        return start < 0 || start > cursor || cursor > source.length()
                || item.name.startsWith(source.substring(start, cursor));
    }

    private static int category(int kind) {
        switch (kind) {
            case CompletionProposal.KEYWORD: return KEYWORD;
            case CompletionProposal.TYPE_REF:
            case CompletionProposal.TYPE_IMPORT:
            case CompletionProposal.JAVADOC_TYPE_REF: return TYPE;
            case CompletionProposal.LOCAL_VARIABLE_REF:
            case CompletionProposal.VARIABLE_DECLARATION: return VARIABLE;
            case CompletionProposal.FIELD_REF:
            case CompletionProposal.FIELD_IMPORT:
            case CompletionProposal.FIELD_REF_WITH_CASTED_RECEIVER:
            case CompletionProposal.JAVADOC_FIELD_REF: return FIELD;
            case CompletionProposal.METHOD_REF:
            case CompletionProposal.METHOD_REF_WITH_CASTED_RECEIVER:
            case CompletionProposal.METHOD_NAME_REFERENCE:
            case CompletionProposal.METHOD_DECLARATION:
            case CompletionProposal.POTENTIAL_METHOD_DECLARATION:
            case CompletionProposal.METHOD_IMPORT:
            case CompletionProposal.CONSTRUCTOR_INVOCATION:
            case CompletionProposal.ANONYMOUS_CLASS_CONSTRUCTOR_INVOCATION:
            case CompletionProposal.ANONYMOUS_CLASS_DECLARATION:
            case CompletionProposal.JAVADOC_METHOD_REF: return METHOD;
            default: return MEMBER;
        }
    }
    private static String label(JdtCompletionAdapter.Proposal proposal) {
        if (proposal.name != null && proposal.name.length() != 0) return proposal.name;
        if (category(proposal.kind) == TYPE) return Signature.getSimpleName(typeName(proposal.signature));
        return proposal.completion == null ? "" : proposal.completion;
    }
    private static String parameters(JdtCompletionAdapter.Proposal proposal) {
        if (category(proposal.kind) != METHOD || proposal.signature == null) return null;
        try {
            String[] types = Signature.getParameterTypes(proposal.signature);
            StringBuilder result = new StringBuilder();
            for (String type : types) {
                if (result.length() != 0) result.append(", ");
                result.append(typeName(type));
            }
            return result.toString();
        } catch (IllegalArgumentException invalidSignature) { return null; }
    }
    private static String detail(JdtCompletionAdapter.Proposal proposal) {
        if (category(proposal.kind) == KEYWORD) return "";
        if (proposal.constructor) return typeName(proposal.declarationSignature);
        if (category(proposal.kind) == METHOD && proposal.signature != null) {
            try { return typeName(Signature.getReturnType(proposal.signature)); }
            catch (IllegalArgumentException invalidSignature) { return ""; }
        }
        if (proposal.kind == CompletionProposal.PACKAGE_REF) return "package";
        return typeName(proposal.signature);
    }
    private static String typeName(String signature) {
        if (signature == null) return "";
        try { return Signature.toString(signature).replace('$', '.'); }
        catch (IllegalArgumentException invalidSignature) { return signature.replace('$', '.'); }
    }

    private static final class Edit {
        final int start, end, order;
        final String text;
        final boolean primary;
        final JdtCompletionAdapter.Proposal proposal;
        int outputStart;
        Edit(int start, int end, String text, int order, boolean primary,
                JdtCompletionAdapter.Proposal proposal) {
            this.start = start; this.end = end; this.text = text; this.order = order; this.primary = primary;
            this.proposal = proposal;
        }
    }
    private static EditPlan editPlan(String source, JdtCompletionAdapter.Proposal proposal, String params,
            JdtImportPlanner imports) {
        List<Edit> edits = new ArrayList<Edit>();
        if (!requiredEdits(source, proposal, edits)) return null;
        String completion = proposal.completion;
        if (completion == null || !validRange(source, proposal.replaceStart, proposal.replaceEnd)) return null;
        boolean callable = proposal.kind == CompletionProposal.METHOD_REF
                || proposal.kind == CompletionProposal.METHOD_REF_WITH_CASTED_RECEIVER
                || proposal.kind == CompletionProposal.CONSTRUCTOR_INVOCATION
                || proposal.kind == CompletionProposal.ANONYMOUS_CLASS_CONSTRUCTOR_INVOCATION;
        int relativeCaret = completion.length(), originalCaret = -1;
        if (callable && params != null) {
            int followingOpen = callOpen(source, proposal.replaceEnd);
            int completionOpen = completionCallOpen(proposal, completion);
            if (followingOpen >= 0 && (completionOpen < 0 || completion.endsWith("()"))) {
                if (completion.endsWith("()")) completion = completion.substring(0, completion.length() - 2);
                int close = params.length() == 0 ? callClose(source, followingOpen) : -1;
                originalCaret = close >= 0 ? close + 1 : followingOpen + 1;
            } else {
                int open = completionOpen;
                if (open < 0) { completion += "()"; open = completion.length() - 2; }
                relativeCaret = params.length() == 0 ? completion.length() : open + 1;
            }
        }
        edits.add(new Edit(proposal.replaceStart, proposal.replaceEnd, completion, edits.size(), true, proposal));
        EditPlan official = render(source, edits, relativeCaret, originalCaret);
        if (official == null || imports == null) return official;
        // 只有被选中的类型(或其构造函数的 TYPE_REF 依赖)可以缩短。
        // 其余官方要求的编辑保持原样。
        // Only the selected type (or its constructor's TYPE_REF dependency) may
        // be shortened. All other official required edits remain untouched.
        Edit selected = null;
        for (Edit edit : edits) if (edit.proposal != null && edit.proposal.kind == CompletionProposal.TYPE_REF) {
            if (edit.primary || proposal.constructor
                    && sameType(edit.proposal.signature, proposal.declarationSignature)) {
                if (selected != null && (selected.start != edit.start || selected.end != edit.end
                        || !selected.text.equals(edit.text))) return official;
                selected = edit;
            }
        }
        if (selected == null) return official;
        JdtImportPlanner.Plan planned = imports.plan(source, selected.proposal);
        if (planned == null) return official;
        List<Edit> shortened = new ArrayList<Edit>();
        Edit reference = null;
        for (Edit edit : edits) {
            boolean selectedRange = edit.start == selected.start && edit.end == selected.end
                    && edit.text.equals(selected.text);
            Edit next = new Edit(edit.start, edit.end, selectedRange ? planned.completion : edit.text,
                    edit.order, edit.primary, edit.proposal);
            shortened.add(next);
            if (selectedRange) reference = next;
        }
        if (planned.importText.length() != 0 && !importsType(edits, planned.signature))
            shortened.add(new Edit(planned.importOffset, planned.importOffset, planned.importText,
                    shortened.size(), false, null));
        int shortCaret = selected.primary ? planned.completion.length() : relativeCaret;
        EditPlan candidate = render(source, shortened, shortCaret, originalCaret);
        if (candidate == null || reference == null || !imports.resolves(candidate.replacement,
                reference.outputStart, reference.outputStart + planned.completion.length(), planned.signature)) return official;
        return candidate;
    }
    private static boolean sameType(String left, String right) {
        if (left == null || right == null) return false;
        try { return Signature.getTypeErasure(left).equals(Signature.getTypeErasure(right)); }
        catch (IllegalArgumentException invalidSignature) { return false; }
    }
    private static boolean importsType(List<Edit> edits, String signature) {
        String qualified = typeName(signature);
        for (Edit edit : edits) if (edit.proposal != null && edit.proposal.kind == CompletionProposal.TYPE_IMPORT
                && ("import " + qualified + ";").equals(edit.text.trim())) return true;
        return false;
    }
    private static EditPlan render(String source, List<Edit> edits, int relativeCaret, int originalCaret) {
        Collections.sort(edits, new Comparator<Edit>() {
            @Override public int compare(Edit left, Edit right) {
                int compare = Integer.compare(left.start, right.start);
                if (compare == 0) compare = Integer.compare(left.end, right.end);
                return compare == 0 ? Integer.compare(left.order, right.order) : compare;
            }
        });
        StringBuilder output = new StringBuilder(source.length());
        int previous = 0, caret = -1;
        Edit last = null;
        for (Edit edit : edits) {
            if (last != null && edit.start == last.start && edit.end == last.end && edit.text.equals(last.text)) {
                edit.outputStart = last.outputStart;
                if (edit.primary) caret = output.length() - edit.text.length() + relativeCaret;
                continue;
            }
            if (edit.start < previous) return null;
            output.append(source, previous, edit.start);
            edit.outputStart = output.length();
            if (edit.primary && originalCaret < 0) caret = output.length() + relativeCaret;
            output.append(edit.text);
            previous = edit.end;
            last = edit;
        }
        output.append(source, previous, source.length());
        if (originalCaret >= 0) {
            caret = originalCaret;
            last = null;
            for (Edit edit : edits) {
                if (last != null && edit.start == last.start && edit.end == last.end && edit.text.equals(last.text)) continue;
                if (edit.start < originalCaret && originalCaret < edit.end) return null;
                if (edit.end <= originalCaret) caret += edit.text.length() - (edit.end - edit.start);
                last = edit;
            }
        }
        return caret < 0 || caret > output.length() ? null : new EditPlan(source, output.toString(), caret);
    }
    private static boolean requiredEdits(String source, JdtCompletionAdapter.Proposal proposal, List<Edit> edits) {
        for (JdtCompletionAdapter.Proposal required : proposal.requiredProposals) {
            if (!requiredEdits(source, required, edits) || required.completion == null
                    || !validRange(source, required.replaceStart, required.replaceEnd)) return false;
            edits.add(new Edit(required.replaceStart, required.replaceEnd, required.completion, edits.size(), false, required));
        }
        return true;
    }
    private static boolean validRange(String source, int start, int end) {
        return start >= 0 && start <= end && end <= source.length() && !splitsSurrogate(source, start) && !splitsSurrogate(source, end);
    }
    private static boolean splitsSurrogate(String source, int offset) {
        return offset > 0 && offset < source.length() && Character.isHighSurrogate(source.charAt(offset - 1))
                && Character.isLowSurrogate(source.charAt(offset));
    }
    private static int completionCallOpen(JdtCompletionAdapter.Proposal proposal, String completion) {
        // 带类型转换的接收者补全项以转换用的括号开头。只有紧跟真实
        // 方法名之后的那个左括号才属于它的调用。
        // Casted receiver proposals begin with parentheses for the cast. Only an
        // opening parenthesis after the actual method name belongs to its call.
        int name = proposal.name == null || proposal.name.length() == 0 ? -1 : completion.lastIndexOf(proposal.name);
        int from = name < 0 ? 0 : name + proposal.name.length();
        return completion.indexOf('(', from);
    }
    private static int callOpen(String source, int from) {
        int i = from;
        while (i < source.length()) {
            char c = source.charAt(i);
            if (Character.isWhitespace(c)) { i++; continue; }
            if (c == '/' && i + 1 < source.length() && source.charAt(i + 1) == '*') {
                int close = source.indexOf("*/", i + 2);
                if (close < 0) return -1;
                i = close + 2;
                continue;
            }
            return c == '(' ? i : -1;
        }
        return -1;
    }
    private static int callClose(String source, int open) {
        int depth = 0;
        for (int i = open; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '\'' || c == '"') {
                char quote = c;
                for (i++; i < source.length(); i++) {
                    char next = source.charAt(i);
                    if (next == '\\') i++;
                    else if (next == quote) break;
                }
            } else if (c == '/' && i + 1 < source.length() && source.charAt(i + 1) == '*') {
                int close = source.indexOf("*/", i + 2);
                if (close < 0) return -1;
                i = close + 1;
            } else if (c == '/' && i + 1 < source.length() && source.charAt(i + 1) == '/') {
                int newline = source.indexOf('\n', i + 2);
                if (newline < 0) return -1;
                i = newline;
            } else if (c == '(') depth++;
            else if (c == ')' && --depth == 0) return i;
        }
        return -1;
    }
}
