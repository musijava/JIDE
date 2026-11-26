package com.jide.app.project;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Comparator;
import com.jide.app.toolchain.JavaToolchain;

public final class ProjectFiles {

    /**
     * 项目根目录名(共享存储根下): 打开项目的默认根与新建项目的位置统一用它。
     * Project root directory name under shared storage; one name serves as the default root
     * for opening and the place new projects are created.
     */
    public static final String PROJECTS_ROOT_NAME = "JProjects";

    /**
     * 新建项目的结果码(不返回文案 —— 文案在 strings.xml, 由界面映射)。
     * Result codes for project creation; no message text is returned, the UI maps them to
     * strings.xml.
     */
    public static final int OK = 0;
    public static final int ERR_EMPTY_NAME = 1;
    public static final int ERR_BAD_NAME = 2;
    public static final int ERR_EXISTS = 3;
    public static final int ERR_IO = 4;

    private ProjectFiles() { }

    /**
     * 默认项目根: /sdcard/JProjects(共享存储取不到时退回 /sdcard, 保证功能可用)。
     * Default project root, /sdcard/JProjects; it falls back to /sdcard when shared storage is
     * unavailable so the feature keeps working.
     */
    public static File defaultRoot() {
        return projectsRoot();
    }

    /**
     * 项目根目录: 共享存储根下的 JProjects(打开项目的默认根 + 新建项目的位置, 同一处)。
     * Project root, JProjects under shared storage: the default root for opening and where new
     * projects are created.
     */
    public static File projectsRoot() {
        try {
            File ext = android.os.Environment.getExternalStorageDirectory();
            if (ext != null) return new File(ext, PROJECTS_ROOT_NAME);
        } catch (Throwable ignore) { }
        return new File("/sdcard", PROJECTS_ROOT_NAME);
    }

    /**
     * 在 {@code parent} 下新建名为 {@code name} 的项目:
     * `<name>/src`、`<name>/lib`、`<name>/jide.json`(src/lib 配置)、`<name>/src/Main.java`(模板)。
     * Creates a project named {@code name} under {@code parent}: `<name>/src`, `<name>/lib`,
     * `<name>/jide.json` (the src/lib configuration) and `<name>/src/Main.java` (the template).
     *
     * 规则:
     * - 名字按 ProjectNameRules 校验(两端普通空白裁掉), 空名、禁用字符、控制字符、以 `.` 开头均拒绝;
     * - 同名目录已存在就拒绝(不覆盖任何已有内容 —— 宁可让用户改个名字);
     * - 失败返回结果码({@link #ERR_EMPTY_NAME} 等), 界面据此给文案; 半个项目不留下(出错回滚删除)。
     * Rules:
     * - ProjectNameRules validates the name after trimming plain whitespace; empty names,
     *   forbidden characters, control characters and a leading `.` are rejected.
     * - An existing directory of the same name is refused and nothing is overwritten.
     * - A failure returns a result code ({@link #ERR_EMPTY_NAME} and the like) that the UI
     *   maps to text, and leaves no half project behind: the tree is deleted on error.
     *
     * @param template Main.java 的内容(界面从 assets 读, 纯类不碰资源) / Main.java content, read from assets by the UI
     */
    public static int createProject(File parent, String name, String template) {
        if (parent == null) return ERR_IO;
        if (ProjectNameRules.hasInvalidCharacters(name)) return ERR_BAD_NAME;
        String n = (name == null) ? "" : name.trim();
        if (n.length() == 0) return ERR_EMPTY_NAME;
        if (!ProjectNameRules.isValid(name)) return ERR_BAD_NAME;
        File root = new File(parent, n);
        if (root.exists()) return ERR_EXISTS;
        try {
            ProjectConfig cfg = ProjectConfig.defaults();
            File src = cfg.srcDir(root);
            File lib = cfg.libDir(root);
            if (!src.isDirectory() && !src.mkdirs()) return ERR_IO;
            if (!lib.isDirectory() && !lib.mkdirs()) return ERR_IO;
            if (ProjectConfig.write(root, cfg) != null) { deleteTree(root); return ERR_IO; }
            writeText(new File(src, "Main.java"), (template == null) ? "" : template);
            return OK;
        } catch (Throwable t) {
            deleteTree(root);            // 出错不留半个项目(不然下次同名会被判"已存在") / No half project remains.
            return ERR_IO;
        }
    }

