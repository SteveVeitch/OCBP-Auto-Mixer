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

    /**
     * Serializes [snapshot] and persists it. Never throws (review P1, code review 2026-08-27):
     * a disk-full/IOE from the platform write must not escape through a teardown path
     * (`onDestroy`/`onTaskRemoved`/window dispose) or the transport-sync loop — crash/ANR
     * on shutdown is worse than losing one debounced snapshot, and the next save retries
     * naturally. Synchronous by design (a tiny file, teardown-only + a 5 s debounce; moving it
     * off the caller's thread would race the very process teardown it exists for).
     */
    fun save(snapshot: SessionSnapshot) {
        runCatching { persistence.save(SessionSerializer.serialize(snapshot)) }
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
