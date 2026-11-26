package com.jide.app.project;

import com.jide.app.toolchain.JavaToolchain;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class JarBuildPreparation {
    private JarBuildPreparation() { }

    public static final class Result {
        public final JavaToolchain.Step compilation;
        public final List<String> mainClasses;

        private Result(JavaToolchain.Step compilation, List<String> mainClasses) {
            this.compilation = compilation;
            this.mainClasses = Collections.unmodifiableList(new ArrayList<String>(mainClasses));
        }
    }

    /**
     * classesDir 的成功产物供后续打包复用，不再次编译。
     * Successful output in classesDir is reused by later packaging without recompiling.
     */
    public static Result prepare(File sourceDir, File classesDir, String bootJar,
            String[] extraJars) {
        return prepare(null, sourceDir, classesDir, bootJar, extraJars);
    }

    /**
     * 与运行使用相同的项目源码过滤和资源目录。
     * Uses the same project source filters and resource directories as a run.
     */
    public static Result prepare(File project, File sourceDir, File classesDir, String bootJar,
            String[] extraJars) {
        return prepare(project, sourceDir, classesDir, bootJar, extraJars, false);
    }

    public static Result prepare(File project, File sourceDir, File classesDir, String bootJar,
            String[] extraJars, boolean preserveVariableNames) {
        JavaToolchain.Step compilation = JavaToolchain.compileProject(
                project, sourceDir, classesDir, bootJar, extraJars, preserveVariableNames);
        List<String> mains = Collections.<String>emptyList();
        if (compilation.ok) {
            try {
                mains = ProjectRunner.findRunMainClasses(classesDir);
            } catch (java.io.IOException failure) {
                compilation = new JavaToolchain.Step(false,
                        compilation.log + "读取打包入口失败: " + failure + "\n");
            }
        }
        return new Result(compilation, mains);
    }
}
