package com.ocbpautomixer.audio.diagnostics

import kotlin.math.abs

/** Absolute, unfitted errors. Missing/ambiguous markers invalidate a measurement. */
object TimingMetrics {
    data class Score(val valid: Boolean, val reason: String?, val firstErrorMs: Double?,
        val driftMs: Double?, val maxAbsoluteMs: Double?, val meetsTarget: Boolean)

    fun score(expected: LongArray, observed: LongArray, clipped: Boolean = false,
              truncated: Boolean = false, ambiguous: Boolean = false): Score {
        val reason = when {
            clipped -> "clipped"
            truncated -> "truncated"
            ambiguous -> "ambiguous markers"
            expected.size < 2 || observed.size != expected.size -> "missing markers"
            expected.indices.drop(1).any { expected[it] <= expected[it - 1] } -> "unordered reference"
            observed.indices.drop(1).any { observed[it] <= observed[it - 1] } -> "unordered markers"
            else -> null
        }
        if (reason != null) return Score(false, reason, null, null, null, false)
        val errors = expected.indices.map { (observed[it] - expected[it]) / 48.0 }
        val drift = errors.last() - errors.first()
        val max = errors.maxOf { abs(it) }
        return Score(true, null, errors.first(), drift, max, max <= 20 && abs(drift) <= 10)
    }
}
