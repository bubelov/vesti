import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.gradle.api.tasks.testing.Test

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.jetbrains.compose)
    alias(libs.plugins.compose.compiler)
}

kotlin {
    jvmToolchain(17)

    android {
        namespace = "org.vestifeed.ui"
        // Compose Multiplatform 1.14 requires compileSdk 37.2.
        compileSdk {
            version = release(37) { minorApiLevel = 2 }
        }
        minSdk = 33

        // Required for Compose Resources (the Material Symbols icon font) to be
        // assembled and packaged into the Android host's assets.
        androidResources {
            enable = true
        }
    }

    jvm()

    @OptIn(ExperimentalWasmDsl::class)
    wasmJs {
        browser()
    }

    sourceSets {
        commonMain.dependencies {
            implementation(project(":shared"))
            // Exposed because the Android app hosts these composables, which
            // needs the Compose types on its classpath.
            api(libs.compose.runtime)
            api(libs.compose.ui)
            implementation(libs.compose.foundation)
            implementation(libs.compose.material3)
            // Bundles the Material Symbols icon font and resolves it on every
            // platform (Android, JVM and wasm).
            implementation(libs.compose.components.resources)
            implementation(libs.navigationevent.compose)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.datetime)
            implementation(libs.coil.compose)
            implementation(libs.coil.network.ktor)
            implementation(libs.coil.svg)
            implementation(libs.okio)
        }

        jvmMain.dependencies {
            implementation(libs.compose.desktop)
        }

        androidMain.dependencies {
            // ActivityResultLauncher for the system "save file" document picker.
            implementation(libs.androidx.activity)
            implementation(libs.androidx.browser)
            // Podcast playback outside the activity: ExoPlayer owns the audio and
            // MediaSessionService keeps the process foreground with the screen
            // off.
            implementation(libs.androidx.media3.exoplayer)
            implementation(libs.androidx.media3.session)
        }

        jvmTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.androidx.sqlite.bundled.jvm)
            implementation(libs.compose.ui.test)
        }
    }
}

compose.resources {
    // The generated accessors (Res.font.…) are only used inside :ui.
    publicResClass = false
    packageOfResClass = "org.vestifeed.ui.resources"
}

// `-Pvesti.screenshots` makes the UI tests also write screenshots under
// build/ui-screens; failure screenshots and semantics dumps always go to
// build/ui-test-failures. The test helper reads these paths (see VestiUiTest.kt).
tasks.withType<Test>().configureEach {
    providers.gradleProperty("vesti.screenshots").orNull?.let {
        systemProperty("vesti.screenshots", if (it == "1" || it.isEmpty()) "1" else it)
    }
    systemProperty("vesti.screenshot.dir", layout.buildDirectory.dir("ui-screens").get().asFile.absolutePath)
    systemProperty("vesti.failure.dir", layout.buildDirectory.dir("ui-test-failures").get().asFile.absolutePath)
}

compose {
    dependencyCompatibility {
        // Coil 3.6.3 is built against skiko 0.150.1 while Compose 1.14 resolves
        // 0.158.0, and Coil has no release for the newer skiko yet. The skew is
        // expected (skiko is a Compose implementation detail), so don't flag it.
        exclude("io.coil-kt.coil3")
    }
}
