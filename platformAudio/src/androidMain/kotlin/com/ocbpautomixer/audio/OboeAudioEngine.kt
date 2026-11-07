package com.ocbpautomixer.audio

import android.util.Log
import com.ocbpautomixer.core.audio.AudioEnginePort
import com.ocbpautomixer.core.audio.BlendControl
import com.ocbpautomixer.core.audio.BlendOutcome
import com.ocbpautomixer.core.audio.BlendProgram
import com.ocbpautomixer.core.audio.DeckEqCoefficients
import com.ocbpautomixer.core.audio.DeckProgramFeedback
import com.ocbpautomixer.core.audio.ProgramActivation
import com.ocbpautomixer.core.audio.RenderSnapshot
import com.ocbpautomixer.core.audio.SnapshotHolder
import com.ocbpautomixer.core.core.DeckId
import com.ocbpautomixer.core.core.EqBand
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "OboeAudioEngine"
private const val UNDERRUN_WATCH_INTERVAL_MS = 250L

/** Fixed native record widths - must match `OboeEngine.h`'s blend contract exactly. */
private const val BLEND_MAX_GAIN_KNOTS = 64
private const val BLEND_MAX_EQ_KNOTS = 512
private const val BLEND_EQ_BANDS = 3
private const val BLEND_DECK_META_STRIDE = 16
private const val BLEND_FEEDBACK_FIELDS = 10
/** `DeckProgramFeedback`'s "absent" marker for its optional Long fields (never a real position). */
private const val BLEND_FIELD_ABSENT = -1L

// AD-34 ownership-mask bits - the same order as `OboeEngine.h`'s kBlendOwned* constants.
private const val OWNED_GAIN = 1
private const val OWNED_EQ_BASS = 1 shl 1
private const val OWNED_EQ_MID = 1 shl 2
private const val OWNED_EQ_TREBLE = 1 shl 3

/**
 * Android real-time output engine (Story 2.1 build spike).
 *
 * The actual audio callback runs in C++ (Oboe's `AudioStreamDataCallback`), not on
 * this Kotlin class - see `OboeEngine.cpp`. This class is the thin JNI bridge: it
 * translates [publish] into a native setter call (a control-thread JNI crossing,
 * never a per-callback one) and mirrors the same value into [snapshotHolder] purely
 * for introspection/testability parity with [com.ocbpautomixer.audio.DesktopAudioEngine].
 *
 * The native side owns the master frame clock (AD-20) and the lock-free discipline
 * (AD-14) for the real-time thread; this Kotlin wrapper only ever runs on the
 * control thread.
 */
class OboeAudioEngine : AudioEnginePort {
    /** Diagnostic-only, allocation and readback strictly off callback, while stopped. */
    fun configureDiagnosticCapture(capacityFrames: Int) {
        check(!running.get())
        require(capacityFrames in 0..48_000 * 600)
        nativeConfigureDiagnosticCapture(capacityFrames)
    }
    fun readDiagnosticPcm(): FloatArray { check(!running.get()); return nativeReadDiagnosticPcm() }
    /** start master, overflow, first master deck 1/2, first tape position deck 1/2. */
    fun readDiagnosticTelemetry(): LongArray { check(!running.get()); return nativeReadDiagnosticTelemetry() }
    private external fun nativeConfigureDiagnosticCapture(frames: Int)
    private external fun nativeReadDiagnosticPcm(): FloatArray
    private external fun nativeReadDiagnosticTelemetry(): LongArray
    private val snapshotHolder = SnapshotHolder()
    // Re-entry guard mirroring DesktopAudioEngine's pattern - the native side
    // (OboeEngine::start()) also now stops/closes an already-open stream
    // defensively, but this avoids the redundant JNI round-trip and keeps
    // both engine implementations' start/stop semantics consistent.
    private val running = AtomicBoolean(false)
    private var underrunWatcherThread: Thread? = null

    /** Result code from the most recent native `openStream`/`requestStart` call (an `oboe::Result`). 0 = OK. */
    var lastOpenResultCode: Int = 0
        private set

