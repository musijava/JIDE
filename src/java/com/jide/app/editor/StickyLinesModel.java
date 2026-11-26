package com.jide.app.editor;

import com.jide.app.lang.ecj.EcjDiagnosticsCore;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import org.eclipse.jdt.core.compiler.InvalidInputException;
import org.eclipse.jdt.internal.compiler.ASTVisitor;
import org.eclipse.jdt.internal.compiler.ast.AbstractMethodDeclaration;
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration;
import org.eclipse.jdt.internal.compiler.ast.ConstructorDeclaration;
import org.eclipse.jdt.internal.compiler.ast.MethodDeclaration;
import org.eclipse.jdt.internal.compiler.ast.TypeDeclaration;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileConstants;
import org.eclipse.jdt.internal.compiler.lookup.BlockScope;
import org.eclipse.jdt.internal.compiler.lookup.ClassScope;
import org.eclipse.jdt.internal.compiler.lookup.CompilationUnitScope;
import org.eclipse.jdt.internal.compiler.parser.Scanner;
import org.eclipse.jdt.internal.compiler.parser.TerminalTokens;

public final class StickyLinesModel {
    // 下一次语法刷新时，当前源码成为新的不可变基准。
    // At the next syntax refresh the current source becomes the new immutable base.
    private static final int MAX_DEFERRED_LINES = 32;
    private static final int MAX_DEFERRED_CHARS = 8192;
    private static final int[] NO_BRACES = new int[0];

    public enum Kind { TYPE, METHOD, CONSTRUCTOR }

    public static final class Scope {
        public final Kind kind;
        public final String name;
        public final int start, bodyStart, end;
        public final int startLine, nameLine, bodyLine, endLine;
        private final int nameStart, nameEnd, openingEnd;
        /**
         * 从注解/签名到左花括号之间的源码行，不含前置 Javadoc。
         * Source lines from annotations/signature through the opening brace, without leading Javadoc.
         */
        public final List<Integer> headerLines;

        private Scope(Kind kind, String name, int start, int nameStart, int nameEnd,
                int bodyStart, int openingEnd, int end, int[] lines) {
            this.kind = kind;
            this.name = name;
            this.start = start;
            this.bodyStart = bodyStart;
            this.end = end;
            this.nameStart = nameStart;
            this.nameEnd = nameEnd;
            this.openingEnd = openingEnd;
            this.startLine = lineAt(lines, start);
            this.nameLine = lineAt(lines, nameStart);
            this.bodyLine = lineAt(lines, bodyStart);
            this.endLine = lineAt(lines, Math.max(start, end - 1));
            ArrayList<Integer> header = new ArrayList<Integer>();
            for (int line = startLine; line <= bodyLine; line++) header.add(Integer.valueOf(line));
            this.headerLines = Collections.unmodifiableList(header);
        }

        private Scope(Scope scope, StickyLinesModel model) {
            kind = scope.kind;
            name = scope.name;
            start = scope.start + model.shift(scope.start, false);
            nameStart = scope.nameStart + model.shift(scope.nameStart, false);
            nameEnd = scope.nameEnd + model.shift(scope.nameEnd, false);
            bodyStart = scope.bodyStart + model.shift(scope.bodyStart, false);
            openingEnd = scope.openingEnd + model.shift(scope.openingEnd, false);
            end = scope.end + model.shift(scope.end, false);
            int headerShift = model.shift(scope.start, true);
            startLine = scope.startLine + headerShift;
            nameLine = scope.nameLine + headerShift;
            bodyLine = scope.bodyLine + headerShift;
            endLine = model.endLine(scope);
            if (headerShift == 0) {
                headerLines = scope.headerLines;
            } else {
                List<Integer> header = new ArrayList<Integer>(scope.headerLines.size());
                for (int line : scope.headerLines) header.add(line + headerShift);
                headerLines = Collections.unmodifiableList(header);
            }
        }
    }

    private static final class Node {
        final Scope scope;
        final ArrayList<Node> children = new ArrayList<Node>();
        Node(Scope scope) { this.scope = scope; }
    }

    private static final class Token {
        final int kind, start, end;
        final String text;
        int closingEnd = -1;
        int enclosingOpen = -1;
        Token(int kind, int start, int end, String text) { this.kind = kind; this.start = start; this.end = end; this.text = text; }
    }

    private static final class Lexical {
        final ArrayList<Token> tokens;
        final boolean complete;
        Lexical(ArrayList<Token> tokens, boolean complete) { this.tokens = tokens; this.complete = complete; }
    }

    /**
     * 一行可独立做词法分析的源码，不含其原有的结尾换行。
     * One independently lexable source line, without its original final newline.
     */
    private static final class LineEdit {
        final int start, end, currentStart, charShift, lineShift;
        final int addedLines;
        final String text;
        final int[] baseBraces, editedBraces;

