package com.ocbpautomixer.audio

import android.util.Log
import com.ocbpautomixer.core.audio.AudioEnginePort
import com.ocbpautomixer.core.audio.DeckEqCoefficients
import com.ocbpautomixer.core.audio.RenderSnapshot
import com.ocbpautomixer.core.audio.SnapshotHolder
import com.ocbpautomixer.core.core.DeckId
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "OboeAudioEngine"
private const val UNDERRUN_WATCH_INTERVAL_MS = 250L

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
