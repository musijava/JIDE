# JIDE

[中文](README.md) | **English**

JIDE is a Java integrated development environment for Android. It works on project directories stored on the device, so code editing, project analysis, compilation and execution all happen inside the app, and a project can be packaged as a standard JAR. Projects use ordinary directories and JAR dependencies: sources, resources and build output stay accessible in the file system.

<p><img src="docs/screenshots/jide.png" width="320" alt="JIDE editor"></p>

## Java editing and code analysis

- **Semantic completion** completes types, members and package names from project sources and dependencies, with method parameter hints and automatic imports. Eclipse JDT is the default engine; the settings can switch to JIDE's own engine.
- **Diagnostics and navigation** shows errors and warnings in the editor, applies the available quick fixes, and locates problems in other files through a project check. Within project sources it can go to a declaration, find usages and show method usage counts.
- **Code organisation** formats Java sources with Eclipse JDT, with adjustable indentation, spacing, line wrapping and brace rules. The editor also provides `import` cleanup, regular-expression find and replace, bracket matching, code folding and block alignment guides.
- **Touch editing** covers multiple tabs, tab pinning, undo and redo, pinch zoom, a soft-keyboard shortcut bar and a dark theme. Timed autosave and save-on-background are configurable. If an external program modifies an open file, returning to JIDE offers a choice between reloading the file and keeping the editor contents.

<p><img src="docs/screenshots/editor.png" width="240" alt="Editor"> <img src="docs/screenshots/project-diagnostics.png" width="240" alt="Project diagnostics"> <img src="docs/screenshots/completion.png" width="240" alt="Completion"></p>

### Inline completion

Inline completion is off by default. After configuring an HTTPS endpoint, model and API key compatible with DeepSeek FIM (Fill-in-the-Middle), completions are streamed into the editor as a preview and accepted with Tab. Generation settings cover streaming output, content filtering (checking duplicate declarations and semantic errors), a progress bar, a trigger delay, and input and output token limits. Once enabled, the relevant code context is sent to the configured service.

<p><img src="docs/screenshots/inline-completion.png" width="240" alt="Inline completion"> <img src="docs/screenshots/inline-completion-settings.png" width="240" alt="Inline completion settings"></p>

## Projects, execution and JAR packaging

Project configuration lives in `jide.json` at the project root. The source directory and the JAR dependency directory default to `src/` and `lib/` and can be changed in the project configuration.

- **On-device execution** compiles sources with ECJ and runs them on the Android Runtime (ART). The console accepts standard input, shows standard output and standard error, and can stop the current run.
- **Entry class selection** prefers a runnable entry in the current file. Running and packaging share the last confirmed entry, which stays selected while its class remains a candidate.
- **JAR packaging** produces `out/<project>.jar`. A project without an entry class can be packaged as a library JAR. When dependencies must be bundled, the build also creates `<project>.lib/` alongside it and the JAR manifest references it by relative path, so the two must stay together when moved.
- **Run options** are configured through `vmOptions`. In-app runs support `-D` system properties. After an executable JAR is generated, the OpenJDK launch command can be copied out.

<p><img src="docs/screenshots/run-console.png" width="320" alt="Run console"></p>

## Git workspace

The Git panel has four pages: Changes, History, Participating files and Configuration. Common operations are available inside the project.

- Initialise a repository, inspect working-tree differences and commit history, and manage local branches.
- Set the participating scope by file or directory, and choose which saved files the commit includes.
- Clone, pull and push over HTTPS. Pull is fast-forward only. With unpushed commits the action reads Push; with no unpushed commits but commit-ready changes it reads Commit and push.

<p><img src="docs/screenshots/git-changes.png" width="320" alt="Git changes"></p>

## Database tools

The database panel connects to MySQL or MariaDB. Table data and the SQL console share the same tab strip as source files. JDBC drivers can be downloaded on demand or imported.

- **SQL console** runs the selected SQL or the statement at the caret, suggests table and column names from the schema, and can cancel a running query. Results and execution output are shown separately, and results page through the data.
- **Table data** supports paging, `WHERE` conditions, `ORDER BY` sorting and per-column value filters. Editable tables stage inserts, updates and deletes, with undo and redo before committing to the database. Views, or tables without a usable primary key, are read-only.
- **Structure and export** shows columns, keys and indexes, creates tables, alters table structure and previews the SQL to be executed. A SQL file can contain the structure alone or structure with data.

<p><img src="docs/screenshots/database-panel.png" width="190" alt="Database panel"> <img src="docs/screenshots/database-query.png" width="190" alt="SQL console"> <img src="docs/screenshots/database-table.png" width="190" alt="Table data"> <img src="docs/screenshots/database-info.png" width="190" alt="Table structure"></p>

## Settings

The settings screen has two groups, Appearance and Editing.

- **Appearance**: dark theme, pinned gutter, import of highlight configuration, sidebar expansion side.
- **Editing**: save when sent to the background, autosave interval (0 disables timed saving), indent with Tab, indent width, code folding, block alignment guides and their minimum line count.

<p><img src="docs/screenshots/settings.png" width="320" alt="Settings"></p>

## Compatibility

| Item | Requirement |
| --- | --- |
| App | Android 5.0 (API 21) or later, with a project directory the app can read and write |
| Git | Android 8.0 (API 26) or later |
| Java source level and bytecode target | Java 8, 11, 17 or 21; 17 by default |

Which Java SE APIs are available on a device depends on the Android system and on JIDE's compatibility layer. Once a JAR with an entry class is generated, it can also run in an OpenJDK environment that satisfies the project's dependencies.

## Creating and running a project

1. Install the JIDE APK. See the [build instructions](docs/BUILD.en.md) for building it from source.
2. Choose Create project in the top-right menu. The new project is created under `JProjects/` in shared storage and contains an example entry point, `src/Main.java`.
3. Open `Main.java` in the file tree and tap the run button in the toolbar. The example prints `Hello, JIDE!` to the console.

To use an existing project, choose Open project in the menu, point at the project root and check the project configuration against the directory layout.

## License

The code is under the [Apache License 2.0](LICENSE), copyright Mus (see [NOTICE](NOTICE)).

Third-party components keep their own licenses: ECJ, JDT and JGit are EPL-2.0; the desugar_jdk_libs runtime is GPL-2.0 with the Classpath Exception; D8/R8 is BSD-3-Clause; JavaEWAH and Material Symbols are Apache-2.0; SLF4J is MIT; JetBrains Mono is OFL-1.1. Versions and license texts are listed in [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md).

## Reporting issues

When filing an issue, include the JIDE version, device model, Android version, steps to reproduce and the complete error message. For compilation, completion or runtime problems, a minimal reproduction project helps.