        LineEdit(int start, int end, String text, int addedLines, int charsBefore, int linesBefore,
                int[] baseBraces, int[] editedBraces) {
            this.start = start;
            this.end = end;
            this.text = text;
            this.addedLines = addedLines;
            currentStart = start + charsBefore;
            charShift = charsBefore + text.length() - (end - start);
            lineShift = linesBefore + addedLines;
            this.baseBraces = baseBraces;
            this.editedBraces = editedBraces;
        }
    }

    private static final StickyLinesModel EMPTY = new StickyLinesModel("", new int[] { 0 },
            Collections.<Token>emptyList(), Collections.<Scope>emptyList(), true);
    private final String source;
    private final int[] lineOffsets;
    private final List<Token> lexicalTokens;
    private final int sourceLength;
    private final List<Scope> scopes;
    private final List<Node> roots;
    private final boolean lexicallyComplete;
    private final List<LineEdit> edits;
    private IdentityHashMap<Scope, Scope> projectedScopes;

    private StickyLinesModel(String source, int[] lineOffsets, List<Token> lexicalTokens,
            List<Scope> declarations, boolean lexicallyComplete) {
        this.source = source;
        this.sourceLength = source.length();
        this.lineOffsets = lineOffsets;
        this.lexicalTokens = lexicalTokens;
        this.lexicallyComplete = lexicallyComplete;
        edits = Collections.emptyList();
        roots = new ArrayList<Node>();
        ArrayList<Scope> ordered = new ArrayList<Scope>(declarations);
        Collections.sort(ordered, new Comparator<Scope>() {
            @Override public int compare(Scope a, Scope b) {
                int start = Integer.compare(a.start, b.start);
                return start != 0 ? start : Integer.compare(b.end, a.end);
            }
        });
        ArrayList<Node> ancestors = new ArrayList<Node>();
        ArrayList<Scope> accepted = new ArrayList<Scope>();
        for (Scope scope : ordered) {
            while (!ancestors.isEmpty() && scope.start >= ancestors.get(ancestors.size() - 1).scope.end)
                ancestors.remove(ancestors.size() - 1);
            // 错误恢复可能返回交叉区间；只保留真正的嵌套声明树。
            // Recovery can return crossing ranges; keep only a real nested declaration tree.
            if (!ancestors.isEmpty()) {
                Scope parent = ancestors.get(ancestors.size() - 1).scope;
                if (scope.start < parent.bodyStart || scope.end > parent.end
                        || scope.bodyStart == parent.bodyStart) continue;
            }
            Node node = new Node(scope);
            if (ancestors.isEmpty()) roots.add(node);
            else ancestors.get(ancestors.size() - 1).children.add(node);
            ancestors.add(node);
            accepted.add(scope);
        }
        this.scopes = Collections.unmodifiableList(accepted);
    }

    private StickyLinesModel(StickyLinesModel model, List<LineEdit> edits) {
        source = model.source;
        lineOffsets = model.lineOffsets;
        lexicalTokens = model.lexicalTokens;
        scopes = model.scopes;
        roots = model.roots;
        lexicallyComplete = model.lexicallyComplete;
        this.edits = edits;
        sourceLength = source.length() + edits.get(edits.size() - 1).charShift;
    }

    public static StickyLinesModel empty() { return EMPTY; }
    public List<Scope> scopes() {
        if (edits.isEmpty()) return scopes;
        List<Scope> projected = new ArrayList<Scope>(scopes.size());
        for (Scope scope : scopes) projected.add(project(scope));
        return Collections.unmodifiableList(projected);
    }

    /**
     * 几何计算在单个快照内比较作用域身份，因此投影由其查询共享。
     * Geometry compares scope identity within a snapshot, so projections are shared by its queries.
     */
    private Scope project(Scope scope) {
        if (edits.isEmpty() || scope.end < edits.get(0).start
                || scope.end == edits.get(0).start && scope.end < source.length()) return scope;
        synchronized (this) {
            if (projectedScopes == null) projectedScopes = new IdentityHashMap<Scope, Scope>();
            Scope existing = projectedScopes.get(scope);
            if (existing == null) {
                existing = new Scope(scope, this);
                projectedScopes.put(scope, existing);
            }
            return existing;
        }
    }

