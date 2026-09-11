package com.ocbpautomixer.core.core.schedule

import kotlin.random.Random

/**
 * The mix-pattern registry: the set of [TransitionPattern]s the auto-DJ's random selection draws
 * from. [random] is the product seam the controller uses every arm; `register`/`unregister` make
 * adding (or temporarily scoping out) a pattern a one-line change — the "it's easy to add new mix
 * patterns" contract of the mix-patterns feature.
 *
 * Seeded with the two released rotation patterns ([EasedCrossfadePattern], [BassSwapPattern]).
 * [ClassicCrossfadePattern] is deliberately NOT registered — it is [TransitionPlanner]'s
 * deterministic default (and the backward-compat shape), not a style the engine picks at random.
 */
object TransitionPatternRegistry {
    private val patternsById = linkedMapOf<String, TransitionPattern>()

    init {
        register(EasedCrossfadePattern)
        register(BassSwapPattern)
    }

    /** Adds a pattern to the rotation. Registering the same [TransitionPattern.id] replaces it. */
    fun register(pattern: TransitionPattern) {
        patternsById[pattern.id] = pattern
    }

    /** Removes a pattern by id (a no-op when absent). */
    fun unregister(id: String) {
        patternsById.remove(id)
    }

    fun byId(id: String): TransitionPattern? = patternsById[id]

    /** All registered patterns, in registration order. */
    fun all(): List<TransitionPattern> = patternsById.values.toList()

    /** Picks a pattern uniformly from the rotation. Fails closed with [IllegalStateException] if the rotation is empty. */
    fun random(random: Random = Random.Default): TransitionPattern {
        val all = patternsById.values.toList()
        require(all.isNotEmpty()) { "TransitionPatternRegistry is empty — register at least one pattern" }
        return all[random.nextInt(all.size)]
    }
}