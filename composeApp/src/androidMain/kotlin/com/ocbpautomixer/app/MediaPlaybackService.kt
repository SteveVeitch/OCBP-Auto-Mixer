package com.ocbpautomixer.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.media.MediaBrowserServiceCompat
import com.ocbpautomixer.core.audio.DeckTransportState
import com.ocbpautomixer.core.core.DeckId
import com.ocbpautomixer.core.core.MediaSessionProjection
import com.ocbpautomixer.core.core.MixerController
import com.ocbpautomixer.core.core.MixerState
import com.ocbpautomixer.core.persist.SessionStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Story 4.0 (AD-17, AD-24): Android foreground service that projects [MixerState] through
 * `MediaSessionCompat` for Android Auto and the media notification. No second engine, no
 * second state — every command dispatches through the existing [MixerController] pipeline.
 *
 * Uses `MediaSessionCompat` (not Media3 `MediaSessionService`) to avoid implementing the
 * full 80+ method `Player` interface that Media3 requires. The compat layer handles metadata
 * projection, playback-state sync, and transport callbacks with zero `Player` dependency.
 *
 * Lifecycle:
 * - Created from [MainActivity] via `startForegroundService()`
 * - Creates [MediaSessionCompat] in [onCreate] and releases in [onDestroy]
 * - Survives foreground/background transitions (AC-4)
 * - System kill/restart triggers [onStartCommand] which recreates the session
 *
 * Story 4.2 (FR-4.2, NFR-4, AD-24): the service is deliberately structured so a system
 * restart never strands the set:
 * - a live process restart finds [MediaSessionHolder.controller] still attached and rebuilds
 *   foreground + notification immediately;
 * - a full-process kill (`START_STICKY`) restarts the service with no controller. If a
 *   persisted resumable session exists (Story 4.1's `session.json`, kept fresh by the periodic
 *   save) the service promotes to foreground with a "tap to resume" notification and waits —
 *   AC-4's own wording ("restores... on the next cold open") anticipates exactly this; with no
 *   resumable session it stops itself (idle background death, never a notification for nothing).
 *
 * Review-verified 2026-08-27 (code review re-verification, real device, genuine `kill -9` +
 * OS-driven `START_STICKY` restart — no `adb shell am start` involved): this service used to
 * attempt an autonomous `startActivity(MainActivity)` from here to force the UI back open. That
 * call is reliably blocked by Android's Background Activity Launch restrictions — confirmed via
 * logcat: `ActivityTaskManager: Background activity launch blocked! goo.gle/android-bal
 * [... callingUidProcState: FOREGROUND_SERVICE ...] BAL_BLOCK`, silently, no exception thrown.
 * Being a foreground service does NOT exempt an autonomous `startActivity()` call — only a
 * genuinely user-initiated launch (e.g. a notification tap, which IS exempt) can reopen the UI
 * from here. The notification's own `contentIntent` already does exactly that; there is
 * deliberately no second, service-initiated launch attempt anymore.
 *
 * Story 4.3 (AD-17 reframed, FR-4.3): now ALSO a browsable media service (`MediaBrowserServiceCompat`
 * — the same `androidx.media:media:1.7.0` artifact the session/notification already use, NOT Media3).
 * Verified against the 1.7.0 artifact on 2026-08-29: `MediaBrowserCompat` still ships under the
 * legacy `android.support.v4.media` package while `MediaBrowserServiceCompat` itself lives in the
 * modern `androidx.media` namespace. Android Auto's media launcher discovers the app via the
 * manifest's `com.google.android.gms.car.application` meta-data + the
 * `android.media.browse.MediaBrowserService` intent-filter action, connects through the browser
 * contract, and projects the same [MixerState] through the same command pipeline — there is no
 * second engine or state. The browse tree is deliberately EMPTY (AC-5/UX-DR21: no library, EQ or
 * crossfader on the car screen).
 */
class MediaPlaybackService : MediaBrowserServiceCompat() {

    private var mediaSession: MediaSessionCompat? = null

    /**
     * Review Patch P1/P5 (code review 2026-08-27): tracks whether a real [MixerController] has
     * been wired onto [mediaSession] (callback set, state collector running). A session can exist
     * (possibly already foregrounded) with this still `false` — see [createSession].
     */
    private var sessionBound: Boolean = false

