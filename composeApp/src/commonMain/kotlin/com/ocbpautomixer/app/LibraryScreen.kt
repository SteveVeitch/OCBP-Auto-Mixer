package com.ocbpautomixer.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.Divider
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Surface
import androidx.compose.material.Text
import androidx.compose.material.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ocbpautomixer.app.ui.UiColors
import com.ocbpautomixer.app.ui.UiShapes
import com.ocbpautomixer.app.ui.UiSpacing
import com.ocbpautomixer.app.ui.UiType
import com.ocbpautomixer.app.ui.editor.EditorEntryIconButton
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
 * Story 2.6: reached from `MixerScreen` via [onTrackTap]'s "Load" affordance / [onBackToMixer]'s
 * nav button — the real deck transport surface now lives in `DeckColumn`, not here (superseding
 * Story 2.3's temporary `DeckOneTransportBar`, which this screen no longer renders).
 */
@Composable
fun LibraryScreen(
    tracks: List<LibraryTrack>,
    options: LibraryFilterOptions,
    filter: LibraryFilter,
    onFilterChange: (LibraryFilter) -> Unit,
    onAddLibrary: () -> Unit,
    onOpenSettings: () -> Unit,
    onBackToMixer: () -> Unit,
    nowPlayingTrackId: Long? = null,
    onTrackTap: (LibraryTrack) -> Unit = {},
    // Story 8.1 (UX-DR26/OGC FR-2): the trailing per-row edit-grid entry. Enabled only while the
    // row's track is in [editorPresentTrackIds] (the bulk presence query: waveform AND committed
    // grid present); a row absent from the set renders the entry visibly disabled — decode/row
    // failures fail closed (an empty set disables every entry). Defaulted so pre-existing call
    // sites compile unchanged.
    editorPresentTrackIds: Set<Long> = emptySet(),
    onOpenEditor: (LibraryTrack) -> Unit = {},
    // Review (UX-DR19/20 frozen AC): the folded view hosts no editor entry anywhere — the caller
    // removes the entries entirely when false (folding while the library is on screen must leave
    // no entry that could open the overlay inside a folded view). Defaulted true so pre-existing
    // call sites compile unchanged.
    editorEntriesVisible: Boolean = true,
) {
    // review, code review 2026-08-15 (on-device finding): statusBarsPadding() - this project
    // targets API 36, which enforces edge-to-edge display; without this, the top app-bar row
    // (Back to Mixer/Settings/Add a library folder) renders under the status bar's own
    // touch-intercepting zone and none of its buttons are reachable on real hardware.
    Column(modifier = Modifier.fillMaxSize().background(UiColors.SurfaceBase).statusBarsPadding()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = UiSpacing.S4, vertical = UiSpacing.S3),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Library", color = UiColors.InkPrimary, style = UiType.Display)
            Row(horizontalArrangement = Arrangement.spacedBy(UiSpacing.S2)) {
                TextButton(onClick = onBackToMixer) {
                    Text("Back to Mixer", color = UiColors.InkPrimary, style = UiType.ControlLabel)
                }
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
                    LibraryRow(
                        track = track,
                        isNowPlaying = track.id == nowPlayingTrackId,
                        onTap = { onTrackTap(track) },
                        editorEnabled = track.id in editorPresentTrackIds,
                        onOpenEditor = { onOpenEditor(track) },
                        editorEntryVisible = editorEntriesVisible,
                    )
                }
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

/**
 * Story 8.1 (UX-DR26/OGC FR-2): restructured into a Row with a trailing ≥48dp edit-grid icon
 * slot. The row's tap-to-load behavior (UX-DR18) is unchanged — the load tap stays a plain
 * `clickable` on the row's text region (kept out of the entry icon's own tap area, and kept out
 * of a merged-semantics wrapper so the entry's independent TalkBack stop survives), the
 * now-playing background and hairline divider are untouched, and the editor entry is
 * visible-but-disabled while the track's waveform/grid is absent (analysis never triggered,
 * AD-8; reason carried in the TalkBack label).
 */
@Composable
private fun LibraryRow(
    track: LibraryTrack,
    isNowPlaying: Boolean,
    onTap: () -> Unit,
    editorEnabled: Boolean,
    onOpenEditor: () -> Unit,
    editorEntryVisible: Boolean,
) {
    Column(modifier = Modifier.fillMaxWidth().background(if (isNowPlaying) UiColors.SurfaceBase else UiColors.SurfaceRaised)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .padding(horizontal = UiSpacing.S4, vertical = UiSpacing.S2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clickable(onClick = onTap),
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
            if (editorEntryVisible) {
                EditorEntryIconButton(
                    contentDescription = when {
                        editorEnabled -> "Edit grid, ${track.title}"
                        else -> "Edit grid, ${track.title}, analysis incomplete"
                    },
                    enabled = editorEnabled,
                    onClick = onOpenEditor,
                    modifier = Modifier.testTag("library edit grid"),
                )
            }
        }
        Divider(color = UiColors.BorderHairline)
    }
}

/** Meta line: "artist · album", falling back to the file name when neither tag is present. */
private fun LibraryTrack.metaLabel(): String {
    val parts = listOfNotNull(artist, album)
        .map { it.trim() }
        .filter { it.isNotEmpty() }
    return if (parts.isEmpty()) fileName else parts.joinToString(" \u00B7 ")
}
