package com.ocbpautomixer.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Button
import androidx.compose.material.OutlinedTextField
import androidx.compose.material.Surface
import androidx.compose.material.Text
import androidx.compose.material.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.ocbpautomixer.app.ui.UiColors
import com.ocbpautomixer.app.ui.UiShapes
import com.ocbpautomixer.app.ui.UiSpacing
import com.ocbpautomixer.app.ui.UiType
import com.ocbpautomixer.core.metadata.AnalysisRange
import com.ocbpautomixer.core.metadata.ThemePreference

/**
 * Minimal Settings surface (Story 1.6, AC-1/AC-2): shows the current library location read-only
 * and lets the user rename the managed folder. Not a UX-DR-spec'd screen — none exists anywhere in
 * the UX spine (confirmed via full-text search of DESIGN.md/EXPERIENCE.md) — kept deliberately
 * minimal, reusing existing tokens/conventions rather than inventing new visual language: the
 * `failure` token's border-only convention from Story 1.5's `ReGrantBanner` for the error slot,
 * ≥48dp targets, `sm` shape.
 */
@Composable
fun SettingsScreen(
    libraryLocation: String?,
    managedFolderName: String,
    saving: Boolean,
    errorMessage: String,
    onSave: (String) -> Unit,
    onBack: () -> Unit,
    analysisRange: AnalysisRange,
    onAnalysisRangeSelected: (AnalysisRange) -> Unit,
    // Story 5.9 (AC-5): theme selector parameters.
    themePreference: ThemePreference = ThemePreference.DARK,
    onThemeSelected: (ThemePreference) -> Unit = {},
) {
    // Keyed on managedFolderName so a freshly (re)opened Settings always starts from the true
    // current label, never a stale edit left over from a cancelled or failed previous attempt.
    var text by remember(managedFolderName) { mutableStateOf(managedFolderName) }

    Column(
        // Code review 2026-09-02 (Blind Hunter/Edge Case Hunter): this fixed-height Column had no
        // scroll container - the Analysis section this story adds pushes total content height
        // further toward typical viewport limits, and larger accessibility font scales or the
        // folded/landscape view state (first-class per AD-19) could clip the new chips off-screen
        // with no way to reach them. A no-op when content already fits.
        modifier = Modifier.fillMaxSize().padding(UiSpacing.S5).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(UiSpacing.S4),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Settings", color = UiColors.InkPrimary, style = UiType.Display)
            // review, Story 1.6 code review: disabled while saving (was the only dismiss control
            // that bypassed the save-in-progress guard) and given a ≥48dp target.
            TextButton(onClick = onBack, enabled = !saving, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Back", color = UiColors.InkPrimary, style = UiType.ControlLabel)
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(UiSpacing.S1)) {
            Text("Library location", color = UiColors.InkSecondary, style = UiType.Meta)
            Text(
                text = libraryLocation ?: "No folder granted yet.",
                color = UiColors.InkPrimary,
                style = UiType.ControlLabel,
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(UiSpacing.S2)) {
            Text("Folder name", color = UiColors.InkSecondary, style = UiType.Meta)
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                enabled = !saving,
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            // Error slot (AC-2): `failure` token, border + text only, no fill — matches the
            // established convention from Story 1.5's ReGrantBanner. `liveRegion` (not `role`,
            // since this is a status announcement, not a control — unlike ReGrantBanner, which is
            // clickable) so TalkBack announces the message as soon as it appears (review, Story
            // 1.6 code review: originally had no accessibility semantics at all).
            if (errorMessage.isNotEmpty()) {
                Surface(
                    color = UiColors.SurfaceRaised,
                    shape = UiShapes.Sm,
                    border = BorderStroke(1.dp, UiColors.Failure),
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { liveRegion = LiveRegionMode.Polite },
                ) {
                    Text(
                        text = errorMessage,
                        color = UiColors.InkPrimary,
                        style = UiType.ControlLabel,
                        modifier = Modifier.padding(horizontal = UiSpacing.S3, vertical = UiSpacing.S2),
                    )
                }
            }
        }

        // review, Story 1.6 code review: the standalone "Cancel" button was removed — it was
        // functionally identical to the top-bar "Back" (and had drifted out of sync with it on the
        // save-in-progress guard), which is redundant against this screen's own "kept deliberately
        // minimal" intent.
        Row(horizontalArrangement = Arrangement.spacedBy(UiSpacing.S3)) {
            Button(enabled = !saving, onClick = { onSave(text) }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Save")
            }
        }

        // Story 5.9 (AC-5): Appearance section — theme selector, positioned above Analysis.
        // Same no-separate-Save pattern as the Analysis range chips; exactly one chip selected;
        // gated by !saving to match every other interactive control on this screen.
        Column(verticalArrangement = Arrangement.spacedBy(UiSpacing.S2)) {
            Text("Appearance", color = UiColors.InkSecondary, style = UiType.Meta)
            // Review patch 6: wrap in horizontalScroll so the long "Carbon Black" chip is
            // always reachable on narrow screens or with large font scales.
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(UiSpacing.S2),
            ) {
                ThemePreference.entries.forEach { pref ->
                    ThemeChip(
                        label = pref.displayLabel(),
                        selected = pref == themePreference,
                        enabled = !saving,
                        onClick = { onThemeSelected(pref) },
                    )
                }
            }
        }

        // Story 2.23 (AC-2): the BPM analysis-range selector. Styled after the existing
        // "Library location"/"Folder name" label + the MixWindowChip token choices; exactly one
        // chip is selected at a time and tapping one applies it immediately (no separate 'Save'
        // step, unlike the folder-name field above it).
        Column(verticalArrangement = Arrangement.spacedBy(UiSpacing.S2)) {
            Text("Analysis", color = UiColors.InkSecondary, style = UiType.Meta)
            Row(horizontalArrangement = Arrangement.spacedBy(UiSpacing.S2)) {
                AnalysisRange.entries.forEach { range ->
                    AnalysisRangeChip(
                        label = range.label,
                        selected = range == analysisRange,
                        // Code review 2026-09-02 (Blind Hunter/Edge Case Hunter): every other
                        // interactive control on this screen (Back, the folder-name field, Save) is
                        // gated `enabled = !saving` - this chip row was the one omission, opening a
                        // config read-modify-write race with an in-flight folder-rename save.
                        enabled = !saving,
                        onClick = { onAnalysisRangeSelected(range) },
                    )
                }
            }
        }
    }
}

