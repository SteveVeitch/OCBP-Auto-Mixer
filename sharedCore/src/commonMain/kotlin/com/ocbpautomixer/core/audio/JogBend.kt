package com.ocbpautomixer.core.audio

import com.ocbpautomixer.core.analysis.BeatGrid
import com.ocbpautomixer.core.core.schedule.BarPhaseMath
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.round
import kotlin.math.sin

/**
 * Story 5.13 (AD-25) — one deck's committed jog rate-bend: the audible effect of a ± jog nudge,
 * a **consumer-side per-deck fractional resampler** the render side evaluates per output frame.
 *
 * A bend playing the deck's post-stretch tape slightly faster (forward jog) or slower (backward
 * jog) over a bounded window, netting a phase shift of [netShiftFrames] in the button's direction,
 * then returning the rate to unity — so the deck's playback BPM is unchanged after the bend
 * (AC-1). This is deliberately NOT SoundTouch tempo (AD-16): a mid-stream tempo change re-prices
 * the desktop producer's pacing and a pitch-preserving ~100 ms smear is the wrong feel for a jog.
 *
 * **One deck-position space:** [startFrame] is in master-audible frame space
 * ([AudioEnginePort.audiblePositionFrames], the post-stretch tape position) — never
 * `Deck.positionFrames` (the decode-ahead proxy), never `currentFrame` (the global engine-uptime
 * counter) (AC-3). The bend is frame-indexed (AD-20), never wall-clock.
 *
 * **The rate law is [JogBendMath]'s** — the single place it exists (single-lane discipline, same
 * as [BarPhaseMath]/[com.ocbpautomixer.core.audio.Biquad]). This type is pure committed data.
 *
 * **Fail-closed construction guard:** [durationFrames] must be strictly positive — a non-positive
 * window has no rate law to evaluate. Construction happens on the control thread only (the render
 * side merely evaluates committed instances), so a malformed value can never reach the render path
 * silently. Instances are never mutated after publish (AD-14: republishes swap whole snapshots
 * through the lock-free atomic).
 */
data class JogBend(
    /** Master-audible frame space ([AudioEnginePort.audiblePositionFrames]), at commit. */
    val startFrame: Long,
    /** Bend window length in frames, strictly positive (> 0). */
    val durationFrames: Long,
    /** Signed net phase shift in frames; `== ±beatIntervalFrames/8` at commit (see [JogBendMath]). */
    val netShiftFrames: Long,
) {
    init {
        require(durationFrames > 0L) {
            "JogBend requires durationFrames > 0: $durationFrames"
        }
    }
}

/**
 * Story 5.13 (AD-25) — the canonical jog-bend law. Zero platform dependencies (`commonMain`-pure,
 * AD-18): plain arithmetic only, no clock, no I/O, no state. The desktop engine calls this
 * directly and the Android native engine mirrors the same per-sample formula in C++ (the
 * [Biquad] ↔ `OboeEngine.cpp::applyBiquad` precedent — keep both in sync; the committed bend
 * crosses the JNI boundary as data, never as behavior).
 */
object JogBendMath {

    /** A jog nudge nets `1/8` of the deck's effective beat interval ([netShiftForBeat]). */
    const val NET_BEAT_DIVISOR = 8

    /** The 48 kHz anchor the analysis/resolver lane derives grids at (mirrors [BeatGrid.fromBpm] callers). */
    const val OUTPUT_SAMPLE_RATE = 48_000

    /**
     * Whether [frame] falls inside [bend]'s window: `startFrame <= frame < startFrame +
     * durationFrames`. Half-open — the window's end frame already evaluates at unity (AC-1's "rate
     * returns to `1f` exactly at the window's end").
     */
    fun isActive(bend: JogBend, frame: Long): Boolean =
        frame >= bend.startFrame && frame < bend.startFrame + bend.durationFrames

    /**
     * The instantaneous resample rate at [frame] — a half-sine bump:
     *
     * ```
     * s    = (frame − startFrame) / durationFrames   ∈ [0, 1]
     * A    = netShiftFrames · π / (2 · durationFrames)
     * rate = 1 + A·sin(π·s)
     * ```
     *
     * The integral of `(rate − 1)` over the window equals [JogBend.netShiftFrames] **exactly**, and
     * `rate → 1` at `s = 1` — so a forward jog shifts the tape position by exactly the requested
     * net amount while leaving the playback BPM unchanged (AC-1/AC-4).
     *
     * Fail-closed to `1f` (identity) when [bend] is inactive at [frame], `durationFrames <= 0`,
     * `netShiftFrames == 0`, or any non-finite intermediate (AC-5: never a crash, never a guess).
     */
    fun rateAt(bend: JogBend, frame: Long): Float {
        if (bend.durationFrames <= 0L || bend.netShiftFrames == 0L) return 1f
        if (frame < bend.startFrame || frame >= bend.startFrame + bend.durationFrames) return 1f
        val s = (frame - bend.startFrame).toDouble() / bend.durationFrames.toDouble()
        val a = bend.netShiftFrames.toDouble() * PI / (2.0 * bend.durationFrames.toDouble())
        val rate = 1.0 + a * sin(PI * s)
        return if (rate.isFinite()) rate.toFloat() else 1f
    }

