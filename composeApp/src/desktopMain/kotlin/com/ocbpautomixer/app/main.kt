package com.ocbpautomixer.app

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.ocbpautomixer.audio.DesktopAudioEngine
import com.ocbpautomixer.audio.DesktopDecodePort
import com.ocbpautomixer.audio.detect.KotlinDetectionPort
import com.ocbpautomixer.core.analysis.Analyzer
import com.ocbpautomixer.core.analysis.TrackAnalysisResolver
import com.ocbpautomixer.core.audio.Deck
import com.ocbpautomixer.core.core.DeckId
import com.ocbpautomixer.core.core.MixCycleEngine
import com.ocbpautomixer.core.core.MixerController
import com.ocbpautomixer.core.metadata.AnalysisRepository
import com.ocbpautomixer.core.metadata.AudioSource
import com.ocbpautomixer.core.metadata.JvmTagExtractor
import com.ocbpautomixer.core.metadata.JvmTagWriter
import com.ocbpautomixer.core.metadata.LibraryRepository
import com.ocbpautomixer.core.metadata.NoRepeatPoolRepository
import com.ocbpautomixer.core.metadata.PoolStateRepository
import com.ocbpautomixer.core.metadata.db.AppDatabase
import com.ocbpautomixer.core.mixplan.HarmonicBpmPicker
import com.ocbpautomixer.core.mixplan.MixPlanRepository
import com.ocbpautomixer.core.persist.SessionStore
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Story 2.22 (AC-1/AC-6): window-size targets per view state, derived from the ocbp_fold AVD's
// hardware profile (hw.lcd 2076×2152 @ 390dpi for Unfolded; hw.displayRegion.0.1 1080×2364 @
// 390dpi, landscape-swapped per FR-2.1, for Folded). Named constants (not inline literals) so the
// initial WindowState size and the resize map below can never silently disagree if this profile is
// ever recomputed. Story 2.22 second-pass review (patch): previously two independent inline
// literal pairs.
private val UNFOLDED_WINDOW_SIZE = DpSize(852.dp, 883.dp)
private val FOLDED_WINDOW_SIZE = DpSize(970.dp, 443.dp)

/**
 * Story 2.22 second-pass review (patch): the deterministic view-state → target-size mapping,
 * extracted into its own pure function so it's unit-testable with zero Compose harness — a
 * `WindowState`'s actual rendered OS effect can't be asserted from a JVM test, but this mapping
 * itself has no such limitation (matches this project's own "pure function, plain test" pattern,
 * e.g. `DeckColumn.kt`'s `syncBpmText`).
 */
internal fun windowSizeFor(viewState: MixerViewState): DpSize = when (viewState) {
    MixerViewState.UNFOLDED -> UNFOLDED_WINDOW_SIZE
    MixerViewState.FOLDED -> FOLDED_WINDOW_SIZE
}

