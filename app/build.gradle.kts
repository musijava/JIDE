import com.android.build.api.artifact.ScopedArtifact
import com.android.build.api.variant.ScopedArtifacts
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import java.util.Properties
import java.util.zip.ZipFile

plugins {
    id("com.android.application")
}

// 任务类型

/** 把一个文件（jar）放到 AGP 指定的追加位置。 */
abstract class AppendFile : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val source: RegularFileProperty

    @get:OutputFile
    abstract val output: RegularFileProperty

    @TaskAction
    fun copyFile() {
        output.get().asFile.parentFile.mkdirs()
        source.get().asFile.copyTo(output.get().asFile, overwrite = true)
    }
}


/**
 * 从 libs/ 的运行 jar 抽取要落在 APK 根的资源。
 *
 * build-apk.py 只把 .class 之外的条目按原路径放进 APK（META-INF/services 与包内
 * NLS messages.properties、parser*.rsc 等），根目录重名文件改写到 assets/jdt-*。
 */
abstract class ExtractRuntimeResources : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val jars: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun extract() {
        val target = output.get().asFile
        target.deleteRecursively()
        target.mkdirs()
        for (library in jars.files.sortedBy { it.name }) {
            ZipFile(library).use { zip ->
                for (entry in zip.entries()) {
                    val name = entry.name
                    if (entry.isDirectory || name.endsWith(".class")) continue
                    val relative = when {
                        name.startsWith("META-INF/services/") -> name
                        name.startsWith("META-INF/") -> null
                        !name.contains('/') -> null
                        else -> name
                    } ?: continue
                    val file = File(target, relative)
                    file.parentFile.mkdirs()
                    zip.getInputStream(entry).use { input -> file.outputStream().use { sink -> input.copyTo(sink) } }
                }
            }
        }
    }
}

// 目录布局
//
// 这棵树由 build.py 驱动（aapt2 + javac + D8/L8 + apksigner）建立，源码、资源、资产、依赖
// 都在固定位置。Gradle 只把这些目录挂到 source set 上，不复制、不移动文件，
// 两个构建系统因此始终编译同一份输入。
val repository: File = rootProject.projectDir

fun repo(vararg parts: String): File = File(repository, parts.joinToString("/"))

val buildRoot: File = layout.buildDirectory.get().asFile
val stagedLibraryAssets: File = File(buildRoot, "jide/library-assets")

val jdtLibraries: List<File> = repo("libs/jdt")
    .listFiles { file -> file.isFile && file.extension == "jar" }
    ?.sortedBy { it.name }
    ?: emptyList()
val gitLibraries: List<File> = listOf("jgit", "javaewah", "slf4j-api", "slf4j-nop").map { repo("libs/git/$it.jar") }
val desugarInputs: File = repo("libs/desugar")

require(jdtLibraries.isNotEmpty()) { "缺少 JDT 运行库：${repo("libs/jdt")}" }
require(gitLibraries.all { it.isFile }) { "缺少 Git 运行库：${repo("libs/git")}" }

// 运行库（ECJ、D8、Java SE 桥接、JGit、JDT）
//
// 手工构建把它们当程序类交给 D8：ECJ 与 jdt.core 里含 record 类，D8 需要为 record
// 反糖产出全局合成类，而 AGP 的“本地 jar / 外部库”DEX 路径没有这个输出，会报
// "Attempt to create a global synthetic for 'Record desugaring'"。
//
// 因此照手工构建的做法：:runtime-libs 把 libs/ 下的 jar 合并成一个 jar，再用
// ScopedArtifact.CLASSES 追加成应用自己的程序类（走正常 DEX 流程）；jar 里的运行
// 资源单独抽取后追加到 ScopedArtifact.JAVA_RES，落在 APK 根的原路径上。
val runtimeLibraries = configurations.create("jideRuntimeLibraries") {
    isCanBeConsumed = false
    isCanBeResolved = true
    description = "合并后的运行库 jar（用于程序类 DEX）"
}

val runtimeJavaResources = tasks.register<ExtractRuntimeResources>("runtimeJavaResources") {
    group = "jide"
    description = "从 libs/ 的运行 jar 抽取落在 APK 根的资源（包内资源与 META-INF/services）。"
    jars.from(repo("libs/ecj.jar"), repo("libs/java-se-extras.jar"), gitLibraries, jdtLibraries)
    output.set(File(buildRoot, "jide/runtime-java-res"))
}

