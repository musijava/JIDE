# 构建说明

[返回 README](../README.md)

从源码构建 JIDE APK。仓库不包含私钥与构建产物，`dist/`、`signing/`、`local.properties` 均在 `.gitignore` 中。

## 环境要求

| 依赖 | 用途 |
| --- | --- |
| JDK 21（须包含 `jmods`） | 生成 `assets/java-core.jar` 与 `assets/java-api-*.jar`，即编辑器与编译器使用的 java.* API |
| JDK 17（须包含 `jmods`） | 生成 `libs/java-se-extras.jar` |
| Android SDK | 需要 `platform-tools`、任一 `platforms/android-*`，以及包含 aapt2 与 apksigner 的 `build-tools` |
| Python 3.8 或更高 | 构建脚本 |

`jmods` 是官方 JDK 归档自带的目录，Temurin、Corretto 等发行版均包含。路径未被自动识别时可通过参数指定，完整参数见 `python build.py --help`。

Android SDK 按以下顺序查找：`--sdk` 参数、`ANDROID_HOME`、`ANDROID_SDK_ROOT`、`local.properties` 中的 `sdk.dir`，最后是几个常见安装路径。`local.properties` 属于本机配置，已被 `.gitignore` 排除，内容形如：

```properties
sdk.dir=D\:\\Android\\SDK
```

冒号与反斜杠按 Java properties 规则转义；也可以直接写 `sdk.dir=D:/Android/SDK`，脚本两种都接受。

## 构建

```sh
python build.py          # 增量构建
python build.py --clean  # 全量构建，先清空 .build
```

Windows 上可直接运行 `build.cmd`，它转发至 `build.py`。

产物为 `dist/jide.apk` 与 `dist/jide.apk.idsig`。首次构建需先从本机 JDK 生成上述 jar，再执行编译、脱糖、打包与签名，耗时明显高于增量构建。

说明：

- `android.jar` 优先取仓库根目录，其次是 `$SDK/platforms/*/android.jar`。仓库不包含该文件，因为 Android SDK 的平台 jar 不可再分发。
- 仓库不包含私钥。根目录缺少 `testkey.pk8` 与 `testkey.x509.pem` 时，脚本使用 `openssl` 生成一对自签名密钥写入 `signing/`，后续构建复用；如需使用自有密钥，将上述两个文件放入根目录即可。更换密钥后，已安装的旧版本无法覆盖安装。
- `assets/java-*.jar` 与 `libs/java-se-extras.jar` 由本机 JDK 生成，不在仓库中。分发这些产物时须遵守对应 JDK 的许可（OpenJDK 类库为 GPL-2.0 附加 Classpath Exception）。

## 在 Android Studio 中编辑

使用 Android Studio 打开仓库根目录，而非 `app/`。Gradle 仅用于编写与调试：

```sh
./gradlew assembleDebug     # 调试包
./gradlew installDebug      # 安装到设备
```

正式包由 `python build.py` 生成。AGP 8.13 下 Gradle 的 release 变体在 `mergeDexRelease` 阶段失败：R8 不允许在一次 DEX 合并中将 `j$` 脱糖类与普通类混排，而随包提供的 ECJ、JDT 与 D8 均需脱糖。

## 目录结构

| 目录 | 内容 |
| --- | --- |
| `src/java`、`src/res`、`src/AndroidManifest.xml` | 应用代码、资源与清单 |
| `shim/` | Android 缺失的 Java SE API 实现（`java.net.http`、`java.sql`、`java.lang.management`） |
| `assets/` | 字体、模板与第三方许可；`java-*.jar` 由构建生成 |
| `libs/` | 固定版本的 ECJ、D8/R8、JDT、JGit 与 desugar，构建过程不下载依赖 |
| `extras-compat/`、`tools/stubs/` | 生成 `java-se-extras.jar` 与 `java-stubs.jar` 的输入 |
| `tools/` | 构建流水线，入口为 `build-apk.py` |
| `build.py`、`build.cmd` | 构建入口，`build.cmd` 转发至 `build.py` |
| `app/`、`runtime-libs/`、`gradle*` | Android Studio 工程文件 |

## 已知限制

- 需同时安装两套包含 `jmods` 的 JDK（21 与 17），仅有一套无法生成全部资产。
- Gradle 的 release 变体不可用，发布包由 `python build.py` 生成。
- 首次构建需 `openssl` 生成签名密钥；提供自有密钥对可跳过该步骤。
- 项目未配置 CI，构建环境为 Windows。
