package com.ocbpautomixer.audio

import com.ocbpautomixer.core.audio.AudioEnginePort
import com.ocbpautomixer.core.audio.BiquadCoefficients
import com.ocbpautomixer.core.audio.BiquadState
import com.ocbpautomixer.core.audio.DeckEqCoefficients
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
import kotlin.math.abs
import kotlin.math.sin

/** ~3s of decode-ahead headroom at 48 kHz (Story 2.3) - comfortably outpaces steady-state playback
 *  consumption. File-scope so the top-level [DeckSource] holder can size its own ring. */
private const val DECODE_RING_CAPACITY_FRAMES = 48_000 * 3

/** Story 3.4, Task 4: per-deck stretch scratch/backlog capacity in frames. The backlog must cover
 *  one full process() emission ([STRETCH_SCRATCH_FRAMES]) so a single call's output can never
 *  overflow-drop; the demand-fed stretch loop keeps steady-state backlog at ~0 regardless of how
 *  long a non-unity tempo persists (review fix: the old two-chunk bound overflow-dropped under
 *  sustained sub-unity tempo). */
private const val STRETCH_SCRATCH_FRAMES = 1920

/** Stereo SAMPLES ([STRETCH_SCRATCH_FRAMES] frames x 2 channels). */
private const val STRETCH_BACKLOG_SAMPLES = STRETCH_SCRATCH_FRAMES * 2

/** Story 3.4 review fix: input frames fed per stretch-loop iteration (~50 ms at 48 kHz). Small
 *  enough to keep process() latency bounded, large enough that priming converges in a few chunks. */
private const val STRETCH_INPUT_CHUNK_FRAMES = 2400

/** Story 3.4 review fix: slack added on top of ceil(remainingOutput * tempo) when demanding input,
 *  so fractional-carry effects cannot stall the loop one frame short. */
private const val STRETCH_INPUT_SLACK_FRAMES = 48

/** Hard cap on demand-loop iterations per chunk - guarantees termination even against a
 *  pathological port that accepts unlimited input while emitting nothing. */
private const val MAX_STRETCH_LOOP_ITERATIONS = 32

