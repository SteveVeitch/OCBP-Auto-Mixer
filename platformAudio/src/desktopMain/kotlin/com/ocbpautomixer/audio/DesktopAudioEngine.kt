package com.ocbpautomixer.audio

import com.ocbpautomixer.core.audio.AudioEnginePort
import com.ocbpautomixer.core.audio.RenderSnapshot
import com.ocbpautomixer.core.audio.SnapshotHolder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine
import kotlin.math.PI
import kotlin.math.sin

/**
 * A trivial stand-in for the real per-deck decode-ahead ring buffer (Story 2.1's test-tone
 * source; Story 2.3 adds the genuine [DecodeRingBuffer]-backed source alongside this one - see
 * [DesktopAudioEngine]'s "active source" selection). [tryRead] reports whether a full block of
 * frames was available - for this synthetic test signal it always has data ready.
 */
private class RingBufferStub {
    private var phase = 0.0

    fun reset() {
        phase = 0.0
    }

    fun tryRead(mono: FloatArray, numFrames: Int, amplitude: Float, phaseIncrement: Double): Boolean {
        for (i in 0 until numFrames) {
            mono[i] = if (amplitude > 0f) (amplitude * sin(phase)).toFloat() else 0f
            phase += phaseIncrement
            if (phase >= 2.0 * PI) phase -= 2.0 * PI
        }
        return true
    }
}

/**
 * Desktop real-time output engine (Story 2.1 build spike; Story 2.3 adds real per-deck decoded
 * playback).
 *
 * There is no OS-driven audio callback on the javax.sound.sampled path, so a
 * dedicated writer thread plays the role AD-14/AD-20 assign to "the audio
 * callback": it owns the master frame clock (advances it, and ONLY it advances
 * it) and it never blocks on anything except the fixed-size [SourceDataLine]
 * buffer itself (a deliberate, bounded block - the same throttling role Oboe's
 * native callback gets from the OS on Android).
 *
 * AD-15's "WASAPI fixed buffer on Windows" is read pragmatically here as a
 * [SourceDataLine] opened with an explicit fixed buffer size - not raw WASAPI
 * exclusive mode (Story 2.1 decision).
 *
 * [start]/[stop] are `@Synchronized` on this instance: without it, a rapid
 * stop-then-start sequence issued from different callers could race the prior
 * writer thread's shutdown against a new line/thread being created concurrently.
 *
 * **Active source (Story 2.3):** the render loop reads from either the Story 2.1 test-tone
 * [RingBufferStub] or the real [DecodeRingBuffer] a [com.ocbpautomixer.core.audio.Deck] feeds via
 * [pushDecodedFrames], selected by [useDecodedTrackSource]/[clearDecodedTrackSource]. Defaults to
 * the test-tone source so the existing `AudioEngineSoakActivity`/`DesktopAudioEngineSoakMain`
 * harnesses keep working unchanged.
 */
class DesktopAudioEngine : AudioEnginePort {
    private val snapshotHolder = SnapshotHolder()
    private val frameCounter = AtomicLong(0)
    private val underrunCounter = AtomicLong(0)
    private val running = AtomicBoolean(false)
    private val ringBufferStub = RingBufferStub()
    private val decodeRingBuffer = DecodeRingBuffer(capacityFrames = DECODE_RING_CAPACITY_FRAMES)
    @Volatile private var usingDecodedTrackSource = false
    @Volatile private var decodedSourcePaused = false

    private var line: SourceDataLine? = null
    private var writerThread: Thread? = null
    private var underrunWatcherThread: Thread? = null

    /** True if the resolved line uses PCM_FLOAT; false if it fell back to 16-bit PCM at the sink boundary only. */
    var usingFloatFormat: Boolean = false
        private set

    @Synchronized
    override fun start() {
        if (running.get()) return

        val (resolvedLine, isFloat) = openLine()
        try {
            usingFloatFormat = isFloat
            frameCounter.set(0)
            underrunCounter.set(0)
            ringBufferStub.reset()
            decodeRingBuffer.clear()

            // Pre-fill the entire fixed buffer with silence BEFORE starting playback, so the
            // writer thread has a full runway and never races the OS mixer for the first few
            // chunks. Without this, the line starts fully empty and the writer thread's first
            // ~10ms chunk can drain before the second chunk lands (JIT warm-up/scheduling
            // jitter on the very first iterations), which reads as a spurious startup-transient
            // "underrun" that has nothing to do with steady-state discipline.
            val frameSizeBytes = resolvedLine.format.frameSize
            val silence = ByteArray(FIXED_BUFFER_FRAMES * frameSizeBytes)
            resolvedLine.write(silence, 0, silence.size)
            resolvedLine.start()

            line = resolvedLine
            running.set(true)
            val thread = Thread(::renderLoop, "ocbp-desktop-audio-writer")
            thread.isDaemon = true
            writerThread = thread
            thread.start()

            // AC-4 "is logged": a dedicated control-side thread, never the audio-writer thread
            // itself, so no I/O ever happens on the real-time-adjacent path (AD-14 discipline).
            val watcher = Thread(::underrunWatcherLoop, "ocbp-desktop-underrun-watcher")
            watcher.isDaemon = true
            underrunWatcherThread = watcher
            watcher.start()
        } catch (e: Exception) {
            // Never leave `running=true` with no line/thread - a later stop()
            // must not silently no-op after a failed start().
            running.set(false)
            resolvedLine.close()
            throw e
        }
    }

