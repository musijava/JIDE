package com.jide.app.util;

public final class JavaLevel {

    /**
     * 默认级别: 语法按 Java 17 检查
     * Default level: syntax is checked as Java 17.
     */
    public static final int DEFAULT = 17;

    /**
     * 开放的级别(升序)
     * Offered levels, in ascending order.
     */
    public static final int[] ALL = { 8, 11, 17, 21 };

    private JavaLevel() { }

    /**
     * 是否是我们开放的级别
     * Whether this is one of the offered levels.
     */
    public static boolean isSupported(int jdk) {
        for (int i = 0; i < ALL.length; i++) {
            if (ALL[i] == jdk) return true;
        }
        return false;
    }

    /**
     * 规整: 不支持的取值一律回落默认(不抛异常, 配置层不因此打不开)
     * Normalize: an unsupported value falls back to the default without throwing, so the
     * settings screen still opens.
     */
    public static int normalize(int jdk) {
        return isSupported(jdk) ? jdk : DEFAULT;
    }

    /**
     * 界面上的标签(纯数字)
     * Label shown in the UI, as plain digits.
     */
    public static String label(int jdk) {
        return String.valueOf(normalize(jdk));
    }

    /**
     * ECJ 的 source/target 取值(8 要写 `1.8`; 其余写主版本号)
     * Value passed to ECJ as source and target: `1.8` for 8, the major number otherwise.
     */
    public static String level(int jdk) {
        int j = normalize(jdk);
        return (j == 8) ? "1.8" : String.valueOf(j);
    }
}
