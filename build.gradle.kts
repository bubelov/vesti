buildscript {
    dependencies {
        // Overrides the Kotlin version bundled with AGP's built-in Kotlin support
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:${libs.versions.kotlin.get()}")
    }
}

plugins {
    // this is necessary to avoid the plugins to be loaded multiple times
    // in each subproject's classloader
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.kotlin.multiplatform.library) apply false
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.jetbrains.compose) apply false
    alias(libs.plugins.compose.compiler) apply false
}

// The settings use FAIL_ON_PROJECT_REPOS, so the Kotlin plugin may not add its
// Node/Yarn/Binaryen distribution repositories. Node and Yarn are installed on
// this machine, and a previous wasm build already downloaded wasm-opt into
// ~/.gradle/binaryen, so use those instead of downloading anything.
plugins.withType<org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsPlugin> {
    the<org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsEnvSpec>().download.set(false)
}
plugins.withType<org.jetbrains.kotlin.gradle.targets.js.yarn.YarnPlugin> {
    the<org.jetbrains.kotlin.gradle.targets.js.yarn.YarnRootEnvSpec>().download.set(false)
}
plugins.withType<org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsRootPlugin> {
    the<org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsEnvSpec>().download.set(false)
}
plugins.withType<org.jetbrains.kotlin.gradle.targets.wasm.yarn.WasmYarnPlugin> {
    the<org.jetbrains.kotlin.gradle.targets.wasm.yarn.WasmYarnRootEnvSpec>().download.set(false)
    // Override the ws version pinned by the Kotlin/Wasm tooling (GHSA-96hv-2xvq-fx4p,
    // GHSA-37g9-w4hg-h9qr).
    the<org.jetbrains.kotlin.gradle.targets.wasm.yarn.WasmYarnRootExtension>()
        .resolution("ws", "8.23.4")
}

// Kotlin 2.5 registers Node and Binaryen specs per target-bearing project, so
// configure the subprojects too, not just the root.
subprojects {
    plugins.withType<org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsPlugin> {
        the<org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsEnvSpec>().download.set(false)
    }
    plugins.withType<org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsPlugin> {
        the<org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsEnvSpec>().download.set(false)
    }
    plugins.withType<org.jetbrains.kotlin.gradle.targets.wasm.binaryen.BinaryenPlugin> {
        the<org.jetbrains.kotlin.gradle.targets.wasm.binaryen.BinaryenEnvSpec>().useLocalBinaryen()
    }
}

/**
 * Points a Binaryen environment at the `wasm-opt` a previous build downloaded,
 * since Arch does not package it and the plugin may not add its repository.
 */
fun org.jetbrains.kotlin.gradle.targets.wasm.binaryen.BinaryenEnvSpec.useLocalBinaryen() {
    download.set(false)
    val wasmOpt = File(System.getProperty("user.home"), ".gradle/binaryen")
        .listFiles()
        ?.filter { it.isDirectory && it.name.startsWith("binaryen-version_") }
        ?.maxByOrNull { it.name }
        ?.let { File(it, "bin/wasm-opt") }
        ?.takeIf { it.canExecute() }
    if (wasmOpt != null) command.set(wasmOpt.absolutePath)
}