    override fun start() {
        if (running.getAndSet(true)) return
        lastOpenResultCode = nativeStart()
        // AC-4 "is logged": a dedicated control-side thread, never the native audio callback
        // itself, so no JNI/logging call ever happens on the real-time thread (AD-14).
        val watcher = Thread(::underrunWatcherLoop, "ocbp-android-underrun-watcher")
        watcher.isDaemon = true
        underrunWatcherThread = watcher
        watcher.start()
    }

    override fun stop() {
        if (!running.getAndSet(false)) return
        nativeStop()
        // Story 7.4 (AD-32): the native record is withdrawn with the stream (OboeEngine::stop), so
        // this mirror must not keep pointing at a program that no longer exists.
        activeBlendProgram = null
        underrunWatcherThread?.join(2_000)
        underrunWatcherThread = null
    }

    override fun publish(snapshot: RenderSnapshot) {
        snapshotHolder.publish(snapshot)
        nativeSetTestSignal(snapshot.testToneAmplitude, snapshot.testToneFrequencyHz)
        // Story 3.2 (AD-20): push each deck's committed schedule segment across JNI - a
        // control-thread crossing, never per-callback. A deck absent from the schedule gets an
        // empty array, which revokes its previously committed targets on the native side
        // (size gate 0 - no slots can close until the next publish re-commits it).
        for (deckId in DeckId.entries) {
            val deckSchedule = snapshot.schedule.decks[deckId]
            if (deckSchedule == null) {
                nativeSetDeckSchedule(deckId.deckIndex(), 0, LongArray(0))
            } else {
                nativeSetDeckSchedule(deckId.deckIndex(), deckSchedule.baseCompletedTargets, deckSchedule.barTargetFrames)
            }
        }
        // Story 3.4, Task 5: push each deck's committed tempo + envelope across JNI - a
        // control-thread crossing, never per-callback. Absent entries revoke (tempo 0 closes the
        // stretch gate = identity playback; envelope cleared = identity gain), mirroring the
        // schedule push loop above.
        for (deckId in DeckId.entries) {
            val deckIndex = deckId.deckIndex()
            val tempo = snapshot.tempos[deckId]
            nativeSetDeckTempo(deckIndex, tempo ?: 0f)
            val ramp = snapshot.envelopes[deckId]
            if (ramp == null) {
                nativeClearDeckEnvelope(deckIndex)
            } else {
                nativeSetDeckEnvelope(deckIndex, ramp.startFrame, ramp.endFrame, ramp.startGain, ramp.endGain)
            }
        }
        // Story 2.18: push master volume + each deck's precomputed crossfader gain across JNI -
        // a control-thread crossing, never per-callback. Absent crossfaderGains entries revoke to
        // identity (1f), mirroring the tempo/envelope revoke-not-empty rule above.
        nativeSetMasterVolume(snapshot.masterVolume)
        for (deckId in DeckId.entries) {
            nativeSetDeckCrossfaderGain(deckId.deckIndex(), snapshot.crossfaderGains[deckId] ?: 1f)
        }
        // Story 2.19: push each deck's precomputed 3-band EQ coefficients across JNI as a single
        // flat 15-float array (fixed order: bass b0..a2, mid b0..a2, treble b0..a2) - a
        // control-thread crossing, never per-callback. Absent entries revoke to
        // DeckEqCoefficients.IDENTITY (flat/pass-through), same convention as every other
        // per-deck map here.
        for (deckId in DeckId.entries) {
            val eq = snapshot.eqCoefficients[deckId] ?: DeckEqCoefficients.IDENTITY
            nativeSetDeckEqCoefficients(
                deckId.deckIndex(),
                floatArrayOf(
                    eq.bass.b0, eq.bass.b1, eq.bass.b2, eq.bass.a1, eq.bass.a2,
                    eq.mid.b0, eq.mid.b1, eq.mid.b2, eq.mid.a1, eq.mid.a2,
                    eq.treble.b0, eq.treble.b1, eq.treble.b2, eq.treble.a1, eq.treble.a2,
                ),
            )
        }
        // Story 5.13 (AD-25): push each deck's committed jog rate-bend across JNI as data (a
        // control-thread crossing, never per-callback). Absent entries revoke to identity (rate 1),
        // mirroring the tempo/envelope revoke-not-empty rule above; a paused/stopped deck therefore
        // never carries a stale bend.
        for (deckId in DeckId.entries) {
            val bend = snapshot.jogBends[deckId]
            if (bend == null) {
                nativeClearDeckJogBend(deckId.deckIndex())
            } else {
                nativeSetDeckJogBend(deckId.deckIndex(), bend.startFrame, bend.durationFrames, bend.netShiftFrames)
            }
        }
    }

