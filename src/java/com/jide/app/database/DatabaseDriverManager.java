package com.jide.app.database;

import android.content.Context;
import com.jide.app.toolchain.DexCache;
import com.jide.app.toolchain.ProgramClassLoader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.lang.reflect.InvocationTargetException;
import java.sql.Driver;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

public final class DatabaseDriverManager implements DatabaseEngine.DriverProvider {
    private static final Object PREPARATION_LOCK = new Object();
    // JDBC 驱动在类初始化时常常把自己注册到全局。
    // JDBC drivers often register themselves globally during class initialization.
    // 重新打开该界面时复用它们已有的类加载器，避免重复注册。
    // Reuse their class loaders when this screen is reopened instead of registering duplicates.
    private static final Map<String, Driver> LOADED = new HashMap<String, Driver>();
    private static final long DOWNLOAD_TIMEOUT_MS = 90000;
    private final Context context;
    private final File directory;
    private final AtomicInteger cancellation = new AtomicInteger();
    private volatile HttpURLConnection downloading;
    private volatile InputStream reading;
    private volatile Thread preparing;

    public DatabaseDriverManager(Context context) {
        this.context = context.getApplicationContext();
        this.directory = new File(this.context.getFilesDir(), "database/drivers");
    }

    @Override public Driver load(DatabaseProfile profile, DatabaseEngine.Progress progress)
            throws Exception {
        int generation = cancellation.get();
        synchronized (PREPARATION_LOCK) {
            checkCancelled(generation);
            preparing = Thread.currentThread();
            try {
                String key = DatabaseDriverArtifact.fileName(profile);
                Driver cached = LOADED.get(key);
                if (cached != null) {
                    report(progress, "复用 JDBC 驱动 " + profile.driverVersion);
                    return cached;
                }
                ensureDirectory(directory);
                File jar = new File(directory, key);
                if (jar.isFile()) {
                    try {
                        DatabaseDriverArtifact.validate(jar, profile);
                    } catch (DatabaseDriverArtifact.UnverifiableVersionException legacy) {
                        // 网络故障不能证明缓存损坏: 保留该 JAR 文件。
                        // A network outage is not proof of a corrupt cache: preserve the JAR.
                        if (!trustedCached(jar, profile)) {
                            String checksum = officialChecksum(profile, generation);
                            DatabaseDriverArtifact.validateTrusted(jar, profile, checksum);
                            rememberChecksum(jar.getName(), checksum);
                        }
                    } catch (IOException invalid) {
                        report(progress, "驱动缓存损坏，重新下载 " + profile.driverVersion);
                        if (!jar.delete()) throw new IOException("无法替换损坏的驱动缓存", invalid);
                    }
                }
                checkCancelled(generation);
                if (!jar.isFile()) download(profile, jar, progress, generation);
                checkCancelled(generation);
                report(progress, "准备 JDBC 驱动 " + profile.driverVersion + "，首次转换可能需要一些时间");
                File work = new File(directory, key + ".work");
                ensureDirectory(work);
                DexCache.Result result = DexCache.dexFor(context, jar, work, new File(work, "dexcache"));
                checkCancelled(generation);
                if (result.dex == null) throw new IOException("JDBC 驱动转换失败：\n" + result.log);
                // 较新的 ART 还要求动态加载的代码为只读。
                // Newer ART also requires dynamically loaded code to be read-only.
                if (!result.dex.setReadOnly()) throw new IOException("无法保护 JDBC 驱动运行文件");
                File opt = new File(context.getCodeCacheDir(), "database/" + key);
                ensureDirectory(opt);
                ProgramClassLoader loader = new ProgramClassLoader(result.dex.getAbsolutePath(),
                        opt.getAbsolutePath(), context.getClassLoader());
                Thread thread = Thread.currentThread();
                ClassLoader previous = thread.getContextClassLoader();
                try {
                    thread.setContextClassLoader(loader);
                    Object instance;
                    try {
                        instance = Class.forName(DatabaseDriverArtifact.driverClass(profile), true,
                                loader).getDeclaredConstructor().newInstance();
                    } catch (InvocationTargetException initialization) {
                        Throwable cause = initialization.getCause();
                        if (cause instanceof LinkageError) throw (LinkageError) cause;
                        if (cause instanceof Exception) throw (Exception) cause;
                        throw initialization;
                    }
                    if (!(instance instanceof Driver)) throw new IOException("所选文件不是 JDBC 驱动");
                    checkCancelled(generation);
                    Driver driver = (Driver) instance;
                    LOADED.put(key, driver);
                    report(progress, "JDBC 驱动已就绪 " + profile.driverVersion);
                    return driver;
                } finally {
                    thread.setContextClassLoader(previous);
                }
            } catch (LinkageError incompatible) {
                throw new IOException("JDBC 驱动 " + profile.driverVersion
                        + " 与当前 Android 不兼容，请选择其他驱动版本："
                        + incompatible.getClass().getSimpleName() + " " + incompatible.getMessage(), incompatible);
            } finally {
                preparing = null;
            }
        }
    }

