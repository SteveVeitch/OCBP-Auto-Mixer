package com.ocbpautomixer.app

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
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

fun main() = application {
    Window(
        onCloseRequest = ::exitApplication,
        title = "OCBP Auto Mixer",
        state = rememberWindowState(width = 900.dp, height = 600.dp),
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
        val libraryPicker = remember { DesktopLibraryPicker(scanner) }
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
            mixerController = mixerController,
        )
    }
}
