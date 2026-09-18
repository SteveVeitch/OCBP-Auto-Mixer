package com.ocbpautomixer.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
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

    // Story 4.2 (AD-24): one-shot POST_NOTIFICATIONS request. The result is deliberately
    // ignored — playback and the foreground service never gate on it (a denial just hides the
    // notification while the FGS keeps running, which is acceptable by design).
    private val requestNotificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* no-op */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Story 4.2 (AD-24): every MainActivity open is now a genuine user-initiated one (either
        // a true cold open, or the user tapping the media notification's "tap to resume" content
        // intent — see MediaPlaybackService's class KDoc for why the service no longer tries to
        // force-launch this activity itself). No special-casing needed here anymore.
        maybeRequestNotificationPermission()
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
            // Story 1.7 (W1): read the configured managed-folder name live and give it to the
            // picker, which passes it into the grant-time scan so the app's own managed folder is
            // excluded from indexing (its copies are never indexed as separate tracks).
            val libraryPicker = rememberAndroidLibraryPicker(context, scanner, managedFolderName = { configStore.load().managedFolderName })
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
                    // Story 2.23 (AC-8): read the user-selected analysis range live so a Settings
                    // change takes effect on the next resolution/detection without a restart.
                    analysisRangeProvider = { configStore.load().analysisRange },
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
                    libraryConfigStore = configStore,
                    // Story 3.5 Task 6, review patch 2026-08-27: the production default is `false`
                    // (test-injection seam); the composition root opts the real app in explicitly.
                    autoDjBootstrapEnabled = true,
                    autoDjPickGraceMs = 30_000L,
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
            // Story 4.2 (AD-17, AD-24): start the media foreground service AFTER the controller
            // is attached (composition runs before this effect fires), so createSession() in the
            // service can immediately enter foreground and meet the startForegroundService 5 s
            // deadline — never a controller-less race. API 26+ requires startForegroundService();
            // below that, fall back to startService(). Re-fires on composition re-entry
            // (config-change recreate) where the holder re-attaches first — harmless re-start of
            // an already-running service.
            LaunchedEffect(Unit) {
                val serviceIntent = Intent(context, MediaPlaybackService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(serviceIntent)
                } else {
                    startService(serviceIntent)
                }
            }
            App(
                libraryPicker = libraryPicker,
                repository = repository,
                configStore = configStore,
                grantVerifier = grantVerifier,
                libraryScanner = scanner,
                analysisRepository = analysisRepository,
                mixerController = mixerController,
            )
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

    /**
     * Story 4.2 (AD-24): requests the POST_NOTIFICATIONS runtime permission (Android 13+) on
     * the activity's UI thread, at most once ever per install. Never gates playback — the
     * foreground service starts regardless and simply posts a hidden notification while denied.
     * [Build.VERSION_CODES.TIRAMISU] is the floor; below it the permission does not exist. All
     * state in [PREFS_NOTIFICATION_PERMISSION], never on the service path.
     *
     * Review Patch P6 (code review 2026-08-27): the original guard —
     * `askedBefore && !shouldShowRequestPermissionRationale(...)` — was backwards in practice.
     * After one soft "Deny" (not permanent), `shouldShowRequestPermissionRationale()` returns
     * `true`, which made that guard evaluate `false` and re-request on every subsequent cold
     * open: a nag loop, the opposite of the stated "No nag loop... re-ask only when never asked"
     * intent. Simplified to a plain "ask once, ever" check — `checkSelfPermission` above already
     * short-circuits once granted, and a standing denial simply keeps failing that check
     * silently on every future open, which is the correct never-gate-playback behavior either way.
     */
    private fun maybeRequestNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            return
        }
        val prefs = getSharedPreferences(PREFS_NOTIFICATION_PERMISSION, MODE_PRIVATE)
        if (prefs.getBoolean(PREF_ASKED_NOTIFICATION_PERMISSION, false)) return
        prefs.edit().putBoolean(PREF_ASKED_NOTIFICATION_PERMISSION, true).apply()
        requestNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    companion object {
        private const val PREFS_NOTIFICATION_PERMISSION = "notification_permission"
        private const val PREF_ASKED_NOTIFICATION_PERMISSION = "asked"
    }
}
