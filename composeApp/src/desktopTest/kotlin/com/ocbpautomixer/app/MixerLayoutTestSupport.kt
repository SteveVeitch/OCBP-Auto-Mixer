package com.ocbpautomixer.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.testTag
import com.ocbpautomixer.app.ui.UiColors
import com.ocbpautomixer.app.ui.UiTheme
import com.ocbpautomixer.core.analysis.BeatGrid
import com.ocbpautomixer.core.audio.DeckTransportState
import com.ocbpautomixer.core.core.DeckId
import com.ocbpautomixer.core.core.DeckState
import com.ocbpautomixer.core.core.EqBand
import com.ocbpautomixer.core.core.EqState
import java.io.File
import javax.imageio.ImageIO

/** Shared fake-state fixture only: never constructs App, a controller, or any playback port. */
@Composable
internal fun MixerFixture(
    fixture: ViewportFixture,
    first: DeckState = mixerFixtureDeck(DeckId.DECK_1),
    second: DeckState = mixerFixtureDeck(DeckId.DECK_2),
    bins: List<Float>? = mixerFixtureWaveform,
    events: MixerFixtureEvents = MixerFixtureEvents(),
    auto: Boolean = fixture.auto,
    master: Float = 0.8f,
    xf: Float = 0.5f,
    onCapColor: (Color) -> Unit = {},
) {
    UiTheme {
        onCapColor(UiColors.ControlCap)
        Box(Modifier.fillMaxSize().testTag("viewport")) {
            MixerScreen(
                viewState = fixture.viewState,
                viewStateSelectable = fixture.selector,
                onViewStateSelect = { events.views += it },
                deck1 = first,
                deck2 = second,
                sharedTransportTargetDeckId = DeckId.DECK_1,
                onSelectTransportDeck1 = { events.selected += DeckId.DECK_1 },
                onSelectTransportDeck2 = { events.selected += DeckId.DECK_2 },
                onSyncToPlayingDeck1 = { events.synced += DeckId.DECK_1 },
                onSyncToPlayingDeck2 = { events.synced += DeckId.DECK_2 },
                onLoadDeck1 = { events.loaded += DeckId.DECK_1 },
                onPlayPauseDeck1 = { events.directPlay++ },
                onStopDeck1 = { events.directStop++ },
                onEqChangedDeck1 = { band, value -> events.eq += Triple(DeckId.DECK_1, band, value) },
                onGainChangedDeck1 = { events.gains += DeckId.DECK_1 to it },
                onTempoChangedDeck1 = { events.tempo(DeckId.DECK_1, it) },
                onSpeedBumpDeck1 = { events.bump(DeckId.DECK_1, it) },
                onJogNudgeDeck1 = { events.jogs += DeckId.DECK_1 to it },
                onSeekRequestedDeck1 = { events.seek(DeckId.DECK_1, it) },
                onLoadDeck2 = { events.loaded += DeckId.DECK_2 },
                onEqChangedDeck2 = { band, value -> events.eq += Triple(DeckId.DECK_2, band, value) },
                onGainChangedDeck2 = { events.gains += DeckId.DECK_2 to it },
                onTempoChangedDeck2 = { events.tempo(DeckId.DECK_2, it) },
                onSpeedBumpDeck2 = { events.bump(DeckId.DECK_2, it) },
                onJogNudgeDeck2 = { events.jogs += DeckId.DECK_2 to it },
                onSeekRequestedDeck2 = { events.seek(DeckId.DECK_2, it) },
                masterVolume = master,
                onMasterVolumeChanged = { events.masters += it },
                crossfader = xf,
                onCrossfaderChanged = { events.crossfaders += it },
                mixWindowBars = 16,
                onMixWindowChanged = {},
                sharedTransportState = first,
                onSharedPlayPause = { events.sharedPlay++ },
                onSharedStop = { events.sharedStop++ },
                onSkip = { events.skips++ },
                libraryScanning = false,
                libraryScanProcessed = 0,
                libraryScanTotal = 0,
                onScanLibrary = {},
                onResetDecks = {},
                autoDjEngaged = auto,
                onToggleAutoDj = { events.toggle() },
                onStartStopDeck1 = { events.started += DeckId.DECK_1 },
                onStartStopDeck2 = { events.started += DeckId.DECK_2 },
                onCuePressedDeck1 = { events.cueDown(DeckId.DECK_1) },
                onCueReleasedDeck1 = { events.cueUp(DeckId.DECK_1) },
                onCuePressedDeck2 = { events.cueDown(DeckId.DECK_2) },
                onCueReleasedDeck2 = { events.cueUp(DeckId.DECK_2) },
                deck1Waveform = bins,
                deck2Waveform = bins,
            )
        }
    }
}