    // --- Story 7.4 (AD-29/AD-30/AD-32/AD-33): one whole-program delivery channel ---

    /** The record most recently accepted by the native engine (control-thread only), so a partial
     *  cancellation can be republished without re-deriving it. */
    private var activeBlendProgram: BlendProgram? = null

    /**
     * Activates one whole blend program in a single JNI call. Every check that control can make is
     * made HERE, so an unusable program is reported as a result and degrades to the legacy
     * per-phase publish instead of being silently dropped or thrown into the blend cycle.
     *
     * `program.revision` is the fence: the native side only adopts a revision newer than the one it
     * holds, and feedback is only accepted while it still matches.
     */
    override fun activateBlendProgram(program: BlendProgram): ProgramActivation {
        if (program.decks.isEmpty()) return ProgramActivation.Rejected("blend program carries no deck entries")
        if (program.decks.size > BlendProgram.MAX_DECKS) {
            return ProgramActivation.Rejected(
                "blend program carries ${program.decks.size} decks, max ${BlendProgram.MAX_DECKS}",
            )
        }
        val gate = program.gate
        if (gate != null && program.decks[gate.deck] == null) {
            return ProgramActivation.Rejected("release gate owner ${gate.deck} has no program entry")
        }
        for ((deckId, deckProgram) in program.decks) {
            val generation = deckSourceGeneration(deckId)
            if (deckProgram.sourceGeneration != generation) {
                return ProgramActivation.Rejected(
                    "$deckId program generation ${deckProgram.sourceGeneration} is stale (source is at $generation)",
                )
            }
            if (deckProgram.gain.knotCount !in 2..BLEND_MAX_GAIN_KNOTS) {
                return ProgramActivation.Rejected(
                    "$deckId gain polyline has ${deckProgram.gain.knotCount} knots, native holds 2..$BLEND_MAX_GAIN_KNOTS",
                )
            }
            for ((band, curve) in deckProgram.eq) {
                if (curve.knotCount !in 1..BLEND_MAX_EQ_KNOTS) {
                    return ProgramActivation.Rejected(
                        "$deckId $band curve has ${curve.knotCount} knots, native holds 1..$BLEND_MAX_EQ_KNOTS",
                    )
                }
            }
        }
        if (!publishToNative(program)) {
            return ProgramActivation.Rejected("native engine refused the program (capacity)")
        }
        activeBlendProgram = program
        return ProgramActivation.Activated(program.revision)
    }

    override fun readBlendFeedback(deckId: DeckId): DeckProgramFeedback? {
        val raw = nativeReadBlendFeedback(deckId.deckIndex()) ?: return null
        if (raw.size < BLEND_FEEDBACK_FIELDS) return null
        val outcome = BlendOutcome.entries.firstOrNull { it.ordinal == raw[8].toInt() } ?: BlendOutcome.NOT_READY
        return DeckProgramFeedback(
            revision = raw[0],
            sourceGeneration = raw[1],
            sourceOriginFrames = raw[2],
            audibleOriginFrames = raw[3],
            audiblePositionFrames = raw[4],
            sourcePositionFrames = if (raw[5] == BLEND_FIELD_ABSENT) null else raw[5],
            rateEpoch = Float.fromBits(raw[6].toInt()),
            releaseFrame = if (raw[7] == BLEND_FIELD_ABSENT) null else raw[7],
            outcome = outcome,
            completedAtFrame = if (raw[9] == BLEND_FIELD_ABSENT) null else raw[9],
        )
    }

    override fun deckSourceGeneration(deckId: DeckId): Long = nativeGetDeckSourceGeneration(deckId.deckIndex())