    /**
     * 目录下的子项, 按 {@link FileTreeOrder} 口径排序(目录在前, 名字忽略大小写)。
     * Child entries of a directory ordered as {@link FileTreeOrder} does: directories first,
     * names case-insensitive.
     */
    public static File[] children(File dir) {
        File[] fs = (dir == null) ? null : dir.listFiles();
        if (fs == null) return new File[0];
        Arrays.sort(fs, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                return FileTreeOrder.compare(a.isDirectory(), a.getName(),
                        b.isDirectory(), b.getName());
            }
        });
        return fs;
    }

    /**
     * 读取文本(UTF-8); 失败抛 IOException, 由调用方提示(不静默兜底)。
     * Reads text as UTF-8; a failure throws IOException for the caller to report instead of
     * falling back silently.
     */
    public static String readText(File f) throws IOException {
        return JavaToolchain.readText(f);
    }

    /**
     * 写入文本(UTF-8); 父目录不存在则创建。
     * Writes text as UTF-8 and creates the parent directory when it is missing.
     */
    public static void writeText(File f, String text) throws IOException {
        File p = f.getParentFile();
        if (p != null && !p.exists()) p.mkdirs();
        FileOutputStream os = new FileOutputStream(f);
        try {
            os.write((text == null ? "" : text).getBytes("UTF-8"));
        } finally {
            os.close();
        }
    }

    /**
     * 递归删除目录内容(含子目录); 目录不存在直接返回。
     * Deletes the contents of a directory recursively, subdirectories included; a missing
     * directory returns at once.
     *
     * 用途: 编译/打包前清空复用的产物目录 —— 否则会把上一个项目的 .class 一起带走
     * Used to empty a reused output directory before compiling or packaging, which would
     * otherwise carry over the previous project's .class files.
     */
    public static void deleteTree(File dir) {
        if (dir == null || !dir.exists()) return;
        File[] fs = dir.listFiles();
        if (fs != null) {
            for (int i = 0; i < fs.length; i++) deleteTree(fs[i]);
        }
        dir.delete();
    }

    /**
     * 新建空文件; 名字冲突返回 null(不静默改名)。
     * Creates an empty file; a name collision returns null instead of renaming silently.
     */
    public static File createFile(File dir, String name) throws IOException {
        File f = new File(dir, name);
        if (f.exists()) return null;
        if (f.createNewFile()) return f;
        return null;
    }

    /**
     * 新建目录; 名字冲突返回 null。
     * Creates a directory; a name collision returns null.
     */
    public static File createDir(File dir, String name) {
        File f = new File(dir, name);
        if (f.exists()) return null;
        return f.mkdirs() ? f : null;
    }

    /**
     * 重命名(同目录内换名); 目标已存在返回 null。
     * Renames within the same directory; an existing target returns null.
     */
    public static File rename(File f, String newName) {
        if (f == null || newName == null || newName.length() == 0) return null;
        File target = new File(f.getParentFile(), newName);
        if (target.exists()) return null;
        return f.renameTo(target) ? target : null;
    }

    /**
     * 递归删除。
     * Deletes recursively.
     */
    public static boolean delete(File f) {
        if (f == null || !f.exists()) return false;
        File[] fs = f.listFiles();
        if (fs != null) {
            for (int i = 0; i < fs.length; i++) delete(fs[i]);
        }
        return f.delete();
    }

    /**
     * 相对项目根的路径(展示用); 不在根下时返回文件名。
     * Path relative to the project root for display; a file outside the root yields its name.
     */
    public static String relativePath(File root, File f) {
        if (f == null) return "";
        if (root == null) return f.getName();
        String r = root.getAbsolutePath();
        String p = f.getAbsolutePath();
        if (p.startsWith(r) && p.length() > r.length() + 1) {
            return p.substring(r.length() + 1);
        }
        return f.getName();
    }

    /**
     * 可编辑的文本文件(.java/.txt/等): 二进制(jar/class/图片)不直接送进编辑器。
     * Whether a file is editable text (.java, .txt and the like); binaries such as jars,
     * classes and images never reach the editor.
     */
    public static boolean isTextFile(File f) {
        if (f == null || f.isDirectory()) return false;
        String n = f.getName().toLowerCase(java.util.Locale.US);
        String[] textExt = { ".java", ".txt", ".md", ".json", ".xml", ".properties", ".gradle",
                ".c", ".h", ".cpp", ".hpp", ".py", ".js", ".html", ".css", ".kt", ".sh", ".cfg",
                ".yml", ".yaml", ".csv", ".log", ".gitignore" };
        for (int i = 0; i < textExt.length; i++) {
            if (n.endsWith(textExt[i])) return true;
        }
        return n.indexOf('.') < 0;   // 无扩展名(README/LICENSE 之类)按文本处理 / No extension counts as text
    }
}
