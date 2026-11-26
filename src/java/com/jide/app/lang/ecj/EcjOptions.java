package com.jide.app.lang.ecj;

import java.util.HashMap;
import java.util.Map;

import org.eclipse.jdt.internal.compiler.impl.CompilerOptions;
import org.eclipse.jdt.internal.compiler.impl.IrritantSet;

import com.jide.app.util.JavaLevel;

public final class EcjOptions {

    /**
     * 当前项目的 JDK 级别(语言级别 = 字节码目标), 由项目配置 `jide.json` 的 `jdk` 字段决定 ——
     * 应用同一时刻只有一个项目, 所以这里存一份"当前项目级别", 诊断/补全/编译三条链路都取它。
     * JDK level of the current project (language level = bytecode target), taken from the `jdk`
     * field of the project configuration `jide.json`; only one project is open at a time, so a
     * single "current project level" is stored here and the diagnostics, completion and compile
     * paths all read it.
     *
     * 默认 17(语法按 Java 17 检查)。volatile: 界面线程改, 后台诊断/补全线程读。
     * Defaults to 17 (syntax is checked as Java 17). volatile: the UI thread writes it and the
     * background diagnostic/completion threads read it.
     */
    private static volatile int sProjectJdk = JavaLevel.DEFAULT;
    private static volatile long sProjectJdkRevision;

    private static final class WarningSettings {
        final boolean enabled;
        final long revision;
        WarningSettings(boolean enabled, long revision) {
            this.enabled = enabled;
            this.revision = revision;
        }
    }
    // 值与它的版本号一起发布。版本号还能区分在更早的编译器流程仍在运行时发生的
    // 启用 -> 停用 -> 启用。
    // Publish the value and its revision together. The revision also distinguishes
    // enabled -> disabled -> enabled while an older compiler pass is still running.
    private static volatile WarningSettings sWarnings = new WarningSettings(true, 0L);

    private static final class ConfiguredOptions extends CompilerOptions {
        ConfiguredOptions(Map<String, String> settings, boolean warnings, boolean inspectUnusedImports) {
            super(settings);
            if (!warnings) {
                // 清空 ECJ 的 irritant 会关掉这些检查, 而不只是关掉输出。
                // 第二次调用 set(Map) 无法清掉休眠的 null 分析级别,
                // 因为该特性关闭时 ECJ 会忽略这些 map 条目。
                // Clearing ECJ's irritants disables their checks, not merely output.
                // A second set(Map) cannot clear dormant null-analysis severities
                // because ECJ ignores those map entries while that feature is off.
                warningThreshold.clearAll();
                infoThreshold.clearAll();
                analyseResourceLeaks = isAnyEnabled(IrritantSet.RESOURCE);
            }
            if (inspectUnusedImports) {
                // 面向用户的警告关闭时, 内部语法检查仍然可用。
                // Internal syntax inspection remains available when user-facing warnings are off.
                updateSeverity(UnusedImport, WARNING);
                // Javadoc 引用同样让 import 保持被使用
                // Javadoc references also keep an import in use.
                docCommentSupport = true;
            }
        }
    }

    public static synchronized void setWarningsEnabled(boolean enabled) {
        WarningSettings current = sWarnings;
        if (current.enabled != enabled) {
            sWarnings = new WarningSettings(enabled, current.revision + 1L);
        }
    }

    public static boolean warningsEnabled() { return sWarnings.enabled; }

    /**
     * 分析与缓存使用的环境代号, 涵盖快速反复切换的情况。
     * Environment generation for analyses and caches, including rapid repeated toggles.
     */
    public static long warningsRevision() { return sWarnings.revision; }

    /**
     * 设置当前项目的 JDK 级别(不支持的取值由 {@link JavaLevel#normalize} 回落默认)
     * Sets the JDK level of the current project (an unsupported value falls back to the default
     * through {@link JavaLevel#normalize}).
     */
    public static synchronized void setProjectJdk(int jdk) {
        int next = JavaLevel.normalize(jdk);
        if (sProjectJdk != next) {
            sProjectJdk = next;
            sProjectJdkRevision++;
        }
    }

    /** 当前项目的 JDK 级别 / JDK level of the current project. */
    public static int projectJdk() {
        return sProjectJdk;
    }

    /**
     * 区分分析进行中把级别改回先前取值的情况。
     * Distinguishes changes back to a previous level while an analysis is in flight.
     */
    public static long projectJdkRevision() { return sProjectJdkRevision; }

