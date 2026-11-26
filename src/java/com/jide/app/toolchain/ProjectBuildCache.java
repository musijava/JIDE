package com.jide.app.toolchain;

import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import com.jide.app.lang.ecj.EcjOptions;

public final class ProjectBuildCache {
    private ProjectBuildCache() { }
    public static synchronized JavaToolchain.Step compile(File project, File src, File classes,
            String core, String[] dependencies) throws Exception {
        return compile(project, src, classes, core, dependencies, false);
    }
    public static synchronized JavaToolchain.Step compile(File project, File src, File classes,
            String core, String[] dependencies, boolean preserveVariableNames) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        add(digest, "project-compile-resources-v3:" + EcjOptions.projectJdk() + ":"
                + EcjOptions.warningsEnabled() + ":" + preserveVariableNames);
        for (File source : ProjectResources.javaFiles(project, src, classes)) {
            add(digest, src.getCanonicalFile().toPath().relativize(source.toPath()).toString()); file(digest, source);
        }
        add(digest, ProjectResources.fingerprint(project, src, classes));
        if (core != null) file(digest, new File(core));
        for (String path : dependencies) if (path != null) file(digest, new File(path));
        String key = hex(digest.digest());
        File cache = new File(project, "out/cache/compile"), stored = new File(cache, "classes");
        File stamp = new File(cache, "stamp");
        boolean preserveRun = isRunClasses(project, classes);
        if (preserveRun) ProjectRunFiles.prepare(project);
        if (valid(stamp, key, stored, "")) {
            if (!preserveRun) remove(classes);
            copyClasses(stored, classes, preserveRun ? project : null);
            return new JavaToolchain.Step(true, "编译: 命中项目缓存\n");
        }
        // 运行文件可能包含用户数据，包括旧的 class 文件。在专属缓存中编译，
        // 这样被删除的类型就会从当前输入中消失，而无需删除任何运行文件。
        // Run files may contain user data, including old class files. Compile in the owned cache
        // so deleted types disappear from the active input without deleting any run files.
        stamp.delete();
        if (preserveRun) remove(stored);
        JavaToolchain.Step result = JavaToolchain.compileProject(project, src,
                preserveRun ? stored : classes, core, dependencies, preserveVariableNames);
        if (result.ok) {
            if (preserveRun) copyClasses(stored, classes, project);
            else { remove(stored); copyClasses(classes, stored, null); }
            writeStamp(stamp, key, stored, "");
        }
        return result;
    }
    /**
     * 当前已验证的 class 文件，不包含保留的用户文件和过时的运行 class。
     * The current verified classes, excluding retained user files and obsolete run classes.
     */
    public static synchronized File runClasses(File project, File classes) throws Exception {
        if (!isRunClasses(project, classes)) return classes;
        File cache = new File(project, "out/cache/compile");
        File stored = new File(cache, "classes"), stamp = new File(cache, "stamp");
        if (!stamp.isFile()) throw new IOException("没有已验证的运行编译产物");
        String value = new String(Files.readAllBytes(stamp.toPath()), "UTF-8");
        int split = value.indexOf('\n');
        if (split < 1 || !valid(stamp, value.substring(0, split), stored, ""))
            throw new IOException("运行编译缓存已损坏，请重新运行");
        return stored;
    }
    public static synchronized JavaToolchain.Step dex(File project, File classes, File output) throws Exception {
        return dex(project, classes, output, false);
    }
    public static synchronized JavaToolchain.Step dex(File project, File classes, File output,
            boolean preserveVariableNames) throws Exception {
        File inputs = runClasses(project, classes);
        boolean preserveRun = isRunClasses(project, classes);
        if (preserveRun) ProjectRunFiles.requireWritableOutput(project, output);
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        add(digest, "project-dex-codesource-v7-d8-8.3.37:" + preserveVariableNames);
        tree(digest, inputs, ".class", inputs);
        String key = hex(digest.digest());
        File cache = new File(project, "out/cache/dex"), stored = new File(cache, "classes.dex"), stamp = new File(cache, "stamp");
        if (valid(stamp, key, stored, "")) {
            Files.copy(stored.toPath(), output.toPath(), StandardCopyOption.REPLACE_EXISTING);
            return new JavaToolchain.Step(true, "项目DEX: 命中缓存\n");
        }
        cache.mkdirs(); stamp.delete();
        JavaToolchain.Step result = JavaToolchain.dex(inputs,
                preserveRun ? stored : output, preserveVariableNames);
        if (result.ok) {
            if (preserveRun) Files.copy(stored.toPath(), output.toPath(), StandardCopyOption.REPLACE_EXISTING);
            else Files.copy(output.toPath(), stored.toPath(), StandardCopyOption.REPLACE_EXISTING);
            writeStamp(stamp, key, stored, "");
        }
        return result;
    }
    /**
     * 为 ART 资源查找打包已验证的项目根目录；依赖根目录保持独立。
     * Package the verified project root for ART resource lookup; dependency roots stay separate.
     */
    public static synchronized void runArchive(File project, File classes, File dex, File output) throws Exception {
        File inputs = runClasses(project, classes);
        ProjectRunFiles.requireWritableOutput(project, output);
        File temporary = new File(output.getParentFile(), output.getName() + ".tmp");
        ProjectRunFiles.requireWritableOutput(project, temporary);
        try {
            DexResources.pack(inputs, dex, temporary);
            Files.move(temporary.toPath(), output.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temporary.toPath()); }
    }
    private static boolean valid(File stamp,String key,File output,String suffix) throws Exception {
        if (!stamp.isFile() || !output.exists()) return false;
        return new String(Files.readAllBytes(stamp.toPath()), "UTF-8").equals(key + "\n" + outputHash(output,suffix));
    }
    private static void writeStamp(File stamp,String key,File output,String suffix) throws Exception {
        stamp.getParentFile().mkdirs();
        Files.write(stamp.toPath(), (key+"\n"+outputHash(output,suffix)).getBytes("UTF-8"));
    }
    private static String outputHash(File output,String suffix) throws Exception {
        MessageDigest digest=MessageDigest.getInstance("SHA-256");
        if(output.isDirectory())tree(digest,output,suffix,output);else file(digest,output);
        return hex(digest.digest());
    }
    private static void tree(MessageDigest digest,File dir,String suffix,File root) throws Exception {
        File[] files=dir.listFiles();if(files==null)throw new IOException("无法读取目录: "+dir);
        Arrays.sort(files);
        for(File f:files) {
            if(Files.isSymbolicLink(f.toPath()))throw new IOException("缓存输入不支持符号链接: "+f);
            if(f.isDirectory())tree(digest,f,suffix,root);
            else if(f.getName().endsWith(suffix)){add(digest,root.toPath().relativize(f.toPath()).toString());file(digest,f);}
        }
    }
    private static void file(MessageDigest digest,File file) throws Exception {
        add(digest,file.getName());add(digest,Long.toString(file.length()));
        try(InputStream in=new FileInputStream(file)){byte[] b=new byte[65536];int n;while((n=in.read(b))!=-1)digest.update(b,0,n);}
    }
    private static void add(MessageDigest digest,String value)throws Exception{digest.update(value.getBytes("UTF-8"));digest.update((byte)0);}
    private static String hex(byte[] data){StringBuilder out=new StringBuilder();for(byte b:data)out.append(String.format(Locale.US,"%02x",b&255));return out.toString();}
    private static boolean isRunClasses(File project, File classes) throws IOException {
        Path path = classes.toPath().toAbsolutePath().normalize();
        return path.equals(new File(ProjectRunFiles.directory(project), "classes").toPath().toAbsolutePath().normalize())
                || path.equals(new File(ProjectRunFiles.directory(project.getCanonicalFile()), "classes").toPath());
    }
    private static void copyClasses(File source,File target,File runProject)throws IOException {
        if (runProject != null) ProjectRunFiles.requireWritableOutput(runProject, target);
        if(!target.isDirectory() && !target.mkdirs())throw new IOException("无法创建目录: "+target);
        File[] files=source.listFiles();if(files==null)throw new IOException("无法读取缓存: "+source);
        for(File f:files){
            if (Files.isSymbolicLink(f.toPath())) throw new IOException("缓存输入不支持符号链接: " + f);
            File out=new File(target,f.getName());
            if(f.isDirectory())copyClasses(f,out,runProject);
            else if(f.isFile()) {
                if (runProject != null) ProjectRunFiles.requireWritableOutput(runProject, out);
                Files.copy(f.toPath(),out.toPath(),StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }
    private static void remove(File root)throws IOException {
        if(!root.exists())return;
        Files.walkFileTree(root.toPath(),new SimpleFileVisitor<Path>() {
            public FileVisitResult visitFile(Path p,java.nio.file.attribute.BasicFileAttributes a)throws IOException{Files.delete(p);return FileVisitResult.CONTINUE;}
            public FileVisitResult postVisitDirectory(Path p,IOException e)throws IOException{if(e!=null)throw e;Files.delete(p);return FileVisitResult.CONTINUE;}
        });
    }
}
