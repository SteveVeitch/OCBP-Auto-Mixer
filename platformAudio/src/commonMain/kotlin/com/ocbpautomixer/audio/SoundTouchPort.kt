package com.ocbpautomixer.audio

/**
 * Platform port for SoundTouch 2.4.1 time-stretch/pitch processing (AD-16).
 *
 * Each instance wraps a single SoundTouch handle configured for 48 kHz stereo float
 * interleaved frames. The consumer feeds decoded frames in and receives time-stretched
 * frames out; the ratio is controlled by [setTempo] (1.0 = identity, 0.95 = 5% slower).
 *
 * This port does NOT own the render graph — it is a standalone primitive that a future
 * story wires between the decode ring buffer read and the EQ stage (see Story 2.15
 * Dev Notes for the integration path).
 */
interface SoundTouchPort : AutoCloseable {

    /**
     * Set the time-stretch tempo ratio.
     * @param tempo 1.0 = original speed, 0.95 = 5% slower, 1.05 = 5% faster.
     *              Clamped internally by SoundTouch to [0.5, 2.0].
     */
    fun setTempo(tempo: Float)

    /**
     * Set the pitch ratio (separate from tempo).
     * @param pitch 1.0 = original pitch, 2.0 = one octave up.
     */
    fun setPitch(pitch: Float)

    /**
     * Process interleaved stereo float frames through SoundTouch.
     *
     * @param input  Interleaved stereo float samples (L R L R ...).
     * @param inputFrames  Number of stereo frames in [input] (each frame = 2 floats).
     * @param output  Pre-allocated output buffer for processed samples.
     * @param outputFrames  Maximum number of stereo frames [output] can hold.
     * @return  Number of stereo frames actually written to [output].
     */
    fun process(input: FloatArray, inputFrames: Int, output: FloatArray, outputFrames: Int): Int

    override fun close()
}
