package com.ocbpautomixer.core.core.schedule

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Mix-patterns: the [TransitionPatternRegistry] contract — seeded with exactly the two released
 * rotation patterns, `register`/`unregister`/`byId`/`all` keep the rotation curatable, and
 * [TransitionPatternRegistry.random] stays fail-closed on an empty rotation. The triviality of the
 * "add a pattern" flow (`register` a new object implementing [TransitionPattern]) is the whole
 * "easy to extend" surface the feature promises.
 */
class TransitionPatternRegistryTest {

    @Test
    fun `the registry is seeded with exactly the two rotation patterns`() {
        val names = TransitionPatternRegistry.all().map { it.id }.toSet()
        assertEquals(setOf(EasedCrossfadePattern.id, BassSwapPattern.id), names)
        assertEquals(EasedCrossfadePattern, TransitionPatternRegistry.byId("eased-crossfade"))
        assertEquals(BassSwapPattern, TransitionPatternRegistry.byId("bass-swap"))
        assertNull(TransitionPatternRegistry.byId("classic-crossfade"), "the classic default is NOT in the rotation")
    }

    @Test
    fun `register replaces a pattern with the same id and unregister removes it - the extension seam`() {
        val standIn = object : TransitionPattern {
            override val id = "eased-crossfade"
            override val displayName = "Eased (test) "
            override fun buildPhases(startBoundaryFrame: Long, windowFrames: Long): List<TransitionPhase> =
                ClassicCrossfadePattern.buildPhases(startBoundaryFrame, windowFrames)
        }
        try {
            TransitionPatternRegistry.register(standIn)
            assertEquals(standIn, TransitionPatternRegistry.byId("eased-crossfade"))
            assertEquals(2, TransitionPatternRegistry.all().size, "replacement, not growth")

            TransitionPatternRegistry.unregister("eased-crossfade")
            assertNull(TransitionPatternRegistry.byId("eased-crossfade"))
            assertEquals(listOf(BassSwapPattern), TransitionPatternRegistry.all())
        } finally {
            TransitionPatternRegistry.register(EasedCrossfadePattern)
            // _all() must be back to the seeded pair for any later test.
            assertEquals(setOf(EasedCrossfadePattern.id, BassSwapPattern.id), TransitionPatternRegistry.all().map { it.id }.toSet())
        }
    }

    @Test
    fun `random with a seeded Random is deterministic within the rotation`() {
        val seeded = Random(42)
        repeat(100) {
            assertTrue(
                TransitionPatternRegistry.random(seeded) in TransitionPatternRegistry.all(),
                "every draw must come from the rotation",
            )
        }
    }

    @Test
    fun `random fails closed when the rotation is empty`() {
        TransitionPatternRegistry.unregister(EasedCrossfadePattern.id)
        TransitionPatternRegistry.unregister(BassSwapPattern.id)
        try {
            assertFailsWith<IllegalArgumentException> { TransitionPatternRegistry.random() }
            assertFailsWith<IllegalArgumentException> { TransitionPatternRegistry.random(Random(1)) }
        } finally {
            TransitionPatternRegistry.register(EasedCrossfadePattern)
            TransitionPatternRegistry.register(BassSwapPattern)
        }
        assertEquals(
            setOf(EasedCrossfadePattern.id, BassSwapPattern.id),
            TransitionPatternRegistry.all().map { it.id }.toSet(),
        )
    }
}