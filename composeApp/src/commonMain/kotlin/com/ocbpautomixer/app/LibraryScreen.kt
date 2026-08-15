package com.ocbpautomixer.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.Button
import androidx.compose.material.Divider
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Surface
import androidx.compose.material.Text
import androidx.compose.material.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ocbpautomixer.app.ui.UiColors
import com.ocbpautomixer.app.ui.UiShapes
import com.ocbpautomixer.app.ui.UiSpacing
import com.ocbpautomixer.app.ui.UiType
import com.ocbpautomixer.core.audio.DeckTransportState
import com.ocbpautomixer.core.metadata.FilterDimension
import com.ocbpautomixer.core.metadata.LibraryFilter
import com.ocbpautomixer.core.metadata.LibraryFilterOptions
import com.ocbpautomixer.core.metadata.LibraryTrack

/**
 * Library browser (Story 1.4, FR-1.1/1.2/1.3): a pure projection of [LibraryTrack] rows already in
 * the SQLite library — no re-scan. Rows carry title/meta/hairline divider and a ≥48dp tap target
 * (UX-DR18). A filter chip bar (UX-DR18 `filter-chip`) filters via plain SQL (AD-11) with
 * include-all clearing every dimension (FR-1.3).
 *
 * Story 2.3: row taps now load+play Deck 1 via [onTrackTap] (temporary, minimal wiring - a real
 * deck UI/transport surface lands in Story 2.6; this is deliberately reusing the existing Library
 * screen per Story 1.3's own Dev Notes, not new product UI).
 */
@Composable
fun LibraryScreen(
    tracks: List<LibraryTrack>,
    options: LibraryFilterOptions,
    filter: LibraryFilter,
    onFilterChange: (LibraryFilter) -> Unit,
    onAddLibrary: () -> Unit,
    onOpenSettings: () -> Unit,
    nowPlayingTrackId: Long? = null,
    nowPlayingTitle: String? = null,
    transportState: DeckTransportState = DeckTransportState.STOPPED,
    transportMessage: String = "",
    onTrackTap: (LibraryTrack) -> Unit = {},
    onPlayPause: () -> Unit = {},
    onStop: () -> Unit = {},
) {
    Column(modifier = Modifier.fillMaxSize().background(UiColors.SurfaceBase)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = UiSpacing.S4, vertical = UiSpacing.S3),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Library", color = UiColors.InkPrimary, style = UiType.Display)
            Row(horizontalArrangement = Arrangement.spacedBy(UiSpacing.S2)) {
                TextButton(onClick = onOpenSettings) {
                    Text("Settings", color = UiColors.InkPrimary, style = UiType.ControlLabel)
                }
                TextButton(onClick = onAddLibrary) {
                    Text("Add a library folder", color = UiColors.InkPrimary, style = UiType.ControlLabel)
                }
            }
        }
        FilterBar(options = options, filter = filter, onFilterChange = onFilterChange)
        // Task 2 (UX-DR5): the list sits on a `surface-raised` panel over the `surface-base` screen.
        Box(modifier = Modifier.weight(1f).fillMaxWidth().background(UiColors.SurfaceRaised)) {
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                items(tracks, key = { it.id }) { track ->
                    LibraryRow(track, isNowPlaying = track.id == nowPlayingTrackId, onTap = { onTrackTap(track) })
                }
            }
        }
        DeckOneTransportBar(
            nowPlayingTitle = nowPlayingTitle,
            transportState = transportState,
            message = transportMessage,
            onPlayPause = onPlayPause,
            onStop = onStop,
        )
    }
}

/**
 * Minimal, temporary Deck 1 transport surface (Story 2.3) - shows the loaded track's title,
 * play/pause/stop, and the AC-5 "can't play" message. Superseded by Story 2.6's real deck UI.
 */
