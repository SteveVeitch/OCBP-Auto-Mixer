package com.ocbpautomixer.core.audio

import com.ocbpautomixer.core.core.DeckId
import com.ocbpautomixer.core.core.EqBand
import com.ocbpautomixer.core.core.EqState

/**
 * Story 7.4 (AD-29): the one immutable, bounded, validated release/gain/EQ program a whole live
 * blend is delivered through.
 *
 * **Why this exists.** Before this, a blend was delivered *by the controller*, phase by phase: the
 * control coroutine published phase N's ramps, then awaited a musical boundary, then published
 * phase N+1 (and drove EQ automation off a `transitionPollIntervalMs` polling lane). A late control
 * tick therefore moved a musical deadline — the "abrupt transition" defect. Here the control side
 * commits the *entire* blend once; the render side executes every target at its own audio frame and
 * never participates in a decision (AD-2: evaluating a committed program is not deciding).
 *
 * **Precedence — one owner per deck (AD-29/AD-32).** While a deck has an entry in [decks], the
 * legacy single-value channels in [RenderSnapshot] are **inert for that deck**:
 * - gain comes from [DeckBlendProgram.gain] **unless** [DeckBlendProgram.ownedControls] contains
 *   [BlendControl.GAIN], in which case the render side uses `RenderSnapshot.envelopes[deckId]`
 *   (the user's authoritative value — the mask is how a mid-blend user takeover is represented, AD-4);
 * - each EQ band comes from [DeckBlendProgram.eq] **unless** that band is masked, in which case
 *   `RenderSnapshot.eqCoefficients[deckId]`'s band is used.
 *
 * No deck's gain or EQ is ever the product of two sources, and a deck absent from [decks] keeps the
 * pre-7.4 behaviour byte-for-byte (AC-5).
 *
 * **Instances are never mutated after activation.** Republishing swaps a whole fresh [BlendProgram]
 * through the existing lock-free holder (AD-14), so a render thread still reading the previous
 * revision is always safe.
 *
 * @param revision strictly increasing program identity. Feedback is only accepted while its
 *   revision still matches the deck's active one (AD-32: stale feedback cannot mutate newer state).
 * @param gate the frame-committed release point, or `null` when nothing is gated. AD-29 requires a
 *   release to land at its exact committed frame *inside* a callback buffer, which is why the gate
 *   is expressed against an already-advancing timeline rather than the gated deck's own position
 *   (a held deck's audible position does not advance, so it could never reach its own gate).
 * @param decks per-deck programs; absent deck = legacy path.
 */
class BlendProgram(
    val revision: Long,
    val gate: ReleaseGate? = null,
    val decks: Map<DeckId, DeckBlendProgram> = emptyMap(),
) {
    init {
        require(revision > 0L) { "BlendProgram revision must be positive: $revision" }
        require(decks.isNotEmpty()) { "BlendProgram requires at least one deck program" }
        require(decks.size <= MAX_DECKS) { "BlendProgram supports at most $MAX_DECKS deck programs: ${decks.size}" }
        gate?.let { g ->
            require(decks.containsKey(g.deck)) { "ReleaseGate deck ${g.deck} has no program in this revision" }
            require(g.frameInclusive >= 0L) { "ReleaseGate frame must be non-negative: ${g.frameInclusive}" }
        }
    }

    fun programFor(deckId: DeckId): DeckBlendProgram? = decks[deckId]

    override fun equals(other: Any?): Boolean =
        other is BlendProgram && revision == other.revision && gate == other.gate && decks == other.decks

    override fun hashCode(): Int = 31 * (31 * revision.hashCode() + gate.hashCode()) + decks.hashCode()

    override fun toString(): String = "BlendProgram(revision=$revision, gate=$gate, decks=${decks.keys})"

    companion object {
        /** Two decks is the product invariant (FR-2.1); the constant exists so adapters size fixed arrays. */
        const val MAX_DECKS = 2
    }
}

/**
 * AD-29/AD-32: the committed release point. [deck]'s post-stretch audible position crossing
 * [frameInclusive] releases every gated deck in the same program — evaluated per frame, so a gate
 * that falls inside a callback buffer still releases at that exact frame, not at the buffer edge.
 */
data class ReleaseGate(val deck: DeckId, val frameInclusive: Long)

