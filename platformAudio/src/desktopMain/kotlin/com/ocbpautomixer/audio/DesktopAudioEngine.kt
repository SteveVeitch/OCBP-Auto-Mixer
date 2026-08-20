package com.ocbpautomixer.audio

import com.ocbpautomixer.core.audio.AudioEnginePort
import com.ocbpautomixer.core.audio.RenderSnapshot
import com.ocbpautomixer.core.audio.SnapshotHolder
import com.ocbpautomixer.core.core.DeckId
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.EnumMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine
import kotlin.math.PI
import kotlin.math.sin

/** ~3s of decode-ahead headroom at 48 kHz (Story 2.3) - comfortably outpaces steady-state playback
 *  consumption. File-scope so the top-level [DeckSource] holder can size its own ring. */
private const val DECODE_RING_CAPACITY_FRAMES = 48_000 * 3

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
 * One deck's decoded-source state (Story 2.10): its own ring buffer plus per-deck
 * engaged/paused flags, so deck 1 and deck 2 can both be live at once and one can be
 * paused/cleared without touching the other. [tryWrite]/[tryRead] are the same lock-free
 * single-producer/single-consumer discipline as before, now scoped per deck.
 */
private class DeckSource {
    val decodeRingBuffer = DecodeRingBuffer(capacityFrames = DECODE_RING_CAPACITY_FRAMES)
    @Volatile var usingDecodedTrackSource = false
    @Volatile var decodedSourcePaused = false

    /**
     * Story 2.13 (Prep D, AD-20): true render-side audible position — frames actually read out
     * of [decodeRingBuffer] by [DesktopAudioEngine.mixDeckChunk] for real output, in 48 kHz
     * frames. Distinct from `Deck.positionFrames` (a decode-ahead proxy advanced at ring-*write*
     * time, running measurably ahead of this value by up to the ring's ~3s capacity) and from
     * [DesktopAudioEngine.currentFrame] (a single global engine-uptime counter, not per-deck).
     * Advanced ONLY inside [DesktopAudioEngine.mixDeckChunk] (the writer thread), by exactly the
     * frames genuinely read — a partial/underrun read advances this by the short-read count only,
     * never the full chunk size (underrun-honest: real silence is not simulated track progress).
     */
    val audibleFramesConsumed = AtomicLong(0)

    /**
     * Story 3.2 (AD-20/AD-14): monotonic count of committed schedule targets whose frame this
     * deck's TRUE audible position has passed, since the last reset ([clearDecodedTrackSource]
     * or engine start). Advanced ONLY inside [DesktopAudioEngine.mixDeckChunk] (the writer
     * thread) — the control-thread-observable "schedule slot closed" signal exposed through
     * `AudioEnginePort.completedScheduleTargets`. Underrun-honest by construction: evaluation
     * compares against the framesRead-advanced audible position only, so an underrun delays slot
     * closure by exactly the missing frames and never fakes completion; a paused deck is skipped
     * entirely (its slots cannot close), matching Story 2.13's pause-freeze semantics.
     */
    val completedScheduleTargets = AtomicInteger(0)
}

/**
 * Desktop real-time output engine (Story 2.1 build spike; Story 2.3 adds real per-deck decoded
 * playback; Story 2.10 makes decoded playback per-deck so two decks mix).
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
 * **Active sources (Story 2.10):** each deck has its own [DeckSource] selected by
 * [useDecodedTrackSource]/[clearDecodedTrackSource]/[setDecodedSourcePaused] on that deck. The
 * render loop mixes every engaged deck (see [mixDeckChunk]) or falls back to the Story 2.1
 * test-tone [RingBufferStub] only while NO deck is engaged - so the existing
 * `AudioEngineSoakActivity`/`DesktopAudioEngineSoakMain` harnesses keep working unchanged, and
 * a second deck can come and go without disturbing a playing first deck.
 */
class DesktopAudioEngine : AudioEnginePort {
    private val snapshotHolder = SnapshotHolder()
    private val frameCounter = AtomicLong(0)
    private val underrunCounter = AtomicLong(0)
    private val running = AtomicBoolean(false)
    private val ringBufferStub = RingBufferStub()
    private val deckSources = EnumMap<DeckId, DeckSource>(DeckId::class.java).also { map ->
        DeckId.entries.forEach { map[it] = DeckSource() }
    }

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
            deckSources.values.forEach {
                it.decodeRingBuffer.clear()
                // Review, code review 2026-08-16: a full engine stop/restart must reset every
                // deck's audible position too, matching Android's OboeEngine::stop() (which
                // resets mAudibleFramesConsumed alongside its own ring clear) - without this a
                // stale value could survive a restart with no intervening clearDecodedTrackSource
                // call, a platform-parity gap the code review caught.
                it.audibleFramesConsumed.set(0)
                // Story 3.2: same parity discipline for the schedule-completion counter - desktop
                // resets on start() AND in clearDecodedTrackSource; Android mirrors both.
                it.completedScheduleTargets.set(0)
            }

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

    /** Story 2.13 (Prep D, AD-20): see [DeckSource.audibleFramesConsumed]'s own KDoc for the
     *  exact semantics this getter exposes through the port. */
    override fun audiblePositionFrames(deckId: DeckId): Long = deckSources.getValue(deckId).audibleFramesConsumed.get()

    // Story 3.2 Task 3: the real per-deck render-side completion counter (see
    // DeckSource.completedScheduleTargets' KDoc for the exact semantics).
    override fun completedScheduleTargets(deckId: DeckId): Int = deckSources.getValue(deckId).completedScheduleTargets.get()

