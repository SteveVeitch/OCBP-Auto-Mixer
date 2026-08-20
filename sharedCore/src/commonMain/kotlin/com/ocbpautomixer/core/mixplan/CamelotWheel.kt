package com.ocbpautomixer.core.mixplan

/**
 * Camelot Harmonic Wheel compatibility comparator (Story 3.1, Task 2 — FR-3.3).
 *
 * No comparison logic like this existed anywhere in the codebase before this story — only
 * Camelot notation *production* (`platformAudio`'s `KeyDetector`, which produces strings like
 * `"8A"`/`"8B"`) and *format validation* (`TrackAnalysisResolver.isValidCamelotKey`, `private` and
 * `jvmAndAndroidMain`-scoped). This object defines its own local pattern rather than reusing that
 * one, keeping this class `commonMain`-pure (AD-18) — `HarmonicBpmPicker` must not pull in
 * `jvmAndAndroidMain`.
 *
 * Two Camelot keys are compatible when:
 * - they are identical (same number, same letter), or
 * - their numbers differ by exactly 1 **with 12<->1 wraparound** and the letter is the same
 *   (e.g. `8A`<->`9A`, `8A`<->`7A`, `12A`<->`1A`), or
 * - the number is the same and the letter is opposite (e.g. `8A`<->`8B`, the relative major/minor).
 *
 * Any null, empty, or malformed (non-Camelot-shaped) key on either side is fail-closed to `false`
 * — never throws. [AnalysisRepository.musicalKey][com.ocbpautomixer.core.metadata.AnalysisRepository]
 * is already normalized to Camelot notation by construction (see this story's Dev Notes), so
 * malformed input here is a defense-in-depth case, not an expected everyday one.
 */
object CamelotWheel {

    private val CAMELOT_PATTERN = Regex("^(1[0-2]|[1-9])([AB])$")

    fun isCompatible(a: String?, b: String?): Boolean {
        val keyA = parse(a) ?: return false
        val keyB = parse(b) ?: return false

        if (keyA.number == keyB.number && keyA.letter == keyB.letter) return true // same key
        if (keyA.number == keyB.number && keyA.letter != keyB.letter) return true // relative major/minor
        if (keyA.letter == keyB.letter) {
            // +/-1 number, same letter - circular over 12 numbers, so compute the wraparound
            // distance rather than a plain abs() diff (which would silently miss 12<->1).
            val forward = (keyA.number - keyB.number + 12) % 12
            val backward = (keyB.number - keyA.number + 12) % 12
            if (forward == 1 || backward == 1) return true
        }
        return false
    }

    private data class ParsedKey(val number: Int, val letter: Char)

    private fun parse(key: String?): ParsedKey? {
        if (key.isNullOrEmpty()) return null
        val match = CAMELOT_PATTERN.matchEntire(key) ?: return null
        val number = match.groupValues[1].toInt()
        val letter = match.groupValues[2][0]
        return ParsedKey(number, letter)
    }
}