// Diagnostic sink installed BEFORE the Compose runtime starts, so every stdout/stderr write from
// any thread (the watcher's [DesktopAudioEngine] diag flood, [OCBP-MIX] logObs) lands in
// build/logs/ocbp-diag.log as well as the console. `exitProcess`/crashes aside, the log is
// flushed on each println; a hard kill may lose the last unflushed bytes.
fun main() {
    DiagLogSink.install()
    application {
        // Observation-log marker: proves on launch which build is running AND whether app stdout
        // reaches the console (the transition logs emit on stdout via logObs, same channel).
        println("[OCBP-MIX] OCBP Auto Mixer desktop starting (mix-patterns instrumentation build)")
    // Story 2.22 (AC-1/AC-2/AC-3/AC-6): window opens at the ocbp_fold AVD's unfolded inner-screen
    // proportions (852dp × 883dp, derived from hw.lcd 2076×2152 @ 390dpi); hoisted into a named
    // val so onViewStateChanged (below) can resize the window imperatively per view state.
    val windowState = rememberWindowState(width = UNFOLDED_WINDOW_SIZE.width, height = UNFOLDED_WINDOW_SIZE.height)
    Window(
        onCloseRequest = ::exitApplication,
        title = "OCBP Auto Mixer",
        state = windowState,
    ) {
        val database = remember { AppDatabase(DesktopDatabaseDriverFactory().createDriver()) }
        val repository = remember {
            LibraryRepository(
                database = database,
                tagExtractor = JvmTagExtractor(),
                sourceFileName = { source ->
                    when (source) {
                        is AudioSource.FilePath -> File(source.path).name
                        is AudioSource.ContentUri -> null
                    }
                },
            )
        }
        val configStore = remember { DesktopLibraryConfigStore() }
        val scanner = remember { DesktopLibraryScanner() }
        // Story 1.7 (W1): read the configured managed-folder name live (so a Settings rename takes
        // effect on the next grant without a restart) and give it to the picker, which passes it
        // into the grant-time scan so the app's own managed folder is excluded from indexing.
        val libraryPicker = remember { DesktopLibraryPicker(scanner, managedFolderNameProvider = { configStore.load().managedFolderName }) }
        // Story 4.1 (FR-4.2, AD-5): desktop session persistence at ~/.ocbp-automixer/session.json.
        val sessionStore = remember { SessionStore(DesktopSessionPersistence()) }
        // Story 2.3: real composition-root wiring for Deck 1 playback (the concrete engine +
        // decode port platformAudio provides, same DI pattern as the DatabaseDriverFactory above).
        val audioEngine = remember { DesktopAudioEngine() }
        val decodePort = remember { DesktopDecodePort() }
        // Story 2.4: BPM/key read-tag-or-detect-then-write-back wiring (FR-1.4) — reuses the
        // single Analyzer/DetectionPort lane Story 2.2 pinned, and the same decodePort instance
        // Story 2.3 already constructs above (a fresh TrackDecoder is opened per analysis pass,
        // independent of Deck's own playback decode-ahead session).
        val analysisRepository = remember { AnalysisRepository(database) }
        val analyzer = remember { Analyzer(KotlinDetectionPort()) }
        val tagWriter = remember { JvmTagWriter() }
        val trackAnalysisResolver = remember {
            TrackAnalysisResolver(
                decodePort = decodePort,
                analyzer = analyzer,
                analysisRepository = analysisRepository,
                tagExtractor = JvmTagExtractor(),
                tagWriter = tagWriter,
                // Story 2.23 (AC-8): read the user-selected analysis range live so a Settings
                // change takes effect on the next resolution/detection without a restart.
                analysisRangeProvider = { configStore.load().analysisRange },
            )
        }
        // Story 2.5 (AD-3): Deck 1 + MixerController are now constructed here (moved out of
        // App.kt) — MixerController owns all the real side effects behind the command pipeline;
        // App.kt only reads its MixerState projection and emits commands.
        // Story 2.10: BOTH decks are live. Each Deck's pushFrames lambda binds its DeckId so the
        // engine routes frames into that deck's own per-deck ring — deck-agnostic `Deck` itself
        // stays unchanged.
        val deck1 = remember { Deck(decodePort) { frames, count -> audioEngine.pushDecodedFrames(DeckId.DECK_1, frames, count) } }
        val deck2 = remember { Deck(decodePort) { frames, count -> audioEngine.pushDecodedFrames(DeckId.DECK_2, frames, count) } }
        // Story 3.3: the one-shot mix-cycle engine (pick → gate → commit → fall-through), wired
        // over the same repositories/lanes everything else uses - no new I/O paths.
        val mixPlanRepository = remember { MixPlanRepository(database) }
        val poolStateRepository = remember { PoolStateRepository(database) }
        val noRepeatPoolRepository = remember { NoRepeatPoolRepository(database) }
        val harmonicBpmPicker = remember {
            HarmonicBpmPicker(
                libraryRepository = repository,
                analysisRepository = analysisRepository,
                noRepeatPoolRepository = noRepeatPoolRepository,
                mixPlanRepository = mixPlanRepository,
            ) { source -> decodePort.canDecode(source) }
        }
        val mixCycleEngine = remember {
            MixCycleEngine(
                picker = harmonicBpmPicker,
                decks = mapOf(DeckId.DECK_1 to deck1, DeckId.DECK_2 to deck2),
                audioEnginePort = audioEngine,
                analysisRepository = analysisRepository,
                poolStateRepository = poolStateRepository,
                noRepeatPoolRepository = noRepeatPoolRepository,
                mixPlanRepository = mixPlanRepository,
                trackAnalysisResolver = trackAnalysisResolver,
                libraryRepository = repository,
            )
        }
        val mixerController = remember {
            MixerController(
                decks = mapOf(DeckId.DECK_1 to deck1, DeckId.DECK_2 to deck2),
                audioEnginePort = audioEngine,
                trackAnalysisResolver = trackAnalysisResolver,
                analysisRepository = analysisRepository,
                libraryRepository = repository,
                libraryConfigStore = configStore,
                // Story 3.5 Task 6, review patch 2026-08-27: the production default is `false`
                // (test-injection seam); the composition root opts the real app in explicitly.
                autoDjBootstrapEnabled = true,
                // This session's fix (user decision "only after manual action"): 30 s of room for
                // tempo-setting after a manual track pick before the auto-DJ's first pick lands.
                autoDjPickGraceMs = 30_000L,
                mixCycleEngine = mixCycleEngine,
                sessionStore = sessionStore,
            )
        }
        // Story 4.1 (FR-4.2, AD-5): restore a persisted session once on cold open; a null
        // snapshot cold-starts with the library-pick flow (UX-DR24).
        LaunchedEffect(Unit) {
            val snapshot = withContext(Dispatchers.IO) { sessionStore.load() }
            if (snapshot != null) {
                mixerController.restoreSession(snapshot)
            }
        }
        // Story 4.1: persist the session when the window closes (the root composition disposes
        // before process exit), so a reopened app resumes at the same musical point.
        DisposableEffect(Unit) {
            onDispose { mixerController.saveSession() }
        }
        App(
            libraryPicker = libraryPicker,
            repository = repository,
            configStore = configStore,
            grantVerifier = remember { DesktopLibraryGrantVerifier() },
            libraryScanner = scanner,
            analysisRepository = analysisRepository,
            mixerController = mixerController,
            // Story 2.22 (AC-2/AC-3/AC-4/AC-6): imperative, instant resize to the AVD's per-state
            // proportions — unfolded 852×883dp, folded (cover screen, landscape per FR-2.1) 970×443dp.
            // Story 2.22 second-pass review (patch): only resizes while the window is `Floating` -
            // a maximized/fullscreen window is left alone rather than silently no-op'd (there is
            // nothing visible to instantly resize while maximized, so forcing the assignment would
            // only "pop" to a stale target whenever the user later un-maximizes) - and only when the
            // target actually differs from the current size, skipping a redundant no-op reassignment
            // (e.g. on cold launch, where Unfolded's initial size already matches).
            // Review decision 2026-09-03: this callback ALWAYS overrides any manual resize the user
            // made since the last toggle, by design - this is a testing/parity tool, and "the toggle
            // always snaps back to the exact AVD-matching dimensions" is the feature, not a bug.
            onViewStateChanged = { viewState ->
                val target = windowSizeFor(viewState)
                if (windowState.placement == WindowPlacement.Floating && windowState.size != target) {
                    windowState.size = target
                }
            },
        )
        }
    }
}
