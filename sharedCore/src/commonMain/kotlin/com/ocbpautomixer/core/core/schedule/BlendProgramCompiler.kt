package com.ocbpautomixer.core.core.schedule

import com.ocbpautomixer.core.audio.BlendProgram
import com.ocbpautomixer.core.audio.BlendControl
import com.ocbpautomixer.core.audio.DeckBlendProgram
import com.ocbpautomixer.core.audio.EqBandCurve
import com.ocbpautomixer.core.audio.GainPolyline
import com.ocbpautomixer.core.audio.JogBendMath
import com.ocbpautomixer.core.audio.ReleaseGate
import com.ocbpautomixer.core.core.DeckId
import com.ocbpautomixer.core.core.EqBand

/**
 * Story 7.4 Task 3 (AD-29/AD-31/AD-32/AD-34): the ONE place an already-planned [TransitionPlan]
 * becomes a [BlendProgram].
 *
 * The compiler is pure and deterministic — no clock, no IO, no state — so it can be tested
 * exhaustively and so control can compile a whole blend *before* publishing any of it. It is also
 * the only place blend EQ coefficients are computed (AD-31): the render side receives finished
 * [EqBandCurve]s and never calls [com.ocbpautomixer.core.audio.EqCurve].
 *
 * **What "compile once" means here.** Every phase of the plan is folded into per-deck continuous
 * curves *now*:
 * - the playing deck's gain becomes one polyline over its own audible space;
 * - the incoming deck's gain becomes one polyline over *its* own audible space, with the existing
 *   pre-roll shift (today applied per publish via `GainRamp.shiftedBy`) applied exactly once;
 * - each band's EQ automation becomes one knot table per band, sampled at the contract spacing.
 *
 * After this, no control-side code participates in the blend's timing: a late tick cannot move a
 * boundary because the whole movement is already committed (AD-29).
 *
 * **Failure is a value.** A shape the contract cannot represent (a phase list with a gap, an
 * out-of-range value, more knots than the bounded capacity allows) yields [Result.Rejected] with a
 * short reason — never an exception on the audio path (AD-32).
 */
object BlendProgramCompiler {

    const val AUDIO_SAMPLE_RATE_HZ = 48_000

    /** One deck's genuine paired origins at activation (AD-30). Never frame 0 unless genuinely so. */
    data class Origins(
        val sourceGeneration: Long,
        val sourceOriginFrames: Long,
        val audibleOriginFrames: Long,
    ) {
        init {
            require(sourceGeneration >= 0L) { "Origins sourceGeneration must be non-negative: $sourceGeneration" }
            require(sourceOriginFrames >= 0L) { "Origins sourceOriginFrames must be non-negative: $sourceOriginFrames" }
            require(audibleOriginFrames >= 0L) { "Origins audibleOriginFrames must be non-negative: $audibleOriginFrames" }
        }
    }

    sealed class Result {
        data class Compiled(val program: BlendProgram) : Result()

        /** @param reason short, log-safe; surfaced to control as a message, never thrown. */
        data class Rejected(val reason: String) : Result()
    }