    @Synchronized
    override fun stop() {
        if (!running.getAndSet(false)) return
        writerThread?.join(JOIN_TIMEOUT_MS)
        writerThread = null
        underrunWatcherThread?.join(JOIN_TIMEOUT_MS)
        underrunWatcherThread = null
        line?.apply {
            stop()
            close()
        }
        line = null
    }

    override fun publish(snapshot: RenderSnapshot) {
        snapshotHolder.publish(snapshot)
    }

    override fun currentFrame(): Long = frameCounter.get()

    override fun underrunCount(): Long = underrunCounter.get()

    override fun pushDecodedFrames(frames: FloatArray, count: Int): Int = decodeRingBuffer.tryWrite(frames, count)

    override fun useDecodedTrackSource() {
        usingDecodedTrackSource = true
    }

    override fun clearDecodedTrackSource() {
        usingDecodedTrackSource = false
        decodedSourcePaused = false
        decodeRingBuffer.clear()
    }

    override fun setDecodedSourcePaused(paused: Boolean) {
        decodedSourcePaused = paused
    }

    /** Opens a fixed-buffer [SourceDataLine] at 48 kHz stereo, preferring PCM_FLOAT and
     *  falling back to 16-bit signed PCM only at the sink boundary if the resolved JDK's
     *  Windows mixer does not support float (recorded, never silently substituted - see
     *  [usingFloatFormat]). */
    private fun openLine(): Pair<SourceDataLine, Boolean> {
        val floatFormat = AudioFormat(
            AudioFormat.Encoding.PCM_FLOAT,
            SAMPLE_RATE.toFloat(),
            32,
            CHANNELS,
            CHANNELS * 4,
            SAMPLE_RATE.toFloat(),
            false,
        )
        val floatInfo = DataLine.Info(SourceDataLine::class.java, floatFormat, FIXED_BUFFER_FRAMES * CHANNELS * 4)

        if (AudioSystem.isLineSupported(floatInfo)) {
            val resolvedLine = AudioSystem.getLine(floatInfo) as SourceDataLine
            resolvedLine.open(floatFormat, FIXED_BUFFER_FRAMES * CHANNELS * 4)
            return resolvedLine to true
        }

        val pcm16Format = AudioFormat(
            AudioFormat.Encoding.PCM_SIGNED,
            SAMPLE_RATE.toFloat(),
            16,
            CHANNELS,
            CHANNELS * 2,
            SAMPLE_RATE.toFloat(),
            false,
        )
        val pcm16Info = DataLine.Info(SourceDataLine::class.java, pcm16Format, FIXED_BUFFER_FRAMES * CHANNELS * 2)
        val resolvedLine = AudioSystem.getLine(pcm16Info) as SourceDataLine
        resolvedLine.open(pcm16Format, FIXED_BUFFER_FRAMES * CHANNELS * 2)
        return resolvedLine to false
    }

    // --- Render-graph stages (Task 4, Story 2.1): named, no-op pass-throughs so Stories
    // 2.7 (EQ/gain) and 2.9 (crossfader/mixer) have seams to fill instead of a
    // monolithic function to restructure. Mirrors OboeEngine.cpp's stage shape. ---

    /** Story 2.7 fills this in with the real per-deck 3-band EQ. */
    private fun applyEqPassthrough(stereo: FloatArray, numFrames: Int) {
        // no-op this story
    }

    /** Story 2.7/2.9 fills this in with the real per-deck gain/transition envelope. */
    private fun applyGainPassthrough(stereo: FloatArray, numFrames: Int) {
        // no-op this story
    }

    /** AC-4: control-side underrun logging, polled off the real-time writer thread entirely. */
    private fun underrunWatcherLoop() {
        var lastLogged = 0L
        while (running.get()) {
            val current = underrunCounter.get()
            if (current != lastLogged) {
                println("[DesktopAudioEngine] underrun count is now $current (+${current - lastLogged})")
                lastLogged = current
            }
            Thread.sleep(UNDERRUN_WATCH_INTERVAL_MS)
        }
    }

