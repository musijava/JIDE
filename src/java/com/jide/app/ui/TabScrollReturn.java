package com.jide.app.ui;

public final class TabScrollReturn {
    public static final long IDLE_MILLIS = 1000L;
    private boolean touching, pending, menuSuspended;
    private long lastMotion, menuGeneration;

    public void touchStarted() { touching = true; }
    public void dragged(long now) { pending = true; lastMotion = now; }
    public void touchEnded(long now) {
        touching = false;
        if (pending) lastMotion = now;
    }
    public void scrolled(long now) { if (pending) lastMotion = now; }
    /**
     * 页签列表可见时会释放先前的触摸/菜单状态, 但保留已定的截止时间。
     * A visible tab list releases any prior touch/menu while retaining a settled deadline.
     */
    public void continueForTabList(long now) {
        if (pending && (touching || menuSuspended)) lastMotion = now;
        touching = false;
        menuSuspended = false;
        menuGeneration++;
    }
    /**
     * 页签菜单会暂停已有的手动回滚, 但不会启动一个新的回滚。
     * A tab menu pauses an existing manual return without arming a new one.
     */
    public long suspendForMenu() {
        touching = false;
        menuSuspended = true;
        return ++menuGeneration;
    }
    public boolean isMenuSuspended() { return menuSuspended; }
    public boolean isMenuSuspended(long token) { return menuSuspended && token == menuGeneration; }
    /**
     * 只有当前的菜单才能在关闭后重新开始完整的空闲间隔。
     * Only the current menu may restart the full idle interval after dismissal.
     */
    public boolean resumeAfterMenu(long token, long now) {
        if (!isMenuSuspended(token)) return false;
        menuSuspended = false;
        if (pending) lastMotion = now;
        return true;
    }
    public long remainingDelay(long now) {
        if (!pending || touching || menuSuspended) return -1L;
        return Math.max(0L, IDLE_MILLIS - Math.max(0L, now - lastMotion));
    }
    public boolean takeReturn(long now) {
        if (remainingDelay(now) != 0L) return false;
        pending = false;
        return true;
    }
    /**
     * 新的选中项、显式居中或离开屏幕会取代手动滚动。
     * New selection, explicit center or leaving the screen supersedes a manual scroll.
     */
    public void cancel() {
        touching = false;
        pending = false;
        menuSuspended = false;
        menuGeneration++;
    }
}
