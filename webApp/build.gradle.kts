import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.jetbrains.compose)
    alias(libs.plugins.compose.compiler)
}

kotlin {
    jvmToolchain(17)

    @OptIn(ExperimentalWasmDsl::class)
    wasmJs {
        browser {
            commonWebpackConfig {
                outputFileName = "vesti.js"
            }
        }
        binaries.executable()
    }

    sourceSets {
        getByName("wasmJsMain").dependencies {
            implementation(project(":shared"))
            implementation(project(":ui"))
            implementation(libs.kotlinx.browser)
            implementation(libs.androidx.sqlite)
            implementation(libs.androidx.sqlite.web)
            // The SQLite WASM build the web worker drives.
            npm("@sqlite.org/sqlite-wasm", "3.53.4-build2")
        }
    }
}

compose {
    dependencyCompatibility {
        // Coil 3.6.3 is built against skiko 0.150.1 while Compose 1.13 resolves
        // 0.156.1, and Coil has no release for the newer skiko yet. The skew is
        // expected (skiko is a Compose implementation detail), so don't flag it.
        exclude("io.coil-kt.coil3")
    }
}
