package com.jide.app.project;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class JavaRenameFiles {
    public interface Cancel { boolean isCancelled(); }

    public interface FileOps { void move(File from, File to) throws IOException; }

    private static final FileOps SYSTEM_FILES = new FileOps() {
        @Override public void move(File from, File to) throws IOException {
            if (entryExists(to)) throw new IOException("目标已存在：" + to);
            if (!from.renameTo(to)) throw new IOException("无法移动文件：" + from + " → " + to);
        }
    };

    private JavaRenameFiles() { }

    /**
     * 规范化路径可避免沿符号链接的目录环反复读取。
     * Canonical paths avoid repeated reads through symbolic-link directory cycles.
     */
    public static LinkedHashMap<String, byte[]> snapshot(File sourceRoot, File target) throws IOException {
        if (sourceRoot == null || !sourceRoot.isDirectory())
            throw new IOException("源码目录不可读取：" + sourceRoot);
        if (target == null) throw new IOException("未指定要重命名的文件");
        File canonical = requireRegularLeaf(target);
        if (!canonical.isFile()) throw new IOException("文件不可读取：" + target);
        File boundary = sourceRoot.getCanonicalFile();
        LinkedHashMap<String, byte[]> result = new LinkedHashMap<String, byte[]>();
        collect(boundary, boundary, result, new HashSet<String>());
        if (!result.containsKey(canonical.getPath())) result.put(canonical.getPath(), read(canonical));
        return result;
    }

    private static void collect(File entry, File boundary, Map<String, byte[]> result,
            Set<String> visited) throws IOException {
        File canonical = entry.getCanonicalFile();
        boolean directory = canonical.isDirectory();
        boolean javaSource = entry.getName().endsWith(".java") || canonical.getName().endsWith(".java");
        if ((directory || javaSource) && !inside(boundary, canonical))
            throw new IOException("源码链接超出源码目录：" + entry + " → " + canonical);
        if (!visited.add(canonical.getPath())) return;
        if (directory) {
            if (!canonical.canRead()) throw new IOException("目录不可读取：" + canonical);
            File[] children = canonical.listFiles();
            if (children == null) throw new IOException("目录不可读取：" + canonical);
            Arrays.sort(children, new Comparator<File>() {
                @Override public int compare(File a, File b) { return a.getName().compareTo(b.getName()); }
            });
            for (File child : children) collect(child, boundary, result, visited);
        } else if (javaSource) {
            result.put(canonical.getPath(), read(canonical));
        }
    }

    /**
     * 采用编辑器的 UTF-8 解码策略；未改动的字节仍留在原快照里。
     * Uses the editor's UTF-8 decoding policy; untouched bytes stay in the original snapshot.
     */
    public static LinkedHashMap<String, String> sources(Map<String, byte[]> snapshot) {
        LinkedHashMap<String, String> result = new LinkedHashMap<String, String>();
        for (Map.Entry<String, byte[]> entry : snapshot.entrySet())
            result.put(entry.getKey(), new String(entry.getValue(), StandardCharsets.UTF_8));
        return result;
    }

    /**
     * 重新抓取的项目快照也能发现新增或删除的 Java 源文件。
     * A refreshed project snapshot also detects added or removed Java sources.
     */
    public static boolean matchesSnapshot(Map<String, byte[]> expected, Map<String, byte[]> current) {
        if (expected == null || current == null || !expected.keySet().equals(current.keySet())) return false;
        for (String path : expected.keySet())
            if (!Arrays.equals(expected.get(path), current.get(path))) return false;
        return true;
    }

    public static void apply(Map<String, byte[]> expected, Map<String, String> changes,
            String oldPath, String newPath, Cancel cancel) throws IOException {
        apply(expected, changes, oldPath, newPath, cancel, SYSTEM_FILES);
    }

    /**
     * 写入之前先校验完整的源码快照。被改动的文件与重命名目标使用同目录的
     * 暂存/备份文件；提交前的任何失败都按相反顺序还原原文件。
     * 安装完成后再检查一次取消。过了这个提交点，即使备份清理期间才收到取消，
     * 本方法也报告成功。
     * Verify the complete source snapshot before writing. Changed files and the rename target
     * use stage/backup siblings; any pre-commit failure restores originals in reverse order.
     * Cancellation is checked once more after installation. After that commit point this method
     * reports success, even if a later cancellation arrives while backup cleanup is running.
     */
    public static void apply(Map<String, byte[]> expected, Map<String, String> changes,
            String oldPath, String newPath, Cancel cancel, FileOps files) throws IOException {
        if (changes == null) throw new IOException("重命名计划不完整");
        LinkedHashMap<String, byte[]> bytes = new LinkedHashMap<String, byte[]>();
        for (Map.Entry<String, String> entry : changes.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) throw new IOException("源码修改计划不完整");
            bytes.put(entry.getKey(), entry.getValue().getBytes(StandardCharsets.UTF_8));
        }
        applyBytes(expected, bytes, oldPath, newPath, cancel, files);
    }

    /**
     * 反向事务可直接还原原始字节，无需经过有损的 UTF-8 往返。
     * A reverse transaction can restore original bytes without a lossy UTF-8 round trip.
     */
    public static void applyBytes(Map<String, byte[]> expected, Map<String, byte[]> changes,
            String oldPath, String newPath, Cancel cancel) throws IOException {
        applyBytes(expected, changes, oldPath, newPath, cancel, SYSTEM_FILES);
    }

    public static void applyBytes(Map<String, byte[]> expected, Map<String, byte[]> changes,
            String oldPath, String newPath, Cancel cancel, FileOps files) throws IOException {
        if (expected == null || changes == null || oldPath == null || newPath == null || files == null)
            throw new IOException("重命名计划不完整");
        LinkedHashMap<String, byte[]> original = canonicalBytes(expected);
        LinkedHashMap<String, byte[]> replacements = canonicalBytes(changes);
        File oldFile = requireRegularLeaf(new File(oldPath));
        File requested = new File(newPath).getAbsoluteFile();
        if (requested.getParentFile() == null) throw new IOException("重命名目标无效：" + requested);
        File newFile = new File(requested.getParentFile().getCanonicalFile(), requested.getName());
        if (!newFile.equals(requested.getCanonicalFile()))
            throw new IOException("重命名目标不能是符号链接：" + requested);
        boolean renamed = !oldFile.equals(newFile);
        if (!original.containsKey(oldFile.getPath())) throw new IOException("文件不在源码快照中：" + oldFile);
        if (oldFile.getParentFile() == null || newFile.getParentFile() == null
                || (renamed && !oldFile.getParentFile().equals(newFile.getParentFile())))
            throw new IOException("重命名必须保留原目录：" + newFile);
        for (String path : replacements.keySet())
            if (!original.containsKey(path)) throw new IOException("文件不在源码快照中：" + path);
        checkCancelled(cancel);
        verify(original, cancel);
        if (renamed && entryExists(newFile)) throw new IOException("目标已存在：" + newFile);

        ArrayList<String> paths = new ArrayList<String>(replacements.keySet());
        if (renamed && !paths.contains(oldFile.getPath())) paths.add(oldFile.getPath());
        Collections.sort(paths);
        ArrayList<Entry> entries = new ArrayList<Entry>();
        for (String path : paths) {
            File from = new File(path);
            File to = from.equals(oldFile) ? newFile : from;
            byte[] before = original.get(path);
            byte[] after = replacements.containsKey(path) ? replacements.get(path) : before;
            if (!from.equals(to) || !Arrays.equals(before, after)) entries.add(new Entry(from, to, before, after));
        }

        boolean committed = false;
        try {
            for (Entry entry : entries) {
                checkCancelled(cancel);
                entry.stage = File.createTempFile(".jide-rename-", ".stage", entry.source.getParentFile());
                write(entry.stage, entry.after);
                // 只有改名、内容未变的文件应保留其修改时间。
                // A rename without a content edit should retain its update timestamp.
                if (Arrays.equals(entry.before, entry.after)
                        && !entry.stage.setLastModified(entry.source.lastModified()))
                    throw new IOException("无法保留文件更新时间：" + entry.source);
                entry.backup = File.createTempFile(".jide-rename-", ".backup", entry.source.getParentFile());
                if (!entry.backup.delete()) throw new IOException("无法准备文件备份：" + entry.backup);
            }
            // 暂存可能耗时，因此再次拒绝过期的源码或刚被占用的目标。
            // Staging can take time: reject stale sources or a newly occupied destination again.
            verify(original, cancel);
            if (renamed && entryExists(newFile)) throw new IOException("目标已存在：" + newFile);
            for (Entry entry : entries) {
                checkCancelled(cancel);
                if (!Arrays.equals(read(entry.source), entry.before))
                    throw new IOException("文件已在操作期间改变：" + entry.source);
                move(files, entry.source, entry.backup);
                entry.backedUp = true;
            }
            for (Entry entry : entries) {
                checkCancelled(cancel);
                move(files, entry.stage, entry.target);
                entry.installed = true;
            }
            checkCancelled(cancel);
            committed = true;
        } catch (IOException error) {
            throw rollback(entries, files, error);
        } catch (RuntimeException error) {
            throw rollback(entries, files, new IOException("重命名失败：" + error.getMessage(), error));
        } finally {
            for (Entry entry : entries) {
                removeTemporary(entry.stage);
                // 回滚未能还原时，绝不删除唯一的那份原始备份。
                // Never delete the only original backup when rollback could not restore it.
                if (committed || !entry.backedUp) removeTemporary(entry.backup);
            }
        }
    }

    private static final class Entry {
        final File source, target;
        final byte[] before, after;
        File stage, backup;
        boolean backedUp, installed;
        Entry(File source, File target, byte[] before, byte[] after) {
            this.source = source; this.target = target; this.before = before; this.after = after;
        }
    }

    private static LinkedHashMap<String, byte[]> canonicalBytes(Map<String, byte[]> input) throws IOException {
        LinkedHashMap<String, byte[]> result = new LinkedHashMap<String, byte[]>();
        for (Map.Entry<String, byte[]> entry : input.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) throw new IOException("源码快照不完整");
            String path = requireRegularLeaf(new File(entry.getKey())).getPath();
            if (result.containsKey(path) && !Arrays.equals(result.get(path), entry.getValue()))
                throw new IOException("同一文件的快照不一致：" + path);
            result.put(path, entry.getValue().clone());
        }
        return result;
    }

    private static void verify(Map<String, byte[]> expected, Cancel cancel) throws IOException {
        for (Map.Entry<String, byte[]> entry : expected.entrySet()) {
            checkCancelled(cancel);
            if (!Arrays.equals(read(new File(entry.getKey())), entry.getValue()))
                throw new IOException("文件已在操作期间改变：" + entry.getKey());
        }
    }

    private static void checkCancelled(Cancel cancel) throws IOException {
        if (Thread.currentThread().isInterrupted() || (cancel != null && cancel.isCancelled()))
            throw new IOException("操作已取消");
    }

    private static void move(FileOps files, File from, File to) throws IOException {
        if (entryExists(to)) throw new IOException("目标已存在：" + to);
        files.move(from, to);
    }

    private static IOException rollback(List<Entry> entries, FileOps files, IOException failure) {
        ArrayList<String> retained = new ArrayList<String>();
        for (int i = entries.size() - 1; i >= 0; i--) {
            Entry entry = entries.get(i);
            if (!entry.backedUp) continue;
            try {
                if (entry.installed && entryExists(entry.target)) {
                    if (!Arrays.equals(read(entry.target), entry.after))
                        throw new IOException("回滚目标已被其它操作修改：" + entry.target);
                    if (!entry.target.delete()) throw new IOException("无法移除回滚目标：" + entry.target);
                }
                move(files, entry.backup, entry.source);
                entry.backedUp = false;
            } catch (IOException | RuntimeException rollbackError) {
                failure.addSuppressed(rollbackError);
                retained.add(entry.backup.getPath());
            }
        }
        if (retained.isEmpty()) return failure;
        return new IOException(failure.getMessage() + "；无法完全回滚，原文件备份保留在：" + retained, failure);
    }

    private static void removeTemporary(File file) {
        if (file != null && file.exists()) file.delete();
    }

    private static byte[] read(File file) throws IOException {
        requireRegularLeaf(file);
        if (!file.isFile() || !file.canRead()) throw new IOException("文件不可读取：" + file);
        try (FileInputStream in = new FileInputStream(file); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
            return out.toByteArray();
        }
    }

    private static void write(File file, byte[] bytes) throws IOException {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(bytes);
            out.getFD().sync();
        }
    }

    private static boolean inside(File boundary, File candidate) {
        String root = boundary.getPath();
        return candidate.equals(boundary) || candidate.getPath().startsWith(
                root.endsWith(File.separator) ? root : root + File.separator);
    }

    /**
     * 允许父级是链接别名；选取或替换叶子链接不得改变它指向的对象。
     * Parent aliases are allowed; selecting or replacing a leaf link must not change its referent.
     */
    private static File requireRegularLeaf(File file) throws IOException {
        File absolute = file.getAbsoluteFile();
        File parent = absolute.getParentFile();
        File canonical = absolute.getCanonicalFile();
        if (parent != null && !new File(parent.getCanonicalFile(), absolute.getName()).equals(canonical))
            throw new IOException("源码文件不能是符号链接：" + absolute);
        return canonical;
    }

    /**
     * File.exists 会跟随链接；在 Android 21 上目录项也能发现悬空的叶子链接。
     * File.exists follows links; directory entries also detect a dangling leaf on Android 21.
     */
    private static boolean entryExists(File file) throws IOException {
        if (file.exists()) return true;
        File parent = file.getAbsoluteFile().getParentFile();
        String[] names = parent == null ? null : parent.list();
        if (names == null) throw new IOException("目录不可读取：" + parent);
        for (String name : names) if (name.equals(file.getName())) return true;
        return false;
    }
}
