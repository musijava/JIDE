package com.jide.app.project;

public final class ProjectNameRules {
    private ProjectNameRules() { }

    /**
     * 在裁剪之前校验原始文本，使边缘的控制字符不会消失。
     * Validate the original text before trimming so edge control characters cannot disappear.
     */
    public static boolean isValid(String name) {
        if (name == null || hasInvalidCharacters(name)) return false;
        String trimmed = name.trim();
        return !trimmed.isEmpty() && trimmed.charAt(0) != '.';
    }

    /**
     * 该字符检查也用于输入暂时为空或只含空格的时刻。
     * Character check also used while an input is temporarily empty or contains only spaces.
     */
    public static boolean hasInvalidCharacters(CharSequence name) {
        if (name == null) return false;
        for (int index = 0; index < name.length(); index++) {
            char value = name.charAt(index);
            if (Character.isISOControl(value) || "/\\:*?\"<>|".indexOf(value) >= 0) return true;
        }
        return false;
    }
}
