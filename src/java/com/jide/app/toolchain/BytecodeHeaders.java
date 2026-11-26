package com.jide.app.toolchain;

public final class BytecodeHeaders {

    /**
     * class 文件魔数 0xCAFEBABE。
     * Class-file magic number 0xCAFEBABE.
     */
    public static final int CLASS_MAGIC = 0xCAFEBABE;
    /**
     * dex 版本字段宽度("035" 三个 ASCII 数字)。
     * Width of the dex version field: three ASCII digits such as "035".
     */
    public static final int DEX_VERSION_DIGITS = 3;

    private BytecodeHeaders() { }

    /**
     * class 文件大版本(major): Java 8 = 52, Java 11 = 55, Java 17 = 61。
     * 不是 class 文件(魔数不符/长度不足)返回 -1。
     * Class-file major version: Java 8 = 52, Java 11 = 55, Java 17 = 61. Returns -1 when
     * the input is not a class file (wrong magic or too short).
     */
    public static int classMajor(byte[] head) {
        if (head == null || head.length < 8) return -1;
        int magic = ((head[0] & 0xFF) << 24) | ((head[1] & 0xFF) << 16)
                | ((head[2] & 0xFF) << 8) | (head[3] & 0xFF);
        if (magic != CLASS_MAGIC) return -1;
        return ((head[6] & 0xFF) << 8) | (head[7] & 0xFF);
    }

    /**
     * 是不是 class 文件。
     * Whether the bytes start a class file.
     */
    public static boolean isClassFile(byte[] head) {
        return classMajor(head) > 0;
    }

    /**
     * dex 版本文本(如 "035"/"039"): 魔数 "dex\n" + 三位版本数字 + NUL。
     * 不是 dex 返回 null。
     * Dex version text such as "035"/"039": the "dex\n" magic, three version digits,
     * then a NUL. Returns null when the input is not a dex file.
     */
    public static String dexVersion(byte[] head) {
        if (head == null || head.length < 8) return null;
        if (head[0] != 'd' || head[1] != 'e' || head[2] != 'x' || head[3] != '\n') return null;
        if (head[7] != 0) return null;   // 版本后必须是 NUL / A NUL must follow the version
        char[] v = new char[DEX_VERSION_DIGITS];
        for (int i = 0; i < DEX_VERSION_DIGITS; i++) {
            char c = (char) (head[4 + i] & 0xFF);
            if (c < '0' || c > '9') return null;
            v[i] = c;
        }
        return new String(v);
    }

    /**
     * 是不是 dex。
     * Whether the bytes start a dex file.
     */
    public static boolean isDex(byte[] head) {
        return dexVersion(head) != null;
    }

    /**
     * 是不是 zip/jar 容器(本地文件头 PK\003\004)。
     * Whether the bytes start a zip/jar container (local file header PK\003\004).
     */
    public static boolean isZip(byte[] head) {
        return head != null && head.length >= 4 && head[0] == 'P' && head[1] == 'K'
                && head[2] == 3 && head[3] == 4;
    }
}
