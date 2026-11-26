package com.jide.app.git;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.util.TimeZone;
import org.eclipse.jgit.lib.Config;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.storage.file.FileBasedConfig;
import org.eclipse.jgit.storage.file.WindowCacheConfig;
import org.eclipse.jgit.util.FS;
import org.eclipse.jgit.util.FS_POSIX;
import org.eclipse.jgit.util.ProcessResult;
import org.eclipse.jgit.util.SystemReader;

public final class GitEnvironment {
    private static File directory;
    private GitEnvironment() { }

    /**
     * 在 Android API 26 门槛通过后、打开仓库前，在 Git 工作线程上调用。
     * Called on the Git worker after the Android API 26 gate, before opening a repository.
     */
    public static synchronized void install(File privateDirectory) throws IOException {
        if (privateDirectory == null) throw new IOException("Git 私有目录不可用");
        File target = privateDirectory.getCanonicalFile();
        if (directory != null) {
            if (!directory.equals(target)) throw new IOException("Git 环境已经初始化");
            return;
        }
        if (!target.isDirectory() && !target.mkdirs()) throw new IOException("无法创建 Git 私有目录");
        SystemReader.setInstance(new PrivateSystemReader(target));
        WindowCacheConfig cache = new WindowCacheConfig();
        cache.setExposeStatsViaJmx(false);
        cache.setPackedGitLimit(16 * 1024 * 1024);
        cache.setPackedGitOpenFiles(32);
        cache.install();
        directory = target;
    }

    static FS fileSystem() throws IOException {
        File home;
        synchronized (GitEnvironment.class) { home = directory; }
        if (home == null) throw new IOException("Git 环境尚未初始化");
        return new PrivateFileSystem(home);
    }

    private static final class PrivateSystemReader extends SystemReader {
        private final File home;
        PrivateSystemReader(File home) { this.home = home; }
        @Override public String getHostname() { return "localhost"; }
        @Override public String getenv(String name) {
            if ("GIT_CONFIG_NOSYSTEM".equals(name)) return "1";
            if ("HOME".equals(name) || "XDG_CONFIG_HOME".equals(name)) return home.getPath();
            // GIT_DIR、GIT_WORK_TREE、代理/凭据助手以及桌面 PATH 都不适用。
            // GIT_DIR, GIT_WORK_TREE, proxy/credential helpers and desktop PATH do not apply.
            return null;
        }
        @Override public String getProperty(String name) {
            if ("user.home".equals(name)) return home.getPath();
            if ("user.name".equals(name)) return "";
            return System.getProperty(name);
        }
        @Override public FileBasedConfig openSystemConfig(Config parent, FS fs) {
            return new FileBasedConfig(parent, null, fs) {
                @Override public void load() { }
                @Override public boolean isOutdated() { return false; }
            };
        }
        @Override public FileBasedConfig openUserConfig(Config parent, FS fs) {
            return new FileBasedConfig(parent, new File(home, "user.config"), fs);
        }
        @Override public FileBasedConfig openJGitConfig(Config parent, FS fs) {
            return new FileBasedConfig(parent, new File(home, "jgit.config"), fs);
        }
        @Override public long getCurrentTime() { return System.currentTimeMillis(); }
        @Override public int getTimezone(long when) { return TimeZone.getDefault().getOffset(when) / 60000; }
    }

    private static final class PrivateFileSystem extends FS_POSIX {
        private final File home;
        PrivateFileSystem(File home) { this.home = home; setUserHome(home); setUmask(0022); }
        @Override public FS newInstance() { return new PrivateFileSystem(home); }
        @Override protected File discoverGitExe() { return null; }
        @Override protected File discoverGitSystemConfig() { return null; }
        @Override public boolean supportsExecute() { return false; }
        @Override public boolean canExecute(File file) { return false; }
        @Override public boolean setExecute(File file, boolean value) { return false; }
        @Override public boolean supportsSymlinks() { return false; }
        @Override public File findHook(Repository repository, String name) { return null; }
        @Override public ProcessResult runHookIfPresent(Repository repository, String name,
                String[] args, OutputStream out, OutputStream error, String input) {
            return new ProcessResult(ProcessResult.Status.NOT_SUPPORTED);
        }
        @Override public ProcessBuilder runInShell(String command, String[] args) {
            throw new UnsupportedOperationException("JIDE Git 不运行外部命令或过滤器");
        }
    }
}
