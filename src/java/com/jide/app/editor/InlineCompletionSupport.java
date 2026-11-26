package com.jide.app.editor;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.SystemClock;
import android.view.View;
import com.jide.app.inline.InlineCompletionClient;
import com.jide.app.inline.InlineCompletionConfig;
import com.jide.app.inline.InlineCompletionContext;
import com.jide.app.inline.InlineCompletionController;

final class InlineCompletionSupport {
    interface Host {
        View view();
        boolean available();
        boolean eligible();
        long revision();
        int caret();
        int cellColumns(char current, char next);
        void previewChanged();
        default void progressChanged() { previewChanged(); }
        InlineCompletionContext context();
        InlineCompletionAnalysis.Snapshot snapshot();
        boolean matchesSnapshot(InlineCompletionAnalysis.Snapshot snapshot);
        void insert(String text);
        void reject();
        default void diagnostic(String reason) { }
    }

    private final Host host;
    private final Paint ghostPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private InlineCompletionConfig config = InlineCompletionConfig.defaults();
    private InlineCompletionController controller;
    private InlineCompletionAnalysis analysis;
    private InlineCompletionAnalysis.Snapshot snapshot, validatedSnapshot;
    private InlineCompletionClient.Cancellable validation;
    private String checkingText, validatedText;
    private String pendingStreamText, checkingStreamText, checkedStreamText;
    private InlineCompletionClient.Cancellable streamCheck;
    private Runnable nextStreamCheck;
    private InlineCompletionAnalysis.Verdict validatedVerdict;
    private long requestGeneration, validationGeneration, streamGeneration;
    private boolean accepting, finished, requestActive, networkBusy, progressVisible;
    private String text = "";
    private int previewLineCount;
    private String[] measuredLines = new String[0];
    private long revision;
    private int caret;
    private int inputDepth;
    private boolean retainedInput;
    private int fallbackAttempts;

    InlineCompletionSupport(Host host) { this.host = host; }

    void configure(InlineCompletionConfig next) {
        if (next.equals(config)) return;
        cancel();
        config = next;
        if (controller != null) controller.configure(next);
        if (!next.canRequest()) release();
    }

    InlineCompletionConfig config() { return config; }

    void changed() {
        if (retainedInput && matches()) { retainedInput = false; return; }
        cancel();
        if (!config.canRequest() || !host.available() || !host.eligible()) return;
        InlineCompletionContext context = host.context();
        if (controller == null) {
            final View view = host.view();
            controller = new InlineCompletionController(new InlineCompletionClient(),
                    new InlineCompletionController.Scheduler() {
                        public void postDelayed(Runnable task, long delay) { view.postDelayed(task, delay); }
                        public void remove(Runnable task) { view.removeCallbacks(task); }
                        public long now() { return SystemClock.uptimeMillis(); }
                    }, new InlineCompletionController.Listener() {
                        public void onSuggestion(String suggestion, boolean finished) { show(suggestion, finished); }
                        public void onBusy(boolean busy) { networkBusy(busy); }
                        public void onOutcome(String reason) { host.diagnostic("generation:" + reason); }
                    });
            controller.configure(config);
        }
        revision = host.revision();
        caret = host.caret();
        final long expected = requestGeneration;
        controller.changed(context.prefix, context.suffix, caret, callback -> {
            if (expected != requestGeneration || !matches()) return null;
            final InlineCompletionAnalysis.Snapshot captured = host.snapshot();
            if (captured == null || captured.revision != revision || captured.caret != caret
                    || !host.matchesSnapshot(captured)) { cancel(); return null; }
            snapshot = captured;
            return analysis().prepare(captured, (reference, identity) -> {
                if (expected == requestGeneration && snapshot == captured && matches()) {
                    host.diagnostic(reference == null || reference.isEmpty() ? "context:unavailable"
                            : "context:ready,characters=" + reference.length());
                    callback.onReady(reference, identity);
                }
            });
        }, true);
        requestActive = expected == requestGeneration;
    }

    private boolean matches() {
        return host.available() && host.revision() == revision && host.caret() == caret
                && (snapshot == null || host.matchesSnapshot(snapshot));
    }

