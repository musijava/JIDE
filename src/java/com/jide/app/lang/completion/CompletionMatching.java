package com.jide.app.lang.completion;

import org.eclipse.jdt.core.compiler.CharOperation;

public final class CompletionMatching {
    public static final String PREFIX = "prefix", SUBSTRING = "substring", CAMEL = "camel", SMART = "smart";

    private CompletionMatching() { }

    public static String normalize(String mode) {
        return SUBSTRING.equals(mode) || CAMEL.equals(mode) || SMART.equals(mode) ? mode : PREFIX;
    }

    public static boolean matches(String name, String prefix, boolean caseSensitive, String mode) {
        if (name == null || prefix == null) return false;
        if (prefix.isEmpty()) return true;
        char[] query = prefix.toCharArray(), candidate = name.toCharArray();
        if (CharOperation.prefixEquals(query, candidate, caseSensitive)) return true;
        String selected = normalize(mode);
        if (PREFIX.equals(selected)) return false;
        if ((CAMEL.equals(selected) || SMART.equals(selected))
                && CharOperation.camelCaseMatch(query, candidate)) return true;
        if ((SUBSTRING.equals(selected) || SMART.equals(selected))
                && CharOperation.substringMatch(query, candidate)
                && (!caseSensitive || name.contains(prefix))) return true;
        if (!SMART.equals(selected)) return false;
        int[] regions = CharOperation.getSubWordMatchingRegions(prefix, name);
        return regions != null && (!caseSensitive || sameCase(prefix, name, regions));
    }

    private static boolean sameCase(String prefix, String name, int[] regions) {
        int at = 0;
        for (int i = 0; i + 1 < regions.length; i += 2) {
            int start = regions[i], length = regions[i + 1];
            if (start < 0 || length < 0 || start > name.length() - length
                    || at > prefix.length() - length
                    || !name.regionMatches(false, start, prefix, at, length)) return false;
            at += length;
        }
        return at == prefix.length();
    }
}
