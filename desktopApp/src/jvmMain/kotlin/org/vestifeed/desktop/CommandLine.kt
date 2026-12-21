package org.vestifeed.desktop

import java.util.concurrent.TimeUnit

/**
 * Runs a short-lived command, returning its output, or null if it is missing,
 * fails or does not finish within two seconds.
 */
internal fun runCommand(vararg command: String): String? = runCatching {
    val process = ProcessBuilder(*command).redirectErrorStream(true).start()
    val output = StringBuffer()
    // Drain the pipe concurrently: waiting first would deadlock on a command
    // whose output fills the pipe buffer, and reading first would make the
    // timeout below wait for EOF instead of bounding the command.
    val reader = Thread {
        runCatching {
            process.inputStream.bufferedReader().use { input ->
                val buffer = CharArray(4096)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.append(buffer, 0, read)
                }
            }
        }
    }.apply {
        isDaemon = true
        start()
    }

    val finished = process.waitFor(2, TimeUnit.SECONDS)
    if (!finished) {
        process.destroyForcibly()
        process.waitFor(1, TimeUnit.SECONDS)
        return@runCatching null
    }
    reader.join(1_000)
    if (process.exitValue() == 0) output.toString() else null
}.getOrNull()
