package com.ocbpautomixer.core.persist

import kotlinx.serialization.json.Json

/**
 * Story 3.7 (AD-5, AD-12): the persistence read/write layer for [SessionSnapshot]. Follows the
 * same kotlinx.serialization + Json pattern established by [com.ocbpautomixer.core.mixplan.MixPlanRepository]
 * — forward-compatible with `ignoreUnknownKeys`, safe deserialization on malformed input.
 *
 * This is a pure serialization contract — it does NOT touch any database, file system, or IO.
 * Epic 4's session persistence layer owns the actual storage; it calls [serialize] to produce
 * the JSON string and [deserialize] / [deserializeOrFallback] to parse it back.
 */
object SessionSerializer {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /**
     * Serializes [snapshot] to a JSON string. The output is deterministic for the same input
     * (kotlinx.serialization guarantees field-order serialization for data classes).
     */
    fun serialize(snapshot: SessionSnapshot): String = json.encodeToString(snapshot)

    /**
     * Deserializes a JSON string into a [SessionSnapshot]. Returns `null` on parse failure
     * (malformed JSON, unexpected types) or when the [SessionSnapshot.schemaVersion] is unknown
     * (frozen-schema gate, AD-5).
     */
    fun deserialize(jsonString: String): SessionSnapshot? = runCatching {
        val snapshot = json.decodeFromString<SessionSnapshot>(jsonString)
        require(snapshot.schemaVersion == SessionSnapshot.SCHEMA_VERSION) {
            "Unknown schema version ${snapshot.schemaVersion} — expected ${SessionSnapshot.SCHEMA_VERSION}"
        }
        snapshot
    }.getOrNull()

    /**
     * Deserializes a JSON string into a [SessionSnapshot], falling back to a clean default
     * snapshot on any failure (parse error, unknown schema version). The fallback is a safe
     * degraded-restore state: empty MixerState, no active plan, zeroed epoch progress — the user
     * starts fresh but does not lose the app to a crash loop (AD-5 survival mode).
     */
    fun deserializeOrFallback(jsonString: String): SessionSnapshot =
        deserialize(jsonString) ?: SessionSnapshot()
}