    /**
     * 语法/API 检查级别(= 当前项目级别; 按 1.8 检查会把 switch 表达式/文本块这类现代写法
     * 判成错的, 所以级别必须跟着项目设置走)。
     * Syntax/API check level (= the current project level; checking as 1.8 flags modern syntax such
     * as switch expressions and text blocks as errors, so the level must follow the project
     * setting).
     */
    public static String sourceLevel() { return JavaLevel.level(sProjectJdk); }

    /**
     * 字节码目标级别: 与语法级别一致(8 -> `1.8`, 11/17 -> `11`/`17`)。
     * Bytecode target level: same as the syntax level (8 -> `1.8`, 11/17 -> `11`/`17`).
     *
     * 内嵌的 R8/D8 8.3 接受 Java 17 的 class 文件(主版本 61)并产出合法 dex
     * (含 record / switch 表达式), 所以目标级别可以跟着项目走。
     * The bundled R8/D8 8.3 accepts Java 17 class files (major version 61) and produces valid dex
     * (including record and switch expressions), so the target level can follow the project.
     */
    public static String targetLevel() { return JavaLevel.level(sProjectJdk); }

    private EcjOptions() { }

    /**
     * 必须走 {@link CompilerOptions#CompilerOptions(Map)} 这条平台自己的构造路径。
     * The platform's own construction path {@link CompilerOptions#CompilerOptions(Map)} must be
     * used.
     *
     * 直接给 `complianceLevel/sourceLevel/targetJDK` 赋值会绕过 set() 里对派生字段的同步,
     * `originalComplianceLevel`/`originalSourceLevel` 会停在陈旧默认值(1.4)。ECJ 用 original*
     * 判断"按什么级别的语义解释类文件属性", 不一致时二进制类型的绑定整体退化:
     * `ACC_VARARGS` 被忽略(`Arrays.asList("a","b")` 报 "The method asList(T[]) ... is not applicable"),
     * 成员被建成 problem binding(`[unresolved]`)。
     * Assigning `complianceLevel/sourceLevel/targetJDK` directly bypasses the derived-field sync
     * done in set(), so `originalComplianceLevel`/`originalSourceLevel` stay at the stale default
     * (1.4). ECJ uses the original* fields to decide which level's semantics interpret class-file
     * attributes; when they disagree, bindings of binary types degrade wholesale: `ACC_VARARGS` is
     * ignored (`Arrays.asList("a","b")` reports "The method asList(T[]) ... is not applicable") and
     * members become problem bindings (`[unresolved]`).
     */
    /**
     * 编译器选项(语法级别/警告配置的唯一来源); 诊断、补全、编译三条链路共用
     * Compiler options (the only source of the syntax level and warning configuration); shared by
     * the diagnostics, completion and compile paths.
     */
    public static CompilerOptions create() {
        return create(false);
    }

    /**
     * 内部 import 检查不改变全局的警告偏好。
     * Internal import inspection does not change the global warning preference.
     */
    public static CompilerOptions create(boolean inspectUnusedImports) {
        final boolean warnings = sWarnings.enabled;
        final String level = JavaLevel.level(sProjectJdk);
        Map<String, String> settings = new HashMap<String, String>();
        settings.put(CompilerOptions.OPTION_Compliance, level);
        settings.put(CompilerOptions.OPTION_Source, level);
        settings.put(CompilerOptions.OPTION_TargetPlatform, level);
        // 展示可采取行动的警告；unused 等风格提示仍沿用编译器配置，不扩大编辑噪声。
        // Actionable warnings are shown; style hints such as unused keep the compiler
        // configuration and add no editorial noise.
        settings.put(CompilerOptions.OPTION_ReportDeprecation, CompilerOptions.WARNING);
        settings.put(CompilerOptions.OPTION_ReportUncheckedTypeOperation, CompilerOptions.WARNING);
        CompilerOptions options = new ConfiguredOptions(settings, warnings, inspectUnusedImports);
        // 补全用不到引用信息; 非派生字段, 可安全覆盖
        // Completion needs no reference information; safe to override as a non-derived field.
        options.produceReferenceInfo = false;
        // ECJ 默认每编译单元最多报 100 条(批量编译器的 -maxProblems 默认值)。编辑器不能这样:
        // 缺类路径时真实文件正好停在 100 条 —— 后面的问题被静默丢掉。这里放宽到 1000
        // (仍设上限: 病态输入不至于产出上万条诊断压垮显示)。
        // ECJ reports at most 100 problems per compilation unit by default (the -maxProblems
        // default of the batch compiler). An editor cannot do that: without a classpath a real
        // file stops exactly at 100 and later problems are dropped silently. The limit is raised
        // to 1000 (still bounded, so pathological input cannot produce tens of thousands of
        // diagnostics and stall the display).
        options.maxProblemsPerUnit = 1000;
        return options;
    }
}
