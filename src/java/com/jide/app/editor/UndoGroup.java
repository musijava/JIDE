package com.jide.app.editor;

public final class UndoGroup {

    // 不参与撤销(内部恢复/程序化重放)
    // Not undoable (internal restore or programmatic replay).
    public static final int NONE = 0;
    public static final int TYPING = 1;   // 输入字符 / Typed characters.
    public static final int DELETING = 2; // 删除字符/选区 / Deleted characters or a selection.
    // 粘贴/补全/回车/缩进重排等独立命令
    // Standalone commands such as paste, completion, newline and indent reflow.
    public static final int OTHER = 3;

    private UndoGroup() { }

    /**
     * 本次编辑之前是否应压入新快照(即当前编辑是否与上一次合并)
     * Whether a new snapshot should be pushed before this edit (that is, whether this edit
     * coalesces with the previous one).
     */
    public static boolean shouldPush(int lastKind, long lastTime, int kind, long now,
            long coalesceMs) {
        if (kind == NONE) return false;
        if (lastKind == NONE) return true;
        if (kind == OTHER || lastKind == OTHER) return true;
        if (kind != lastKind) return true;
        return now - lastTime > coalesceMs;
    }
}
