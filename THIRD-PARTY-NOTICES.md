# 用到的第三方东西

下面这些是随仓库一起带的固定版本，编译要用，都是离线提供。版权归各家，按各自的许可分发。许可证原文要么在对应目录，要么在 jar 里面。

## 编译器和工具链

| 组件 | 版本 | 许可 | 在哪 | 许可证原文 |
| --- | --- | --- | --- | --- |
| Eclipse Compiler for Java (ECJ) | 3.37.0 | EPL-2.0 | `libs/ecj.jar` | jar 里的 `about.html` |
| D8 / R8 | AOSP R8 的构建 | BSD-3-Clause | `libs/d8-full.jar` | jar 里的 `META-INF/MANIFEST.MF`，许可见 AOSP |
| Eclipse JDT Core / Text / Core Runtime / OSGi 等 | 3.37.0 / 3.14.0 / 3.31.0 / 3.19.0 等 | EPL-2.0 | `libs/jdt/*.jar` | `libs/jdt/EPL-2.0.txt`，以及各 jar 里的 `about.html` |
| org.osgi.service.prefs | 1.1.2 | Apache-2.0 | `libs/jdt/org.osgi.service.prefs-1.1.2.jar` | jar 里的 `META-INF/LICENSE`、`NOTICE` |

## Java SE 兼容部分

| 组件 | 版本 | 许可 | 在哪 | 许可证原文 |
| --- | --- | --- | --- | --- |
| desugar_jdk_libs 运行时 | 2.0.4 | GPL-2.0-only WITH Classpath-exception-2.0 | `libs/desugar/desugar_jdk_libs-2.0.4.jar` | `libs/desugar/LICENSE-runtime.txt`、`ADDITIONAL_LICENSE_INFO.txt`、`ASSEMBLY_EXCEPTION.txt` |
| desugar_jdk_libs 配置 | 2.0.4 | BSD-3-Clause | `libs/desugar/desugar_jdk_libs_configuration-2.0.4.jar` | `libs/desugar/LICENSE-configuration.txt` |

## Git

| 组件 | 版本 | 许可 | 在哪 | 许可证原文 |
| --- | --- | --- | --- | --- |
| JGit | 5.13.5 | EPL-2.0 | `libs/git/jgit.jar` | `libs/git/Apache-2.0-LICENSE.txt`、`libs/git/org.eclipse.jgit-about.html.txt` |
| JavaEWAH | 1.1.13 | Apache-2.0 | `libs/git/javaewah.jar` | `libs/git/JavaEWAH-LICENSE.txt` |
| SLF4J API / NOP | 1.7.30 | MIT | `libs/git/slf4j-api.jar`、`libs/git/slf4j-nop.jar` | `libs/git/slf4j-api-source-license.txt` |

## 字体和图标

| 组件 | 版本 | 许可 | 在哪 | 许可证原文 |
| --- | --- | --- | --- | --- |
| JetBrains Mono | 2.304 | OFL-1.1 | `assets/fonts/JetBrainsMono-Regular.ttf` | `assets/fonts/OFL.txt`、`assets/fonts/README.txt` |
| Material Symbols Rounded（矢量图标） | — | Apache-2.0 | `src/res/drawable/` 里的图标 | `assets/licenses/material-symbols-LICENSE.txt`、`NOTICE.txt` |
| JetBrains 图标（部分矢量） | — | Apache-2.0 | `src/res/drawable/` 里的图标 | `assets/licenses/jetbrains-icons-APACHE-2.0.txt`、`NOTICE.txt` |

## 编译时生成、仓库里没有的东西

`assets/java-core.jar`、`assets/java-api-8.jar`、`assets/java-api-11.jar`、`assets/java-api-17.jar`、`assets/java-stubs.jar`、`libs/java-se-extras.jar` 都是编译时从你本机的 JDK 21 / 17 抽出来的，所以没放进仓库。这些内容来自各自的 JDK，分发时一样要守 JDK 的许可（OpenJDK 类库是 GPL-2.0 WITH Classpath-exception-2.0）。

## Android 平台

编译要用 Android SDK 里的 `android.jar`，来自你本机装的 SDK，没放进仓库，也不能随便分发。