/** One deck's half of a [BlendProgram]. */
class DeckBlendProgram(
    /** AD-30: the deck's source generation in force at activation; a mismatch invalidates the program. */
    val sourceGeneration: Long,
    /** AD-30: genuine paired origins captured at activation — the positions actually prepared, never frame 0. */
    val sourceOriginFrames: Long,
    val audibleOriginFrames: Long,
    /** AD-29: the complete committed gain movement for this deck, in its own audible space. */
    val gain: GainPolyline,
    /** AD-31: precomputed EQ coefficient curves per band. A band absent here is left alone. */
    val eq: Map<EqBand, EqBandCurve> = emptyMap(),
    /** AD-34: controls the user currently owns; masked controls use the authoritative user value only. */
    val ownedControls: Set<BlendControl> = emptySet(),
) {
    init {
        require(sourceGeneration >= 0L) { "DeckBlendProgram sourceGeneration must be non-negative: $sourceGeneration" }
        require(sourceOriginFrames >= 0L) { "DeckBlendProgram sourceOriginFrames must be non-negative: $sourceOriginFrames" }
        require(audibleOriginFrames >= 0L) { "DeckBlendProgram audibleOriginFrames must be non-negative: $audibleOriginFrames" }
        require(ownedControls.size <= BlendControl.entries.size) { "DeckBlendProgram has more owned controls than exist" }
        eq.forEach { (band, curve) ->
            require(band == curve.band) { "DeckBlendProgram eq map key $band does not match curve band ${curve.band}" }
        }
    }

    fun isOwned(control: BlendControl): Boolean = ownedControls.contains(control)

    /**
     * AD-32/AD-33: the last frame this program has anything to do — the max of the gain
     * movement's end and every EQ curve's last knot. This is the completion boundary: past it the
     * deck's program is finished and the render side latches [COMPLETED][BlendOutcome.COMPLETED]
     * instead of reporting an outcome that can never change.
     *
     * It is derived from the committed curves themselves, so it cannot disagree with what the
     * render side actually executes (a separately supplied "end" field could). Computed **once** at
     * construction, deliberately: the render side reads it every chunk to decide completion, and
     * recomputing it per chunk would iterate the EQ map (an allocating iterator) on the audio path
     * (AD-14).
     */
    val programEndFrame: Long = run {
        var end = gain.endFrame
        for (curve in eq.values) {
            val curveEnd = curve.knotFrameAt(curve.knotCount - 1)
            if (curveEnd > end) end = curveEnd
        }
        end
    }

    override fun equals(other: Any?): Boolean =
        other is DeckBlendProgram &&
            sourceGeneration == other.sourceGeneration &&
            sourceOriginFrames == other.sourceOriginFrames &&
            audibleOriginFrames == other.audibleOriginFrames &&
            gain == other.gain &&
            eq == other.eq &&
            ownedControls == other.ownedControls

    override fun hashCode(): Int {
        var result = sourceGeneration.hashCode()
        result = 31 * result + sourceOriginFrames.hashCode()
        result = 31 * result + audibleOriginFrames.hashCode()
        result = 31 * result + gain.hashCode()
        result = 31 * result + eq.hashCode()
        result = 31 * result + ownedControls.hashCode()
        return result
    }

    override fun toString(): String =
        "DeckBlendProgram(gen=$sourceGeneration, srcOrigin=$sourceOriginFrames, audOrigin=$audibleOriginFrames, $gain)"

    /** AD-34: the controls a blend program can drive, and therefore the ones a user can take over. */
    enum class BlendControl {
        GAIN,
        EQ_BASS,
        EQ_MID,
        EQ_TREBLE,
        ;

        companion object {
            fun forBand(band: EqBand): BlendControl = when (band) {
                EqBand.BASS -> EQ_BASS
                EqBand.MID -> EQ_MID
                EqBand.TREBLE -> EQ_TREBLE
            }
        }
    }

    companion object {
        /** AD-31 bound: a blend's EQ curve can never exceed this many knots (see [EqBandCurve]). */
        const val MAX_EQ_KNOTS = 512
    }
}

/** Re-export so `DeckBlendProgram.BlendControl` reads naturally at call sites. */
typealias BlendControl = DeckBlendProgram.BlendControl

