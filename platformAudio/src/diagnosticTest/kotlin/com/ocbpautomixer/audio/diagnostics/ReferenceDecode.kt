package com.ocbpautomixer.audio.diagnostics

import com.ocbpautomixer.core.audio.DecodePort
import com.ocbpautomixer.core.metadata.AudioSource
import java.io.DataOutputStream
import java.io.File

/** Independent waveform evidence lane; no detector, tags, sidecar or render-thread work. */
object ReferenceDecode {
    fun write(port: DecodePort, source: AudioSource, out: File) {
        val decoder = port.openDecoder(source)
        try {
            DataOutputStream(out.outputStream().buffered()).use { stream ->
                val chunk = FloatArray(8192)
                while (true) {
                    val frames = decoder.decodeNextChunk(chunk)
                    if (frames <= 0) break
                    for (i in 0 until frames * 2) stream.writeFloat(chunk[i])
                }
            }
        } catch (e: Exception) {
            File(out.path + ".error.txt").writeText("Partial independent reference: $e")
        } finally { decoder.close() }
    }
}