/** Stereo channel count used by all decode ring buffers and scratch arrays. */
private const val CHANNELS = 2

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

    // --- Story 3.4, Task 4: live SoundTouch time-stretch state (writer-thread-only) ---

    /**
     * This deck's SoundTouch port. CONSTRUCTED ONLY ON THE CONTROL THREAD - [DesktopAudioEngine.ensureStretcher]
     * (called from [DesktopAudioEngine.publish] when a committed snapshot first carries a genuinely
     * non-identity tempo, and from [DesktopAudioEngine.useDecodedTrackSource]) builds it via the
     * injectable factory so first-touch JNI/native-lib init can never land inside a writer-thread
     * chunk. Identity playback bypasses the processor entirely. CLOSED BY THE WRITER THREAD via the
     * retire handshake below (or directly by control when the engine is stopped) - never closed on
     * the control thread while the writer may be inside [SoundTouchPort.process].
     */
    @Volatile var soundTouch: SoundTouchPort? = null

    /**
     * Story 3.4 review fix: sticky flag recording that the factory already failed for this deck
     * (e.g. a permanently broken native dependency) - prevents retrying construction on every
     * publish and deduplicates the failure log. Control-thread bookkeeping.
     */
    @Volatile var stretchConstructionFailed = false

    /** Last tempo handed to [soundTouch] via setTempo (NaN = never set) - skips redundant JNI calls. Writer-thread-only. */
    @Volatile var appliedStretchTempo: Float = Float.NaN

    /**
     * Post-stretch output produced ahead of what the mix chunk has drained so far. The demand-fed
     * stretch loop appends here and drains into the mix target each iteration, so at steady state
     * the backlog returns to ~0 every chunk (Story 3.4 review fix: the old feed-once-per-chunk math
     * let it grow monotonically at sub-unity tempo until it overflow-dropped). Capacity covers one
     * full [STRETCH_SCRATCH_FRAMES] process() emission.
     */
    val stretchBacklog = FloatArray(STRETCH_BACKLOG_SAMPLES)
    var stretchBacklogFrames = 0

    /**
     * Retire handshake (Story 3.4 review fix for the teardown race): the control thread sets this
     * instead of closing [soundTouch] itself; the WRITER THREAD performs the close on its next pass
     * over this deck - single-owner mutation of the native handle, no use-after-free. Only checked/
     * cleared by the writer; only set by control (and honored immediately - direct close - when the
     * engine is stopped, where no concurrent writer exists).
     */
    val stretchRetirePending = AtomicBoolean(false)

    // --- Story 2.19: per-channel 3-band EQ filter memory (writer-thread-only, never touched by
    // the control thread - only the COEFFICIENTS, published via RenderSnapshot, cross threads).
    // Cascaded in series: bass -> mid -> treble, matching AD-2's chain order.
    val eqBassLeft = BiquadState()
    val eqBassRight = BiquadState()
    val eqMidLeft = BiquadState()
    val eqMidRight = BiquadState()
    val eqTrebleLeft = BiquadState()
    val eqTrebleRight = BiquadState()

    /** Zeroes every band/channel's filter memory (Story 2.19 AC-6) - called on
     *  [DesktopAudioEngine.clearDecodedTrackSource] so a filter's history never bleeds from one
     *  loaded track into the next. */
    fun resetEq() {
        eqBassLeft.reset()
        eqBassRight.reset()
        eqMidLeft.reset()
        eqMidRight.reset()
        eqTrebleLeft.reset()
        eqTrebleRight.reset()
    }

    /** Releases any native-backed stretcher and forgets its tempo/backlog state. WRITER-THREAD-ONLY
     *  (or control-side when the engine is stopped): [close] must never race an in-flight process(). */
    fun performStretcherRetire() {
        soundTouch?.close()
        soundTouch = null
        appliedStretchTempo = Float.NaN
        stretchBacklogFrames = 0
        stretchRetirePending.set(false)
    }

    /** Drains up to [maxFrames] frames from the head of [stretchBacklog] into [target] starting at
     *  [targetOffsetFrames]. Returns frames copied. Writer-thread-only. */
    fun drainBacklogInto(target: FloatArray, targetOffsetFrames: Int, maxFrames: Int): Int {
        val drained = stretchBacklogFrames.coerceAtMost(maxFrames)
        if (drained <= 0) return 0
        System.arraycopy(stretchBacklog, 0, target, targetOffsetFrames * CHANNELS, drained * CHANNELS)
        val remainingSamples = (stretchBacklogFrames - drained) * CHANNELS
        if (remainingSamples > 0) {
            System.arraycopy(stretchBacklog, drained * CHANNELS, stretchBacklog, 0, remainingSamples)
        }
        stretchBacklogFrames -= drained
        return drained
    }

    /** Appends one process() emission to the backlog. Writer-thread-only. The fail-safe drop branch
     *  is structurally unreachable today (emission is capped at [STRETCH_SCRATCH_FRAMES], which the
     *  backlog capacity covers after each iteration's drain) but must never silently corrupt audio. */
    fun appendBacklog(scratch: FloatArray, emittedFrames: Int): Int {
        var dropped = 0
        val space = STRETCH_BACKLOG_SAMPLES / CHANNELS - stretchBacklogFrames
        if (space < emittedFrames) {
            dropped = emittedFrames - space
        }
        val copyFrames = emittedFrames.coerceAtMost(space)
        if (copyFrames > 0) {
            System.arraycopy(scratch, 0, stretchBacklog, stretchBacklogFrames * CHANNELS, copyFrames * CHANNELS)
            stretchBacklogFrames += copyFrames
        }
        return dropped
    }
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
 *
 * **Live SoundTouch (Story 3.4, Task 4):** each engaged deck routes its ring read through its own
 * lazily-acquired [SoundTouchPort] when the committed snapshot carries a non-identity tempo for
 * that deck; identity playback bypasses the native processor entirely. The factory is injectable
 * so tests substitute a deterministic fake. A per-deck gain envelope from the same snapshot is
 * evaluated per output frame inside [mixDeckChunk] - the transition envelope lives exactly where
 * AD-21 places it, on each deck's own signal before the mixer sum.
 */
class DesktopAudioEngine(private val soundTouchFactory: () -> SoundTouchPort? = { DesktopSoundTouchBridge() }) : AudioEnginePort {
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

