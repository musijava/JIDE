package com.jide.app.database;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.LinkedHashMap;
import com.jide.app.project.ProjectConfig;
import com.jide.app.project.ProjectConfigFile;
import com.jide.app.util.MiniJson;

public final class DatabaseStore {
    private static final long MAX_STORE_BYTES = 2 * 1024 * 1024;
    private final File file;
    private final boolean projectJson;
    public interface Credentials {
        String seal(DatabaseProfile profile, String password) throws IOException;
        String open(DatabaseProfile profile, String envelope) throws IOException;
    }
    private final Credentials credentials;
    public DatabaseStore(File file) {
        this(file, null);
    }
    public DatabaseStore(File file, Credentials credentials) { this(file, credentials, false); }
    private DatabaseStore(File file, Credentials credentials, boolean projectJson) {
        if (file == null) throw new IllegalArgumentException("配置文件不能为空");
        this.file = file.getAbsoluteFile();
        this.credentials = credentials;
        this.projectJson = projectJson;
    }

    public static DatabaseStore forProject(File root, Credentials credentials) {
        if (root == null) throw new IllegalArgumentException("数据库需要打开项目");
        return new DatabaseStore(new File(root, ProjectConfig.FILE_NAME), credentials, true);
    }
    public synchronized boolean importLegacy(File legacyFile) throws IOException {
        synchronized (ProjectConfigFile.LOCK) {
            if (!projectJson || ProjectConfigFile.read(file).containsKey("database")) return false;
            DatabaseStore legacy = new DatabaseStore(legacyFile, credentials);
            Properties data = legacy.readData();
            if (data.isEmpty()) return false;
            List<DatabaseProfile> profiles = profiles(data);
            write(profiles, retained(data, profiles), preferences(data, profiles));
            return true;
        }
    }
    private Properties readProjectData() throws IOException {
        Map<String,Object> root = ProjectConfigFile.read(file);
        Properties data = new Properties();
        if (!root.containsKey("database")) return data;
        Map<String,Object> database = MiniJson.obj(root, "database");
        if (database == null || !(database.get("version") instanceof Number)
                || ((Number)database.get("version")).doubleValue() != 1 || !(database.get("connections") instanceof List))
            throw new IOException("项目数据库配置损坏，原文件已保留");
        List<?> connections = (List<?>)database.get("connections");
        if (connections.size() > 1000) throw new IOException("项目数据库连接数量无效");
        data.setProperty("format", "1");data.setProperty("count", Integer.toString(connections.size()));
        for (int i=0;i<connections.size();i++) {
            Object entry=connections.get(i);
            if (!(entry instanceof Map)) throw new IOException("项目数据库配置损坏，原文件已保留");
            Map<?,?> values=(Map<?,?>)entry;
            String prefix="connection."+i+".";
            for(String field:new String[]{"id","name","type","driverVersion","host","database","user"}) {
                Object value=values.get(field);
                if (!(value instanceof String)) throw new IOException("项目数据库字段无效："+field);
                data.setProperty(prefix+field,(String)value);
            }
            Object port=values.get("port"),tls=values.get("tls"),remember=values.get("rememberPassword");
            if (!(port instanceof Number) || ((Number)port).doubleValue()!=((Number)port).intValue()
                    || !(tls instanceof Boolean) || remember!=null&&!(remember instanceof Boolean))
                throw new IOException("项目数据库端口或选项无效");
            data.setProperty(prefix+"port",Integer.toString(((Number)port).intValue()));
            data.setProperty(prefix+"tls",tls.toString());
            data.setProperty(prefix+"remember",Boolean.toString(!Boolean.FALSE.equals(remember)));
            if(values.containsKey("credential")) {
                if (!(values.get("credential") instanceof String)) throw new IOException("项目数据库密码记录无效");
                data.setProperty(prefix+"credential",(String)values.get("credential"));
            }
        }
        return data;
    }
    private Properties readData() throws IOException {
        if (projectJson) return readProjectData();
        Properties data = new Properties();
        if (!file.exists()) return data;
        if (!file.isFile() || file.length() > MAX_STORE_BYTES)
            throw new IOException("数据库配置文件无效或过大");
        try (InputStreamReader reader = new InputStreamReader(new FileInputStream(file), "UTF-8")) {
            data.load(reader);
        } catch (IllegalArgumentException ex) { throw new IOException("数据库配置编码无效"); }
        if (data.isEmpty()) throw new IOException("数据库配置损坏，原文件已保留");
        return data;
    }
    public synchronized List<DatabaseProfile> load() throws IOException {
        synchronized (ProjectConfigFile.LOCK) {
            return profiles(readData());
        }
    }
    private List<DatabaseProfile> profiles(Properties data) throws IOException {
        List<DatabaseProfile> profiles = new ArrayList<>();
        if (data.isEmpty()) return profiles;
        try {
            if (!"1".equals(data.getProperty("format"))) throw new IllegalArgumentException();
            int count = Integer.parseInt(data.getProperty("count", "-1"));
            if (count < 0 || count > 1000) throw new IllegalArgumentException();
            Set<String> ids = new HashSet<>();
            for (int i = 0; i < count; i++) {
                String p = "connection." + i + ".";
                String tls = data.getProperty(p + "tls");
                if (!"true".equals(tls) && !"false".equals(tls)) throw new IllegalArgumentException();
                DatabaseProfile profile = new DatabaseProfile(data.getProperty(p + "id"), data.getProperty(p + "name"),
                        DatabaseCatalog.Type.valueOf(data.getProperty(p + "type")),
                        data.getProperty(p + "driverVersion"), data.getProperty(p + "host"),
                        Integer.parseInt(data.getProperty(p + "port")), data.getProperty(p + "database"),
                        data.getProperty(p + "user"), Boolean.parseBoolean(tls));
                if (!ids.add(profile.id)) throw new IllegalArgumentException();
                profiles.add(profile);
            }
        } catch (RuntimeException ex) { throw new IOException("数据库配置损坏，原文件已保留"); }
        return profiles;
    }