/** Story 2.23 (AC-2): a single BPM-range chip, copying `MixWindowChip`'s exact token choices (AccentBrand selected / SurfaceRaised idle, InkPrimary text in both states, Sm shape, ≥48dp). */
@Composable
private fun AnalysisRangeChip(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Surface(
        shape = UiShapes.Sm,
        color = if (selected) UiColors.AccentBrand else UiColors.SurfaceRaised,
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clickable(enabled = enabled, onClick = onClick)
            // UX-DR23 floor: role + selection state in one merged TalkBack stop, matching
            // MixWindowChip's own announcement convention.
            .semantics {
                contentDescription = "BPM analysis range, $label, ${if (selected) "selected" else "not selected"}"
            },
    ) {
        Text(
            text = label,
            color = UiColors.InkPrimary,
            style = UiType.ControlLabel,
            modifier = Modifier.padding(horizontal = UiSpacing.S3, vertical = UiSpacing.S2),
        )
    }
}

/** Story 5.9 (AC-5): human-readable label for each [ThemePreference] chip. */
private fun ThemePreference.displayLabel(): String = when (this) {
    ThemePreference.DARK -> "Dark"
    ThemePreference.LIGHT -> "Light"
    ThemePreference.AUTO -> "Auto"
    ThemePreference.CARBON_BLACK -> "Carbon Black"
}

/**
 * Story 5.9 (AC-5): a single theme chip, identical token choices to [AnalysisRangeChip]
 * (AccentBrand selected / SurfaceRaised idle, InkPrimary text, Sm shape, ≥ 48 dp target).
 * TalkBack contentDescription follows the pattern `"Theme, Dark, selected"`.
 */
@Composable
private fun ThemeChip(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Surface(
        shape = UiShapes.Sm,
        color = if (selected) UiColors.AccentBrand else UiColors.SurfaceRaised,
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clickable(enabled = enabled, onClick = onClick)
            .semantics {
                contentDescription = "Theme, $label, ${if (selected) "selected" else "not selected"}"
            },
    ) {
        Text(
            text = label,
            color = UiColors.InkPrimary,
            style = UiType.ControlLabel,
            modifier = Modifier.padding(horizontal = UiSpacing.S3, vertical = UiSpacing.S2),
        )
    }
}
