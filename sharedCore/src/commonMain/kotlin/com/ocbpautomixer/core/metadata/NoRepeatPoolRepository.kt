package com.ocbpautomixer.core.metadata

import com.ocbpautomixer.core.metadata.db.AppDatabase

/**
 * Persistence for the no-repeat pool (AD-11/AD-6). Tracks recently-played
 * track IDs with a session-scoped, frame-count-based TTL so the Epic 3
 * picker can exclude them from the candidate pool without loading the full
 * library into memory.
 *
 * The TTL is frame-count-based (not wall-clock). Purge is explicit:
 * [purgeExpired] removes entries older than `currentFrame - ttlFrames`.
 * The actual TTL constant is a picker concern (Story 3.1) — this story
 * only provides the mechanism.
 */
class NoRepeatPoolRepository(private val database: AppDatabase) {

    fun markPlayed(trackId: Long, frame: Long, sessionId: String) {
        database.noRepeatPoolQueries.markPlayed(
            track_id = trackId,
            played_at_frame = frame,
            session_id = sessionId,
        )
    }

    fun isExcluded(trackId: Long, sessionId: String): Boolean {
        return database.noRepeatPoolQueries.isExcluded(
            track_id = trackId,
            session_id = sessionId,
        ).executeAsOne() > 0L
    }

    fun excludedTrackIds(sessionId: String): List<Long> {
        return database.noRepeatPoolQueries.excludedTrackIds(session_id = sessionId)
            .executeAsList()
    }

    /**
     * Remove entries whose `played_at_frame` is older than [currentFrame] minus [ttlFrames].
     * Call on session restore or when the picker runs (Story 3.1).
     */
    fun purgeExpired(currentFrame: Long, ttlFrames: Long, sessionId: String) {
        val cutoffFrame = currentFrame - ttlFrames
        database.noRepeatPoolQueries.purgeExpired(
            session_id = sessionId,
            played_at_frame = cutoffFrame,
        )
    }

    fun clear(sessionId: String) {
        database.noRepeatPoolQueries.clear(session_id = sessionId)
    }
}
