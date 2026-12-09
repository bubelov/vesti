package org.vestifeed.desktop

import java.util.concurrent.TimeUnit

/**
 * Runs a short-lived command, returning its output, or null if it is missing,
 * fails or does not finish within two seconds.
 */
internal fun runCommand(vararg command: String): String? = runCatching {
    val process = ProcessBuilder(*command).redirectErrorStream(true).start()
    val output = process.inputStream.bufferedReader().use { it.readText() }
    if (!process.waitFor(2, TimeUnit.SECONDS)) {
        process.destroyForcibly()
        null
    } else if (process.exitValue() == 0) {
        output
    } else {
        null
    }
}.getOrNull()
