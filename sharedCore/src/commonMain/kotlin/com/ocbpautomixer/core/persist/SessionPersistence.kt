package com.ocbpautomixer.core.persist

/**
 * Story 4.1 (AD-5, AD-12): the storage port for a session snapshot, decoupled from the
 * kotlinx.serialization JSON contract.
 *
 * This interface is deliberately raw-string on both write and read — it owns ONLY the bytes at
 * rest (a file, a prefs slot, etc.). The schema awareness lives in [SessionSerializer], applied
 * via [SessionStore], which combines this port with the serializer and stays pure (fully
 * testable in `commonMain`/`jvmTest` with an in-memory [SessionPersistence]).
 *
 * Implementations per platform (composeApp):
 * - Android: `Context.filesDir/session.json` via `openFileOutput` / `openFileInput`.
 * - Desktop: `~/.ocbp-automixer/session.json` via `java.io.File`.
 *
 * A missing store on first launch must read as `null` (cold open → library-pick flow), never
 * throw. Malformed content is also surfaced as `null` (see [SessionStore.load]'s handling).
 */
interface SessionPersistence {
    /** Persists the serialized session JSON atomically (overwrite). */
    fun save(json: String)

    /** Reads the serialized session JSON, or `null` when none exists yet. */
    fun load(): String?

    /** Removes any persisted session — used for a cold-start reset. */
    fun clear()
}
