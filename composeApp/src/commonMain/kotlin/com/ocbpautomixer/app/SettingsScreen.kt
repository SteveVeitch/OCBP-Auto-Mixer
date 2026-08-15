package com.ocbpautomixer.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.ocbpautomixer.app.ui.UiColors
import com.ocbpautomixer.app.ui.UiShapes
import com.ocbpautomixer.app.ui.UiSpacing
import com.ocbpautomixer.app.ui.UiType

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
) {
    // Keyed on managedFolderName so a freshly (re)opened Settings always starts from the true
    // current label, never a stale edit left over from a cancelled or failed previous attempt.
    var text by remember(managedFolderName) { mutableStateOf(managedFolderName) }

    Column(
        modifier = Modifier.fillMaxSize().padding(UiSpacing.S5),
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
    }
}
