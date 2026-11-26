package com.jide.app.project;

import java.io.File;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

public final class ProjectSourceModel {
    private static final AtomicLong NEXT_ID = new AtomicLong();
    private final long identity = NEXT_ID.incrementAndGet();
    private long invalidations;
    private Snapshot current = new Snapshot(identity, 0, 0, identity + ":0", Collections.<String, String>emptyMap());

    /**
     * 替换全部工作副本。内容未变时沿用同一代次与快照。
     * Replace all working copies. Unchanged content keeps the same generation and snapshot.
     */
    public synchronized boolean update(Map<String, String> buffers) {
        Map<String, String> normalized = new LinkedHashMap<String, String>();
        if (buffers != null) for (Map.Entry<String, String> entry : buffers.entrySet()) {
            String path = normalizePath(entry.getKey());
            if (path != null && entry.getValue() != null) normalized.put(path, entry.getValue());
        }
        if (current.sources.equals(normalized)) return false;
        replace(normalized);
        return true;
    }

    /**
     * 把一次编辑发布到已绑定的路径，无需重新收集所有已打开的编辑器。
     * Publish an edit to a bound path without collecting every open editor again.
     */
    public synchronized boolean updateSource(String normalizedPath, String text) {
        if (normalizedPath == null || text == null || text.equals(current.sources.get(normalizedPath))) return false;
        Map<String, String> sources = new LinkedHashMap<String, String>(current.sources);
        sources.put(normalizedPath, text);
        replace(sources);
        return true;
    }

    /**
     * 文件系统或配置的变化必须使依赖方失效，即使工作副本仍然一致。
     * File-system/configuration changes must invalidate dependants even if working copies match.
     */
    public synchronized void invalidate() {
        invalidations++;
        replace(current.sources);
    }

    private void replace(Map<String, String> sources) {
        long revision = current.revision + 1;
        current = new Snapshot(identity, revision, invalidations, identity + ":" + revision, sources);
    }

    public synchronized long revision() { return current.revision; }
    public synchronized Snapshot snapshot() { return current; }

    public static String normalizePath(String path) {
        if (path == null || path.length() == 0) return null;
        File file = new File(path);
        try { return file.getCanonicalPath(); }
        catch (IOException ex) { return file.getAbsolutePath(); }
    }

    public static final class Snapshot {
        private final long modelIdentity, revision, invalidations;
        private final String environment;
        private final Map<String, String> sources;

        private Snapshot(long modelIdentity, long revision, long invalidations,
                String environment, Map<String, String> sources) {
            this.modelIdentity = modelIdentity; this.revision = revision;
            this.invalidations = invalidations;
            this.environment = environment;
            this.sources = Collections.unmodifiableMap(sources);
        }

        public long revision() { return revision; }
        /**
         * 区分编辑与显式的磁盘/配置失效，供派生缓存使用。
         * Separate edits from explicit disk/configuration invalidations for derived caches.
         */
        public long identity() { return modelIdentity; }
        public long invalidations() { return invalidations; }
        public String environmentKey() { return environment; }
        public Map<String, String> sources() { return sources; }
        public String source(String filePath) { return sources.get(normalizePath(filePath)); }

        /**
         * 用以证明是单次已发布的编辑，排除磁盘失效与其他缓冲区的改动。
         * Proves one published edit, excluding disk invalidation and changes to other buffers.
         */
        public boolean isSingleSourceUpdateOf(Snapshot previous, String filePath, String before, String after) {
            if (previous == null || modelIdentity != previous.modelIdentity
                    || invalidations != previous.invalidations
                    || revision != previous.revision + 1 || before == null || after == null
                    || before.equals(after) || sources.size() != previous.sources.size()) return false;
            String path = normalizePath(filePath);
            if (path == null || !before.equals(previous.sources.get(path)) || !after.equals(sources.get(path)))
                return false;
            for (Map.Entry<String, String> entry : previous.sources.entrySet())
                if (!entry.getKey().equals(path) && !entry.getValue().equals(sources.get(entry.getKey()))) return false;
            return true;
        }

        /**
         * 绑定本次请求的当前文本，且不改动其他编辑器的工作副本快照。
         * Bind the request's current text without mutating another editor's working-copy snapshot.
         */
        public Snapshot withCurrentSource(String filePath, String text) {
            String path = normalizePath(filePath);
            if (path == null || text == null || text.equals(sources.get(path))) return this;
            Map<String, String> copy = new LinkedHashMap<String, String>(sources);
            copy.put(path, text);
            // 覆盖项可能处于同一项目代次，因此还要带上精确的内容标识。
            // Overrides can have the same project generation. Include exact content identity as well.
            return new Snapshot(modelIdentity, revision, invalidations,
                    environment + "\n" + path + ":" + fingerprint(text), copy);
        }

        private static String fingerprint(String text) {
            try {
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                for (int i = 0; i < text.length(); i++) {
                    char value = text.charAt(i);
                    digest.update((byte) (value >>> 8));
                    digest.update((byte) value);
                }
                byte[] bytes = digest.digest();
                StringBuilder result = new StringBuilder(bytes.length * 2);
                for (byte value : bytes) {
                    int unsigned = value & 255;
                    result.append(Character.forDigit(unsigned >>> 4, 16));
                    result.append(Character.forDigit(unsigned & 15, 16));
                }
                return result.toString();
            } catch (java.security.NoSuchAlgorithmException ex) {
                throw new IllegalStateException("SHA-256 unavailable", ex);
            }
        }
    }
}
