package com.ocbpautomixer.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.ocbpautomixer.core.analysis.BeatGrid
import com.ocbpautomixer.core.audio.DeckTransportState
import com.ocbpautomixer.core.core.BlendTimingMarkers
import com.ocbpautomixer.core.core.Command
import com.ocbpautomixer.core.core.DeckId
import com.ocbpautomixer.core.core.DeckState
import com.ocbpautomixer.core.core.EqBand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Story 5-4 (ACs: beat-grid ticks; mix start + mix end lines; fail-closed; waveform strip on both
 * fold states; semantics/accessibility): unit coverage for the pure fraction-map helpers that drive
 * the waveform strip ([beatGridTickFractions], [mixStartFraction], [mixEndFraction]) plus Compose
 * harness coverage proving the strip actually renders through the public [DeckColumn] surface and
 * reaches ALL three [MixerScreen] call sites (unfolded deck 1 + deck 2, folded single deck).
 *
 * The non-identity-tempo cases pin the single-lane discipline the Dev Notes require: ticks map
 * `startFrame`/`intervalFrames` through `BarPhaseMath`'s AUDIBLE space (exactly as
 * `TransitionPlanner.previewMixStartFrame` converts) and round-trip back onto the SOURCE-frame
 * axis, so the strips agree with the engine's musical positions — never a raw un-stretched grid.
 */
class WaveformMixMarkersTest {

    @get:Rule
    val rule = createComposeRule()

    // The pinned fixtures mirror BeatGridTest's conventions: 128 BPM on the 48 kHz anchor =>
    // intervalFrames = 22_500 (0.469 s/beat) and 4-beat bars of 90_000 frames.
    private val sampleHeadGrid = BeatGrid(startFrame = 0L, intervalFrames = 22_500L)
    private val anchoredGrid = BeatGrid(startFrame = 96_000L, intervalFrames = 22_500L)
    private val emptyGrid = BeatGrid(startFrame = 0L, intervalFrames = 0L)

    // --- beatGridTickFractions: identity tempo ------------------------------------------------

    @Test
    fun `grid ticks at identity tempo map every beat of totalFrames from the sample head`() {
        val ticks = beatGridTickFractions(grid = sampleHeadGrid, tempo = 1f, totalFrames = 450_000L)
        assertEquals("20 beats of 22_500 fit into 450_000 source frames", 20, ticks.size)
        assertEquals(0f, ticks.first(), 0.0001f)
        assertEquals(0.05f, ticks[1], 0.0001f)
        assertEquals(0.95f, ticks.last(), 0.0001f)
        assertTrue("ticks are strictly increasing along the track", ticks.zipWithNext().all { (a, b) -> a < b })
    }

    @Test
    fun `grid ticks at identity tempo include the phase anchor`() {
        val ticks = beatGridTickFractions(grid = anchoredGrid, tempo = 1f, totalFrames = 450_000L)
        assertEquals(16, ticks.size)
        assertEquals(96_000f / 450_000f, ticks.first(), 0.0001f)
        assertEquals(118_500f / 450_000f, ticks[1], 0.0001f)
        assertEquals(433_500f / 450_000f, ticks.last(), 0.0001f)
    }

    // --- beatGridTickFractions: non-identity tempo (single-lane, AUDIBLE-scaling round-trip) ---

    @Test
    fun `grid ticks at a non-identity tempo scale through the audible lane`() {
        // 1.07 committed tempo: effective beat interval = round(22_500/1.07) = 21_028 audible
        // frames; total audible = round(450_000/1.07) = 420_561; 21 beats fit (index 0..20). A raw
        // un-stretched grid would yield 20 ticks ending at exactly 1.0 - the tempo-lane mapping
        // yields 21 ticks with the last strictly before the track end (round-trip source 449_999).
        val ticks = beatGridTickFractions(grid = sampleHeadGrid, tempo = 1.07f, totalFrames = 450_000L)
        assertEquals(21, ticks.size)
        assertEquals(0f, ticks.first(), 0.0001f)
        assertEquals(22_500f / 450_000f, ticks[1], 0.0001f)
        assertTrue("the last beat must land before the track end, not on it", ticks.last() < 1f)
        assertTrue(ticks.last() > 0.99f)
    }