    private InlineCompletionAnalysis analysis() {
        if (analysis == null) analysis = new InlineCompletionAnalysis(new InlineCompletionAnalysis.Scheduler() {
            public void postDelayed(Runnable task, long delay) { host.view().postDelayed(task, delay); }
            public void remove(Runnable task) { host.view().removeCallbacks(task); }
        });
        return analysis;
    }

    void positionChanged() {
        if (inputDepth == 0 && !matches()) cancel();
    }

    void beginInput() { inputDepth++; }
    boolean inputInProgress() { return inputDepth > 0; }

    void endInput() {
        if (inputDepth <= 0 || --inputDepth != 0) return;
        if (matches()) return;
        if (snapshot == null || text.isEmpty() || !host.available()) { cancel(); return; }
        InlineCompletionAnalysis.Snapshot next = host.snapshot();
        int count = next == null ? 0 : next.caret - caret;
        if (count <= 0 || count > text.length()) { cancel(); return; }
        String typed = text.substring(0, count);
        if (!next.follows(snapshot, typed)) { cancel(); return; }
        boolean completed = finished;
        // 最终响应可能比最后显示的流式片段更长。
        // 本次编辑后重新开始校验时，要保留这份完整响应。
        // The final response may be longer than the last displayed stream segment.
        // Preserve that complete response while restarting validation after this edit.
        String candidate = completed && checkingText != null ? checkingText : text;
        if (!candidate.startsWith(typed)) { cancel(); return; }
        String remaining = candidate.substring(count);
        clearStream(); clearValidation();
        snapshot = next; revision = next.revision; caret = next.caret;
        fallbackAttempts = 0;
        if (completed) {
            publish("");
            if (remaining.isEmpty()) { cancel(); return; }
            show(remaining, true);
        } else {
            publish("");
            if (controller == null || !controller.consume(typed)) { cancel(); return; }
        }
        retainedInput = true;
        host.diagnostic("generation:input_reused");
    }

    boolean hasSuggestion() { return !text.isEmpty(); }

    boolean hasActivePreview() { return hasSuggestion() && matches(); }

    boolean hasProgress() {
        return config.showProgress && requestActive && (networkBusy || checkingText != null || checkingStreamText != null
                || nextStreamCheck != null) && matches();
    }

    private void networkBusy(boolean busy) {
        if (busy && !requestActive) return;
        networkBusy = busy;
        progressChanged();
    }

    private void progressChanged() {
        boolean visible = hasProgress();
        if (progressVisible == visible) return;
        progressVisible = visible;
        host.progressChanged();
        host.view().invalidate();
    }

    private void show(String suggestion, boolean finished) {
        if (accepting) return;
        if (!finished) {
            if (!config.stream || this.finished) return;
            if (snapshot == null || !matches()) { cancel(); return; }
            if (!config.filterContent) {
                publish(suggestion == null ? "" : suggestion);
                return;
            }
            pendingStreamText = suggestion == null ? "" : suggestion;
            if (checkingStreamText == null && nextStreamCheck == null) checkStream();
            return;
        }
        if (suggestion == null || suggestion.isEmpty()) {
            hide();
            return;
        }
        if (snapshot == null || !matches()) { cancel(); return; }
        clearStream();
        this.finished = true;
        if (!config.filterContent) {
            clearValidation();
            publish(suggestion);
            progressChanged();
            return;
        }
        if (validatedSnapshot == snapshot && suggestion.equals(validatedText)) {
            if (validatedVerdict != InlineCompletionAnalysis.Verdict.VALID) discardUnvalidated();
            else publish(suggestion);
            return;
        }
        if (suggestion.equals(checkingText)) return;
        clearValidation();
        final String candidate = suggestion;
        final InlineCompletionAnalysis.Snapshot captured = snapshot;
        final long expected = ++validationGeneration;
        checkingText = candidate;
        progressChanged();
        if (expected != validationGeneration || snapshot != captured || !matches()) return;
        // 最终结果不对外暴露；更早的流式预览不得被接受。
        // Keep the final result private; an earlier stream preview cannot be accepted.
        InlineCompletionClient.Cancellable handle = analysis().validate(captured, candidate, verdict -> {
            if (expected != validationGeneration || snapshot != captured || !candidate.equals(checkingText)) return;
            if (!matches()) { cancel(); return; }
            validation = null; checkingText = null;
            validatedSnapshot = captured; validatedText = candidate;
            validatedVerdict = verdict == null ? InlineCompletionAnalysis.Verdict.UNKNOWN : verdict;
            host.diagnostic("validation:" + validatedVerdict.name());
            if (validatedVerdict != InlineCompletionAnalysis.Verdict.VALID) {
                InlineCompletionContext nearby = InlineCompletionContext.extract(captured.source, captured.caret);
                String retry = InlineCompletionContext.withoutSuffixOverlap(candidate, nearby.suffix);
                if (retry == null || retry.equals(candidate))
                    retry = InlineCompletionContext.completeStatementPrefix(
                            nearby.prefix, candidate);
                if (fallbackAttempts < 2 && retry != null && !retry.isEmpty() && retry.length() < candidate.length()) {
                    fallbackAttempts++;
                    host.diagnostic("validation:retry_boundary");
                    show(retry, true);
                } else discardUnvalidated();
            } else { publish(candidate); progressChanged(); }
        });
        if (expected == validationGeneration && candidate.equals(checkingText)) validation = handle;
        else if (handle != null) handle.cancel();
    }

