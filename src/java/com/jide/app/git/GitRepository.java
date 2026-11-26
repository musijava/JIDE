package com.jide.app.git;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.MergeCommand;
import org.eclipse.jgit.api.Status;
import org.eclipse.jgit.api.TransportCommand;
import org.eclipse.jgit.diff.DiffFormatter;
import org.eclipse.jgit.diff.RawText;
import org.eclipse.jgit.dircache.DirCache;
import org.eclipse.jgit.dircache.DirCacheBuilder;
import org.eclipse.jgit.dircache.DirCacheEntry;
import org.eclipse.jgit.dircache.DirCacheIterator;
import org.eclipse.jgit.errors.RepositoryNotFoundException;
import org.eclipse.jgit.internal.storage.file.LockFile;
import org.eclipse.jgit.lib.CommitBuilder;
import org.eclipse.jgit.lib.Config;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.NullProgressMonitor;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectInserter;
import org.eclipse.jgit.lib.ObjectReader;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.ProgressMonitor;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.RefUpdate;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.RepositoryState;
import org.eclipse.jgit.lib.StoredConfig;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.eclipse.jgit.transport.PushResult;
import org.eclipse.jgit.transport.RefSpec;
import org.eclipse.jgit.transport.RemoteRefUpdate;
import org.eclipse.jgit.transport.TransportHttp;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;
import org.eclipse.jgit.treewalk.AbstractTreeIterator;
import org.eclipse.jgit.treewalk.CanonicalTreeParser;
import org.eclipse.jgit.treewalk.EmptyTreeIterator;
import org.eclipse.jgit.treewalk.FileTreeIterator;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.eclipse.jgit.treewalk.filter.PathFilter;
import org.eclipse.jgit.treewalk.filter.PathFilterGroup;
import org.eclipse.jgit.util.SystemReader;

public final class GitRepository {
    static final Object LOCK = new Object();
    private static final int DIFF_LIMIT = 256 * 1024;
    private static final int FILE_LIMIT = 1024 * 1024;

    public static final class UserException extends IOException {
        public UserException(String safeMessage) { super(safeMessage); }
    }

    public static final class Snapshot {
        public String branch = "", remoteUrl = "", authorName = "", authorEmail = "";
        public List<Change> changes = new ArrayList<Change>();
        public boolean clean, hasUnpushedCommits;
        public int stagedCount;
    }
    public static final class Change {
        public String path, indexStatus = "", workTreeStatus = "";
        public boolean staged, unstaged, conflict;
    }
    public static final class Commit {
        public String id, author, message;
        public long time;
    }
    public static final class Branch {
        /**
         * 本地名称；远程跟踪分支则为 origin/name。
         * Local name, or origin/name for a remote tracking branch.
         */
        public String name;
        public boolean current, remote;
    }
    public static final class CloneResult {
        public File project, backup;
    }

    public void init(File project) throws Exception {
        synchronized (LOCK) {
            File root = projectRoot(project);
            if (Files.exists(new File(root, ".git").toPath(), LinkOption.NOFOLLOW_LINKS))
                throw new UserException("项目已经包含 Git 仓库");
            try (Git git = Git.init().setDirectory(root).setInitialBranch("main")
                    .setFs(GitEnvironment.fileSystem()).call()) {
                StoredConfig config = git.getRepository().getConfig();
                config.setBoolean("core", null, "filemode", false);
                config.setBoolean("core", null, "symlinks", false);
                config.save();
            }
        }
    }

    public Snapshot status(File project) throws Exception {
        synchronized (LOCK) {
            try (Git git = open(project)) {
                Repository repository = git.getRepository();
                Status status = git.status().call();
                GitParticipation.Rules participation = GitParticipation.rules(repository);
                Snapshot value = new Snapshot();
                value.branch = repository.getBranch();
                String[] urls = repository.getConfig().getStringList("remote", "origin", "url");
                if (urls.length == 1) {
                    // 绝不显示内嵌的密钥。
                    // Never display embedded secrets.
                    try { value.remoteUrl = httpsUrl(urls[0]); } catch (IOException invalid) { }
                }
                value.authorName = text(repository.getConfig().getString("user", null, "name"));
                value.authorEmail = text(repository.getConfig().getString("user", null, "email"));
                if (!value.remoteUrl.isEmpty()) {
                    try {
                        String current = currentBranch(repository);
                        String target = upstream(repository, current);
                        Ref tracking = repository.exactRef(Constants.R_REMOTES + "origin/" + target);
                        value.hasUnpushedCommits = hasUnpushedCommits(repository, repository.resolve(Constants.HEAD),
                                tracking == null ? null : tracking.getObjectId(), NullProgressMonitor.INSTANCE);
                    // 分离 HEAD 或上游配置无效时，状态仍然可读。
                    // Status remains readable for detached or invalid upstream configurations.
                    } catch (UserException invalidBranch) { }
                }
                Map<String, Change> changes = new TreeMap<String, Change>();
                mark(changes, status.getAdded(), "A", true);
                mark(changes, status.getChanged(), "M", true);
                mark(changes, status.getRemoved(), "D", true);
                mark(changes, status.getModified(), "M", false);
                mark(changes, status.getMissing(), "D", false);
                for (String path : status.getUntracked()) if (!participation.excludes(path) && !participation.ignoredExternally(path, false))
                    mark(changes, Collections.singleton(path), "?", false);
                for (String path : status.getConflicting()) {
                    Change item = change(changes, path);
                    item.indexStatus = item.workTreeStatus = "U";
                    item.conflict = true;
                    item.staged = false;
                    item.unstaged = true;
                }
                value.changes.addAll(changes.values());
                for (Change item : value.changes) if (item.staged) value.stagedCount++;
                value.clean = value.changes.isEmpty();
                return value;
            }
        }
    }

    /**
     * 提交已保存文件时实际会记录下来的更改；仅存在于索引的快照不予提供。
     * Changes that committing saved files would actually record; index-only snapshots are not
     * offered.
     */
    public Snapshot workingTreeStatus(File project) throws Exception {
        synchronized (LOCK) {
            Snapshot value = status(project);
            try (Git git = open(project); ObjectReader reader = git.getRepository().newObjectReader();
                    ObjectInserter.Formatter hashes = new ObjectInserter.Formatter()) {
                Repository repository = git.getRepository();
                ObjectId tree = repository.resolve("HEAD^{tree}");
                Map<String, DirCacheEntry> head = entryMap(tree == null ? DirCache.newInCore() : DirCache.read(reader, tree));
                DirCache index = repository.readDirCache();
                GitParticipation.Rules participation = GitParticipation.rules(repository);
                Map<String, Change> candidates = new TreeMap<String, Change>();
                for (Change change : value.changes) candidates.put(change.path, change);
                // 常规 status 已能发现普通改动。只有这些外部标志会隐藏已保存的字节。
                // Normal status already finds ordinary changes. Only these foreign flags can hide saved bytes.
                for (int i = 0; i < index.getEntryCount(); i++) {
                    DirCacheEntry entry = index.getEntry(i);
                    if (entry.isAssumeValid() || entry.isSkipWorkTree()) change(candidates, entry.getPathString());
                }
                Set<String> selected = new TreeSet<String>();
                for (Change change : candidates.values()) {
                    if (change.conflict) continue;
                    if (participation.excludes(change.path)
                            && !(head.containsKey(change.path) && index.getEntry(change.path) == null)) continue;
                    File file = checkedPath(repository.getWorkTree(), change.path);
                    if (!head.containsKey(change.path) && index.getEntry(change.path) == null
                            && (!file.exists() || file.isDirectory())) continue;
                    selected.add(change.path);
                }
                Map<String, DirCacheEntry> saved = savedEntries(repository, index, head, selected, hashes, false);
                value.changes = new ArrayList<Change>();
                value.stagedCount = 0;
                for (Change change : candidates.values()) {
                    if (change.conflict) { value.changes.add(change); continue; }
                    if (!selected.contains(change.path)) continue;
                    DirCacheEntry before = head.get(change.path), after = saved.get(change.path);
                    if (before == null && after == null) continue;
                    if (before != null && after != null && before.getRawMode() == after.getRawMode()
                            && before.getObjectId().equals(after.getObjectId())) continue;
                    change.indexStatus = "";
                    change.staged = false;
                    change.unstaged = true;
                    change.workTreeStatus = before == null ? "A" : after == null ? "D" : "M";
                    value.changes.add(change);
                }
                value.clean = value.changes.isEmpty();
                return value;
            }
        }
    }

