package com.ocbpautomixer.core.metadata

import com.ocbpautomixer.core.metadata.db.AppDatabase

/**
 * Persistence for the inspectable pool-state snapshot (AD-7/AD-11). A
 * single-row-per-session table that records the picker's view of the pool
 * at decision time — total pool size, analysis-pending count, and the
 * exhaustion flag (AD-7's stepwise-softening end state).
 *
 * The picker (Story 3.1) writes to this at decision time; the MixPlan
 * records the snapshot. This story provides the persistence mechanism only.
 */
class PoolStateRepository(private val database: AppDatabase) {

    fun upsert(
        sessionId: String,
        totalPoolSize: Long,
        analysisPendingCount: Long,
        exhausted: Boolean,
        lastUpdatedFrame: Long,
    ) {
        database.poolStateQueries.upsert(
            session_id = sessionId,
            total_pool_size = totalPoolSize,
            analysis_pending_count = analysisPendingCount,
            exhausted = if (exhausted) 1L else 0L,
            last_updated_frame = lastUpdatedFrame,
        )
    }

    fun get(sessionId: String): PoolState? {
        val row = database.poolStateQueries.get(session_id = sessionId)
            .executeAsOneOrNull() ?: return null
        return PoolState(
            sessionId = row.session_id,
            totalPoolSize = row.total_pool_size,
            analysisPendingCount = row.analysis_pending_count,
            exhausted = row.exhausted != 0L,
            lastUpdatedFrame = row.last_updated_frame,
        )
    }

    fun markExhausted(sessionId: String) {
        database.poolStateQueries.markExhausted(session_id = sessionId)
    }

    fun reset(sessionId: String) {
        database.poolStateQueries.reset(session_id = sessionId)
    }
}

/**
 * Kotlin-side representation of the single-row pool state snapshot.
 */
data class PoolState(
    val sessionId: String,
    val totalPoolSize: Long,
    val analysisPendingCount: Long,
    val exhausted: Boolean,
    val lastUpdatedFrame: Long,
)
