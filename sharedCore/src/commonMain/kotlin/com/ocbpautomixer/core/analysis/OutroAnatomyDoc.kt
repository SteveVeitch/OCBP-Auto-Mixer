package com.ocbpautomixer.core.analysis

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/**
 * Story 6.3 (AD-26/AD-27) — the **derived** Outro Anatomy document: classifies the track ending
 * and identifies where to exit it. Additive, presence-gated, stored on the versioned analysis row's
 * outro_anatomy_doc BLOB. [AnalysisResult.CURRENT_VERSION] is NOT bumped for derivation changes.
 *
 * Produced by pure commonMain logic ([OutroDerivation]) from [StructureSignals] only.
 * Mix-Out Point is in source-file frames at the 48 kHz anchor.
 */
@Serializable
data class OutroAnatomyDoc(
    val classification: OutroClassification,
    val mixOutPointFrame: Long,
    val confidence: Float,
    val derivationFingerprint: String = FINGERPRINT,
) {
    @Serializable
    enum class OutroClassification {
        /** DJ-Friendly outro with a stripped ending block — mix-out at start of stripped ending */
        DJ_FRIENDLY,
        /** Musical/Cold outro — beat drops out; mix-out before beat drops out */
        MUSICAL_COLD,
        /** Uneven outro — mix-out at nearest viable Phrase Boundary */
        UNEVEN,
    }

    companion object {
        const val FINGERPRINT = "outro/local-rhythm-v2"
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        fun encode(doc: OutroAnatomyDoc): List<Byte> =
            json.encodeToString(serializer(), doc).encodeToByteArray().toList()

        fun decode(bytes: List<Byte>?): OutroAnatomyDoc? {
            if (bytes == null) return null
            return runCatching {
                val text = ByteArray(bytes.size) { bytes[it] }.decodeToString()
                if ("derivationFingerprint" !in json.parseToJsonElement(text).jsonObject) return null
                json.decodeFromString(serializer(), text)
            }.getOrNull()?.takeIf { it.hasValidInvariants() }
        }

        private fun OutroAnatomyDoc.hasValidInvariants(): Boolean =
            confidence.isFinite() && confidence in 0f..1f && mixOutPointFrame >= 0L &&
                derivationFingerprint == FINGERPRINT
    }
}
