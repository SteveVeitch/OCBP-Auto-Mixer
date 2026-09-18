package com.ocbpautomixer.app

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Story 3.11 diagnostics (user-directed instrumentation): proves [DiagLogSink.install] replaces
 * stdout with a tee that lands the same bytes in `build/logs/ocbp-diag.log` while keeping the
 * console stream functional, and that the file actually receives a print from the app's own
 * println channel — the channel the engine's per-tick watcher diagnostics and the controller's
 * [OCBP-MIX] logObs lines use. The global stream replacement is fully restored after each test.
 */
class DiagLogSinkTest {
    private val originalOut = System.out
    private val originalErr = System.err

    @Before
    fun setUp() {
        DiagLogSink.resetForTest()
        DiagLogSink.install()
    }

    @After
    fun tearDown() {
        System.setOut(originalOut)
        System.setErr(originalErr)
    }

    private fun logFile(): File = checkNotNull(DiagLogSink.logFile)

    @Test
    fun installCreatesLogInRepoBuildDir() {
        val file = logFile()
        assertTrue("log must live under a build/logs directory", file.path.replace('\\', '/').contains("/build/logs/"))
        assertTrue("log file must exist after install", file.exists())
    }

    @Test
    fun printlnLandsInLogFile() {
        val file = logFile()
        val marker = "[OCBP-MIX] diag-sink-test marker ${System.nanoTime()}"
        println(marker)
        System.out.flush()
        val lines = Files.readAllLines(file.toPath())
        // Append mode + session headers mean the marker may sit anywhere after the last header;
        // the tee guarantees the exact string lands untouched.
        assertTrue("marker line must appear in the log", lines.any { it.contains(marker) })
    }

    @Test
    fun errChannelAlsoTees() {
        val file = logFile()
        val marker = "[OCBP-MIX] diag-sink-err marker ${System.nanoTime()}"
        System.err.println(marker)
        System.err.flush()
        val lines = Files.readAllLines(file.toPath())
        assertTrue("stderr marker line must appear in the log", lines.any { it.contains(marker) })
    }
}