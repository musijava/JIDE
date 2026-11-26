package com.jide.app.editor;

public final class ScrollAxisLock {

    /** 尚未定向(两轴都放开) / Not yet oriented (both axes are loose). */
    public static final int UNDECIDED = 0;
    public static final int HORIZONTAL = 1;
    public static final int VERTICAL = 2;

    private ScrollAxisLock() { }

    /**
     * 依据本次手势(从按下点起的累计位移)与本帧位移决定锁定方向。
     * Decides the lock direction from this gesture (the accumulated displacement since
     * the down point) and the displacement of the current frame.
     *
     * @param current       当前已锁定方向(UNDECIDED = 还没定) / currently locked direction (UNDECIDED = not decided yet)
     * @param dx           累计水平位移 / accumulated horizontal displacement
     * @param dy           累计竖直位移 / accumulated vertical displacement
     * @param allowDiagonal 允许斜向滚动 -> 恒不锁定 / allow diagonal scrolling -> never lock
     * @param slopPx        判定阈值(touch slop): 未超过阈值不定向, 避免刚按下就因抖动锁错方向 / touch slop: below it no direction is chosen.
     * @return UNDECIDED / HORIZONTAL / VERTICAL; 已定向后不再改变(整个手势一致) / the axis stays locked for the whole gesture.
     */
    public static int decide(int current, float dx, float dy, boolean allowDiagonal, float slopPx) {
        if (allowDiagonal) return UNDECIDED;
        if (current == HORIZONTAL || current == VERTICAL) return current;
        if (Math.abs(dx) < slopPx && Math.abs(dy) < slopPx) return UNDECIDED;
        // 主导轴: 相等时取竖直(编辑器里竖直滚动是绝对主导意图)
        // Dominant axis: on a tie take vertical (vertical scrolling dominates in the editor).
        return (Math.abs(dx) > Math.abs(dy)) ? HORIZONTAL : VERTICAL;
    }

    /** 该方向下是否应用水平位移 / Whether horizontal displacement is applied in this direction. */
    public static boolean allowX(int lock) { return lock != VERTICAL; }

    /** 该方向下是否应用竖直位移 / Whether vertical displacement is applied in this direction. */
    public static boolean allowY(int lock) { return lock != HORIZONTAL; }
}