    private void checkStream() {
        nextStreamCheck = null;
        if (finished || snapshot == null || pendingStreamText == null
                || pendingStreamText.equals(checkedStreamText)) return;
        if (!matches()) { cancel(); return; }
        final String candidate = pendingStreamText;
        if (candidate.isEmpty()) return;
        final InlineCompletionAnalysis.Snapshot captured = snapshot;
        final long expected = ++streamGeneration;
        checkingStreamText = candidate;
        progressChanged();
        InlineCompletionClient.Cancellable handle = analysis().preview(captured, candidate, safeLength -> {
            if (expected != streamGeneration || snapshot != captured || finished
                    || !candidate.equals(checkingStreamText)) return;
            if (!matches()) { cancel(); return; }
            checkingStreamText = null; streamCheck = null; checkedStreamText = candidate;
            if (safeLength < 0) {
                host.diagnostic("preview:declaration_conflict");
                if (controller != null) controller.stop();
                discardUnvalidated();
                return;
            }
            if (safeLength > 0 && safeLength <= candidate.length() && pendingStreamText != null
                    && pendingStreamText.startsWith(candidate) && safeLength > text.length())
                publish(candidate.substring(0, safeLength));
            if (expected != streamGeneration || snapshot != captured || !matches()) return;
            // 合并陆续到达的内容，不对每个 token 都取消进行中的编译工作。
            // Coalesce arrivals without cancelling in-flight compiler work on every token.
            if (!candidate.equals(pendingStreamText)) {
                nextStreamCheck = this::checkStream;
                host.view().postDelayed(nextStreamCheck, 40L);
            }
            progressChanged();
        });
        if (expected == streamGeneration && candidate.equals(checkingStreamText)) streamCheck = handle;
        else if (handle != null) handle.cancel();
    }

    private void clearStream() {
        ++streamGeneration;
        if (nextStreamCheck != null) host.view().removeCallbacks(nextStreamCheck);
        nextStreamCheck = null;
        if (streamCheck != null) streamCheck.cancel();
        streamCheck = null;
        pendingStreamText = checkingStreamText = checkedStreamText = null;
    }

    private void publish(String suggestion) {
        boolean changed = !text.equals(suggestion);
        text = suggestion;
        previewLineCount = InlineCompletionContext.lineCount(text);
        if (changed) {
            measuredLines = new String[0];
            host.previewChanged();
        }
        host.view().invalidate();
    }

    private boolean canAccept() {
        return finished && !text.isEmpty() && snapshot != null && checkingText == null
                && (!config.filterContent || validatedSnapshot == snapshot && text.equals(validatedText)
                && validatedVerdict == InlineCompletionAnalysis.Verdict.VALID);
    }

    private void discardUnvalidated() {
        if (controller != null) controller.rejected();
        hide();
    }

    private static int nextBreak(String value, int start) {
        for (int i = start; i < value.length(); i++)
            if (value.charAt(i) == '\r' || value.charAt(i) == '\n') return i;
        return -1;
    }

