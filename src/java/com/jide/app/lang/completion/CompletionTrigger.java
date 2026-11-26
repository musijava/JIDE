package com.jide.app.lang.completion;

import java.util.ArrayList;
import java.util.List;
import com.jide.app.lang.JavaLexer;

public final class CompletionTrigger {

    private CompletionTrigger() { }

    private static final String[] TYPE_KEYWORDS = { "boolean", "byte", "short", "int", "long",
        "char", "float", "double", "void" };
    private static final String[] DECL_KEYWORDS = { "class", "interface", "enum" };

    /**
     * 光标（行内列 col）处是否在声明名字位置。
     * 形态要求：正在输入的标识符紧贴光标（`tok.end == col`），且它前面那个 token 是
     * 基本类型 / 类型名（标识符）/ `]`（数组）/ `>`（泛型），或者整行以 import/package/class… 开头。
     * Whether the caret at column `col` sits at a declaration name.
     * Shape requirement: the identifier being typed ends at the caret (`tok.end == col`) and the token
     * before it is a primitive type, a type name (identifier), `]` (array) or `>` (generics), or the
     * line starts with import/package/class.
     */
    public static boolean isDeclarationNameAt(CharSequence line, int col) {
        if (line == null) return false;
        String text = line.toString();
        List<JavaLexer.Token> toks = new ArrayList<JavaLexer.Token>();
        for (JavaLexer.Token t : JavaLexer.tokenize(text)) {
            if (t.kind == JavaLexer.T_COMMENT || t.kind == JavaLexer.T_EOF) continue;
            if (t.end > col) break;
            toks.add(t);
        }
        if (toks.size() < 2) return false;
        JavaLexer.Token name = toks.get(toks.size() - 1);
        // 不是在输入标识符。
        // Not typing an identifier.
        if (name.kind != JavaLexer.T_IDENT || name.end != col) return false;
        JavaLexer.Token prev = toks.get(toks.size() - 2);
        String prevText = text.substring(prev.start, prev.end);

        // 注意：import / package 位置不在这里抑制 —— 那里有真正的补全
        // （ImportCompletion 从类路径索引枚举包名/类名），应当自动弹窗。
        // Note: import / package positions are not suppressed here, because real completion exists
        // there (ImportCompletion enumerates package and class names from the classpath index) and
        // should pop up automatically.
        if (prev.kind == JavaLexer.T_KEYWORD) {
            for (String k : TYPE_KEYWORDS) if (k.equals(prevText)) return true;
            for (String k : DECL_KEYWORDS) if (k.equals(prevText)) return true;
            return false;
        }
        if (prev.kind == JavaLexer.T_IDENT) return true;         // `类型名` / `Type name`
        if (prev.kind == JavaLexer.T_OP) {
            // 类型数组或泛型类型之后的名称，如 `Type[] name` / `List<String> name`。
            // The name after an array or generic type, such as `Type[] name` / `List<String> name`.
            return "]".equals(prevText) || ">".equals(prevText) || ">>".equals(prevText);
        }
        return false;
    }
}
