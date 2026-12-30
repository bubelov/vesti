@file:OptIn(ExperimentalTestApi::class)

package org.vestifeed.ui.test

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import androidx.compose.ui.unit.Density
import java.io.File
import javax.imageio.ImageIO

/**
 * Runs a Compose UI test in a headless Skia scene of a known pixel size and
 * density, and saves a screenshot plus the semantics tree when the test fails.
 *
 * Unlike the plain `runComposeUiTest`, the explicit size and density make
 * desktop layout cases reproducible: 800x600 at 1x, a compact width, or a
 * fractional Wayland scale such as `Density(2.75f)`. Nothing here opens a
 * window or talks to the compositor, so it can run while the real app is open.
 *
 * Screenshots requested by a test are written only when `-Pvesti.screenshots`
 * is passed to Gradle (`./gradlew :ui:jvmTest -Pvesti.screenshots`); failure
 * artifacts are always written to `ui/build/ui-test-failures/`.
 */
@OptIn(ExperimentalTestApi::class)
fun runVestiUiTest(
    width: Int = 800,
    height: Int = 600,
    density: Density = Density(1f),
    block: suspend SkikoComposeUiTest.() -> Unit,
) = runSkikoComposeUiTest(
    size = Size(width.toFloat(), height.toFloat()),
    density = density,
) {
    try {
        block()
    } catch (failure: Throwable) {
        try {
            saveFailureArtifacts(failure)
        } catch (_: Throwable) {
            // A broken scene must not hide the original test failure.
        }
        throw failure
    }
}

/** Whether the current test run was started with `-Pvesti.screenshots`. */
fun screenshotsEnabled(): Boolean = System.getProperty(SCREENSHOT_PROPERTY) == "1"

/**
 * Saves the current scene as a PNG under `ui/build/ui-screens/` when
 * screenshots are enabled, and returns the file when one was written. Call it
 * at a stable point in a flow ("the reader is open", "search results landed")
 * to keep a visual record without asserting on every pixel.
 */
fun SkikoComposeUiTest.saveScreenshotIfEnabled(name: String): File? {
    if (!screenshotsEnabled()) return null
    return saveScreenshot(name)
}

/** Saves the current scene as a PNG regardless of [screenshotsEnabled]. */
fun SkikoComposeUiTest.saveScreenshot(name: String): File {
    val file = File(screenshotsDirectory(), "$name.png")
    file.parentFile.mkdirs()
    ImageIO.write(captureToImage().toAwtImage(), "png", file)
    println("vesti: screenshot saved: ${file.absolutePath}")
    return file
}

private fun SkikoComposeUiTest.saveFailureArtifacts(failure: Throwable) {
    val dir = File(
        System.getProperty(FAILURE_DIR_PROPERTY) ?: "build/ui-test-failures",
    ).apply { mkdirs() }
    val base = failureArtifactBaseName(failure)
    val png = File(dir, "$base.png")
    val tree = File(dir, "$base.txt")
    try {
        ImageIO.write(captureToImage().toAwtImage(), "png", png)
    } catch (_: Throwable) {
        // Keep trying the semantics dump even if rendering cannot be captured.
    }
    try {
        tree.writeText(onRoot().printToString())
    } catch (_: Throwable) {
        // Nothing more to save.
    }
    println("vesti: failure artifacts: ${png.absolutePath} and ${tree.absolutePath}")
}

/**
 * A stable file name from the stack: the first test frame, so two failures of
 * the same test overwrite rather than pile up timestamped files. Suspend test
 * lambdas appear as `FooTest$testName$1.invokeSuspend`; unwrap those to the
 * class and test name.
 */
private fun failureArtifactBaseName(failure: Throwable): String {
    val frame = failure.stackTrace.firstOrNull { it.className.contains("Test") }
        ?: return "failure"
    val className = frame.className.substringAfterLast('.')
    if ('$' in className) {
        val testClass = className.substringBefore('$')
        val method = className.substringAfter('$').substringBefore('$')
        if (method.isNotEmpty() && !method.all { it.isDigit() }) {
            return "$testClass.$method"
        }
        return testClass
    }
    return "$className.${frame.methodName}"
}

private fun screenshotsDirectory(): File =
    File(System.getProperty(SCREENSHOT_DIR_PROPERTY) ?: "build/ui-screens")

private const val SCREENSHOT_PROPERTY = "vesti.screenshots"
private const val SCREENSHOT_DIR_PROPERTY = "vesti.screenshot.dir"
private const val FAILURE_DIR_PROPERTY = "vesti.failure.dir"
