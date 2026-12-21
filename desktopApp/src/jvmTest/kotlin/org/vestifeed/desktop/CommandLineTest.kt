package org.vestifeed.desktop

import kotlin.test.Test
import kotlin.test.assertEquals

class CommandLineTest {

    @Test
    fun stderrDoesNotLeakIntoReturnedStdout() {
        val output = runCommand("sh", "-c", "echo warning >&2; printf 'out\\n'")
        assertEquals("out\n", output)
    }

    @Test
    fun nonzeroExitReturnsNull() {
        assertEquals(null, runCommand("sh", "-c", "echo nope; exit 1"))
    }
}