    public String diff(File project, String path, boolean staged) throws Exception {
        synchronized (LOCK) {
            try (Git git = open(project)) {
                Repository repository = git.getRepository();
                if (path != null) checkedPath(repository.getWorkTree(), path);
                BoundedOutput output = new BoundedOutput();
                try (DiffFormatter formatter = new DiffFormatter(output); ObjectReader reader = repository.newObjectReader()) {
                    formatter.setRepository(repository);
                    formatter.setContext(3);
                    formatter.setBinaryFileThreshold(FILE_LIMIT);
                    if (path != null) formatter.setPathFilter(PathFilter.create(path));
                    AbstractTreeIterator before;
                    AbstractTreeIterator after;
                    if (staged) {
                        ObjectId tree = repository.resolve("HEAD^{tree}");
                        if (tree == null) before = new EmptyTreeIterator();
                        else {
                            CanonicalTreeParser parser = new CanonicalTreeParser();
                            parser.reset(reader, tree);
                            before = parser;
                        }
                        after = new DirCacheIterator(repository.readDirCache());
                    } else {
                        before = new DirCacheIterator(repository.readDirCache());
                        after = new FileTreeIterator(repository);
                    }
                    try {
                        formatter.format(formatter.scan(before, after));
                        formatter.flush();
                        if (!staged && path != null && git.status().addPath(path).call().getUntracked().contains(path))
                            untrackedDiff(repository.getWorkTree(), path, output);
                    } catch (DiffLimit reached) { output.truncated = true; }
                }
                String result = output.bytes.toString("UTF-8");
                if (output.truncated) result += "\n… 差异过长，已截断显示。\n";
                return result.length() == 0 ? "没有可显示的差异。" : result;
            }
        }
    }

    /**
     * 直接提交预览：从 HEAD(或空树)到已保存的文件，与索引内容无关。
     * The direct-commit preview: HEAD (or an empty tree) to the saved file, independent of index
     * contents.
     */
    public String diffWorkingTree(File project, String path) throws Exception {
        synchronized (LOCK) {
            try (Git git = open(project)) {
                Repository repository = git.getRepository();
                File saved = checkedPath(repository.getWorkTree(), path);
                ObjectId headTree = repository.resolve("HEAD^{tree}");
                DirCache index = repository.readDirCache();
                boolean hadFile = hasTreePath(repository, headTree, path);
                boolean stopTracking = GitParticipation.rules(repository).excludes(path)
                        && index.getEntry(path) == null && hadFile;
                BoundedOutput output = new BoundedOutput();
                try (DiffFormatter formatter = new DiffFormatter(output); ObjectReader reader = repository.newObjectReader()) {
                    formatter.setRepository(repository);
                    formatter.setContext(3);
                    formatter.setBinaryFileThreshold(FILE_LIMIT);
                    formatter.setPathFilter(PathFilter.create(path));
                    AbstractTreeIterator before = new EmptyTreeIterator();
                    if (headTree != null) {
                        CanonicalTreeParser parser = new CanonicalTreeParser();
                        parser.reset(reader, headTree);
                        before = parser;
                    }
                    AbstractTreeIterator after = stopTracking || (hadFile && saved.isDirectory())
                            ? new EmptyTreeIterator() : new FileTreeIterator(repository);
                    try {
                        formatter.format(formatter.scan(before, after));
                        formatter.flush();
                        if (!stopTracking && output.bytes.size() == 0 && !hadFile)
                            untrackedDiff(repository.getWorkTree(), path, output);
                    } catch (DiffLimit reached) { output.truncated = true; }
                }
                String result = output.bytes.toString("UTF-8");
                if (stopTracking) result = "此文件将停止跟踪，本地文件会保留。\n\n" + result;
                if (output.truncated) result += "\n… 差异过长，已截断显示。\n";
                return result.length() == 0 ? "没有可显示的差异。" : result;
            }
        }
    }

    private static boolean hasTreePath(Repository repository, ObjectId tree, String path) throws IOException {
        if (tree == null) return false;
        try (TreeWalk walk = TreeWalk.forPath(repository, path, tree)) {
            return walk != null && walk.getFileMode(0) != FileMode.TREE;
        }
    }

    public void stage(File project, String path) throws Exception {
        synchronized (LOCK) {
            try (Git git = open(project)) {
                Repository repository = git.getRepository();
                if (path != null) checkedPath(repository.getWorkTree(), path);
                checkWorkTreeLinks(repository.getWorkTree(), path);
                GitParticipation.Rules participation = GitParticipation.rules(repository);
                if (path != null && participation.excludes(path)
                        && !(checkedPath(repository.getWorkTree(), path).isDirectory() && participation.includesDescendant(path)))
                    throw new UserException("此文件或文件夹已设为不参与 Git，请先修改参与范围");
                Status status = git.status().call();
                DirCache stagedIndex = repository.readDirCache();
                java.util.Set<String> candidates = new java.util.TreeSet<String>();
                candidates.addAll(status.getUntracked());
                candidates.addAll(status.getModified());
                candidates.addAll(status.getMissing());
                candidates.addAll(status.getConflicting());
                org.eclipse.jgit.api.AddCommand add = git.add(), update = git.add().setUpdate(true);
                boolean any = false;
                for (String candidate : candidates) if (matches(candidate, path) && !participation.excludes(candidate)
                        && (stagedIndex.getEntry(candidate) != null || !participation.ignoredExternally(candidate, false))) {
                    checkedPath(repository.getWorkTree(), candidate);
                    add.addFilepattern(candidate);
                    update.addFilepattern(candidate);
                    any = true;
                }
                if (any) { add.call(); update.call(); }
            }
        }
    }

    public void unstage(File project, String path) throws Exception {
        synchronized (LOCK) {
            try (Git git = open(project)) {
                Repository repository = git.getRepository();
                if (path != null) checkedPath(repository.getWorkTree(), path);
                // 只从 HEAD 重建选中的索引路径。尚未有提交的 HEAD 同样适用。
                // Rebuild only the selected index paths from HEAD. This also handles an unborn HEAD.
                DirCache cache = repository.lockDirCache();
                try (ObjectReader reader = repository.newObjectReader()) {
                    Map<String, List<DirCacheEntry>> entries = new TreeMap<String, List<DirCacheEntry>>();
                    for (int i = 0; i < cache.getEntryCount(); i++) {
                        DirCacheEntry entry = cache.getEntry(i);
                        if (!matches(entry.getPathString(), path)) addEntry(entries, entry);
                    }
                    ObjectId tree = repository.resolve("HEAD^{tree}");
                    if (tree != null) {
                        DirCache head = DirCache.read(reader, tree);
                        for (int i = 0; i < head.getEntryCount(); i++) {
                            DirCacheEntry entry = head.getEntry(i);
                            if (matches(entry.getPathString(), path)) addEntry(entries, entry);
                        }
                    }
                    DirCacheBuilder builder = cache.builder();
                    for (List<DirCacheEntry> values : entries.values()) for (DirCacheEntry entry : values) builder.add(entry);
                    if (!builder.commit()) throw new UserException("无法保存 Git 暂存区");
                } finally { cache.unlock(); }
            }
        }
    }

