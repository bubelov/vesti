import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.compose.reload.gradle.ComposeHotRun

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.jetbrains.compose)
    alias(libs.plugins.compose.compiler)
}

kotlin {
    jvmToolchain(17)

    jvm()

    sourceSets {
        getByName("jvmMain").dependencies {
            implementation(project(":shared"))
            implementation(project(":ui"))
            implementation(libs.compose.desktop)
            implementation(libs.kotlinx.coroutines.core)
            // In-app audio playback (podcasts): the JVM audio module backed by
            // rodio, so the shared player UI works instead of handing files to
            // the system media player.
            implementation(libs.composemediaplayer.audio)
            // The synchronous, native-bundled SQLite driver the desktop host
            // opens; unlike Android there is no system SQLite to fall back on.
            implementation(libs.androidx.sqlite.bundled.jvm)
        }

        getByName("jvmTest").dependencies {
            implementation(kotlin("test"))
        }

        getByName("commonMain").dependencies {
            // The generated Res accessors for the window icon live in commonMain,
            // so the loader that dereferences them has to be on this classpath.
            implementation(libs.compose.components.resources)
        }
    }
}

compose.desktop {
    application {
        mainClass = "org.vestifeed.desktop.MainKt"

        // The rodio audio backend loads JNI natives; JDK 24+ warns (and later
        // releases will block) restricted native access without this.
        jvmArgs += listOf("--enable-native-access=ALL-UNNAMED")

        nativeDistributions {
            // The .deb launcher otherwise shows the Kotlin/Compose default icon;
            // the other targets need .ico/.icns variants and keep their defaults.
            // jpackage cannot read SVG, so this is the mark rasterized from
            // composeResources/drawable/icon.svg (see the note there).
            linux {
                iconFile.set(project.file("src/jvmMain/resources/icon.png"))
            }
            targetFormats(
                TargetFormat.Dmg,
                TargetFormat.Msi,
                TargetFormat.Deb,
            )
            packageName = "Vesti"
            packageVersion = "1.0.0"
        }
    }
}

compose.resources {
    // Only Main.kt reads the window icon; nothing here is part of a public API.
    publicResClass = false
    // Single-module resources are sourced from commonMain and get their accessors
    // generated there even though this module only targets JVM.
    packageOfResClass = "org.vestifeed.desktop.resources"
}

compose {
    dependencyCompatibility {
        // Coil 3.6.3 is built against skiko 0.150.1 while Compose 1.13 resolves
        // 0.156.1, and Coil has no release for the newer skiko yet. The skew is
        // expected (skiko is a Compose implementation detail), so don't flag it.
        exclude("io.coil-kt.coil3")
    }
}

/*
 * The desktop updater's view of the running build: which version it is and when
 * it was built. The numbers are read from :app rather than repeated here, so an
 * AppImage can never disagree with the APK, and the build time is the same
 * `vestiBuildTime` that stamps the Android build and the published metadata
 * (see `devtools publish`). Kept as a resource so it lands in the package
 * without generating sources.
 */
private val appBuildScript = file("../app/build.gradle.kts").readText()
private val appVersionName = Regex("""versionName\s*=\s*"([^"]+)"""")
    .find(appBuildScript)?.groupValues?.get(1)
    ?: error("could not read versionName from app/build.gradle.kts")
private val appVersionCode = Regex("""versionCode\s*=\s*(\d+)""")
    .find(appBuildScript)?.groupValues?.get(1)?.toInt()
    ?: error("could not read versionCode from app/build.gradle.kts")

private val desktopBuildInfoDir = layout.buildDirectory.dir("generated/build-info")
private val desktopBuildTime = providers.gradleProperty("vestiBuildTime").orElse("0")

val writeDesktopBuildInfo = tasks.register("writeDesktopBuildInfo") {
    val output = desktopBuildInfoDir.map { it.file("desktop-build.properties") }
    inputs.property("versionName", appVersionName)
    inputs.property("versionCode", appVersionCode)
    inputs.property("buildTime", desktopBuildTime)
    outputs.file(output)
    doLast {
        output.get().asFile.apply {
            parentFile.mkdirs()
            writeText(
                listOf(
                    "versionName=$appVersionName",
                    "versionCode=$appVersionCode",
                    "buildTime=${desktopBuildTime.get()}",
                ).joinToString("\n", postfix = "\n"),
            )
        }
    }
}

// The properties file has to exist before the resources are processed, and
// `srcDir` only takes directories, so the dependency is explicit.
kotlin.sourceSets.getByName("jvmMain").resources.srcDir(desktopBuildInfoDir)
tasks.named("jvmProcessResources") { dependsOn(writeDesktopBuildInfo) }

// Compose Hot Reload launches the app with its own JVM, so the hot tasks do not
// inherit `compose.desktop.application.jvmArgs`. They need the same native
// access flag as `run`: the rodio audio backend loads JNI natives, and SQLite's
// bundled driver and Skiko use the FFM API.
tasks.withType<ComposeHotRun>().configureEach {
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}
