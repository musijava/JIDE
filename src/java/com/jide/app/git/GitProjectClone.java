package com.jide.app.git;

import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import org.eclipse.jgit.lib.NullProgressMonitor;
import org.eclipse.jgit.lib.ProgressMonitor;

public class GitProjectClone {
    public GitRepository.CloneResult cloneIntoProject(String url, File current, String username, char[] password,
            ProgressMonitor progress) throws Exception {
        synchronized (GitRepository.LOCK) {
            ProgressMonitor monitor = progress == null ? NullProgressMonitor.INSTANCE : progress;
            cancelled(monitor);
            if (current == null) throw error("请选择要替换的当前项目");
            Path requested = current.toPath().toAbsolutePath();
            Path requestedParent = requested.getParent(), name = requested.getFileName();
            if (requestedParent == null || name == null || ".".equals(name.toString()) || "..".equals(name.toString()))
                throw error("当前项目目录无效");
            Path parent = requestedParent.toFile().getCanonicalFile().toPath();
            GitRepository.noSymbolicComponents(parent);
            Path target = parent.resolve(name);
            if (!Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(target))
                throw error("当前项目目录无效，不支持符号链接目标");
            if (!target.toFile().equals(GitRepository.projectRoot(current))) throw error("当前项目目录超出所选范围");
            Object originalKey = Files.readAttributes(target, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).fileKey();
            Path temporary = Files.createTempDirectory(parent, ".jide-clone-");
            Path backupContainer = null, backup = null;
            boolean originalMoved = false, installed = false, rollbackFailed = false;
            Exception pending = null;
            try {
                Path clone = temporary.resolve("project");
                new GitRepository().cloneRepository(url, clone.toFile(), username, password, monitor);
                cancelled(monitor);
                Object currentKey = Files.readAttributes(target, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).fileKey();
                if (!Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(target)
                        || originalKey != null && !originalKey.equals(currentKey))
                    throw error("当前项目目录在克隆期间已改变，已保留原项目，请重试");
                backupContainer = Files.createTempDirectory(parent, ".jide-backup-");
                backup = backupContainer.resolve(name);
                cancelled(monitor);
                // 交换一旦开始，即使收到取消也要把它做完或恢复。
                // Once the exchange starts, finish or restore it even if cancellation arrives.
                moveDirectory(target, backup);
                originalMoved = true;
                try {
                    moveDirectory(clone, target);
                    installed = true;
                } catch (Exception failure) {
                    try { moveDirectory(backup, target); originalMoved = false; }
                    catch (Exception rollback) {
                        rollbackFailed = true;
                        throw error("替换项目失败且无法自动恢复，原项目完整备份保留在：" + backup);
                    }
                    throw error("无法替换当前项目，原项目已恢复；存储位置需要支持同级目录原子移动");
                }
                GitRepository.CloneResult result = new GitRepository.CloneResult();
                result.project = target.toFile();
                result.backup = backup.toFile();
                return result;
            } catch (Exception failure) {
                pending = failure;
                throw failure;
            } finally {
                // 只有这几个本次新申请到的容器目录才允许清理。
                // Only these freshly claimed containers are eligible for cleanup.
                if (!rollbackFailed) cleanup(temporary, pending);
                if (!originalMoved && !installed && backupContainer != null) cleanup(backupContainer, pending);
            }
        }
    }

    /**
     * 独立的原子文件系统边界，便于验证事务失败路径。
     * Atomic filesystem boundary kept separate for transaction failure verification.
     */
    protected void moveDirectory(Path source, Path target) throws IOException {
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) throw error("项目替换目标已存在，无法安全移动");
        try { Files.move(source, target, StandardCopyOption.ATOMIC_MOVE); }
        catch (IOException failure) { throw error("无法原子移动项目目录；原项目内容已保留"); }
    }

    private static void cleanup(Path container, Exception pending) {
        try { GitRepository.deleteOwnedTree(container); }
        catch (IOException failure) {
            // 交换已完成时，即使其空的临时容器删不掉，也仍然算成功。
            // 失败时保留原始的操作错误，并单独报告安全的清理位置。
            // A completed exchange remains successful if its now-empty temporary container
            // cannot be removed. On failure retain the original operation error and report the
            // safe cleanup location separately.
            if (pending != null) pending.addSuppressed(error("无法清理本次克隆临时目录：" + container));
        }
    }

    private static void cancelled(ProgressMonitor monitor) throws InterruptedIOException {
        if (monitor.isCancelled() || Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Git 操作已取消");
    }
    private static GitRepository.UserException error(String message) { return new GitRepository.UserException(message); }
}
