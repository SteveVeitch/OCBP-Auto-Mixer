package com.ocbpautomixer.core.persist

/**
 * Story 4.1 (AD-5, AD-12): combines the [SessionPersistence] storage port with the pure
 * [SessionSerializer] JSON contract — the single read/write entry point Epic 4's save/restore
 * wires into. Kept in `commonMain` so it is fully testable against an in-memory persistence.
 *
 * **Schema gate:** [load] uses [SessionSerializer.deserialize], which REJECTS an unknown schema
 * version (frozen-schema gate, AD-5) rather than silently degrading — a future app must never
 * read a session written by a different schema and mis-restore it. A parse failure or unknown
 * version therefore reads as `null` (cold-start), exactly like a missing store.
 */
class SessionStore(private val persistence: SessionPersistence) {

    /** Serializes [snapshot] and persists it. */
    fun save(snapshot: SessionSnapshot) {
        persistence.save(SessionSerializer.serialize(snapshot))
    }

    /**
     * Loads and deserializes the persisted session, or `null` when none exists / is unreadable /
     * carries an unknown schema version (cold open). The caller owns any further validation
     * (e.g. epoch re-anchor via [SessionEpochMapper]).
     */
    fun load(): SessionSnapshot? =
        persistence.load()?.let { SessionSerializer.deserialize(it) }

    /** Clears any persisted session (explicit cold-start reset). */
    fun clear() = persistence.clear()
}