    /**
     * Review Patch P1 (revised after Test-3 regression, 2026-08-27): tracks whether
     * `ServiceCompat.startForeground()` has actually been called on the current [mediaSession].
     * Deliberately separate from [sessionBound] — [recoverOrStopIfLostController] promotes to
     * foreground as soon as it confirms a resumable session is worth surfacing, which can happen
     * BEFORE a real controller is bound. Guards [promoteToForeground] so it is called at most once
     * per session and lets [bindControllerIfAvailable] tell "already foregrounded, just refresh"
     * apart from "not foregrounded yet, actually start".
     */
    private var foregrounded: Boolean = false

    /** Guards [recoverOrStopIfLostController] against launching a redundant concurrent recovery
     *  coroutine from overlapping `onStartCommand` calls — the whole check is cheap and mostly
     *  idempotent regardless, but this avoids piling up redundant IO reads. Instance-scoped
     *  (unlike the removed `relaunchInFlight`, nothing outside this class needs to touch it now
     *  that there is no activity relaunch to guard against stacking). */
    private var recoveryCheckInFlight: Boolean = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var stateCollectorJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        createSession()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createSession()
        if (sessionBound) {
            // Handle notification action intents (play/pause/next/prev from notification or AA).
            when (intent?.action) {
                ACTION_PLAY -> mediaSession?.controller?.transportControls?.play()
                ACTION_PAUSE -> mediaSession?.controller?.transportControls?.pause()
                ACTION_NEXT -> mediaSession?.controller?.transportControls?.skipToNext()
                ACTION_PREV -> mediaSession?.controller?.transportControls?.skipToPrevious()
            }
            return START_STICKY
        }
        // No controller in the process-scoped holder yet. That happens on a full-process kill +
        // START_STICKY restart (controller gone with the process) or, rarely, on a freshly-
        // launched activity whose composition has not attached the controller yet.
        // Review Patch P3 (code review 2026-08-27): attempt recovery regardless of the intent's
        // action — a stale notification PendingIntent (ACTION_PLAY/etc.) arriving while
        // controller-less deserves the same recovery attempt as an empty restart intent; the
        // previous action==null-only gate silently dropped exactly that case.
        recoverOrStopIfLostController()
        return START_STICKY
    }

    /**
     * Story 4.2 (AD-5, AD-24): recovers a system-restarted service with no controller.
     * - a persisted, resumable session exists (Story 4.1 save) → promote to foreground with a
     *   "tap to resume" notification (closing the FGS-deadline risk on this path — Review Patch
     *   P1) and wait for the user to tap it — see the class KDoc for why this service no longer
     *   tries to force `MainActivity` open itself (AC-4: never silently dropped — the periodic
     *   save bounds the staleness to ≤~5 s, and the notification is the standing invitation to
     *   resume; tapping it is a normal, BAL-exempt activity launch);
     * - no resumable session → [stopSelf] WITHOUT ever promoting to foreground (idle background
     *   death, nothing to resume — a placeholder notification for a decision that ends in
     *   "nothing to do" would be pure noise, and is exactly what
     *   `noController_withoutSession_stopsItselfWithoutLaunchingAnything` (Test 3) asserts never
     *   happens, at any point in the window, not just at the end).
     */
    private fun recoverOrStopIfLostController() {
        if (recoveryCheckInFlight) return
        recoveryCheckInFlight = true
        scope.launch {
            try {
                if (sessionBound) return@launch // bound by a concurrent call while this waited to run
                val resumable = withContext(Dispatchers.IO) { hasResumableSession() }
                if (resumable) {
                    promoteToForeground(ensureSessionExists())
                } else {
                    stopSelf()
                }
            } finally {
                recoveryCheckInFlight = false
            }
        }
    }

    /** True when [SessionStore] holds a snapshot with at least one live (PLAYING/PAUSED/HELD)
     *  deck — the only state worth surfacing a "tap to resume" notification for. An
     *  all-STOPPED/no-track snapshot is not a session to resume (UX-DR24 cold-open semantics).
     *  Story 3.12 (Decision C): HELD is included because this check reads the RAW persisted
     *  snapshot directly (never through [SessionEpochMapper.applyEpochReanchor]'s HELD→PAUSED
     *  restore collapse) — a session saved mid-hold must still be recognized as resumable. */
    private fun hasResumableSession(): Boolean {
        val snapshot = SessionStore(AndroidSessionPersistence(this)).load() ?: return false
        return snapshot.mixerState.decks.values.any {
            it.transportState == DeckTransportState.PLAYING ||
                it.transportState == DeckTransportState.PAUSED ||
                it.transportState == DeckTransportState.HELD
        }
    }

    // Story 4.3 (AC-1): the browsable-service contract for Android Auto and any MediaBrowser
    // client. The old `override fun onBind(intent) = null` is deliberately GONE — the base class's
    // own (non-final) `onBind()` must run to serve the browser's IPC binder contract.
    override fun onGetRoot(clientPackageName: String, clientUid: Int, rootHints: Bundle?): MediaBrowserServiceCompat.BrowserRoot? =
        // Single fixed root, no caller-identity filtering in MVP (Known Brushes — see story file).
        MediaBrowserServiceCompat.BrowserRoot("root", null)

    override fun onLoadChildren(parentId: String, result: MediaBrowserServiceCompat.Result<MutableList<MediaBrowserCompat.MediaItem>>) {
        // AC-5 / UX-DR21: no library, EQ, or crossfader on the car screen — this is a literal
        // empty browse tree (an empty child list for every parent id), not a UI-layer filter.
        result.sendResult(mutableListOf())
    }

    override fun onDestroy() {
        releaseSession()
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "OCBP Auto Mixer",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Media playback controls"
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    /**
     * Ensures [mediaSession] exists (idempotent), WITHOUT promoting to foreground — a session
     * object can exist while the service is still deciding whether it has any reason to be
     * foreground at all (Review Patch P1, revised).
     */
    private fun ensureSessionExists(): MediaSessionCompat {
        var session = mediaSession
        if (session == null) {
            session = MediaSessionCompat(this, "OCBPAutoMixer").apply { isActive = true }
            mediaSession = session
            // Story 4.3 (AC-1): without a session token, a connecting MediaBrowserCompat cannot
            // build a MediaControllerCompat and transport control fails silently. Wired the moment
            // the session is (re)created — the browser contract then resolves the token for free.
            sessionToken = session.sessionToken
        }
        return session
    }

    /**
     * Review Patch P1 (code review 2026-08-27, revised after the Test-3 regression below):
     * ensures a session exists and attempts to bind whatever controller is already available —
     * covers the "live process, controller already attached" restart (Test 1's scenario:
     * `startForegroundService` with the holder pre-populated) by promoting to foreground and
     * wiring the callback immediately. Deliberately does NOT unconditionally promote to
     * foreground when no controller is available: an earlier version of this patch called
     * `startForeground()` here unconditionally to close the FGS-deadline risk (Acceptance
     * Auditor finding A3), but that flashed a placeholder notification even on the "nothing to
     * resume, stop yourself" path — caught by `noController_withoutSession_stopsItselfWithoutLaunchingAnything`
     * (Test 3) once Review Patch P9 made that test poll throughout the window instead of a single
     * end-of-window snapshot. [relaunchOrStopIfLostController] is what actually closes the
     * FGS-deadline risk now: it promotes to foreground as soon as it confirms a resumable session
     * is worth chasing, before its own grace-window wait — never later, never for nothing.
     */
    private fun createSession() {
        ensureSessionExists()
        bindControllerIfAvailable()
    }

    /**
     * Review Patch P5 (code review 2026-08-27): wires the real [MixerController] onto the
     * (already-existing, maybe-already-foregrounded) [mediaSession], if one is attached and not
     * already bound. Safe to call repeatedly — a no-op once [sessionBound]. Replaces the old
     * unconditional re-`createSession()` call in the delayed self-heal coroutine, which built and
     * leaked a second `MediaSessionCompat` (the first overwritten without `.release()`) whenever a
     * session already existed by the time the grace window elapsed. Always promotes to foreground
     * once a controller is bound — a bound session always has a real reason to be visible.
     *
     * @return `true` once a controller is bound (whether by this call or an earlier one).
     */
    private fun bindControllerIfAvailable(): Boolean {
        if (sessionBound) return true
        val controller = MediaSessionHolder.controller ?: return false
        val session = mediaSession ?: return false
        session.setCallback(SessionCallback(controller))
        sessionBound = true
        promoteToForeground(session)
        startStateCollector(controller, session)
        return true
    }

    /**
     * Review Patch P1 (code review 2026-08-27): calls `ServiceCompat.startForeground()` at most
     * once per session (idempotent — a repeat call just refreshes the notification via
     * [updateNotification]). Centralizing this lets both [bindControllerIfAvailable] (controller
     * already present — the common case) and [recoverOrStopIfLostController] (a resumable
     * session confirmed worth surfacing, controller not yet present) each earn a prompt foreground
     * promotion through the same, single code path — never twice, never for a session that turns
     * out to have nothing to resume.
     */
    private fun promoteToForeground(session: MediaSessionCompat) {
        if (foregrounded) {
            updateNotification(session)
            return
        }
        // Story 4.2 (AD-24): targetSdk 34+ requires the mediaPlayback type to be passed
        // explicitly (manifest-only declaration is no longer sufficient); ServiceCompat's
        // overload handles the API<Q 0-type case correctly via the single-arg fallback.
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(session), fgsType)
        foregrounded = true
    }

    /**
     * Review Patch P2 (code review 2026-08-27): cancels every coroutine on [scope] — the tracked
     * [stateCollectorJob] AND the untracked recovery coroutine `recoverOrStopIfLostController`
     * launches — so a service torn down mid-recovery can never have that coroutine resume later
     * and call `createSession()`/`stopSelf()` against an already-destroyed instance. Safe to call
     * from both `onTaskRemoved` and `onDestroy` (cancelling an already-cancelled scope is a
     * no-op); `sessionBound`/`foregrounded` reset so a recreated instance starts clean.
     */
    private fun releaseSession() {
        scope.cancel()
        stateCollectorJob = null
        sessionBound = false
        foregrounded = false
        mediaSession?.isActive = false
        mediaSession?.release()
        mediaSession = null
        MediaSessionHolder.detach()
        stopForeground(STOP_FOREGROUND_REMOVE)
    }


    /**
     * Story 4.0: observes [MixerState] and projects it into the media session's
     * metadata and playback state.
     */
    private fun startStateCollector(controller: MixerController, session: MediaSessionCompat) {
        stateCollectorJob?.cancel()
        stateCollectorJob = scope.launch {
            controller.state.collect { state ->
                syncSessionState(state, session)
            }
        }
    }

    private fun syncSessionState(state: MixerState, session: MediaSessionCompat) {
        val projection = MediaSessionProjection.project(state) ?: return

        // --- Metadata ---
        val metadata = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, projection.title)
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, projection.artist)
            .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, projection.durationMs)
            .putLong(MediaMetadataCompat.METADATA_KEY_TRACK_NUMBER, 1)
            .putLong(MediaMetadataCompat.METADATA_KEY_NUM_TRACKS, 1)
            .build()
        session.setMetadata(metadata)

        // --- Playback state ---
        val stateCode = when (projection.transportState) {
            MediaSessionProjection.TransportState.PLAYING -> PlaybackStateCompat.STATE_PLAYING
            MediaSessionProjection.TransportState.PAUSED -> PlaybackStateCompat.STATE_PAUSED
            MediaSessionProjection.TransportState.STOPPED -> PlaybackStateCompat.STATE_STOPPED
        }
        val pbState = PlaybackStateCompat.Builder()
            .setActions(
                PlaybackStateCompat.ACTION_PLAY or
                    PlaybackStateCompat.ACTION_PAUSE or
                    PlaybackStateCompat.ACTION_STOP or
                    PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                    PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
                    PlaybackStateCompat.ACTION_PLAY_PAUSE,
            )
            .setState(stateCode, projection.positionMs, 1f)
            .build()
        session.setPlaybackState(pbState)

        // Update the notification with fresh metadata/state.
        updateNotification(session)
    }

    private fun buildNotification(session: MediaSessionCompat): Notification {
        val controller = session.controller
        val metadata = controller?.metadata
        // Review Patch (post-BAL-confirmation, 2026-08-27): a foregrounded-but-unbound session
        // means recoverOrStopIfLostController() surfaced a resumable one — communicate that
        // there is something to tap back into, rather than the generic app-name fallback (which
        // would otherwise be indistinguishable from "just launched, nothing loaded yet").
        val title: String
        val text: String
        if (!sessionBound) {
            title = "OCBP Auto Mixer"
            text = "Mix interrupted — tap to resume"
        } else {
            title = metadata?.getString(MediaMetadataCompat.METADATA_KEY_TITLE) ?: "OCBP Auto Mixer"
            text = metadata?.getString(MediaMetadataCompat.METADATA_KEY_ARTIST) ?: ""
        }

        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setStyle(
                androidx.media.app.NotificationCompat.MediaStyle()
                    .setMediaSession(session.sessionToken)
                    .setShowActionsInCompactView(0, 1),
            )

        // Transport actions: prev / play-pause / next
        val playPauseAction = if (controller?.playbackState?.state == PlaybackStateCompat.STATE_PLAYING) {
            NotificationCompat.Action(
                android.R.drawable.ic_media_pause,
                "Pause",
                buildMediaPendingIntent(ACTION_PAUSE, 1),
            )
        } else {
            NotificationCompat.Action(
                android.R.drawable.ic_media_play,
                "Play",
                buildMediaPendingIntent(ACTION_PLAY, 2),
            )
        }

        builder.addAction(
            NotificationCompat.Action(
                android.R.drawable.ic_media_previous,
                "Previous",
                buildMediaPendingIntent(ACTION_PREV, 0),
            ),
        )
        builder.addAction(playPauseAction)
        builder.addAction(
            NotificationCompat.Action(
                android.R.drawable.ic_media_next,
                "Next",
                buildMediaPendingIntent(ACTION_NEXT, 3),
            ),
        )

        return builder.build()
    }

    private fun updateNotification(session: MediaSessionCompat) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification(session))
    }

    private fun buildMediaPendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, MediaPlaybackService::class.java).apply {
            this.action = action
        }
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /**
     * Story 4.0: handles media transport commands from the notification and Android Auto.
     * Every command dispatches through [MixerController] — no second engine, no second state.
     */
    private class SessionCallback(
        private val controller: MixerController,
    ) : MediaSessionCompat.Callback() {

        override fun onPlay() {
            val state = controller.state.value
            // Play the first paused/held deck, or Deck 1 as fallback. Story 3.12 (Decision C):
            // HELD is included alongside PAUSED — a user-initiated Play from the notification/AA
            // wins (AD-4) and force-starts a warmed-but-held deck immediately rather than waiting
            // for the automation's own boundary.
            for ((deckId, deckState) in state.decks) {
                if (deckState.transportState == DeckTransportState.PAUSED ||
                    deckState.transportState == DeckTransportState.HELD
                ) {
                    controller.onPlayPause(deckId)
                    return
                }
            }
            controller.onPlayPause(DeckId.DECK_1)
        }

        override fun onPause() {
            val state = controller.state.value
            for ((deckId, deckState) in state.decks) {
                if (deckState.transportState == DeckTransportState.PLAYING) {
                    controller.onPlayPause(deckId)
                    return
                }
            }
        }

        override fun onStop() {
            // AD-17: stop = pause (resumable). Stop all playing/paused/held decks. Story 3.12
            // (Decision C): HELD included — controller.onStop's interruptArmedTransition already
            // releases a HELD candidate to a genuine STOPPED, so including it here is
            // belt-and-suspenders defense-in-depth, not load-bearing on its own.
            val state = controller.state.value
            for ((deckId, deckState) in state.decks) {
                if (deckState.transportState == DeckTransportState.PLAYING ||
                    deckState.transportState == DeckTransportState.PAUSED ||
                    deckState.transportState == DeckTransportState.HELD
                ) {
                    controller.onStop(deckId)
                }
            }
        }

        override fun onSkipToNext() {
            // AD-17: skip = advance-now — same command as phone skip (FR-3.6).
            controller.onSkip()
        }

        override fun onSkipToPrevious() {
            // No previous-track in auto-DJ — skip to next is the only direction.
            controller.onSkip()
        }

        override fun onCustomAction(action: String?, extras: Bundle?) {
            // Future extensibility — no custom actions in MVP.
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Story 4.1 (FR-4.2, AD-5): the swipe-away kill path — the activity's onDestroy is NOT
        // guaranteed to run here, so persist the session before releasing the player, seeding the
        // kill/restart resume (AC-1). Idempotent with MainActivity.onDestroy (same overwrite).
        SessionHolder.mixerController?.saveSession()
        super.onTaskRemoved(rootIntent)
        releaseSession()
        stopSelf()
    }

    companion object {
        private const val NOTIFICATION_ID = 1
        private const val CHANNEL_ID = "ocbp_mixer_playback"
        const val ACTION_PLAY = "com.ocbpautomixer.ACTION_PLAY"
        const val ACTION_PAUSE = "com.ocbpautomixer.ACTION_PAUSE"
        const val ACTION_NEXT = "com.ocbpautomixer.ACTION_NEXT"
        const val ACTION_PREV = "com.ocbpautomixer.ACTION_PREV"
    }
}
