package com.jide.app.project;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class JavaSourceTemplate {
    public enum Kind { CLASS, INTERFACE, RECORD, ENUM, ANNOTATION, EXCEPTION }

    private static final Set<String> KEYWORDS = new HashSet<String>(Arrays.asList(
            "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class",
            "const", "continue", "default", "do", "double", "else", "enum", "extends", "final",
            "finally", "float", "for", "goto", "if", "implements", "import", "instanceof", "int",
            "interface", "long", "native", "new", "package", "private", "protected", "public",
            "return", "short", "static", "strictfp", "super", "switch", "synchronized", "this",
            "throw", "throws", "transient", "try", "void", "volatile", "while", "true", "false",
            "null", "_"));

    private JavaSourceTemplate() { }

    public static boolean isIdentifier(String name) {
        if (name == null || name.length() == 0 || KEYWORDS.contains(name)) return false;
        for (int index = 0; index < name.length();) {
            int cp = name.codePointAt(index);
            if (Character.isIdentifierIgnorable(cp)
                    || !(index == 0 ? Character.isJavaIdentifierStart(cp) : Character.isJavaIdentifierPart(cp)))
                return false;
            index += Character.charCount(cp);
        }
        return true;
    }

    public static boolean isTypeName(String name, int sourceLevel) {
        if (!isIdentifier(name)) return false;
        return !(sourceLevel >= 10 && "var".equals(name))
                && !(sourceLevel >= 14 && "yield".equals(name))
                && !(sourceLevel >= 16 && "record".equals(name))
                && !(sourceLevel >= 17 && ("sealed".equals(name) || "permits".equals(name)));
    }

    public static boolean supports(Kind kind, int sourceLevel) {
        return kind != null && (kind != Kind.RECORD || sourceLevel >= 16);
    }

    /**
     * 源码根本身或根外目录使用默认包；根下每个目录必须是合法包名段。
     * The source root itself and directories outside it use the default package; each directory
     * under the root must be a valid package segment.
     */
    public static String packageName(String sourceRoot, String directory) {
        String root = normalize(sourceRoot), dir = normalize(directory);
        if (root == null || dir == null || dir.equals(root)) return "";
        String prefix = root.endsWith("/") ? root : root + "/";
        if (!dir.startsWith(prefix)) return "";
        String relative = dir.substring(prefix.length());
        StringBuilder result = new StringBuilder();
        for (String part : relative.split("/")) {
            if (!isIdentifier(part)) throw new IllegalArgumentException("Invalid package directory: " + part);
            if (result.length() > 0) result.append('.');
            result.append(part);
        }
        return result.toString();
    }

    public static String render(String packageName, String name, Kind kind, boolean main,
            String indent, int sourceLevel) {
        if (!isTypeName(name, sourceLevel)) throw new IllegalArgumentException("Invalid Java type name");
        if (!supports(kind, sourceLevel)) throw new IllegalArgumentException("Record requires Java 16 or newer");
        if (main && kind != Kind.CLASS) throw new IllegalArgumentException("Main is available for classes only");
        String pkg = packageName == null ? "" : packageName;
        if (pkg.length() > 0) {
            for (String part : pkg.split("\\.", -1))
                if (!isIdentifier(part)) throw new IllegalArgumentException("Invalid package name");
        }
        String unit = indent == null || indent.length() == 0 ? "    " : indent;
        for (int i = 0; i < unit.length(); i++)
            if (unit.charAt(i) != ' ' && unit.charAt(i) != '\t')
                throw new IllegalArgumentException("Invalid indentation");
        StringBuilder source = new StringBuilder();
        if (pkg.length() > 0) source.append("package ").append(pkg).append(";\n\n");
        source.append("public ");
        switch (kind) {
            case INTERFACE: source.append("interface ").append(name); break;
            case RECORD: source.append("record ").append(name).append("()"); break;
            case ENUM: source.append("enum ").append(name); break;
            case ANNOTATION: source.append("@interface ").append(name); break;
            case EXCEPTION: source.append("class ").append(name).append(" extends java.lang.Exception"); break;
            default: source.append("class ").append(name); break;
        }
        source.append(" {\n");
        if (main) source.append(unit).append("public static void main(java.lang.String[] args) {\n")
                .append(unit).append(unit).append('\n').append(unit).append("}\n");
        source.append("}\n");
        return source.toString();
    }

    private static String normalize(String path) {
        if (path == null || path.length() == 0 || path.indexOf('\0') >= 0) return null;
        String value = path.replace('\\', '/');
        String head = value.startsWith("/") ? "/" : "";
        List<String> parts = new ArrayList<String>();
        for (String part : value.split("/")) {
            if (part.length() == 0 || ".".equals(part)) continue;
            if ("..".equals(part) && !parts.isEmpty() && !"..".equals(parts.get(parts.size() - 1)))
                parts.remove(parts.size() - 1);
            else if (!"..".equals(part) || head.length() == 0) parts.add(part);
        }
        StringBuilder result = new StringBuilder(head);
        for (String part : parts) {
            if (result.length() > 0 && result.charAt(result.length() - 1) != '/') result.append('/');
            result.append(part);
        }
        return result.toString();
    }
}