    public void commit(File project, String message, String name, String email) throws Exception {
        synchronized (LOCK) {
            String body = text(message).trim();
            if (body.length() == 0) body = "...";
            String author = identity(name, false), address = identity(email, true);
            try (Git git = open(project)) {
                if (!git.getRepository().getRepositoryState().canCommit())
                    throw new UserException("仓库存在未完成操作或冲突，请先处理");
                Status status = git.status().call();
                if (status.getAdded().isEmpty() && status.getChanged().isEmpty() && status.getRemoved().isEmpty())
                    throw new UserException("暂存区没有可提交的修改");
                if (!status.getConflicting().isEmpty()) throw new UserException("请先处理 Git 冲突");
                GitParticipation.Rules participation = GitParticipation.rules(git.getRepository());
                for (String path : status.getAdded()) if (participation.excludes(path)) throw excludedStaged();
                for (String path : status.getChanged()) if (participation.excludes(path)) throw excludedStaged();
                git.commit().setMessage(body).setAuthor(author, address).setCommitter(author, address)
                        .setAll(false).setAllowEmpty(false).setSign(false).setNoVerify(true).call();
                StoredConfig config = git.getRepository().getConfig();
                // 显式身份只记在本地；仓库配置中不保存任何凭据。
                // Remember explicit identity locally; no credentials are stored in repository config.
                config.setString("user", null, "name", author);
                config.setString("user", null, "email", address);
                config.save();
            }
        }
    }

    /**
     * 只提交显式选中的已保存文件；无关的暂存快照仍留在索引中。
     * Commits only the explicitly selected saved files; unrelated staged snapshots remain in the
     * index.
     */
    public void commitSelected(File project, List<String> paths, String message, String name, String email) throws Exception {
        synchronized (LOCK) {
            String body = text(message).trim();
            if (body.length() == 0) body = "...";
            PersonIdent author = new PersonIdent(identity(name, false), identity(email, true));
            if (paths == null || paths.isEmpty()) throw new UserException("请选择要提交的文件");
            try (Git git = open(project)) {
                Repository repository = git.getRepository();
                requireSafe(repository);
                TreeSet<String> selected = new TreeSet<String>();
                for (String path : paths) {
                    checkedPath(repository.getWorkTree(), path);
                    selected.add(path);
                }
                DirCache index = repository.lockDirCache();
                Path recovery = null;
                boolean keepRecovery = false;
                try (ObjectReader reader = repository.newObjectReader(); ObjectInserter objects = repository.newObjectInserter()) {
                    if (index.hasUnmergedPaths()) throw new UserException("请先处理 Git 冲突");
                    Path indexPath = repository.getIndexFile().toPath();
                    byte[] original = Files.exists(indexPath) ? Files.readAllBytes(indexPath) : null;
                    Ref head = repository.exactRef(Constants.HEAD);
                    String targetRef = head != null && head.isSymbolic() ? head.getLeaf().getName() : Constants.HEAD;
                    ObjectId previous = head == null ? null : head.getObjectId();
                    ObjectId previousTree = previous == null ? null : repository.resolve(previous.name() + "^{tree}");
                    DirCache base = previousTree == null ? DirCache.newInCore() : DirCache.read(reader, previousTree);
                    Map<String, DirCacheEntry> committed = entryMap(base), indexed = entryMap(index);
                    Map<String, DirCacheEntry> replacements = savedEntries(repository, index, committed, selected, objects, true);
                    for (String path : selected) {
                        DirCacheEntry replacement = replacements.get(path);
                        if (replacement == null) { committed.remove(path); indexed.remove(path); }
                        else {
                            committed.put(path, new DirCacheEntry(replacement));
                            indexed.put(path, new DirCacheEntry(replacement));
                        }
                    }
                    requireNoPathConflicts(committed);
                    requireNoPathConflicts(indexed);
                    DirCache treeIndex = DirCache.newInCore();
                    fillIndex(treeIndex, committed);
                    ObjectId tree = treeIndex.writeTree(objects);
                    if (tree.equals(previousTree) || (previous == null && committed.isEmpty()))
                        throw new UserException("所选文件没有可提交的保存后修改");
                    CommitBuilder commit = new CommitBuilder();
                    commit.setTreeId(tree);
                    if (previous != null) commit.setParentId(previous);
                    commit.setAuthor(author);
                    commit.setCommitter(author);
                    commit.setMessage(body);
                    ObjectId next = objects.insert(commit);
                    // 所有对象写入失败都发生在索引或 HEAD 变更之前。
                    // All object failures precede changes to either the index or HEAD.
                    objects.flush();
                    fillIndex(index, indexed);
                    index.write();
                    // 在 index.lock 仍归我们时抓取确切的候选内容，绝不在释放之后。
                    // Capture our exact candidate while index.lock is still ours, never after releasing it.
                    byte[] candidate = Files.readAllBytes(new File(repository.getDirectory(), "index.lock").toPath());
                    recovery = Files.createTempFile(repository.getDirectory().toPath(), "jide-index-before-",
                            original == null ? ".missing" : ".index");
                    if (original != null) Files.write(recovery, original);
                    if (!index.commit()) throw new UserException("无法保存 Git 文件记录，尚未创建提交");
                    keepRecovery = true;
                    try {
                        Ref currentHead = repository.exactRef(Constants.HEAD);
                        String currentTarget = currentHead != null && currentHead.isSymbolic()
                                ? currentHead.getLeaf().getName() : Constants.HEAD;
                        if (!targetRef.equals(currentTarget)) throw new UserException("当前分支已改变，请刷新后重试");
                        RefUpdate update = repository.updateRef(targetRef);
                        update.setExpectedOldObjectId(previous == null ? ObjectId.zeroId() : previous);
                        update.setNewObjectId(next);
                        update.setRefLogIdent(author);
                        update.setRefLogMessage("commit: " + body.split("\n", 2)[0], false);
                        RefUpdate.Result result = update.update();
                        if (result != RefUpdate.Result.NEW && result != RefUpdate.Result.FAST_FORWARD
                                && result != RefUpdate.Result.FORCED)
                            throw new UserException("无法更新 Git 提交记录，分支可能正被其他操作使用");
                    } catch (Exception failure) {
                        // ref 写入可能已成功，之后才报出 I/O 错误。这种情况下不要回退它的索引。
                        // A ref write may succeed before an I/O error is reported. Do not undo its index in that case.
                        boolean published;
                        try { published = next.equals(repository.resolve(targetRef)); }
                        catch (Exception uncertain) {
                            throw new UserException("无法确认提交记录状态，请重新检查仓库；原文件记录备份：.git/" + recovery.getFileName());
                        }
                        if (!published) {
                            try { restoreDirectIndex(repository, candidate, original); }
                            catch (Exception rollback) {
                                throw new UserException("提交记录未更新，其他操作可能已修改 Git 文件记录；未覆盖其修改。"
                                        + "请重新检查仓库；原文件记录备份：.git/" + recovery.getFileName());
                            }
                            keepRecovery = false;
                            throw failure;
                        }
                    }
                    keepRecovery = false;
                    // 保存便利的默认值，绝不能把已完成的提交报成失败。
                    // Saving a convenience default must never report a completed commit as a failure.
                    try {
                        StoredConfig config = repository.getConfig();
                        config.setString("user", null, "name", author.getName());
                        config.setString("user", null, "email", author.getEmailAddress());
                        config.save();
                    // 提交已持久化。
                    // The commit is already durable.
                    } catch (IOException ignored) { }
                } finally {
                    index.unlock();
                    if (recovery != null && !keepRecovery) {
                        // 无害的恢复副本。
                        // Harmless recovery copy.
                        try { Files.deleteIfExists(recovery); } catch (IOException ignored) { }
                    }
                }
            }
        }
    }