    /**
     * 由独立线程池调用，取消操作因此不必排在 JDBC 工作之后。
     * Called from a separate executor so cancellation never waits behind JDBC work.
     */
    public void cancel() {
        cancellation.incrementAndGet();
        HttpURLConnection active = downloading;
        if (active != null) active.disconnect();
        Thread worker = preparing;
        if (worker != null) worker.interrupt();
        final InputStream input = reading;
        if (input != null) {
            Thread closer = new Thread(new Runnable() {
                @Override public void run() { try { input.close(); } catch (IOException ignored) { } }
            }, "JIDE driver cancel");
            closer.setDaemon(true);
            closer.start();
        }
    }

    public void importDriver(DatabaseProfile profile, File source, DatabaseEngine.Progress progress)
            throws Exception {
        importDriver(profile, new FileInputStream(source), progress);
    }

    /**
     * 接管 Android 文档选择器提供的输入流所有权。
     * Takes ownership of the stream supplied by Android's document picker.
     */
    public void importDriver(DatabaseProfile profile, InputStream source, DatabaseEngine.Progress progress)
            throws Exception {
        if (source == null) throw new IOException("无法读取驱动文件");
        int generation = cancellation.get();
        try {
            synchronized (PREPARATION_LOCK) {
                checkCancelled(generation);
                preparing = Thread.currentThread();
                try {
                    ensureDirectory(directory);
                    String key = DatabaseDriverArtifact.fileName(profile);
                    File temporary = File.createTempFile("jdbc-import-", ".part", directory);
                    try {
                        report(progress, "校验导入的 JDBC 驱动");
                        copyBounded(source, temporary, generation, System.nanoTime());
                        String checksum = validatePrepared(temporary, profile, generation);
                        checkCancelled(generation);
                        if (checksum != null) rememberChecksum(key, checksum);
                        if (!temporary.renameTo(new File(directory, key))) {
                            throw new IOException("无法保存 JDBC 驱动");
                        }
                        LOADED.remove(key);
                        removeOldChecksums(key, checksum);
                        report(progress, "驱动已导入 " + profile.driverVersion);
                    } finally {
                        temporary.delete();
                    }
                } finally {
                    preparing = null;
                }
            }
        } finally {
            source.close();
        }
    }

    private void download(DatabaseProfile profile, File target, DatabaseEngine.Progress progress,
            int generation) throws Exception {
        report(progress, "从 Maven Central 下载 " + profile.type.displayName + " JDBC " + profile.driverVersion);
        // 驱动构件辅助类根据已校验的版本号拼出固定的 HTTPS Maven Central 地址。
        // The artifact helper constructs a fixed HTTPS Maven Central URL from a validated version.
        HttpURLConnection connection = (HttpURLConnection) new URL(
                DatabaseDriverArtifact.mavenUrl(profile)).openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(10000);
        connection.setReadTimeout(15000);
        connection.setRequestProperty("User-Agent", "JIDE-Database/1.0");
        downloading = connection;
        File temporary = null;
        long started = System.nanoTime();
        try {
            temporary = File.createTempFile("jdbc-download-", ".part", directory);
            checkCancelled(generation);
            int response = connection.getResponseCode();
            if (response != HttpURLConnection.HTTP_OK) {
                throw new IOException(response == HttpURLConnection.HTTP_NOT_FOUND
                        ? "找不到此 JDBC 驱动版本，请检查版本号或导入驱动 JAR"
                        : "驱动下载失败（HTTP " + response + "），请重试或导入驱动 JAR");
            }
            long expected = connection.getContentLength();
            if (expected > DatabaseDriverArtifact.MAX_BYTES) throw new IOException("JDBC 驱动文件过大");
            InputStream input = connection.getInputStream();
            try { copyBounded(input, temporary, generation, started); }
            finally { input.close(); }
            if (expected >= 0 && temporary.length() != expected) throw new IOException("JDBC 驱动下载不完整，请重试");
            String checksum = validatePrepared(temporary, profile, generation);
            checkCancelled(generation);
            if (checksum != null) rememberChecksum(target.getName(), checksum);
            if (!temporary.renameTo(target)) throw new IOException("无法保存下载的 JDBC 驱动");
            removeOldChecksums(target.getName(), checksum);
        } finally {
            downloading = null;
            connection.disconnect();
            if (temporary != null) temporary.delete();
        }
    }