    /**
     * The deck's one-beat interval in master-audible frames: `effectiveBeatIntervalFrames(grid,
     * tempo)` when a usable grid exists, else the single [BeatGrid.fromBpm] lane at
     * [OUTPUT_SAMPLE_RATE] **scaled by the same [tempo] division**; `0` when neither is usable. This
     * is the bend WINDOW length ([JogBend.durationFrames]) and the basis of the net shift — one
     * place, no second derivation (single-lane discipline, mirroring [BarPhaseMath]).
     *
     * Both lanes resolve to AUDIBLE space (the space [JogBend.startFrame]/[JogBend.netShiftFrames]
     * are consumed in, and the space `jogOutPos` counts): the committed [tempo] scales either the
     * measured grid interval or the nominal BPM interval by `1/tempo` (consuming `S` source frames
     * at tempo `t` yields `S/t` output frames). The BPM fallback therefore rides the same tempo
     * division as the grid lane — an unscaled fallback was, at locked-tempo != 1, a
     * `(t-1)/t`-scaled window/net shift (review patch, 5.13).
     */
    fun beatIntervalFrames(tempo: Float, bpm: Float?, grid: BeatGrid?, sampleRate: Int = OUTPUT_SAMPLE_RATE): Long {
        if (grid != null && grid.intervalFrames > 0L) {
            val scaled = BarPhaseMath.effectiveBeatIntervalFrames(grid, tempo)
            if (scaled > 0L) return scaled
        }
        if (bpm != null) {
            val nominal = BeatGrid.fromBpm(bpm, sampleRate).intervalFrames
            if (nominal > 0L) {
                val scaled = BarPhaseMath.effectiveBeatIntervalFrames(
                    BeatGrid(startFrame = 0L, intervalFrames = nominal),
                    tempo,
                )
                if (scaled > 0L) return scaled
            }
        }
        return 0L
    }

    /**
     * The magnitude of a jog nudge: one eighth of the deck's effective beat interval
     * ([beatIntervalFrames]/[NET_BEAT_DIVISOR]); `0` when neither a grid nor a BPM is usable — the
     * AC-5 "no reference ⇒ no-op" signal (the controller commits no bend for `0`). The caller
     * signs it for the direction (`+` = forward/right, `−` = backward/left).
     */
    fun netShiftForBeat(tempo: Float, bpm: Float?, grid: BeatGrid?, sampleRate: Int = OUTPUT_SAMPLE_RATE): Long {
        val beatInterval = beatIntervalFrames(tempo, bpm, grid, sampleRate)
        if (beatInterval <= 0L) return 0L
        return beatInterval / NET_BEAT_DIVISOR
    }

    /**
     * The part of [bend]'s requested [JogBend.netShiftFrames] that has NOT yet been realized at
     * output frame [frame] — the carry the controller folds into a re-anchored bend so a rapid
     * tap-and-hold does not abandon the previous window's unrealized remainder (review patch
     * 2026-10-17, decision: carry). The realized portion at fraction `s = (frame − startFrame) /
     * durationFrames` is `netShift · (1 − cos(πs)) / 2` (the integral of the half-sine rate bump),
     * so the remainder is `netShift · (1 + cos(πs)) / 2`:
     *
     * ```
     * s = 0   → remainder = netShift   (nothing realized yet)
     * s = 1   → remainder = 0          (fully realized)
     * ```
     *
     * Fail-closed to `0` (nothing to carry) for a degenerate window, a zero shift, or any non-finite
     * intermediate; clamped on the shift's OWN side of zero so a stale/negative elapsed can never
     * inject a reverse shift. Pure `commonMain` arithmetic (AD-18).
     */
    fun unrealizedRemainder(bend: JogBend, frame: Long): Long {
        if (bend.durationFrames <= 0L || bend.netShiftFrames == 0L) return 0L
        if (frame <= bend.startFrame) return bend.netShiftFrames
        if (frame >= bend.startFrame + bend.durationFrames) return 0L
        val s = (frame - bend.startFrame).toDouble() / bend.durationFrames.toDouble()
        val remainder = bend.netShiftFrames.toDouble() * (1.0 + cos(PI * s)) / 2.0
        if (!remainder.isFinite()) return 0L
        val rounded = round(remainder).toLong()
        return if (bend.netShiftFrames > 0L) {
            rounded.coerceIn(0L, bend.netShiftFrames)
        } else {
            rounded.coerceIn(bend.netShiftFrames, 0L)
        }
    }
}