    @Test
    fun `grid ticks scale the phase anchor at a non-identity tempo too`() {
        // 1.125 tempo: audible anchor = round(96_000/1.125) = 85_333; the round-trip back onto the
        // SOURCE axis recovers the original grid positions, including the 96_000-frame anchor.
        val ticks = beatGridTickFractions(grid = anchoredGrid, tempo = 1.125f, totalFrames = 450_000L)
        assertEquals(16, ticks.size)
        assertEquals(96_000f / 450_000f, ticks.first(), 0.0001f)
        assertEquals(118_500f / 450_000f, ticks[1], 0.0001f)
        assertEquals(433_500f / 450_000f, ticks.last(), 0.0001f)
    }

    // --- beatGridTickFractions: degenerate cases fail closed -------------------------------

    @Test
    fun `grid ticks fail closed - null grid`() {
        val ticks = beatGridTickFractions(grid = null, tempo = 1f, totalFrames = 450_000L)
        assertTrue("a null grid must yield no ticks, never a guess", ticks.isEmpty())
    }

    @Test
    fun `grid ticks fail closed - empty grid`() {
        assertTrue(beatGridTickFractions(emptyGrid, 1f, 450_000L).isEmpty())
        val intervalOnly = BeatGrid(startFrame = 96_000L, intervalFrames = 0L)
        assertTrue(beatGridTickFractions(intervalOnly, 1f, 450_000L).isEmpty())
    }

    @Test
    fun `grid ticks fail closed - unknown or non-positive duration`() {
        assertTrue(beatGridTickFractions(sampleHeadGrid, 1f, 0L).isEmpty())
        assertTrue(beatGridTickFractions(sampleHeadGrid, 1f, -1L).isEmpty())
    }

    @Test
    fun `grid ticks fail closed - degenerate tempo`() {
        assertTrue(beatGridTickFractions(sampleHeadGrid, 0f, 450_000L).isEmpty())
        assertTrue(beatGridTickFractions(sampleHeadGrid, -1f, 450_000L).isEmpty())
        assertTrue(beatGridTickFractions(sampleHeadGrid, Float.NaN, 450_000L).isEmpty())
    }

    @Test
    fun `grid ticks fail closed - anchor at or past the track end`() {
        assertTrue(beatGridTickFractions(anchoredGrid, 1f, 96_000L).isEmpty())
    }

    // --- mixStartFraction -------------------------------------------------------------------

    @Test
    fun `mix start fraction is the engine's predicted transition start`() {
        // 7_200_000 source frames = 80 bars of 90_000. The Story 3.8 latest-viable search picks
        // the latest bar boundary whose full 16-bar window (1_440_000) completes before the coda:
        // 5_760_000 = bar 64, leaving exactly a 16-bar window to the track end => 80% of the way in.
        assertEquals(
            0.8f,
            mixStartFraction(grid = sampleHeadGrid, tempo = 1f, totalFrames = 7_200_000L, mixWindowBars = 16)!!,
            0.0001f,
        )
    }

    @Test
    fun `mix start fraction follows the live mix window`() {
        // Half the window => the latest viable start moves later (Story 3.8) — a larger window
        // must land strictly before a smaller one for the same grid/duration.
        val bars16 = mixStartFraction(sampleHeadGrid, 1f, 7_200_000L, 16)!!
        val bars32 = mixStartFraction(sampleHeadGrid, 1f, 7_200_000L, 32)!!
        assertTrue("a shorter window may start earlier than a longer one", bars32 < bars16)
    }

    @Test
    fun `mix start fraction fails closed - absence of data`() {
        assertNull(mixStartFraction(grid = null, tempo = 1f, totalFrames = 7_200_000L, mixWindowBars = 16))
        assertNull(mixStartFraction(sampleHeadGrid, 1f, -1L, 16))
        assertNull(mixStartFraction(sampleHeadGrid, 1f, 0L, 16))
        assertNull(mixStartFraction(sampleHeadGrid, 0f, 7_200_000L, 16))
        assertNull(mixStartFraction(sampleHeadGrid, Float.NaN, 7_200_000L, 16))
        assertNull(mixStartFraction(sampleHeadGrid, 1f, 7_200_000L, 0))
    }

    // --- mixEndFraction ---------------------------------------------------------------------

    @Test
    fun `mix end fraction is the track end`() {
        assertEquals(1f, mixEndFraction(7_200_000L))
        assertNull(mixEndFraction(0L))
        assertNull(mixEndFraction(-1L))
    }

    // --- DeckColumn surface rendering (waveform strip) --------------------------------------

