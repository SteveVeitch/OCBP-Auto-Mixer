package com.ocbpautomixer.audio.diagnostics

import kotlin.math.PI
import kotlin.math.sin

/** Diagnostic truth only: rational absolute beat times, nonzero pickup, accented bars. */
object TimingFixtures {
    const val RATE = 48_000
    data class Manifest(val bpm: Int, val pickupFrames: Int, val beats: Int, val carrierHz: Int) {
        fun beatFrame(index: Int): Long = pickupFrames + (index.toLong() * RATE * 60 + bpm / 2) / bpm
        val totalFrames: Int get() = (beatFrame(beats) + RATE).toInt()
    }
    fun stereo(manifest: Manifest): FloatArray {
        val pcm = FloatArray(manifest.totalFrames * 2)
        for (beat in 0 until manifest.beats) {
            val start = manifest.beatFrame(beat).toInt()
            for (j in 0 until 480) {
                val envelope = sin(PI * j / 480)
                val value = ((if (beat % 4 == 0) .7 else .4) * envelope *
                    sin(2 * PI * manifest.carrierHz * j / RATE)).toFloat()
                pcm[(start + j) * 2] = value
                pcm[(start + j) * 2 + 1] = value
            }
        }
        return pcm
    }
}
