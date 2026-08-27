package com.ocbpautomixer.app

import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.ocbpautomixer.audio.AndroidDecodePort
import com.ocbpautomixer.audio.OboeAudioEngine
import com.ocbpautomixer.audio.detect.KotlinDetectionPort
import com.ocbpautomixer.core.analysis.Analyzer
import com.ocbpautomixer.core.analysis.TrackAnalysisResolver
import com.ocbpautomixer.core.audio.Deck
import com.ocbpautomixer.core.core.DeckId
import com.ocbpautomixer.core.core.MixCycleEngine
import com.ocbpautomixer.core.core.MixerController
import com.ocbpautomixer.core.metadata.AnalysisRepository
import com.ocbpautomixer.core.metadata.AndroidTagExtractor
import com.ocbpautomixer.core.metadata.AndroidTagWriter
import com.ocbpautomixer.core.metadata.LibraryRepository
import com.ocbpautomixer.core.metadata.NoRepeatPoolRepository
import com.ocbpautomixer.core.metadata.PoolStateRepository
import com.ocbpautomixer.core.metadata.db.AppDatabase
import com.ocbpautomixer.core.mixplan.HarmonicBpmPicker
import com.ocbpautomixer.core.mixplan.MixPlanRepository
import com.ocbpautomixer.core.persist.SessionStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val context = LocalContext.current
            val database = remember {
                AppDatabase(AndroidDatabaseDriverFactory(context).createDriver())
            }
            val repository = remember {
                LibraryRepository(
                    database = database,
                    tagExtractor = AndroidTagExtractor(context.contentResolver, context.cacheDir),
                    sourceFileName = { source -> resolveFileName(context, source) },
                )
            }
            val configStore = remember { AndroidLibraryConfigStore(context) }
            val scanner = remember { AndroidLibraryScanner(context) }
            val grantVerifier = remember { AndroidLibraryGrantVerifier(context) }
            val libraryPicker = rememberAndroidLibraryPicker(context, scanner)
            // Story 4.1 (FR-4.2, AD-5): the session save/restore store. Construction needs a
            // Context for internal-storage persistence, so it lives here in the composition root
            // and is shared with the MixerController (save) and the startup restore below.
            val sessionStore = remember { SessionStore(AndroidSessionPersistence(context)) }
            // Story 2.3: real composition-root wiring for Deck 1 playback.
            val audioEngine = remember { OboeAudioEngine() }
            val decodePort = remember { AndroidDecodePort(context) }
            // Story 2.4: BPM/key read-tag-or-detect-then-write-back wiring (FR-1.4) — same
            // Analyzer/DetectionPort lane Story 2.2 pinned; content:// write-back round-trips
            // through the cache dir (AndroidTagWriter, new in this story).
            val analysisRepository = remember { AnalysisRepository(database) }
            val analyzer = remember { Analyzer(KotlinDetectionPort()) }
            val tagWriter = remember { AndroidTagWriter(context.contentResolver, context.cacheDir) }
            val trackAnalysisResolver = remember {
                TrackAnalysisResolver(
                    decodePort = decodePort,
                    analyzer = analyzer,
                    analysisRepository = analysisRepository,
                    tagExtractor = AndroidTagExtractor(context.contentResolver, context.cacheDir),
                    tagWriter = tagWriter,
                )
            }
            // Story 2.5 (AD-3): Deck 1 + MixerController are now constructed here (moved out of
            // App.kt) — MixerController owns all the real side effects behind the command
            // pipeline; App.kt only reads its MixerState projection and emits commands.
            // Story 2.10: BOTH decks are live. Each Deck's pushFrames lambda binds its DeckId so
            // the engine routes frames into that deck's own per-deck ring — deck-agnostic
            // `Deck` itself stays unchanged.
            val deck1 = remember { Deck(decodePort) { frames, count -> audioEngine.pushDecodedFrames(DeckId.DECK_1, frames, count) } }
            val deck2 = remember { Deck(decodePort) { frames, count -> audioEngine.pushDecodedFrames(DeckId.DECK_2, frames, count) } }
            // Story 3.3: the one-shot mix-cycle engine (pick → gate → commit → fall-through),
            // wired over the same repositories/lanes everything else uses - no new I/O paths.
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
                    mixCycleEngine = mixCycleEngine,
                    sessionStore = sessionStore,
                )
            }
            // Story 4.1 (FR-4.2, AD-5): restore a persisted session into the controller once on
            // cold open. Load runs off the composition scope; a null/unreadable snapshot (or one
            // carrying an unknown schema version) reads as null → the app cold-starts with an
            // empty MixerState and shows the library-pick flow (UX-DR24).
            // Review P2 (code review 2026-08-27): gated on savedInstanceState == null so a fold/
            // rotate recreation never re-restores mid-lifecycle over a session that its own
            // onDestroy just saved; the controller's restoredOnce guard is the belt-and-suspenders
            // defense on top of this gate.
            if (savedInstanceState == null) {
                LaunchedEffect(Unit) {
                    val snapshot = withContext(Dispatchers.IO) { sessionStore.load() }
                    if (snapshot != null) {
                        mixerController.restoreSession(snapshot)
                    }
                }
            }
            // Story 4.0: attach the controller to the process-scoped holder so
            // MediaPlaybackService can access it for media-session command dispatch.
            remember { MediaSessionHolder.attach(mixerController) }
            // Story 4.1: expose the controller + session store so onDestroy (outside the
            // composition tree) can persist the session at process teardown.
            remember { SessionHolder.attach(sessionStore, mixerController) }
            App(
                libraryPicker = libraryPicker,
                repository = repository,
                configStore = configStore,
                grantVerifier = grantVerifier,
                libraryScanner = scanner,
                mixerController = mixerController,
            )
        }
        // Story 4.0 (AD-17, AD-24): start the media foreground service so the mixer
        // stays alive in background and Android Auto can project transport controls.
        // API 26+ required for startForegroundService(); below that, fall back to startService().
        val serviceIntent = Intent(this, MediaPlaybackService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent)
        } else {
            startService(serviceIntent)
        }
    }

    override fun onDestroy() {
        // Story 4.1 (FR-4.2, AD-5): persist the session at process teardown BEFORE releasing the
        // composition-root references, so a killed/restarted app resumes at the same musical point.
        // Runs synchronously (file write is small); the media session is still alive here so any
        // AA-issued command lands before save snapshots the authoritative state. The swipe-away
        // kill path (which does NOT guarantee onDestroy) is covered by
        // MediaPlaybackService.onTaskRemoved.
        SessionHolder.mixerController?.saveSession()
        SessionHolder.detach()
        MediaSessionHolder.detach()
        super.onDestroy()
    }
}
