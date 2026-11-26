package com.jide.app.lang;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import com.jide.app.editor.CodeEditorView;

public final class LanguageSpec {

    public final String name;
    // 行注释前缀, 如 "//" "#" "--"; 无则 null
    // Line comment prefix such as "//", "#" or "--"; null if none.
    public final String lineComment;
    // 块注释起始, 如 "/*"; 无则 null
    // Block comment opener such as "/*"; null if none.
    public final String blockOpen;
    // 块注释结束, 如 "*/"; 无则 null
    // Block comment closer such as "*/"; null if none.
    public final String blockClose;
    // 文档注释起始, 如 "/**"; 无则 null
    // Doc comment opener such as "/**"; null if none.
    public final String docComment;
    // 注解前缀, 如 "@"; 无则 null
    // Annotation prefix such as "@"; null if none.
    public final String annotationPrefix;
    // 是否识别 'x' 字符字面量
    // Whether to recognize 'x' character literals.
    public final boolean charLiteral;
    public final Set<String> keywords;

    public LanguageSpec(String name, String lineComment, String blockOpen, String blockClose,
            String docComment, String annotationPrefix, boolean charLiteral, Set<String> keywords) {
        this.name = name;
        // 空串一律视为无(便于 JSON 里用 "" 关闭某项)
        // An empty string means none, so JSON can disable a field with "".
        this.lineComment = emptyToNull(lineComment);
        this.blockOpen = emptyToNull(blockOpen);
        this.blockClose = emptyToNull(blockClose);
        this.docComment = emptyToNull(docComment);
        this.annotationPrefix = emptyToNull(annotationPrefix);
        this.charLiteral = charLiteral;
        this.keywords = keywords;
    }

    /**
     * 工厂查询会新建对象；刷新视图前先比较规则值。
     * Factory lookups create new objects; compare rule values before refreshing a view.
     */
    public boolean sameRules(LanguageSpec other) {
        return other != null
                && java.util.Objects.equals(name, other.name)
                && java.util.Objects.equals(lineComment, other.lineComment)
                && java.util.Objects.equals(blockOpen, other.blockOpen)
                && java.util.Objects.equals(blockClose, other.blockClose)
                && java.util.Objects.equals(docComment, other.docComment)
                && java.util.Objects.equals(annotationPrefix, other.annotationPrefix)
                && charLiteral == other.charLiteral
                && java.util.Objects.equals(keywords, other.keywords);
    }

    private static String emptyToNull(String s) {
        return (s == null || s.length() == 0) ? null : s;
    }

    /**
     * 复制并覆盖指定字段(null 表示保持原值)。
     * Copy and override the given fields (null keeps the current value).
     */
    public LanguageSpec copyWith(String lineComment, String blockOpen, String blockClose,
            String docComment, String annotationPrefix, Boolean charLiteral, Set<String> keywords) {
        return new LanguageSpec(name,
                lineComment != null ? lineComment : this.lineComment,
                blockOpen != null ? blockOpen : this.blockOpen,
                blockClose != null ? blockClose : this.blockClose,
                docComment != null ? docComment : this.docComment,
                annotationPrefix != null ? annotationPrefix : this.annotationPrefix,
                charLiteral != null ? charLiteral.booleanValue() : this.charLiteral,
                keywords != null ? keywords : this.keywords);
    }

    private static Set<String> set(String... ks) {
        HashSet<String> s = new HashSet<String>();
        for (String k : ks) s.add(k);
        return s;
    }

    public static LanguageSpec java() {
        return new LanguageSpec("Java", "//", "/*", "*/", "/**", "@", true, set(
            "abstract","assert","boolean","break","byte","case","catch","char","class","const",
            "continue","default","do","double","else","enum","extends","final","finally","float",
            "for","goto","if","implements","import","instanceof","int","interface","long","native",
            "new","package","private","protected","public","return","short","static","strictfp",
            "super","switch","synchronized","this","throw","throws","transient","try","void",
            "volatile","while","true","false","null","var","record","sealed","permits","yield"));
    }

    public static LanguageSpec cpp() {
        return new LanguageSpec("C/C++", "//", "/*", "*/", "/**", null, true, set(
            "auto","break","case","char","const","continue","default","do","double","else","enum",
            "extern","float","for","goto","if","inline","int","long","register","restrict","return",
            "short","signed","sizeof","static","struct","switch","typedef","union","unsigned","void",
            "volatile","while","bool","class","namespace","new","private","protected","public",
            "template","this","throw","try","catch","virtual","using","delete","operator","friend",
            "constexpr","nullptr","true","false"));
    }

    public static LanguageSpec python() {
        return new LanguageSpec("Python", "#", null, null, null, null, false, set(
            "False","None","True","and","as","assert","async","await","break","class","continue",
            "def","del","elif","else","except","finally","for","from","global","if","import","in",
            "is","lambda","nonlocal","not","or","pass","raise","return","try","while","with","yield"));
    }

    public static LanguageSpec javascript() {
        return new LanguageSpec("JavaScript", "//", "/*", "*/", "/**", null, true, set(
            "var","let","const","function","return","if","else","for","while","do","break","continue",
            "switch","case","default","new","typeof","instanceof","in","of","class","extends","super",
            "this","null","undefined","true","false","try","catch","finally","throw","import","export",
            "from","async","await","delete","void","yield","static","get","set"));
    }

    public static LanguageSpec json() {
        return new LanguageSpec("JSON", null, null, null, null, null, false, set("true","false","null"));
    }

    public static LanguageSpec sql() {
        return new LanguageSpec("SQL", "--", "/*", "*/", null, null, true,
                com.jide.app.database.DatabaseSqlLanguage.keywords());
    }

    public static LanguageSpec plain() {
        return new LanguageSpec("纯文本", null, null, null, null, null, false,
                Collections.<String>emptySet());
    }

    /**
     * 按名字取内置语言, 未知返回 null。
     * Look up a built-in language by name; null when unknown.
     */
    public static LanguageSpec byName(String name) {
        if (name == null) return null;
        if ("java".equalsIgnoreCase(name)) return java();
        if ("cpp".equalsIgnoreCase(name) || "c++".equalsIgnoreCase(name)
                || "c".equalsIgnoreCase(name)) return cpp();
        if ("python".equalsIgnoreCase(name) || "py".equalsIgnoreCase(name)) return python();
        if ("javascript".equalsIgnoreCase(name) || "js".equalsIgnoreCase(name)) return javascript();
        if ("json".equalsIgnoreCase(name)) return json();
        if ("sql".equalsIgnoreCase(name) || "mysql".equalsIgnoreCase(name) || "mariadb".equalsIgnoreCase(name)) return sql();
        if ("plain".equalsIgnoreCase(name) || "text".equalsIgnoreCase(name)) return plain();
        return null;
    }
}