    /**
     * Compiles [plan] into a single program for [revision].
     *
     * @param preRollFrames how far ahead of [TransitionPlan.startBoundaryFrame] the incoming deck is
     *   started (Story 3.10 F3). Applied ONCE, here, to the incoming deck's gain and EQ — the same
     *   shift the per-publish path used to apply, so the compiled curves are value-identical.
     * @param incomingShiftFrames the shift applied to the incoming deck's curves. Defaults to
     *   [preRollFrames] (the historical silent pre-roll, Story 3.10/7.4 byte-identical). Story 7.5
     *   audible-policy plans already carry their envelope from the plan's own start (S) in
     *   incoming-local frames 0..D, so the controller passes `0L` here — the shift must come from
     *   the caller (plan coordinates changed), never be inferred from the plan inside the compiler.
     * @param ownedControls per-deck controls the user currently owns (AD-34). A masked control is
     *   evaluated by the render side from the authoritative user value instead of the curve.
     * @param gateDeck the deck whose audible position gates the release. Defaults to [playingDeckId];
     *   the gate frame itself is `startBoundaryFrame - [incomingShiftFrames]`.
     */
    fun compile(
        revision: Long,
        plan: TransitionPlan,
        preRollFrames: Long,
        incomingShiftFrames: Long = preRollFrames,
        playingDeckId: DeckId,
        incomingDeckId: DeckId,
        playingOrigins: Origins,
        incomingOrigins: Origins,
        ownedControls: Map<DeckId, Set<BlendControl>> = emptyMap(),
        gateDeck: DeckId = playingDeckId,
        sampleRateHz: Int = AUDIO_SAMPLE_RATE_HZ,
    ): Result {
        require(playingDeckId != incomingDeckId) { "a blend needs two distinct decks: $playingDeckId" }
        if (preRollFrames < 0L) return Result.Rejected("negative pre-roll: $preRollFrames")
        if (incomingShiftFrames < 0L) return Result.Rejected("negative incoming shift: $incomingShiftFrames")
        // Review patch (2026-11-07): the shift performs two duties — the incoming curve offset AND
        // half of the gate arithmetic — so a shift this big swallows the plan's own start and the
        // gate goes negative, silently compiling a program with NO release (the held deck would
        // never be released). Reject it; the controller-owned 0L path is unaffected.
        if (incomingShiftFrames > plan.startBoundaryFrame) {
            return Result.Rejected(
                "incoming shift ${incomingShiftFrames} exceeds the plan start ${plan.startBoundaryFrame} " +
                    "- the release gate would be swallowed",
            )
        }
        if (sampleRateHz <= 0) return Result.Rejected("non-positive sample rate: $sampleRateHz")
        if (plan.phases.isEmpty()) return Result.Rejected("plan has no phases")

        val outgoingRamps = plan.phases.map { it.outgoing }
        val incomingRamps = plan.phases.map { it.incoming.shiftedBy(incomingShiftFrames) }

        val playingGain = try {
            GainPolyline.ofRamps(outgoingRamps)
        } catch (e: IllegalArgumentException) {
            return Result.Rejected("playing-deck gain is not a representable polyline: ${e.message}")
        }
        val incomingGain = try {
            GainPolyline.ofRamps(incomingRamps)
        } catch (e: IllegalArgumentException) {
            return Result.Rejected("incoming-deck gain is not a representable polyline: ${e.message}")
        }

        val playingEq = try {
            compileEq(plan.phases.map { it.outgoingEq }, shift = 0L, sampleRateHz = sampleRateHz)
        } catch (e: IllegalArgumentException) {
            return Result.Rejected("playing-deck EQ curve is not representable: ${e.message}")
        }
        val incomingEq = try {
            compileEq(plan.phases.map { it.incomingEq }, shift = incomingShiftFrames, sampleRateHz = sampleRateHz)
        } catch (e: IllegalArgumentException) {
            return Result.Rejected("incoming-deck EQ curve is not representable: ${e.message}")
        }

        val gateFrame = plan.startBoundaryFrame - incomingShiftFrames
        // AD-29: the release is ALWAYS committed, with or without a pre-roll. A pre-roll only means
        // the deck is started early; without one the release still has to land at the planned
        // boundary frame, and a controller tick is exactly what must not be trusted to deliver it.
        val gate = if (gateFrame >= 0L) ReleaseGate(gateDeck, gateFrame) else null

        return try {
            Result.Compiled(
                BlendProgram(
                    revision = revision,
                    gate = gate,
                    decks = mapOf(
                        playingDeckId to DeckBlendProgram(
                            sourceGeneration = playingOrigins.sourceGeneration,
                            sourceOriginFrames = playingOrigins.sourceOriginFrames,
                            audibleOriginFrames = playingOrigins.audibleOriginFrames,
                            gain = playingGain,
                            eq = playingEq,
                            ownedControls = ownedControls[playingDeckId].orEmpty(),
                        ),
                        incomingDeckId to DeckBlendProgram(
                            sourceGeneration = incomingOrigins.sourceGeneration,
                            sourceOriginFrames = incomingOrigins.sourceOriginFrames,
                            audibleOriginFrames = incomingOrigins.audibleOriginFrames,
                            gain = incomingGain,
                            eq = incomingEq,
                            ownedControls = ownedControls[incomingDeckId].orEmpty(),
                        ),
                    ),
                ),
            )
        } catch (e: IllegalArgumentException) {
            Result.Rejected("blend program rejected: ${e.message}")
        }
    }

    /**
     * Folds each band's per-phase ramps (shifted into the owning deck's space) into one precomputed
     * curve. A band no phase touches is simply absent — the render side then leaves that band alone.
     */
    private fun compileEq(
        perPhase: List<DeckEqAutomation?>,
        shift: Long,
        sampleRateHz: Int,
    ): Map<EqBand, EqBandCurve> {
        if (perPhase.all { it == null }) return emptyMap()
        val curves = LinkedHashMap<EqBand, EqBandCurve>()
        for (band in EqBand.entries) {
            val ramps = perPhase.mapNotNull { it?.rampFor(band)?.shiftedBy(shift) }
            if (ramps.isEmpty()) continue
            curves[band] = EqBandCurve.sample(band, ramps, sampleRateHz)
        }
        return curves
    }
}
