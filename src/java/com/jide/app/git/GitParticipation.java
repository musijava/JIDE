package com.jide.app.git;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.dircache.DirCache;
import org.eclipse.jgit.dircache.DirCacheBuilder;
import org.eclipse.jgit.dircache.DirCacheEntry;
import org.eclipse.jgit.ignore.IgnoreNode;
import org.eclipse.jgit.internal.storage.file.LockFile;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectReader;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.RepositoryState;

public class GitParticipation {
    private static final String BEGIN = "# BEGIN JIDE PARTICIPATION v2";
    private static final String END = "# END JIDE PARTICIPATION v2";
    private static final String OLD_BEGIN = "# BEGIN JIDE PARTICIPATION v1";
    private static final String OLD_END = "# END JIDE PARTICIPATION v1";
    /**
     * 普通规则属于旧的排除项；这个不可能出现的路径前缀用来标记包含项。
     * Ordinary rules are legacy exclusions; this impossible path prefix marks an inclusion.
     */
    public static final String INCLUDE_PREFIX = "\u0000+";
    private static final int MAX_EXCLUDE_BYTES = 4 * 1024 * 1024;
    private static final int MAX_RULES = 20000;

    public static final class Snapshot {
        public String directory = "", parent;
        public List<Entry> entries = new ArrayList<Entry>();
        public List<String> excludedPaths = new ArrayList<String>();
    }
    public static final class Entry {
        public String path, name;
        public boolean directory, excludedBySetting, ignoredExternally, tracked, staged;
    }

    public Snapshot read(File project) throws Exception { return read(project, ""); }

