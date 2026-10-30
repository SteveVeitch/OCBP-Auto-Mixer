package com.ocbpautomixer.core.mixplan

import com.ocbpautomixer.core.metadata.db.AppDatabase
import kotlinx.serialization.json.Json

/**
 * Persistence for MixPlan decision records (AD-6/AD-12). Each mix cycle's
 * full decision is serialized as a `kotlinx.serialization` BLOB and stored
 * in the `mix_plans` table — schema-agnostic, future-proof, no
 * column-per-field churn.
 *
 * The picker (Story 3.1) and commit-gating logic (Story 3.3) own the live
 * logic that produces `MixPlan` instances and calls [recordPlan]. This
 * story provides the persistence skeleton only.
 */
class MixPlanRepository(private val database: AppDatabase) {

    private val json = Json { ignoreUnknownKeys = true }

    fun recordPlan(plan: MixPlan) {
        val bytes = json.encodeToString(plan).toByteArray()
        database.mixPlansQueries.recordPlan(
            plan_id = plan.planId,
            session_id = plan.sessionId,
            decision_frame = plan.decisionFrame,
            serialized_plan = bytes,
        )
    }

    fun getLatestPlan(sessionId: String): MixPlan? {
        val row = database.mixPlansQueries.getLatestPlan(session_id = sessionId)
            .executeAsOneOrNull() ?: return null
        return runCatching { json.decodeFromString<MixPlan>(String(row.serialized_plan)) }.getOrNull()
    }

    /** Enrich an existing commitment without inserting a second decision or changing its order. */
    fun updateScheduledPlan(plan: MixPlan) {
        database.mixPlansQueries.updateSchedule(json.encodeToString(plan).toByteArray(), plan.planId)
    }

    fun getPlanHistory(sessionId: String, limit: Int): List<MixPlan> {
        return database.mixPlansQueries.getPlanHistory(session_id = sessionId, limit = limit.toLong())
            .executeAsList()
            .mapNotNull { runCatching { json.decodeFromString<MixPlan>(String(it.serialized_plan)) }.getOrNull() }
    }
}
