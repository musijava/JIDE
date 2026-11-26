package com.jide.app.ui;

public final class ConsolePreparation {
    private final Runnable cancelAction;
    private boolean active;
    public ConsolePreparation(Runnable cancelAction) { this.cancelAction = cancelAction; }
    public void begin() { active = true; }
    public boolean acceptsProgress() { return active; }
    public void complete() { active = false; }
    public void cancel() {
        if (!active) return;
        active = false;
        cancelAction.run();
    }
}