        // Story 3.4 review fix: reset every deck's render-side state BEFORE touching the audio
        // device. A restarted engine must never inherit stale audible positions/schedule counts
        // or the previous session's native SoundTouch processors (review parity with Android's
        // OboeEngine::stop() resets), and resetting first keeps that discipline deterministic
        // even when line-open fails on a device-less machine.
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
            // Story 3.4, Task 4: a full engine stop/restart also releases each deck's native
            // SoundTouch processor and its backlog - safe here because no writer thread exists
            // yet (the previous one was joined by stop()).
            it.performStretcherRetire()
        }

        val (resolvedLine, isFloat) = openLine()
        try {
            usingFloatFormat = isFloat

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
        // Story 3.4 review fix (stretcher teardown race): the writer thread is joined above, so
        // no process()/close race exists anymore and control can retire every deck's native
        // stretcher directly here. Single-owner discipline preserved: the WRITER owns the handle
        // while running (via the retire handshake), CONTROL owns it once stopped.
        deckSources.values.forEach { it.performStretcherRetire() }
    }

    override fun publish(snapshot: RenderSnapshot) {
        snapshotHolder.publish(snapshot)
        // Story 3.4 review fix (construction off the writer thread): pre-build each deck's
        // SoundTouch port on this (control) thread the moment a committed snapshot genuinely
        // needs it, so first-touch native-library init can never land inside a render chunk.
        // Genuinely-non-identity means positive AND outside IDENTITY_TEMPO_EPSILON - the exact
        // predicate the render side uses, so identity decks still never construct a processor.
        for ((deckId, tempo) in snapshot.tempos) {
            if (tempo > 0f && abs(tempo - 1f) >= IDENTITY_TEMPO_EPSILON) {
                ensureStretcher(deckId)
            }
        }
    }

    /**
     * Story 3.4 review fix: constructs [DeckSource.soundTouch] on the caller's thread - which is
     * only ever this control thread ([publish]) or a test setup thread - never the writer thread.
     *
     * The catch is deliberately [Throwable]: a broken native dependency surfaces as
     * [java.lang.UnsatisfiedLinkError]/[java.lang.ExceptionInInitializerError] (java.lang.Error
     * subclasses), which the previous `catch Exception` let ESCAPE onto whatever thread called
     * this - killing the writer/render path entirely. Any failure degrades that one deck to
     * identity playback with a single log line; the engine keeps rendering everything else.
     */
    private fun ensureStretcher(deckId: DeckId) {
        val source = deckSources.getValue(deckId)
        if (source.soundTouch != null || source.stretchConstructionFailed) return
        source.soundTouch = try {
            soundTouchFactory()
        } catch (t: Throwable) {
            source.stretchConstructionFailed = true
            println("[DesktopAudioEngine] SoundTouch factory failed (${t.message}); $deckId continues at identity tempo")
            null
        }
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
        // Story 2.19 (AC-6): a fresh load must never inherit the previous track's EQ filter
        // memory - reset all 3 bands x 2 channels of history (the coefficients themselves are
        // untouched here; they are published separately and persist across track loads, matching
        // real-DJ-mixer behavior where EQ knobs stay put regardless of what's loaded).
        source.resetEq()
        // Story 3.4, Task 4: a fresh load must never inherit the previous track's native
        // stretcher, its applied tempo or its unclaimed output backlog. Story 3.4 review fix
        // (teardown race): while the engine runs, the native handle is closed BY THE WRITER on
        // its next pass (retire handshake - single-owner close); when stopped there is no
        // concurrent chunk and control retires it immediately (also the deterministic unit-test
        // path, since tests drive chunks without start()).
        if (running.get()) {
            source.stretchRetirePending.set(true)
        } else {
            source.performStretcherRetire()
        }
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

    // Story 3.4, Task 4: fixed pre-allocated scratch receiving SoundTouch output before it is
    // accounted into the producing deck's backlog - same single-thread ownership as [mixScratch].
    private val stretchScratch = FloatArray(STRETCH_SCRATCH_FRAMES * CHANNELS)

    // Story 3.4 review fix (demand-fed stretch): fixed pre-allocated scratch holding the input
    // frames handed to process() each demand-loop iteration - same single-thread ownership.
    private val stretchInputScratch = FloatArray(STRETCH_INPUT_CHUNK_FRAMES * CHANNELS)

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
        // Story 3.4: ONE committed-snapshot read per chunk - the schedule, tempos and envelopes
        // must all come from the same generation (a mid-chunk republish would otherwise tear
        // across decks). Same single-read discipline as before, just hoisted to cover the new
        // maps too.
        val snapshot = snapshotHolder.current()
        val temposByDeck = snapshot.tempos
        val envelopesByDeck = snapshot.envelopes
        val crossfaderGainsByDeck = snapshot.crossfaderGains
        val eqCoefficientsByDeck = snapshot.eqCoefficients
        for (deckId in DeckId.entries) {
            val source = deckSources[deckId] ?: continue
            if (!source.usingDecodedTrackSource) continue
            if (source.decodedSourcePaused) continue
            // Story 3.4 review fix (teardown race): honor a pending retire BEFORE this deck's
            // chunk runs - the writer thread owns the native handle while the engine runs, so
            // the close happens HERE, never on the control thread.
            if (source.stretchRetirePending.get()) source.performStretcherRetire()
            val target = if (anySounding) mixScratch else stereo
            anySounding = true
            // Story 3.4: the OUTPUT-timeline position of this chunk's first frame. Envelopes are
            // indexed against post-stretch audible positions - what is actually heard.
            val chunkStartAudible = source.audibleFramesConsumed.get()

            // Story 3.4 review rework: routeThroughStretcher now owns the ring read END-TO-END.
            // In stretch mode it demands input proportional to the output still needed (so a
            // sustained sub-unity tempo produces full chunks forever, backlog steady at ~0);
            // in identity mode it is a pure passthrough read - bit-exact with the pre-3.4
            // behavior - after first draining any backlog stranded by a stretch that just
            // crossed back to identity (no stale replay, no dropped frames). Sets
            // [lastChunkRingDry] as the honest starvation signal for underrun accounting.
            val outFrames = routeThroughStretcher(source, temposByDeck[deckId], target, frames)

            // --- Story 2.19: real per-deck 3-band EQ (AD-2 chain order: stretch -> EQ -> gain) ---
            // Cascaded bass -> mid -> treble, each band's own left/right filter state, applied to
            // this deck's OWN signal before the transition-envelope/crossfader gain multiply below
            // and before the mixer sum. A deck absent from eqCoefficientsByDeck uses
            // DeckEqCoefficients.IDENTITY (a real, provable no-op - see BiquadTest's identity
            // invariant).
            if (outFrames > 0) {
                val eq = eqCoefficientsByDeck[deckId] ?: DeckEqCoefficients.IDENTITY
                applyEqBand(eq.bass, source.eqBassLeft, source.eqBassRight, target, outFrames)
                applyEqBand(eq.mid, source.eqMidLeft, source.eqMidRight, target, outFrames)
                applyEqBand(eq.treble, source.eqTrebleLeft, source.eqTrebleRight, target, outFrames)
            }

            // --- Story 3.4, Task 4: real per-deck transition envelope (replaces applyGainPassthrough) ---
            // Story 2.18: now ALSO folds in this deck's crossfader gain (AD-2's "mixer/crossfader"
            // stage) - both are per-deck, pre-sum multiplies, so they combine into ONE per-frame
            // multiply rather than a second full pass over the buffer. Evaluated per output frame
            // at that frame's own audible position, BEFORE the mixer sum - exactly where AD-21
            // places the envelope (on each deck's own signal). A deck absent from either map plays
            // at identity gain (1f) for that factor, preserving every pre-existing path.
            //
            // Story 2.18 critical fix: this loop previously only ran `if (ramp != null && ...)`,
            // which SKIPPED it entirely whenever no transition envelope was active - the common
            // case. The crossfader must apply regardless of whether an envelope is active, so the
            // guard is now `outFrames > 0` alone; each factor independently defaults to identity.
            val ramp = envelopesByDeck[deckId]
            // Clamp at the point of consumption AND fail closed on NaN/Inf — mirrors OboeEngine's
            // native setter clamp, so both targets treat a rogue direct-engine publish the same
            // (review patch, Story 2.18; NaN would otherwise multiply NaN into every sample).
            val crossfaderGain = crossfaderGainsByDeck[deckId]
                ?.let { gain -> if (gain.isFinite()) gain.coerceIn(0f, 1f) else 1f }
                ?: 1f
            if (outFrames > 0) {
                var position = chunkStartAudible
                var i = 0
                val end = outFrames * CHANNELS
                while (i < end) {
                    val envGain = ramp?.gainAt(position) ?: 1f
                    val gain = envGain * crossfaderGain
                    target[i] *= gain
                    target[i + 1] *= gain
                    i += CHANNELS
                    position++
                }
            }

            // Story 2.13 (Prep D, AD-20): the ONLY place this deck's audible position advances -
            // Story 3.4 semantics shift: by OUT frames genuinely produced (post-stretch), never by
            // `frames` (the requested chunk size), so a partial/underrun read or a FIFO still
            // priming never claims audio that was not really there.
            val audibleNow = source.audibleFramesConsumed.addAndGet(outFrames.toLong())
            // Story 3.2 (AD-20/AD-14): evaluate THIS deck's committed schedule segment right where
            // its audible position advanced - allocation-free, no boxing, index math over the
            // precomputed LongArray only. Skipped exactly where the existing skips are above (a
            // cleared or paused deck is never evaluated - a paused deck's slots cannot close,
            // matching Story 2.13's pause-freeze semantics). Underrun-honest by construction: an
            // underrun advances the position by the short count only, delaying closure by
            // exactly the missing frames, never faking completion.
            val deckSchedule = snapshot.schedule.decks[deckId]
            if (deckSchedule != null) {
                val targets = deckSchedule.barTargetFrames
                var counted = source.completedScheduleTargets.get() - deckSchedule.baseCompletedTargets
                if (counted < 0) counted = 0
                var index = counted
                while (index < targets.size && targets[index] <= audibleNow) index++
                if (index > counted) source.completedScheduleTargets.addAndGet(index - counted)
            }
            // Story 3.4: silence-fill discipline splits in two. A short RING read (or a
            // demand-loop that found the ring empty while still needing output) is a genuine
            // underrun (counted below); a stretch FIFO still priming - ring data consumed but
            // no emission yet, or an iteration-cap exit with the ring still supplying input -
            // is processing latency (~100ms, AD-16) and must NOT count as starvation. Both
            // cases leave the tail zeroed so nothing stale leaks into the mix.
            if (outFrames < frames) {
                java.util.Arrays.fill(target, outFrames * CHANNELS, frames * CHANNELS, 0f)
            }
            if (lastChunkRingDry) {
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

    // --- desktopTest-only introspection seams: same-module test source sets assert writer-thread
    // stretch state without needing an audio device. Production code never calls these. ---

    /** This deck's pending post-stretch backlog, in output frames. */
    internal fun stretchBacklogFramesForTest(deckId: DeckId): Int =
        deckSources.getValue(deckId).stretchBacklogFrames

    /** Last tempo applied to this deck's stretcher (NaN = none applied yet). */
    internal fun appliedStretchTempoForTest(deckId: DeckId): Float =
        deckSources.getValue(deckId).appliedStretchTempo

    /**
     * Writer-thread scratch flag (same single-thread ownership as [mixScratch]): set by
     * [routeThroughStretcher] to report whether THIS chunk ended in genuine ring starvation -
     * the demand loop needed more input but the decode-ahead ring was empty. FIFO-priming
     * silence (input consumed, no emission yet) does NOT count. Drives underrun accounting.
     */
    private var lastChunkRingDry = false

    // Story 3.4 review fix: overflow drops from [DeckSource.appendBacklog] are accumulated here
    // by the writer thread and REPORTED by the underrun watcher - never println'd inline on the
    // real-time-adjacent writer path (AD-14). Structurally unreachable at current capacities;
    // kept as a fail-safe tripwire.
    private val stretchOverflowCounter = AtomicLong(0)

    /**
     * Story 2.19: applies one EQ band's biquad filter to `target[0 until outFrames*CHANNELS)`,
     * processing the interleaved-stereo left/right channels independently through their own
     * [BiquadState] (separate filter memory per channel) but the SAME [coefficients]. Called three
     * times per deck per chunk (bass, then mid, then treble - each band's output feeds the next),
     * matching the cascaded topology `2-19-real-eq-dsp.md` pins.
     */
    private fun applyEqBand(coefficients: BiquadCoefficients, left: BiquadState, right: BiquadState, target: FloatArray, outFrames: Int) {
        // Review patch (Story 2.19, ECH-1): fail this band closed to identity when any coefficient
        // is non-finite. coerceIn-style clamps are NaN-transparent and the sink clamp passes NaN
        // through, so one rogue NaN would poison both channels' y1/y2 IIR history until the next
        // track load. Same "guard at the crossing into the audio path" discipline Story 2.18's
        // review applied to master/crossfader. Checked once per band per chunk, not per sample.
        val safeCoefficients =
            if (coefficients.b0.isFinite() && coefficients.b1.isFinite() && coefficients.b2.isFinite() &&
                coefficients.a1.isFinite() && coefficients.a2.isFinite()
            ) coefficients else BiquadCoefficients.IDENTITY
        var i = 0
        val end = outFrames * CHANNELS
        while (i < end) {
            target[i] = left.process(safeCoefficients, target[i])
            target[i + 1] = right.process(safeCoefficients, target[i + 1])
            i += CHANNELS
        }
    }

    /**
     * Story 3.4, Task 4 (review rework): routes this deck's chunk through its SoundTouch
     * stretcher when [tempo] is genuinely non-identity, or passes the ring straight through when
     * it is not. OWNS THE RING READ end-to-end and returns OUTPUT frames present at the head of
     * [target] (capped at [maxFrames]); the caller silence-fills anything past that.
     *
     * Stretch mode is DEMAND-FED: each iteration drains the backlog, then feeds input scaled by
     * the output still needed (`ceil(remaining * tempo)` + slack), so a sustained sub-unity tempo
     * keeps producing full chunks with the backlog steady near zero - the old feed-once-per-chunk
     * math could only emit what one fixed ring read produced and structurally broke after about
     * two seconds of sub-unity playback.
     *
     * Identity mode first flushes any backlog stranded by a stretch that just crossed back to
     * identity (FIFO order preserved - no stale replay, no dropped audio), then performs the
     * exact pre-3.4 direct read: bit-for-bit identical whenever no stretch ever ran.
     */
    private fun routeThroughStretcher(source: DeckSource, tempo: Float?, target: FloatArray, maxFrames: Int): Int {
        // The identity predicate doubles as the port-boundary guard: NaN fails `> 0f`, so a
        // garbage tempo can never reach setTempo/process - parity with Android's OboeEngine check.
        val stretchTempo: Float? = tempo?.takeIf { it > 0f && abs(it - 1f) >= IDENTITY_TEMPO_EPSILON }
        val stretcher = if (stretchTempo != null) {
            source.soundTouch
        } else {
            null
        }

        if (stretcher == null) {
            // Identity / bypassed path: no committed tempo, ~unity tempo, non-positive/NaN
            // tempo, or a deck degraded to passthrough after a factory failure. Construction
            // deliberately does NOT happen here - ensureStretcher() built the port on the
            // control thread at publish time, so a null here means "genuinely unavailable".
            var produced = source.drainBacklogInto(target, 0, maxFrames)
            var dry = false
            if (produced < maxFrames) {
                val got = source.decodeRingBuffer.tryRead(target, produced, maxFrames - produced)
                dry = got < maxFrames - produced
                produced += got
            }
            lastChunkRingDry = dry
            return produced
        }

        if (source.appliedStretchTempo != stretchTempo) {
            stretcher.setTempo(stretchTempo!!)
            source.appliedStretchTempo = stretchTempo
        }

        var outFrames = source.drainBacklogInto(target, 0, maxFrames)
        var ringDry = false
        var iterations = 0
        while (outFrames < maxFrames && iterations++ < MAX_STRETCH_LOOP_ITERATIONS) {
            val remainingOut = maxFrames - outFrames
            val wantInput = minOf(
                STRETCH_INPUT_CHUNK_FRAMES,
                kotlin.math.ceil(remainingOut * stretchTempo!!).toInt() + STRETCH_INPUT_SLACK_FRAMES,
            )
            val got = source.decodeRingBuffer.tryRead(stretchInputScratch, wantInput)
            if (got == 0) {
                // Ring genuinely empty while output is still owed - real starvation, not FIFO
                // latency. Count it; silence-fill happens in the caller as for any short read.
                ringDry = true
                break
            }
            // SoundTouch buffers internally: emission may lag input (FIFO priming) - that is
            // latency, never starvation, and the loop simply keeps feeding next iteration.
            val emitted = stretcher.process(stretchInputScratch, got, stretchScratch, STRETCH_SCRATCH_FRAMES)
                .coerceIn(0, STRETCH_SCRATCH_FRAMES)
            if (emitted > 0) {
                val dropped = source.appendBacklog(stretchScratch, emitted)
                if (dropped > 0) stretchOverflowCounter.addAndGet(dropped.toLong())
                outFrames += source.drainBacklogInto(target, outFrames, maxFrames - outFrames)
            }
        }
        lastChunkRingDry = ringDry
        return outFrames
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

    // --- Render-graph stages (Task 4, Story 2.1): named seams so each stage lands as its own
    // function instead of a monolithic one to restructure. Mirrors OboeEngine.cpp's stage shape.
    // EQ (Story 2.19) is real but applied earlier, per-deck, inside mixDeckChunk's per-deck loop
    // (applyEqBand - AD-2 chain order: stretch -> EQ -> gain, before the mixer sum) - NOT here;
    // there is deliberately no post-mix EQ stage anymore (that was the bug Story 2.19 fixed). The
    // per-deck crossfader gain is applied in that same per-deck loop, folded into the transition
    // envelope multiply (both are per-deck, pre-sum). Only master volume is a true post-mix stage. ---

    /**
     * Story 2.18 (AD-2's "master" render-graph stage): the single final gain applied AFTER the
     * two decks are summed, right before the sink - regardless of source (decoded-track mix or
     * the Story 2.1 test-tone fallback). `internal`, not `private`, matching [mixDeckChunk]'s own
     * rationale: `desktopTest` drives this deterministically without an audio device.
     */
    internal fun applyMasterVolume(stereo: FloatArray, numFrames: Int, masterVolume: Float) {
        // coerceIn is NaN-transparent; fail closed to unity on non-finite input (review patch,
        // Story 2.18 — a corrupt value must never multiply NaN into the samples below).
        val gain = if (masterVolume.isFinite()) masterVolume.coerceIn(0f, 1f) else 1f
        if (gain == 1f) return
        val end = numFrames * CHANNELS
        for (i in 0 until end) {
            stereo[i] *= gain
        }
    }

    /** AC-4: control-side underrun logging, polled off the real-time writer thread entirely.
     *  Story 3.4 review fix: also reports stretch-backlog overflow drops the same way - the
     *  writer thread only increments an atomic, never logs inline (AD-14). */
    private fun underrunWatcherLoop() {
        var lastLogged = 0L
        var lastOverflowLogged = 0L
        while (running.get()) {
            val current = underrunCounter.get()
            if (current != lastLogged) {
                println("[DesktopAudioEngine] underrun count is now $current (+${current - lastLogged})")
                lastLogged = current
            }
            val overflow = stretchOverflowCounter.get()
            if (overflow != lastOverflowLogged) {
                println("[DesktopAudioEngine] stretch backlog overflow drops now $overflow (+${overflow - lastOverflowLogged})")
                lastOverflowLogged = overflow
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

            // Story 2.19: EQ used to have a post-mix passthrough stage here (applyEqPassthrough) -
            // removed. Real EQ now runs per-deck, pre-mix, inside mixDeckChunk's per-deck loop
            // (applyEqBand), matching AD-2's chain order. Nothing replaces this call site.
            // Story 2.18: master volume is the last stage before the sink, applied uniformly to
            // BOTH the decoded-track mix and the test-tone fallback path above. Second
            // snapshotHolder.current() read within this chunk (mixDeckChunk already read one) -
            // an accepted, disclosed one-chunk-window tear, the same class already accepted for
            // Story 2.13's counters and Story 3.2's schedule index (not over-synchronized).
            applyMasterVolume(stereo, CHUNK_FRAMES, snapshotHolder.current().masterVolume)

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
        /** ~10ms per write chunk at 48 kHz. */
        const val CHUNK_FRAMES = 480
        /** ~80ms fixed buffer (deliberately generous for a non-realtime-scheduled JVM thread). */
        const val FIXED_BUFFER_FRAMES = CHUNK_FRAMES * 8
        const val JOIN_TIMEOUT_MS = 2_000L
        const val UNDERRUN_WATCH_INTERVAL_MS = 250L

        /** Story 3.4, Task 4: committed tempos within this epsilon of 1.0 bypass the stretcher -
         *  a ~unity ratio gains nothing from a native processor and identity keeps the path free. */
        const val IDENTITY_TEMPO_EPSILON = 1e-3f
    }
}
