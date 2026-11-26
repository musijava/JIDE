// JIDE 的 Android Studio / Gradle 入口。
// 同一棵树仍可用 build.py（aapt2 + javac + d8 + apksigner）手工构建，两者共用
// src/java、src/res、src/AndroidManifest.xml、assets、libs、shim，不复制源码。
plugins {
    id("com.android.application") version "8.13.0" apply false
}
