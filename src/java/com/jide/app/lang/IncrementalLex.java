package com.jide.app.lang;

public final class IncrementalLex {

    public interface LineScan {
        boolean endsInBlockComment(int line, boolean startsInBlockComment);
    }

    public interface StateScan {
        int endState(int line, int startState);
    }

    private IncrementalLex() { }

    /**
     * 传播块注释状态并返回需要失效的高亮区间右端(左端即 firstLine)。
     * 返回 invalidateEnd 后，只应失效 [firstLine, invalidateEnd) 的 token。
     * Propagates block-comment state and returns the right end to invalidate (left is firstLine).
     * After it returns invalidateEnd, invalidate only the tokens in [firstLine, invalidateEnd).
     */
    public static int propagate(byte[] state, int lineCount, int firstLine, int spanLines,
            LineScan scan) {
        if (state == null || scan == null) return firstLine;
        if (firstLine < 0) firstLine = 0;
        if (firstLine >= lineCount) return firstLine;
        byte carry = state[firstLine];
        int spanEnd = Math.min(firstLine + Math.max(0, spanLines), lineCount);
        int i = firstLine;
        // 第一遍: 被替换区间内容已变, 强制重算; 区间内部写进入状态, 边界留给第二遍比较
        // Pass 1: recompute the changed span, write entry state, leave the boundary to pass 2.
        for (; i < spanEnd; i++) {
            byte end = scan.endsInBlockComment(i, carry != 0) ? (byte) 1 : 0;
            carry = end;
            if (i + 1 < spanEnd) state[i + 1] = end;
        }
        int invalidateEnd = i;
        // 第二遍: 与旧进入状态比较, 不同才继续传播, 相同即收敛
        // Pass 2: compare with the old entry state; propagate while it differs, stop when equal.
        for (; i < lineCount; i++) {
            if (state[i] != carry) {
                state[i] = carry;
                carry = scan.endsInBlockComment(i, carry != 0) ? (byte) 1 : 0;
                invalidateEnd = i + 1;
            } else {
                break;
            }
        }
        return invalidateEnd;
    }

    /**
     * 同样的增量收敛规则，保留完整的词法携带状态。
     * Same incremental convergence rule, retaining the full lexical carry state.
     */
    public static int propagateStates(byte[] state, int lineCount, int firstLine, int spanLines,
            StateScan scan) {
        if (state == null || scan == null) return firstLine;
        if (firstLine < 0) firstLine = 0;
        lineCount = Math.min(lineCount, state.length);
        if (firstLine >= lineCount) return firstLine;
        byte carry = state[firstLine];
        int spanEnd = firstLine + Math.min(Math.max(0, spanLines), lineCount - firstLine);
        int i = firstLine;
        for (; i < spanEnd; i++) {
            carry = (byte) scan.endState(i, carry);
            if (i + 1 < spanEnd) state[i + 1] = carry;
        }
        int invalidateEnd = i;
        for (; i < lineCount; i++) {
            if (state[i] == carry) break;
            state[i] = carry;
            carry = (byte) scan.endState(i, carry);
            invalidateEnd = i + 1;
        }
        return invalidateEnd;
    }

    /**
     * 行索引随编辑平移：返回新行号，-1 表示该行已被删除。
     * Line indexes shift with edits; returns the new line, or -1 when the line is deleted.
     */
    public static int remapLine(int line, int start, int removeCount, int insertCount) {
        if (line < start) return line;
        if (line < start + removeCount) return -1;
        return line + insertCount - removeCount;
    }
}