    private String validatePrepared(File file, DatabaseProfile profile, int generation) throws IOException {
        try { DatabaseDriverArtifact.validate(file, profile); return null; }
        catch (DatabaseDriverArtifact.UnverifiableVersionException legacy) {
            String checksum = officialChecksum(profile, generation);
            DatabaseDriverArtifact.validateTrusted(file, profile, checksum);
            return checksum;
        }
    }

    private boolean trustedCached(File jar, DatabaseProfile profile) {
        File[] markers = directory.listFiles();
        if (markers == null) return false;
        String prefix = jar.getName() + ".central-";
        for (File marker : markers) if (marker.isFile() && marker.getName().startsWith(prefix)) {
            String checksum = marker.getName().substring(prefix.length());
            if (!checksum.matches("[0-9a-f]{40}")) continue;
            try { DatabaseDriverArtifact.validateTrusted(jar, profile, checksum); return true; }
            // 另一次原子替换可能换了标记。
            // Another atomic replacement may have a different marker.
            catch (IOException invalid) { }
        }
        return false;
    }

    private void rememberChecksum(String key, String checksum) throws IOException {
        File marker = new File(directory, key + ".central-" + checksum.toLowerCase(java.util.Locale.ROOT));
        if (marker.isFile()) return;
        try (FileOutputStream output = new FileOutputStream(marker)) { output.getFD().sync(); }
    }

    private void removeOldChecksums(String key, String keep) {
        File[] markers = directory.listFiles(); if (markers == null) return;
        String prefix = key + ".central-";
        for (File marker : markers) if (marker.getName().startsWith(prefix)
                && (keep == null || !marker.getName().equals(prefix + keep.toLowerCase(java.util.Locale.ROOT)))) marker.delete();
    }

    /**
     * 缺少包版本号的旧版 JAR 只有与 Central 上的坐标一致时才被接受。
     * Legacy JARs without package versions are accepted only when they match Central's coordinate.
     */
    private String officialChecksum(DatabaseProfile profile, int generation) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(DatabaseDriverArtifact.mavenUrl(profile) + ".sha1").openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(10000); connection.setReadTimeout(10000);
        downloading = connection;
        long started = System.nanoTime();
        try {
            checkCancelled(generation);
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK)
                throw new IOException("此旧版驱动缺少版本元数据，无法取得 Maven Central 官方校验和，请联网重试");
            java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
            try (InputStream input = connection.getInputStream()) {
                reading = input; byte[] buffer = new byte[128]; int count;
                while ((count = input.read(buffer)) != -1) {
                    checkCancelled(generation);
                    if (output.size() + count > 128) throw new IOException("官方驱动校验和过长");
                    if (System.nanoTime() - started > 20000000000L) throw new IOException("官方驱动校验和读取超时");
                    output.write(buffer, 0, count);
                }
            } finally { reading = null; }
            String checksum = new String(output.toByteArray(), "US-ASCII").trim();
            if (!checksum.matches("[0-9a-fA-F]{40}")) throw new IOException("官方驱动校验和格式无效");
            return checksum;
        } finally { downloading = null; connection.disconnect(); }
    }

    private void copyBounded(InputStream input, File output, int generation, long started)
            throws IOException {
        FileOutputStream stream = new FileOutputStream(output);
        reading = input;
        try {
            byte[] buffer = new byte[32768];
            long total = 0;
            while (true) {
                checkCancelled(generation);
                if ((System.nanoTime() - started) / 1000000L > DOWNLOAD_TIMEOUT_MS) {
                    throw new IOException("驱动读取超时，请重试或导入本地 JAR");
                }
                int count = input.read(buffer);
                if (count == -1) break;
                checkCancelled(generation);
                if ((System.nanoTime() - started) / 1000000L > DOWNLOAD_TIMEOUT_MS) {
                    throw new IOException("驱动读取超时，请重试或导入本地 JAR");
                }
                total += count;
                if (total > DatabaseDriverArtifact.MAX_BYTES) throw new IOException("JDBC 驱动文件过大");
                stream.write(buffer, 0, count);
            }
            stream.getFD().sync();
        } finally {
            if (reading == input) reading = null;
            stream.close();
        }
    }

    private void checkCancelled(int generation) throws InterruptedIOException {
        if (generation != cancellation.get() || Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException("数据库操作已取消");
        }
    }

    private static void ensureDirectory(File directory) throws IOException {
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("无法创建数据库驱动目录");
    }

    private static void report(DatabaseEngine.Progress progress, String message) {
        if (progress != null) progress.onProgress(message);
    }
}
