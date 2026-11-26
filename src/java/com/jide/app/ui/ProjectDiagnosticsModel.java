package com.jide.app.ui;

import com.jide.app.toolchain.JavaToolchain;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class ProjectDiagnosticsModel {
    public static final class Section {
        public final String key, path;
        public final int errors, warnings, count;
        public final boolean collapsed;
        private Section(String path, int errors, int warnings, boolean collapsed) {
            this.key = keyForPath(path);
            this.path = path;
            this.errors = errors;
            this.warnings = warnings;
            this.count = errors + warnings;
            this.collapsed = collapsed;
        }
    }

    private static final class FileProblems {
        final String path;
        final List<JavaToolchain.Problem> errors = new ArrayList<>();
        final List<JavaToolchain.Problem> warnings = new ArrayList<>();
        FileProblems(String path) { this.path = path; }
    }

    /**
     * 折叠分组不改变完整计数；visibleCount 只统计问题行。
     * Full counts never change when sections collapse; visibleCount counts problem rows only.
     */
    public final int errors, warnings, count, visibleCount;
    public final List<Object> rows;

    private ProjectDiagnosticsModel(int errors, int warnings, int visibleCount, List<Object> rows) {
        this.errors = errors;
        this.warnings = warnings;
        this.count = errors + warnings;
        this.visibleCount = visibleCount;
        this.rows = Collections.unmodifiableList(rows);
    }

    /**
     * 前缀让文件路径与项目级分组互不冲突，空路径也如此。
     * Prefixes keep file paths distinct from the project-wide section, including empty paths.
     */
    public static String keyForPath(String path) {
        return path == null ? "project:" : "file:" + path;
    }

    public static ProjectDiagnosticsModel build(List<JavaToolchain.Problem> problems,
            boolean warningsEnabled, Set<String> collapsedKeys) {
        int errors = 0, warnings = 0;
        Map<String, FileProblems> byFile = new LinkedHashMap<>();
        for (JavaToolchain.Problem problem : problems) {
            FileProblems file = byFile.get(problem.path);
            if (file == null) {
                file = new FileProblems(problem.path);
                byFile.put(problem.path, file);
            }
            if (problem.warning && !warningsEnabled) continue;
            if (problem.warning) warnings++; else errors++;
            (problem.warning ? file.warnings : file.errors).add(problem);
        }
        List<FileProblems> files = new ArrayList<>();
        for (FileProblems file : byFile.values()) {
            if (!file.errors.isEmpty() || !file.warnings.isEmpty()) files.add(file);
        }
        // 稳定排序保持调用方给出的文件顺序在每个严重级别分组内不变。
        // Stable sort keeps the caller's file order within each severity bucket.
        Collections.sort(files, new Comparator<FileProblems>() {
            @Override public int compare(FileProblems a, FileProblems b) {
                return Boolean.compare(a.errors.isEmpty(), b.errors.isEmpty());
            }
        });
        List<Object> rows = new ArrayList<>();
        int visibleCount = 0;
        for (FileProblems file : files) {
            boolean collapsed = collapsedKeys != null && collapsedKeys.contains(keyForPath(file.path));
            rows.add(new Section(file.path, file.errors.size(), file.warnings.size(), collapsed));
            if (!collapsed) {
                rows.addAll(file.errors);
                rows.addAll(file.warnings);
                visibleCount += file.errors.size() + file.warnings.size();
            }
        }
        return new ProjectDiagnosticsModel(errors, warnings, visibleCount, rows);
    }
}