    public synchronized void save(List<DatabaseProfile> profiles) throws IOException {
        synchronized (ProjectConfigFile.LOCK) {
            Properties original = readData();
            write(profiles, retained(original, profiles), preferences(original, profiles));
        }
    }

    private Map<String,String> retained(Properties original, List<DatabaseProfile> next) throws IOException {
        if (next == null) throw new IOException("连接配置数量无效");
        List<DatabaseProfile> old = profiles(original);
        Map<String,String> values = new HashMap<>();
        for (int i = 0; i < old.size(); i++) {
            String secret = original.getProperty("connection." + i + ".credential");
            if (secret == null) continue;
            for (DatabaseProfile profile : next) {
                if (DatabaseCredentialCipher.sameIdentity(old.get(i), profile)) { values.put(profile.id, secret); break; }
            }
        }
        return values;
    }
    private Map<String,Boolean> preferences(Properties original, List<DatabaseProfile> next) throws IOException {
        Map<String,Boolean> values = new HashMap<>();
        List<DatabaseProfile> old = profiles(original);
        for (int i = 0; i < old.size(); i++) {
            String flag = original.getProperty("connection." + i + ".remember", "true");
            if (!"true".equals(flag) && !"false".equals(flag)) throw new IOException("保存密码选项无效，原文件已保留");
            for (DatabaseProfile profile : next)
                if (profile != null && old.get(i).id.equals(profile.id)) { values.put(profile.id, Boolean.parseBoolean(flag)); break; }
        }
        return values;
    }
    private void write(List<DatabaseProfile> profiles, Map<String,String> secrets, Map<String,Boolean> preferences) throws IOException {
        if (profiles == null || profiles.size() > 1000) throw new IOException("连接配置数量无效");
        Properties data = new Properties();
        data.setProperty("format", "1");
        data.setProperty("count", Integer.toString(profiles.size()));
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < profiles.size(); i++) {
            DatabaseProfile value = profiles.get(i);
            if (value == null || !ids.add(value.id)) throw new IOException("连接配置为空或标识重复");
            String p = "connection." + i + ".";
            data.setProperty(p + "id", value.id);
            data.setProperty(p + "name", value.name);
            data.setProperty(p + "type", value.type.name());
            data.setProperty(p + "driverVersion", value.driverVersion);
            data.setProperty(p + "host", value.host);
            data.setProperty(p + "port", Integer.toString(value.port));
            data.setProperty(p + "database", value.database);
            data.setProperty(p + "user", value.user);
            data.setProperty(p + "tls", Boolean.toString(value.tls));
            data.setProperty(p + "remember", Boolean.toString(!Boolean.FALSE.equals(preferences.get(value.id))));
            if (secrets.containsKey(value.id)) data.setProperty(p + "credential", secrets.get(value.id));
        }
        if (projectJson) {
            Map<String,Object> database = new LinkedHashMap<>();
            List<Object> connections = new ArrayList<>();
            for (int i=0;i<profiles.size();i++) {
                String prefix="connection."+i+".";Map<String,Object> value=new LinkedHashMap<>();
                for(String field:new String[]{"id","name","type","driverVersion","host","database","user"})
                    value.put(field,data.getProperty(prefix+field));
                value.put("port",Integer.parseInt(data.getProperty(prefix+"port")));
                value.put("tls",Boolean.parseBoolean(data.getProperty(prefix+"tls")));
                value.put("rememberPassword",Boolean.parseBoolean(data.getProperty(prefix+"remember")));
                if(data.containsKey(prefix+"credential"))value.put("credential",data.getProperty(prefix+"credential"));
                connections.add(value);
            }
            database.put("version",1);database.put("connections",connections);
            if (MiniJson.write(database).getBytes("UTF-8").length>MAX_STORE_BYTES)
                throw new IOException("数据库配置超过 2 MiB，原文件已保留");
            Map<String,Object> update=new LinkedHashMap<>();update.put("database",database);
            ProjectConfigFile.update(file,update);return;
        }
        File parent = file.getParentFile();
        if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("无法创建数据库配置目录");
        File temporary = File.createTempFile("connections-", ".tmp", parent);
        try {
            try (FileOutputStream output = new FileOutputStream(temporary);
                    OutputStreamWriter writer = new OutputStreamWriter(output, "UTF-8")) {
                data.store(writer, "JIDE database profiles - remembered credentials are device-encrypted");
                writer.flush();
                output.getFD().sync();
            }
            if (temporary.length() > MAX_STORE_BYTES)
                throw new IOException("数据库配置超过 2 MiB，原文件已保留");
            if (!temporary.renameTo(file)) throw new IOException("无法替换数据库配置，原文件已保留");
        } finally { if (temporary.exists()) temporary.delete(); }
    }

    public synchronized void upsert(DatabaseProfile profile) throws IOException {
        synchronized (ProjectConfigFile.LOCK) {
            List<DatabaseProfile> profiles = load();
            for (int i = 0; i < profiles.size(); i++) {
                if (profiles.get(i).id.equals(profile.id)) { profiles.set(i, profile); save(profiles); return; }
            }
            profiles.add(profile);
            save(profiles);
        }
    }

    /**
     * 配置和加密密码会被一起替换；失败时两者都保留原样。
     * Configuration and encrypted password are replaced together; failure preserves both.
     */
    public synchronized void upsert(DatabaseProfile profile, String password, boolean remember) throws IOException {
        synchronized (ProjectConfigFile.LOCK) {
            if (profile == null) throw new IOException("连接配置不能为空");
            Properties original = readData();
            List<DatabaseProfile> profiles = profiles(original);
            boolean found = false;
            for (int i = 0; i < profiles.size(); i++) {
                if (profiles.get(i).id.equals(profile.id)) { profiles.set(i, profile); found = true; break; }
            }
            if (!found) profiles.add(profile);
            Map<String,String> secrets = retained(original, profiles);
            Map<String,Boolean> flags = preferences(original, profiles);
            flags.put(profile.id, remember);
            if (remember) {
                if (credentials == null) throw new IOException("设备安全密码存储尚未初始化");
                secrets.put(profile.id, credentials.seal(profile, password));
            } else secrets.remove(profile.id);
            write(profiles, secrets, flags);
        }
    }

    private String envelope(Properties original, DatabaseProfile profile) throws IOException {
        if (profile == null) return null;
        List<DatabaseProfile> stored = profiles(original);
        for (int i = 0; i < stored.size(); i++)
            if (DatabaseCredentialCipher.sameIdentity(stored.get(i), profile))
                return original.getProperty("connection." + i + ".credential");
        return null;
    }
    public synchronized boolean remembered(DatabaseProfile profile) throws IOException {
        synchronized (ProjectConfigFile.LOCK) {
            return envelope(readData(), profile) != null;
        }
    }
    /**
     * 旧配置和新数据源默认选择记住密码；显式取消该选择在重启后仍然有效。
     * Old profiles and new data sources opt in by default; an explicit opt out survives restart.
     */
    public synchronized boolean rememberPassword(DatabaseProfile profile) throws IOException {
        synchronized (ProjectConfigFile.LOCK) {
            Properties original = readData();
            List<DatabaseProfile> stored = profiles(original);
            if (profile != null) for (int i = 0; i < stored.size(); i++) {
                if (!stored.get(i).id.equals(profile.id)) continue;
                String flag = original.getProperty("connection." + i + ".remember", "true");
                if (!"true".equals(flag) && !"false".equals(flag)) throw new IOException("保存密码选项无效，请重新保存连接配置");
                return Boolean.parseBoolean(flag);
            }
            return true;
        }
    }
    public synchronized String readPassword(DatabaseProfile profile) throws IOException {
        synchronized (ProjectConfigFile.LOCK) {
            String value = envelope(readData(), profile);
            if (value == null) return null;
            if (credentials == null) throw new IOException("设备安全密码存储尚未初始化");
            return credentials.open(profile, value);
        }
    }
    /**
     * 旧的回调无法抹除属于另一个连接身份的凭据。
     * An old callback cannot erase credentials for a different connection identity.
     */
    public synchronized boolean forgetPassword(DatabaseProfile profile) throws IOException {
        synchronized (ProjectConfigFile.LOCK) {
            Properties original = readData();
            if (envelope(original, profile) == null) return false;
            List<DatabaseProfile> profiles = profiles(original);
            Map<String,String> secrets = retained(original, profiles);
            secrets.remove(profile.id);
            write(profiles, secrets, preferences(original, profiles));
            return true;
        }
    }

    public synchronized void remove(String id) throws IOException {
        synchronized (ProjectConfigFile.LOCK) {
            List<DatabaseProfile> profiles = load();
            for (int i = profiles.size() - 1; i >= 0; i--)
                if (profiles.get(i).id.equals(id)) profiles.remove(i);
            save(profiles);
        }
    }
}