    boolean accept() {
        if (!canAccept()) {
            if (!matches()) cancel();
            return false;
        }
        if (text.isEmpty() || snapshot == null || !matches()) { cancel(); return false; }
        if (accepting) return true;
        if (controller != null) controller.stop();
        accepting = true;
        validateCurrent();
        return true;
    }

    /**
     * 可见的流式内容也接管 Tab 键，使未完成的文本不会落到其他编辑动作里。
     * A visible stream owns Tab too, so unfinished text cannot fall through to another edit.
     */
    boolean handleTab() {
        if (!hasActivePreview()) return false;
        accept();
        return true;
    }

    private void validateCurrent() {
        if (snapshot == null || text.isEmpty() || !matches()) { cancel(); return; }
        if (!config.filterContent) {
            if (accepting) insertCandidate(text);
            return;
        }
        if (validatedSnapshot == snapshot && text.equals(validatedText)) {
            if (validatedVerdict == InlineCompletionAnalysis.Verdict.INVALID) rejectInvalid();
            else if (validatedVerdict != InlineCompletionAnalysis.Verdict.VALID) discardUnvalidated();
            else if (accepting) insertCandidate(text);
            return;
        }
        if (text.equals(checkingText)) return;
        final String candidate = text;
        final InlineCompletionAnalysis.Snapshot captured = snapshot;
        final long expected = ++validationGeneration;
        checkingText = candidate;
        progressChanged();
        InlineCompletionClient.Cancellable handle = analysis().validate(captured, candidate, verdict -> {
            if (expected != validationGeneration || snapshot != captured || !candidate.equals(text)) return;
            if (!matches()) { cancel(); return; }
            validation = null; checkingText = null;
            validatedSnapshot = captured; validatedText = candidate;
            validatedVerdict = verdict == null ? InlineCompletionAnalysis.Verdict.UNKNOWN : verdict;
            if (validatedVerdict == InlineCompletionAnalysis.Verdict.INVALID) rejectInvalid();
            else if (validatedVerdict != InlineCompletionAnalysis.Verdict.VALID) discardUnvalidated();
            else if (accepting) insertCandidate(candidate);
            progressChanged();
        });
        if (expected == validationGeneration && candidate.equals(checkingText)) validation = handle;
        else if (handle != null) handle.cancel();
    }

    private void rejectInvalid() {
        if (!accepting) return;
        accepting = false;
        host.reject();
    }

    private void insertCandidate(String candidate) {
        if (!accepting || !canAccept() || !candidate.equals(text) || !matches()) { cancel(); return; }
        if (controller != null) controller.accepted();
        hide();
        host.insert(candidate);
    }

    private void clearValidation() {
        ++validationGeneration;
        if (validation != null) validation.cancel();
        validation = null; checkingText = validatedText = null;
        validatedSnapshot = null; validatedVerdict = null;
    }

    boolean dismiss() {
        boolean present = !text.isEmpty();
        cancel();
        return present;
    }

    void cancel() {
        retainedInput = false; fallbackAttempts = 0;
        ++requestGeneration;
        if (controller != null) controller.cancel();
        hide();
    }

    void release() {
        ++requestGeneration;
        if (analysis != null) analysis.close();
        analysis = null;
        if (controller != null) controller.close();
        controller = null;
        hide();
    }

    private void hide() {
        boolean changed = !text.isEmpty();
        clearStream();
        clearValidation();
        if (analysis != null) analysis.cancel();
        snapshot = null;
        accepting = finished = requestActive = networkBusy = false;
        text = ""; previewLineCount = 0;
        measuredLines = new String[0];
        if (changed) {
            host.previewChanged();
            host.view().invalidate();
        }
        progressChanged();
    }

    /**
     * 编辑器重建可视投影时一次性量出临时行。
     * Measure temporary rows once when the editor rebuilds its visual projection.
     */
    InlinePreviewLayout layout(int anchorRow, int anchorColumn, Paint editorPaint,
            int tabSize, float cellWidth, boolean hasSuffix) {
        return layout(anchorRow, anchorColumn, editorPaint, tabSize, cellWidth, hasSuffix, 0);
    }