// 库许可证与 Eclipse bundle 元数据
//
// build-apk.py 把 jar 根目录的 plugin.xml/about.html 等改写到 assets/jdt-metadata、
// assets/jdt-licenses、assets/git-licenses、assets/desugar-licenses，避免同名文件在
// APK 根互相覆盖。
val stageLibraryAssets = tasks.register("stageLibraryAssets") {
    group = "jide"
    description = "把 JDT/JGit/desugar 的许可证与 bundle 元数据放进 assets，规则与 build-apk.py 一致。"
    val noticeFiles = files(
        fileTree(repo("libs/jdt")) { include("*.txt") },
        fileTree(repo("libs/git")) { include("*.txt") },
        fileTree(desugarInputs) { include("**/*.txt") }
    )
    inputs.files(files(jdtLibraries, gitLibraries)).withPropertyName("libraries")
    inputs.files(noticeFiles).withPropertyName("notices")
    outputs.dir(stagedLibraryAssets)

    doLast {
        stagedLibraryAssets.deleteRecursively()
        stagedLibraryAssets.mkdirs()

        fun copyEntry(zip: ZipFile, name: String, target: File) {
            target.parentFile.mkdirs()
            zip.getInputStream(zip.getEntry(name)).use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
        }

        fun copyNotice(source: File, target: File) {
            target.parentFile.mkdirs()
            source.copyTo(target, overwrite = true)
        }

        fun isNotice(name: String): Boolean =
            name == "about.html" ||
                name.startsWith("about_files/") ||
                (name.startsWith("META-INF/") &&
                    listOf("LICENSE", "NOTICE", "COPYING").any { token -> name.uppercase().contains(token) })

        fun entries(zip: ZipFile): List<String> =
            zip.entries().asSequence().filter { !it.isDirectory }.map { it.name }.sorted().toList()

        for (library in jdtLibraries) {
            val stem = library.nameWithoutExtension
            ZipFile(library).use { zip ->
                for (name in entries(zip)) {
                    when {
                        isNotice(name) -> copyEntry(
                            zip,
                            name,
                            File(
                                stagedLibraryAssets,
                                "jdt-licenses/$stem/" + if (name.startsWith("about_files/")) name else name.substringAfterLast('/')
                            )
                        )
                        // META-INF/services 与包内资源由 runtimeJavaResources 负责。
                        name.startsWith("META-INF/") -> Unit
                        name.endsWith(".class") -> Unit
                        !name.contains('/') -> copyEntry(zip, name, File(stagedLibraryAssets, "jdt-metadata/$stem/$name"))
                        else -> Unit
                    }
                }
            }
        }

        for (library in gitLibraries) {
            if (!library.isFile) continue
            val stem = library.nameWithoutExtension
            ZipFile(library).use { zip ->
                for (name in entries(zip)) {
                    when {
                        name == "about.html" -> copyEntry(zip, name, File(stagedLibraryAssets, "git-licenses/$stem-about.html"))
                        name.startsWith("META-INF/services/") -> Unit
                        name.startsWith("META-INF/") &&
                            listOf("LICENSE", "NOTICE", "COPYING").any { token -> name.uppercase().contains(token) } ->
                            copyEntry(zip, name, File(stagedLibraryAssets, "git-licenses/$stem-${name.substringAfterLast('/')}"))
                        else -> Unit
                    }
                }
            }
        }

        for (notice in fileTree(repo("libs/jdt")) { include("*.txt") }.files) {
            copyNotice(notice, File(stagedLibraryAssets, "jdt-licenses/${notice.name}"))
        }
        for (notice in fileTree(repo("libs/git")) { include("*.txt") }.files) {
            copyNotice(notice, File(stagedLibraryAssets, "git-licenses/${notice.name}"))
        }
        for (notice in fileTree(desugarInputs) { include("**/*.txt") }.files) {
            val relative = notice.relativeTo(desugarInputs).invariantSeparatorsPath
            copyNotice(notice, File(stagedLibraryAssets, "desugar-licenses/$relative"))
        }
    }
}

// 只提供定义的 shim 类：java.sql 与 java.util.concurrent.Flow
//
// 两类问题让它们不能和 src/java 一起编译：
//   * JDBCType 用 Types.REF_CURSOR / TIME_WITH_TIMEZONE / TIMESTAMP_WITH_TIMEZONE，
//     Android 的 java.sql.Types 没有这三个常量（build-apk.py 用 --release 8 解析）。
//   * Flow 是 java.* 类型，作为程序类会被 core library desugaring 改写成 j$.*，
//     与其它程序类在 mergeProjectDex 阶段冲突（D8 拒绝混合 j$ 命名空间）。这两个类
//     是给用户程序用的定义，必须保留原名。
//
// 因此按 --release 8 单独编译成 jar，作为外部库依赖进 APK（该路径不做 desugaring）。
val compileJdk8Shim = tasks.register<JavaCompile>("compileJdk8Shim") {
    group = "jide"
    description = "按 --release 8 编译 shim/java/java/sql 的 JDBC 4.2 桥接。"
    source(
        fileTree(repo("shim/java/java/sql")) { include("*.java") },
        fileTree(repo("shim/java/java/util/concurrent")) { include("*.java") }
    )
    classpath = files()
    options.release.set(8)
    options.encoding = "UTF-8"
    destinationDirectory.set(File(buildRoot, "jide/jdk8-shim/classes"))
}

