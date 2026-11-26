package com.jide.app.inline;

public final class InlineCompletionEvidence {
    public static final String DECLARATIONS = "Declaration restrictions (existing code, never templates):\n";
    public static final String CONFLICTS = "Cursor conflicts (highest priority):\n";
    public static final String OPEN_FILE = "Open-file source evidence (not API proof): ";

    private InlineCompletionEvidence() { }
}
