package com.ocbpautomixer.app

import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.PrintStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Small diagnostic file sink: tees every `System.out`/`System.err` write into
 * `build/logs/ocbp-diag.log` (in the repo root it can find — see [resolveLogFile]) while ALSO
 * keeping the on-console output, so a `:composeApp:run` that is killed, backgrounded, or
 * redirected never loses the desktop engine's per-tick diagnostics. Installed once at startup
 * ([install]); deliberately zero-dependency and call-site-free — every `println` in the app (the
 * `[DesktopAudioEngine]` watcher flood, `[OCBP-MIX]` logObs lines, the startup marker) flows
 * through the same replaced streams, none of which run on the AD-14 audio-writer thread (the
 * writer thread only touches atomics and never logs inline).
 */
object DiagLogSink {
    private val formatter: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    private var installed = false

    /** The file being written, or null if the sink could not be opened. */
    @Volatile var logFile: File? = null
        private set

    /** Test seam: lets a desktopTest force a fresh install even though a prior test already ran
     *  one (the global `installed` flag would otherwise skip re-install after the test harness
     *  restored the original streams). Same `*ForTest` pattern as the engine's
     *  `yieldDecodeRingForTest`. */
    internal fun resetForTest() {
        installed = false
        logFile = null
    }

    /** Replaces [System.out]/[System.err] with a tee to the console plus the diag log. Idempotent. */
    fun install() {
        if (installed) return
        installed = true
        val logFile = resolveLogFile()
        val fileStream = try {
            logFile.parentFile?.mkdirs()
            FileOutputStream(logFile, /* append */ true)
        } catch (_: Exception) {
            // Never let a logging sink take the app down; console-only continues.
            this.logFile = null
            return
        }
        System.setOut(PrintStream(TeeOutputStream(System.out, fileStream), /* autoFlush */ true))
        System.setErr(PrintStream(TeeOutputStream(System.err, fileStream), /* autoFlush */ true))
        fileStream.write(("=== ${LocalDateTime.now().format(formatter)} OCBP Auto Mixer diagnostic session ===" + System.lineSeparator()).toByteArray(Charsets.UTF_8))
        this.logFile = logFile
    }

    /**
     * Walks up from `user.dir` looking for the repo marker (`settings.gradle.kts`), so a launch
     * from Gradle (whose run task cwd is the module dir) still lands in the repository's
     * `build/logs/`; falls back to `user.dir/build/logs/` for launches outside the repo tree
     * (e.g. a packaged build).
     */
    private fun resolveLogFile(): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            if (File(dir, "settings.gradle.kts").exists()) {
                return File(dir, "build/logs/ocbp-diag.log")
            }
            dir = dir.parentFile
        }
        return File(System.getProperty("user.dir"), "build/logs/ocbp-diag.log")
    }

    /** Writes every byte to both the original console stream and the file. */
    private class TeeOutputStream(
        private val console: OutputStream,
        private val file: OutputStream,
    ) : OutputStream() {
        override fun write(b: Int) {
            console.write(b)
            file.write(b)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            console.write(b, off, len)
            file.write(b, off, len)
        }

        override fun flush() {
            console.flush()
            file.flush()
        }
    }
}