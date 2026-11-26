package com.jide.app.toolchain;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

public final class ProgramVmOptions {
    private static final int MAX_CHARS = 16 * 1024;
    private static final Pattern HEAP_SIZE = Pattern.compile("[0-9]+[kKmMgGtT]?");

    private ProgramVmOptions() { }

    /**
     * 拆分参数时不经过 shell，也不展开变量。
     * Split arguments without invoking a shell or expanding variables.
     */
    private static List<String> arguments(String text) {
        List<String> args = new ArrayList<>();
        if (text == null || text.isEmpty()) return args;
        if (text.length() > MAX_CHARS)
            throw new IllegalArgumentException("运行参数最多可以输入 16384 个字符。");
        StringBuilder token = new StringBuilder();
        char quote = 0;
        boolean started = false;
        for (int index = 0; index < text.length(); index++) {
            char c = text.charAt(index);
            if (c == 0) throw new IllegalArgumentException("运行参数含有无效字符。");
            if (c == '\\' && quote != '\'' && index + 1 < text.length()) {
                char next = text.charAt(index + 1);
                if (next == '\\' || next == '"' || (quote == 0 && (next == '\'' || Character.isWhitespace(next)))) {
                    token.append(next);
                    index++;
                    started = true;
                    continue;
                }
            }
            if (quote != 0 && c == quote) quote = 0;
            else if (quote == 0 && (c == '"' || c == '\'')) quote = c;
            else if (quote == 0 && Character.isWhitespace(c)) {
                if (started) args.add(token.toString());
                token.setLength(0);
                started = false;
                continue;
            } else token.append(c);
            started = true;
        }
        if (quote != 0) throw new IllegalArgumentException("运行参数中的引号未闭合。");
        if (started) args.add(token.toString());
        return args;
    }

    private static int propertySeparator(String token) {
        int equals = token.indexOf('=', 2);
        if (token.length() == 2 || equals == 2)
            throw new IllegalArgumentException("请在 -D 后填写系统属性名，例如 -Dapp.profile=dev。");
        return equals;
    }

    public static Map<String, String> parse(String text) {
        Map<String, String> properties = new LinkedHashMap<>();
        for (String token : arguments(text)) {
            if (!token.startsWith("-D"))
                throw new IllegalArgumentException("应用内运行支持 -D 系统属性。请打包项目并用 OpenJDK 启动 JAR，以使用 -Xmx、--add-opens 等选项。");
            int equals = propertySeparator(token);
            String key = token.substring(2, equals < 0 ? token.length() : equals);
            properties.put(key, equals < 0 ? "" : token.substring(equals + 1));
        }
        return properties;
    }

    /**
     * 为外部启动器保留顺序和重复项，包括两个参数的 --add-opens。
     * Keep order and duplicates for the external launcher, including two-argument --add-opens.
     */
    public static List<String> parseForJdk(String text) {
        List<String> args = arguments(text);
        for (int i = 0; i < args.size(); i++) {
            String token = args.get(i);
            if (token.startsWith("-D")) {
                propertySeparator(token);
            } else if (token.startsWith("-Xmx") || token.startsWith("-Xms")) {
                if (!HEAP_SIZE.matcher(token.substring(4)).matches())
                    throw new IllegalArgumentException("请填写堆大小，例如 -Xmx256m 或 -Xms64m。");
            } else if (token.equals("--add-opens") || token.startsWith("--add-opens=")) {
                String value;
                if (token.equals("--add-opens")) {
                    i++;
                    value = i < args.size() ? args.get(i) : "";
                } else value = token.substring("--add-opens=".length());
                if (!validOpens(value))
                    throw new IllegalArgumentException("请按 --add-opens=模块/包=目标模块 填写，例如 --add-opens=java.base/java.lang=ALL-UNNAMED。");
            } else {
                throw new IllegalArgumentException("可配置的启动选项为 -D、-Xms、-Xmx 和 --add-opens。");
            }
        }
        return args;
    }

    private static boolean validOpens(String value) {
        int slash = value.indexOf('/');
        int equals = value.indexOf('=');
        if (slash < 1 || equals <= slash + 1 || !qualifiedName(value.substring(0, slash))
                || !qualifiedName(value.substring(slash + 1, equals))) return false;
        for (String target : value.substring(equals + 1).split(",", -1)) {
            if (!target.equals("ALL-UNNAMED") && !qualifiedName(target)) return false;
        }
        return true;
    }

    private static boolean qualifiedName(String text) {
        boolean start = true;
        for (int i = 0; i < text.length();) {
            int c = text.codePointAt(i);
            i += Character.charCount(c);
            if (c == '.' && !start) start = true;
            else if (start ? Character.isJavaIdentifierStart(c) : Character.isJavaIdentifierPart(c)) start = false;
            else return false;
        }
        return !start;
    }

    /**
     * 用于实际 JAR 的 POSIX shell 命令。每个可配置参数都是一个字面词。
     * A POSIX shell command for the real JAR. Every configurable argument is one literal word.
     */
    public static String jarCommand(String options, File jar) {
        StringBuilder command = new StringBuilder("java");
        for (String arg : parseForJdk(options)) appendShellWord(command, arg);
        command.append(" -jar");
        appendShellWord(command, jar.getAbsolutePath());
        return command.toString();
    }

    private static void appendShellWord(StringBuilder command, String word) {
        command.append(" '").append(word.replace("'", "'\\''")).append('\'');
    }

    /**
     * 只在一次性运行器里调用，此时尚未加载任何项目类。
     * Called only in the one-use runner, before any project class is loaded.
     */
    static void apply(String text) {
        for (Map.Entry<String, String> property : parse(text).entrySet()) {
            String key = property.getKey();
            String value = property.getValue();
            System.setProperty(key, value);
            if (!value.equals(System.getProperty(key)))
                throw new IllegalStateException("Android 运行器限制了所配置的系统属性。");
        }
    }
}
