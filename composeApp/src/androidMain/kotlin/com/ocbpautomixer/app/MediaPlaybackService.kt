package com.ocbpautomixer.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import com.ocbpautomixer.core.audio.DeckTransportState
import com.ocbpautomixer.core.core.DeckId
import com.ocbpautomixer.core.core.MediaSessionProjection
import com.ocbpautomixer.core.core.MixerController
import com.ocbpautomixer.core.core.MixerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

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
 */
class MediaPlaybackService : android.app.Service() {

    private var mediaSession: MediaSessionCompat? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var stateCollectorJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        createSession()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (mediaSession == null) createSession()
        // Handle notification action intents (play/pause/next/prev from notification or AA).
        when (intent?.action) {
            ACTION_PLAY -> mediaSession?.controller?.transportControls?.play()
            ACTION_PAUSE -> mediaSession?.controller?.transportControls?.pause()
            ACTION_NEXT -> mediaSession?.controller?.transportControls?.skipToNext()
            ACTION_PREV -> mediaSession?.controller?.transportControls?.skipToPrevious()
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent): android.os.IBinder? = null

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

    private fun createSession() {
        val controller = MediaSessionHolder.controller ?: return
        val session = MediaSessionCompat(this, "OCBPAutoMixer").apply {
            setCallback(SessionCallback(controller))
            isActive = true
        }
        mediaSession = session
        startForeground(NOTIFICATION_ID, buildNotification(session))
        startStateCollector(controller, session)
    }

    private fun releaseSession() {
        stateCollectorJob?.cancel()
        stateCollectorJob = null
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
        val title = metadata?.getString(MediaMetadataCompat.METADATA_KEY_TITLE) ?: "OCBP Auto Mixer"
        val artist = metadata?.getString(MediaMetadataCompat.METADATA_KEY_ARTIST) ?: ""

        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentText(artist)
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
            // Play the first paused deck, or Deck 1 as fallback.
            for ((deckId, deckState) in state.decks) {
                if (deckState.transportState == DeckTransportState.PAUSED) {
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
            // AD-17: stop = pause (resumable). Stop all playing/paused decks.
            val state = controller.state.value
            for ((deckId, deckState) in state.decks) {
                if (deckState.transportState == DeckTransportState.PLAYING ||
                    deckState.transportState == DeckTransportState.PAUSED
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