    /**
     * Withdraws [deckId]'s entry by republishing the program without it - the same whole-record
     * swap, so the render side never sees a half-cancelled revision. The revision number is
     * preserved so feedback stays correlatable with what control actually activated; the native
     * side turns the disappearance into a latched [BlendOutcome.CANCELLED] (AD-32), which is what
     * keeps a cancelled fade from un-muting the deck.
     *
     * Cancelling the **gate owner** leaves a gate pointing at a deck with no entry (invalid by
     * construction) and cancelling the **last** remaining deck leaves no program at all, so both
     * shapes drop the whole record.
     */
    override fun cancelBlendProgram(deckId: DeckId) {
        val current = activeBlendProgram ?: return
        if (!current.decks.containsKey(deckId)) return
        val remaining = current.decks.filterKeys { it != deckId }
        if (remaining.isEmpty() || current.gate?.deck == deckId) {
            activeBlendProgram = null
            nativeClearBlendProgram()
            return
        }
        val cancelled = BlendProgram(revision = current.revision, gate = current.gate, decks = remaining)
        activeBlendProgram = cancelled
        if (!publishToNative(cancelled)) {
            // The native side cannot refuse a validated subset, but if it ever did, withdraw the
            // whole record rather than leaving the cancelled deck's curve live.
            activeBlendProgram = null
            nativeClearBlendProgram()
        }
    }

    /**
     * Serializes [program] into the native fixed-width record and publishes it in ONE call. Layout
     * (mirrored exactly by `OboeEngine.h`/`OboeEngineJni.cpp`):
     *  - `deckMeta` per deck (stride [BLEND_DECK_META_STRIDE]): generation, paired origins,
     *    owned mask, gain knot count, then per-band knot count / start / interval;
     *  - `gainFrames`/`gainValues`: [BLEND_MAX_GAIN_KNOTS] slots per deck;
     *  - `eqCoefficients`: band-major, then knot, then `b0,b1,b2,a1,a2`.
     */
    private fun publishToNative(program: BlendProgram): Boolean {
        val gate = program.gate
        val decks = program.decks.entries.toList()
        val deckIndices = IntArray(decks.size) { decks[it].key.deckIndex() }
        val meta = LongArray(decks.size * BLEND_DECK_META_STRIDE)
        val gainFrames = LongArray(decks.size * BLEND_MAX_GAIN_KNOTS)
        val gainValues = FloatArray(decks.size * BLEND_MAX_GAIN_KNOTS)
        val eqCoefficients = FloatArray(decks.size * BLEND_MAX_EQ_KNOTS * BLEND_EQ_BANDS * 5)
        decks.forEachIndexed { slot, (_, deckProgram) ->
            val metaBase = slot * BLEND_DECK_META_STRIDE
            meta[metaBase + 0] = deckProgram.sourceGeneration
            meta[metaBase + 1] = deckProgram.sourceOriginFrames
            meta[metaBase + 2] = deckProgram.audibleOriginFrames
            var ownedMask = 0
            for (control in deckProgram.ownedControls) {
                ownedMask = ownedMask or when (control) {
                    BlendControl.GAIN -> OWNED_GAIN
                    BlendControl.EQ_BASS -> OWNED_EQ_BASS
                    BlendControl.EQ_MID -> OWNED_EQ_MID
                    BlendControl.EQ_TREBLE -> OWNED_EQ_TREBLE
                }
            }
            meta[metaBase + 4] = ownedMask.toLong()
            meta[metaBase + 5] = deckProgram.gain.knotCount.toLong()
            val gainBase = slot * BLEND_MAX_GAIN_KNOTS
            for (i in 0 until deckProgram.gain.knotCount) {
                gainFrames[gainBase + i] = deckProgram.gain.frameAt(i)
                gainValues[gainBase + i] = deckProgram.gain.gainAtKnot(i)
            }
            for (band in 0 until BLEND_EQ_BANDS) {
                val eqBand = when (band) {
                    0 -> EqBand.BASS
                    1 -> EqBand.MID
                    else -> EqBand.TREBLE
                }
                val curve = deckProgram.eq[eqBand] ?: continue
                meta[metaBase + 6 + band] = curve.knotCount.toLong()
                meta[metaBase + 9 + band] = curve.knotStartFrame
                meta[metaBase + 12 + band] = curve.knotIntervalFrames
                val bandBase = slot * BLEND_MAX_EQ_KNOTS * BLEND_EQ_BANDS * 5 + band * BLEND_MAX_EQ_KNOTS * 5
                for (knot in 0 until curve.knotCount) {
                    val c = curve.knotAt(knot)
                    val at = bandBase + knot * 5
                    eqCoefficients[at] = c.b0
                    eqCoefficients[at + 1] = c.b1
                    eqCoefficients[at + 2] = c.b2
                    eqCoefficients[at + 3] = c.a1
                    eqCoefficients[at + 4] = c.a2
                }
            }
        }
        return nativeSetBlendProgram(
            program.revision,
            gate?.deck?.deckIndex() ?: -1,
            gate?.frameInclusive ?: 0L,
            deckIndices,
            meta,
            gainFrames,
            gainValues,
            eqCoefficients,
        )
    }

