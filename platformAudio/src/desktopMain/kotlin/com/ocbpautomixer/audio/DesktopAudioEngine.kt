package com.ocbpautomixer.audio

import com.ocbpautomixer.core.audio.AudioEnginePort
import com.ocbpautomixer.core.audio.BiquadCoefficients
import com.ocbpautomixer.core.audio.BiquadState
import com.ocbpautomixer.core.audio.BlendFeedbackSlot
import com.ocbpautomixer.core.audio.BlendControl
import com.ocbpautomixer.core.audio.BlendOutcome
import com.ocbpautomixer.core.audio.BlendProgram
import com.ocbpautomixer.core.audio.DeckBlendProgram
import com.ocbpautomixer.core.audio.DeckEqCoefficients
import com.ocbpautomixer.core.audio.DeckProgramFeedback
import com.ocbpautomixer.core.audio.EqBandCurve
import com.ocbpautomixer.core.audio.GainPolyline
import com.ocbpautomixer.core.audio.JogBend
import com.ocbpautomixer.core.audio.JogBendMath
import com.ocbpautomixer.core.audio.ProgramActivation
import com.ocbpautomixer.core.audio.RenderSnapshot
import com.ocbpautomixer.core.audio.SnapshotHolder
import com.ocbpautomixer.core.core.DeckId
import com.ocbpautomixer.core.core.EqBand
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.EnumMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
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

/** Story 3.4, Task 4 redesign (underrun fix): per-step output capacity in frames for the stretch
 *  producer's [SoundTouchPort.process] emission. One bounded emission per producer step keeps the
 *  native call small and deterministic; the producer refuses to consume input unless the
 *  post-stretch ring can hold a full emission, so no emission is ever dropped. */
private const val STRETCH_SCRATCH_FRAMES = 1920

/** Story 3.4 review fix: input frames fed per stretch-producer step (~50 ms at 48 kHz). Small
 *  enough to keep process() latency bounded, large enough that priming converges quickly. */
private const val STRETCH_INPUT_CHUNK_FRAMES = 2400

/**
 * One-time FIFO fill the stretch producer repays on engagement (~100ms = the AD-16 processing
 * latency). After that the producer only consumes input as real time makes it owed, so it can
 * never outpace the deck's decode-ahead.
 */
private const val STRETCH_LOOKAHEAD_FRAMES = 4800

/** Story 3.4 redesign: capacity of each deck's POST-STRETCH ring in output frames. The writer
 *  drains only this ring (never runs the native processor), and the producer keeps it topped up
 *  ahead of the 10ms chunk budget, so ~1s of pre-stretched headroom absorbs both producer jitter
 *  and the decode-ahead already providing ~3s behind it. */
private const val POST_STRETCH_RING_CAPACITY_FRAMES = 48_000

/** Story 3.4 redesign: idle re-check delay when no deck currently needs stretch work. */
private const val STRETCH_PRODUCER_IDLE_SLEEP_MS = 2L

/** Stereo channel count used by all decode ring buffers and scratch arrays. */
private const val CHANNELS = 2

/** Story 5.13 (AD-25): tape pulled per jog-resampler refill step, in frames. The resampler pulls
 *  lazily in small blocks and compacts the consumed prefix, so the un-drained carry between chunks
 *  is bounded by this size — which keeps it comfortably under one output chunk
 *  ([DesktopAudioEngine.CHUNK_FRAMES]), so the lossless re-handoff to the plain ring path (on
 *  revoke) always fits its remainder into a single chunk. */
private const val JOG_TAPE_BLOCK_FRAMES = 256

/** Story 5.13: capacity of each deck's jog tape staging buffer, in frames — one block plus a
 *  small lookahead margin for the linear-interpolation "next" sample. Fixed-size, never allocated
 *  on the audio thread (AD-14). */
