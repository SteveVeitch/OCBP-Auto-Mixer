package com.ocbpautomixer.app

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.session.MediaControllerCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Story 4.2: instrumented tests for the media foreground service + background continuity —
 * the foreground-service transition, the media notification, and the kill/recreate recovery
 * path. These run against the REAL Android framework (NotificationManager, foreground-service
 * deadlines, Background Activity Launch enforcement), which Robolectric cannot exercise
 * faithfully — Test 2's real-device counterpart is exactly what caught this story's BAL finding
 * (see [MediaPlaybackService]'s class KDoc).
 *
 * SCOPE BOUNDARY (mirrors OboeAudioEngineInstrumentedTest's Story 2.17 framing): this file
 * covers ONLY the service/notification lifecycle seam. Transport-command → controller routing
 * is deliberately asserted at the sharedCore boundary (Story 4.0's MediaSessionProjection +
 * MixerController transport tests); the thin notification PendingIntent → onStartCommand →
 * MediaSessionCompat.Callback glue is exercised here structurally (actions present and wired to
 * [MediaPlaybackService]) and via the "same pipeline" invariant proven by the 4.0 suite. A coded
 * test proving a real notification TAP reopens the activity and reconnects playback needs a real
 * audio fixture and user-gesture simulation beyond this harness's scope, and stays in the manual
 * verification script instead.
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

    // Review Patch P7 (code review 2026-08-27): buildController() opens a real AppDatabase/
    // OboeAudioEngine; tracked here so tearDown() can stop/close them instead of leaking a
    // native engine handle and an open SQLite connection across test runs (same discipline
    // OboeAudioEngineInstrumentedTest, Story 2.17, already applies to its own engine).
    private var testDatabaseDriver: SqlDriver? = null
    private var testAudioEngine: OboeAudioEngine? = null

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
        // Review Patch P7: release the native engine and close/delete the isolated test DB so
        // neither leaks across test runs.
        testAudioEngine?.stop()
        testAudioEngine = null
        testDatabaseDriver?.close()
        testDatabaseDriver = null
        context.deleteDatabase(TEST_DATABASE_NAME)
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

    // --- Test 2: AC-4 branch 2 — resumable session, no controller: foreground "tap to resume".
    //
    // Review-rewritten 2026-08-27 (code review re-verification): the previous version of this
    // test asserted the service autonomously relaunching MainActivity. Real-device
    // re-verification (genuine `kill -9` + OS-driven START_STICKY restart, no `adb shell am
    // start`) proved that call is reliably blocked by Android's Background Activity Launch
    // restrictions (logcat: "Background activity launch blocked! goo.gle/android-bal ...
    // callingUidProcState: FOREGROUND_SERVICE ... BAL_BLOCK", silently, no exception) — a
    // foreground service does not exempt an autonomous startActivity() call. The service was
    // redesigned to never attempt that launch: instead it promotes to foreground with a "tap to
    // resume" notification and waits for a genuine user tap (which IS BAL-exempt) — matching
    // AC-4's own wording ("restores... on the next cold open"). This test proves that surface;
    // the manual verification script covers a real notification tap reopening the app.

    @Test
    fun noController_withResumableSession_promotesToForegroundWithoutLaunchingActivity() {
        // Simulate a process-kill + START_STICKY restart: no controller attached, but Story 4.1's
        // session.json holds a live PLAYING snapshot (kept fresh by the periodic save).
        seedResumableSession()
        assertTrue("seeded session must be loadable", SessionStore(AndroidSessionPersistence(context)).load() != null)
        assertEquals("suite must start with the holder disconnected", null, MediaSessionHolder.controller)
        val baseline = launchedActivities.size

        context.startService(Intent(context, MediaPlaybackService::class.java))

        assertTrue(
            "a lost-controller service with a resumable session must promote to foreground with a notification",
            waitUntil(10_000) { hasNotification(NOTIFICATION_ID) },
        )
        val notification = notificationManager.activeNotifications.firstOrNull { it.id == NOTIFICATION_ID }
        assertNotNull("notification must be present", notification)
        assertEquals(
            "the notification must invite the user to resume, not show stale/blank content",
            "Mix interrupted — tap to resume",
            notification!!.notification.extras.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString(),
        )
        assertNotNull(
            "the notification's contentIntent (tap-to-resume) must still be set — that is the only " +
                "BAL-exempt path back into the app now",
            notification.notification.contentIntent,
        )
        // The service must NEVER attempt to launch the activity itself anymore (that call is what
        // BAL blocks) — confirm no relaunch was attempted, across the same window the foreground
        // promotion above already waited through.
        assertEquals(
            "the service must never launch MainActivity itself — only a real notification tap may",
            baseline,
            launchedActivities.size,
        )
    }

    // --- Test 3: AC-4 branch 2 negative — no resumable session ⇒ idle death, never a relaunch.

    @Test
    fun noController_withoutSession_stopsItselfWithoutLaunchingAnything() {
        AndroidSessionPersistence(context).clear()
        assertEquals("suite must start with the holder disconnected", null, MediaSessionHolder.controller)
        val baseline = launchedActivities.size

        context.startService(Intent(context, MediaPlaybackService::class.java))

        // Review Patch P9 (code review 2026-08-27): poll throughout the grace+IO window rather
        // than a single fixed Thread.sleep(6_000) followed by one end-of-window snapshot — a
        // transient flip (e.g. briefly relaunching then being torn down before the single check)
        // could otherwise slip through undetected. staysFalseFor fails the instant either bad
        // condition becomes true at any point in the window, not just at the end.
        assertTrue(
            "no resumable session must never relaunch the activity or post a notification, at any point in the grace+IO window",
            staysFalseFor(6_000) {
                launchedActivities.size != baseline || hasNotification(NOTIFICATION_ID)
            },
        )
    }

    // --- Story 4.3 (AC-1, AC-2, AC-5): the browsable-service contract. These tests drive a REAL
    // MediaBrowserCompat client against the service the way Android Auto's media launcher does —
    // connect → session token → empty browse tree. A green result here is genuine, automatable
    // proof the browser-service contract works (the story's Known Brushes boundary: it is NOT
    // proof a real head unit rendered the icon/UI — that stays in the manual/deferred gap).

    @Test
    fun browserConnects_toMediaPlaybackService() {
        // Bind-only, exactly like a head unit: MediaBrowserCompat.connect() binds the service,
        // the service's onCreate()/createSession() then materializes the session + token. No
        // startForegroundService, no controller, no promotion path — AC-1's discoverability.
        val browser = connectBrowser()
        try {
            // The connection already fired onConnected() inside connectBrowser() — that is the
            // proof onGetRoot() returned a non-null BrowserRoot and the service is bindable as
            // a browser (AC-1's discoverability contract).
        } finally {
            browser.disconnect()
        }
    }

    @Test
    fun browserConnect_exposesSessionToken_withUsableTransportControls() {
        val browser = connectBrowser()
        try {
            val token = browser.sessionToken
            assertNotNull("sessionToken must be non-null after connect (Task 1's sessionToken wiring)", token)
            // MediaControllerCompat construction on the main thread — the same thread a real
            // driver's UI builds it on (and the only thread guaranteed to have a Looper).
            var transportControls: MediaControllerCompat.TransportControls? = null
            runOnMainSync {
                transportControls = MediaControllerCompat(context, token).transportControls
            }
            assertNotNull("transportControls must be usable from the browser's session token", transportControls)
        } finally {
            browser.disconnect()
        }
    }

    @Test
    fun browseRoot_returnsEmptyChildren_noLibraryOnCarSurface() {
        val connected = CountDownLatch(1)
        val childrenLoaded = CountDownLatch(1)
        val children = CopyOnWriteArrayList<MediaBrowserCompat.MediaItem>()
        // Build + subscribe on the main thread from the instrumentation thread (correct Looper for
        // MediaBrowserCompat's callbacks). lateinit (not a val self-reference): onConnected()
        // fires only after connect(), so the captured reference is always assigned by then.
        lateinit var browser: MediaBrowserCompat
        runOnMainSync {
            val b = MediaBrowserCompat(
                context,
                ComponentName(context, MediaPlaybackService::class.java),
                object : MediaBrowserCompat.ConnectionCallback() {
                    override fun onConnected() {
                        connected.countDown()
                        browser.subscribe(
                            browser.root,
                            object : MediaBrowserCompat.SubscriptionCallback() {
                                override fun onChildrenLoaded(
                                    parentId: String,
                                    list: MutableList<MediaBrowserCompat.MediaItem>,
                                ) {
                                    children.addAll(list)
                                    childrenLoaded.countDown()
                                }
                            },
                        )
                    }
                },
                null,
            )
            b.connect()
            browser = b
        }
        try {
            assertTrue("browser must connect", awaitLatch(connected))
            assertTrue("browser children must be delivered for the root", awaitLatch(childrenLoaded))
            assertTrue("the car-surface browse tree must be empty — no library, EQ, or crossfader (AC-5, UX-DR21)", children.isEmpty())
        } finally {
            browser.disconnect()
        }
    }

    // --- Composition-root controller, mirroring MainActivity's wiring exactly (AD-18 shape).

    private fun buildController(): MixerController {
        // Review Patch P7 (code review 2026-08-27): use an isolated test-only database file
        // instead of AndroidDatabaseDriverFactory's DEFAULT_DATABASE_NAME (the same file the
        // shipping app uses) — running this suite on a device/AVD that also holds real library
        // data must never risk touching it. Driver tracked in testDatabaseDriver for tearDown.
        val driver = AndroidSqliteDriver(AppDatabase.Schema, context, TEST_DATABASE_NAME)
        testDatabaseDriver = driver
        val database = AppDatabase(driver)
        val repository = LibraryRepository(
            database = database,
            tagExtractor = AndroidTagExtractor(context.contentResolver, context.cacheDir),
            sourceFileName = { source -> source.uri.substringAfterLast('/') },
        )
        val sessionStore = SessionStore(AndroidSessionPersistence(context))
        val audioEngine = OboeAudioEngine()
        testAudioEngine = audioEngine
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

    /**
     * Review Patch P9 (code review 2026-08-27): the negative-assertion counterpart to
     * [waitUntil] — polls [condition] every 200ms for [durationMs], returning `false` the instant
     * it becomes true (so a transient mid-window flip is caught, not just the end state) or
     * `true` if it never became true across the whole window.
     */
    private fun staysFalseFor(durationMs: Long, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.uptimeMillis() + durationMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return false
            try {
                Thread.sleep(200)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
        return !condition()
    }

    private fun awaitLatch(latch: CountDownLatch, timeoutMs: Long = 10_000): Boolean {
        return try {
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    /**
     * Story 4.3 (AC-1): connects a REAL [MediaBrowserCompat] to [MediaPlaybackService] the same
     * way Android Auto's media launcher connects — binder through the service's browser contract.
     * Returns only after [MediaBrowserCompat.ConnectionCallback.onConnected] has fired (which is
     * proof [MediaPlaybackService.onGetRoot] returned a non-null root); the caller must
     * `disconnect()` when done.
     */
    private fun connectBrowser(): MediaBrowserCompat {
        val connected = CountDownLatch(1)
        // Build + connect on the main thread — MediaBrowserCompat's callback delivery assumes a
        // Looper; the instrumentation thread has none.
        lateinit var browser: MediaBrowserCompat
        runOnMainSync {
            val b = MediaBrowserCompat(
                context,
                ComponentName(context, MediaPlaybackService::class.java),
                object : MediaBrowserCompat.ConnectionCallback() {
                    override fun onConnected() = connected.countDown()
                },
                null,
            )
            b.connect()
            browser = b
        }
        assertTrue("MediaBrowserCompat must connect to MediaPlaybackService", awaitLatch(connected))
        return browser
    }

    private fun runOnMainSync(block: () -> Unit) {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().runOnMainSync(block)
    }

    private companion object {
        const val NOTIFICATION_ID = 1
        const val SEEDED_TRACK_ID = 42L
        /** Review Patch P7: isolated from [com.ocbpautomixer.core.metadata.DEFAULT_DATABASE_NAME]
         *  so this suite never touches the real app's library database. */
        const val TEST_DATABASE_NAME = "ocbp_auto_mixer_test_4_2.db"
    }
}