internal val mixerFixtureWaveform = List(160) { (it % 13 + 1) / 13f }

internal fun mixerFixtureDeck(id: DeckId) = DeckState(
    id = id,
    nowPlayingTrackId = if (id == DeckId.DECK_1) 101L else 102L,
    nowPlayingTitle = "An intentionally very long loaded title that must ellipsize instead of squeezing mixer controls on the Fold7",
    nowPlayingArtist = "An equally long artist and collaboration credit that must stay on its own single metadata line",
    transportState = if (id == DeckId.DECK_1) DeckTransportState.PLAYING else DeckTransportState.PAUSED,
    bpm = 160f,
    beatGrid = BeatGrid(startFrame = 96_000L, intervalFrames = 18_000L),
    tempo = if (id == DeckId.DECK_1) 1.03f else 0.97f,
    gain = 0.5f,
    eq = EqState(),
    positionFrames = 48_000L * if (id == DeckId.DECK_1) 125L else 37L,
    totalFrames = 48_000L * if (id == DeckId.DECK_1) 463L else 319L,
)

internal class MixerFixtureEvents {
    val views = mutableListOf<MixerViewState>()
    val selected = mutableListOf<DeckId>()
    val synced = mutableListOf<DeckId>()
    val loaded = mutableListOf<DeckId>()
    val eq = mutableListOf<Triple<DeckId, EqBand, Float>>()
    val gains = mutableListOf<Pair<DeckId, Float>>()
    val tempos = mutableListOf<Pair<DeckId, Float>>()
    val bumps = mutableListOf<Pair<DeckId, Float>>()
    val jogs = mutableListOf<Pair<DeckId, Float>>()
    val seeks = mutableListOf<Pair<DeckId, Long>>()
    val started = mutableListOf<DeckId>()
    val cuePressed = mutableListOf<DeckId>()
    val cueReleased = mutableListOf<DeckId>()
    val masters = mutableListOf<Float>()
    val crossfaders = mutableListOf<Float>()
    var directPlay = 0
    var directStop = 0
    var sharedPlay = 0
    var sharedStop = 0
    var skips = 0
    var toggles = 0
    var onTempo: (DeckId, Float) -> Unit = { _, _ -> }
    var onBump: (DeckId, Float) -> Unit = { _, _ -> }
    var onSeek: (DeckId, Long) -> Unit = { _, _ -> }
    var onToggle: () -> Unit = {}
    var onCueDown: (DeckId) -> Unit = {}
    var onCueUp: (DeckId) -> Unit = {}
    fun tempo(id: DeckId, value: Float) { tempos += id to value; onTempo(id, value) }
    fun bump(id: DeckId, delta: Float) { bumps += id to delta; onBump(id, delta) }
    fun seek(id: DeckId, frame: Long) { seeks += id to frame; onSeek(id, frame) }
    fun toggle() { toggles++; onToggle() }
    fun cueDown(id: DeckId) { cuePressed += id; onCueDown(id) }
    fun cueUp(id: DeckId) { cueReleased += id; onCueUp(id) }
}

internal fun mixerProjectRoot(): File =
    generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
        .first { File(it, "AGENTS.md").isFile }

/** Ordinary reruns write ignored build output. Durable exports require an explicit opt-in. */
internal fun mixerCaptureDirectory(root: File, requested: String? =
    System.getProperty("ocbp.mixer.captureDir") ?: System.getenv("OCBP_MIXER_CAPTURE_DIR"),
): File {
    val path = requested?.trim()?.takeIf { it.isNotEmpty() }
        ?: return File(root, "composeApp/build/mixer-layout-evidence")
    val directory = File(path)
    return if (directory.isAbsolute) directory else File(root, path)
}

internal fun writeMixerScreenshot(image: ImageBitmap, name: String): File {
    val directory = mixerCaptureDirectory(mixerProjectRoot())
    directory.mkdirs()
    val output = File(directory, name)
    check(ImageIO.write(image.toAwtImage(), "png", output)) { "Compose screenshot could not be saved: $output" }
    return output
}