/**
 * AD-29: a bounded, immutable gain polyline evaluated in the deck's OWN post-stretch audible-frame
 * space, with exactly [GainRamp]'s hold/interpolate/hold semantics:
 *
 * - `frame <= frames[0]` → `gains[0]` (hold)
 * - `frames[i] <= frame < frames[i + 1]` → linear interpolation
 * - `frame >= frames[last]` → `gains[last]` (hold — an outgoing deck stays silent until stopped)
 *
 * Array-backed on purpose: evaluation is allocation-free, and the constant layout is what the
 * Android native mirror consumes (AD-31: no sink-local reconstruction). A polyline is the whole
 * blend — no per-phase republication, so no phase can be "missed" by a late tick.
 */
class GainPolyline private constructor(
    private val frames: LongArray,
    private val gains: FloatArray,
) {
    val knotCount: Int get() = frames.size
    val startFrame: Long get() = frames[0]
    val endFrame: Long get() = frames[frames.size - 1]
    val startGain: Float get() = gains[0]
    val endGain: Float get() = gains[gains.size - 1]

    fun frameAt(index: Int): Long = frames[index]

    fun gainAtKnot(index: Int): Float = gains[index]

    /** The canonical per-frame evaluation. Never allocates. */
    fun gainAt(frame: Long): Float {
        if (frame <= frames[0]) return gains[0]
        val last = frames.size - 1
        if (frame >= frames[last]) return gains[last]
        // Small bounded array (<= MAX_GAIN_KNOTS): a linear scan is cheaper and allocation-free
        // versus boxing a binary search, and the knot count is tiny by construction.
        var i = 0
        while (i < last && frames[i + 1] <= frame) i++
        val span = frames[i + 1] - frames[i]
        if (span <= 0L) return gains[i + 1]
        val t = (frame - frames[i]).toDouble() / span.toDouble()
        return (gains[i] + t * (gains[i + 1] - gains[i])).toFloat()
    }

    override fun equals(other: Any?): Boolean =
        other is GainPolyline && frames.contentEquals(other.frames) && gains.contentEquals(other.gains)

    override fun hashCode(): Int = 31 * frames.contentHashCode() + gains.contentHashCode()

    override fun toString(): String =
        "GainPolyline(${frames.indices.joinToString(", ") { "${frames[it]}->${gains[it]}" }})"

    companion object {
        const val MAX_GAIN_KNOTS = 64

        /**
         * A flat, constant gain — expressed, per review decision D1 (2026-11-07), as the
         * 2-knot-minimum encoding: two identical knots one frame apart, not a single knot.
         * `GainPolyline.of` refuses anything below 2 knots by design (mirrors the native
         * `setBlendProgram` structural minimum).
         */
        fun constant(frame: Long, gain: Float): GainPolyline = of(longArrayOf(frame, frame + 1), floatArrayOf(gain, gain))

        /**
         * Fail-closed factory (mirrors [GainRamp]'s guards): at least two knots, strictly increasing
         * frames, finite gains inside `[0f, 1f]`, bounded knot count.
         */
        fun of(frames: LongArray, gains: FloatArray): GainPolyline {
            require(frames.size == gains.size) { "GainPolyline frames/gains size mismatch: ${frames.size}/${gains.size}" }
            require(frames.size >= 2) { "GainPolyline requires at least 2 knots: ${frames.size}" }
            require(frames.size <= MAX_GAIN_KNOTS) { "GainPolyline supports at most $MAX_GAIN_KNOTS knots: ${frames.size}" }
            for (i in gains.indices) {
                require(gains[i] in 0f..1f) { "GainPolyline gain[$i] must be in [0f, 1f]: ${gains[i]}" }
            }
            for (i in frames.indices) {
                require(frames[i] >= 0L) { "GainPolyline frame[$i] must be non-negative: ${frames[i]}" }
                if (i > 0) require(frames[i] > frames[i - 1]) {
                    "GainPolyline frames must be strictly increasing: ${frames[i - 1]} -> ${frames[i]}"
                }
            }
            return GainPolyline(frames.copyOf(), gains.copyOf())
        }

        /**
         * Builds the polyline for one deck from [ramps] expressed in that deck's audible space.
         * Consecutive ramps must be value-continuous (phase N's end value == phase N+1's start
         * value), which is exactly the invariant `TransitionPhase` already promises — a
         * discontinuity is rejected rather than silently smoothed.
         */
        fun ofRamps(ramps: List<GainRamp>): GainPolyline {
            require(ramps.isNotEmpty()) { "GainPolyline.ofRamps requires at least one ramp" }
            val frames = ArrayList<Long>(ramps.size + 1)
            val gains = ArrayList<Float>(ramps.size + 1)
            frames.add(ramps.first().startFrame)
            gains.add(ramps.first().startGain)
            ramps.forEachIndexed { index, ramp ->
                if (index > 0) {
                    require(ramp.startFrame == ramps[index - 1].endFrame) {
                        "GainPolyline ramps must be contiguous: ${ramps[index - 1].endFrame} != ${ramp.startFrame}"
                    }
                    require(ramp.startGain == ramps[index - 1].endGain) {
                        "GainPolyline ramps must be value-continuous: ${ramps[index - 1].endGain} != ${ramp.startGain}"
                    }
                }
                frames.add(ramp.endFrame)
                gains.add(ramp.endGain)
            }
            return of(frames.toLongArray(), gains.toFloatArray())
        }
    }
}