    private fun gridDeck(id: DeckId) = DeckState(
        id = id,
        tempo = 1f,
        totalFrames = 7_200_000L,
        bpm = 128f,
        beatGrid = sampleHeadGrid,
    )

    // Story 5.11: a loaded, FULLY ANALYZED, playing deck — the one state where the per-deck
    // transport controls are enabled (AC-1): `nowPlayingTrackId` non-null + resolved `bpm`/`beatGrid`
    // present (the Story 5.11 review patch P-11 gate — analysis landed, not merely "not in flight").
    private fun loadedPlayingDeck(id: DeckId) = DeckState(
        id = id,
        transportState = DeckTransportState.PLAYING,
        tempo = 1f,
        totalFrames = 7_200_000L,
        bpm = 128f,
        beatGrid = sampleHeadGrid,
        nowPlayingTrackId = 7L,
    )

    private val waveform = listOf(0.5f, 1f, 0.25f, 0.75f, 0.1f)

    @Test
    fun `deck column renders the waveform strip with grid ticks and mix markers`() {
        rule.setContent {
            Box(Modifier.width(300.dp).height(720.dp)) {
                DeckColumn(
                    deckId = DeckId.DECK_1,
                    state = gridDeck(DeckId.DECK_1),
                    isLive = true,
                    onLoad = {},
                    onEqChanged = { _, _ -> },
                    onGainChanged = {},
                    onTempoChanged = {},
                    onSpeedBump = {},
                    onJogNudge = {},
                    onSeekRequested = {},
                    mixWindowBars = 16,
                    waveform = waveform,
                )
            }
        }
        rule.onNodeWithContentDescription("Waveform, beat grid visible, predicted mix markers shown (estimate)").assertExists()
        rule.onNodeWithContentDescription("Track progress, 0:00 of 2:30").assertExists()
    }

    @Test
    fun `deck column shows no beat grid and no markers when the grid has not resolved`() {
        rule.setContent {
            Box(Modifier.width(300.dp).height(720.dp)) {
                DeckColumn(
                    deckId = DeckId.DECK_1,
                    state = DeckState(id = DeckId.DECK_1, tempo = 1f, totalFrames = 7_200_000L),
                    isLive = true,
                    onLoad = {},
                    onEqChanged = { _, _ -> },
                    onGainChanged = {},
                    onTempoChanged = {},
                    onSpeedBump = {},
                    onJogNudge = {},
                    onSeekRequested = {},
                    mixWindowBars = 16,
                    waveform = waveform,
                )
            }
        }
        rule.onNodeWithContentDescription("Waveform, no beat grid, no mix markers").assertExists()
    }

    @Test
    fun `deck column renders no strip before analysis has landed`() {
        rule.setContent {
            Box(Modifier.width(300.dp).height(720.dp)) {
                DeckColumn(
                    deckId = DeckId.DECK_1,
                    state = gridDeck(DeckId.DECK_1),
                    isLive = true,
                    onLoad = {},
                    onEqChanged = { _, _ -> },
                    onGainChanged = {},
                    onTempoChanged = {},
                    onSpeedBump = {},
                    onJogNudge = {},
                    onSeekRequested = {},
                    mixWindowBars = 16,
                )
            }
        }
        rule.onAllNodesWithContentDescription("Waveform, beat grid visible, predicted mix markers shown (estimate)").assertCountEquals(0)
        rule.onAllNodesWithContentDescription("Waveform, no beat grid, no mix markers").assertCountEquals(0)
    }

    // --- MixerScreen call-site parity (both fold states) --------------------------------------

