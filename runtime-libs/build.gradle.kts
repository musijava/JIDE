plugins {
    `java-library`
}

// 预编译运行库模块
//
// libs/ 下的 jar 由 build.py 与 libs/jdt/fetch-dependencies.py 固定版本。Gradle 不能把
// 它们直接当文件依赖喂给应用模块：AGP 对本地 jar 走的是 DexFileDependencies 任务，
// 该任务的 D8 没有全局合成类输出，遇到 ecj.jar / jdt.core 里的 record 类会报
// "Attempt to create a global synthetic for 'Record desugaring'"。
//
// 这里把它们合并成普通库模块（一个 jar），应用以 project 依赖引用，DEX 走正常
// 库/程序类路径，record 反糖与手工构建一致。
val repository: File = rootProject.projectDir

val prebuiltLibraries: ConfigurableFileCollection = files(
    repository.resolve("libs/ecj.jar"),
    repository.resolve("libs/d8-full.jar"),
    repository.resolve("libs/java-se-extras.jar"),
    fileTree(repository.resolve("libs/git")) { include("*.jar") },
    fileTree(repository.resolve("libs/jdt")) { include("*.jar") }
)

dependencies {
    // 这些 jar 自带完整的第三方类，没有需要在构建期解析的传递依赖。
}

tasks.named<Jar>("jar") {
    from(prebuiltLibraries.map { zipTree(it) })
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    // 与 APK 打包阶段一致：不保留原 jar 的清单与签名文件。
    exclude("META-INF/*.SF", "META-INF/*.RSA", "META-INF/*.DSA", "META-INF/MANIFEST.MF")
}
