package com.ocbpautomixer.core.audio

import java.util.concurrent.atomic.AtomicLongArray

/**
 * Story 7.4 (AD-30/AD-33): one deck's blend-program evidence slot.
 *
 * **Why a seqlock and not an object swap.** AD-14 forbids allocation on the render path, but AD-33
 * requires evidence that is *one snapshot of facts captured in the same callback* - so the render
 * side must not publish a fresh `data class` every chunk, and control must not stitch together
 * per-field getters sampled at different times. The compromise that satisfies both: the render
 * thread writes a fixed number of plain `Long` words under a version seqlock (the same discipline
 * the jog bend already uses for its committed record), and [read] - called on the control thread -
 * materialises the immutable [DeckProgramFeedback] from that one consistent version.
 *
 * Contract:
 * - [publish] is writer-thread only, allocation-free, lock-free, and never called concurrently.
 * - [read] is control-thread only and never blocks the writer; a torn read yields `null` ("no fresh
 *   evidence") rather than a mixture of two callbacks.
 * - [clear] forgets the record entirely (`read` then returns `null`), used when a deck's source
 *   generation changes because the whole program became meaningless.
 */
class BlendFeedbackSlot {

    private val words = AtomicLongArray(FIELD_COUNT)

    /** True when this slot has never published anything (or was cleared): no evidence to report. */
    val hasEvidence: Boolean get() = words.get(VERSION) != 0L

    /**
     * Publishes one consistent record. Writer thread only.
     *
     * Deliberately takes PRIMITIVES, never an optional wrapper: a nullable `Long` boxes on the
     * render path (AD-14), so "absent" is spelled [ABSENT] - the same sentinel the words store.
     *
     * @param sourcePositionFrames [ABSENT] while no genuine source/audible pairing exists.
     * @param releaseFrame the **observed** release frame, or [ABSENT] while the deck is still held.
     * @param completedAtFrame the frame at which the program's last target executed, or [ABSENT].
     */
    fun publish(
        revision: Long,
        sourceGeneration: Long,
        sourceOriginFrames: Long,
        audibleOriginFrames: Long,
        audiblePositionFrames: Long,
        sourcePositionFrames: Long,
        rateEpoch: Float,
        releaseFrame: Long,
        outcome: BlendOutcome,
        completedAtFrame: Long,
    ) {
        val version = words.get(VERSION)
        words.set(VERSION, version + 1L) // odd: write in progress
        words.set(REVISION, revision)
        words.set(GENERATION, sourceGeneration)
        words.set(SOURCE_ORIGIN, sourceOriginFrames)
        words.set(AUDIBLE_ORIGIN, audibleOriginFrames)
        words.set(AUDIBLE_POSITION, audiblePositionFrames)
        words.set(SOURCE_POSITION, sourcePositionFrames)
        words.set(RATE_EPOCH_BITS, rateEpoch.toRawBits().toLong())
        words.set(RELEASE_FRAME, releaseFrame)
        words.set(OUTCOME, outcome.ordinal.toLong())
        words.set(COMPLETED_AT, completedAtFrame)
        words.set(VERSION, version + 2L) // even: stable
    }

    /**
     * Forgets the record (source-generation change). The writer thread owns [clear].
     *
     * VERSION drops to 0 first, which is the stable-absent state [read] short-circuits on, so a
     * reader can only ever observe the old consistent record or nothing at all.
     */
    fun clear() {
        words.set(VERSION, 0L)
        for (index in REVISION..COMPLETED_AT) words.set(index, 0L)
        words.set(SOURCE_POSITION, ABSENT)
        words.set(RELEASE_FRAME, ABSENT)
        words.set(COMPLETED_AT, ABSENT)
    }

    /**
     * Test hook: leaves the slot in the odd "write in progress" version, so [read] must refuse to
     * materialise a record. Deterministic where racing a real writer thread would not be.
     */
    internal fun beginTornWriteForTest() {
        words.set(VERSION, words.get(VERSION) or 1L)
    }

    /**
     * Reads the current record, or `null` when nothing has been published or the read was torn.
     * Allocates only here (control thread), never on the render side.
     */
    fun read(): DeckProgramFeedback? {
        repeat(MAX_READ_ATTEMPTS) {
            val before = words.get(VERSION)
            if (before == 0L) return null
            if (before and 1L == 1L) return@repeat
            val revision = words.get(REVISION)
            val generation = words.get(GENERATION)
            val sourceOrigin = words.get(SOURCE_ORIGIN)
            val audibleOrigin = words.get(AUDIBLE_ORIGIN)
            val audiblePosition = words.get(AUDIBLE_POSITION)
            val sourcePosition = words.get(SOURCE_POSITION)
            val rateBits = words.get(RATE_EPOCH_BITS)
            val release = words.get(RELEASE_FRAME)
            val outcomeOrdinal = words.get(OUTCOME)
            val completedAt = words.get(COMPLETED_AT)
            val after = words.get(VERSION)
            if (before == after) {
                return DeckProgramFeedback(
                    revision = revision,
                    sourceGeneration = generation,
                    sourceOriginFrames = sourceOrigin,
                    audibleOriginFrames = audibleOrigin,
                    audiblePositionFrames = audiblePosition,
                    sourcePositionFrames = if (sourcePosition == ABSENT) null else sourcePosition,
                    rateEpoch = Float.fromBits(rateBits.toInt()),
                    releaseFrame = if (release == ABSENT) null else release,
                    outcome = OUTCOME_ORDER.getOrElse(outcomeOrdinal.toInt()) { BlendOutcome.NOT_READY },
                    completedAtFrame = if (completedAt == ABSENT) null else completedAt,
                )
            }
        }
        return null
    }

    companion object {
        /**
         * "No value" sentinel for the optional words. Public because the render path must be able
         * to spell absence without boxing a nullable `Long` (AD-14).
         */
        const val ABSENT = -1L

        private const val MAX_READ_ATTEMPTS = 4

        private const val VERSION = 0
        private const val REVISION = 1
        private const val GENERATION = 2
        private const val SOURCE_ORIGIN = 3
        private const val AUDIBLE_ORIGIN = 4
        private const val AUDIBLE_POSITION = 5
        private const val SOURCE_POSITION = 6
        private const val RATE_EPOCH_BITS = 7
        private const val RELEASE_FRAME = 8
        private const val OUTCOME = 9
        private const val COMPLETED_AT = 10
        private const val FIELD_COUNT = 11

        /** Same fixed order as [BlendOutcome]'s declaration - the seqlock stores the ordinal. */
        private val OUTCOME_ORDER = BlendOutcome.entries
    }
}