private const val JOG_TAPE_CAPACITY_FRAMES = JOG_TAPE_BLOCK_FRAMES + 4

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

    /**
     * Story 7.4 (AD-30): monotonic decode-source continuity generation. Incremented exactly when
     * this deck's decoded source is reset underneath a committed blend program
     * ([DesktopAudioEngine.clearDecodedTrackSource], [DesktopAudioEngine.seekResetDeckPosition]) - a
     * program compiled against the previous generation is then invalidated rather than applied to a
     * repositioned stream. Never incremented for a pause/resume (the ring and position survive).
     */
    val sourceGeneration = AtomicLong(0)

    // --- Story 7.4 (AD-29/AD-32/AD-33): writer-thread-owned blend adoption state ---
    // Control never mutates any of these; it publishes the program and reads back the feedback
    // slot. `blendRevision == 0` means "this deck has no active program entry".

    /** The active program revision for this deck (0 = none). Writer-thread-owned. */
    var blendRevision = 0L

    /** The program's own source-generation echo, reported in feedback verbatim. */
    var blendProgramGeneration = 0L

    /** Genuine paired origins captured from the program at adoption (AD-30). */
    var blendSourceOrigin = 0L
    var blendAudibleOrigin = 0L

    /** Playback rate in force when the program was adopted (the feedback's rate epoch). */
    var blendRateEpoch = 1f

    /** Observed release frame in the gate timeline (-1 = still held / no gate). AD-33: observed only. */
    var blendReleasedFrame = -1L

    /** Frame at which the program's last target executed (-1 = not completed). */
    var blendCompletedFrame = -1L

    /** The current latched outcome for this revision. */
    var blendLastOutcome = BlendOutcome.NOT_READY

    /** The last revision invalidated by a source-generation change: never re-adopted. */
    var blendStaleRevision = 0L

    /**
     * Cancellation/completion latch (AD-32): while true the deck keeps the last evaluated
     * program-driven gain/EQ instead of reverting to identity ("a cancelled fade never un-mutes").
     * Cleared only by a newer revision or a source-generation change.
     */
    var blendLatchActive = false
    var blendLatchGain = 1f
    var blendLatchBass: BiquadCoefficients? = null
    var blendLatchMid: BiquadCoefficients? = null
    var blendLatchTreble: BiquadCoefficients? = null

    // --- Story 3.4, Task 4 + redesign: live SoundTouch time-stretch state ---
    //
    // Redesign (underrun fix): SoundTouch.process() NEVER runs on the real-time writer thread.
    // A dedicated per-engine stretch-producer thread consumes the decode ring and writes
    // pre-stretched output into [postStretchRing]; the writer only DRAINS that ring. The
    // ~100ms processing latency (AD-16) now lives entirely on the producer side, off the 10ms
    // chunk budget; precisely the armed-deck cost that previously over-ran every chunk.

    /**
     * This deck's SoundTouch port. CONSTRUCTED ONLY ON THE CONTROL THREAD - [DesktopAudioEngine.ensureStretcher]
     * (called from [DesktopAudioEngine.publish] when a committed snapshot first carries a genuinely
     * non-identity tempo, and from [DesktopAudioEngine.useDecodedTrackSource]) builds it via the
     * injectable factory so first-touch JNI/native-lib init can never land inside a writer-thread
     * chunk. Identity playback bypasses the processor entirely. PROCESSED ONLY ON THE STRETCH
     * PRODUCER THREAD - never on the writer. CLOSED BY THE WRITER THREAD via the retire handshake
     * below (or directly by control when the engine is stopped or the producer is joined) - never
     * closed by control while the producer may be inside [SoundTouchPort.process].
     */
    @Volatile var soundTouch: SoundTouchPort? = null

    /**
     * Story 3.4 review fix: sticky flag recording that the factory already failed for this deck
     * (e.g. a permanently broken native dependency) - prevents retrying construction on every
     * publish and deduplicates the failure log. Control-thread bookkeeping.
     */
    @Volatile var stretchConstructionFailed = false

    /**
     * The committed tempo this deck's producer should apply, published by the CONTROL thread
     * ([DesktopAudioEngine.publish]) - NaN means "no stretch committed right now". Only the
     * producer thread reads/writes [appliedStretchTempo]; this field is the control→producer
     * handoff.
     */
    @Volatile var stretchTargetTempo: Float = Float.NaN

    /** Last tempo handed to [soundTouch] via setTempo (NaN = never set) - skips redundant JNI
     *  calls. PRODUCER-thread-owned (the only thread that calls [SoundTouchPort.setTempo]). */
    @Volatile var appliedStretchTempo: Float = Float.NaN

    /** True while this deck's producer is expected to consume the decode ring into
     *  [postStretchRing]. Set by the control thread on publish (non-identity tempo committed) and
     *  cleared on identity/absent tempo, on clear, and on retire. Read by the producer thread. */
    @Volatile var stretchProducerEngaged = false

    /**
     * Decode-ring read-cursor ownership handoff between the writer (identity passthrough) and the
     * producer (stretch). Mutually exclusive by construction: the writer reads [decodeRingBuffer]
     * only while this flag is true; the producer reads it only while false. The read cursor itself
     * is single (a `DecodeRingBuffer` read index), so the handover is seamless - the producer's
     * first read starts where the writer's last identity chunk ended. Written by the writer thread
     * per chunk; read by the producer thread.
     */
    @Volatile var writerReadingDecodeRing = true

    /**
     * Producer's last observation of the DECODE ring: true when a step found zero decodable input
     * available while engaged. The writer reads this to decide whether a short [postStretchRing]
     * drain is genuine starvation (count it) or FIFO priming/processing latency (AD-16 - never an
     * underrun). Set by the producer thread each step.
     */
    @Volatile var stretchProducerDecodeStarvation = false

    /** True while the producer is inside [SoundTouchPort.process] for this deck. The retire
     *  handshake defers [performStretcherRetire] (i.e. `close()`) while true - the close can never
     *  race an in-flight native call. Set/cleared by the producer thread; read by the writer and
     *  control. */
    @Volatile var stretchProducerInFlight = false

    /**
     * Pacing state (underrun-fix): the producer must NOT consume the decode ring as fast as it
     * can - that drains the deck's decode-ahead (fed at ~real-time) and starves the writer every
     * chunk. Instead it consumes input only as it becomes "owed" by real time
     * (`elapsed × SAMPLE_RATE × tempo`) plus a one-time lookahead ([STRETCH_LOOKAHEAD_FRAMES]).
     * Control sets [stretchProducerEngagedNanos] and resets [stretchProducerConsumedInput] on
     * engagement; the producer thread (the only consumer) advances [stretchProducerConsumedInput].
     */
    @Volatile var stretchProducerEngagedNanos = 0L

    /** Total decode input frames this deck's producer has consumed since engagement. Producer-thread-owned. */
    @Volatile var stretchProducerConsumedInput = 0L

    /**
     * Post-stretch output the producer wrote ahead of what the writer has drained. SPSC:
     * the stretch-producer thread is the sole writer, the render writer thread the sole reader.
     * Zero JNI ever runs on the reader side.
     */
    val postStretchRing = DecodeRingBuffer(capacityFrames = POST_STRETCH_RING_CAPACITY_FRAMES)

    /**
     * Retire handshake (Story 3.4 review fix for the teardown race): the control thread sets this
     * instead of closing [soundTouch] itself; the WRITER THREAD performs the close on its next pass
     * over this deck - single-owner mutation of the native handle, no use-after-free. Only checked/
     * cleared by the writer; only set by control (and honored immediately - direct close - when the
     * engine is stopped, where no concurrent writer or producer exists).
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

    // --- Story 5.13 (AD-25): consumer-side per-deck jog resampler state. Writer-thread-only
    // (single consumer), fixed-size, no allocation on the audio path (AD-14). Engaged while the
    // committed snapshot carries a bend for this deck; disengaged (with a lossless one-chunk drain
    // of the carry) when the bend is revoked. A deck that never jogs never touches any of this.

    /** Staging buffer holding pre-EQ "tape" frames the full-rate readers (decode/post-stretch rings)
     *  have already yielded, so the fractional resampler can consume them at a variable rate. */
    val jogTape = FloatArray(JOG_TAPE_CAPACITY_FRAMES * CHANNELS)

    /** Valid frames in [jogTape], buffered at `[0 until jogTapeLen)`. */
    var jogTapeLen = 0

    /** Fractional read position within [jogTape], in frames. Its integer part is the current tape
     *  frame; the fraction is the interpolation phase carried across chunks (AC-4: exact, no drift). */
    var jogReadPos = 0.0

    /** Absolute audible frame ([audibleFramesConsumed] space) corresponding to `jogTape[0]`.
     *  Advanced by the consumed integer prefix on every compaction, so `jogStartAbsFrame +
     *  jogReadPos.toInt()` is always the deck's true post-stretch tape position (AC-4). */
    var jogStartAbsFrame = 0L

    /** True while the deck is reading through the jog resampler (a bend is committed or a carry is
     *  still draining) rather than the plain read path. */
    var jogEngaged = false

    /** Output frames elapsed since the current bend's onset. The rate law is keyed on THIS, not on
     *  the tape position: the bend integrates `(rate - 1)` against the deck's OUTPUT frames (the
     *  memlog's "audible output frames"), so over the window the tape advances by exactly
     *  `durationFrames + netShiftFrames` and the requested net shift is realized exactly (AC-1).
     *  Reset to 0 at every onset/re-anchor so the profile starts at `rate = 1` (AC-4 continuity). */
    var jogOutPos = 0L

    /** The bend currently being evaluated. A republish with a DIFFERENT bend is a mid-window
     *  re-anchor: [jogOutPos] resets to 0 (rate restarts at unity) while the tape read continues
     *  untouched, so the position stays continuous (AC-4). */
    var jogBendApplied: JogBend? = null

    /** Per-deck genuine decode-ahead emptiness for the jog path (review patch, 5.13): set by
     *  [refillJogTape] to the block read's true-starvation signal (a short-but-nonzero refill block
     *  is FIFO priming, NOT an underrun - mirroring the plain stretch path's split) and consumed by
     *  the jog-underrancy predicate instead of inferring starvation from a short output chunk. */
    var jogRingDry = false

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

    /** Releases any native-backed stretcher and forgets its tempo/post-stretch state. WRITER-THREAD-ONLY
     *  (or control-side when the engine is stopped and the producer is joined): [close] must never race
     *  an in-flight process(). The caller defers while [stretchProducerInFlight] is true. */
    fun performStretcherRetire() {
        soundTouch?.close()
        soundTouch = null
        appliedStretchTempo = Float.NaN
        stretchTargetTempo = Float.NaN
        stretchProducerEngaged = false
        stretchProducerDecodeStarvation = false
        postStretchRing.clear()
        stretchRetirePending.set(false)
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
 * **Live SoundTouch (Story 3.4, Task 4):** each deck's ring routes through its own lazily-acquired
 * [SoundTouchPort] when the committed snapshot carries a non-identity tempo for that deck; identity
 * playback bypasses the native processor entirely. The factory is injectable so tests substitute a
 * deterministic fake.
 *
 * **Stretch producer redesign (underrun fix):** the native processor NEVER runs on the render writer
 * thread. A dedicated daemon thread ([ocbp-desktop-stretch-producer]) owns every [SoundTouchPort]
 * call - it consumes each engaged deck's decode ring, applies [SoundTouchPort.setTempo] and produces
 * pre-stretched output into the deck's SPSC [DeckSource.postStretchRing]. The writer only drains that
 * ring inside [DesktopAudioEngine.mixDeckChunk]; per-chunk cost returns to the pre-3.4 cost (a ring
 * read) for EVERY deck including armed/awaiting ones. [DesktopAudioEngine.publish] hands committed
 * tempos to the producer via [DeckSource.stretchTargetTempo] and owns the decode-ring read-cursor
 * handoff ([DeckSource.writerReadingDecodeRing]). A per-deck gain envelope from the same snapshot is
 * evaluated per output frame inside [mixDeckChunk] - the transition envelope lives exactly where
 * AD-21 places it, on each deck's own signal before the mixer sum.
 */
class DesktopAudioEngine(
    private val soundTouchFactory: () -> SoundTouchPort? = { DesktopSoundTouchBridge() },
    // Story 5.14: injectable nano-time source for the stretch producer's PACING BUDGET only. The
    // master frame clock (AD-20, mixDeckChunk/currentFrame) stays on real System.nanoTime() and is
    // deliberately NOT routed through this seam - pacing is a wall-clock real-time budget, the
    // frame clock is the render authority. Defaulted so production callers are unaffected.
    private val nanoTime: () -> Long = System::nanoTime,
) : AudioEnginePort {
    /** Diagnostic-only: set while stopped, read after stop. Null on normal clients. */
    var diagnosticCapture: com.ocbpautomixer.audio.diagnostics.BoundedPcmCapture? = null
        set(value) { assertDiagnosticQuiescent(); field = value }
    @Volatile private var diagnosticWriter: Thread? = null
    fun assertDiagnosticQuiescent() {
        check(!running.get() && diagnosticWriter?.isAlive != true) { "Desktop writer not callback-quiescent; capture unavailable" }
    }
    private val snapshotHolder = SnapshotHolder()
    private val frameCounter = AtomicLong(0)
    private val underrunCounter = AtomicLong(0)
    private val running = AtomicBoolean(false)
    private val ringBufferStub = RingBufferStub()
    private val deckSources = EnumMap<DeckId, DeckSource>(DeckId::class.java).also { map ->
        DeckId.entries.forEach { map[it] = DeckSource() }
    }

    /**
     * Story 7.4 (AD-29/AD-32): the ONE committed blend program, swapped as a whole record exactly
     * like [snapshotHolder]. Control writes it ([activateBlendProgram]/[cancelBlendProgram]); the
     * writer reads it once per chunk and never writes it. A deck absent from the program keeps the
     * pre-7.4 behaviour, so `null` (nothing ever activated) leaves every legacy path untouched.
     */
    private val blendProgramHolder = AtomicReference<BlendProgram?>(null)

    /**
     * Story 7.4 (AD-33): one allocation-free evidence slot per deck, written only by the writer
     * thread inside a chunk and read only by control via [readBlendFeedback]. A seqlock rather than
     * an object swap because a fresh `data class` per chunk would allocate on the render path
     * (AD-14) and per-field getters would let control stitch together facts from two callbacks.
     */
    private val blendFeedbackSlots: EnumMap<DeckId, BlendFeedbackSlot> =
        EnumMap<DeckId, BlendFeedbackSlot>(DeckId::class.java).also { map ->
            DeckId.entries.forEach { map[it] = BlendFeedbackSlot() }
        }

    /**
     * Story 7.4 (AD-29): fixed scratch for a gate-held deck on the chunk it is released in. The
     * release lands mid-buffer, so the deck's own read path fills this from index 0 (its own
     * audible space starts at the release frame) and the block is then placed at the release offset
     * in the deck's mix target. Owned by the single writer thread, like every other scratch here.
     */
    private val gateScratch = FloatArray(CHUNK_FRAMES * CHANNELS)

    /**
     * Story 7.4 (AD-29): per-chunk release offsets, in buffer frames, for gate-held decks. [HELD]
     * means "still held this chunk". Writer-thread scratch, refilled at the top of every chunk.
     */
    private val gateReleaseOffset = IntArray(DeckId.entries.size) { HELD }

    /** True when the gate owner's position was already past the gate at this chunk's first frame. */
    private var gateReleaseMissed = false

    /**
     * Story 7.4 (AD-14): the render path must not allocate, and iterating an `EnumEntries` list
     * allocates an iterator per loop. These two pre-sized arrays are the allocation-free iteration
     * form used by every per-chunk deck/band loop below (an `Array` `for` loop compiles to index
     * arithmetic). Both are built once, at construction.
     */
    private val deckIds: Array<DeckId> = DeckId.entries.toTypedArray()
    private val eqBands: Array<EqBand> = EqBand.entries.toTypedArray()

    private var line: SourceDataLine? = null
    private var writerThread: Thread? = null
    private var underrunWatcherThread: Thread? = null
    private var stretchProducerThread: Thread? = null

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
        deckUr1 = 0L
        deckUr2 = 0L
        ringBufferStub.reset()
        // Story 7.4 (AD-30): a stop/start is a genuine decode-source discontinuity - the audible
        // positions below are reset, so any program compiled against them is meaningless. Drop the
        // program and every per-deck blend record with the same discipline (Android's
        // OboeEngine::stop() mirrors this).
        blendProgramHolder.set(null)
        deckSources.forEach { (deckId, source) ->
            source.decodeRingBuffer.clear()
            // Review, code review 2026-08-16: a full engine stop/restart must reset every
            // deck's audible position too, matching Android's OboeEngine::stop() (which
            // resets mAudibleFramesConsumed alongside its own ring clear) - without this a
            // stale value could survive a restart with no intervening clearDecodedTrackSource
            // call, a platform-parity gap the code review caught.
            source.audibleFramesConsumed.set(0)
            // Story 3.2: same parity discipline for the schedule-completion counter - desktop
            // resets on start() AND in clearDecodedTrackSource; Android mirrors both.
            source.completedScheduleTargets.set(0)
            // Story 5.13 (AD-25): drop any jog staging carry on restart - the plain read path is
            // restored (parity with Android's engine stop).
            resetJogState(source)
            // Story 3.4, Task 4: a full engine stop/restart also releases each deck's native
            // SoundTouch processor and its post-stretch state - safe here because no writer or
            // producer thread exists yet (the previous ones were joined by stop()).
            source.performStretcherRetire()
            // Story 7.4 (AD-30): a restart is a source discontinuity for this deck too.
            resetBlendStateForSourceChange(deckId)
        }
        blendFeedbackSlots.values.forEach { it.clear() }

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
            diagnosticWriter = thread
            thread.start()

            // AC-4 "is logged": a dedicated control-side thread, never the audio-writer thread
            // itself, so no I/O ever happens on the real-time-adjacent path (AD-14 discipline).
            val watcher = Thread(::underrunWatcherLoop, "ocbp-desktop-underrun-watcher")
            watcher.isDaemon = true
            underrunWatcherThread = watcher
            watcher.start()

            // Stretch producer (underrun fix): the ONLY thread that ever calls SoundTouchPort.
            // Started once per engine run, joined in stop() before any deck's native handle is
            // retired, daemon so it can never pin the process.
            val producer = Thread(::stretchProducerLoop, "ocbp-desktop-stretch-producer")
            producer.isDaemon = true
            stretchProducerThread = producer
            producer.start()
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
        // Stretch producer first (underrun fix): exiting on `running` == false, and joined before
        // any deck's native stretcher is retired below, so no process() can race the control-side
        // close.
        stretchProducerThread?.join(JOIN_TIMEOUT_MS)
        stretchProducerThread = null
        line?.apply {
            stop()
            close()
        }
        line = null
        // Story 3.4 review fix (stretcher teardown race): the writer thread is joined above, so
        // no process()/close race exists anymore and control can retire every deck's native
        // stretcher directly here. Single-owner discipline preserved: the producer owns the
        // native process() while running; control owns it once stopped.
        deckSources.values.forEach { it.performStretcherRetire() }
    }

    override fun publish(snapshot: RenderSnapshot) {
        snapshotHolder.publish(snapshot)
        // Story 3.4 review fix (construction off the writer thread): pre-build each deck's
        // SoundTouch port on this (control) thread the moment a committed snapshot genuinely
        // needs it, so first-touch native-library init can never land inside a render chunk.
        // Genuinely-non-identity means positive AND outside IDENTITY_TEMPO_EPSILON - the exact
        // predicate the render side uses, so identity decks still never construct a processor.
        //
        // Underrun-fix redesign: also (dis)engages each deck's stretch producer and hands the
        // committed tempo over. A deck leaving non-identity (crossing back toward identity) has
        // its producer disengaged; the writer's identity branch then drains whatever
        // pre-stretched output is still queued before resuming direct ring reads (FIFO order).
        for (deckId in DeckId.entries) {
            val source = deckSources[deckId] ?: continue
            val tempo = snapshot.tempos[deckId]
            val nonIdentity = tempo != null && tempo > 0f && abs(tempo - 1f) >= IDENTITY_TEMPO_EPSILON
            if (nonIdentity) ensureStretcher(deckId)
            val wasEngaged = source.stretchProducerEngaged
            val prevTarget = source.stretchTargetTempo
            // Story 5.14: a committed-tempo change while the deck is ALREADY engaged (a user
            // tempo-slider drag, speed-bump, or automation tempo move) must re-base the pacing
            // clock too. Otherwise the next producer step re-prices `owed = elapsed x SAMPLE_RATE x
            // target` against the whole pre-change elapsed budget at the NEW target - tempo up
            // bursts the decode-ahead, tempo down stalls the producer into silence. Same bug class
            // the 2026-09-27 pause re-base patched (see setDecodedSourcePaused).
            //
            // Desktop-only: Android has NO equivalent pacing clock to mis-re-base - SoundTouch there
            // runs inside the audio callback (OboeEngine::stretchDeck) pulling straight from the
            // input buffer, so there is no owed-input budget and no re-base to get wrong. Do not
            // mirror this change in OboeEngine.cpp / OboeEngine.h.
            val targetChanged = nonIdentity && wasEngaged && prevTarget.isFinite() && prevTarget != tempo
            source.stretchTargetTempo = if (nonIdentity) tempo else Float.NaN
            source.stretchProducerEngaged = nonIdentity
            // One nanoTime() read per deck per publish, reused for the elapsed term and the new
            // anchor - reading twice would fold the gap between the reads into the budget.
            val now = nanoTime()
            if (nonIdentity && !wasEngaged) {
                // Rising edge of engagement: reset the pacing accumulator so the producer repays
                // one lookahead FIFO fill, never the whole track.
                source.stretchProducerEngagedNanos = now
                source.stretchProducerConsumedInput = 0L
            } else if (targetChanged) {
                // Mid-stream tempo change: re-anchor so the producer's current owed-input backlog
                // is preserved exactly against the new anchor - continuity, no burst, no stall.
                // backlog = elapsedOld x SAMPLE_RATE x prevTarget + LOOKAHEAD - consumedOld; we want
                // the backlog unchanged after the re-anchor (elapsed 0), i.e.
                // consumedNew = consumedOld - elapsedOld x SAMPLE_RATE x prevTarget. In steady state
                // (backlog ~ 0) this is ~LOOKAHEAD, so the producer resumes at the new rate with no
                // extra LOOKAHEAD burst. Clamped at 0 for the badly-behind case (a bounded catch-up
                // is correct there).
                val elapsedOldSec = (now - source.stretchProducerEngagedNanos) / 1_000_000_000.0
                source.stretchProducerConsumedInput = (source.stretchProducerConsumedInput - elapsedOldSec * SAMPLE_RATE * prevTarget)
                    .coerceAtLeast(0.0)
                    .toLong()
                source.stretchProducerEngagedNanos = now
            }
        }
    }

    // --- Story 7.4 (AD-29/AD-30/AD-32/AD-33): the whole-program delivery channel ---

    /**
     * Activates one whole blend program. The record is swapped atomically; per-deck adoption (and
     * the source-generation check that guards it) happens on the writer thread, because a load/seek
     * can land between this call and the next chunk. Everything checkable from control is checked
     * here so a genuinely unusable program is reported as a result instead of being silently
     * ignored: this call never throws into the caller's blend cycle.
     */
    override fun activateBlendProgram(program: BlendProgram): ProgramActivation {
        if (program.decks.isEmpty()) return ProgramActivation.Rejected("blend program carries no deck entries")
        if (program.decks.size > BlendProgram.MAX_DECKS) {
            return ProgramActivation.Rejected("blend program carries ${program.decks.size} decks, max ${BlendProgram.MAX_DECKS}")
        }
        val gate = program.gate
        if (gate != null && program.decks[gate.deck] == null) {
            return ProgramActivation.Rejected("release gate owner ${gate.deck} has no program entry")
        }
        if (gate != null && program.decks.size < 2) {
            return ProgramActivation.Rejected("release gate ${gate.deck} holds no deck")
        }
        for ((deckId, deckProgram) in program.decks) {
            val source = deckSources[deckId]
                ?: return ProgramActivation.Rejected("unknown deck $deckId")
            val generation = source.sourceGeneration.get()
            if (deckProgram.sourceGeneration != generation) {
                return ProgramActivation.Rejected(
                    "$deckId program generation ${deckProgram.sourceGeneration} is stale (source is at $generation)",
                )
            }
        }
        blendProgramHolder.set(program)
        return ProgramActivation.Activated(program.revision)
    }

    override fun readBlendFeedback(deckId: DeckId): DeckProgramFeedback? =
        blendFeedbackSlots[deckId]?.read()

    /**
     * Story 7.4 (AD-30): this deck's decode-source continuity generation. Control reads it once,
     * right before compiling, and carries it in [DeckBlendProgram.sourceGeneration]; activation then
     * rejects the program if a load/seek/clear/restart landed in between.
     */
    override fun deckSourceGeneration(deckId: DeckId): Long = deckSources[deckId]?.sourceGeneration?.get() ?: 0L

    /**
     * Withdraws [deckId]'s entry by republishing the program without it (the same atomic record
     * swap, so the writer never sees a half-cancelled revision). The revision number is preserved
     * so feedback stays correlatable with what control actually activated; the writer turns the
     * disappearance into a latched [BlendOutcome.CANCELLED] on its next chunk.
     *
     * Two shapes have to survive cancellation, which is why this cannot simply filter the map:
     * cancelling the **gate owner** leaves a gate pointing at a deck with no entry (invalid by
     * construction), and cancelling the **last** remaining deck leaves no program at all
     * (`BlendProgram` requires at least one entry). In both cases the whole record is dropped; the
     * writer still latches the per-deck values through its own `blendLatchActive` state, so nothing
     * un-mutes.
     */
    override fun cancelBlendProgram(deckId: DeckId) {
        while (true) {
            val current = blendProgramHolder.get() ?: return
            if (!current.decks.containsKey(deckId)) return
            val remaining = current.decks.filterKeys { it != deckId }
            if (remaining.isEmpty() || current.gate?.deck == deckId) {
                if (blendProgramHolder.compareAndSet(current, null)) return
            } else {
                val cancelled = BlendProgram(
                    revision = current.revision,
                    gate = current.gate,
                    decks = remaining,
                )
                if (blendProgramHolder.compareAndSet(current, cancelled)) return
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
        val source = deckSources.getValue(deckId)
        // Story 7.4 (AD-30): engaging the decoded source is a rebind of what this deck renders, so
        // any program compiled against the previous binding is invalidated rather than applied to
        // audio it never described.
        resetBlendStateForSourceChange(deckId)
        source.usingDecodedTrackSource = true
    }

    override fun clearDecodedTrackSource(deckId: DeckId) {
        val source = deckSources.getValue(deckId)
        source.usingDecodedTrackSource = false
        source.decodedSourcePaused = false
        source.decodeRingBuffer.clear()
        // Story 2.13: a fresh load (or an explicit clear) must never carry over a stale audible
        // position from whatever track this deck previously played.
        source.audibleFramesConsumed.set(0)
        // Story 7.4 (AD-30): a fresh load is a decode-source discontinuity - bump the continuity
        // generation so an in-flight program can never be applied to the newly loaded track.
        resetBlendStateForSourceChange(deckId)
        // Story 3.2: the completion counter resets with it - a fresh load's schedule starts from
        // base 0 against a zeroed position, so any stale count would corrupt closure indices.
        source.completedScheduleTargets.set(0)
        // Story 5.13 (AD-25): a fresh load must never inherit a jog staging carry from the previous
        // track either - the plain read path is restored.
        resetJogState(source)
        // Story 2.19 (AC-6): a fresh load must never inherit the previous track's EQ filter
        // memory - reset all 3 bands x 2 channels of history (the coefficients themselves are
        // untouched here; they are published separately and persist across track loads, matching
        // real-DJ-mixer behavior where EQ knobs stay put regardless of what's loaded).
        source.resetEq()
        // Story 3.4, Task 4: a fresh load must never inherit the previous track's native
        // stretcher, its applied tempo or its unclaimed pre-stretched output. Story 3.4 review
        // fix (teardown race): while the engine runs, the native handle is closed BY THE WRITER on
        // its next pass (retire handshake - single-owner close; the producer is stopped via the
        // retire-pending gate before that close); when stopped there is no concurrent chunk and
        // control retires it immediately (also the deterministic unit-test path, since tests drive
        // chunks without start()).
        if (running.get()) {
            source.stretchRetirePending.set(true)
        } else {
            source.performStretcherRetire()
        }
    }

    override fun setDecodedSourcePaused(deckId: DeckId, paused: Boolean) {
        val source = deckSources.getValue(deckId)
        if (!paused && source.decodedSourcePaused) {
            // Freeze-hardening 2026-09-27 (deck finishing early, live run): the producer's pacing
            // clock [stretchProducerEngagedNanos] is anchored at publish()-engagement, which for an
            // armed/HELD deck happens while it is pre-rolling (paused, not consuming). The owed
            // budget then accrues wall-clock debt for the whole hold, and on release the producer
            // repays it by consuming the decode ring at ~1.14-1.2x while the writer's audible
            // output caps at 1.0x - the track's input drains out well before the committed tempo
            // implies, and the outgoing deck goes silent exactly as its fade should start. A pause
            // transition (hold-release, user pause-resume) is the real anchor: re-base the pacing
            // clock on THIS moment so the budget only ever measures genuinely sounding time.
            source.stretchProducerEngagedNanos = nanoTime()
            source.stretchProducerConsumedInput = 0L
        }
        source.decodedSourcePaused = paused
    }

    /**
     * Story 5.1: lightweight position reset for seek — same ring/position/stretcher flush as
     * [clearDecodedTrackSource] but WITHOUT disengaging the decoded source. The decode-ahead
     * thread continues filling from the repositioned decoder.
     *
     * Post-ship review fix: resets [DeckSource.audibleFramesConsumed] to [audibleTargetFrame]
     * (the caller's already tempo-converted value — see the interface KDoc), not an unconditional
     * `0` — the original bug left this counter permanently desynced from the track's own beat
     * grid anchor for the rest of the track after any seek.
     */
    override fun seekResetDeckPosition(deckId: DeckId, audibleTargetFrame: Long) {
        val source = deckSources.getValue(deckId)
        source.decodeRingBuffer.clear()
        source.audibleFramesConsumed.set(audibleTargetFrame)
        source.completedScheduleTargets.set(0)
        // Story 7.4 (AD-30): a seek repositions the stream, so the generation advances and every
        // blend fact describing the pre-seek audio is dropped.
        resetBlendStateForSourceChange(deckId)
        // Story 5.13 (AD-25): a seek invalidates any jog staging carry.
        resetJogState(source)
        source.resetEq()
        if (running.get()) {
            source.stretchRetirePending.set(true)
        } else {
            source.performStretcherRetire()
        }
    }

    /** Story 2.10: true while at least one deck has its decoded source engaged - the render loop
     *  then mixes decks instead of falling back to the Story 2.1 test tone. */
    private fun anyDeckUsingDecodedSource(): Boolean =
        deckSources.values.any { it.usingDecodedTrackSource }

    // Story 2.10: fixed pre-allocated scratch for the second sounding deck inside mixDeckChunk.
    // Owned by the (single) writer thread when the engine is running, and by whichever test
    // thread calls mixDeckChunk directly otherwise - never shared concurrently.
    private val mixScratch = FloatArray(CHUNK_FRAMES * CHANNELS)

    // Story 3.4, Task 4 redesign (underrun fix): fixed pre-allocated scratch receiving SoundTouch
    // output before it is written into the producing deck's post-stretch ring. Owned by the
    // SINGLE stretch-producer thread (the only thread that ever calls SoundTouchPort.process) -
    // never the writer.
    private val stretchScratch = FloatArray(STRETCH_SCRATCH_FRAMES * CHANNELS)

    // Story 3.4 review fix: fixed pre-allocated scratch holding the input frames handed to
    // process() each producer step - owned by the stretch-producer thread, never the writer.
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
        // Story 5.13 (AD-25): committed jog rate-bends, same single-read discipline.
        val jogBendsByDeck = snapshot.jogBends
        // Story 7.4 (AD-29): the same one-read discipline for the blend program. The gate and every
        // deck's entry come from ONE revision, so a mid-chunk activation is never half-applied.
        val program = blendProgramHolder.get()
        val gate = program?.gate
        for (deckId in deckIds) gateReleaseOffset[deckId.ordinal] = HELD
        gateReleaseMissed = false
        // Story 7.4 (AD-29): two passes. Pass 0 renders every deck that is NOT gate-held - including
        // the gate owner, because its own advancing position is what un-gates the others. Pass 1 then
        // renders each held deck at the exact release frame resolved above (mid-buffer, not at the
        // buffer edge). A held deck's own audible position cannot advance - it emits nothing - which
        // is exactly why the release gate lives on the still-advancing playing deck.
        //
        // A `while` loop, not `for (pass in 0..1)`: a range literal allocates an IntRange per chunk,
        // and whether the JIT scalar-replaces it depends on how large this method happens to be -
        // exactly the kind of "sometimes allocates" the AD-14 discipline forbids on the audio path.
        var pass = PASS_UNGATED
        while (pass <= PASS_GATED) {
        for (deckId in deckIds) {
            val source = deckSources[deckId] ?: continue
            // Story 3.4 review fix (teardown race): honor a pending retire BEFORE this deck's
            // chunk runs - and before the engaged/paused gates, so a deck that was cleared while
            // stretched still closes its native handle on the writer's next pass (single-owner
            // close, never on the control thread). Defers while the stretch producer is mid-call.
            if (source.stretchRetirePending.get() && !source.stretchProducerInFlight) {
                source.performStretcherRetire()
            }
            if (!source.usingDecodedTrackSource) continue
            // Story 7.4 (AD-29): a program-held deck is deliberately paused by control (HELD) and the
            // gate is what releases it - so the pause must not skip the gating decision, or a release
            // could never happen. A deck the program has already released is also program-owned:
            // control's pause flag belongs to the pre-program transport state.
            val programOwnsDeckTransport = source.blendReleasedFrame >= 0L
            if (source.decodedSourcePaused && !programOwnsDeckTransport) {
                val held = resolveDeckProgram(source, deckId, program, temposByDeck[deckId]) != null &&
                    gate != null && gate.deck != deckId
                if (!held) continue
            }
            // Story 7.4 (AD-30/AD-32): adoption, staleness and cancellation - once per deck per
            // chunk, before any gating decision, because all three change what this deck may render.
            val deckProgram = resolveDeckProgram(source, deckId, program, temposByDeck[deckId])
            val gated = deckProgram != null && gate != null && gate.deck != deckId &&
                source.blendReleasedFrame < 0L
            if ((pass == PASS_GATED) != gated) continue
            if (gated && gateReleaseOffset[deckId.ordinal] == HELD) {
                // Still held: this deck contributes nothing this chunk and its audible position
                // does not move. Reported honestly as NOT_READY (never as "late" or "reached").
                recordBlendOutcome(source, BlendOutcome.NOT_READY)
                publishBlendFeedback(deckId, source)
                continue
            }
            val offset = if (gated) gateReleaseOffset[deckId.ordinal] else 0
            val wanted = frames - offset
            if (wanted <= 0) {
                recordBlendOutcome(source, BlendOutcome.NOT_READY)
                publishBlendFeedback(deckId, source)
                continue
            }
            val target = if (anySounding) mixScratch else stereo
            anySounding = true
            // A released deck's own audible space starts at the release frame, so it fills its own
            // block from index 0 and the block is placed at the release offset afterwards.
            val renderTarget = if (gated) gateScratch else target
            if (gated) {
                java.util.Arrays.fill(gateScratch, 0, frames * CHANNELS, 0f)
                source.blendReleasedFrame = gate.frameInclusive
                recordBlendOutcome(source, if (gateReleaseMissed) BlendOutcome.LATE else BlendOutcome.REACHED)
            }
            // Story 3.4: the OUTPUT-timeline position of this chunk's first frame. Envelopes are
            // indexed against post-stretch audible positions - what is actually heard.
            val chunkStartAudible = source.audibleFramesConsumed.get()

            // Story 5.13 (AD-25): when a jog rate-bend is committed (or a prior one is still
            // draining) the deck reads through the consumer-side resampler; otherwise the plain
            // read path - unchanged and bit-exact. `audibleAdvance` is the tape-position delta:
            // exactly the frames produced on every non-jog path, but the (fractional-rate) tape
            // consumed on the jog path, so the deck's position is the true post-stretch tape
            // position and the interpolation phase never drifts (AC-4).
            val deckBend = jogBendsByDeck[deckId]
            val outFrames: Int
            val audibleAdvance: Long
            if (deckBend != null) {
                if (!source.jogEngaged || source.jogBendApplied != deckBend) engageJog(source, deckBend)
                outFrames = applyJogResample(source, temposByDeck[deckId], deckBend, renderTarget, wanted)
                audibleAdvance = (source.jogStartAbsFrame + source.jogReadPos.toInt()) - chunkStartAudible
            } else if (source.jogEngaged) {
                outFrames = drainAndDisengageJog(source, temposByDeck[deckId], renderTarget, wanted)
                audibleAdvance = outFrames.toLong()
            } else {
                outFrames = routeThroughStretcher(source, temposByDeck[deckId], renderTarget, wanted)
                audibleAdvance = outFrames.toLong()
            }
            // sprint-change 2026-09-09 (per-deck underrun attribution): capture THIS deck's
            // starvation decision immediately - lastChunkRingDry is a shared writer scratch that
            // the next deck's call overwrites before the sum below otherwise reads it.
            val chunkDry = lastChunkRingDry

            // --- Story 2.19 + Story 7.4: real per-deck 3-band EQ (AD-2 chain order: stretch -> EQ -> gain) ---
            // Cascaded bass -> mid -> treble, each band's own left/right filter state, applied to
            // this deck's OWN signal before the gain multiply below and before the mixer sum.
            //
            // Story 7.4 precedence (AD-29/AD-34): while this deck has a program entry, the band's
            // movement comes from the program's precomputed curve, evaluated at the deck's own
            // audible position - RenderSnapshot.eqCoefficients is INERT for that band. A band the
            // user has taken over (ownedControls mask) uses the snapshot's authoritative user value
            // instead, never multiplied by the curve. A deck with no program keeps the pre-7.4 path
            // exactly; a cancelled program keeps its last evaluated coefficients (AD-32 latch).
            if (outFrames > 0) {
                val legacyEq = eqCoefficientsByDeck[deckId] ?: DeckEqCoefficients.IDENTITY
                for (band in eqBands) {
                    val curve = if (deckProgram != null && !deckProgram.isOwned(BlendControl.forBand(band))) {
                        deckProgram.eq[band]
                    } else {
                        null
                    }
                    val fallback = when (band) {
                        EqBand.BASS -> legacyEq.bass
                        EqBand.MID -> legacyEq.mid
                        EqBand.TREBLE -> legacyEq.treble
                    }
                    val latched = if (source.blendLatchActive) {
                        when (band) {
                            EqBand.BASS -> source.blendLatchBass
                            EqBand.MID -> source.blendLatchMid
                            EqBand.TREBLE -> source.blendLatchTreble
                        }
                    } else {
                        null
                    }
                    val left = when (band) {
                        EqBand.BASS -> source.eqBassLeft
                        EqBand.MID -> source.eqMidLeft
                        EqBand.TREBLE -> source.eqTrebleLeft
                    }
                    val right = when (band) {
                        EqBand.BASS -> source.eqBassRight
                        EqBand.MID -> source.eqMidRight
                        EqBand.TREBLE -> source.eqTrebleRight
                    }
                    when {
                        curve != null -> applyEqBandCurve(curve, chunkStartAudible, left, right, renderTarget, outFrames)
                        latched != null -> applyEqBand(latched, left, right, renderTarget, outFrames)
                        else -> applyEqBand(fallback, left, right, renderTarget, outFrames)
                    }
                }
                if (deckProgram != null) rememberEqLatch(source, deckProgram, legacyEq, chunkStartAudible, outFrames)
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
            //
            // Story 7.4 precedence (AD-29/AD-34): with a program entry, the gain-node movement comes
            // from the program's committed polyline and `RenderSnapshot.envelopes` is INERT for this
            // deck; a user-owned GAIN (mask) uses the snapshot's authoritative value instead. The
            // crossfader is always the user's own control and is never part of a program (AD-21).
            // A cancelled program keeps its last evaluated gain (AD-32 latch - never an un-mute).
            val ramp = envelopesByDeck[deckId]
            // Clamp at the point of consumption AND fail closed on NaN/Inf — mirrors OboeEngine's
            // native setter clamp, so both targets treat a rogue direct-engine publish the same
            // (review patch, Story 2.18; NaN would otherwise multiply NaN into every sample).
            val crossfaderGain = crossfaderGainsByDeck[deckId]
                ?.let { gain -> if (gain.isFinite()) gain.coerceIn(0f, 1f) else 1f }
                ?: 1f
            val programGain = if (deckProgram != null && !deckProgram.isOwned(BlendControl.GAIN)) {
                deckProgram.gain
            } else {
                null
            }
            if (outFrames > 0) {
                var position = chunkStartAudible
                var i = 0
                val end = outFrames * CHANNELS
                var lastNodeGain = source.blendLatchGain
                while (i < end) {
                    val nodeGain = when {
                        programGain != null -> programGain.gainAt(position)
                        deckProgram != null -> ramp?.gainAt(position) ?: 1f
                        source.blendLatchActive -> source.blendLatchGain
                        else -> ramp?.gainAt(position) ?: 1f
                    }
                    lastNodeGain = nodeGain
                    val gain = nodeGain * crossfaderGain
                    renderTarget[i] *= gain
                    renderTarget[i + 1] *= gain
                    i += CHANNELS
                    position++
                }
                if (deckProgram != null) source.blendLatchGain = lastNodeGain
            }

            // Story 2.13 (Prep D, AD-20): the ONLY place this deck's audible position advances -
            // Story 3.4 semantics shift: by OUT frames genuinely produced (post-stretch), never by
            // `frames` (the requested chunk size), so a partial/underrun read or a FIFO still
            // priming never claims audio that was not really there. Story 5.13: on the jog path the
            // advance is the fractional-rate TAPE consumed (audibleAdvance), keeping this counter the
            // true post-stretch tape position (AD-25/AC-4).
            diagnosticCapture?.consumed(deckId.ordinal, frameCounter.get(), chunkStartAudible, outFrames)
            val audibleNow = source.audibleFramesConsumed.addAndGet(audibleAdvance)
            // Story 7.4 (AD-29): when THIS deck owns the release gate, its advancing position is
            // what releases the other decks - resolved to a buffer offset so a gate that falls
            // inside this callback buffer releases at that exact frame, not at the buffer edge. A
            // gate already behind us is reported as LATE (a target passed without being observed at
            // the exact frame), never relabelled as reached.
            if (program != null && gate != null && gate.deck == deckId) {
                when {
                    // Strictly behind the chunk's first frame means the exact committed frame was
                    // passed unobserved - reported as LATE, never relabelled. A gate landing exactly
                    // on the chunk's first frame is released at offset 0 and is ON TIME.
                    gate.frameInclusive < chunkStartAudible -> {
                        gateReleaseMissed = true
                        markGateRelease(program, deckId, 0)
                    }
                    gate.frameInclusive < audibleNow ->
                        markGateRelease(program, deckId, (gate.frameInclusive - chunkStartAudible).toInt())
                }
            }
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
            if (outFrames < wanted) {
                java.util.Arrays.fill(renderTarget, outFrames * CHANNELS, wanted * CHANNELS, 0f)
            }
            if (gated) {
                // The released deck's own audible space starts at the release frame, so its block was
                // rendered from index 0 and is placed at the release offset - the frames before it
                // stay silent (the buffer was zero-filled), so no pre-release audio is invented and
                // no audio is moved earlier by a mid-buffer release.
                System.arraycopy(
                    gateScratch,
                    0,
                    target,
                    offset * CHANNELS,
                    (frames - offset) * CHANNELS,
                )
            }
            if (chunkDry) {
                anyPartialRead = true
                if (deckId == DeckId.DECK_1) deckUr1++ else deckUr2++
            }
            if (target === mixScratch) {
                for (i in 0 until frames * CHANNELS) {
                    val summed = stereo[i] + mixScratch[i]
                    stereo[i] = if (summed > 1f) 1f else if (summed < -1f) -1f else summed
                }
            }
            // Story 7.4 (AD-33): this deck's program outcome for this chunk. Starvation is reported
            // as STALLED (never silently swallowed); the completion boundary is derived from the
            // committed curves themselves, so it can never disagree with what was executed.
            if (deckProgram != null) {
                if (outFrames == 0) recordBlendOutcome(source, BlendOutcome.STALLED)
                val programEnd = deckProgram.programEndFrame
                if (audibleNow >= programEnd) {
                    source.blendCompletedFrame = programEnd
                    recordBlendOutcome(source, BlendOutcome.COMPLETED)
                }
            }
            publishBlendFeedback(deckId, source)
        }
            pass++
        }
        if (anyPartialRead) underrunCounter.incrementAndGet()
        if (anyPartialRead) deckUnderruns++
        return anySounding
    }

    // --- desktopTest-only seams: same-module test source sets drive the stretch producer and writer
    // chunks deterministically without a native processor or an audio device. Production code
    // never calls these. ---

    /** This deck's queued PRE-STRETCHED output, in frames (what the writer has not yet drained). */
    internal fun postStretchRingFramesForTest(deckId: DeckId): Int =
        deckSources.getValue(deckId).postStretchRing.availableToRead()

    /** This deck's decode-ahead still queued, in frames (the producer-cursor pacing proof). */
    internal fun decodeRingFramesForTest(deckId: DeckId): Int =
        deckSources.getValue(deckId).decodeRingBuffer.availableToRead()

    /** Test choreographer: hands the decode-ring read cursor to the stretch producer for
     *  [deckId], exactly as a writer stretch chunk would via [routeThroughStretcher]. Lets tests
     *  pump [stretchProducerPass] before the first writer chunk exists (the production producer
     *  waits for this handoff). */
    internal fun yieldDecodeRingForTest(deckId: DeckId) {
        deckSources.getValue(deckId).writerReadingDecodeRing = false
    }

    /** One bounded unit of stretch-producer work for [deckId]: applies the committed tempo if it
     *  changed, then consumes decode input through [SoundTouchPort.process] into the deck's
     *  [DeckSource.postStretchRing] - but ONLY what real time has made owed (`elapsed × SAMPLE_RATE ×
     *  tempo` plus the one-time [STRETCH_LOOKAHEAD_FRAMES] FIFO fill, minus what this engagement
     *  already consumed). This pacing is the underrun fix's core: an unpaced producer drains the
     *  deck's decode-ahead (fed at ~real-time) and starves the writer on every chunk. Returns true
     *  when input was actually consumed this step - a progress signal the loop uses to decide
     *  whether to sleep. This is the exact body the background [stretchProducerLoop] threads; tests
     *  call it on the test thread so the fake's deterministic output is synchronously available
     *  before the next writer chunk. */
    internal fun stretchProducerStep(deckId: DeckId): Boolean {
        val source = deckSources[deckId] ?: return false
        val port = source.soundTouch ?: return false
        if (source.stretchRetirePending.get() || source.stretchProducerInFlight) return false
        val target = source.stretchTargetTempo
        if (target.isNaN()) return false
        if (source.postStretchRing.availableToWrite() < STRETCH_SCRATCH_FRAMES) return false

        if (source.appliedStretchTempo != target) {
            println("[OCBP-MIX] stretch setTempo($target) applied for $deckId (pacing consume=elapsed*48000*$target)")
            port.setTempo(target)
            source.appliedStretchTempo = target
        }

        val nowNanos = nanoTime()
        val elapsedSec = (nowNanos - source.stretchProducerEngagedNanos) / 1_000_000_000.0
        val inputOwedFrames = elapsedSec * SAMPLE_RATE * target + STRETCH_LOOKAHEAD_FRAMES
        val allowed = (inputOwedFrames - source.stretchProducerConsumedInput).toInt().coerceIn(0, STRETCH_INPUT_CHUNK_FRAMES)
        if (allowed <= 0) return false // paced: nothing owed yet, nothing to consume
        source.stretchProducerInFlight = true
        try {
            val got = source.decodeRingBuffer.tryRead(stretchInputScratch, allowed)
            if (got == 0) {
                // Decode-ahead genuinely empty despite being owed - the writer's starvation signal,
                // which real-time pacing now makes honest: it can only mean the decoder fell behind.
                source.stretchProducerDecodeStarvation = true
                return false
            }
            source.stretchProducerDecodeStarvation = false
            source.stretchProducerConsumedInput += got
            val emitted = port.process(stretchInputScratch, got, stretchScratch, STRETCH_SCRATCH_FRAMES)
                .coerceIn(0, STRETCH_SCRATCH_FRAMES)
            if (emitted > 0) {
                val written = source.postStretchRing.tryWrite(stretchScratch, emitted)
                // The space gate above guarantees a full emission always fits; a short write would
                // indicate a violated invariant, not something to silently paper over.
                check(written == emitted) { "stretch producer emission must fit the post-stretch ring" }
            }
            return true
        } finally {
            source.stretchProducerInFlight = false
        }
    }

    /**
     * One pass over every deck, gating each on engaged / using / paused / pending retire /
     * decode-read-cursor handoff before running one [stretchProducerStep]. Returns true if any deck
     * actually CONSUMED decode input this pass - so the loop sleeps whenever everyone is paced out
     * (an unpaced loop would spin at full speed and drain every deck's decode-ahead). This is the
     * production loop body as a seam: the background [stretchProducerLoop] calls it in a loop, and
     * `desktopTest` drives it deterministically on the test thread - including asserting the
     * cursor-handoff gate (writer still owning the decode ring means NO consumption).
     */
    internal fun stretchProducerPass(): Boolean {
        var consumed = false
        for (deckId in DeckId.entries) {
            val source = deckSources[deckId] ?: continue
            if (!source.stretchProducerEngaged) continue
            if (!source.usingDecodedTrackSource) continue
            if (source.decodedSourcePaused) continue // mirror the writer's pause: paused decks advance nothing
            if (source.stretchRetirePending.get()) continue
            if (source.writerReadingDecodeRing) continue // writer still owns the decode-ring read cursor
            if (stretchProducerStep(deckId)) consumed = true
        }
        return consumed
    }

    /**
     * Background loop for the stretch producer (underrun fix): the ONLY place [SoundTouchPort]
     * is ever called while the engine runs. Runs [stretchProducerPass] until no deck wants work,
     * then sleeps briefly. Daemon, so it can never pin the process; joined by [stop] before any
     * native handle is retired.
     */
    private fun stretchProducerLoop() {
        while (running.get()) {
            if (!stretchProducerPass()) {
                try {
                    Thread.sleep(STRETCH_PRODUCER_IDLE_SLEEP_MS)
                } catch (_: InterruptedException) {
                    return
                }
            }
        }
    }

    /**
     * Writer-thread scratch flag (same single-thread ownership as [mixScratch]): set by
     * [routeThroughStretcher] to report whether THIS chunk ended in genuine ring starvation. In
     * stretch mode that means the producer reported the DECODE ring empty (real starvation);
     * a still-priming or empty pre-stretch ring is FIFO latency (AD-16) and does NOT count.
     * Drives underrun accounting.
     */
    private var lastChunkRingDry = false

    /**
     * Writer-thread scratch flag (same single-thread ownership as [mixScratch]): set by
     * [routeThroughStretcher] to report whether its read hit GENUINE source emptiness (produced
     * exactly 0 frames from an engaged-and-starving source), independent of the short read's
     * maxFrames bound. This is the jog path's underrancy signal (review patch, 5.13): the jog
     * refill asks for a fixed [JOG_TAPE_BLOCK_FRAMES] block, so a short-but-nonzero block is FIFO
     * priming/partial-drain, never an underrun - the jog predicate must key on THIS, not on a short
     * output chunk (which is normal when the bend spends tape faster/slower than real time).
     */
    private var lastReadStarved = false

    /**
     * Story 2.19: applies one EQ band's biquad filter to `target[fromFrame until toFrame)*CHANNELS`,
     * processing the interleaved-stereo left/right channels independently through their own
     * [BiquadState] (separate filter memory per channel) but the SAME [coefficients]. Called three
     * times per deck per chunk (bass, then mid, then treble - each band's output feeds the next),
     * matching the cascaded topology `2-19-real-eq-dsp.md` pins.
     *
     * Story 7.4: the frame range exists so a precomputed blend curve can be applied in knot-sized
     * segments in order (the filter state carries across segments, so this is the same cascade with
     * finer coefficient updates - never a second filter). The 5-argument legacy call filters the
     * whole buffer, bit-identically to before.
     */
    private fun applyEqBand(
        coefficients: BiquadCoefficients,
        left: BiquadState,
        right: BiquadState,
        target: FloatArray,
        outFrames: Int,
        fromFrame: Int = 0,
    ) {
        // Review patch (Story 2.19, ECH-1): fail this band closed to identity when any coefficient
        // is non-finite. coerceIn-style clamps are NaN-transparent and the sink clamp passes NaN
        // through, so one rogue NaN would poison both channels' y1/y2 IIR history until the next
        // track load. Same "guard at the crossing into the audio path" discipline Story 2.18's
        // review applied to master/crossfader. Checked once per band per segment, not per sample.
        val safeCoefficients =
            if (coefficients.b0.isFinite() && coefficients.b1.isFinite() && coefficients.b2.isFinite() &&
                coefficients.a1.isFinite() && coefficients.a2.isFinite()
            ) coefficients else BiquadCoefficients.IDENTITY
        // Defensive (production fix 2026-11-07): a malformed segment must never index the chunk —
        // empty range is a no-op, never an out-of-bounds walk.
        if (fromFrame >= outFrames) return
        var i = fromFrame * CHANNELS
        val end = outFrames * CHANNELS
        while (i < end) {
            target[i] = left.process(safeCoefficients, target[i])
            target[i + 1] = right.process(safeCoefficients, target[i + 1])
            i += CHANNELS
        }
    }

    /**
     * Story 7.4 (AD-31): applies a precomputed [EqBandCurve] over the chunk, resolving the knot in
     * force at each frame and filtering in knot-sized segments. This is the ONLY blend path that
     * touches EQ coefficients on the render side - the arithmetic happens in sharedCore at compile
     * time, so nothing here designs a filter (AD-2: evaluating a committed program is not deciding).
     * Allocation-free: [EqBandCurve.coefficientsAt] is index arithmetic over the bounded table.
     */
    private fun applyEqBandCurve(
        curve: EqBandCurve,
        startPosition: Long,
        left: BiquadState,
        right: BiquadState,
        target: FloatArray,
        outFrames: Int,
    ) {
        var offset = 0
        var position = startPosition
        while (offset < outFrames) {
            val coefficients = curve.coefficientsAt(position)
            val index = ((position - curve.knotStartFrame) / curve.knotIntervalFrames)
                .coerceIn(0L, (curve.knotCount - 1).toLong()).toInt()
            // Fold7/production fix (2026-11-07, reviewer-parity): the LAST knot holds for the REST
            // OF THE CHUNK measured from the current offset — the previous `outFrames` treated the
            // offset as zero and overran the chunk buffer by exactly `offset` frames whenever a
            // curve's last knot landed mid-chunk (the writer thread died with
            // ArrayIndexOutOfBoundsException on the first live 7.5 bass-swap blend). The native
            // Android evaluator had this right (`segment = outFrames - offset`); this file never
            // crossed a knot inside one chunk under 7.4's shorter single-segment tests.
            val segment = if (index >= curve.knotCount - 1) {
                outFrames - offset
            } else {
                (curve.knotFrameAt(index + 1) - position)
                    .coerceIn(1L, (outFrames - offset).toLong())
                    .toInt()
            }
            if (segment <= 0) break   // defensive: never walk past the chunk
            val end = offset + segment
            applyEqBand(coefficients, left, right, target, end, offset)
            offset = end
            position += segment
        }
    }

    /**
     * Story 7.4 (AD-32): keeps this deck's last program-driven EQ coefficients so a cancellation
     * can hold them instead of reverting to identity/user values mid-fade. Captured once per chunk
     * from the same positions the chunk actually rendered. Writer-thread only.
     */
    private fun rememberEqLatch(
        source: DeckSource,
        deckProgram: DeckBlendProgram,
        legacyEq: DeckEqCoefficients,
        startPosition: Long,
        outFrames: Int,
    ) {
        val lastPosition = startPosition + outFrames - 1
        for (band in eqBands) {
            val curve = if (deckProgram.isOwned(BlendControl.forBand(band))) null else deckProgram.eq[band]
            val coefficients = curve?.coefficientsAt(lastPosition) ?: when (band) {
                EqBand.BASS -> legacyEq.bass
                EqBand.MID -> legacyEq.mid
                EqBand.TREBLE -> legacyEq.treble
            }
            when (band) {
                EqBand.BASS -> source.blendLatchBass = coefficients
                EqBand.MID -> source.blendLatchMid = coefficients
                EqBand.TREBLE -> source.blendLatchTreble = coefficients
            }
        }
    }

    // --- Story 5.13 (AD-25): consumer-side per-deck jog (rate-bend) resampler. The jog nudge is a
    // phase-only, short, self-cancelling rate offset committed by the control thread as a [JogBend]
    // on the snapshot; the render side only EVALUATES it here (AD-2). The bend changes how fast the
    // deck's post-stretch tape is consumed - NOT its pitch/tempo automation (AD-16/AD-4) - so it sits
    // immediately after the tape read and before the EQ: the deck's real signal is resampled, EQ'd,
    // then enveloped, exactly as if the user nudged a jog wheel. Writer-thread only, fixed-size,
    // allocation-free (AD-14). A deck that never jogs never touches any of this (bit-exact fast path).

    /**
     * Story 5.13 (AD-25): consumes [frames] output frames from [source]'s jog tape at the
     * instantaneous rate law of [bend] (or unity once the bend has expired), writing them to the
     * head of [target]. A small staging buffer ([DeckSource.jogTape]) holds tape already yielded by
     * the full-rate readers; blocks are pulled lazily and the consumed integer prefix is compacted so
     * the fractional read position (the interpolation phase) is carried across chunks with no drift
     * (AC-4). Returns the number of OUTPUT frames produced - less than [frames] only on genuine
     * reader starvation, in which case the caller silence-fills (AD-13).
     */
    private fun applyJogResample(source: DeckSource, tempo: Float?, bend: JogBend, target: FloatArray, frames: Int): Int {
        var out = 0
        while (out < frames) {
            // Need the current tape frame AND its successor for linear interpolation.
            if (source.jogReadPos.toInt() + 1 >= source.jogTapeLen) {
                refillJogTape(source, tempo)
                if (source.jogReadPos.toInt() + 1 >= source.jogTapeLen) return out // genuine starvation
            }
            val idx = source.jogReadPos.toInt()
            val frac = (source.jogReadPos - idx).toFloat()
            val i0 = idx * CHANNELS
            val l0 = source.jogTape[i0]
            val r0 = source.jogTape[i0 + 1]
            val l1 = source.jogTape[i0 + CHANNELS]
            val r1 = source.jogTape[i0 + CHANNELS + 1]
            target[out * CHANNELS] = l0 + (l1 - l0) * frac
            target[out * CHANNELS + 1] = r0 + (r1 - r0) * frac
            out++
            // Rate is keyed on the OUTPUT frames elapsed since the bend's onset (memlog: the shift
            // is "integrated against the deck's audible output frames"), so the half-sine lays out
            // along the render timeline - the integral of (rate - 1) over the window is exactly
            // netShiftFrames and the tape advances by duration + netShift over duration output
            // frames. Chunk-size independent (AD-20), never wall-clock.
            val rate = JogBendMath.rateAt(bend, bend.startFrame + source.jogOutPos)
            source.jogOutPos++
            source.jogReadPos += rate.toDouble()
        }
        // The callback-level dryness for this deck (review patch, 5.13): a fully filled chunk is
        // never dry; a short one reports the last refill's genuine-starvation signal (a short
        // refill BLOCK is priming, not starvation - the old `got < maxFrames` predicate inflated
        // the story-2.1 must-be-zero underrun counter on every partial refill).
        lastChunkRingDry = if (out == frames) false else source.jogRingDry
        return out
    }

    /**
     * Story 5.13: compacts [source]'s jog tape (drops the consumed integer prefix, advancing the
     * absolute-frame anchor) and pulls one block of fresh tape from the full-rate readers. The
     * consumed-prefix compaction is what preserves the sub-frame interpolation phase across chunks
     * with no extra history buffer. Writer-thread only.
     */
    private fun refillJogTape(source: DeckSource, tempo: Float?) {
        val consumed = source.jogReadPos.toInt()
        if (consumed > 0) {
            val remaining = source.jogTapeLen - consumed
            if (remaining > 0) {
                System.arraycopy(source.jogTape, consumed * CHANNELS, source.jogTape, 0, remaining * CHANNELS)
            }
            source.jogTapeLen = if (remaining > 0) remaining else 0
            source.jogReadPos -= consumed
            source.jogStartAbsFrame += consumed
        }
        val free = JOG_TAPE_CAPACITY_FRAMES - source.jogTapeLen
        if (free <= 0) {
            source.jogRingDry = false // tape already full: no starvation possible this refill
            return
        }
        val got = routeThroughStretcher(source, tempo, source.jogTape, source.jogTapeLen, minOf(JOG_TAPE_BLOCK_FRAMES, free))
        if (got > 0) source.jogTapeLen += got
        source.jogRingDry = lastReadStarved
    }

    /** Story 5.13: engages the jog path for [source]. On the FIRST bend seen it fully resets the
     *  staging state and anchors the absolute-frame origin to the deck's current audible position.
     *  On a mid-window re-anchor (a republished bend with different values) it restarts ONLY the
     *  rate profile at unity ([jogOutPos] -> 0) and swaps the applied bend - the staging tape
     *  ([jogTape]/[jogReadPos]/[jogStartAbsFrame]) is left untouched so the read continues with no
     *  content gap and no audible-position divergence (AC-4 continuity). Writer-thread only. */
    private fun engageJog(source: DeckSource, bend: JogBend) {
        if (source.jogEngaged) {
            // Mid-window re-anchor: keep the tape, restart the rate profile at the new bend's start.
            source.jogOutPos = 0L
            source.jogBendApplied = bend
            return
        }
        source.jogEngaged = true
        source.jogTapeLen = 0
        source.jogReadPos = 0.0
        source.jogStartAbsFrame = source.audibleFramesConsumed.get()
        source.jogOutPos = 0L
        source.jogBendApplied = bend
    }

    /** Story 5.13: clears a deck's jog staging state on stop/restart/clear/seek - the plain read
     *  path is restored and any carry is intentionally discarded (a seek/stop invalidates it). */
    private fun resetJogState(source: DeckSource) {
        source.jogEngaged = false
        source.jogTapeLen = 0
        source.jogReadPos = 0.0
        source.jogStartAbsFrame = 0L
        source.jogOutPos = 0L
        source.jogBendApplied = null
        source.jogRingDry = false
    }

    /**
     * Story 5.13: hands [source] back to the plain read path the chunk after a bend is revoked. Any
     * un-drained tape (bounded by [JOG_TAPE_BLOCK_FRAMES], so always less than one chunk by
     * construction) heads this chunk via [routeThroughStretcher]'s offset read - nothing is dropped
     * and the clock never jumps (AC-4). Returns this chunk's output frame count.
     */
    private fun drainAndDisengageJog(source: DeckSource, tempo: Float?, target: FloatArray, frames: Int): Int {
        val start = source.jogReadPos.toInt()
        val carried = source.jogTapeLen - start
        if (carried > frames) {
            // More staged tape than one chunk: emit a full chunk and STAY engaged to finish next
            // chunk - never clip (parity with the Android twin; desktop's CHUNK_FRAMES (480) >
            // tape capacity (260) makes this unreachable in production, but the guard keeps the
            // twins identical).
            System.arraycopy(source.jogTape, start * CHANNELS, target, 0, frames * CHANNELS)
            source.jogReadPos += frames.toDouble()
            lastChunkRingDry = false
            return frames
        }
        val head = if (carried > 0) carried else 0
        if (head > 0) {
            System.arraycopy(source.jogTape, start * CHANNELS, target, 0, head * CHANNELS)
        }
        source.jogEngaged = false
        source.jogTapeLen = 0
        source.jogReadPos = 0.0
        source.jogStartAbsFrame = 0L
        source.jogOutPos = 0L
        source.jogBendApplied = null
        source.jogRingDry = false
        val tail = routeThroughStretcher(source, tempo, target, head, frames - head)
        // Callback-level dryness: a fully filled chunk is never dry; otherwise the tail read's
        // genuine-starvation signal (review patch, 5.13) - never a short-chunk inference.
        if (head + tail == frames) lastChunkRingDry = false
        return head + tail
    }

    /**
     * Story 3.4, Task 4 (underrun-fix redesign): routes this deck's chunk through its time-stretch
     * pipeline when [tempo] is genuinely non-identity, or passes the ring straight through when it
     * is not. OWNS THE RING READ end-to-end and returns OUTPUT frames present at the head of
     * [target] (capped at [maxFrames]); the caller silence-fills anything past that.
     *
     * Stretch mode performs ZERO native work on this thread: the deck's dedicated stretch producer
     * already consumed the decode ring off-thread and wrote PRE-STRETCHED output into
     * [DeckSource.postStretchRing]; this method only drains that ring - the same O(1) cost as an
     * ordinary ring read, for every deck including armed/awaiting ones. The producer's last
     * decode-ring observation ([DeckSource.stretchProducerDecodeStarvation]) splits the two cases
     * when the drain comes up short: a genuinely empty decode-ahead is starvation (counted); a
     * still-priming FIFO is the ~100ms fixed processing latency AD-16 schedules around (never an
     * underrun).
     *
     * Identity mode first drains any pre-stretched output stranded by a stretch that just crossed
     * back to identity (FIFO order preserved - no stale replay, no dropped audio), then performs
     * the exact pre-3.4 direct read: bit-for-bit identical whenever no stretch ever ran. The
     * decode-ring read cursor is handed back to the writer here
     * ([DeckSource.writerReadingDecodeRing]); it belongs to the producer while in stretch mode.
     */
    private fun routeThroughStretcher(source: DeckSource, tempo: Float?, target: FloatArray, maxFrames: Int): Int =
        routeThroughStretcher(source, tempo, target, 0, maxFrames)

    /**
     * Story 5.13 (AD-25): offset variant of [routeThroughStretcher] - writes produced frames starting
     * at `targetOffsetFrames` in [target]. Used by the jog resampler's tape staging (and by the
     * lossless drain on revoke) so already-produced frames can head a chunk ahead of a fresh read,
     * exactly like [DecodeRingBuffer.tryRead]'s offset variant (Story 3.4 review).
     */
    private fun routeThroughStretcher(source: DeckSource, tempo: Float?, target: FloatArray, targetOffsetFrames: Int, maxFrames: Int): Int {
        // The identity predicate doubles as the port-boundary guard: NaN fails `> 0f`, so a
        // garbage tempo can never reach setTempo/process - parity with Android's OboeEngine check.
        val stretchTempo: Float? = tempo?.takeIf { it > 0f && abs(it - 1f) >= IDENTITY_TEMPO_EPSILON }

        if (stretchTempo == null) {
            // Identity / bypassed path: no committed tempo, ~unity tempo, non-positive/NaN tempo,
            // or a deck degraded to passthrough after a factory failure. The producer is
            // (dis)engaged by publish; the read cursor is ours again. Drain any pre-stretched
            // output the producer left behind BEFORE touching the decode ring (FIFO order), then
            // the exact pre-3.4 direct read.
            source.writerReadingDecodeRing = true
            var produced = source.postStretchRing.tryRead(target, targetOffsetFrames, maxFrames)
            var dry = false
            if (produced < maxFrames) {
                val got = source.decodeRingBuffer.tryRead(target, targetOffsetFrames + produced, maxFrames - produced)
                dry = got < maxFrames - produced
                produced += got
            }
            lastChunkRingDry = dry
            // Genuine emptiness for the jog path: NOTHING came back from an empty decode-ahead. A
            // short-but-nonzero read (`dry`) is partial/priming, not a jog underrun (review 5.13).
            lastReadStarved = produced == 0
            return produced
        }

        // Stretch path: the decode-ring read cursor belongs to the producer now - this thread may
        // not touch the decode ring again until it crosses back to identity.
        source.writerReadingDecodeRing = false
        val produced = source.postStretchRing.tryRead(target, targetOffsetFrames, maxFrames)
        if (produced < maxFrames) {
            // A short drain is starvation ONLY when the producer observed a dry decode-ahead.
            // While it is still priming (or simply between steps) this is AD-16 latency - the
            // caller silence-fills but must not count it.
            lastChunkRingDry = source.stretchProducerEngaged && source.stretchProducerDecodeStarvation
        } else {
            lastChunkRingDry = false
        }
        // Same "genuine and nothing produced" signal for the jog path in stretch mode.
        lastReadStarved = lastChunkRingDry && produced == 0
        return produced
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

    /** AC-4: control-side underrun logging, polled off the real-time writer thread entirely - the
     *  writer thread only increments an atomic, never logs inline (AD-14). Gate driven: the
     *  per-tick writer diagnostics (hydrated ring depth, producer starvation, cadence) are hidden
     *  by default so stdout only carries the original underrun counter; set the
     *  `OCBP_DESKTOP_DIAG` environment variable to 1/true to re-enable the diagnostic flood. */
    private fun underrunWatcherLoop() {
        var lastLogged = 0L
        val diagEnabled = System.getenv("OCBP_DESKTOP_DIAG")?.let {
            it.equals("1", ignoreCase = true) || it.equals("true", ignoreCase = true)
        } ?: false
        // Per-tick diagnostic deltas (watcher-thread-owned - never touched by the writer).
        var lastTickNanos = System.nanoTime()
        val lastAudDeviation = HashMap<DeckId, Long>()
        val lastGrownDeviation = HashMap<DeckId, Int>()
        val lastPostDeviation = HashMap<DeckId, Int>()
        while (running.get()) {
            val current = underrunCounter.get()
            if (current != lastLogged) {
                println("[DesktopAudioEngine] underrun count is now $current (+${current - lastLogged}) [d1Ur=$deckUr1 d2Ur=$deckUr2]")
                lastLogged = current
            }
            if (diagEnabled) {
                line?.let { l ->
                    val chunks = writerChunks
                    if (chunks > 0) {
                        val nowNanos = System.nanoTime()
                        val wallSec = (nowNanos - lastTickNanos) / 1_000_000_000.0
                        lastTickNanos = nowNanos
                        val sb = StringBuilder(256)
                        sb.append("d1Ur=$deckUr1 d2Ur=$deckUr2 ")
                        sb.append("wallMs=").append("%.0f".format(wallSec * 1_000.0))
                        for (deckId in DeckId.entries) {
                            val s = deckSources[deckId] ?: continue
                            val aud = s.audibleFramesConsumed.get()
                            val audDelta = aud - (lastAudDeviation[deckId] ?: aud)
                            lastAudDeviation[deckId] = aud
                            val grown = s.decodeRingBuffer.availableToRead()
                            val grownDelta = grown - (lastGrownDeviation[deckId] ?: grown)
                            lastGrownDeviation[deckId] = grown
                            val post = s.postStretchRing.availableToRead()
                            val postDelta = post - (lastPostDeviation[deckId] ?: post)
                            lastPostDeviation[deckId] = post
                            // The decisive probe: audible advanced per wall-clock second (lockstep
                            // rate = 48000/s at tempo 1.0; < would mean lag/stall, > a catch-up burst).
                            val audDeltaPerSec = if (wallSec > 0.0) audDelta / wallSec else 0.0
                            val rateVsLockstep = if (wallSec > 0.0) audDeltaPerSec / SAMPLE_RATE else 0.0
                            sb.append("| $deckId aud=+$audDelta[")
                                .append("%.2f".format(rateVsLockstep))
                                .append("x] grow=").append(grown)
                                .append("(").append(if (grownDelta >= 0) "+" else "").append(grownDelta)
                                .append(") post=").append(post)
                                .append("(").append(if (postDelta >= 0) "+" else "").append(postDelta)
                                .append(") using=${s.usingDecodedTrackSource} paused=${s.decodedSourcePaused}")
                                .append(" eng=${s.stretchProducerEngaged} starve=${s.stretchProducerDecodeStarvation} ")
                        }
                        println("[DesktopAudioEngine] writer diag: $sb")
                    }
                }
            }
            Thread.sleep(UNDERRUN_WATCH_INTERVAL_MS)
        }
    }

    /** Writer-thread timing + cadence diagnostics (volatile delivery to the watcher thread - the
     *  writer itself only increments). Never allocated in the loop, AD-14 clean. */
    @Volatile private var writerChunks = 0L
    @Volatile private var writerSumNanos = 0L
    @Volatile private var writerMaxNanos = 0L
    @Volatile internal var deckUnderruns = 0L
    @Volatile internal var lineUnderruns = 0L
    // sprint-change 2026-09-09: per-deck underrun attribution (writer increments, watcher logs).
    @Volatile internal var deckUr1 = 0L
    @Volatile internal var deckUr2 = 0L
    @Volatile internal var lastDecodeRingFrames = 0
    @Volatile internal var lastStretchRingFrames = 0
    @Volatile internal var lastProducerStarvation = false

    private fun renderLoop() {
        val currentLine = line ?: return
        val frameSizeBytes = currentLine.format.frameSize
        val bufferCapacityBytes = currentLine.bufferSize
        val chunkBytes = ByteBuffer.allocate(CHUNK_FRAMES * frameSizeBytes).order(ByteOrder.LITTLE_ENDIAN)
        // Interleaved stereo scratch buffer - shared by both sources so the render-graph stages
        // below always operate on the same shape regardless of which source fed it.
        val stereo = FloatArray(CHUNK_FRAMES * CHANNELS)
        var firstIteration = true
        var iterStartNanos = System.nanoTime()

        while (running.get()) {
            // Underrun heuristic (AD-13): javax.sound.sampled has no direct xRun
            // counter like Oboe's. If the line's buffer had fully drained back to
            // its total capacity since our last write, the writer thread fell
            // behind real-time playback at least once during that gap.
            if (!firstIteration && currentLine.available() >= bufferCapacityBytes) {
                underrunCounter.incrementAndGet()
                lineUnderruns++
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
            diagnosticCapture?.append(stereo, CHUNK_FRAMES, frameCounter.get(), hasData)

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

            val nowNanos = System.nanoTime()
            val dt = nowNanos - iterStartNanos
            if (dt > writerMaxNanos) writerMaxNanos = dt
            writerSumNanos += dt
            writerChunks++
            iterStartNanos = nowNanos
        }
    }

    // --- Story 7.4 (AD-29/AD-30/AD-32/AD-33): writer-side blend bookkeeping ---

    /**
     * Resolves what this deck should render for [program] this chunk: the adopted entry, or `null`
     * when the deck has none / has just had it dropped.
     *
     * Writer-thread only, and the sole owner of every [DeckSource.blend]* transition, so control can
     * never mutate render state (AD-14). Three cases:
     *  - **entry present, generation matches** → adopt on a new revision (clears the latch);
     *  - **entry present, generation mismatched** → drop: the deck's stream was repositioned
     *    underneath the program (load/seek/clear/restart), so its origins and curves no longer
     *    describe it (AD-30). The latch is cleared too - a newly loaded track must be audible at
     *    identity, never stuck at the faded gain of the track before it;
     *  - **entry gone** → the blend was cancelled/superseded: latch the last evaluated gain/EQ and
     *    report CANCELLED once (AD-32: a cancelled fade never un-mutes).
     */
    private fun resolveDeckProgram(
        source: DeckSource,
        deckId: DeckId,
        program: BlendProgram?,
        tempo: Float?,
    ): DeckBlendProgram? {
        if (program != null) {
            val deckProgram = program.programFor(deckId)
            if (deckProgram == null) {
                if (source.blendRevision != 0L && program.revision >= source.blendRevision &&
                    !BlendOutcome.isTerminal(source.blendLastOutcome)
                ) {
                    latchCancelled(source, program.revision, deckId)
                }
                return null
            }
            val generation = source.sourceGeneration.get()
            if (deckProgram.sourceGeneration != generation) {
                // AD-30: the deck's stream was repositioned underneath the program (load/seek/
                // clear/restart). Its origins and curves no longer describe this audio, so it is
                // dropped - and reported as CANCELLED rather than silently vanishing, because a
                // blend that was committed and then never executed is exactly the "invented
                // outcome" AC-3 forbids. The latch is cleared with it: a newly loaded track must be
                // audible at identity, never stuck at the faded gain of the track before it.
                source.blendStaleRevision = program.revision
                if (source.blendRevision != program.revision) source.blendRevision = program.revision
                source.blendProgramGeneration = deckProgram.sourceGeneration
                source.blendSourceOrigin = deckProgram.sourceOriginFrames
                source.blendAudibleOrigin = deckProgram.audibleOriginFrames
                source.blendLatchActive = false
                source.blendLatchGain = 1f
                source.blendLatchBass = null
                source.blendLatchMid = null
                source.blendLatchTreble = null
                source.blendReleasedFrame = -1L
                source.blendCompletedFrame = -1L
                source.blendLastOutcome = BlendOutcome.CANCELLED
                publishBlendFeedback(deckId, source)
                return null
            }
            if (program.revision != source.blendRevision) {
                source.blendRevision = program.revision
                source.blendProgramGeneration = deckProgram.sourceGeneration
                source.blendSourceOrigin = deckProgram.sourceOriginFrames
                source.blendAudibleOrigin = deckProgram.audibleOriginFrames
                source.blendRateEpoch = if (tempo != null && tempo.isFinite() && tempo > 0f) tempo else 1f
                source.blendReleasedFrame = -1L
                source.blendCompletedFrame = -1L
                source.blendLastOutcome = BlendOutcome.NOT_READY
                source.blendLatchActive = false
            }
            return deckProgram
        }
        // No program record at all: either none was ever activated, or the whole thing was
        // withdrawn. A deck that had adopted a revision and has not reached a terminal outcome is
        // cancelled here, so the batch cancellation in cancelBlendProgram still latches (AD-32).
        if (source.blendRevision != 0L && !BlendOutcome.isTerminal(source.blendLastOutcome)) {
            latchCancelled(source, source.blendRevision, deckId)
        }
        return null
    }

    /**
     * AD-32: keeps the last evaluated per-deck gain/EQ in force and reports CANCELLED once. A
     * cancelled fade must never un-mute the deck it faded, and a terminal outcome is never
     * overwritten by a later chunk.
     */
    private fun latchCancelled(source: DeckSource, revision: Long, deckId: DeckId) {
        source.blendRevision = revision
        source.blendLatchActive = true
        source.blendLastOutcome = BlendOutcome.CANCELLED
        publishBlendFeedback(deckId, source)
    }

    /**
     * Story 7.4 (AD-29): records the buffer offset at which [gateDeck]'s advancing position crossed
     * the committed release gate, for every other deck that still has a program entry and has not
     * been released yet. Offset 0 means "released at this buffer's first frame".
     */
    private fun markGateRelease(program: BlendProgram, gateDeck: DeckId, offset: Int) {
        val clamped = offset.coerceIn(0, CHUNK_FRAMES - 1)
        for (other in deckIds) {
            if (other == gateDeck) continue
            val otherSource = deckSources[other] ?: continue
            if (program.programFor(other) == null) continue
            if (!otherSource.usingDecodedTrackSource) continue
            // Production fix (2026-11-07, live repro #3): the HELD deck is DELIBERATELY paused by
            // control under a program (Story 7.4's "the gate is what releases it" - the chunk
            // loop above honors exactly that), so a pause must NOT skip the release mark or the
            // gated deck is never released and stays held forever (observed live on BOTH
            // repros: nothing marked, freedFb releaseFrame=null through the whole window).
            // Only a deck genuinely outside the program is skipped here.
            if (otherSource.blendReleasedFrame >= 0L) continue
            gateReleaseOffset[other.ordinal] = clamped
        }
    }

    /** Story 7.4 (AD-33): fixed-precedence outcome latch - a terminal outcome is never overwritten. */
    private fun recordBlendOutcome(source: DeckSource, outcome: BlendOutcome) {
        val current = source.blendLastOutcome
        if (BlendOutcome.isTerminal(current)) return
        if (outcome.precedence > current.precedence) source.blendLastOutcome = outcome
    }

    /**
     * Story 7.4 (AD-33): writes this deck's evidence record for the current revision. One seqlock
     * write of fixed primitives - no allocation, no locks, no I/O on the render path. A deck with
     * no adopted revision publishes nothing (there is no evidence to report).
     *
     * `sourcePositionFrames` is deliberately [BlendFeedbackSlot.ABSENT]: this engine tracks no rate
     * integral for the source stream, and AD-30 forbids inventing one by multiplying the audible
     * position by a newer tempo. Absence is the honest answer.
     */
    private fun publishBlendFeedback(deckId: DeckId, source: DeckSource) {
        if (source.blendRevision == 0L) return
        val slot = blendFeedbackSlots[deckId] ?: return
        slot.publish(
            revision = source.blendRevision,
            sourceGeneration = source.blendProgramGeneration,
            sourceOriginFrames = source.blendSourceOrigin,
            audibleOriginFrames = source.blendAudibleOrigin,
            audiblePositionFrames = source.audibleFramesConsumed.get(),
            sourcePositionFrames = BlendFeedbackSlot.ABSENT,
            rateEpoch = source.blendRateEpoch,
            releaseFrame = if (source.blendReleasedFrame >= 0L) source.blendReleasedFrame else BlendFeedbackSlot.ABSENT,
            outcome = source.blendLastOutcome,
            completedAtFrame = if (source.blendCompletedFrame >= 0L) source.blendCompletedFrame else BlendFeedbackSlot.ABSENT,
        )
    }

    /**
     * Story 7.4 (AD-30): a load/seek/clear/rebind/restart is a genuine decode-source discontinuity.
     * Bump the deck's continuity generation, forget every blend fact that described the old stream,
     * and clear its evidence slot — so an in-flight program can never be applied to repositioned
     * audio and control can never read feedback about a stream that no longer exists.
     */
    private fun resetBlendStateForSourceChange(deckId: DeckId) {
        val source = deckSources.getValue(deckId)
        source.sourceGeneration.incrementAndGet()
        source.blendRevision = 0L
        source.blendProgramGeneration = 0L
        source.blendSourceOrigin = 0L
        source.blendAudibleOrigin = 0L
        source.blendRateEpoch = 1f
        source.blendReleasedFrame = -1L
        source.blendCompletedFrame = -1L
        source.blendLastOutcome = BlendOutcome.NOT_READY
        source.blendLatchActive = false
        source.blendLatchGain = 1f
        source.blendLatchBass = null
        source.blendLatchMid = null
        source.blendLatchTreble = null
        blendFeedbackSlots[deckId]?.clear()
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

        /** Story 7.4 (AD-29): "no release offset this chunk" for [gateReleaseOffset]. */
        const val HELD = -1

        /** Story 7.4 (AD-29): pass index that renders non-gated decks (the gate owner included). */
        const val PASS_UNGATED = 0

        /** Story 7.4 (AD-29): pass index that renders gate-held decks (pass 0 renders the rest). */
        const val PASS_GATED = 1
    }
}