    override fun currentFrame(): Long = nativeGetFrameCount()

    override fun underrunCount(): Long = nativeGetUnderrunCount()

    /** Story 5.15 (diagnostics): engine-side starvation alone (a deck's decode-ahead ring could not
     *  supply what the committed tempo owed). Visible in a diagnostic PCM capture. */
    fun stubUnderrunCount(): Long = nativeGetStubUnderrunCount()

    /** Story 5.15 (diagnostics): AAudio's stream-level xRun count alone (the sink missed its
     *  deadline). Audible crackle with a clean captured PCM is this, never [stubUnderrunCount]. */
    fun streamXRunCount(): Long = nativeGetStreamXRunCount()

    /** Story 5.15 (diagnostics): [count, budgetNanos, overBudget, maxNanos, totalNanos] for the
     *  real-time callback - attributes a sink xRun to render cost vs. thread descheduling. */
    fun callbackStats(): LongArray = nativeGetCallbackStats()

    /** Story 5.15 (diagnostics): the last over-budget callbacks' shape -
     *  `[spikeCount, fedCallbacks, overBudgetFed, overBudgetNoFeed, (index, durationNanos,
     *  fedFrames, producedFrames) x min(spikeCount, 16)]`. Live per-field snapshots may span callbacks. */
    fun diagSpikes(): LongArray = nativeGetDiagSpikes()

    /** Story 5.15 (review patch, diagnostics): one deck's stretch feed ledger as
     *  `[fedFrames, producedFrames, lookaheadFrames]`. After priming, `(fed - lookahead) / produced`
     *  approximates the tempo; `produced` is re-anchored on tempo changes, not a lifetime count. */
    fun stretchLedger(deckId: DeckId): LongArray = nativeGetStretchLedger(deckId.deckIndex())

    /** Story 2.13 (Prep D, AD-20): see `AudioEnginePort.audiblePositionFrames`'s KDoc for the
     *  exact semantics this native call exposes through the port. */
    override fun audiblePositionFrames(deckId: DeckId): Long = nativeGetAudiblePositionFrames(deckId.deckIndex())

    // Story 3.2 Task 3: the real render-side completion counter, read across JNI from the
    // native engine (see AudioEnginePort.completedScheduleTargets' KDoc for the semantics).
    override fun completedScheduleTargets(deckId: DeckId): Int = nativeGetCompletedScheduleTargets(deckId.deckIndex())

    override fun pushDecodedFrames(deckId: DeckId, frames: FloatArray, count: Int): Int =
        nativePushDecodedFrames(deckId.deckIndex(), frames, count)

    override fun useDecodedTrackSource(deckId: DeckId) {
        nativeUseDecodedTrackSource(deckId.deckIndex())
    }

    override fun clearDecodedTrackSource(deckId: DeckId) {
        nativeClearDecodedTrackSource(deckId.deckIndex())
    }

    override fun setDecodedSourcePaused(deckId: DeckId, paused: Boolean) {
        nativeSetDecodedSourcePaused(deckId.deckIndex(), paused)
    }

    /**
     * Story 5.1: lightweight position reset for seek — see `AudioEnginePort.seekResetDeckPosition`'s
     * KDoc and `OboeEngine::seekResetDeckPosition`'s native counterpart for the exact semantics
     * (flushes ring/position/EQ/stretcher, does NOT disengage the decoded source).
     */
    override fun seekResetDeckPosition(deckId: DeckId, audibleTargetFrame: Long) {
        nativeSeekResetDeckPosition(deckId.deckIndex(), audibleTargetFrame)
    }

