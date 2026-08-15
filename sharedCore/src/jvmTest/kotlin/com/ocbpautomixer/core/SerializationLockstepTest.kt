package com.ocbpautomixer.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@Serializable
data class LockstepPayload(val label: String, val value: Int)

class SerializationLockstepTest {

    @Test
    fun jsonRoundTrip() {
        val original = LockstepPayload("kotlin-2.4.10", 42)
        val json = Json.encodeToString(LockstepPayload.serializer(), original)
        val decoded = Json.decodeFromString(LockstepPayload.serializer(), json)
        assertEquals(original, decoded)
    }

    @Test
    fun resolvedRuntimePairsWithKotlin240Lockstep() {
        val jsonJar = Json::class.java.protectionDomain.codeSource.location.toURI().toString()
        assertTrue(
            jsonJar.contains("1.11.0"),
            "resolved kotlinx-serialization-json must be 1.11.0 (Kotlin 2.4.10 lockstep), resolved: $jsonJar"
        )
    }
}