/**
 * AD-31: one EQ band's precomputed coefficient curve for a blend, sampled at a fixed knot spacing
 * in the deck's audible space. Coefficients are computed **only** in sharedCore
 * ([EqCurve.coefficientsFor]); the render side indexes this table and keeps per-band biquad state,
 * so there is no coefficient maths, trig or allocation on the audio callback.
 *
 * Evaluation is piecewise-constant (knot `floor((frame - start) / interval)`): interpolating a
 * biquad's coefficients between designs is not BIBO-safe, so a short fixed spacing is the contract
 * instead. Frames before [knotStartFrame] hold knot 0; frames past the last knot hold the last one.
 *
 * @param knots one coefficient set per knot; fixed size, never mutated after construction.
 */
class EqBandCurve(
    val band: EqBand,
    val knotStartFrame: Long,
    val knotIntervalFrames: Long,
    private val knots: List<BiquadCoefficients>,
    /**
     * AD-35 additive provenance: the band value (`0f..1f`, `0.5f` = flat) this curve was sampled
     * from, one entry per knot. The render side never reads it - coefficients are the delivery
     * contract - but control needs it to hand a user-taken band BACK onto the still-committed curve
     * (AD-34) at the exact value the curve intends, so the hand-back never snaps. Curves built by
     * [sample] always carry it; a hand-built curve defaults to the flat value.
     */
    private val values: FloatArray = FloatArray(knots.size) { 0.5f },
) {
    init {
        require(knotStartFrame >= 0L) { "EqBandCurve knotStartFrame must be non-negative: $knotStartFrame" }
        require(knotIntervalFrames > 0L) { "EqBandCurve knotIntervalFrames must be positive: $knotIntervalFrames" }
        require(knots.isNotEmpty()) { "EqBandCurve requires at least one knot" }
        require(knots.size <= DeckBlendProgram.MAX_EQ_KNOTS) {
            "EqBandCurve supports at most ${DeckBlendProgram.MAX_EQ_KNOTS} knots: ${knots.size}"
        }
        require(values.size == knots.size) {
            "EqBandCurve values (${values.size}) must match knots (${knots.size})"
        }
        values.forEachIndexed { index, value ->
            require(value.isFinite() && value in 0f..1f) {
                "EqBandCurve value[$index] must be finite and in [0f, 1f]: $value"
            }
        }
        knots.forEachIndexed { index, c ->
            require(c.b0.isFinite() && c.b1.isFinite() && c.b2.isFinite() && c.a1.isFinite() && c.a2.isFinite()) {
                "EqBandCurve knot[$index] has non-finite coefficients: $c"
            }
        }
    }

    val knotCount: Int get() = knots.size

    /** The frame at which [index]'s knot becomes active. */
    fun knotFrameAt(index: Int): Long = knotStartFrame + index.toLong() * knotIntervalFrames

    fun knotAt(index: Int): BiquadCoefficients = knots[index]

    fun valueAtKnot(index: Int): Float = values[index]

    /**
     * AD-34: the band value the committed curve intends at [frame] - the endpoint a user takeover
     * is handed back onto. Linear between knots (the material the curve samples is linear), held
     * before the first knot and after the last, exactly like [coefficientsAt]'s index rule.
     * Control-side only; never called on the audio path.
     */
    fun valueAt(frame: Long): Float {
        val last = values.size - 1
        if (frame <= knotStartFrame) return values[0]
        val index = (frame - knotStartFrame) / knotIntervalFrames
        if (index >= last) return values[last]
        val at = index.toInt()
        val knotFrame = knotStartFrame + at.toLong() * knotIntervalFrames
        val t = (frame - knotFrame).toFloat() / knotIntervalFrames.toFloat()
        return values[at] + t * (values[at + 1] - values[at])
    }

    /** The canonical per-frame lookup. Never allocates, never computes. */
    fun coefficientsAt(frame: Long): BiquadCoefficients {
        if (frame <= knotStartFrame) return knots[0]
        val index = (frame - knotStartFrame) / knotIntervalFrames
        return knots[if (index >= knots.size) knots.size - 1 else index.toInt()]
    }

    override fun equals(other: Any?): Boolean =
        other is EqBandCurve &&
            band == other.band &&
            knotStartFrame == other.knotStartFrame &&
            knotIntervalFrames == other.knotIntervalFrames &&
            knots == other.knots &&
            values.contentEquals(other.values)

    override fun hashCode(): Int {
        var result = band.hashCode()
        result = 31 * result + knotStartFrame.hashCode()
        result = 31 * result + knotIntervalFrames.hashCode()
        result = 31 * result + knots.hashCode()
        result = 31 * result + values.contentHashCode()
        return result
    }

    override fun toString(): String =
        "EqBandCurve($band, start=$knotStartFrame, interval=$knotIntervalFrames, knots=${knots.size})"

    companion object {
        /**
         * AD-31 contract constant: ~10 ms at the 48 kHz anchor. Short enough that a stepped
         * coefficient change is inaudible next to the 24–48 ms control cadence it replaces, long
         * enough to keep the knot table bounded for a 64-bar window.
         */
        const val DEFAULT_KNOT_INTERVAL_FRAMES = 480L

        /**
         * Samples an [EqRamp] (band value in `0f..1f`, `0.5f` = flat) into precomputed
         * coefficients. The only place blend EQ coefficients are built.
         *
         * **Capacity is met by widening the spacing, never by truncating the curve.** A real blend
         * window is long — a 16-bar fade at 174 BPM is ~22 s (~1.06 M frames), which at the default
         * 480-frame spacing would need > 2000 knots. Rather than reject a legitimate blend (or keep
         * only part of it), the interval is widened to the smallest value that fits
         * [DeckBlendProgram.MAX_EQ_KNOTS] **only when the requested spacing does not fit**. That is
         * still finer than the ~250 ms control-poll cadence the pre-7.4 EQ lane used, so the curve
         * remains a same-or-better re-expression of the movement (Story 7.4 is delivery-only).
         */
        fun sample(
            band: EqBand,
            ramps: List<EqRamp>,
            sampleRateHz: Int,
            knotIntervalFrames: Long = DEFAULT_KNOT_INTERVAL_FRAMES,
        ): EqBandCurve {
            require(ramps.isNotEmpty()) { "EqBandCurve.sample requires at least one ramp" }
            require(knotIntervalFrames > 0L) {
                "EqBandCurve.sample knotIntervalFrames must be positive: $knotIntervalFrames"
            }
            val start = ramps.first().startFrame
            val end = ramps.last().endFrame
            require(end > start) { "EqBandCurve.sample requires a non-empty span: $start..$end" }
            val span = end - start
            val capacity = (DeckBlendProgram.MAX_EQ_KNOTS - 1).toLong()
            val smallestFitting = (span + capacity - 1) / capacity
            val interval = maxOf(knotIntervalFrames, smallestFitting)
            val count = ((span + interval - 1) / interval).toInt() + 1
            check(count in 1..DeckBlendProgram.MAX_EQ_KNOTS) {
                "EqBandCurve.sample produced $count knots, contract allows 1..${DeckBlendProgram.MAX_EQ_KNOTS}"
            }
            val sampled = ArrayList<BiquadCoefficients>(count)
            val sampledValues = FloatArray(count)
            for (i in 0 until count) {
                val frame = start + i.toLong() * interval
                sampledValues[i] = valueAt(ramps, frame).coerceIn(0f, 1f)
                sampled.add(coefficientsAt(ramps, band, frame, sampleRateHz))
            }
            return EqBandCurve(band, start, interval, sampled, sampledValues)
        }

        /** The band value the committed movement intends at [frame] - the same hold-before /
         *  hold-after / gap rule as [coefficientsAt], so value and coefficients cannot disagree. */
        private fun valueAt(ramps: List<EqRamp>, frame: Long): Float {
            val ramp = when {
                frame < ramps.first().startFrame -> ramps.first()
                else -> ramps.lastOrNull { frame >= it.startFrame } ?: ramps.first()
            }
            return ramp.valueAt(frame)
        }

        private fun coefficientsAt(
            ramps: List<EqRamp>,
            band: EqBand,
            frame: Long,
            sampleRateHz: Int,
        ): BiquadCoefficients {
            // Hold-before / hold-after, exactly like [EqRamp.valueAt]: a frame before the first ramp
            // takes the first ramp's start value, past the last takes its end value, and inside a
            // gap takes the preceding ramp's held end value (never the last ramp's, which would
            // silently jump the curve). Single shared resolver with [valueAt] so the coefficients
            // and the provenance value can never disagree.
            val value = valueAt(ramps, frame)
            val eq = when (band) {
                EqBand.BASS -> EqState(bass = value)
                EqBand.MID -> EqState(mid = value)
                EqBand.TREBLE -> EqState(treble = value)
            }
            val coefficients = EqCurve.coefficientsFor(eq, sampleRateHz)
            return when (band) {
                EqBand.BASS -> coefficients.bass
                EqBand.MID -> coefficients.mid
                EqBand.TREBLE -> coefficients.treble
            }
        }
    }
}