    @Composable
    private fun RenderMixer(
        viewState: MixerViewState,
        deck1: DeckState,
        deck2: DeckState,
        deck1Waveform: List<Float>?,
        deck2Waveform: List<Float>?,
        // Story 5.11 (control-mode gate): defaults TRUE so this existing harness keeps rendering
        // the shared transport its earlier tests assert ("Play" etc). Gating tests pass false.
        autoDjEngaged: Boolean = true,
        // Story 7.5 (AC-4): committed marker projection params threaded like the waveforms.
        deck1BlendMarkers: BlendTimingMarkers? = null,
        deck2BlendMarkers: BlendTimingMarkers? = null,
    ) {
        MixerScreen(
            viewState = viewState,
            viewStateSelectable = false,
            onViewStateSelect = {},
            deck1 = deck1,
            deck2 = deck2,
            sharedTransportTargetDeckId = null,
            onSelectTransportDeck1 = {},
            onSelectTransportDeck2 = {},
            onSyncToPlayingDeck1 = {},
            onSyncToPlayingDeck2 = {},
            onLoadDeck1 = {},
            onPlayPauseDeck1 = {},
            onStopDeck1 = {},
            onEqChangedDeck1 = { _, _ -> },
            onGainChangedDeck1 = {},
            onTempoChangedDeck1 = {},
            onSpeedBumpDeck1 = {},
            onJogNudgeDeck1 = {},
            onSeekRequestedDeck1 = {},
            onLoadDeck2 = {},
            onEqChangedDeck2 = { _, _ -> },
            onGainChangedDeck2 = {},
            onTempoChangedDeck2 = {},
            onSpeedBumpDeck2 = {},
            onJogNudgeDeck2 = {},
            onSeekRequestedDeck2 = {},
            masterVolume = 1f,
            onMasterVolumeChanged = {},
            crossfader = 0.5f,
            onCrossfaderChanged = {},
            mixWindowBars = 16,
            onMixWindowChanged = {},
            sharedTransportState = null,
            onSharedPlayPause = {},
            onSharedStop = {},
            onSkip = {},
            libraryScanning = false,
            libraryScanProcessed = 0,
            libraryScanTotal = 0,
            onScanLibrary = {},
            onResetDecks = {},
            deck1Waveform = deck1Waveform,
            deck2Waveform = deck2Waveform,
            deck1BlendMarkers = deck1BlendMarkers,
            deck2BlendMarkers = deck2BlendMarkers,
            autoDjEngaged = autoDjEngaged,
        )
    }

    @Test
    fun `unfolded view renders the waveform strip on both decks`() {
        rule.setContent {
            RenderMixer(
                viewState = MixerViewState.UNFOLDED,
                deck1 = gridDeck(DeckId.DECK_1),
                deck2 = gridDeck(DeckId.DECK_2),
                deck1Waveform = waveform,
                deck2Waveform = waveform,
            )
        }
        rule.onAllNodesWithContentDescription("Waveform, beat grid visible, predicted mix markers shown (estimate)").assertCountEquals(2)
    }

    @Test
    fun `folded view renders the waveform strip on its single deck`() {
        rule.setContent {
            RenderMixer(
                viewState = MixerViewState.FOLDED,
                deck1 = gridDeck(DeckId.DECK_1),
                deck2 = gridDeck(DeckId.DECK_2),
                deck1Waveform = waveform,
                deck2Waveform = waveform,
            )
        }
        rule.onAllNodesWithContentDescription("Waveform, beat grid visible, predicted mix markers shown (estimate)").assertCountEquals(1)
    }

    // --- Story 7.5 (AC-4): committed markers vs estimate previews ------------------------------

    // The committed projection carries the ACTUAL source-frame S/A/E of the blend (Story 7.5's
    // controller data): S at 10% of the track, A at 20%, E at 80% (nowhere near the preview's own
    // 80%/EOF geometry, and distinctively not EOF despite the legacy preview always ending there).
    private fun committedMarkers(trackId: Long = 7L, deckId: DeckId = DeckId.DECK_1) = BlendTimingMarkers(
        deckId = deckId,
        trackId = trackId,
        programRevision = 1L,
        sourceGeneration = 0L,
        startSourceFrame = 720_000L,
        alignmentSourceFrame = 1_440_000L,
        endSourceFrame = 5_760_000L,
    )

    @Test
    fun `a current committed projection overrides the preview and labels itself committed`() {
        rule.setContent {
            Box(Modifier.width(300.dp).height(720.dp)) {
                DeckColumn(
                    deckId = DeckId.DECK_1,
                    state = loadedPlayingDeck(DeckId.DECK_1),
                    isLive = true,
                    onLoad = {},
                    onEqChanged = { _, _ -> },
                    onGainChanged = {},
                    onTempoChanged = {},
                    onSpeedBump = {},
                    onJogNudge = {},
                    onSeekRequested = {},
                    mixWindowBars = 16,
                    waveform = waveform,
                    blendMarkers = committedMarkers(),
                )
            }
        }
        // The estimate wording must NEVER appear alongside a current committed projection, and the
        // distinct alignment point must be named.
        rule.onNodeWithContentDescription("Waveform, beat grid visible, committed mix window shown with alignment point")
            .assertExists()
        rule.onAllNodesWithContentDescription("Waveform, beat grid visible, predicted mix markers shown (estimate)")
            .assertCountEquals(0)
    }

