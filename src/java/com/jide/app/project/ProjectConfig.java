package com.jide.app.project;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;
import com.jide.app.util.JavaLevel;
import com.jide.app.util.MiniJson;

public final class ProjectConfig {

    /**
     * 配置文件名(项目根目录下)。
     * Configuration file name, inside the project root.
     */
    public static final String FILE_NAME = "jide.json";
    /**
     * 默认源码目录名。
     * Default source directory name.
     */
    public static final String DEFAULT_SRC = "src";
    /**
     * 默认依赖目录名(放 jar)。
     * Default library directory name, holding jars.
     */
    public static final String DEFAULT_LIB = "lib";

    /**
     * 源码目录: 相对项目根, 或绝对路径。
     * Source directory as a path relative to the project root, or absolute.
     */
    public final String src;
    /**
     * 依赖目录: 相对项目根, 或绝对路径。
     * Library directory as a path relative to the project root, or absolute.
     */
    public final String lib;
    /**
     * JDK 级别(语言级别 + 字节码目标, 见 {@link JavaLevel}): 打包/运行时按它编译这个项目。
     * 不支持的取值由 {@link JavaLevel#normalize} 回落默认, 所以这里拿到的永远是合法值。
     * JDK level, the language level plus bytecode target described by {@link JavaLevel}, used
     * to compile this project for packaging and running. {@link JavaLevel#normalize} falls
     * back to the default for unsupported values, so the value read here is always valid.
     */
    public final int jdk;
    public final String vmOptions;

    public ProjectConfig(String src, String lib) {
        this(src, lib, JavaLevel.DEFAULT);
    }

    public ProjectConfig(String src, String lib, int jdk) {
        this(src, lib, jdk, "");
    }

    public ProjectConfig(String src, String lib, int jdk, String vmOptions) {
        this.src = (src == null || src.length() == 0) ? DEFAULT_SRC : src;
        this.lib = (lib == null || lib.length() == 0) ? DEFAULT_LIB : lib;
        this.jdk = JavaLevel.normalize(jdk);
        this.vmOptions = vmOptions == null ? "" : vmOptions;
    }

    /**
     * 复制一份但换掉 JDK 级别(界面改级别时用, 免得手拼三个字段)。
     * Copy with the JDK level replaced, so the UI's level switch need not rebuild every field
     * by hand.
     */
    public ProjectConfig withJdk(int newJdk) {
        return new ProjectConfig(src, lib, newJdk, vmOptions);
    }

    /**
     * 默认配置(源码 = src, 依赖 = lib, JDK = 默认级别)。
     * Default configuration: source src, library lib and the default JDK level.
     */
    public static ProjectConfig defaults() {
        return new ProjectConfig(DEFAULT_SRC, DEFAULT_LIB, JavaLevel.DEFAULT);
    }

    /**
     * 把"用户选中的目录"记成配置值: 在项目根内就转成相对路径, 否则存绝对路径。
     * Records a directory the user picked as a configuration value: relative while it sits
     * inside the project root, absolute otherwise.
     */
    public static String pathOf(File root, File dir) {
        if (dir == null) return null;
        String abs = dir.getAbsolutePath();
        if (root != null) {
            String r = root.getAbsolutePath();
            if (abs.equals(r)) return ".";
            if (abs.startsWith(r + File.separator)) return abs.substring(r.length() + 1);
        }
        return abs;
    }

    /**
     * 配置值还原成目录(相对值以 root 为基准)。
     * Turns a configuration value back into a directory, resolving relative values against root.
     */
    public static File dirOf(File root, String value) {
        if (value == null || value.length() == 0) return null;
        File f = new File(value);
        if (f.isAbsolute()) return f;
        return (root == null) ? f : new File(root, value);
    }

    /**
     * 源码目录。
     * Source directory.
     */
    public File srcDir(File root) { return dirOf(root, src); }

    /**
     * 依赖目录(放 jar)。
     * Library directory, holding jars.
     */
    public File libDir(File root) { return dirOf(root, lib); }

    /**
     * 依赖目录下的 jar(绝对路径, 按文件名排序: 同样的工程两次编译类路径顺序一致)。
     * Absolute paths of the jars in the library directory, sorted by file name, so two
     * compilations of the same project share one classpath order.
     *
     * 编辑器与控制台两条运行路径都用它 —— 类路径口径只有这一处, 不各写一份目录扫描。
     * 目录不存在/不是目录时返回空表(没有依赖是正常状态)。
     * Both run paths, editor and console, use it: the classpath has one definition instead of
     * a directory scan in each. A missing or non-directory path returns an empty list, since
     * having no dependencies is a normal state.
     */
    public java.util.List<String> libJars(File root) {
        java.util.List<String> out = new java.util.ArrayList<String>();
        File dir = libDir(root);
        File[] fs = (dir == null || !dir.isDirectory()) ? null : dir.listFiles();
        if (fs == null) return out;
        java.util.List<File> jars = new java.util.ArrayList<File>();
        for (File f : fs) {
            if (f.isFile() && f.getName().toLowerCase(java.util.Locale.US).endsWith(".jar")) {
                jars.add(f);
            }
        }
        java.util.Collections.sort(jars, new java.util.Comparator<File>() {
            @Override public int compare(File a, File b) {
                return a.getName().compareTo(b.getName());
            }
        });
        for (File f : jars) out.add(f.getAbsolutePath());
        return out;
    }

    /**
     * 序列化成 jide.json 的内容。
     * Serializes to the jide.json content.
     */
    public String toJson() {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("src", src);
        m.put("lib", lib);
        m.put("jdk", Integer.valueOf(jdk));
        m.put("vmOptions", vmOptions);
        return MiniJson.write(m);
    }

    /**
     * 解析 jide.json 内容; 解析失败返回 null(字段缺失走默认值, 不算失败)。
     * Parses jide.json content; a parse failure returns null, while missing fields take
     * defaults and do not fail.
     */
    public static ProjectConfig parse(String json) {
        Map<String, Object> m = MiniJson.parseObject(json);
        if (m == null) return null;
        return new ProjectConfig(MiniJson.str(m, "src", DEFAULT_SRC),
                MiniJson.str(m, "lib", DEFAULT_LIB),
                MiniJson.num(m, "jdk", JavaLevel.DEFAULT),
                MiniJson.str(m, "vmOptions", ""));
    }

    /**
     * 读取项目根下的 jide.json; 不存在或解析失败返回 null。
     * Reads jide.json from the project root; a missing or unparsable file returns null.
     */
    public static ProjectConfig read(File root) {
        if (root == null) return null;
        File f = new File(root, FILE_NAME);
        if (!f.isFile()) return null;
        try {
            return parse(ProjectFiles.readText(f));
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 写出 jide.json 到项目根; 返回 null 表示成功, 否则是错误描述。
     * Writes jide.json to the project root; null means success, otherwise the text describes
     * the error.
     */
    public static String write(File root, ProjectConfig cfg) {
        if (root == null) return "没有项目根";
        try {
            ProjectConfigFile.update(new File(root, FILE_NAME), MiniJson.parseObject(cfg.toJson()));
            return null;
        } catch (Throwable t) {
            return String.valueOf(t);
        }
    }

    @Override public String toString() {
        return "ProjectConfig(src=" + src + ", lib=" + lib + ", jdk=" + jdk + ")";
    }
}
