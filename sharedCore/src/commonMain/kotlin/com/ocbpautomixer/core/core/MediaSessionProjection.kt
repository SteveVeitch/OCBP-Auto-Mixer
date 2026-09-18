package com.ocbpautomixer.core.core

import com.ocbpautomixer.core.audio.DeckTransportState

/**
 * Story 4.0: Pure projection of [MixerState] into media-session-compatible values.
 * Extracted from `MediaPlaybackService.syncSessionState()` for testability — the Android
 * service delegates to these functions; the projection logic itself is zero-platform.
 *
 * Sample rate is fixed at 48 kHz (AD-15) — used to convert frame positions to milliseconds.
 */
object MediaSessionProjection {

    const val SAMPLE_RATE_HZ = 48_000L

    /**
     * The media session's transport state, mirroring `PlaybackStateCompat` state codes
     * without importing the Android class.
     */
    enum class TransportState {
        PLAYING, PAUSED, STOPPED
    }

    /**
     * Fully-projected media session snapshot. The Android service maps these values
     * directly into `MediaMetadataCompat` / `PlaybackStateCompat` — no transformation
     * needed at the boundary.
     */
    data class MediaProjection(
        val title: String,
        val artist: String,
        val durationMs: Long,
        val transportState: TransportState,
        val positionMs: Long,
    )

    /**
     * Projects the current [MixerState] into a [MediaProjection] for the first
     * available deck (Deck 1 preferred, Deck 2 fallback). Returns `null` when
     * neither deck exists — the caller should leave the session unchanged.
     */
    fun project(state: MixerState): MediaProjection? {
        val deck = state.decks[DeckId.DECK_1]
            ?: state.decks[DeckId.DECK_2]
            ?: return null

        val title = deck.nowPlayingTitle ?: "No track loaded"
        val artist = "" // No artist tag exposed by DeckState in MVP.
        val durationMs = if (deck.totalFrames > 0) {
            deck.totalFrames * 1000L / SAMPLE_RATE_HZ
        } else {
            0L
        }
        val transportState = when (deck.transportState) {
            DeckTransportState.PLAYING -> TransportState.PLAYING
            DeckTransportState.PAUSED -> TransportState.PAUSED
            // Story 3.12 (Decision C, architect Winston 2026-09-14): HELD is an automation-only
            // "warmed and about to play" state with no user-facing meaning of its own — the media
            // notification/Android Auto surface reports it exactly like PAUSED ("Paused", never a
            // new label); "Stopped" is reserved for a genuine STOPPED only.
            DeckTransportState.HELD -> TransportState.PAUSED
            DeckTransportState.STOPPED -> TransportState.STOPPED
        }
        val positionMs = if (deck.totalFrames > 0) {
            deck.positionFrames * 1000L / SAMPLE_RATE_HZ
        } else {
            0L
        }

        return MediaProjection(
            title = title,
            artist = artist,
            durationMs = durationMs,
            transportState = transportState,
            positionMs = positionMs,
        )
    }
}