@Composable
private fun DeckOneTransportBar(
    nowPlayingTitle: String?,
    transportState: DeckTransportState,
    message: String,
    onPlayPause: () -> Unit,
    onStop: () -> Unit,
) {
    if (nowPlayingTitle == null && message.isEmpty()) return
    Row(
        modifier = Modifier.fillMaxWidth().background(UiColors.SurfaceBase).padding(horizontal = UiSpacing.S4, vertical = UiSpacing.S3),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = message.ifEmpty { "Deck 1: ${nowPlayingTitle.orEmpty()} (${transportState.name.lowercase()})" },
            color = UiColors.InkPrimary,
            style = UiType.Meta,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (nowPlayingTitle != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(UiSpacing.S2)) {
                Button(onClick = onPlayPause) {
                    Text(if (transportState == DeckTransportState.PLAYING) "Pause" else "Play")
                }
                Button(onClick = onStop) { Text("Stop") }
            }
        }
    }
}

/**
 * Filter chip bar (Story 1.4, UX-DR18): include-all first, then one chip per distinct tag value per
 * dimension. Single-select per dimension, AND across dimensions (a track has one value per tag).
 */
@Composable
private fun FilterBar(
    options: LibraryFilterOptions,
    filter: LibraryFilter,
    onFilterChange: (LibraryFilter) -> Unit,
) {
    LazyRow(
        modifier = Modifier.fillMaxWidth().background(UiColors.SurfaceBase),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = UiSpacing.S4, vertical = UiSpacing.S2),
        horizontalArrangement = Arrangement.spacedBy(UiSpacing.S2),
    ) {
        item(key = "include-all") {
            FilterChip(
                selected = !filter.isActive,
                label = "Include all",
                onClick = { onFilterChange(filter.cleared()) },
            )
        }
        FilterDimension.entries.forEach { dimension ->
            val values = options.valuesFor(dimension)
            if (values.isNotEmpty()) {
                // Distinct key namespaces so an untrusted tag value can never collide with the
                // header key (e.g. a genre literally named "header" — review P3).
                item(key = "${dimension.name}-dimension") {
                    Text(
                        text = dimension.label,
                        color = UiColors.InkSecondary,
                        style = UiType.Meta,
                        modifier = Modifier.padding(start = UiSpacing.S3),
                    )
                }
                items(values, key = { "${dimension.name}-chip-$it" }) { value ->
                    FilterChip(
                        selected = filter.valueFor(dimension) == value,
                        label = value,
                        onClick = { onFilterChange(filter.toggled(dimension, value)) },
                    )
                }
            }
        }
    }
}

/** `filter-chip` (UX-DR18): `sm` rounded, selected = `surface-raised` + `ink-primary`, ≥48dp tap target. */
@Composable
private fun FilterChip(
    selected: Boolean,
    label: String,
    onClick: () -> Unit,
) {
    Surface(
        shape = UiShapes.Sm,
        color = if (selected) UiColors.SurfaceRaised else UiColors.SurfaceBase,
        border = BorderStroke(1.dp, UiColors.BorderHairline),
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            color = if (selected) UiColors.InkPrimary else UiColors.InkSecondary,
            style = UiType.ControlLabel,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = UiSpacing.S3, vertical = UiSpacing.S2),
        )
    }
}

@Composable
private fun LibraryRow(track: LibraryTrack, isNowPlaying: Boolean, onTap: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .background(if (isNowPlaying) UiColors.SurfaceBase else UiColors.SurfaceRaised)
            .clickable(onClick = onTap)
            .padding(horizontal = UiSpacing.S4, vertical = UiSpacing.S2),
        verticalArrangement = Arrangement.spacedBy(UiSpacing.S1),
    ) {
        Text(
            text = track.title,
            color = UiColors.InkPrimary,
            style = MaterialTheme.typography.body1,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = track.metaLabel(),
            color = UiColors.InkSecondary,
            style = UiType.Meta,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    Divider(color = UiColors.BorderHairline)
}

/** Meta line: "artist · album", falling back to the file name when neither tag is present. */
private fun LibraryTrack.metaLabel(): String {
    val parts = listOfNotNull(artist, album)
        .map { it.trim() }
        .filter { it.isNotEmpty() }
    return if (parts.isEmpty()) fileName else parts.joinToString(" \u00B7 ")
}
