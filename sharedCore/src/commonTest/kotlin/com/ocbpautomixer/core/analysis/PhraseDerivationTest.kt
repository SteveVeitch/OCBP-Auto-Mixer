package com.ocbpautomixer.core.analysis

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PhraseDerivationTest {
    private val interval = 24_000L
    private val bar = interval * 4
    private val anchor = 48_000L
    private val grid = BeatGridDoc(anchor, interval, 0.9f, BeatGridDoc.GridSource.MEASURED)

    // 4-bar novelty blocks: quiet intro, rise, fall, strong return/drop, stripped outro.
    private fun signals(levels: List<Float> = listOf(0.1f, 0.5f, 0.2f, 1f, 0.1f), scale: Float = 1f): StructureSignals {
        val count = ((anchor + levels.size * 4 * bar) / 480L).toInt()
        val envelope = List(count) { cell ->
            val source = cell * 480L
            if (source < anchor || (source - anchor) % interval != 0L) 0f
            else levels[((source - anchor) / (4 * bar)).toInt()] * scale
        }
        val beats = (0 until levels.size * 16).map { anchor + it * interval }
        return StructureSignals(48_000, 100, envelope, beats, listOf(anchor))
    }

    @Test
    fun `map labels relative novelty changes in true four-bar blocks`() {
        val doc = PhraseDerivation.derive(signals(), grid)!!
        assertEquals(listOf(PhraseMapDoc.PhraseLabel.INTRO, PhraseMapDoc.PhraseLabel.UP,
            PhraseMapDoc.PhraseLabel.DOWN, PhraseMapDoc.PhraseLabel.DROP, PhraseMapDoc.PhraseLabel.OUTRO),
            doc.boundaries.map { it.label })
        assertEquals((0 until 5).map { anchor + it * 4 * bar }, doc.boundaries.map { it.startFrame })
        assertTrue(doc.boundaries.all { it.barCount == 4 })
        assertTrue(doc.confidence >= PhraseDerivation.MIN_CONFIDENCE)
        assertEquals(doc, PhraseDerivation.derive(signals(), grid))
    }

    @Test
    fun `all spans agree with bar counts and stay inside the captured source`() {
        val captured = signals(List(17) { 0.5f })
        val doc = PhraseDerivation.derive(captured, grid)!!
        doc.boundaries.zipWithNext().forEach { (a, b) -> assertEquals(a.startFrame + a.barCount * bar, b.startFrame) }
        assertTrue(doc.boundaries.all { (it.startFrame - anchor) % (4 * bar) == 0L && it.barCount in setOf(4, 8, 16, 32) })
        assertEquals(setOf(4, 8, 16, 32), doc.boundaries.map { it.barCount }.toSet())
        assertTrue(doc.boundaries.last().startFrame + doc.boundaries.last().barCount * bar <= captured.energyEnvelope.size * 480L)
        assertEquals(PhraseMapDoc.PhraseLabel.OUTRO, doc.boundaries.last().label)
    }

    @Test
    fun `labels and confidence are independent of novelty amplitude`() {
        assertEquals(PhraseDerivation.derive(signals(), grid), PhraseDerivation.derive(signals(scale = 0.0001f), grid))
    }

    @Test
    fun `weak invalid short and fallback captures produce explicit untrusted markers`() {
        assertNull(PhraseDerivation.derive(StructureSignals.EMPTY, grid))
        for (capture in listOf(signals(listOf(1f)), signals().copy(energyEnvelope = listOf(Float.NaN)),
            signals().copy(energyEnvelope = emptyList()), signals().copy(beatPositions = emptyList()))) {
            val doc = PhraseDerivation.derive(capture, grid)!!
            assertTrue(doc.confidence < PhraseDerivation.MIN_CONFIDENCE)
            assertTrue(doc.boundaries.isEmpty())
        }
        assertTrue(PhraseDerivation.derive(signals(), grid.copy(source = BeatGridDoc.GridSource.BPM_FALLBACK))!!.confidence < PhraseDerivation.MIN_CONFIDENCE)
    }

    @Test
    fun `codec rejects unordered invalid and stale maps and round trips markers`() {
        val doc = PhraseDerivation.derive(signals(), grid)!!
        assertEquals(doc, PhraseMapDoc.decode(PhraseMapDoc.encode(doc)))
        assertNull(PhraseMapDoc.decode(PhraseMapDoc.encode(doc.copy(boundaries = doc.boundaries.reversed()))))
        val offGrid = doc.copy(boundaries = doc.boundaries.map { it.copy(startFrame = it.startFrame + 1L) })
        val badSpan = doc.copy(boundaries = doc.boundaries.mapIndexed { i, b -> if (i == 1) b.copy(startFrame = b.startFrame + bar) else b })
        assertNull(PhraseMapDoc.decode(PhraseMapDoc.encode(offGrid)))
        assertNull(PhraseMapDoc.decode(PhraseMapDoc.encode(badSpan)))
        assertNull(PhraseMapDoc.decode(PhraseMapDoc.encode(doc), BeatGrid(0L, interval)))
        assertEquals(doc, PhraseMapDoc.decode(PhraseMapDoc.encode(doc), BeatGrid(anchor, interval)))
        assertNull(PhraseMapDoc.decode(PhraseMapDoc.encode(doc.copy(boundaries = listOf(doc.boundaries.first().copy(barCount = 3))))))
        assertNull(PhraseMapDoc.decode(listOf(9, 9)))
        assertNull(PhraseMapDoc.decode(PhraseMapDoc.encode(doc.copy(derivationFingerprint = "phrase/old"))))
        assertNull(PhraseMapDoc.decode("""{"boundaries":[],"confidence":0.0}""".encodeToByteArray().toList()))
        val marker = PhraseMapDoc(emptyList(), 0f)
        assertEquals(marker, PhraseMapDoc.decode(PhraseMapDoc.encode(marker)))
    }
}
