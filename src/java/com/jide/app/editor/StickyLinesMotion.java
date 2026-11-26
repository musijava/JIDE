package com.jide.app.editor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class StickyLinesMotion {
    public static final int DURATION_MS = 120;

    public interface LineMapper { int map(int oldLine); }

    public static final class Input {
        public final int sourceLine, declarationLine;
        private final boolean geometry;
        private final float headScrollY, tailScrollY;
        public Input(int sourceLine, int declarationLine) {
            this(sourceLine, declarationLine, false, 0, 0);
        }
        private Input(int sourceLine, int declarationLine, boolean geometry, float headScrollY, float tailScrollY) {
            this.sourceLine = sourceLine;
            this.declarationLine = declarationLine;
            this.geometry = geometry;
            this.headScrollY = headScrollY;
            this.tailScrollY = tailScrollY;
        }
    }

    public static final class Row {
        public final int sourceLine, declarationLine, targetIndex;
        public final float y, clipTop, clipBottom;
        public final boolean target;
        private Row(Track track, float slotTop, float lineHeight) {
            sourceLine = track.input.sourceLine;
            declarationLine = track.input.declarationLine;
            targetIndex = track.targetIndex;
            target = track.target;
            y = slotTop - (1f - track.visible) * lineHeight;
            clipTop = slotTop;
            clipBottom = slotTop + track.visible * lineHeight;
        }
        public float visibleHeight() { return clipBottom - clipTop; }
    }

    public static final class Frame {
        public final List<Row> rows;
        public final float top, bottom, targetBottom;
        public final boolean moving;
        private Frame(List<Row> rows, float top, float bottom, float targetBottom, boolean moving) {
            this.rows = Collections.unmodifiableList(rows);
            this.top = top;
            this.bottom = bottom;
            this.targetBottom = targetBottom;
            this.moving = moving;
        }
        public float height() { return bottom - top; }
        /**
         * 正在离场的行保持不透明和被捕获, 但从不作为声明的点击目标。
         * Outgoing rows remain opaque/captured but are never declaration click targets.
         */
        public Row hitAt(float y) {
            for (Row row : rows)
                if (row.target && y >= row.clipTop && y < row.clipBottom) return row;
            return null;
        }
        public boolean covers(float y) { return y >= top && y < bottom; }
    }

    private static final class Track {
        Input input;
        float visible, from, to;
        boolean target;
        int targetIndex = -1;
        Track(Input input, float visible) { this.input = input; this.visible = visible; }
    }

    private ArrayList<Track> tracks = new ArrayList<Track>();
    private ArrayList<Input> targets = new ArrayList<Input>();
    private float top, lineHeight;
    private long startedAt, lastTime;
    private boolean moving, hasTime;
    private boolean hasGeometry;
    private boolean zoomLayout;
    private float previousScrollY;
    private int geometryDirection;
    private double phase, motionDistance, scrollSpeed = Double.NaN;
    private double finishBy = Double.POSITIVE_INFINITY;
    private boolean hasScrollSample, hasPreviousSample;
    private long scrollSampleTime, previousSampleTime;
    private float scrollSampleY, previousSampleY;
    private double speedBeforeBucket = Double.NaN;

    /**
     * 开始一次新手势的采样区间, 不打断已经在播放的动画。
     * Start a new gesture's sampling interval without stopping an already playing animation.
     */
    public void beginScroll(float scrollY, long now) {
        hasScrollSample = true;
        hasPreviousSample = false;
        scrollSampleY = scrollY;
        scrollSampleTime = now;
        speedBeforeBucket = scrollSpeed;
    }

    /**
     * 只在编辑器滚动真正发生变化时调用; 绘制与命中查询从不提供采样。
     * Called only for actual editor scroll changes; drawing/hit queries never supply samples.
     */
    public void observeScroll(float oldY, float scrollY, long now, boolean userScroll) {
        if (oldY == scrollY) return;
        if (zoomLayout && userScroll) {
            advance(now);
            // 真实滚动接管源行交接; 丢弃旧的纯度量片段。
            // Actual scrolling owns source handoffs; discard old metric-only fragments.
            finish();
            moving = false;
            zoomLayout = false;
            hasGeometry = true;
            previousScrollY = oldY;
            geometryDirection = scrollY > oldY ? 1 : -1;
        }
        if (!userScroll) {
            // 变更后的速率从本样本起生效, 不向前追溯。
            // A changed rate applies from this sample onward, never retroactively.
            advance(now);
            // 光标/恢复/缩放跳转不是测得的用户速度, 改用常规回退。
            // Caret/restore/zoom jumps are not a measured user velocity. Use the normal fallback.
            hasScrollSample = hasPreviousSample = false;
            scrollSpeed = Double.NaN;
            return;
        }
        if (!hasScrollSample || oldY != scrollSampleY) {
            // 孤立的首个变化没有测得的时间区间。
            // Isolated first change has no measured time interval.
            beginScroll(scrollY, now);
            return;
        }
        if (now < scrollSampleTime) return;
        advance(now);
        if (now > scrollSampleTime) {
            // 在最终位置结束上一个时间戳桶, 包括同一毫秒内的变化。
            // 它的任何移动都不属于下一个区间。
            // Close the previous timestamp bucket at its final position, including any
            // same-millisecond changes. None of its movement belongs to the next interval.
            previousSampleTime = scrollSampleTime;
            previousSampleY = scrollSampleY;
            hasPreviousSample = true;
            speedBeforeBucket = scrollSpeed;
            scrollSampleTime = now;
        }
        scrollSampleY = scrollY;
        // 这个基准桶没有可度量的时间区间。
        // This baseline bucket has no measurable interval.
        if (!hasPreviousSample) return;
        // 重新计算这个桶的净位移。同一时刻内的往返会恢复本桶之前最近的正速度,
        // 而不保留它的过冲。
        // Recompute this bucket's net displacement. A same-time roundtrip restores the
        // last positive speed from before this bucket rather than retaining its overshoot.
        double speed = Math.abs((double) scrollSampleY - previousSampleY)
                / ((double) scrollSampleTime - previousSampleTime);
        scrollSpeed = speed > 0 ? speed : speedBeforeBucket;
    }

    /**
     * 源行交接是即时的; 作用域尾部的退出/返回播放独立的计时片段。
     * Source-row handoffs are immediate; scope-tail exit/return play independent timed clips.
     */
    public void update(StickyLinesGeometry.Layout layout, long now) {
        if (zoomLayout) { updateForZoom(layout, now); return; }
        if (layout == null) { update(Collections.<Input>emptyList(), 0, 0, now); return; }
        int direction = directionAt(layout.scrollY);
        update(inputs(layout, direction), layout.top, layout.lineHeight, now, true, layout.scrollY);
        geometryDirection = direction;
    }

    /**
     * 字体变化会重新缩放当前的比例, 并对身份变化做动画, 不涉及源行交接。
     * Font changes resize live fractions and animate identity changes without source-row handoffs.
     */
    public void updateForZoom(StickyLinesGeometry.Layout layout, long now) {
        enterZoomLayout(now);
        if (layout == null) {
            update(Collections.<Input>emptyList(), 0, 0, now, false, 0);
        } else {
            update(inputs(layout, 0), layout.top, layout.lineHeight, now, false, layout.scrollY);
        }
        geometryDirection = 0;
    }

    /**
     * 锚定期间只刷新像素度量, 不瞄准中间的滚动位置。
     * During anchoring, refresh pixel metrics without targeting an intermediate scroll position.
     */
    public Frame frameForZoom(float paddingTop, float rowHeight, long now) {
        enterZoomLayout(now);
        update(targets, paddingTop, rowHeight, now, false, previousScrollY);
        return frame(now);
    }

    private void enterZoomLayout(long now) {
        if (zoomLayout) return;
        advance(now);
        zoomLayout = true;
        scrollSpeed = Double.NaN;
        hasScrollSample = hasPreviousSample = false;
        finishBy = Double.POSITIVE_INFINITY;
    }

    /**
     * 不带源码几何的通用运动, 也供自带过渡策略的调用方使用。
     * Generic motion without source geometry, also used by callers supplying their own
     * transition policy.
     */
    public void update(List<Input> input, float paddingTop, float rowHeight, long now) {
        update(input, paddingTop, rowHeight, now, false, 0);
    }

    private void update(List<Input> input, float paddingTop, float rowHeight, long now,
            boolean geometry, float scrollY) {
        long time = advance(now);
        top = Math.max(0, paddingTop);
        if (rowHeight > 0) lineHeight = rowHeight;
        ArrayList<Input> next = validInputs(input);
        if (sameInputs(targets, next)) {
            // 即使显示的声明身份不变, 也刷新精确边界。
            // Refresh exact boundaries even while the displayed declaration identities stay the same.
            for (Track track : tracks) if (track.target) track.input = next.get(track.targetIndex);
            if (geometry) {
                if (applyGeometryPolicy(targets, scrollY) || !hasGeometry) startTimedMotion(time);
            } else if (hasGeometry) startTimedMotion(time);
            hasGeometry = geometry;
            previousScrollY = scrollY;
            if (geometry) tightenDeadline(time, scrollY);
            return; // 重复的滚动/绘制查询从不重启过渡 / Repeated scroll/draw queries never restart a transition.
        }

        ArrayList<Input> oldTargets = targets;
        ArrayList<Track> previous = tracks;
        ArrayList<Track> merged = new ArrayList<Track>();
        int cursor = 0;
        for (int index = 0; index < next.size(); index++) {
            Input wanted = next.get(index);
            int found = find(previous, wanted, cursor);
            if (found >= 0) {
                while (cursor < found) merged.add(previous.get(cursor++));
                merged.add(previous.get(cursor++));
            } else {
                // 新后缀放在离场行之后。新的祖先放在它保留的子项之前。
                // Put a new suffix after outgoing rows. A new ancestor goes before its retained child.
                boolean laterMatch = false;
                for (int later = index + 1; later < next.size(); later++)
                    if (find(previous, next.get(later), cursor) >= 0) { laterMatch = true; break; }
                if (!laterMatch) while (cursor < previous.size()) merged.add(previous.get(cursor++));
                merged.add(new Track(wanted, 0f));
            }
        }
        while (cursor < previous.size()) merged.add(previous.get(cursor++));
        for (Track track : merged) { track.target = false; track.targetIndex = -1; }
        int search = 0;
        for (int index = 0; index < next.size(); index++) {
            int found = find(merged, next.get(index), search);
            Track track = merged.get(found);
            track.input = next.get(index);
            track.target = true;
            track.targetIndex = index;
            search = found + 1;
        }
        tracks = merged;
        targets = next;
        if (geometry) {
            applyGeometryPolicy(oldTargets, scrollY);
        }
        startTimedMotion(time);
        hasGeometry = geometry;
        previousScrollY = scrollY;
        if (geometry) tightenDeadline(time, scrollY);
    }

    private void startTimedMotion(long time) {
        moving = false;
        phase = motionDistance = 0;
        finishBy = Double.POSITIVE_INFINITY;
        for (Track track : tracks) {
            track.from = track.visible;
            track.to = track.target ? 1f : 0f;
            motionDistance += Math.abs(track.to - track.from) * lineHeight;
            if (track.from != track.to) moving = true;
        }
        startedAt = time;
        if (!moving) finish();
    }

    private boolean applyGeometryPolicy(List<Input> oldTargets, float scrollY) {
        boolean changed = false, headEntered = false;
        for (int index = tracks.size() - 1; index >= 0; index--) {
            Track track = tracks.get(index);
            Input input = track.input;
            if (!input.geometry) continue;
            if (track.target) {
                boolean entering = !contains(oldTargets, input);
                // 真实源码文本仍与它的粘性槽位重叠。它的副本必须原地交接,
                // 包括从尾部直接快速反向回到这条自然头行。
                // Real source text still overlaps its sticky slot. Its copy must hand off in place,
                // including a fast reverse from the tail directly back to this natural header row.
                boolean sourceOverlaps = scrollY < input.headScrollY + lineHeight;
                boolean fromTail = hasGeometry && previousScrollY >= input.tailScrollY - lineHeight;
                boolean returnCompleted = scrollY <= input.tailScrollY - lineHeight
                        && (track.to > track.from || (entering && fromTail));
                if (sourceOverlaps || (entering && !fromTail) || returnCompleted) {
                    if (track.visible != 1f || track.from != 1f || track.to != 1f) changed = true;
                    track.visible = track.from = track.to = 1f;
                    if (entering) headEntered = true;
                }
            } else if (scrollY >= input.tailScrollY || scrollY <= input.headScrollY
                    || scrollY < input.tailScrollY - lineHeight) {
                // 自然的声明回来了, 或者布局在没有跨越尾部的情况下改变。
                // The natural declaration came back, or layout changed without a tail crossing.
                tracks.remove(index);
                changed = true;
            }
        }
        if (headEntered) {
            // 真实的下一段头行会立即占用自己的固定槽位。快速切换方法时, 旧的尾部片段既不能把
            // 这个源行副本向下推, 也不能在它上面再加一行。
            // A real next header owns its fixed slot immediately. Old tail fragments cannot push
            // this source-row copy downward or add another row above it during a fast method switch.
            for (int index = tracks.size() - 1; index >= 0; index--)
                if (!tracks.get(index).target) { tracks.remove(index); changed = true; }
        }
        return changed;
    }

    public Frame frame(long now) {
        advance(now);
        ArrayList<Row> rows = new ArrayList<Row>();
        float slotTop = top;
        if (lineHeight > 0) for (Track track : tracks) {
            if (track.visible <= 0f) continue;
            Row row = new Row(track, slotTop, lineHeight);
            // 反复反向可能留下比坐标精度还窄的尾部。保留它们的轨道与截止时间,
            // 但省略没有可表示内部坐标的裁剪。
            // Repeated reversals can leave tails narrower than coordinate precision. Keep their
            // tracks and deadlines, but omit clips without a representable interior coordinate.
            if (row.visibleHeight() <= Math.ulp(slotTop)) continue;
            rows.add(row);
            slotTop = row.clipBottom;
        }
        return new Frame(rows, top, slotTop, top + targets.size() * lineHeight, moving);
    }

    /**
     * 在安全的增量编辑后源位置变化时, 保留进行中的进度。
     * Preserve in-flight progress while source positions change after a safe incremental edit.
     */
    public void remap(LineMapper mapper) {
        if (mapper == null) return;
        ArrayList<Track> mappedTracks = new ArrayList<Track>();
        for (Track track : tracks) {
            Input mapped = mapped(track.input, mapper);
            if (mapped == null) continue;
            track.input = mapped;
            int duplicate = find(mappedTracks, mapped, 0);
            if (duplicate < 0) mappedTracks.add(track);
            else {
                // 删除头行换行符可能把两个旧槽位映射到同一源行。只保留一个活跃目标,
                // 或最可见的离场片段, 避免重复命中。
                // Removing a header newline can map two old slots onto one source row. Retain
                // one live target, or the most visible outgoing fragment, without duplicate hits.
                Track previous = mappedTracks.get(duplicate);
                if ((track.target && !previous.target)
                        || (track.target == previous.target && track.visible > previous.visible))
                    mappedTracks.set(duplicate, track);
            }
        }
        tracks = mappedTracks;
        ArrayList<Input> mappedTargets = new ArrayList<Input>();
        for (Input input : targets) {
            Input mapped = mapped(input, mapper);
            if (mapped != null && !contains(mappedTargets, mapped)) mappedTargets.add(mapped);
        }
        targets = mappedTargets;
        for (Track track : tracks) {
            track.targetIndex = track.target ? indexOf(targets, track.input) : -1;
            if (track.targetIndex < 0) track.target = false;
        }
        if (tracks.isEmpty()) moving = false;
    }

    public void snap(StickyLinesGeometry.Layout layout) {
        if (layout == null) { clear(); return; }
        int direction = directionAt(layout.scrollY);
        snap(inputs(layout, direction), layout.top, layout.lineHeight);
        hasGeometry = true;
        previousScrollY = layout.scrollY;
        geometryDirection = direction;
    }

    /**
     * 用于新缓冲区、语言变化或字体/视口度量变化, 不留下过期的离场文本。
     * Used for a new buffer, language or changed font/viewport metrics, without stale outgoing text.
     */
    public void snap(List<Input> input, float paddingTop, float rowHeight) {
        clear();
        top = Math.max(0, paddingTop);
        lineHeight = Math.max(0, rowHeight);
        targets = validInputs(input);
        for (int index = 0; index < targets.size(); index++) {
            Track track = new Track(targets.get(index), 1f);
            track.target = true;
            track.targetIndex = index;
            tracks.add(track);
        }
    }

    public void clear() {
        tracks.clear(); targets.clear();
        top = 0f; lineHeight = 0f;
        moving = false; hasTime = false; hasGeometry = false; zoomLayout = false;
        previousScrollY = 0;
        geometryDirection = 0;
        startedAt = lastTime = 0L;
        phase = motionDistance = 0;
        finishBy = Double.POSITIVE_INFINITY;
        scrollSpeed = Double.NaN;
        hasScrollSample = hasPreviousSample = false;
        scrollSampleTime = previousSampleTime = 0L;
        scrollSampleY = previousSampleY = 0;
        speedBeforeBucket = Double.NaN;
    }

    private long advance(long now) {
        long time = hasTime ? Math.max(lastTime, now) : now;
        double elapsed = hasTime ? (double) time - lastTime : 0;
        hasTime = true;
        lastTime = time;
        if (!moving) return time;
        if (hasGeometry) {
            // 即使拖动非常缓慢, 也让独立的时钟动画保持轻快。
            // 整叠变化最多耗时 120 ms。预测出的尾部截止时间可以进一步加速它;
            // 几何硬边界总是优先于速度上限。
            // Keep the independent clock animation brisk even during a very slow drag.
            // A full changing stack takes at most 120 ms. A predicted tail deadline can
            // accelerate it further; the geometric hard boundary always wins over a speed cap.
            double speed = scrollSpeed > 0 ? scrollSpeed : 1.5 * lineHeight / DURATION_MS;
            double duration = speed > 0 ? Math.min(DURATION_MS, Math.max(48, 1.5 * motionDistance / speed)) : DURATION_MS;
            if (finishBy < Double.POSITIVE_INFINITY) {
                double remaining = finishBy - (time - elapsed);
                if (remaining <= 0) phase = 1;
                else duration = Math.min(duration, remaining / (1 - phase));
            }
            phase = Math.min(1, phase + elapsed / duration);
        } else phase = Math.max(0, Math.min(1, ((double) time - startedAt) / DURATION_MS));
        float progress = (float) phase;
        // 端点平滑, 不冲过界进入正文或保留的父级槽位。
        // Smooth endpoints without overshoot into the body or the retained parent slots.
        float eased = progress * progress * (3f - 2f * progress);
        for (Track track : tracks) track.visible = track.from + (track.to - track.from) * eased;
        if (progress >= 1f) { moving = false; finish(); }
        return time;
    }

    private void finish() {
        for (int index = tracks.size() - 1; index >= 0; index--) {
            Track track = tracks.get(index);
            if (!track.target) tracks.remove(index);
            else track.visible = track.from = track.to = 1f;
        }
    }

    private int directionAt(float scrollY) {
        if (!hasGeometry || scrollY == previousScrollY) return geometryDirection;
        return scrollY > previousScrollY ? 1 : -1;
    }

    private void tightenDeadline(long now, float scrollY) {
        if (!moving || !hasGeometry || !(scrollSpeed > 0)) return;
        for (Track track : tracks) {
            if (!track.input.geometry || track.from == track.to) continue;
            double distance = track.to < track.from ? (double) track.input.tailScrollY - scrollY
                    : (double) scrollY - track.input.tailScrollY + lineHeight;
            if (distance > 0) finishBy = Math.min(finishBy, now + distance / scrollSpeed);
        }
    }

    private static ArrayList<Input> inputs(StickyLinesGeometry.Layout layout, int direction) {
        ArrayList<Input> input = new ArrayList<Input>();
        for (StickyLinesGeometry.Line line : layout.lines) {
            // 在名义布局丢掉尾部裁剪之前一个源行就开始它。
            // 在停止/重复查询时保持这个目标选择; 反向滚动会让它
            // 通过同一带区返回。真实的源行交接保持即时。
            // Begin the tail clip one source row before the nominal layout drops it.
            // Preserve that target choice on stopped/repeated queries; reversing the scroll
            // brings it back through the same band. Real source-header handoffs stay immediate.
            if (direction > 0 && layout.scrollY >= line.tailScrollY - layout.lineHeight
                    && layout.scrollY >= line.headScrollY + layout.lineHeight) continue;
            input.add(new Input(line.sourceLine, line.declarationLine, true, line.headScrollY, line.tailScrollY));
        }
        return input;
    }

    private static ArrayList<Input> validInputs(List<Input> input) {
        ArrayList<Input> valid = new ArrayList<Input>();
        if (input != null) for (Input line : input)
            if (line != null && line.sourceLine >= 0 && line.declarationLine >= 0
                    && !contains(valid, line)) valid.add(line);
        return valid;
    }

    private static Input mapped(Input input, LineMapper mapper) {
        int source = mapper.map(input.sourceLine), declaration = mapper.map(input.declarationLine);
        return source < 0 || declaration < 0 ? null : new Input(source, declaration);
    }

    private static boolean same(Input first, Input second) {
        return first.sourceLine == second.sourceLine && first.declarationLine == second.declarationLine;
    }
    private static boolean sameInputs(List<Input> first, List<Input> second) {
        if (first.size() != second.size()) return false;
        for (int index = 0; index < first.size(); index++)
            if (!same(first.get(index), second.get(index))) return false;
        return true;
    }
    private static boolean contains(List<Input> input, Input wanted) { return indexOf(input, wanted) >= 0; }
    private static int indexOf(List<Input> input, Input wanted) {
        for (int index = 0; index < input.size(); index++) if (same(input.get(index), wanted)) return index;
        return -1;
    }
    private static int find(List<Track> input, Input wanted, int start) {
        for (int index = start; index < input.size(); index++) if (same(input.get(index).input, wanted)) return index;
        return -1;
    }
}