val jdk8ShimJar = tasks.register<Jar>("jdk8ShimJar") {
    group = "jide"
    description = "把 JDBC 4.2 桥接类打成 jar，作为 runtimeOnly 依赖进入 APK。"
    from(compileJdk8Shim.map { it.destinationDirectory })
    archiveFileName.set("jdk8-shim.jar")
    destinationDirectory.set(File(buildRoot, "jide/jdk8-shim"))
}

// AGP 的 javac 任务不编译这些文件：见上面的原因。
tasks.withType<JavaCompile>().configureEach {
    if (name.endsWith("JavaWithJavac")) {
        exclude("java/sql/**", "java/util/concurrent/**")
    }
}

// 签名
//
// 手工构建用的 testkey.pk8/x509.pem 不是 keystore，AGP 的 signingConfigs 读不了；
// 需要同一签名身份时用 signWithRepoTestKey 任务（见文件末尾）。日常 installDebug
// 和「Build APK」用 AS 生成的调试签名即可。发布签名放 keystore.properties，格式：
//   storeFile=release.jks
//   storePassword=...
//   keyAlias=...
//   keyPassword=...
val keystoreProperties = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.isFile) file.inputStream().use { load(it) }
}
val hasReleaseKeystore = keystoreProperties.getProperty("storeFile") != null

android {
    namespace = "com.jide.app"
    compileSdk = 34
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.jide.app"
        minSdk = 21
        targetSdk = 28
        // AGP 要求正整数；build.py 的包没有 versionCode（视为 0）。因此装了 Gradle
        // 包之后再装 build.py 的包会被判降级，需要先卸载。AS 只用于编辑时不影响正式包。
        versionCode = 1
        versionName = "1.0"
        // 12,000+ 个类，单个 dex 放不下；API 21+ 原生多 dex，不需要 MultiDex.install。
        multiDexEnabled = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
        encoding = "UTF-8"
        // build.py 用 L8 把 desugar_jdk_libs 打进 APK；AGP 用同一份配置完成 java.time /
        // java.util.Optional / stream 等 API 在 API 21 上的反糖。只声明依赖不开这个开关
        // 不会产生 j$ 运行库。
        isCoreLibraryDesugaringEnabled = true
    }

    buildFeatures {
        buildConfig = false
    }

    sourceSets.getByName("main") {
        manifest.srcFile(repo("src/AndroidManifest.xml"))
        // shim/java 与 src/java 一起编译，和 build-apk.py 的 javac 阶段一致。
        java.setSrcDirs(listOf(repo("src/java"), repo("shim/java")))
        res.setSrcDirs(listOf(repo("src/res")))
        // 运行 jar 里的包内资源（NLS messages.properties、parser*.rsc、META-INF/services）
        // 作为应用的 java 资源，落在 APK 根的原路径上。
        resources.setSrcDirs(listOf(File(buildRoot, "jide/runtime-java-res")))
        assets.setSrcDirs(listOf(repo("assets"), stagedLibraryAssets))
    }

    androidResources {
        // aapt2 默认跳过以点开头的资产（.api_description/.options 这类 Eclipse bundle
        // 元数据）。手工构建直接写 zip，这些文件在包内；这里用同样的忽略集去掉 ".*"。
        ignoreAssetsPattern = "!.svn:!.git:!.ds_store:!*.scc:<dir>_*:!CVS:!thumbs.db:!picasa.ini:!*~"
    }

    packaging {
        resources {
            // 兜底：即使有 jar 资源绕过 runtimeJavaResources，也不让这些重名文件进 APK 根。
            excludes += setOf(
                "plugin.xml",
                "plugin.properties",
                "about.html",
                ".api_description",
                ".options",
                "jdtCompilerAdapter.jar",
                "module-info.class",
                "profile.list",
                "systembundle.properties",
                "*.profile",
                "about_files/**",
                "META-INF/MANIFEST.MF",
                "META-INF/ECLIPSE_.SF",
                "META-INF/ECLIPSE_.RSA",
                "META-INF/eclipse.inf",
                "META-INF/LICENSE",
                "META-INF/NOTICE",
                "META-INF/maven/**",
                "META-INF/native-image/**"
            )
        }
    }

    lint {
        // 项目自己的检查在 test/run-all.sh，不靠 lint 门禁。
        abortOnError = false
        checkReleaseBuilds = false
    }

    signingConfigs {
        if (hasReleaseKeystore) {
            create("release") {
                storeFile = rootProject.file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            // 手工构建不裁剪、不优化，保持同样的字节码语义。
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = if (hasReleaseKeystore) signingConfigs.getByName("release") else null
        }
    }
}

