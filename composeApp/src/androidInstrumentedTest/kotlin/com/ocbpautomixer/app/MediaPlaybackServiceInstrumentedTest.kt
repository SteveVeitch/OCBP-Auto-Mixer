package com.ocbpautomixer.app

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ocbpautomixer.audio.AndroidDecodePort
import com.ocbpautomixer.audio.OboeAudioEngine
import com.ocbpautomixer.audio.detect.KotlinDetectionPort
import com.ocbpautomixer.core.analysis.Analyzer
import com.ocbpautomixer.core.analysis.TrackAnalysisResolver
import com.ocbpautomixer.core.audio.Deck
import com.ocbpautomixer.core.audio.DeckTransportState
import com.ocbpautomixer.core.core.DeckId
import com.ocbpautomixer.core.core.DeckState
import com.ocbpautomixer.core.core.MixCycleEngine
import com.ocbpautomixer.core.core.MixerController
import com.ocbpautomixer.core.core.MixerState
import com.ocbpautomixer.core.metadata.AnalysisRepository
import com.ocbpautomixer.core.metadata.AndroidTagExtractor
import com.ocbpautomixer.core.metadata.AndroidTagWriter
import com.ocbpautomixer.core.metadata.AudioSource
import com.ocbpautomixer.core.metadata.LibraryRepository
import com.ocbpautomixer.core.metadata.NoRepeatPoolRepository
import com.ocbpautomixer.core.metadata.PoolStateRepository
import com.ocbpautomixer.core.metadata.db.AppDatabase
import com.ocbpautomixer.core.mixplan.HarmonicBpmPicker
import com.ocbpautomixer.core.mixplan.MixPlanRepository
import com.ocbpautomixer.core.persist.EpochProgress
import com.ocbpautomixer.core.persist.SessionSnapshot
import com.ocbpautomixer.core.persist.SessionStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Story 4.2: instrumented tests for the media foreground service + background continuity —
 * the foreground-service transition, the media notification, and the kill/recreate self-heal
 * path. These run against the REAL Android framework (NotificationManager, foreground-service
 * deadlines, activity relaunch), which Robolectric cannot exercise faithfully.
 *
 * SCOPE BOUNDARY (mirrors OboeAudioEngineInstrumentedTest's Story 2.17 framing): this file
 * covers ONLY the service/notification lifecycle seam. Transport-command → controller routing
 * is deliberately asserted at the sharedCore boundary (Story 4.0's MediaSessionProjection +
 * MixerController transport tests); the thin notification PendingIntent → onStartCommand →
 * MediaSessionCompat.Callback glue is exercised here structurally (actions present and wired to
 * [MediaPlaybackService]) and via the "same pipeline" invariant proven by the 4.0 suite. A coded
 * test proving a notification TAP reaches an audible Deck transition needs a real audio fixture
 * and stays in the manual verification script instead.
 *
 * The native engine + service lifecycle cross tests in one process, so every test resets the
 * process-scoped holders and the persisted session in @Before/@After — required isolation, not
 * optional cleanup (same discipline as the 2.17 harness).
 */
@RunWith(AndroidJUnit4::class)
class MediaPlaybackServiceInstrumentedTest {

    private val context: Context by lazy { ApplicationProvider.getApplicationContext() }

    private lateinit var lifecycleCallbacks: Application.ActivityLifecycleCallbacks
    private val launchedActivities = CopyOnWriteArrayList<MainActivity>()

    @Before
    fun setUp() {
        MediaSessionHolder.detach()
        SessionHolder.detach()
        // Every test owns the persisted session it wants: clear any leftover first.
        AndroidSessionPersistence(context).clear()
        launchedActivities.clear()
        lifecycleCallbacks = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                if (activity is MainActivity) launchedActivities.add(activity)
            }
            override fun onActivityDestroyed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        }
        (context.applicationContext as Application).registerActivityLifecycleCallbacks(lifecycleCallbacks)
    }

    @After
    fun tearDown() {
        (context.applicationContext as Application).unregisterActivityLifecycleCallbacks(lifecycleCallbacks)
        // Finish any activity a test (or the self-heal relaunch under test) opened.
        launchedActivities.forEach { activity ->
            runOnMainSync { activity.finish() }
        }
        context.stopService(Intent(context, MediaPlaybackService::class.java))
        MediaSessionHolder.detach()
        SessionHolder.detach()
        AndroidSessionPersistence(context).clear()
    }

    // --- Test 1: AC-1 (foreground service, mediaPlayback type) + AC-2 (notification presence).

    @Test
    fun startWithController_entersForegroundAndPostsMediaNotification() {
        val controller = buildController()
        MediaSessionHolder.attach(controller)

        context.startForegroundService(Intent(context, MediaPlaybackService::class.java))

        assertTrue(
            "foreground media notification ${NOTIFICATION_ID} should appear shortly after start",
            waitUntil(10_000) { hasNotification(NOTIFICATION_ID) },
        )
        val notification = notificationManager.activeNotifications
            .firstOrNull { it.id == NOTIFICATION_ID }
        assertNotNull("notification must be present", notification)
        assertTrue(
            "media notification must carry the transport actions",
            notification!!.notification.actions.size >= 3,
        )
        // AD-24 branch: the service must be running as a FOREGROUND service (not a plain
        // background start). MediaSessionCompat liveness is implied: postAndNotify only fires
        // after createSession(), and transport routing is proven by the Story 4.0 projection
        // suite — this test's job is the platform-visible foreground/notification surface.
        val running = (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager)
            .getRunningServices(Int.MAX_VALUE)
        assertTrue(
            "the service must be running in the foreground",
            running.any { it.service.className == MediaPlaybackService::class.java.name && it.foreground },
        )
    }

    // --- Test 2: AC-4 branch 1 + AC-4 branch 2 — the kill/recreate self-heal.

    @Test
    fun noController_withResumableSession_relaunchesRestoreActivityAndResumesForeground() {
        // Simulate a process-kill + START_STICKY restart: no controller attached, but Story 4.1's
        // session.json holds a live PLAYING snapshot (kept fresh by the periodic save).
        seedResumableSession()
        assertTrue("seeded session must be loadable", SessionStore(AndroidSessionPersistence(context)).load() != null)
        assertEquals("suite must start with the holder disconnected", null, MediaSessionHolder.controller)

        // Plain startService: the service-under-test will decide to relaunch [MainActivity]
        // (a startForegroundService here would impose its 5s foreground deadline on a path that is
        // deliberately not meant to foreground itself).
        context.startService(Intent(context, MediaPlaybackService::class.java))

        assertTrue(
            "a lost-controller service with a resumable session must relaunch MainActivity",
            waitUntil(30_000) {
                launchedActivities.any { activity -> activity.intent.getBooleanExtra(MediaPlaybackService.EXTRA_RELAUNCH_FROM_SERVICE, false) }
            },
        )
        assertTrue(
            "the relaunched composition root must attach the controller to the holder",
            waitUntil(20_000) { MediaSessionHolder.controller != null },
        )
        assertTrue(
            "the rebuilt service must re-enter foreground with the media notification",
            waitUntil(20_000) { hasNotification(NOTIFICATION_ID) },
        )
    }

    // --- Test 3: AC-4 branch 2 negative — no resumable session ⇒ idle death, never a relaunch.

    @Test
    fun noController_withoutSession_stopsItselfWithoutLaunchingAnything() {
        AndroidSessionPersistence(context).clear()
        assertEquals("suite must start with the holder disconnected", null, MediaSessionHolder.controller)
        val baseline = launchedActivities.size

        context.startService(Intent(context, MediaPlaybackService::class.java))
        // Grace (2 s) + IO session check + teardown margin.
        Thread.sleep(6_000)

        assertEquals(
            "no resumable session must never relaunch the activity",
            baseline,
            launchedActivities.size,
        )
        assertTrue(
            "a controller-less service with nowhere to resume must not linger in foreground",
            !hasNotification(NOTIFICATION_ID),
        )
    }

    // --- Composition-root controller, mirroring MainActivity's wiring exactly (AD-18 shape).

    private fun buildController(): MixerController {
        val database = AppDatabase(AndroidDatabaseDriverFactory(context).createDriver())
        val repository = LibraryRepository(
            database = database,
            tagExtractor = AndroidTagExtractor(context.contentResolver, context.cacheDir),
            sourceFileName = { source -> source.uri.substringAfterLast('/') },
        )
        val sessionStore = SessionStore(AndroidSessionPersistence(context))
        val audioEngine = OboeAudioEngine()
        val decodePort = AndroidDecodePort(context)
        val analysisRepository = AnalysisRepository(database)
        val analyzer = Analyzer(KotlinDetectionPort())
        val tagWriter = AndroidTagWriter(context.contentResolver, context.cacheDir)
        val trackAnalysisResolver = TrackAnalysisResolver(
            decodePort = decodePort,
            analyzer = analyzer,
            analysisRepository = analysisRepository,
            tagExtractor = AndroidTagExtractor(context.contentResolver, context.cacheDir),
            tagWriter = tagWriter,
        )
        val deck1 = Deck(decodePort) { frames, count -> audioEngine.pushDecodedFrames(DeckId.DECK_1, frames, count) }
        val deck2 = Deck(decodePort) { frames, count -> audioEngine.pushDecodedFrames(DeckId.DECK_2, frames, count) }
        val mixPlanRepository = MixPlanRepository(database)
        val poolStateRepository = PoolStateRepository(database)
        val noRepeatPoolRepository = NoRepeatPoolRepository(database)
        val harmonicBpmPicker = HarmonicBpmPicker(
            libraryRepository = repository,
            analysisRepository = analysisRepository,
            noRepeatPoolRepository = noRepeatPoolRepository,
            mixPlanRepository = mixPlanRepository,
            canDecode = { source: AudioSource -> decodePort.canDecode(source) },
        )
        val mixCycleEngine = MixCycleEngine(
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
        return MixerController(
            decks = mapOf(DeckId.DECK_1 to deck1, DeckId.DECK_2 to deck2),
            audioEnginePort = audioEngine,
            trackAnalysisResolver = trackAnalysisResolver,
            analysisRepository = analysisRepository,
            libraryRepository = repository,
            mixCycleEngine = mixCycleEngine,
            sessionStore = sessionStore,
        )
    }

    /** Seeds a live PLAYING snapshot via the real Story 4.1 persistence path. */
    private fun seedResumableSession() {
        val liveState = MixerState(
            decks = mapOf(
                DeckId.DECK_1 to DeckState(
                    id = DeckId.DECK_1,
                    transportState = DeckTransportState.PLAYING,
                    nowPlayingTrackId = SEEDED_TRACK_ID,
                    nowPlayingTitle = "Seeded Track",
                ),
                DeckId.DECK_2 to DeckState(id = DeckId.DECK_2),
            ),
        )
        val snapshot = SessionSnapshot(
            mixerState = liveState,
            epochProgress = EpochProgress(currentTrackId = SEEDED_TRACK_ID, timeInCurrentTrackMs = 1_000L),
        )
        SessionStore(AndroidSessionPersistence(context)).save(snapshot)
    }

    private fun hasNotification(id: Int): Boolean =
        notificationManager.activeNotifications.any { it.id == id }

    private val notificationManager: NotificationManager
        get() = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun waitUntil(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return true
            try {
                Thread.sleep(200)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
        return condition()
    }

    private fun runOnMainSync(block: () -> Unit) {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().runOnMainSync(block)
    }

    private companion object {
        const val NOTIFICATION_ID = 1
        const val SEEDED_TRACK_ID = 42L
    }
}