    private static Map<String, DirCacheEntry> entryMap(DirCache index) {
        Map<String, DirCacheEntry> entries = new TreeMap<String, DirCacheEntry>();
        for (int i = 0; i < index.getEntryCount(); i++) {
            DirCacheEntry entry = index.getEntry(i);
            entries.put(entry.getPathString(), new DirCacheEntry(entry));
        }
        return entries;
    }

    private static void fillIndex(DirCache index, Map<String, DirCacheEntry> entries) {
        DirCacheBuilder builder = index.builder();
        for (DirCacheEntry entry : entries.values()) builder.add(entry);
        builder.finish();
    }

    private static void requireNoPathConflicts(Map<String, DirCacheEntry> entries) throws IOException {
        for (String path : entries.keySet()) {
            for (int slash = path.lastIndexOf('/'); slash >= 0; slash = path.lastIndexOf('/', slash - 1))
                if (entries.containsKey(path.substring(0, slash)))
                    throw new UserException("所选文件与未选文件的路径冲突，请同时选择相关删除或新增文件");
        }
    }

    private static Map<String, DirCacheEntry> savedEntries(Repository repository, DirCache index,
            Map<String, DirCacheEntry> head, Set<String> selected, ObjectInserter objects, boolean persist) throws IOException {
        GitParticipation.Rules participation = GitParticipation.rules(repository);
        Map<String, DirCacheEntry> replacements = new TreeMap<String, DirCacheEntry>();
        Set<String> toRead = new TreeSet<String>();
        for (String path : selected) {
            File file = checkedPath(repository.getWorkTree(), path);
            DirCacheEntry tracked = head.get(path), staged = index.getEntry(path);
            if ((tracked != null && !regularMode(tracked.getFileMode()))
                    || (staged != null && !regularMode(staged.getFileMode())))
                throw new UserException("所选路径不是普通文件，不支持符号链接或子模块");
            if (participation.excludes(path)) {
                if (tracked == null || staged != null)
                    throw new UserException("此文件或文件夹已设为不参与 Git，请先修改参与范围");
                // 应用参与设置会有意移除此跟踪条目，但保留本地字节。
                // Applying participation settings intentionally removes this tracked entry but retains local bytes.
                replacements.put(path, null);
            } else if (!Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS) || file.isDirectory()) {
                if (tracked == null && staged == null) throw new UserException("请选择明确的文件路径，文件夹不会自动递归提交");
                replacements.put(path, null);
            } else {
                if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS))
                    throw new UserException("所选路径不是普通文件");
                toRead.add(path);
            }
        }
        if (toRead.isEmpty()) return replacements;
        try (TreeWalk walk = new TreeWalk(repository)) {
            int indexTree = walk.addTree(new DirCacheIterator(index));
            FileTreeIterator files = new FileTreeIterator(repository);
            files.setWalkIgnoredDirectories(true);
            int workTree = walk.addTree(files);
            files.setDirCacheIterator(walk, indexTree);
            walk.setOperationType(TreeWalk.OperationType.CHECKIN_OP);
            walk.setFilter(PathFilterGroup.createFromStrings(toRead));
            walk.setRecursive(true);
            while (walk.next()) {
                String path = walk.getPathString();
                if (!toRead.contains(path)) continue;
                FileTreeIterator saved = walk.getTree(workTree, FileTreeIterator.class);
                if (saved == null || !regularMode(walk.getFileMode(workTree)))
                    throw new UserException("所选文件已改变，请保存并刷新后重试");
                if (!head.containsKey(path) && index.getEntry(path) == null
                        && (saved.isEntryIgnored() || participation.ignoredExternally(path, false)))
                    throw new UserException("所选文件已被 Git 忽略，请先修改忽略设置");
                checkedPath(repository.getWorkTree(), path);
                DirCacheEntry replacement = new DirCacheEntry(path);
                replacement.setFileMode(saved.getIndexFileMode(walk.getTree(indexTree, DirCacheIterator.class)));
                replacement.setLength(saved.getEntryLength());
                replacement.setLastModified(saved.getEntryLastModifiedInstant());
                long length = saved.getEntryContentLength();
                try (InputStream input = saved.openEntryStream()) {
                    replacement.setObjectId(persist ? objects.insert(Constants.OBJ_BLOB, length, input)
                            : objects.idFor(Constants.OBJ_BLOB, length, input));
                }
                replacements.put(path, replacement);
            }
        }
        if (!replacements.keySet().containsAll(selected))
            throw new UserException("所选文件已改变，请保存并刷新后重试");
        return replacements;
    }

    private static boolean regularMode(FileMode mode) {
        return FileMode.REGULAR_FILE.equals(mode) || FileMode.EXECUTABLE_FILE.equals(mode);
    }

    private static void restoreDirectIndex(Repository repository, byte[] candidate, byte[] original) throws IOException {
        File target = repository.getIndexFile();
        LockFile lock = new LockFile(target);
        if (!lock.lock()) throw new IOException("Cannot lock index for recovery");
        try {
            // 自我们提交索引以来，另一个 Git 进程可能已写入。绝不能覆盖它的版本。
            // Another Git process may have written since our index commit. Its version must never be overwritten.
            if (!target.isFile() || !Arrays.equals(candidate, Files.readAllBytes(target.toPath())))
                throw new IOException("Index changed since direct commit");
            if (original == null) Files.delete(target.toPath());
            else {
                lock.setFSync(true);
                lock.write(original);
                if (!lock.commit()) throw new IOException("Cannot restore index");
            }
        } finally { lock.unlock(); }
    }

    public List<Commit> history(File project, int limit) throws Exception {
        synchronized (LOCK) {
            try (Git git = open(project)) {
                List<Commit> values = new ArrayList<Commit>();
                if (git.getRepository().resolve(Constants.HEAD) == null) return values;
                for (RevCommit entry : git.log().setMaxCount(Math.max(1, limit)).call()) {
                    Commit value = new Commit();
                    value.id = entry.name();
                    value.author = entry.getAuthorIdent().getName();
                    value.message = entry.getFullMessage();
                    value.time = ((long) entry.getCommitTime()) * 1000L;
                    values.add(value);
                }
                return values;
            }
        }
    }

    public List<Branch> branches(File project) throws Exception {
        synchronized (LOCK) {
            try (Git git = open(project)) {
                List<Branch> values = new ArrayList<Branch>();
                String current = git.getRepository().getFullBranch();
                for (Ref ref : git.branchList().setListMode(org.eclipse.jgit.api.ListBranchCommand.ListMode.ALL).call()) {
                    boolean remote = ref.getName().startsWith(Constants.R_REMOTES);
                    if (remote && (!ref.getName().startsWith(Constants.R_REMOTES + "origin/") || ref.isSymbolic())) continue;
                    Branch value = new Branch();
                    value.name = Repository.shortenRefName(ref.getName());
                    value.current = ref.getName().equals(current);
                    value.remote = remote;
                    values.add(value);
                }
                return values;
            }
        }
    }

    /**
     * 只更新 origin 跟踪引用；从不合并或删除本地分支。
     * Updates only origin tracking references; never merges or deletes a local branch.
     */
    public void fetch(File project, String username, char[] password, ProgressMonitor progress) throws Exception {
        fetch(project, null, username, password, progress);
    }

    /**
     * 将选中的凭据绑定到调用方读到的 origin URL。
     * Binds the selected credentials to the origin URL read by the caller.
     */
    public void fetch(File project, String expectedOrigin, String username, char[] password, ProgressMonitor progress) throws Exception {
        synchronized (LOCK) {
            ProgressMonitor monitor = monitor(progress);
            checkCancelled(monitor);
            try (Git git = open(project)) {
                Repository repository = git.getRepository();
                requireSafe(repository);
                String url = remote(repository, expectedOrigin);
                secureNetworkConfig(repository.getConfig());
                UsernamePasswordCredentialsProvider credentials = credentials(username, password);
                try {
                    try {
                        network(git.fetch().setRemote(url)
                                .setRefSpecs(new RefSpec("+refs/heads/*:refs/remotes/origin/*"))
                                .setRemoveDeletedRefs(true).setTagOpt(org.eclipse.jgit.transport.TagOpt.NO_TAGS)
                                .setProgressMonitor(monitor)
                                .setRecurseSubmodules(org.eclipse.jgit.lib.SubmoduleConfig.FetchRecurseSubmodulesMode.NO), credentials, url).call();
                    } catch (Exception failure) {
                        checkCancelled(monitor);
                        throw networkFailure();
                    }
                    checkCancelled(monitor);
                } finally { credentials.clear(); }
            }
        }
    }

    /**
     * 只删除已合并的本地分支，保留当前分支及其文件。
     * Deletes only an already merged local branch, retaining the current branch and its files.
     */
    public void deleteBranch(File project, String name) throws Exception {
        synchronized (LOCK) {
            String branch = branchName(name);
            try (Git git = open(project)) {
                Repository repository = git.getRepository();
                requireSafe(repository);
                if (repository.exactRef(Constants.R_HEADS + branch) == null) throw new UserException("本地分支不存在");
                if ((Constants.R_HEADS + branch).equals(repository.getFullBranch())) throw new UserException("不能删除当前分支，请先切换分支");
                try { git.branchDelete().setBranchNames(Constants.R_HEADS + branch).setForce(false).call(); }
                catch (org.eclipse.jgit.api.errors.NotMergedException unmerged) {
                    throw new UserException("分支包含尚未合并的提交，无法安全删除");
                } catch (org.eclipse.jgit.api.errors.CannotDeleteCurrentBranchException current) {
                    throw new UserException("不能删除当前分支，请先切换分支");
                }
            }
        }
    }

    /**
     * 在 HEAD 处创建本地 ref，不改动当前分支、索引或工作区。
     * Creates a local ref at HEAD without changing the current branch, index or working tree.
     */
    public void createBranch(File project, String name) throws Exception {
        synchronized (LOCK) {
            String branch = branchName(name);
            try (Git git = open(project)) {
                requireSafe(git.getRepository());
                if (git.getRepository().resolve(Constants.HEAD) == null) throw new UserException("请先创建首次提交");
                if (git.getRepository().exactRef(Constants.R_HEADS + branch) != null)
                    throw new UserException("本地分支已经存在，请使用其他名称");
                git.branchCreate().setName(branch).call();
            }
        }
    }

    public void checkout(File project, String name) throws Exception {
        synchronized (LOCK) {
            String branch = branchName(name);
            try (Git git = open(project)) {
                requireClean(git);
                if (git.getRepository().exactRef(Constants.R_HEADS + branch) == null)
                    throw new UserException("本地分支不存在");
                requireParticipatingTarget(git.getRepository(), git.getRepository().resolve(Constants.R_HEADS + branch));
                git.checkout().setName(branch).call();
            }
        }
    }

    public void setRemote(File project, String httpsURL) throws Exception {
        synchronized (LOCK) {
            String url = httpsUrl(httpsURL);
            try (Git git = open(project)) {
                requireSafe(git.getRepository());
                StoredConfig config = git.getRepository().getConfig();
                config.setStringList("remote", "origin", "url", Collections.singletonList(url));
                config.unset("remote", "origin", "pushurl");
                config.setString("remote", "origin", "fetch", "+refs/heads/*:refs/remotes/origin/*");
                config.save();
            }
        }
    }

    /**
     * 先克隆，再原子地替换当前工程，同时保留可恢复的备份。
     * Clones first, then atomically replaces the current project while retaining a recoverable backup.
     */
    public CloneResult cloneIntoProject(String httpsURL, File current, String username, char[] password,
            ProgressMonitor progress) throws Exception {
        return new GitProjectClone().cloneIntoProject(httpsURL, current, username, password, progress);
    }

    public void cloneRepository(String httpsURL, File destination, String username, char[] password,
            ProgressMonitor progress) throws Exception {
        synchronized (LOCK) {
            String url = httpsUrl(httpsURL);
            ProgressMonitor monitor = monitor(progress);
            checkCancelled(monitor);
            if (destination == null) throw new UserException("请选择克隆目标目录");
            Path requested = destination.toPath().toAbsolutePath();
            Path requestedParent = requested.getParent(), name = requested.getFileName();
            if (requestedParent == null || name == null || ".".equals(name.toString()) || "..".equals(name.toString()))
                throw new UserException("克隆目标目录名称无效");
            // /sdcard 是常见的 Android 存储别名。只解析已存在的父目录：
            // 解析最后一段会掩盖目标位置既有的符号链接。
            // /sdcard is a normal Android storage alias. Resolve the existing parent only:
            // resolving the final component would hide a pre-existing destination symlink.
            Path parent = requestedParent.toFile().getCanonicalFile().toPath();
            if (!Files.isDirectory(parent)) throw new UserException("克隆目标的父目录不存在");
            noSymbolicComponents(parent);
            Path target = parent.resolve(name.toString());
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) throw new UserException("克隆目标已经存在，请使用新的目录名");
            secureNetworkConfig(SystemReader.getInstance().getUserConfig());
            UsernamePasswordCredentialsProvider credentials = credentials(username, password);
            // 原子地声明归属：失败时只能清理这个新建的目标。
            // Atomic ownership claim: failures may only clean up this newly created destination.
            try { Files.createDirectory(target); }
            catch (Exception failure) { credentials.clear(); throw failure; }
            boolean complete = false;
            try {
                try (Git git = network(Git.cloneRepository().setURI(url).setDirectory(target.toFile())
                        .setFs(GitEnvironment.fileSystem()).setCloneSubmodules(false).setProgressMonitor(monitor), credentials).call()) {
                    checkCancelled(monitor);
                    StoredConfig config = git.getRepository().getConfig();
                    config.setBoolean("core", null, "filemode", false);
                    config.setBoolean("core", null, "symlinks", false);
                    config.save();
                }
                complete = true;
            } catch (Exception error) {
                checkCancelled(monitor);
                throw networkFailure();
            } finally {
                credentials.clear();
                if (!complete) deleteOwnedTree(target);
            }
        }
    }

    public void pull(File project, String username, char[] password, ProgressMonitor progress) throws Exception {
        pull(project, null, username, password, progress);
    }

    /**
     * 将选中的凭据绑定到调用方读到的 origin URL。
     * Binds the selected credentials to the origin URL read by the caller.
     */
    public void pull(File project, String expectedOrigin, String username, char[] password, ProgressMonitor progress) throws Exception {
        synchronized (LOCK) {
            ProgressMonitor monitor = monitor(progress);
            checkCancelled(monitor);
            try (Git git = open(project)) {
                Repository repository = git.getRepository();
                String url = remote(repository, expectedOrigin);
                requireClean(git);
                String current = currentBranch(repository);
                String remoteBranch = upstream(repository, current);
                secureNetworkConfig(repository.getConfig());
                UsernamePasswordCredentialsProvider credentials = credentials(username, password);
                try {
                    String tracking = Constants.R_REMOTES + "origin/" + remoteBranch;
                    org.eclipse.jgit.transport.FetchResult fetched;
                    try {
                        fetched = network(git.fetch().setRemote(url)
                                .setRefSpecs(new RefSpec("+" + Constants.R_HEADS + remoteBranch + ":" + tracking))
                                .setProgressMonitor(monitor)
                                .setRecurseSubmodules(org.eclipse.jgit.lib.SubmoduleConfig.FetchRecurseSubmodulesMode.NO), credentials, url).call();
                    } catch (Exception failure) {
                        checkCancelled(monitor);
                        throw networkFailure();
                    }
                    checkCancelled(monitor);
                    Ref advertised = fetched.getAdvertisedRef(Constants.R_HEADS + remoteBranch);
                    ObjectId target = advertised == null ? null : advertised.getObjectId();
                    if (target == null) throw new UserException("远端分支不存在，无法拉取");
                    requireParticipatingTarget(repository, target);
                    org.eclipse.jgit.api.MergeResult result = git.merge().include(target)
                            .setFastForward(MergeCommand.FastForwardMode.FF_ONLY).setProgressMonitor(monitor).call();
                    checkCancelled(monitor);
                    if (!result.getMergeStatus().isSuccessful()) throw new UserException("无法快进拉取，本地和远端分支已经分叉");
                } finally { credentials.clear(); }
            }
        }
    }

    /**
     * 在检查推送目标缺少哪些提交之前，刷新 origin 跟踪引用。
     * Refreshes origin tracking refs before checking for commits absent from the push target.
     */
    public boolean hasUnpushedCommits(File project, String expectedOrigin, String username, char[] password,
            ProgressMonitor progress) throws Exception {
        synchronized (LOCK) {
            ProgressMonitor monitor = monitor(progress);
            checkCancelled(monitor);
            try (Git git = open(project)) {
                Repository repository = git.getRepository();
                requireSafe(repository);
                String current = currentBranch(repository);
                String target = upstream(repository, current);
                String url = remote(repository, expectedOrigin);
                ObjectId head = repository.resolve(Constants.HEAD);
                if (head == null) return false;
                fetch(project, url, username, password, monitor);
                repository.getRefDatabase().refresh();
                checkCancelled(monitor);
                Ref tracking = repository.exactRef(Constants.R_REMOTES + "origin/" + target);
                ObjectId remoteHead = tracking == null ? null : tracking.getObjectId();
                return hasUnpushedCommits(repository, head, remoteHead, monitor);
            }
        }
    }

    private static boolean hasUnpushedCommits(Repository repository, ObjectId head, ObjectId remoteHead,
            ProgressMonitor monitor) throws IOException {
        checkCancelled(monitor);
        if (head == null) return false;
        if (remoteHead == null) return true;
        if (head.equals(remoteHead)) return false;
        try (RevWalk walk = new RevWalk(repository)) {
            walk.markStart(walk.parseCommit(head));
            walk.markUninteresting(walk.parseCommit(remoteHead));
            boolean unpushed = walk.next() != null;
            checkCancelled(monitor);
            return unpushed;
        }
    }

    public void push(File project, String username, char[] password, ProgressMonitor progress) throws Exception {
        push(project, null, username, password, progress);
    }

    /**
     * 将选中的凭据绑定到调用方读到的 origin URL。
     * Binds the selected credentials to the origin URL read by the caller.
     */
    public void push(File project, String expectedOrigin, String username, char[] password, ProgressMonitor progress) throws Exception {
        synchronized (LOCK) {
            ProgressMonitor monitor = monitor(progress);
            checkCancelled(monitor);
            try (Git git = open(project)) {
                Repository repository = git.getRepository();
                requireSafe(repository);
                String current = currentBranch(repository);
                String target = upstream(repository, current);
                String url = remote(repository, expectedOrigin);
                if (repository.resolve(Constants.HEAD) == null) throw new UserException("请先创建首次提交");
                String trackingName = Constants.R_REMOTES + "origin/" + target;
                Ref previousTracking = repository.exactRef(trackingName);
                ObjectId previousTrackingHead = previousTracking == null ? null : previousTracking.getObjectId();
                secureNetworkConfig(repository.getConfig());
                UsernamePasswordCredentialsProvider credentials = credentials(username, password);
                boolean received = false;
                ObjectId published = null;
                try {
                    Iterable<PushResult> results = network(git.push().setRemote(url).setForce(false)
                            .setRefSpecs(new RefSpec(Constants.R_HEADS + current + ":" + Constants.R_HEADS + target))
                            .setProgressMonitor(monitor), credentials, url).call();
                    for (PushResult result : results) for (RemoteRefUpdate update : result.getRemoteUpdates()) {
                        received = true;
                        if (update.getStatus() != RemoteRefUpdate.Status.OK && update.getStatus() != RemoteRefUpdate.Status.UP_TO_DATE)
                            throw new PushRejected();
                        if ((Constants.R_HEADS + target).equals(update.getRemoteName())) published = update.getNewObjectId();
                    }
                } catch (PushRejected rejected) {
                    throw new UserException("推送被远端拒绝，请先拉取并检查分支权限");
                } catch (Exception failure) {
                    checkCancelled(monitor);
                    throw networkFailure();
                } finally { credentials.clear(); }
                checkCancelled(monitor);
                if (!received) throw new UserException("远端没有返回推送结果");
                if (published != null) {
                    // 直接以 URL 推送时没有远端名映射，JGit 无法自行刷新此缓存。
                    // 保留外部已刷新的 ref，绝不把成功的推送变成缓存写入失败。
                    // A URL-bound push has no remote-name mapping for JGit to refresh this cache itself.
                    // Retain an externally refreshed ref, and never turn an accepted push into a cache-write failure.
                    try {
                        RefUpdate tracking = repository.updateRef(trackingName, true);
                        tracking.setExpectedOldObjectId(previousTrackingHead == null ? ObjectId.zeroId() : previousTrackingHead);
                        tracking.setNewObjectId(published);
                        tracking.setForceUpdate(true);
                        tracking.update();
                    // 后续的 fetch 可以重建远程跟踪缓存。
                    // A later fetch can rebuild the remote tracking cache.
                    } catch (IOException ignored) { }
                }
                StoredConfig config = repository.getConfig();
                config.setString("branch", current, "remote", "origin");
                config.setString("branch", current, "merge", Constants.R_HEADS + target);
                config.save();
            }
        }
    }

    static Git open(File project) throws Exception {
        File root = projectRoot(project), directory = new File(root, ".git");
        if (!Files.exists(directory.toPath(), LinkOption.NOFOLLOW_LINKS)) throw new RepositoryNotFoundException(root);
        if (!directory.isDirectory() || Files.isSymbolicLink(directory.toPath()))
            throw new UserException("项目 Git 目录无效，不支持外部 gitdir 或符号链接");
        checkMetadata(root, directory.toPath());
        Repository repository = new FileRepositoryBuilder().setGitDir(directory).setWorkTree(root)
                .setFS(GitEnvironment.fileSystem()).setMustExist(true).build();
        // 这些设置只保存在内存中；打开仓库从不改写其配置。
        // Preserve these settings in memory only; opening a repository never rewrites its config.
        repository.getConfig().setInt("gc", null, "auto", 0);
        repository.getConfig().setInt("gc", null, "autoPackLimit", 0);
        repository.getConfig().setBoolean("gc", null, "autoDetach", false);
        repository.getConfig().setBoolean("commit", null, "gpgsign", false);
        return new Git(repository);
    }

    static File projectRoot(File project) throws IOException {
        if (project == null) throw new UserException("请选择项目目录");
        File root = project.getCanonicalFile();
        if (!root.isDirectory()) throw new UserException("项目目录不存在");
        return root;
    }

    private static void checkMetadata(File root, Path directory) throws Exception {
        rejectLinks(directory);
        Path alternates = directory.resolve("objects/info/alternates");
        if (Files.exists(alternates) && Files.size(alternates) != 0) throw new UserException("不支持引用项目外部对象目录的仓库");
        Path configPath = directory.resolve("config");
        if (Files.isRegularFile(configPath)) {
            if (Files.size(configPath) > FILE_LIMIT) throw new UserException("Git 配置过大");
            Config config = new Config();
            config.fromText(new String(Files.readAllBytes(configPath), StandardCharsets.UTF_8));
            if (config.getStringList("include", null, "path").length != 0 || !config.getSubsections("includeIf").isEmpty())
                throw new UserException("不支持引用外部配置文件的仓库");
            String workTree = config.getString("core", null, "worktree");
            if (workTree != null) {
                File configured = new File(workTree);
                if (!configured.isAbsolute()) configured = new File(directory.toFile(), workTree);
                if (!root.equals(configured.getCanonicalFile())) throw new UserException("Git 工作区超出项目范围");
            }
            for (String name : config.getSubsections("filter")) for (String command : new String[] {"clean", "smudge", "process"})
                if (config.getString("filter", name, command) != null)
                    throw new UserException("此仓库需要外部 Git 文件过滤器，JIDE 暂不支持");
        }
    }

    private static void rejectLinks(Path path) throws IOException {
        if (Files.isSymbolicLink(path)) throw new UserException("Git 操作不支持符号链接路径");
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) try (DirectoryStream<Path> children = Files.newDirectoryStream(path)) {
            for (Path child : children) rejectLinks(child);
        }
    }

    static void noSymbolicComponents(Path path) throws IOException {
        Path value = path.toAbsolutePath();
        for (Path current = value; current != null; current = current.getParent())
            if (Files.isSymbolicLink(current)) throw new UserException("Git 操作不支持符号链接路径");
    }

    static File checkedPath(File root, String path) throws IOException {
        if (path == null || path.length() == 0 || path.indexOf('\\') >= 0 || path.indexOf('\0') >= 0
                || path.indexOf('\r') >= 0 || path.indexOf('\n') >= 0 || path.startsWith("/"))
            throw new UserException("Git 文件路径无效");
        for (String part : path.split("/", -1))
            if (part.length() == 0 || ".".equals(part) || "..".equals(part) || ".git".equalsIgnoreCase(part))
                throw new UserException("Git 文件路径超出项目范围");
        File target = new File(root, path);
        String prefix = root.getCanonicalPath() + File.separator;
        if (!target.getCanonicalPath().startsWith(prefix)) throw new UserException("Git 文件路径超出项目范围");
        Path current = target.toPath();
        while (current != null && !current.equals(root.toPath())) {
            if (Files.isSymbolicLink(current)) throw new UserException("Git 操作不支持符号链接路径");
            current = current.getParent();
        }
        return target;
    }

    private static void checkWorkTreeLinks(File root, String path) throws IOException {
        if (path != null) { rejectLinks(checkedPath(root, path).toPath()); return; }
        try (DirectoryStream<Path> children = Files.newDirectoryStream(root.toPath())) {
            for (Path child : children) if (!".git".equals(child.getFileName().toString())) rejectLinks(child);
        }
    }

    private static void requireSafe(Repository repository) throws IOException {
        if (repository.getRepositoryState() != RepositoryState.SAFE)
            throw new UserException("仓库存在未完成操作或冲突，请先处理");
    }

    private static void requireClean(Git git) throws Exception {
        requireSafe(git.getRepository());
        Status status = git.status().call();
        GitParticipation.Rules participation = GitParticipation.rules(git.getRepository());
        boolean clean = status.getAdded().isEmpty() && status.getChanged().isEmpty() && status.getRemoved().isEmpty()
                && status.getModified().isEmpty() && status.getMissing().isEmpty() && status.getConflicting().isEmpty();
        if (clean) for (String path : status.getUntracked()) if (!participation.excludes(path)
                && !participation.ignoredExternally(path, false)) { clean = false; break; }
        if (!clean) throw new UserException("存在本地修改，请先提交或处理工作区修改");
    }

    private static UserException excludedStaged() {
        return new UserException("暂存区含不参与 Git 的文件，请先取消暂存或恢复其参与设置");
    }

    /**
     * 绝不让分支操作覆盖或重新引入本地已排除的路径。
     * Never let branch operations overwrite or reintroduce a locally excluded path.
     */
    private static void requireParticipatingTarget(Repository repository, ObjectId commit) throws IOException {
        GitParticipation.Rules participation = GitParticipation.rules(repository);
        if (participation.paths.isEmpty() || commit == null) return;
        ObjectId tree = repository.resolve(commit.name() + "^{tree}");
        try (TreeWalk walk = new TreeWalk(repository)) {
            walk.addTree(tree);
            walk.setRecursive(true);
            while (walk.next()) {
                String path = walk.getPathString();
                if (participation.overlaps(path)) throw new UserException("目标分支包含不参与 Git 的路径，请先恢复其参与设置后重试");
            }
        }
    }

    private static String branchName(String value) throws IOException {
        String name = text(value).trim();
        if (name.length() == 0 || name.startsWith("-") || name.startsWith("refs/") || "HEAD".equals(name)
                || !Repository.isValidRefName(Constants.R_HEADS + name)) throw new UserException("Git 分支名称无效");
        return name;
    }

    private static String currentBranch(Repository repository) throws IOException {
        String full = repository.getFullBranch();
        if (full == null || !full.startsWith(Constants.R_HEADS)) throw new UserException("当前处于游离 HEAD，请先切换本地分支");
        return branchName(full.substring(Constants.R_HEADS.length()));
    }

    private static String upstream(Repository repository, String branch) throws IOException {
        Config config = repository.getConfig();
        String remote = config.getString("branch", branch, "remote");
        String merge = config.getString("branch", branch, "merge");
        if (remote != null && !"origin".equals(remote)) throw new UserException("当前分支的上游不是 origin，请检查分支配置");
        if (merge == null) return branch;
        if (!merge.startsWith(Constants.R_HEADS)) throw new UserException("当前分支的上游配置无效");
        return branchName(merge.substring(Constants.R_HEADS.length()));
    }

    private static String remote(Repository repository) throws IOException {
        String[] urls = repository.getConfig().getStringList("remote", "origin", "url");
        if (urls.length != 1) throw new UserException("请先配置唯一的 HTTPS origin 远端地址");
        return httpsUrl(urls[0]);
    }

    private static String remote(Repository repository, String expectedOrigin) throws IOException {
        String url = remote(repository);
        if (expectedOrigin != null && !url.equals(httpsUrl(expectedOrigin)))
            throw new UserException("origin 远端地址已改变，请重新读取 Git 配置后重试");
        return url;
    }

    private static String httpsUrl(String value) throws IOException {
        try {
            String text = text(value).trim();
            URI uri = new URI(text);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getHost().length() == 0
                    || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || uri.getRawPath() == null || uri.getRawPath().length() <= 1 || uri.getPort() == 0 || uri.getPort() > 65535
                    || text.indexOf('\\') >= 0 || text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0)
                throw new IOException();
            return uri.toASCIIString();
        } catch (Exception invalid) { throw new UserException("请输入不含账号、密码或查询参数的 HTTPS 仓库地址"); }
    }

    private static void secureNetworkConfig(StoredConfig config) {
        for (String section : new String[] {"http", "url"}) {
            for (String subsection : new ArrayList<String>(config.getSubsections(section))) config.unsetSection(section, subsection);
            config.unsetSection(section, null);
        }
        config.setString("http", null, "followRedirects", "false");
        config.setBoolean("http", null, "sslVerify", true);
    }

    private static <T extends TransportCommand<T, ?>> T network(T command, UsernamePasswordCredentialsProvider credentials) {
        return network(command, credentials, null);
    }

    private static <T extends TransportCommand<T, ?>> T network(T command, UsernamePasswordCredentialsProvider credentials,
            String expectedUrl) {
        command.setCredentialsProvider(credentials);
        command.setTimeout(30);
        command.setTransportConfigCallback(transport -> {
            if (!(transport instanceof TransportHttp) || !"https".equalsIgnoreCase(transport.getURI().getScheme()))
                throw new IllegalArgumentException("Git 仅支持 HTTPS 远端");
            if (expectedUrl != null && !expectedUrl.equals(transport.getURI().toASCIIString()))
                throw new IllegalArgumentException("Git 远端地址在执行前发生改变");
            transport.setTimeout(30);
        });
        return command;
    }

    private static UsernamePasswordCredentialsProvider credentials(String user, char[] password) throws IOException {
        String name = text(user).trim();
        if (name.indexOf('\r') >= 0 || name.indexOf('\n') >= 0 || name.indexOf(':') >= 0) throw new UserException("Git 用户名无效");
        // JGit 拥有并负责清空这份副本。调用方仍拥有自己的原始 char[]。
        // JGit owns and clears this copy. Caller retains ownership of its original char[].
        return new UsernamePasswordCredentialsProvider(name, password == null ? new char[0] : password.clone());
    }

    private static ProgressMonitor monitor(ProgressMonitor progress) { return progress == null ? NullProgressMonitor.INSTANCE : progress; }
    private static void checkCancelled(ProgressMonitor monitor) throws InterruptedIOException {
        if (monitor.isCancelled() || Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Git 操作已取消");
    }
    private static IOException networkFailure() { return new UserException("Git 网络操作失败，请检查连接、凭据和远端状态"); }
    private static final class PushRejected extends IOException { }
    private static String text(String value) { return value == null ? "" : value; }
    private static String identity(String value, boolean email) throws IOException {
        String text = text(value).trim();
        if (text.length() == 0 || text.length() > 200 || text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0
                || text.indexOf('<') >= 0 || text.indexOf('>') >= 0 || text.indexOf('\0') >= 0
                || (email && (text.indexOf('@') <= 0 || text.endsWith("@") || text.indexOf(' ') >= 0)))
            throw new UserException(email ? "请输入有效的 Git 提交邮箱" : "请输入有效的 Git 提交者姓名");
        return text;
    }
    private static void mark(Map<String, Change> changes, Set<String> paths, String status, boolean staged) {
        for (String path : paths) {
            Change item = change(changes, path);
            if (staged) { item.indexStatus = status; item.staged = true; }
            else { item.workTreeStatus = status; item.unstaged = true; }
        }
    }
    private static Change change(Map<String, Change> changes, String path) {
        Change value = changes.get(path);
        if (value == null) { value = new Change(); value.path = path; changes.put(path, value); }
        return value;
    }
    private static boolean matches(String entry, String selected) { return selected == null || entry.equals(selected) || entry.startsWith(selected + "/"); }
    private static void addEntry(Map<String, List<DirCacheEntry>> entries, DirCacheEntry value) {
        List<DirCacheEntry> list = entries.get(value.getPathString());
        if (list == null) { list = new ArrayList<DirCacheEntry>(); entries.put(value.getPathString(), list); }
        list.add(value);
    }
    private static void untrackedDiff(File root, String path, BoundedOutput output) throws IOException {
        File file = checkedPath(root, path);
        if (!file.isFile()) return;
        if (file.length() > FILE_LIMIT) { output.write("文件过大，未显示完整差异。\n".getBytes(StandardCharsets.UTF_8)); return; }
        ByteArrayOutputStream contents = new ByteArrayOutputStream();
        try (InputStream input = Files.newInputStream(file.toPath())) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (contents.size() + count > FILE_LIMIT) {
                    output.write("文件过大，未显示完整差异。\n".getBytes(StandardCharsets.UTF_8));
                    return;
                }
                contents.write(buffer, 0, count);
            }
        }
        byte[] bytes = contents.toByteArray();
        if (RawText.isBinary(bytes)) { output.write("二进制文件，无法显示文本差异。\n".getBytes(StandardCharsets.UTF_8)); return; }
        output.write(("--- /dev/null\n+++ b/" + path + "\n").getBytes(StandardCharsets.UTF_8));
        RawText content = new RawText(bytes);
        output.write(("@@ -0,0 +1," + content.size() + " @@\n").getBytes(StandardCharsets.UTF_8));
        for (int i = 0; i < content.size(); i++) output.write(("+" + content.getString(i) + "\n").getBytes(StandardCharsets.UTF_8));
    }
    static void deleteOwnedTree(Path root) throws IOException {
        // 从不跟随符号链接，包括请求执行期间被换成符号链接的目标。
        // Never follows symlinks, including a target replaced by a symlink while the request runs.
        if (Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) try (DirectoryStream<Path> children = Files.newDirectoryStream(root)) {
            for (Path child : children) deleteOwnedTree(child);
        }
        Files.deleteIfExists(root);
    }
    private static final class DiffLimit extends IOException { }
    private static final class BoundedOutput extends OutputStream {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        boolean truncated;
        @Override public void write(int value) throws IOException {
            if (bytes.size() >= DIFF_LIMIT) throw new DiffLimit();
            bytes.write(value);
        }
        @Override public void write(byte[] value, int offset, int length) throws IOException {
            int remaining = DIFF_LIMIT - bytes.size();
            bytes.write(value, offset, Math.min(length, remaining));
            if (length > remaining) throw new DiffLimit();
        }
    }
}