    @Test
    fun `a stale projection for another track falls back to the visibly labeled estimate`() {
        rule.setContent {
            Box(Modifier.width(300.dp).height(720.dp)) {
                DeckColumn(
                    deckId = DeckId.DECK_1,
                    state = loadedPlayingDeck(DeckId.DECK_1),
                    isLive = true,
                    onLoad = {},
                    onEqChanged = { _, _ -> },
                    onGainChanged = {},
                    onTempoChanged = {},
                    onSpeedBump = {},
                    onJogNudge = {},
                    onSeekRequested = {},
                    mixWindowBars = 16,
                    waveform = waveform,
                    blendMarkers = committedMarkers(trackId = 99L), // mismatched track = stale
                )
            }
        }
        rule.onNodeWithContentDescription("Waveform, beat grid visible, predicted mix markers shown (estimate)")
            .assertExists()
        rule.onAllNodesWithContentDescription("committed mix window shown", substring = true).assertCountEquals(0)
    }

    @Test
    fun `committed markers draw on a deck whose grid has not resolved (no preview existed there)`() {
        // A projection can arrive before the grid fast-path resolves; the committed window is
        // controller data, NOT the preview - it draws even though mixStartFraction would fail closed.
        val stateWithNoGrid = DeckState(
            id = DeckId.DECK_1,
            transportState = DeckTransportState.PLAYING,
            tempo = 1f,
            totalFrames = 7_200_000L,
            nowPlayingTrackId = 7L,
        )
        rule.setContent {
            Box(Modifier.width(300.dp).height(720.dp)) {
                DeckColumn(
                    deckId = DeckId.DECK_1,
                    state = stateWithNoGrid,
                    isLive = true,
                    onLoad = {},
                    onEqChanged = { _, _ -> },
                    onGainChanged = {},
                    onTempoChanged = {},
                    onSpeedBump = {},
                    onJogNudge = {},
                    onSeekRequested = {},
                    mixWindowBars = 16,
                    waveform = waveform,
                    blendMarkers = committedMarkers(),
                )
            }
        }
        rule.onNodeWithContentDescription("Waveform, no beat grid, committed mix window shown with alignment point")
            .assertExists()
    }

    @Test
    fun `an outgoing-deck projection with no alignment point labels itself committed without one`() {
        rule.setContent {
            Box(Modifier.width(300.dp).height(720.dp)) {
                DeckColumn(
                    deckId = DeckId.DECK_2,
                    state = loadedPlayingDeck(DeckId.DECK_2),
                    isLive = true,
                    onLoad = {},
                    onEqChanged = { _, _ -> },
                    onGainChanged = {},
                    onTempoChanged = {},
                    onSpeedBump = {},
                    onJogNudge = {},
                    onSeekRequested = {},
                    mixWindowBars = 16,
                    waveform = waveform,
                    blendMarkers = committedMarkers(deckId = DeckId.DECK_2).copy(alignmentSourceFrame = null),
                )
            }
        }
        rule.onNodeWithContentDescription("Waveform, beat grid visible, committed mix window shown")
            .assertExists()
    }

    @Test
    fun `unfolded view renders committed projections on both decks`() {
        rule.setContent {
            RenderMixer(
                viewState = MixerViewState.UNFOLDED,
                deck1 = loadedPlayingDeck(DeckId.DECK_1),
                deck2 = loadedPlayingDeck(DeckId.DECK_2),
                deck1Waveform = waveform,
                deck2Waveform = waveform,
                deck1BlendMarkers = committedMarkers(deckId = DeckId.DECK_1),
                deck2BlendMarkers = committedMarkers(deckId = DeckId.DECK_2).copy(alignmentSourceFrame = null),
            )
        }
        rule.onNodeWithContentDescription("Waveform, beat grid visible, committed mix window shown with alignment point")
            .assertExists()
        rule.onNodeWithContentDescription("Waveform, beat grid visible, committed mix window shown")
            .assertExists()
    }