dependencies {
    // 编译期看得到 libs/ 的类；DEX 由 androidComponents 里的 ScopedArtifact 追加，
    // 不走 AGP 的外部库 DEX 路径（那条路径无法为 record 反糖）。
    // 编译期看得到 libs/ 的类；DEX 由 androidComponents 里的 ScopedArtifact 追加成程序类，
    // 与 build.py 的 D8 程序类阶段一致（record 与 java.* 反糖都在这一条路径完成）。
    compileOnly(project(":runtime-libs"))
    runtimeLibraries(project(":runtime-libs"))
    // shim 里其它类编译时要看到 Flow；打包走外部库路径（不做 desugaring）。
    compileOnly(files(jdk8ShimJar))
    runtimeOnly(files(jdk8ShimJar))

    // 手工构建固定 2.0.4；AGP 8.13 自带的 R8 需要 2.1.x 的 desugar 配置，两者只影响
    // j$ 运行库实现版本，不影响项目源码的编译结果。
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
}

// 把合并后的运行库 jar 追加成程序类，把抽取的资源追加成 java 资源。
androidComponents {
    onVariants { variant ->
        val suffix = variant.name.replaceFirstChar { it.uppercase() }

        val appendClasses = tasks.register<AppendFile>("appendRuntimeClasses$suffix") {
            description = "把 :runtime-libs 的 jar 追加成 $suffix 的程序类。"
            source.fileProvider(runtimeLibraries.elements.map { it.single().asFile })
        }
        variant.artifacts.forScope(ScopedArtifacts.Scope.PROJECT).use(appendClasses)
            .toAppend(ScopedArtifact.CLASSES, AppendFile::output)



    }
}

tasks.named("preBuild") {
    dependsOn(stageLibraryAssets, runtimeJavaResources)
}

// 用仓库里的 testkey 给 AGP 产出的 APK 签名，得到与 build.py 产物同一签名身份的 APK，
// 可直接覆盖安装手机上现有的 JIDE。
//
// release 变体由 AGP 构建时停在 mergeDexRelease：R8 8.13 的单次 DEX 合并不允许把
// j$. 全局合成类与普通类混在同一个 dex 里，而 APK 里的 ECJ/JDT/D8 运行库必须反糖
// （record、MethodHandle）。build.py 的 D8 一次成 dex 不受这条限制，所以正式包继续
// 用 build.py 生成。
tasks.register<Exec>("signWithRepoTestKey") {
    group = "jide"
    description = "用 testkey.pk8/x509.pem 签名 debug APK，输出 app/build/outputs/apk/testkey/（与 build.py 同证书，仅供设备测试）。"
    dependsOn("assembleDebug")

    val unsignedApk = File(buildRoot, "outputs/apk/debug/app-debug.apk")
    // 刻意不写 dist/：dist 只放 build.py 的无损产物，避免两条来源的包混在一起。
    val signedApk = File(buildRoot, "outputs/apk/testkey/jide-testkey-signed.apk")

    doFirst {
        val sdk = listOfNotNull(
            rootProject.file("local.properties").takeIf { it.isFile }?.let { file ->
                Properties().apply { file.inputStream().use { load(it) } }.getProperty("sdk.dir")
            }?.let { File(it) },
            System.getenv("ANDROID_HOME")?.let { File(it) },
            System.getenv("ANDROID_SDK_ROOT")?.let { File(it) }
        ).firstOrNull { it.isDirectory }
            ?: throw GradleException("找不到 Android SDK：请设置 local.properties 的 sdk.dir 或 ANDROID_HOME")
        val apksigner = sdk.resolve("build-tools")
            .listFiles()
            ?.filter { it.isDirectory }
            ?.sortedByDescending { it.name }
            ?.map { it.resolve("lib/apksigner.jar") }
            ?.firstOrNull { it.isFile }
            ?: throw GradleException("找不到 apksigner：${sdk}/build-tools/*/lib/apksigner.jar")
        if (!unsignedApk.isFile) {
            throw GradleException("缺少 debug APK，先运行 assembleDebug：$unsignedApk")
        }
        signedApk.parentFile.mkdirs()
        signedApk.delete()
        commandLine(
            File(System.getProperty("java.home"), "bin/java").absolutePath,
            "-jar", apksigner.absolutePath,
            "sign",
            "--key", repo("testkey.pk8").absolutePath,
            "--cert", repo("testkey.x509.pem").absolutePath,
            "--v4-signing-enabled", "true",
            "--out", signedApk.absolutePath,
            unsignedApk.absolutePath
        )
    }

    doLast {
        logger.lifecycle("已生成 ${signedApk.absolutePath}")
    }
}