    private fun underrunWatcherLoop() {
        var lastLogged = 0L
        while (running.get()) {
            val current = nativeGetUnderrunCount()
            if (current != lastLogged) {
                Log.w(TAG, "underrun count is now $current (+${current - lastLogged})")
                lastLogged = current
            }
            Thread.sleep(UNDERRUN_WATCH_INTERVAL_MS)
        }
    }

    /** Diagnostics for the Task 5 soak-test verification - not part of the port contract. */
    fun sampleRate(): Int = nativeGetSampleRate()
    fun framesPerBurst(): Int = nativeGetFramesPerBurst()
    fun isUsingLowLatencyPath(): Boolean = nativeIsUsingLowLatencyPath()

    private external fun nativeStart(): Int
    private external fun nativeStop()
    private external fun nativeSetTestSignal(amplitude: Float, frequencyHz: Float)
    private external fun nativeGetFrameCount(): Long
    private external fun nativeGetUnderrunCount(): Long
    private external fun nativeGetStubUnderrunCount(): Long
    private external fun nativeGetStreamXRunCount(): Long
    private external fun nativeGetCallbackStats(): LongArray
    private external fun nativeGetDiagSpikes(): LongArray
    private external fun nativeGetStretchLedger(deckIndex: Int): LongArray
    private external fun nativeGetAudiblePositionFrames(deckIndex: Int): Long
    private external fun nativeSetDeckSchedule(deckIndex: Int, baseCompletedTargets: Int, targets: LongArray)
    private external fun nativeGetCompletedScheduleTargets(deckIndex: Int): Int
    private external fun nativeSetDeckTempo(deckIndex: Int, tempo: Float)
    private external fun nativeSetDeckEnvelope(deckIndex: Int, startFrame: Long, endFrame: Long, startGain: Float, endGain: Float)
    private external fun nativeClearDeckEnvelope(deckIndex: Int)
    private external fun nativeSetMasterVolume(volume: Float)
    private external fun nativeSetDeckCrossfaderGain(deckIndex: Int, gain: Float)
    private external fun nativeSetDeckJogBend(deckIndex: Int, startFrame: Long, durationFrames: Long, netShiftFrames: Long)
    private external fun nativeClearDeckJogBend(deckIndex: Int)
    private external fun nativeSetDeckEqCoefficients(deckIndex: Int, coefficients: FloatArray)
    private external fun nativeGetSampleRate(): Int
    private external fun nativeGetFramesPerBurst(): Int
    private external fun nativeIsUsingLowLatencyPath(): Boolean
    private external fun nativePushDecodedFrames(deckIndex: Int, frames: FloatArray, count: Int): Int
    private external fun nativeUseDecodedTrackSource(deckIndex: Int)
    private external fun nativeClearDecodedTrackSource(deckIndex: Int)
    private external fun nativeSetDecodedSourcePaused(deckIndex: Int, paused: Boolean)
    private external fun nativeSeekResetDeckPosition(deckIndex: Int, audibleTargetFrame: Long)
    private external fun nativeSetBlendProgram(
        revision: Long,
        gateDeckIndex: Int,
        gateFrameInclusive: Long,
        deckIndices: IntArray,
        deckMeta: LongArray,
        gainFrames: LongArray,
        gainValues: FloatArray,
        eqCoefficients: FloatArray,
    ): Boolean
    private external fun nativeClearBlendProgram()
    private external fun nativeReadBlendFeedback(deckIndex: Int): LongArray?
    private external fun nativeGetDeckSourceGeneration(deckIndex: Int): Long

    /** Story 2.10: maps a [DeckId] to the native per-deck index (DECK_1 -> 0, DECK_2 -> 1). */
    private fun DeckId.deckIndex(): Int = when (this) {
        DeckId.DECK_1 -> 0
        DeckId.DECK_2 -> 1
    }

    companion object {
        init {
            System.loadLibrary("ocbp_audio")
        }
    }
}
