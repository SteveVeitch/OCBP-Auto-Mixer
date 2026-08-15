package com.ocbpautomixer.core.audio

/**
 * Seed placeholder for the render graph's committed state.
 *
 * Story 2.1 introduced this only to prove the lock-free publish/read
 * discipline via a synthetic test signal - it deliberately does NOT build Story
 * 2.5's full MixerState/command-pipeline/reducer. Story 2.5 replaces/expands this
 * type into the real MixerState (deck state, per-deck EQ/volume/gain, crossfader,
 * tempo/jog phase, automation-engaged flags). Do not add EQ/gain/crossfader fields
 * here - that is out of scope until then.
 */
data class RenderSnapshot(
    val testToneAmplitude: Float = 0f,
    val testToneFrequencyHz: Float = 0f,
)

/**
 * Pure port (AD-18 dependency-inversion pattern, established in Epic 1 for
 * TagExtractor/DatabaseDriverFactory/LibraryPicker): sharedCore defines the shape,
 * platformAudio implements the concrete real-time engine (Oboe on Android,
 * javax.sound.sampled on desktop), and composeApp's composition root wires the
 * concrete instance in. sharedCore must never depend on platformAudio.
 */
interface AudioEnginePort {
    /** Opens the output stream/line and starts the real-time render loop. */
    fun start()

    /** Stops and releases the output stream/line. Safe to call when not started. */
    fun stop()

    /**
     * Publishes a new committed snapshot for the render callback / writer thread to
     * read on its next cycle. Must be safe to call from the control thread while the
     * render callback is concurrently reading the previous snapshot (AD-14) - never
     * blocks, never mutates a value already handed to the render side in place.
     */
    fun publish(snapshot: RenderSnapshot)

    /**
     * Monotonic frame counter advanced ONLY by the real-time audio callback /
     * dedicated writer thread (AD-20) - never wall-clock, never advanced by this
     * getter itself. Nothing outside the audio callback/writer-thread and tests
     * may advance the clock.
     */
    fun currentFrame(): Long

    /**
     * Total underrun events observed since [start] (AD-13 policy: emit silence and
     * keep the clock advancing, never replan/hold - this counter is for
     * verification/logging, not remediation).
     */
    fun underrunCount(): Long

    /**
     * Story 2.3: pushes decoded audio frames (interleaved stereo float, 48 kHz - AD-15) from a
     * deck's decode-ahead IO thread (AD-13) into the real-time sink's decode ring buffer. Returns
     * the number of FRAMES actually accepted (may be less than [count] if the ring is full - the
     * caller must retry the remainder, never block here). Never call from the real-time audio
     * thread itself - this is a control/IO-thread-side write into the ring the audio thread reads.
     */
    fun pushDecodedFrames(frames: FloatArray, count: Int): Int

    /** Switches the real-time sink to play back pushed decoded frames instead of the Story 2.1 test tone (or silence). */
    fun useDecodedTrackSource()

    /** Switches the real-time sink back to silence/test-tone mode and discards any buffered decoded frames. */
    fun clearDecodedTrackSource()

    /**
     * Story 2.3 review: pauses/resumes the decoded-track source without discarding buffered
     * frames. While paused, the real-time sink emits silence and does NOT drain the ring buffer -
     * unlike [clearDecodedTrackSource], resuming continues exactly where playback left off with
     * zero data loss (Task 3's "PAUSED/STOPPED feed silence" requirement).
     */
    fun setDecodedSourcePaused(paused: Boolean)
}