    override fun pushDecodedFrames(deckId: DeckId, frames: FloatArray, count: Int): Int =
        deckSources.getValue(deckId).decodeRingBuffer.tryWrite(frames, count)

    override fun useDecodedTrackSource(deckId: DeckId) {
        deckSources.getValue(deckId).usingDecodedTrackSource = true
    }

    override fun clearDecodedTrackSource(deckId: DeckId) {
        val source = deckSources.getValue(deckId)
        source.usingDecodedTrackSource = false
        source.decodedSourcePaused = false
        source.decodeRingBuffer.clear()
        // Story 2.13: a fresh load (or an explicit clear) must never carry over a stale audible
        // position from whatever track this deck previously played.
        source.audibleFramesConsumed.set(0)
        // Story 3.2: the completion counter resets with it - a fresh load's schedule starts from
        // base 0 against a zeroed position, so any stale count would corrupt closure indices.
        source.completedScheduleTargets.set(0)
    }

    override fun setDecodedSourcePaused(deckId: DeckId, paused: Boolean) {
        deckSources.getValue(deckId).decodedSourcePaused = paused
    }

    /** Story 2.10: true while at least one deck has its decoded source engaged - the render loop
     *  then mixes decks instead of falling back to the Story 2.1 test tone. */
    private fun anyDeckUsingDecodedSource(): Boolean =
        deckSources.values.any { it.usingDecodedTrackSource }

    // Story 2.10: fixed pre-allocated scratch for the second sounding deck inside mixDeckChunk.
    // Owned by the (single) writer thread when the engine is running, and by whichever test
    // thread calls mixDeckChunk directly otherwise - never shared concurrently.
    private val mixScratch = FloatArray(CHUNK_FRAMES * CHANNELS)

    /**
     * Story 2.10: mixes every deck whose decoded source is engaged into [stereo] (pre-zeroed by
     * this method). Returns true if at least one deck sounded - all-decks-paused is deliberate
     * silence, NOT starvation, so it is never counted as an underrun. The first sounding deck
     * reads straight into [stereo]; the second sounding deck reads into [mixScratch] and sums,
     * with the summed mix clamped to the valid sample range (two decks can legitimately sum past
     * +/-1.0). Any deck that reads only partial frames is silence-filled and counted as one
     * underrun (AD-13: keep the clock advancing, never replan/hold).
     *
     * `internal` (not private) so desktopTest can drive the mix deterministically without an
     * audio device - same-module test source sets share internal visibility. [numFrames] is
     * clamped defensively to [CHUNK_FRAMES] so a stray caller can never overflow [mixScratch].
     */
    internal fun mixDeckChunk(stereo: FloatArray, numFrames: Int): Boolean {
        val frames = minOf(numFrames, CHUNK_FRAMES)
        var anySounding = false
        var anyPartialRead = false
        java.util.Arrays.fill(stereo, 0, frames * CHANNELS, 0f)
        for (deckId in DeckId.entries) {
            val source = deckSources[deckId] ?: continue
            if (!source.usingDecodedTrackSource) continue
            if (source.decodedSourcePaused) continue
            val target = if (anySounding) mixScratch else stereo
            anySounding = true
            val framesRead = source.decodeRingBuffer.tryRead(target, frames)
            // Story 2.13 (Prep D, AD-20): the ONLY place this deck's audible position advances -
            // by framesRead (frames genuinely consumed), never by `frames` (the requested chunk
            // size), so a partial/underrun read never claims audio that was not really there.
            val audibleNow = source.audibleFramesConsumed.addAndGet(framesRead.toLong())
            // Story 3.2 (AD-20/AD-14): evaluate THIS deck's committed schedule segment right where
            // its audible position advanced - allocation-free, no boxing, index math over the
            // precomputed LongArray only. Skipped exactly where the existing skips are above (a
            // cleared or paused deck is never evaluated - a paused deck's slots cannot close,
            // matching Story 2.13's pause-freeze semantics). Underrun-honest by construction: an
            // underrun advances the position by the short-read count only, delaying closure by
            // exactly the missing frames, never faking completion.
            val deckSchedule = snapshotHolder.current().schedule.decks[deckId]
            if (deckSchedule != null) {
                val targets = deckSchedule.barTargetFrames
                var counted = source.completedScheduleTargets.get() - deckSchedule.baseCompletedTargets
                if (counted < 0) counted = 0
                var index = counted
                while (index < targets.size && targets[index] <= audibleNow) index++
                if (index > counted) source.completedScheduleTargets.addAndGet(index - counted)
            }
            if (framesRead < frames) {
                java.util.Arrays.fill(target, framesRead * CHANNELS, frames * CHANNELS, 0f)
                anyPartialRead = true
            }
            if (target === mixScratch) {
                for (i in 0 until frames * CHANNELS) {
                    val summed = stereo[i] + mixScratch[i]
                    stereo[i] = if (summed > 1f) 1f else if (summed < -1f) -1f else summed
                }
            }
        }
        if (anyPartialRead) underrunCounter.incrementAndGet()
        return anySounding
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

            val hasData = if (anyDeckUsingDecodedSource()) {
                // Story 2.10: mix all engaged decks. All-decks-paused returns true (deliberate
                // silence) so the sink does not re-zero `stereo` - which is already all zeros in
                // that case - and never counts it as an underrun.
                mixDeckChunk(stereo, CHUNK_FRAMES)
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
        const val UNDERRUN_WATCH_INTERVAL_MS = 250L
    }
}