    InlinePreviewLayout layout(int anchorRow, int anchorColumn, Paint editorPaint,
            int tabSize, float cellWidth, boolean hasSuffix, int leadingColumns) {
        if ((text.isEmpty() && !hasProgress()) || !matches() || anchorRow < 0 || anchorColumn < 0
                || leadingColumns < 0 || (long) anchorColumn + leadingColumns > Integer.MAX_VALUE
                || tabSize <= 0 || cellWidth <= 0 || Float.isNaN(cellWidth) || Float.isInfinite(cellWidth)) return null;
        int lineCount = Math.max(1, previewLineCount);
        String[] lines = new String[lineCount];
        int[] columns = new int[lineCount];
        int offset = 0;
        try {
            for (int row = 0; row < lineCount; row++) {
                int end = nextBreak(text, offset);
                lines[row] = text.substring(offset, end < 0 ? text.length() : end);
                columns[row] = measureColumns(lines[row], row == 0 ? anchorColumn + leadingColumns : 0, tabSize);
                offset = end < 0 ? text.length() : end + (text.charAt(end) == '\r'
                        && end + 1 < text.length() && text.charAt(end + 1) == '\n' ? 2 : 1);
            }
            InlinePreviewLayout result = new InlinePreviewLayout(anchorRow, anchorColumn, columns,
                    hasSuffix, leadingColumns);
            measuredLines = lines;
            return result;
        } catch (IllegalArgumentException invalidGeometry) {
            return null;
        }
    }

    private void preparePaint(Paint editorPaint, int foreground) {
        ghostPaint.set(editorPaint);
        ghostPaint.setFakeBoldText(false); ghostPaint.setTextSkewX(0);
        ghostPaint.setColor(foreground); ghostPaint.setAlpha(145);
    }

    private int pointColumns(String line, int offset) {
        return host.cellColumns(line.charAt(offset), offset + 1 < line.length() ? line.charAt(offset + 1) : '\0');
    }

    private int measureColumns(String line, int startColumn, int tabSize) {
        long column = startColumn;
        for (int i = 0; i < line.length();) {
            int point = line.codePointAt(i), count = Character.charCount(point);
            column += point == '\t' ? tabSize - column % tabSize : pointColumns(line, i);
            if (column > Integer.MAX_VALUE) throw new IllegalArgumentException("Inline preview column overflow");
            i += count;
        }
        return (int) column - startColumn;
    }

    /**
     * 只绘制半透明的虚影字形；真实源码区段仍由编辑器持有并绘制。
     * Draw only translucent ghost glyphs; the editor retains and draws real source segments.
     */
    void draw(Canvas canvas, Paint editorPaint, InlinePreviewLayout layout, float baseline, float lineHeight,
            float left, float top, float right, float bottom, int foreground, int tabSize, float cellWidth) {
        if (text.isEmpty() || !matches() || layout == null || measuredLines.length != layout.ghostLineCount()
                || lineHeight <= 0 || tabSize <= 0 || cellWidth <= 0) return;
        preparePaint(editorPaint, foreground);
        int saved = canvas.save();
        canvas.clipRect(left, top, right, bottom);
        // 存下的行切片使滚到长预览深处的编辑器只绘制邻近的行。
        // Stored line slices let an editor scrolled deep into a long preview draw only nearby rows.
        int first = Math.max(0, (int) Math.floor((top - baseline) / lineHeight) - 1);
        for (int row = first; row < measuredLines.length; row++) {
            float y = baseline + (layout.ghostRow(row) - layout.anchorRow) * lineHeight;
            if (y - lineHeight > bottom) break;
            drawCells(canvas, measuredLines[row], layout.ghostStartColumn(row), y, tabSize, cellWidth, left, right);
        }
        canvas.restoreToCount(saved);
    }

    private void drawCells(Canvas canvas, String line, int column, float baseline, int tabSize,
            float cellWidth, float left, float right) {
        float x = left + column * cellWidth;
        for (int i = 0; i < line.length() && x < right;) {
            int point = line.codePointAt(i), count = Character.charCount(point);
            if (point == '\t') column += tabSize - column % tabSize;
            else {
                if (x + cellWidth >= left)
                    canvas.drawText(line, i, i + count, x, baseline, ghostPaint);
                column += pointColumns(line, i);
            }
            x = left + column * cellWidth;
            i += count;
        }
    }
}
