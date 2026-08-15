package com.ocbpautomixer.audio

import java.io.ByteArrayInputStream
import java.io.File
import javax.sound.sampled.AudioFileFormat
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioInputStream
import javax.sound.sampled.AudioSystem

/**
 * Story 2.3 build-spike verification harness ONLY - generates a long WAV fixture for manual
 * on-device (Android) soak/pause verification (adb push target). Args: outputPath seconds.
 */
fun main(args: Array<String>) {
    val outputPath = args.getOrNull(0) ?: error("usage: outputPath seconds")
    val seconds = args.getOrNull(1)?.toDouble() ?: 300.0
    val file = File(outputPath)

    val sampleRate = 44_100
    val channels = 2
    val frequencyHz = 440.0
    val format = AudioFormat(sampleRate.toFloat(), 16, channels, true, false)
    val frameCount = (sampleRate * seconds).toInt()
    val bytesPerFrame = channels * 2
    val data = ByteArray(frameCount * bytesPerFrame)
    for (i in 0 until frameCount) {
        val sample = (Short.MAX_VALUE * 0.2 * kotlin.math.sin(2.0 * Math.PI * frequencyHz * i / sampleRate)).toInt().toShort()
        for (c in 0 until channels) {
            val offset = i * bytesPerFrame + c * 2
            data[offset] = (sample.toInt() and 0xFF).toByte()
            data[offset + 1] = ((sample.toInt() shr 8) and 0xFF).toByte()
        }
    }
    val stream = AudioInputStream(ByteArrayInputStream(data), format, frameCount.toLong())
    AudioSystem.write(stream, AudioFileFormat.Type.WAVE, file)
    println("Wrote ${file.absolutePath} (${file.length() / 1_000_000}MB, ${seconds}s)")
}