    private fun renderLoop() {
        val currentLine = line ?: return
        val frameSizeBytes = currentLine.format.frameSize
        val bufferCapacityBytes = currentLine.bufferSize
        val chunkBytes = ByteBuffer.allocate(CHUNK_FRAMES * frameSizeBytes).order(ByteOrder.LITTLE_ENDIAN)
        // Interleaved stereo scratch buffer - shared by both sources so the render-graph stages
        // below always operate on the same shape regardless of which source fed it.
        val stereo = FloatArray(CHUNK_FRAMES * CHANNELS)
        var firstIteration = true

        while (running.get()) {
            // Underrun heuristic (AD-13): javax.sound.sampled has no direct xRun
            // counter like Oboe's. If the line's buffer had fully drained back to
            // its total capacity since our last write, the writer thread fell
            // behind real-time playback at least once during that gap.
            if (!firstIteration && currentLine.available() >= bufferCapacityBytes) {
                underrunCounter.incrementAndGet()
            }
            firstIteration = false

            val hasData = if (usingDecodedTrackSource) {
                if (decodedSourcePaused) {
                    // Task 3 (review, code review 2026-08-15): paused feeds silence WITHOUT
                    // draining the ring buffer, so resuming continues exactly where playback
                    // left off with zero data loss (unlike clearDecodedTrackSource's discard).
                    for (i in 0 until CHUNK_FRAMES * CHANNELS) stereo[i] = 0f
                    true // not an underrun - this is deliberate silence, not starvation
                } else {
                    val framesRead = decodeRingBuffer.tryRead(stereo, CHUNK_FRAMES)
                    if (framesRead < CHUNK_FRAMES) {
                        // Partial/zero read = underrun (AD-13): silence-fill the remainder, keep the
                        // clock advancing (below), never replan/hold. Counted here (a plain
                        // increment, not blocking); logged off this thread by the underrun
                        // watcher below (AD-14-adjacent discipline - avoid I/O on the thread
                        // that also owns the bounded-blocking SourceDataLine write).
                        for (i in framesRead * CHANNELS until CHUNK_FRAMES * CHANNELS) stereo[i] = 0f
                        underrunCounter.incrementAndGet()
                    }
                    framesRead > 0
                }
            } else {
                val snapshot = snapshotHolder.current()
                // Clamp defensively at the point of consumption: an out-of-range
                // published value must never reach the sink unclamped.
                val amplitude = snapshot.testToneAmplitude.coerceIn(0f, 1f)
                val frequency = snapshot.testToneFrequencyHz.coerceAtLeast(0f)
                val phaseIncrement = if (frequency > 0f) (2.0 * PI * frequency / SAMPLE_RATE) else 0.0
                val mono = FloatArray(CHUNK_FRAMES)
                val toneHasData = ringBufferStub.tryRead(mono, CHUNK_FRAMES, amplitude, phaseIncrement)
                for (i in 0 until CHUNK_FRAMES) {
                    stereo[i * CHANNELS] = mono[i]
                    stereo[i * CHANNELS + 1] = mono[i]
                }
                if (!toneHasData) underrunCounter.incrementAndGet()
                toneHasData
            }

            applyEqPassthrough(stereo, CHUNK_FRAMES)
            applyGainPassthrough(stereo, CHUNK_FRAMES)

            chunkBytes.clear()
            for (i in 0 until CHUNK_FRAMES * CHANNELS) {
                val sample = if (hasData) stereo[i].coerceIn(-1f, 1f) else 0f
                if (usingFloatFormat) {
                    chunkBytes.putFloat(sample)
                } else {
                    chunkBytes.putShort((sample * Short.MAX_VALUE).toInt().toShort())
                }
            }

            // Blocking write is the deliberate, bounded throttle this thread relies
            // on in place of an OS-driven callback (AD-14/AD-20 discussion above).
            currentLine.write(chunkBytes.array(), 0, chunkBytes.position())

            // Master frame clock (AD-20): the ONLY place this counter advances.
            frameCounter.addAndGet(CHUNK_FRAMES.toLong())
        }
    }

    private companion object {
        const val SAMPLE_RATE = 48_000
        const val CHANNELS = 2
        /** ~10ms per write chunk at 48 kHz. */
        const val CHUNK_FRAMES = 480
        /** ~80ms fixed buffer (deliberately generous for a non-realtime-scheduled JVM thread). */
        const val FIXED_BUFFER_FRAMES = CHUNK_FRAMES * 8
        const val JOIN_TIMEOUT_MS = 2_000L
        /** ~3s of decode-ahead headroom at 48 kHz (Story 2.3) - comfortably outpaces steady-state playback consumption. */
        const val DECODE_RING_CAPACITY_FRAMES = SAMPLE_RATE * 3
        const val UNDERRUN_WATCH_INTERVAL_MS = 250L
    }
}