/**
 * AD-33: the distinct, latched outcome of a committed deck program.
 *
 * [precedence] exists because several can qualify inside one callback (a release can be reached
 * and the track can end in the same buffer). The render side resolves them with a single fixed
 * order and writes the result **once** per deck/revision — so the outcome can never depend on
 * which check a sink happens to run first.
 */
enum class BlendOutcome(val precedence: Int) {
    /** No committed frame reached yet; the program is armed but nothing has happened. */
    NOT_READY(0),

    /** A target was not reached when expected — the deck was starved/paused, not late by policy. */
    STALLED(1),

    /** A target was passed without being observed at the exact frame. Reported, never relabelled. */
    LATE(2),

    /** The committed frame was genuinely reached. */
    REACHED(3),

    /** The deck ran out of decoded audio before the committed target. */
    EOS(4),

    /** The program was superseded/cancelled by control. */
    CANCELLED(5),

    /** Every committed target executed; the program is closed. */
    COMPLETED(6),
    ;

    companion object {
        /** The highest-precedence outcome of all supplied values (never null with a non-empty input). */
        fun strongest(outcomes: Iterable<BlendOutcome>): BlendOutcome =
            outcomes.maxByOrNull { it.precedence } ?: NOT_READY

        /** Terminal outcomes latch: nothing later may overwrite them for the same revision. */
        fun isTerminal(outcome: BlendOutcome): Boolean = outcome == CANCELLED || outcome == COMPLETED
    }
}

