package com.jide.app.ui;

public final class DiagnosticPresentationState {
    private int completedErrors, completedWarnings;

    public static final class Counts {
        public final int errors, warnings;
        Counts(int errors, int warnings) { this.errors = errors; this.warnings = warnings; }
    }

    public Counts update(int errors, int warnings, boolean complete,
            boolean showStatus, boolean warningsEnabled) {
        errors = Math.max(0, errors);
        warnings = warningsEnabled ? Math.max(0, warnings) : 0;
        // 关闭警告时同时丢弃旧的警告快照，因此再次开启也不会带回另一套分析配置下的计数。
        // Disabling warnings also discards the old warning snapshot, so enabling them
        // again cannot resurrect counts from a different analysis configuration.
        if (!warningsEnabled) completedWarnings = 0;
        if (complete) {
            completedErrors = errors;
            completedWarnings = warnings;
        }
        return showStatus ? new Counts(errors, warnings)
                : new Counts(completedErrors, completedWarnings);
    }

    public void reset() { completedErrors = completedWarnings = 0; }
}