    /**
     * 读取一个目录和索引元数据，不做哈希，也不递归读取工作树。
     * Reads a directory and index metadata without hashing or recursive work-tree reads.
     */
    public Snapshot read(File project, String relativeDirectory) throws Exception {
        synchronized (GitRepository.LOCK) {
            try (Git git = GitRepository.open(project)) {
                Repository repository = git.getRepository();
                File root = repository.getWorkTree();
                String directory = relativeDirectory == null ? "" : relativeDirectory;
                File location = directory.isEmpty() ? root : GitRepository.checkedPath(root, directory);
                if (location.exists() && !location.isDirectory()) throw error("请选择文件夹查看 Git 参与范围");
                Rules rules = rules(repository);
                DirCache index = repository.readDirCache();
                IndexState state = indexState(repository, index);
                Map<String, Entry> entries = new TreeMap<String, Entry>();
                if (location.isDirectory()) try (DirectoryStream<Path> children = Files.newDirectoryStream(location.toPath())) {
                    for (Path child : children) {
                        String name = child.getFileName().toString();
                        if (".git".equalsIgnoreCase(name)) continue;
                        String path = directory.isEmpty() ? name : directory + "/" + name;
                        Entry entry = directEntry(entries, directory, path, Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS));
                        if (entry != null && Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS)) entry.directory = true;
                    }
                }
                for (int i = 0; i < index.getEntryCount(); i++) {
                    Entry entry = directEntry(entries, directory, index.getEntry(i).getPathString(), false);
                    if (entry != null) entry.tracked = true;
                }
                for (String path : state.staged) {
                    Entry entry = directEntry(entries, directory, path, false);
                    if (entry != null) entry.staged = true;
                }
                for (Map.Entry<String, Boolean> rule : rules.paths.entrySet()) directEntry(entries, directory, rule.getKey(), rule.getValue());
                ExternalIgnores ignores = new ExternalIgnores(root, directory, rules.external);
                Snapshot snapshot = new Snapshot();
                snapshot.directory = directory;
                int slash = directory.lastIndexOf('/');
                snapshot.parent = directory.isEmpty() ? null : slash < 0 ? "" : directory.substring(0, slash);
                snapshot.excludedPaths.addAll(rules.selection());
                for (Entry entry : entries.values()) {
                    entry.excludedBySetting = rules.excludes(entry.path);
                    entry.ignoredExternally = ignores.ignored(entry.path, entry.directory);
                    snapshot.entries.add(entry);
                }
                Collections.sort(snapshot.entries, (left, right) -> {
                    if (left.directory != right.directory) return left.directory ? -1 : 1;
                    int result = left.name.compareToIgnoreCase(right.name);
                    return result == 0 ? left.name.compareTo(right.name) : result;
                });
                return snapshot;
            }
        }
    }

    /**
     * 把草稿作为一次事务应用。被排除的受跟踪条目变成暂存删除。
     * Applies the draft as one transaction. Excluded tracked entries become staged deletions.
     */
    public void apply(File project, List<String> excludedPaths) throws Exception {
        synchronized (GitRepository.LOCK) {
            if (excludedPaths == null || excludedPaths.size() > MAX_RULES) throw error("Git 参与范围设置无效或条目过多");
            try (Git git = GitRepository.open(project)) {
                Repository repository = git.getRepository();
                if (repository.getRepositoryState() != RepositoryState.SAFE) throw error("仓库存在未完成操作或冲突，请先处理");
                File info = new File(repository.getDirectory(), "info");
                if (!info.isDirectory() && !info.mkdirs()) throw error("无法创建 Git 参与范围目录");
                File exclude = new File(info, "exclude");
                LockFile excludeLock = new LockFile(exclude);
                if (!excludeLock.lock()) throw error("Git 忽略配置正在被其他操作使用，请稍后重试");
                DirCache index = null;
                boolean excludeChanged = false;
                boolean existed = exclude.isFile();
                byte[] original = null;
                try {
                    original = readBytes(exclude.toPath());
                    Rules previous = parse(original);
                    index = repository.lockDirCache();
                    if (index.hasUnmergedPaths()) throw error("仓库存在未解决冲突，请先处理");
                    Rules next = normalize(repository, index, excludedPaths, previous);
                    byte[] replacement = replace(original, previous, next);
                    // 参与范围与路径是否已有旧的索引快照无关。
                    // Participation is independent of whether a path has an older index snapshot.
                    // 只停止跟踪被排除的条目；不重写它们的工作区文件。
                    // Stop tracking only excluded entries; never rewrite their working files.
                    boolean remove = false;
                    DirCacheBuilder builder = index.builder();
                    for (int i = 0; i < index.getEntryCount(); i++) {
                        DirCacheEntry entry = index.getEntry(i);
                        if (next.excludes(entry.getPathString())) remove = true;
                        else builder.add(entry);
                    }
                    if (!remove && Arrays.equals(original, replacement)) return;
                    if (remove) { builder.finish(); index.write(); }
                    if (!Arrays.equals(original, replacement)) {
                        excludeLock.setFSync(true);
                        excludeLock.write(replacement);
                        if (!excludeLock.commit()) throw error("无法保存 Git 参与范围，仓库文件记录未修改");
                        excludeChanged = true;
                    }
                    if (remove && !commitIndex(index)) throw error("无法保存 Git 仓库文件记录");
                } catch (Exception failure) {
                    if (excludeChanged) {
                        try { restore(exclude, existed, original); }
                        catch (Exception rollback) {
                            throw error("Git 参与范围应用失败，恢复忽略配置也失败；请检查 .git/info/exclude 后重试");
                        }
                    }
                    throw failure;
                } finally {
                    if (index != null) index.unlock();
                    excludeLock.unlock();
                }
            }
        }
    }

    /**
     * 存储边界单独留出，便于在真实文件上验证事务失败后的恢复。
     * Storage boundary kept separate so transaction failure recovery is testable on real files.
     */
    protected boolean commitIndex(DirCache index) throws IOException { return index.commit(); }

    static Rules rules(Repository repository) throws IOException {
        Rules rules = parse(readBytes(new File(repository.getDirectory(), "info/exclude").toPath()));
        rules.root = repository.getWorkTree();
        return rules;
    }

    static final class Rules {
        final TreeMap<String, Boolean> paths = new TreeMap<String, Boolean>();
        final Set<String> included = new TreeSet<String>();
        byte[] external;
        int start = -1, end = -1;
        boolean legacy;
        File root;
        ExternalIgnores externalIgnores;
        boolean ignoredExternally(String path, boolean directory) throws IOException {
            if (externalIgnores == null) externalIgnores = new ExternalIgnores(root, "", external);
            return externalIgnores.ignored(path, directory);
        }
        boolean excludes(String path) {
            // 最具体的子树规则也适用于将来出现的子项和类型变化。
            // The most specific subtree rule also applies to future children and type changes.
            String current = path;
            while (true) {
                if (paths.containsKey(current)) return !included.contains(current);
                int slash = current.lastIndexOf('/');
                if (slash < 0) return false;
                current = current.substring(0, slash);
            }
        }
        boolean overlaps(String path) {
            if (excludes(path)) return true;
            for (String descendant : paths.tailMap(path + "/").keySet()) {
                if (!descendant.startsWith(path + "/")) break;
                if (!included.contains(descendant)) return true;
            }
            return false;
        }
        boolean includesDescendant(String path) {
            for (String descendant : included) if (descendant.startsWith(path + "/")) return true;
            return false;
        }
        List<String> selection() {
            List<String> result = new ArrayList<String>();
            for (String path : paths.keySet()) result.add(included.contains(path) ? INCLUDE_PREFIX + path : path);
            return result;
        }
    }

    private static Rules normalize(Repository repository, DirCache index, List<String> paths, Rules previous) throws IOException {
        Rules rules = new Rules();
        TreeMap<String, Boolean> sorted = new TreeMap<String, Boolean>();
        for (String value : paths) {
            boolean include = value != null && value.startsWith(INCLUDE_PREFIX);
            String path = include ? value.substring(INCLUDE_PREFIX.length()) : value;
            validatePath(path);
            Boolean duplicate = sorted.put(path, include);
            if (duplicate != null && duplicate != include) throw error("Git 参与范围存在相互冲突的选择");
        }
        for (Map.Entry<String, Boolean> requested : sorted.entrySet()) {
            String path = requested.getKey();
            boolean include = requested.getValue();
            if (rules.excludes(path) == !include) continue;
            File file = GitRepository.checkedPath(repository.getWorkTree(), path);
            boolean directory;
            if (file.exists()) directory = file.isDirectory();
            else if (previous.paths.containsKey(path)) directory = previous.paths.get(path);
            else {
                directory = false;
                for (int i = 0; i < index.getEntryCount() && !directory; i++)
                    directory = index.getEntry(i).getPathString().startsWith(path + "/");
                if (!directory) {
                    ObjectId atHead = repository.resolve("HEAD:" + path);
                    directory = atHead != null && repository.open(atHead).getType() == org.eclipse.jgit.lib.Constants.OBJ_TREE;
                }
            }
            rules.paths.put(path, directory);
            if (include) rules.included.add(path);
        }
        return rules;
    }

    private static void validatePath(String path) throws IOException {
        if (path == null || path.isEmpty() || path.startsWith("/") || path.indexOf('\\') >= 0)
            throw error("Git 参与范围路径无效");
        for (int i = 0; i < path.length(); i++) if (Character.isISOControl(path.charAt(i))) throw error("Git 参与范围路径不能包含控制字符");
        for (String part : path.split("/", -1)) if (part.isEmpty() || ".".equals(part) || "..".equals(part) || ".git".equalsIgnoreCase(part))
            throw error("Git 参与范围路径超出项目范围");
    }

    private static Rules parse(byte[] bytes) throws IOException {
        Rules rules = new Rules();
        rules.external = bytes;
        String content = new String(bytes, StandardCharsets.ISO_8859_1);
        String beginPrefix = "# BEGIN JIDE PARTICIPATION", endPrefix = "# END JIDE PARTICIPATION";
        int begin = content.indexOf(beginPrefix), end = content.indexOf(endPrefix);
        if (begin < 0 && end < 0) return rules;
        rules.legacy = begin >= 0 && content.startsWith(OLD_BEGIN + "\n", begin);
        String beginMarker = rules.legacy ? OLD_BEGIN : BEGIN;
        String endMarker = rules.legacy ? OLD_END : END;
        if (begin < 1 || end < begin || content.charAt(begin - 1) != '\n'
                || content.indexOf(beginPrefix, begin + beginPrefix.length()) >= 0
                || content.indexOf(endPrefix, end + endPrefix.length()) >= 0
                || !content.startsWith(beginMarker + "\n", begin) || !content.startsWith(endMarker + "\n", end)) throw malformed();
        rules.start = begin - 1;
        rules.end = end + endMarker.length() + 1;
        String body = content.substring(begin + beginMarker.length() + 1, end);
        String[] lines = body.split("\n", -1);
        if (lines.length < 1 || !lines[lines.length - 1].isEmpty()) throw malformed();
        if (rules.legacy) {
            if ((lines.length - 1) % 2 != 0) throw malformed();
            for (int i = 0; i < lines.length - 1; i += 2) parseRule(rules, lines[i], false);
        } else {
            int line = 0;
            while (line < lines.length - 1 && !lines[line].equals("# patterns")) parseRule(rules, lines[line++], true);
            if (line == lines.length - 1) throw malformed();
        }
        byte[] managed = Arrays.copyOfRange(bytes, rules.start, rules.end);
        if (!Arrays.equals(managed, rules.legacy ? legacyBlock(rules) : block(rules))) throw malformed();
        rules.external = join(Arrays.copyOfRange(bytes, 0, rules.start), Arrays.copyOfRange(bytes, rules.end, bytes.length));
        return rules;
    }

    private static void parseRule(Rules rules, String metadata, boolean signed) throws IOException {
        boolean include = false;
        if (signed) {
            if (metadata.startsWith("# include ")) { include = true; metadata = "# " + metadata.substring(10); }
            else if (metadata.startsWith("# exclude ")) metadata = "# " + metadata.substring(10);
            else throw malformed();
        }
        boolean directory;
        if (metadata.startsWith("# dir ")) directory = true;
        else if (metadata.startsWith("# file ")) directory = false;
        else throw malformed();
        String encoded = metadata.substring(directory ? 6 : 7);
        String path;
        try {
            byte[] decoded = Base64.getDecoder().decode(encoded);
            path = new String(decoded, StandardCharsets.UTF_8);
            if (!Arrays.equals(decoded, path.getBytes(StandardCharsets.UTF_8))) throw malformed();
            validatePath(path);
        } catch (Exception invalid) { throw malformed(); }
        if (rules.paths.put(path, directory) != null || rules.paths.size() > MAX_RULES) throw malformed();
        if (include) rules.included.add(path);
    }

    private static byte[] legacyBlock(Rules rules) {
        if (rules.paths.isEmpty()) return new byte[0];
        StringBuilder result = new StringBuilder("\n").append(OLD_BEGIN).append('\n');
        for (Map.Entry<String, Boolean> rule : rules.paths.entrySet()) {
            result.append(rule.getValue() ? "# dir " : "# file ")
                    .append(Base64.getEncoder().encodeToString(rule.getKey().getBytes(StandardCharsets.UTF_8))).append('\n');
            result.append('/').append(literal(rule.getKey()));
            if (rule.getValue()) result.append('/');
            result.append('\n');
        }
        return result.append(OLD_END).append('\n').toString().getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] block(Rules rules) {
        if (rules.paths.isEmpty()) return new byte[0];
        StringBuilder result = new StringBuilder("\n").append(BEGIN).append('\n');
        for (Map.Entry<String, Boolean> rule : rules.paths.entrySet()) {
            result.append(rules.included.contains(rule.getKey()) ? "# include " : "# exclude ")
                    .append(rule.getValue() ? "dir " : "file ")
                    .append(Base64.getEncoder().encodeToString(rule.getKey().getBytes(StandardCharsets.UTF_8))).append('\n');
        }
        result.append("# patterns\n");
        Set<String> traversable = new TreeSet<String>();
        for (String path : rules.paths.keySet()) {
            boolean include = rules.included.contains(path);
            if (include) {
                for (int slash = path.indexOf('/'); slash >= 0; slash = path.indexOf('/', slash + 1)) {
                    String ancestor = path.substring(0, slash);
                    if (rules.excludes(ancestor) && traversable.add(ancestor)) {
                        // Git 无法取消忽略已忽略目录中的子项。只放开对它的遍历，
                        // Git cannot unignore a child of an ignored directory; open only traversal,
                        // 其余子项继续排除，包括之后新建的子项。
                        // then keep its other children excluded, including children created later.
                        result.append("!/").append(literal(ancestor)).append("/\n/")
                                .append(literal(ancestor)).append("/*\n");
                    }
                }
            }
            result.append(include ? "!/" : "/").append(literal(path)).append('\n');
        }
        return result.append(END).append('\n').toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String literal(String path) {
        StringBuilder escaped = new StringBuilder();
        for (int i = 0; i < path.length(); i++) {
            char value = path.charAt(i);
            if (value == '*' || value == '?' || value == '[' || value == ']' || value == '!' || value == '#' || value == ' ')
                escaped.append('\\');
            escaped.append(value);
        }
        return escaped.toString();
    }

    private static byte[] replace(byte[] original, Rules previous, Rules next) throws IOException {
        // 用户规则排在托管否定规则之后，保留原有全部非托管字节。
        // Keep user rules later than managed negations, retaining all original nonmanaged bytes.
        byte[] result = join(block(next), previous.external);
        if (result.length > MAX_EXCLUDE_BYTES) throw error("Git 忽略配置过大，无法保存参与范围");
        return result;
    }

    private static byte[] readBytes(Path file) throws IOException {
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return new byte[0];
        if (Files.isSymbolicLink(file) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw error("Git 忽略配置路径无效");
        if (Files.size(file) > MAX_EXCLUDE_BYTES) throw error("Git 忽略配置过大");
        try (java.io.InputStream input = Files.newInputStream(file); ByteArrayOutputStream result = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (result.size() + count > MAX_EXCLUDE_BYTES) throw error("Git 忽略配置过大");
                result.write(buffer, 0, count);
            }
            return result.toByteArray();
        }
    }

    private static void restore(File exclude, boolean existed, byte[] original) throws IOException {
        if (!existed) { Files.deleteIfExists(exclude.toPath()); return; }
        LockFile restore = new LockFile(exclude);
        if (!restore.lock()) throw error("无法锁定 Git 忽略配置进行恢复");
        try {
            restore.setFSync(true);
            restore.write(original);
            if (!restore.commit()) throw error("无法恢复 Git 忽略配置");
        } finally { restore.unlock(); }
    }

    private static byte[] join(byte[]... pieces) throws IOException {
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        for (byte[] piece : pieces) result.write(piece);
        return result.toByteArray();
    }

    private static GitRepository.UserException malformed() { return error("Git 参与范围受控配置块已损坏或重复，请先检查 .git/info/exclude"); }
    private static GitRepository.UserException error(String text) { return new GitRepository.UserException(text); }

    private static final class IndexState { final Set<String> staged = new TreeSet<String>(); }
    private static IndexState indexState(Repository repository, DirCache index) throws IOException {
        IndexState result = new IndexState();
        DirCache head;
        ObjectId tree = repository.resolve("HEAD^{tree}");
        try (ObjectReader reader = repository.newObjectReader()) { head = tree == null ? DirCache.newInCore() : DirCache.read(reader, tree); }
        Map<String, DirCacheEntry> indexed = new TreeMap<String, DirCacheEntry>();
        for (int i = 0; i < index.getEntryCount(); i++) {
            DirCacheEntry entry = index.getEntry(i);
            if (entry.getStage() != 0) result.staged.add(entry.getPathString());
            indexed.put(entry.getPathString(), entry);
        }
        for (int i = 0; i < head.getEntryCount(); i++) {
            DirCacheEntry before = head.getEntry(i), after = indexed.remove(before.getPathString());
            if (after == null || after.getRawMode() != before.getRawMode() || !after.getObjectId().equals(before.getObjectId()))
                result.staged.add(before.getPathString());
        }
        result.staged.addAll(indexed.keySet());
        return result;
    }

    private static Entry directEntry(Map<String, Entry> values, String directory, String path, boolean isDirectory) {
        String prefix = directory.isEmpty() ? "" : directory + "/";
        if (!path.startsWith(prefix)) return null;
        String relative = path.substring(prefix.length());
        if (relative.isEmpty()) return null;
        int slash = relative.indexOf('/');
        String name = slash < 0 ? relative : relative.substring(0, slash);
        if (".git".equalsIgnoreCase(name)) return null;
        String key = prefix + name;
        Entry value = values.get(key);
        if (value == null) { value = new Entry(); value.path = key; value.name = name; values.put(key, value); }
        if (slash >= 0 || isDirectory) value.directory = true;
        return value;
    }

    private static final class ExternalIgnores {
        final File root;
        final IgnoreNode info = new IgnoreNode();
        final Map<String, IgnoreNode> nodes = new LinkedHashMap<String, IgnoreNode>();
        final Set<String> loaded = new TreeSet<String>();
        ExternalIgnores(File root, String directory, byte[] infoBytes) throws IOException {
            this.root = root;
            info.parse(new ByteArrayInputStream(infoBytes));
            load(root, "");
            String prefix = "";
            if (!directory.isEmpty()) for (String part : directory.split("/")) {
                prefix = prefix.isEmpty() ? part : prefix + "/" + part;
                load(root, prefix);
            }
        }
        void load(File root, String directory) throws IOException {
            if (!loaded.add(directory)) return;
            String path = directory.isEmpty() ? ".gitignore" : directory + "/.gitignore";
            File file = GitRepository.checkedPath(root, path);
            if (!file.exists()) return;
            IgnoreNode node = new IgnoreNode();
            node.parse(new ByteArrayInputStream(readBytes(file.toPath())));
            nodes.put(directory, node);
        }
        boolean ignored(String path, boolean directory) throws IOException {
            for (int slash = path.indexOf('/'); slash >= 0; slash = path.indexOf('/', slash + 1))
                load(root, path.substring(0, slash));
            String[] pieces = path.split("/");
            String current = "";
            for (int i = 0; i < pieces.length; i++) {
                current = current.isEmpty() ? pieces[i] : current + "/" + pieces[i];
                boolean isDirectory = i < pieces.length - 1 || directory;
                Boolean ignored = info.checkIgnored(current, isDirectory);
                for (Map.Entry<String, IgnoreNode> rule : nodes.entrySet()) {
                    String prefix = rule.getKey().isEmpty() ? "" : rule.getKey() + "/";
                    if (!current.startsWith(prefix) || current.length() == prefix.length()) continue;
                    Boolean answer = rule.getValue().checkIgnored(current.substring(prefix.length()), isDirectory);
                    if (answer != null) ignored = answer;
                }
                if (Boolean.TRUE.equals(ignored)) return true;
            }
            return false;
        }
    }
}