    @Test
    fun `folded view renders the committed projection on its single deck`() {
        rule.setContent {
            RenderMixer(
                viewState = MixerViewState.FOLDED,
                deck1 = loadedPlayingDeck(DeckId.DECK_1),
                deck2 = loadedPlayingDeck(DeckId.DECK_2),
                deck1Waveform = waveform,
                deck2Waveform = waveform,
                deck1BlendMarkers = committedMarkers(deckId = DeckId.DECK_1),
                deck2BlendMarkers = null,
            )
        }
        rule.onNodeWithContentDescription("Waveform, beat grid visible, committed mix window shown with alignment point")
            .assertExists()
    }

    // --- Story 5-7 crossfader layout (AC-4, AC-5) --------------------------------------------
    //
    // These live HERE, in the class that already owns the only MixerScreen harness, because that is
    // exactly the harness Story 5-7's record claimed did not exist. Measuring the real laid-out
    // node is what makes these non-tautological: they compare two independently-laid-out nodes
    // (the crossfader and the transport row) and the label's own position, so they fail if
    // `fillMaxWidth()`, `CenterHorizontally`, or the `weight(1f)` wrapper is dropped.

    @Test
    fun `unfolded crossfader stretches to fill the bottom-left region`() {
        rule.setContent {
            Box(Modifier.width(600.dp).height(800.dp)) {
                RenderMixer(
                    viewState = MixerViewState.UNFOLDED,
                    deck1 = gridDeck(DeckId.DECK_1),
                    deck2 = gridDeck(DeckId.DECK_2),
                    deck1Waveform = waveform,
                    deck2Waveform = waveform,
                )
            }
        }
        val xf = rule.onNodeWithContentDescription("Crossfader, 50 percent").fetchSemanticsNode().boundsInRoot
        val play = rule.onNodeWithContentDescription("Play").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "AC-4: the unfolded crossfader must fill its region, not sit at the old 160dp " +
                "(was ${xf.width}px, transport play button is ${play.width}px)",
            xf.width > play.width,
        )
    }

    @Test
    fun `the crossfader label is centred under the stretched unfolded crossfader`() {
        var density = 0f
        rule.setContent {
            density = LocalDensity.current.density
            Box(Modifier.width(600.dp).height(800.dp)) {
                RenderMixer(
                    viewState = MixerViewState.UNFOLDED,
                    deck1 = gridDeck(DeckId.DECK_1),
                    deck2 = gridDeck(DeckId.DECK_2),
                    deck1Waveform = waveform,
                    deck2Waveform = waveform,
                )
            }
        }
        val xf = rule.onNodeWithContentDescription("Crossfader, 50 percent").fetchSemanticsNode().boundsInRoot
        val label = rule.onNodeWithText("--||--").fetchSemanticsNode().boundsInRoot
        val xfCentre = (xf.left + xf.right) / 2f
        val labelCentre = (label.left + label.right) / 2f
        assertEquals(
            "AC-5: the '--||--' label must be horizontally centred under the stretched fader",
            xfCentre,
            labelCentre,
            1f * density,
        )
    }

    // --- Story 5.11 control-mode gate + per-deck START/STOP + CUE ---------------------------------

    @Test
    fun `unfolded auto DJ engaged shows the shared transport and hides the per-deck groups`() {
        rule.setContent {
            Box(Modifier.width(600.dp).height(800.dp)) {
                RenderMixer(
                    viewState = MixerViewState.UNFOLDED,
                    deck1 = gridDeck(DeckId.DECK_1),
                    deck2 = gridDeck(DeckId.DECK_2),
                    deck1Waveform = waveform,
                    deck2Waveform = waveform,
                    autoDjEngaged = true,
                )
            }
        }
        rule.onNodeWithContentDescription("Play").assertExists()
        rule.onNodeWithContentDescription("Mix window, 16, selected").assertExists()
        rule.onAllNodesWithContentDescription("Start Deck 1").assertCountEquals(0)
        rule.onAllNodesWithContentDescription("Start Deck 2").assertCountEquals(0)
        rule.onAllNodesWithContentDescription("Deck 1 cue, no track loaded").assertCountEquals(0)
        rule.onAllNodesWithContentDescription("Deck 2 cue, no track loaded").assertCountEquals(0)
    }

    @Test
    fun `unfolded auto DJ disengaged hides the shared transport and shows the per-deck groups`() {
        rule.setContent {
            Box(Modifier.width(600.dp).height(800.dp)) {
                RenderMixer(
                    viewState = MixerViewState.UNFOLDED,
                    deck1 = gridDeck(DeckId.DECK_1),
                    deck2 = gridDeck(DeckId.DECK_2),
                    deck1Waveform = waveform,
                    deck2Waveform = waveform,
                    autoDjEngaged = false,
                )
            }
        }
        // D3/D4: mutually exclusive — shared transport + bar chips hidden, per-deck groups shown.
        rule.onAllNodesWithContentDescription("Play").assertCountEquals(0)
        rule.onAllNodesWithContentDescription("Mix window, 16, selected").assertCountEquals(0)
        // gridDeck carries no nowPlayingTrackId -> AC-1 visible-but-disabled, reason carried in the
        // label (P-9: disabled START/STOP copy includes the reason).
        rule.onNodeWithContentDescription("Start Deck 1, no track loaded").assertExists()
        rule.onNodeWithContentDescription("Start Deck 2, no track loaded").assertExists()
        rule.onNodeWithContentDescription("Deck 1 cue, no track loaded").assertExists()
        rule.onNodeWithContentDescription("Deck 2 cue, no track loaded").assertExists()
    }

    @Test
    fun `a loaded playing deck enables the per-deck start-stop and cue controls`() {
        rule.setContent {
            Box(Modifier.width(300.dp).height(720.dp)) {
                DeckColumn(
                    deckId = DeckId.DECK_1,
                    state = loadedPlayingDeck(DeckId.DECK_1),
                    isLive = true,
                    onLoad = {},
                    onEqChanged = { _, _ -> },
                    onGainChanged = {},
                    onTempoChanged = {},
                    onSpeedBump = {},
                    onJogNudge = {},
                    onSeekRequested = {},
                    mixWindowBars = 16,
                )
            }
        }
        // Loaded + analyzed + PLAYING: the toggle reads "Stop", and CUE carries the enabled label.
        rule.onNodeWithContentDescription("Stop Deck 1").assertExists()
        rule.onNodeWithContentDescription("Deck 1 cue, press and hold to play from cue point").assertExists()
    }

    @Test
    fun `a deck whose analysis is still in flight keeps per-deck controls visible but disabled`() {
        rule.setContent {
            Box(Modifier.width(300.dp).height(720.dp)) {
                DeckColumn(
                    deckId = DeckId.DECK_1,
                    state = DeckState(
                        id = DeckId.DECK_1,
                        totalFrames = 7_200_000L,
                        nowPlayingTrackId = 7L,
                        statusMessage = Command.ANALYZING_MESSAGE,
                    ),
                    isLive = true,
                    onLoad = {},
                    onEqChanged = { _, _ -> },
                    onGainChanged = {},
                    onTempoChanged = {},
                    onSpeedBump = {},
                    onJogNudge = {},
                    onSeekRequested = {},
                    mixWindowBars = 16,
                )
            }
        }
        // AC-1 visible-but-disabled: loaded but the analysis has NOT landed yet (no resolved
        // bpm/beatGrid — P-11 gate) -> group stays on screen, taps inert, and both TalkBack labels
        // carry the reason ("still detecting tempo", P-9/P-10).
        rule.onNodeWithContentDescription("Start Deck 1, still detecting tempo").assertExists()
        rule.onNodeWithContentDescription("Deck 1 cue, still detecting tempo").assertExists()
    }

    @Test
    fun `folded view honours the control-mode gate`() {
        rule.setContent {
            RenderMixer(
                viewState = MixerViewState.FOLDED,
                deck1 = gridDeck(DeckId.DECK_1),
                deck2 = gridDeck(DeckId.DECK_2),
                deck1Waveform = waveform,
                deck2Waveform = waveform,
                autoDjEngaged = true,
            )
        }
        // Engaged: folded keeps ONLY the shared Deck 1 transport; no per-deck group.
        rule.onNodeWithContentDescription("Play").assertExists()
        rule.onAllNodesWithContentDescription("Start Deck 1").assertCountEquals(0)
        rule.setContent {
            RenderMixer(
                viewState = MixerViewState.FOLDED,
                deck1 = gridDeck(DeckId.DECK_1),
                deck2 = gridDeck(DeckId.DECK_2),
                deck1Waveform = waveform,
                deck2Waveform = waveform,
                autoDjEngaged = false,
            )
        }
        // Disengaged: folded swaps to the per-deck START/STOP + CUE group on Deck 1.
        rule.onAllNodesWithContentDescription("Play").assertCountEquals(0)
        rule.onNodeWithContentDescription("Start Deck 1, no track loaded").assertExists()
        rule.onNodeWithContentDescription("Deck 1 cue, no track loaded").assertExists()
    }

    @Test
    fun `loaded before analysis resolution keeps per-deck controls disabled (P-11 pre-window)`() {
        rule.setContent {
            Box(Modifier.width(300.dp).height(720.dp)) {
                DeckColumn(
                    deckId = DeckId.DECK_1,
                    state = DeckState(
                        id = DeckId.DECK_1,
                        totalFrames = 7_200_000L,
                        nowPlayingTrackId = 7L,
                        // statusMessage is "" in the window right after DeckTrackLoaded and before
                        // the engine publishes the in-flight marker — the old
                        // statusMessage != ANALYZING_MESSAGE gate mis-enabled controls here (P-11);
                        // the bpm/beatGrid-presence gate stays correctly disabled.
                    ),
                    isLive = true,
                    onLoad = {},
                    onEqChanged = { _, _ -> },
                    onGainChanged = {},
                    onTempoChanged = {},
                    onSpeedBump = {},
                    onJogNudge = {},
                    onSeekRequested = {},
                    mixWindowBars = 16,
                )
            }
        }
        rule.onNodeWithContentDescription("Start Deck 1, still detecting tempo").assertExists()
        rule.onNodeWithContentDescription("Deck 1 cue, still detecting tempo").assertExists()
    }

    @Test
    fun `a deck whose detection failed keeps per-deck controls disabled (P-11 failure window)`() {
        rule.setContent {
            Box(Modifier.width(300.dp).height(720.dp)) {
                DeckColumn(
                    deckId = DeckId.DECK_1,
                    state = DeckState(
                        id = DeckId.DECK_1,
                        totalFrames = 7_200_000L,
                        nowPlayingTrackId = 7L,
                        statusMessage = Command.ANALYSIS_FAILED_MESSAGE,
                    ),
                    isLive = true,
                    onLoad = {},
                    onEqChanged = { _, _ -> },
                    onGainChanged = {},
                    onTempoChanged = {},
                    onSpeedBump = {},
                    onJogNudge = {},
                    onSeekRequested = {},
                    mixWindowBars = 16,
                )
            }
        }
        // Analysis FAILED != analysis landed: AC-1's gate stays closed, and the TalkBack reason
        // says so (P-10 copy) rather than pretending detection is still in flight.
        rule.onNodeWithContentDescription("Start Deck 1, detection failed").assertExists()
        rule.onNodeWithContentDescription("Deck 1 cue, detection failed").assertExists()
    }

    @Test
    fun `per-deck START-STOP and CUE fire their callbacks on interaction (AC-6, review P-8)`() {
        var startStopCalls = 0
        var cuePressedCalls = 0
        var cueReleasedCalls = 0
        rule.setContent {
            Box(Modifier.width(300.dp).height(720.dp)) {
                DeckColumn(
                    deckId = DeckId.DECK_1,
                    state = loadedPlayingDeck(DeckId.DECK_1),
                    isLive = true,
                    autoDjEngaged = false,
                    onLoad = {},
                    onEqChanged = { _, _ -> },
                    onGainChanged = {},
                    onTempoChanged = {},
                    onSpeedBump = {},
                    onJogNudge = {},
                    onSeekRequested = {},
                    onStartStop = { startStopCalls++ },
                    onCuePressed = { cuePressedCalls++ },
                    onCueReleased = { cueReleasedCalls++ },
                    mixWindowBars = 16,
                )
            }
        }
        // AC-6: presence/absence assertions prove the gating; these invoke the controls and prove
        // the callbacks fire. TransportButton is pointer-driven (like every per-deck control), so
        // a real synthesized touch (performTouchInput) is the honest interaction — not a semantics
        // activate.
        rule.onNodeWithContentDescription("Stop Deck 1").performTouchInput { click() }
        assertEquals("tapping START/STOP must invoke onStartStop", 1, startStopCalls)

        // CUE is press-and-hold: one injected tap = full press+release cycle = onCuePressed then
        // onCueReleased (the controller nets press+release to cue-point-paused, AC-6).
        rule.onNodeWithContentDescription("Deck 1 cue, press and hold to play from cue point").performTouchInput { click() }
        assertEquals("tapping CUE must invoke onCuePressed", 1, cuePressedCalls)
        assertEquals("releasing CUE must invoke onCueReleased (P-1: release always follows press)", 1, cueReleasedCalls)
    }
}