/**
 * AD-30/AD-33: one deck's render-side report for the active program revision. Produced **inside**
 * the render callback from values captured in that same callback and read by control through a
 * single port call — never assembled from per-field getters sampled at different times.
 *
 * @param audiblePositionFrames the deck's post-stretch audible position at capture.
 * @param sourcePositionFrames the deck's genuine source position at capture, or `null` when no
 *   real rate epoch can serve it. AD-30 forbids reconstructing this by multiplying the audible
 *   position by a newer tempo, so absence is reported rather than approximated.
 * @param rateEpoch the committed playback rate in force when the pair above was captured.
 * @param releaseFrame the frame at which the deck was actually released, or `null` while still
 *   held. This is the observed release, not the requested one — an invented value is exactly what
 *   AC-3 forbids.
 */
data class DeckProgramFeedback(
    val revision: Long,
    val sourceGeneration: Long,
    val sourceOriginFrames: Long,
    val audibleOriginFrames: Long,
    val audiblePositionFrames: Long,
    val sourcePositionFrames: Long?,
    val rateEpoch: Float,
    val releaseFrame: Long?,
    val outcome: BlendOutcome,
    val completedAtFrame: Long? = null,
)

/** AD-32: the result of one activation call. Rejection is reported, never thrown. */
sealed class ProgramActivation {
    data class Activated(val revision: Long) : ProgramActivation()

    /** @param reason a short, log-safe explanation — surfaced to control as a message, never a crash. */
    data class Rejected(val reason: String) : ProgramActivation()
}
