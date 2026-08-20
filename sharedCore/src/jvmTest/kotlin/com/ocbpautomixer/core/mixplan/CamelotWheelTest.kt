package com.ocbpautomixer.core.mixplan

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Story 3.1 (Task 2): the Camelot-wheel harmonic-compatibility comparator. No such comparison
 * logic existed anywhere in the codebase before this story (only Camelot notation *production*,
 * `KeyDetector`, and *format validation*, `TrackAnalysisResolver.isValidCamelotKey`) - written
 * from scratch here, so this suite is the first proof it behaves correctly.
 */
class CamelotWheelTest {

    @Test
    fun `identical key is compatible`() {
        assertTrue(CamelotWheel.isCompatible("8A", "8A"))
    }

    @Test
    fun `plus one number same letter is compatible`() {
        assertTrue(CamelotWheel.isCompatible("8A", "9A"))
    }

    @Test
    fun `minus one number same letter is compatible`() {
        assertTrue(CamelotWheel.isCompatible("8A", "7A"))
    }

    @Test
    fun `12 to 1 wraparound is compatible - a likely off-by-one boundary`() {
        assertTrue(CamelotWheel.isCompatible("12A", "1A"))
        assertTrue(CamelotWheel.isCompatible("1A", "12A"))
        assertTrue(CamelotWheel.isCompatible("12B", "1B"))
    }

    @Test
    fun `same number opposite letter is compatible`() {
        assertTrue(CamelotWheel.isCompatible("8A", "8B"))
        assertTrue(CamelotWheel.isCompatible("8B", "8A"))
    }

    @Test
    fun `a non-adjacent number with the same letter is not compatible`() {
        assertFalse(CamelotWheel.isCompatible("8A", "10A"))
    }

    @Test
    fun `a different number with a different letter is not compatible`() {
        assertFalse(CamelotWheel.isCompatible("8A", "3B"))
    }

    @Test
    fun `an adjacent number with a different letter is not compatible`() {
        // Adjacency only counts when the letter is the SAME (Task 2) - 8A/9B is neither
        // "same key", nor "+/-1 same letter", nor "same number opposite letter".
        assertFalse(CamelotWheel.isCompatible("8A", "9B"))
    }

    @Test
    fun `null on either side is not compatible`() {
        assertFalse(CamelotWheel.isCompatible(null, "8A"))
        assertFalse(CamelotWheel.isCompatible("8A", null))
        assertFalse(CamelotWheel.isCompatible(null, null))
    }

    @Test
    fun `malformed keys fail closed rather than throw`() {
        assertFalse(CamelotWheel.isCompatible("Am", "8A"))
        assertFalse(CamelotWheel.isCompatible("13A", "8A"))
        assertFalse(CamelotWheel.isCompatible("0A", "8A"))
        assertFalse(CamelotWheel.isCompatible("", "8A"))
        assertFalse(CamelotWheel.isCompatible("8C", "8A"))
    }
}