    private int shift(int offset, boolean lines) {
        int low = 0, high = edits.size();
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (edits.get(mid).end <= offset) low = mid + 1; else high = mid;
        }
        if (low == 0) return 0;
        LineEdit edit = edits.get(low - 1);
        return lines ? edit.lineShift : edit.charShift;
    }

    private int endLine(Scope scope) {
        LineEdit last = edits.get(edits.size() - 1);
        if (scope.end == source.length() && last.end == scope.end) {
            int line = lineAt(lineOffsets, last.start) + last.lineShift;
            return last.text.isEmpty() || last.text.endsWith("\n") ? line - 1 : line;
        }
        return scope.endLine + shift(scope.end - 1, true);
    }

    private int baseOffset(int offset) {
        int low = 0, high = edits.size();
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (edits.get(mid).currentStart <= offset) low = mid + 1; else high = mid;
        }
        if (low == 0) return offset;
        LineEdit edit = edits.get(low - 1);
        // 延迟片段内部没有声明边界。
        // There is no declaration boundary inside a deferred fragment.
        return offset < edit.currentStart + edit.text.length() ? edit.start : offset - edit.charShift;
    }

    /**
     * 声明边界留在变更片段之外；控制结构花括号可以移入其中。
     * Declaration boundaries stay outside a changed fragment; control braces can move inside it.
     */
    private int openingOffset(int offset) {
        for (LineEdit edit : edits) {
            if (edit.start > offset) break;
            if (offset >= edit.end) continue;
            for (int i = 0; i < edit.baseBraces.length; i++)
                if (edit.baseBraces[i] == offset - edit.start + 1)
                    return edit.currentStart + edit.editedBraces[i] - 1;
            break;
        }
        return offset + shift(offset, false);
    }

    /**
     * 无需再次解析 AST 即可映射一次规范化增量编辑。只扫描被编辑的词法邻域；
     * 缓存 token 提供真实花括号，避免字符串/注释伪造出区间。
     * 现有声明在后台解析器确认新快照之前保持为暂定状态。
     * Map a normalized incremental edit without another AST parse. Only the edited lexical
     * neighborhood is scanned; cached tokens supply real braces and prevent strings/comments from
     * fabricating ranges.
     * Existing declarations remain provisional until the background parser confirms the new
     * snapshot.
     */
    public StickyLinesModel rebase(int start, int end, String insertedNormalized) {
        if (start < 0 || end < start || end > sourceLength || scopes.isEmpty()) return EMPTY;
        String inserted = insertedNormalized == null ? "" : insertedNormalized;
        if (start == end && inserted.length() == 0) return this;
        StickyLinesModel deferred = defer(start, end, inserted);
        if (deferred != null) return deferred;
        if (edits.isEmpty()) return rebaseStructure(start, end, inserted);
        return rebaseDeferredStructure(start, end, inserted);
    }

    private StickyLinesModel defer(int start, int end, String inserted) {
        if (!lexicallyComplete || inserted.length() > MAX_DEFERRED_CHARS) return null;
        int line = lineAt(lineOffsets, baseOffset(start));
        int lineStart = lineOffsets[line];
        int lineEnd = line + 1 < lineOffsets.length ? lineOffsets[line + 1] - 1 : source.length();
        int index = 0;
        while (index < edits.size() && edits.get(index).start < lineStart) index++;
        LineEdit previous = index == 0 ? null : edits.get(index - 1);
        LineEdit current = index < edits.size() && edits.get(index).start == lineStart ? edits.get(index) : null;
        int charsBefore = previous == null ? 0 : previous.charShift;
        int linesBefore = previous == null ? 0 : previous.lineShift;
        int currentStart = lineStart + charsBefore;
        int currentLength = current == null ? lineEnd - lineStart : current.text.length();
        if (end > currentStart + currentLength || start < currentStart
                || currentLength - (end - start) + inserted.length() > MAX_DEFERRED_CHARS) return null;
        if (current == null && edits.size() >= MAX_DEFERRED_LINES) return null;
        int[] baseBraces = current == null ? safeLineBraces(lineStart, lineEnd) : current.baseBraces;
        if (baseBraces == null) return null;
        String original = current == null ? source.substring(lineStart, lineEnd) : current.text;
        String edited = original.substring(0, start - currentStart) + inserted + original.substring(end - currentStart);
        int[] editedBraces = independentBraces(edited);
        if (editedBraces == null || !sameBraceSequence(baseBraces, editedBraces)) return null;
        int newlines = 0;
        for (int i = 0; i < edited.length(); i++) if (edited.charAt(i) == '\n') newlines++;
        LineEdit edit = new LineEdit(lineStart, lineEnd, edited, newlines, charsBefore, linesBefore, baseBraces, editedBraces);
        List<LineEdit> next = new ArrayList<LineEdit>(edits.size() + (current == null ? 1 : 0));
        next.addAll(edits.subList(0, index));
        next.add(edit);
        for (int i = current == null ? index : index + 1; i < edits.size(); i++) {
            LineEdit old = edits.get(i);
            edit = new LineEdit(old.start, old.end, old.text, old.addedLines,
                    edit.charShift, edit.lineShift, old.baseBraces, old.editedBraces);
            next.add(edit);
        }
        return new StickyLinesModel(this, next);
    }

    private int[] safeLineBraces(int start, int end) {
        for (int at = start; at < end; at++)
            if (source.charAt(at) == '\\' || source.charAt(at) == '\r') return null;
        int low = 0, high = scopes.size();
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (scopes.get(mid).start < start) low = mid + 1; else high = mid;
        }
        if (low < scopes.size() && scopes.get(low).start <= end) return null;
        Node owner = deepestAt(start);
        if (owner != null) {
            if (owner.scope.openingEnd > start) return null;
            if (owner.scope.end <= end
                    && lexicalTokens.get(tokenAtOrAfter(lexicalTokens, owner.scope.bodyStart)).closingEnd >= 0) return null;
        }
        int first = tokenAtOrAfter(lexicalTokens, start);
        if (first > 0 && lexicalTokens.get(first - 1).end > start) return null;
        int last = first;
        while (last < lexicalTokens.size() && lexicalTokens.get(last).start < end) {
            Token token = lexicalTokens.get(last++);
            if (token.end > end && (token.kind != TerminalTokens.TokenNameCOMMENT_LINE || token.end > end + 1)) return null;
        }
        return braceOffsets(lexicalTokens, first, last, start);
    }

    private static int[] independentBraces(String edited) {
        // 不要把带 Unicode 转义或裸 CR 的行与扫描器上下文断开。
        // Do not detach a line with Unicode escapes or bare CR from the scanner context.
        if (edited.indexOf('\\') >= 0 || edited.indexOf('\r') >= 0) return null;
        Lexical scanned = scan(edited, 0, edited.length());
        return scanned.complete ? braceOffsets(scanned.tokens, 0, scanned.tokens.size(), 0) : null;
    }

    /**
     * 非零偏移用正负号记录花括号类型。
     * A nonzero offset records its brace kind by sign.
     */
    private static int[] braceOffsets(List<Token> tokens, int first, int last, int start) {
        int count = 0;
        for (int i = first; i < last; i++) {
            int kind = tokens.get(i).kind;
            if (kind == TerminalTokens.TokenNameLBRACE || kind == TerminalTokens.TokenNameRBRACE) count++;
        }
        if (count == 0) return NO_BRACES;
        int[] offsets = new int[count];
        int next = 0;
        for (int i = first; i < last; i++) {
            Token token = tokens.get(i);
            if (token.kind == TerminalTokens.TokenNameLBRACE) offsets[next++] = token.start - start + 1;
            if (token.kind == TerminalTokens.TokenNameRBRACE) offsets[next++] = start - token.start - 1;
        }
        return offsets;
    }

    private static boolean sameBraceSequence(int[] first, int[] second) {
        if (first.length != second.length) return false;
        for (int i = 0; i < first.length; i++)
            if ((first[i] > 0) != (second[i] > 0)) return false;
        return true;
    }

    private StickyLinesModel rebaseDeferredStructure(int start, int end, String inserted) {
        StringBuilder current = new StringBuilder(sourceLength + Math.max(0, inserted.length() - (end - start)));
        int previous = 0;
        for (LineEdit edit : edits) {
            current.append(source, previous, edit.start).append(edit.text);
            previous = edit.end;
        }
        String text = current.append(source, previous, source.length()).replace(start, end, inserted).toString();
        Lexical scanned = scan(text, 0, text.length());
        pairBraces(scanned.tokens);
        return retainScopes(text, lineStarts(text), scanned.tokens, start, end, inserted.length(), scanned.complete);
    }

    private StickyLinesModel rebaseStructure(int start, int end, String inserted) {
        int delta = inserted.length() - (end - start);
        String updated = new StringBuilder(source.length() + delta).append(source, 0, start)
                .append(inserted).append(source, end, source.length()).toString();
        int[] lines = rebaseLines(lineOffsets, start, end, inserted, delta);

        int first = Math.max(0, tokenAtOrAfter(lexicalTokens, start) - 1);
        int after = tokenAtOrAfter(lexicalTokens, end);
        // 包含两侧相邻 token、完整包含该位置的字符串/注释，以及物理行的剩余部分：
        // 拼接标识符或产生 // 时不得让未扫描的代码泄漏到之外。
        // Include both neighboring tokens, an entire containing literal/comment, and the rest of the
        // physical line: joining identifiers or creating // must not leak unscanned code beyond it.
        int scanStart = first < lexicalTokens.size() ? Math.min(start, lexicalTokens.get(first).start) : start;
        int scanEnd = after < lexicalTokens.size() ? lexicalTokens.get(after).end : source.length();
        int newline = source.indexOf('\n', Math.max(end, scanEnd));
        scanEnd = newline < 0 ? source.length() : newline + 1;
        int last = tokenAtOrAfter(lexicalTokens, scanEnd);
        if (last > 0) scanEnd = Math.max(scanEnd, lexicalTokens.get(last - 1).end);
        int newScanEnd = scanEnd + delta;
        Lexical scanned = scan(updated, scanStart, newScanEnd);
        int suffix = scanned.complete ? lexicalTokens.size() - last : 0;
        ArrayList<Token> tokens = new ArrayList<Token>(first + scanned.tokens.size() + suffix);
        for (int i = 0; i < first; i++) tokens.add(copyToken(lexicalTokens.get(i), 0));
        tokens.addAll(scanned.tokens);
        if (scanned.complete)
            for (int i = last; i < lexicalTokens.size(); i++) tokens.add(copyToken(lexicalTokens.get(i), delta));
        pairBraces(tokens);
        boolean complete = scanned.complete
                && (lexicallyComplete || last == lexicalTokens.size() && scanEnd == source.length());
        return retainScopes(updated, lines, tokens, start, end, inserted.length(), complete);
    }

    private StickyLinesModel retainScopes(String updated, int[] lines, List<Token> tokens,
            int start, int end, int insertedLength, boolean complete) {
        ArrayList<Scope> retained = new ArrayList<Scope>();
        ArrayList<Scope> oldParents = new ArrayList<Scope>();
        ArrayList<Scope> newParents = new ArrayList<Scope>();
        for (Scope original : scopes) {
            Scope scope = project(original);
            while (!oldParents.isEmpty() && scope.start >= oldParents.get(oldParents.size() - 1).end) {
                oldParents.remove(oldParents.size() - 1);
                newParents.remove(newParents.size() - 1);
            }
            Scope parent = newParents.isEmpty() ? null : newParents.get(newParents.size() - 1);
            boolean lostParent = !oldParents.isEmpty() && parent == null;
            Scope mapped = lostParent ? null : rebaseScope(scope, updated, tokens, lines, start, end, insertedLength);
            if (mapped != null) {
                int oldBraceIndex = tokenAtOrAfter(lexicalTokens, original.bodyStart);
                int newBraceIndex = tokenAtOrAfter(tokens, mapped.bodyStart);
                Token oldBrace = lexicalTokens.get(oldBraceIndex), newBrace = tokens.get(newBraceIndex);
                int mappedEnclosing = oldBrace.enclosingOpen < 0 ? -1
                        : map(openingOffset(oldBrace.enclosingOpen), start, end, insertedLength, true);
                // 花括号编辑可能把后面的方法拉进前一个方法/控制体。
                // 实际语法归属已变的声明不再保留。
                // A brace edit can pull a following method into a previous method/control body.
                // Do not retain a declaration whose actual syntactic owner has changed.
                if (newBrace.enclosingOpen != mappedEnclosing) mapped = null;
            }
            if (mapped != null && parent != null && (mapped.start < parent.openingEnd || mapped.end > parent.end)) mapped = null;
            if (mapped != null && mapped.kind == Kind.CONSTRUCTOR && parent != null && parent.kind == Kind.TYPE
                    && !mapped.name.equals(parent.name)) mapped = null;
            if (mapped != null) retained.add(mapped);
            oldParents.add(scope);
            newParents.add(mapped);
        }
        return new StickyLinesModel(updated, lines, tokens, retained, complete);
    }

    private static Scope rebaseScope(Scope scope, String source, List<Token> tokens, int[] lines,
            int start, int end, int insertedLength) {
        // 已有的左花括号 token 证明这仍是带体的声明。
        // The existing opening token is the proof that this is still a body-bearing declaration.
        if (overlaps(start, end, scope.bodyStart, scope.openingEnd)
                || (start == end && start > scope.bodyStart && start < scope.openingEnd)) return null;
        int body = map(scope.bodyStart, start, end, insertedLength, true);
        int braceIndex = tokenAtOrAfter(tokens, body);
        if (braceIndex >= tokens.size() || tokens.get(braceIndex).start != body
                || tokens.get(braceIndex).kind != TerminalTokens.TokenNameLBRACE) return null;
        Token brace = tokens.get(braceIndex);
        int first = tokenAtOrAfter(tokens, map(scope.start, start, end, insertedLength, false));
        while (first < tokens.size() && comment(tokens.get(first).kind)) first++;
        if (first > braceIndex || first >= tokens.size()) return null;
        int nameStart = map(scope.nameStart, start, end, insertedLength, false);
        int nameEnd = map(scope.nameEnd, start, end, insertedLength, true);
        int nameIndex = tokenAtOrAfter(tokens, nameStart);
        if (nameIndex >= tokens.size()) return null;
        Token nameToken = tokens.get(nameIndex);
        if (nameToken.start != nameStart || nameToken.end != nameEnd
                || nameToken.kind != TerminalTokens.TokenNameIdentifier) {
            // 一次粘贴可能连同名称一起替换注解/返回类型。映射后的位置
            // 于是落在被替换的前缀上，因此要在该方法头中找出真正的签名 token。
            // A paste can replace annotations/return type together with the name. The mapped point
            // then belongs to the replaced prefix, so find the actual signature token in this header.
            nameIndex = headerName(source, tokens, first, braceIndex, scope);
            if (nameIndex < 0) return null;
            nameToken = tokens.get(nameIndex);
            nameStart = nameToken.start;
            nameEnd = nameToken.end;
        }
        String name = nameToken.text;
        if (scope.kind == Kind.TYPE) {
            if (headerName(source, tokens, first, braceIndex, scope) != nameIndex) return null;
        } else {
            int next = nameIndex + 1;
            while (next < braceIndex && comment(tokens.get(next).kind)) next++;
            boolean compactConstructor = scope.kind == Kind.CONSTRUCTOR && next == braceIndex;
            if (!compactConstructor && (next >= braceIndex || tokens.get(next).kind != TerminalTokens.TokenNameLPAREN)) return null;
            if (scope.kind == Kind.METHOD && nameIndex == first) return null;
        }
        int scopeEnd = brace.closingEnd < 0 ? source.length() : brace.closingEnd;
        return new Scope(scope.kind, name, tokens.get(first).start, nameStart, nameEnd,
                brace.start, brace.end, scopeEnd, lines);
    }

    private static int headerName(String source, List<Token> tokens, int first, int brace, Scope scope) {
        if (scope.kind == Kind.TYPE) {
            int depth = 0;
            for (int i = first; i + 1 < brace; i++) {
                Token token = tokens.get(i);
                if (token.kind == TerminalTokens.TokenNameLPAREN || token.kind == TerminalTokens.TokenNameLBRACKET) depth++;
                else if (token.kind == TerminalTokens.TokenNameRPAREN || token.kind == TerminalTokens.TokenNameRBRACKET) depth--;
                if (depth != 0 || (i > first && tokens.get(i - 1).kind == TerminalTokens.TokenNameDOT)) continue;
                String text = token.text;
                if (!"class".equals(text) && !"interface".equals(text) && !"enum".equals(text) && !"record".equals(text)) continue;
                int next = i + 1;
                while (next < brace && comment(tokens.get(next).kind)) next++;
                if (next < brace && tokens.get(next).kind == TerminalTokens.TokenNameIdentifier) return next;
            }
            return -1;
        }
        int depth = 0;
        for (int i = first; i + 1 < brace; i++) {
            Token token = tokens.get(i);
            if (depth == 0 && token.kind == TerminalTokens.TokenNameAT) {
                int next = i + 1;
                while (next < brace && comment(tokens.get(next).kind)) next++;
                if (next < brace && tokens.get(next).kind == TerminalTokens.TokenNameIdentifier) next++;
                while (next + 1 < brace && tokens.get(next).kind == TerminalTokens.TokenNameDOT
                        && tokens.get(next + 1).kind == TerminalTokens.TokenNameIdentifier) next += 2;
                if (next < brace && tokens.get(next).kind == TerminalTokens.TokenNameLPAREN) {
                    int annotationDepth = 1;
                    next++;
                    while (next < brace && annotationDepth > 0) {
                        if (tokens.get(next).kind == TerminalTokens.TokenNameLPAREN) annotationDepth++;
                        else if (tokens.get(next).kind == TerminalTokens.TokenNameRPAREN) annotationDepth--;
                        next++;
                    }
                }
                i = next - 1;
                continue;
            }
            if (token.kind == TerminalTokens.TokenNameLPAREN) depth++;
            else if (token.kind == TerminalTokens.TokenNameRPAREN) depth--;
            if (depth != 0 || token.kind != TerminalTokens.TokenNameIdentifier) continue;
            int next = i + 1;
            while (next < brace && comment(tokens.get(next).kind)) next++;
            int previous = i - 1;
            while (previous >= first && comment(tokens.get(previous).kind)) previous--;
            if (next < brace && tokens.get(next).kind == TerminalTokens.TokenNameLPAREN
                    && (previous < first || tokens.get(previous).kind != TerminalTokens.TokenNameAT)) return i;
        }
        if (scope.kind == Kind.CONSTRUCTOR)
            for (int i = brace - 1; i >= first; i--)
                if (tokens.get(i).kind == TerminalTokens.TokenNameIdentifier
                        && tokens.get(i).text.equals(scope.name)) return i;
        return -1;
    }

    private static boolean overlaps(int start, int end, int first, int last) { return start < last && end > first; }

    private static int map(int point, int start, int end, int insertedLength, boolean after) {
        if (point < start) return point;
        if (point > end || (point == end && start != end)) return point + insertedLength - (end - start);
        return start + (after ? insertedLength : 0);
    }

    private static Token copyToken(Token token, int delta) {
        // 重建过程中只有左花括号会获得可变的配对数据。
        // Only opening braces acquire mutable pairing data during reconstruction.
        return delta == 0 && token.kind != TerminalTokens.TokenNameLBRACE ? token
                : new Token(token.kind, token.start + delta, token.end + delta, token.text);
    }

    private static int[] rebaseLines(int[] previous, int start, int end, String inserted, int delta) {
        int prefix = lineAt(previous, start) + 1;
        int suffix = lineAt(previous, end) + 1;
        int added = 0;
        for (int i = 0; i < inserted.length(); i++) if (inserted.charAt(i) == '\n') added++;
        int[] result = new int[prefix + added + previous.length - suffix];
        System.arraycopy(previous, 0, result, 0, prefix);
        int to = prefix;
        for (int i = 0; i < inserted.length(); i++)
            if (inserted.charAt(i) == '\n') result[to++] = start + i + 1;
        for (int i = suffix; i < previous.length; i++) result[to++] = previous[i] + delta;
        return result;
    }

    /**
     * O(depth * log(siblings))；滚动时不解析源码，也不做全文档声明扫描。
     * O(depth * log(siblings)); no source parsing or whole-document declaration scan on scrolling.
     */
    public List<Scope> activeAt(int offset) {
        if (offset < 0 || offset >= sourceLength || roots.isEmpty()) return Collections.emptyList();
        int anchor = Math.min(baseOffset(offset), source.length() - 1);
        ArrayList<Scope> active = new ArrayList<Scope>();
        List<Node> level = roots;
        while (!level.isEmpty()) {
            Node node = containing(level, anchor);
            if (node == null) break;
            active.add(project(node.scope));
            level = node.children;
        }
        return Collections.unmodifiableList(active);
    }

    private Node deepestAt(int offset) {
        Node deepest = null;
        List<Node> level = roots;
        while (!level.isEmpty()) {
            Node node = containing(level, offset);
            if (node == null) break;
            deepest = node;
            level = node.children;
        }
        return deepest;
    }

    private static Node containing(List<Node> level, int offset) {
        int low = 0, high = level.size();
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (level.get(mid).scope.start <= offset) low = mid + 1; else high = mid;
        }
        if (low == 0) return null;
        Node node = level.get(low - 1);
        return offset < node.scope.end ? node : null;
    }

    /**
     * 只做语法解析：未绑定的类型不需要类路径，也不会凭空造出声明。
     * Parse syntax only: unresolved types do not require a classpath or fabricate declarations.
     */
    public static StickyLinesModel parse(String source) {
        if (source == null || source.length() == 0 || cancelled()) return EMPTY;
        final String text = source;
        final Lexical scanned = scan(text, 0, text.length());
        final ArrayList<Token> tokens = scanned.tokens;
        pairBraces(tokens);
        if (cancelled()) return EMPTY;
        final int[] lines = lineStarts(text);
        final ArrayList<Scope> declarations = new ArrayList<Scope>();
        CompilationUnitDeclaration unit = EcjDiagnosticsCore.parseAst(text);
        if (unit == null || cancelled()) return EMPTY;
        try {
            unit.traverse(new ASTVisitor() {
                private boolean type(TypeDeclaration type) {
                    if (cancelled()) return false;
                    // 匿名类表达式没有具名类声明头。
                    // Anonymous class expressions have no named class declaration header.
                    if (type.name != null && type.name.length > 0) {
                        int brace = typeBrace(tokens, type.sourceStart, type.declarationSourceEnd);
                        add(Kind.TYPE, new String(type.name), type.declarationSourceStart, type.sourceStart, brace);
                    }
                    return true;
                }
                private boolean method(AbstractMethodDeclaration method, Kind kind) {
                    if (cancelled()) return false;
                    if (!method.isDefaultConstructor() && !method.isClinit() && method.selector != null) {
                        int brace = tokenBefore(tokens, method.bodyStart);
                        if (brace >= 0 && tokens.get(brace).end == method.bodyStart
                                && tokens.get(brace).kind == TerminalTokens.TokenNameLBRACE)
                            add(kind, new String(method.selector), method.declarationSourceStart, method.sourceStart, brace);
                    }
                    return true;
                }
                private void add(Kind kind, String name, int declarationStart, int nameStart, int braceIndex) {
                    if (braceIndex < 0) return;
                    Token brace = tokens.get(braceIndex);
                    int first = tokenAtOrAfter(tokens, Math.max(0, declarationStart));
                    while (first < tokens.size() && comment(tokens.get(first).kind)) first++;
                    if (first >= tokens.size() || first > braceIndex) return;
                    int start = tokens.get(first).start;
                    int end = brace.closingEnd >= 0 ? brace.closingEnd : text.length();
                    int nameIndex = tokenAtOrAfter(tokens, nameStart);
                    int nameEnd = nameIndex < tokens.size() && tokens.get(nameIndex).start == nameStart
                            ? tokens.get(nameIndex).end : nameStart + name.length();
                    if (end > brace.start && start <= brace.start)
                        declarations.add(new Scope(kind, name, start, nameStart, nameEnd,
                                brace.start, brace.end, end, lines));
                }
                @Override public boolean visit(TypeDeclaration type, CompilationUnitScope scope) { return type(type); }
                @Override public boolean visit(TypeDeclaration type, ClassScope scope) { return type(type); }
                @Override public boolean visit(TypeDeclaration type, BlockScope scope) { return type(type); }
                @Override public boolean visit(MethodDeclaration method, ClassScope scope) {
                    // ECJ 的错误恢复可能把非法的 call() { ... } 变成没有返回类型的方法。
                    // ECJ recovery can turn an invalid call() { ... } into a method with no return type.
                    return method.returnType != null && method(method, Kind.METHOD);
                }
                @Override public boolean visit(ConstructorDeclaration method, ClassScope scope) { return method(method, Kind.CONSTRUCTOR); }
            }, (CompilationUnitScope) null);
        } catch (RuntimeException invalidRecoveredTree) {
            return EMPTY;
        }
        return cancelled() ? EMPTY : new StickyLinesModel(text, lines, tokens, declarations, scanned.complete);
    }

    private static boolean cancelled() { return Thread.currentThread().isInterrupted(); }

    private static Lexical scan(String source, int start, int end) {
        Scanner scanner = new Scanner();
        scanner.sourceLevel = ClassFileConstants.JDK21;
        scanner.complianceLevel = ClassFileConstants.JDK21;
        scanner.tokenizeComments = true;
        scanner.setSource(source.substring(start, end).toCharArray());
        ArrayList<Token> result = new ArrayList<Token>();
        while (!cancelled()) {
            int previous = scanner.currentPosition;
            int kind;
            try { kind = scanner.getNextToken(); }
            catch (InvalidInputException invalid) {
                // 字符串/注释内部的扫描失败会让 currentPosition 停在其末尾之前。
                // 继续解析会在未完成或非法的文本中暴露出假花括号/假声明。
                // A scanner failure inside a literal/comment leaves currentPosition before its end.
                // Continuing would expose fake braces/declarations in unfinished or invalid text.
                String problem = invalid.getMessage();
                if (Scanner.UNTERMINATED_TEXT_BLOCK.equals(problem)
                        || Scanner.UNTERMINATED_STRING.equals(problem)
                        || Scanner.UNTERMINATED_COMMENT.equals(problem)
                        || Scanner.INVALID_CHAR_IN_STRING.equals(problem)
                        || Scanner.INVALID_CHARACTER_CONSTANT.equals(problem)
                        || Scanner.INVALID_ESCAPE.equals(problem)
                        || Scanner.INVALID_UNICODE_ESCAPE.equals(problem)) return new Lexical(result, false);
                if (scanner.currentPosition <= previous) return new Lexical(result, false);
                continue;
            }
            if (kind == TerminalTokens.TokenNameEOF) return new Lexical(result, true);
            boolean named = kind == TerminalTokens.TokenNameIdentifier || kind == TerminalTokens.TokenNameclass
                    || kind == TerminalTokens.TokenNameinterface || kind == TerminalTokens.TokenNameenum
                    || kind == TerminalTokens.TokenNameRestrictedIdentifierrecord;
            Token token = new Token(kind, start + scanner.getCurrentTokenStartPosition(), start + scanner.getCurrentTokenEndPosition() + 1,
                    named ? scanner.getCurrentTokenString() : "");
            result.add(token);
        }
        return new Lexical(result, false);
    }

    private static boolean comment(int kind) {
        return kind == TerminalTokens.TokenNameCOMMENT_LINE || kind == TerminalTokens.TokenNameCOMMENT_BLOCK
                || kind == TerminalTokens.TokenNameCOMMENT_JAVADOC;
    }

    private static void pairBraces(List<Token> tokens) {
        ArrayList<Token> braces = new ArrayList<Token>();
        for (Token token : tokens) {
            if (token.kind == TerminalTokens.TokenNameLBRACE) {
                token.closingEnd = -1;
                token.enclosingOpen = braces.isEmpty() ? -1 : braces.get(braces.size() - 1).start;
                braces.add(token);
            } else if (token.kind == TerminalTokens.TokenNameRBRACE && !braces.isEmpty()) {
                braces.remove(braces.size() - 1).closingEnd = token.end;
            }
        }
    }

    private static int typeBrace(List<Token> tokens, int nameStart, int declarationEnd) {
        int depth = 0;
        for (int i = tokenAtOrAfter(tokens, nameStart); i < tokens.size(); i++) {
            Token token = tokens.get(i);
            if (token.start > declarationEnd || cancelled()) break;
            if (token.kind == TerminalTokens.TokenNameLPAREN || token.kind == TerminalTokens.TokenNameLBRACKET) depth++;
            else if (token.kind == TerminalTokens.TokenNameRPAREN || token.kind == TerminalTokens.TokenNameRBRACKET) depth--;
            else if (depth == 0 && token.kind == TerminalTokens.TokenNameLBRACE) return i;
            else if (depth == 0 && token.kind == TerminalTokens.TokenNameSEMICOLON) break;
        }
        return -1;
    }

    private static int tokenAtOrAfter(List<Token> tokens, int offset) {
        int low = 0, high = tokens.size();
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (tokens.get(mid).start < offset) low = mid + 1;
            else high = mid;
        }
        return low;
    }

    private static int tokenBefore(List<Token> tokens, int offset) { return tokenAtOrAfter(tokens, offset) - 1; }

    private static int[] lineStarts(String source) {
        int count = 1;
        for (int i = 0; i < source.length(); i++) if (source.charAt(i) == '\n') count++;
        int[] starts = new int[count];
        int line = 1;
        for (int i = 0; i < source.length(); i++) if (source.charAt(i) == '\n') starts[line++] = i + 1;
        return starts;
    }

    private static int lineAt(int[] starts, int offset) {
        int low = 0, high = starts.length;
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (starts[mid] <= offset) low = mid + 1;
            else high = mid;
        }
        return Math.max(0, low - 1);
    }
}
