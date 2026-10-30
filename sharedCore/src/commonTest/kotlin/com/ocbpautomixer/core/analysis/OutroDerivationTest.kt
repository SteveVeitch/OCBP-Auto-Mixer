package com.ocbpautomixer.core.analysis

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** All fixtures share a 40-second source timeline at 48 kHz, 120 BPM, 10 envelope cells/sec. */
class OutroDerivationTest {
    private val interval = 24_000L
    private val duration = 40L * 48_000L
    private val grid = BeatGridDoc(0L, interval, 0.9f, BeatGridDoc.GridSource.MEASURED)

    private fun signals(
        envelope: List<Float> = List(400) { 1f },
        beats: List<Long> = (0 until 80).map { it * interval },
    ) = StructureSignals(48_000, 10, envelope, beats, emptyList())

    @Test
    fun `P2 - globally suppressed quiet onsets still identify a stripped rhythmic block`() {
        val envelope = List(4000) { if (it % 50 == 0) { if (it < 2400) 1f else 0.1f } else 0f }
        val mean = envelope.average()
        val threshold = mean + kotlin.math.sqrt(envelope.map { (it - mean) * (it - mean) }.average())
        val beats = envelope.indices.filter { envelope[it] >= threshold }.map { it * 480L }
        assertTrue(beats.last() < 24L * 48_000L, "fixture reproduces shipped global peak suppression")
        val doc = OutroDerivation.derive(StructureSignals(48_000, 100, envelope, beats, emptyList()), grid)!!
        assertEquals(OutroAnatomyDoc.OutroClassification.DJ_FRIENDLY, doc.classification)
        assertEquals(24L * 48_000L, doc.mixOutPointFrame)
        assertTrue(doc.confidence >= OutroDerivation.MIN_CONFIDENCE)
    }

    @Test
    fun `P3 - isolated late onset cannot move exit beyond the last sustained rhythm`() {
        val envelope = List(4000) { if (it % 50 == 0 && (it < 3000 || it == 3950)) 1f else 0f }
        val beats = ((0 until 60).map { it * interval } + 79L * interval)
        val doc = OutroDerivation.derive(StructureSignals(48_000, 100, envelope, beats, emptyList()), grid)!!
        assertTrue(doc.confidence < OutroDerivation.MIN_CONFIDENCE || doc.mixOutPointFrame < 30L * 48_000L)
    }

    @Test
    fun `P4 - stale and unmarked documents fail closed`() {
        val doc = OutroAnatomyDoc(OutroAnatomyDoc.OutroClassification.UNEVEN, 1000L, 0.7f)
        assertNull(OutroAnatomyDoc.decode(OutroAnatomyDoc.encode(doc.copy(derivationFingerprint = "outro/old"))))
        val unmarked = """{"classification":"UNEVEN","mixOutPointFrame":1000,"confidence":0.7}""".encodeToByteArray().toList()
        assertNull(OutroAnatomyDoc.decode(unmarked))
    }

    @Test
    fun `uneven ending prefers the nearest viable phrase boundary over a later bar`() {
        val doc = OutroDerivation.derive(signals(), grid, listOf(0L, 768_000L, 1_536_000L, duration))!!
        assertEquals(1_536_000L, doc.mixOutPointFrame)
    }

    @Test
    fun `stripped rhythmic ending exits at the start of the entire ending block`() {
        val doc = OutroDerivation.derive(signals(List(400) { if (it < 240) 1f else 0.1f }), grid)!!
        assertEquals(OutroAnatomyDoc.OutroClassification.DJ_FRIENDLY, doc.classification)
        assertEquals(24L * 48_000L, doc.mixOutPointFrame)
        assertTrue(doc.confidence >= OutroDerivation.MIN_CONFIDENCE)
    }

    @Test
    fun `beatless quiet ending is musical cold rather than DJ friendly`() {
        val doc = OutroDerivation.derive(
            signals(List(400) { if (it < 300) 1f else 0.01f }, (0 until 60).map { it * interval }), grid,
        )!!
        assertEquals(OutroAnatomyDoc.OutroClassification.MUSICAL_COLD, doc.classification)
        assertEquals(58L * interval, doc.mixOutPointFrame)
    }

    @Test
    fun `classification is independent of envelope amplitude scale`() {
        val envelope = List(400) { if (it < 300) 1f else 0.1f }
        val normal = OutroDerivation.derive(signals(envelope), grid)
        val quiet = OutroDerivation.derive(signals(envelope.map { it * 0.001f }), grid)
        assertEquals(normal?.classification, quiet?.classification)
        assertEquals(normal?.mixOutPointFrame, quiet?.mixOutPointFrame)
    }

    @Test
    fun `uneven ending snaps backwards to an anchored bar line`() {
        val anchored = grid.copy(startFrame = 6_000L)
        val doc = OutroDerivation.derive(signals(), anchored)!!
        assertEquals(OutroAnatomyDoc.OutroClassification.UNEVEN, doc.classification)
        assertEquals(0L, (doc.mixOutPointFrame - anchored.startFrame) % (interval * 4L))
        assertTrue(doc.mixOutPointFrame <= 78L * interval)
    }

    @Test
    fun `insufficient signals produce a low confidence marker`() {
        val doc = OutroDerivation.derive(signals(emptyList()), grid)!!
        assertTrue(doc.confidence < OutroDerivation.MIN_CONFIDENCE)
        assertTrue(doc.mixOutPointFrame >= 0L)
        val noBeats = OutroDerivation.derive(signals(beats = emptyList()), grid)!!
        assertTrue(noBeats.confidence < OutroDerivation.MIN_CONFIDENCE)
    }

    @Test
    fun `non finite envelope fails closed to low confidence`() {
        val doc = OutroDerivation.derive(signals(List(400) { Float.NaN }), grid)!!
        assertTrue(doc.confidence < OutroDerivation.MIN_CONFIDENCE)
    }

    @Test
    fun `sidecar codec round trips and rejects invalid documents`() {
        val doc = OutroAnatomyDoc(OutroAnatomyDoc.OutroClassification.DJ_FRIENDLY, duration / 2, 0.7f)
        assertEquals(doc, OutroAnatomyDoc.decode(OutroAnatomyDoc.encode(doc)))
        assertNull(OutroAnatomyDoc.decode(listOf(1, 2, 3)))
        assertNull(OutroAnatomyDoc.decode(null))
        assertNull(OutroAnatomyDoc.decode(OutroAnatomyDoc.encode(doc.copy(mixOutPointFrame = -1))))
        assertNull(OutroAnatomyDoc.decode(OutroAnatomyDoc.encode(doc.copy(confidence = 2f))))
    }
}
