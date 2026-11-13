package com.ocbpautomixer.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.Button
import androidx.compose.material.MaterialTheme
import androidx.compose.material.OutlinedButton
import androidx.compose.material.Surface
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.unit.dp
import com.ocbpautomixer.app.ui.UiColors
import com.ocbpautomixer.app.ui.UiShapes
import com.ocbpautomixer.app.ui.UiSpacing
import com.ocbpautomixer.app.ui.UiTheme
import com.ocbpautomixer.app.ui.UiType
import com.ocbpautomixer.app.ui.editor.EditorBackHandler
import com.ocbpautomixer.app.ui.editor.EditorAuditionPlan
import com.ocbpautomixer.app.ui.editor.EditorCloseOutcome
import com.ocbpautomixer.app.ui.editor.EditorCueEdit
import com.ocbpautomixer.app.ui.editor.EditorCueSetResult
import com.ocbpautomixer.app.ui.editor.EditorCursor
import com.ocbpautomixer.app.ui.editor.EditorEditState
import com.ocbpautomixer.app.ui.editor.EditorInputBlocker
import com.ocbpautomixer.app.ui.editor.EditorOverlay
import com.ocbpautomixer.app.ui.editor.EditorPillButton
import com.ocbpautomixer.app.ui.editor.EditorPresentation
import com.ocbpautomixer.app.ui.editor.EditorSnapshot
import com.ocbpautomixer.app.ui.editor.EditorSuggestion
import com.ocbpautomixer.app.ui.editor.EditorViewportMath
import com.ocbpautomixer.app.ui.editor.EDITOR_CUE_CLEARED_LINE
import com.ocbpautomixer.app.ui.editor.EDITOR_CUE_PRE_ANCHOR_LINE
import com.ocbpautomixer.app.ui.editor.buildEditorSnapshot
import com.ocbpautomixer.app.ui.editor.editorAnchorSelection
import com.ocbpautomixer.app.ui.editor.editorAuditionConfirmCopy
import com.ocbpautomixer.app.ui.editor.editorAuditionPlan
import com.ocbpautomixer.app.ui.editor.editorCloseRequest
import com.ocbpautomixer.app.ui.editor.editorClosesOn
import com.ocbpautomixer.app.ui.editor.editorComposeSaveOutcome
import com.ocbpautomixer.app.ui.editor.editorCueSetStatus
import com.ocbpautomixer.app.ui.editor.editorPresentation
import com.ocbpautomixer.app.ui.editor.editorTransientGrid
import com.ocbpautomixer.core.core.AuditionOutcome
import com.ocbpautomixer.core.core.Command
import com.ocbpautomixer.core.core.DeckId
import com.ocbpautomixer.core.core.EqBand
import com.ocbpautomixer.core.core.MixerController
import com.ocbpautomixer.core.core.resolveSharedTransportDeck
import com.ocbpautomixer.core.metadata.AudioSource
import com.ocbpautomixer.core.metadata.AnalysisRange
import com.ocbpautomixer.core.metadata.OwnerDocumentOutcome
import com.ocbpautomixer.core.analysis.OwnerGridCalibrationRequest
import com.ocbpautomixer.core.metadata.ThemePreference
import com.ocbpautomixer.core.metadata.AnalysisRepository
import com.ocbpautomixer.core.metadata.IngestResult
import com.ocbpautomixer.core.metadata.LibraryConfigStore
import com.ocbpautomixer.core.metadata.LibraryFilter
import com.ocbpautomixer.core.metadata.LibraryFilterOptions
import com.ocbpautomixer.core.metadata.LibraryRepository
import com.ocbpautomixer.core.metadata.LibraryTrack
import com.ocbpautomixer.core.metadata.NameValidationResult
import com.ocbpautomixer.core.metadata.audioSourceFor
import com.ocbpautomixer.core.metadata.validateManagedFolderName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Process-wide holder for the staged grant so a rotation/fold mid-proposal restores it (same
 * recreation-survival strategy as the SAF picker's `PendingPickRegistry`).
 */
private object StagedGrantRegistry {
    var grant: FolderGrant? = null
}

/** Story 2.6 (AD-19): the app's two top-level screens — Mixer is the default/root screen; Library is reached from it. */
private enum class AppScreen {
    MIXER,
    LIBRARY,
}

/**
 * App root (Story 1.3, FR-1.1): a pure projection of the library — non-empty shows the SQL-backed
 * browse list, empty shows the ingest prompt (UX-DR24). The Story 1.2 grant flow (managed-folder
 * proposal + off-thread ingest) is unchanged and reachable from both states.
 *
 * Story 2.5 (AD-3): [mixerController] owns the single authoritative `MixerState` and the real
 * `Deck`/`AudioEnginePort`/`TrackAnalysisResolver` side effects behind it — this composable is now
 * a pure projection of `mixerController.state` for everything deck-related: it reads state via
 * `collectAsState()` and emits commands via `onTrackTap`/`onPlayPause`/`onStop`, it never mutates
 * deck-related state directly. Replaces Story 2.3's `audioEngine`/`decodePort` params and Story
 * 2.4's `trackAnalysisResolver` param — all three are now constructed once, alongside `Deck`, by
 * the composition root (`MainActivity.kt`/`main.kt`) and wired into a single `MixerController`.
 *
 * Story 8.1 (UX-DR26/OGC FR-2): the Owner Grid/Cue Editor's Editor Overlay is managed HERE —
 * Settings-style root state (a trackId-keyed open record + one-shot snapshot) rendered as an
 * in-place modal sheet over whichever screen is active, per the folded-crossfader overlay
 * precedent.
 */

/** Story 8.1: what the composition root remembers about an open editor — the track it opened for. */
private data class EditorTrackRef(val trackId: Long, val title: String)

/**
 * Story 8.3 (UX-DR33): a confirmed audition — the deck policy chose a merely-PLAYING deck, so the
 * audition waits for the owner's explicit confirm (never an instant restart). [holdsThisTrack]
 * picks the accurate confirm copy.
 */
private data class EditorPendingAudition(
    val deckId: DeckId,
    val startFrame: Long,
    val holdsThisTrack: Boolean,
    /** Review loop 1 (G3): "cursor" (the audition row) or "selected suggestion" (a chip tap). */
    val origin: String = "cursor",
)

@Composable
fun App(
    libraryPicker: LibraryPicker,
    repository: LibraryRepository,
    configStore: LibraryConfigStore,
    grantVerifier: LibraryGrantVerifier,
    libraryScanner: LibraryScanner,
    analysisRepository: AnalysisRepository,
    mixerController: MixerController,
    onViewStateChanged: ((MixerViewState) -> Unit)? = null,
) {
    // The rendered list is kept paired with the filter it was queried for, so a chip tap can never
    // show rows for the previous filter (review P1/P2). `reloadTick` forces a fresh query after an
    // ingest completes so the list, chip options, and total count all land atomically — the gate
    // below can never read stale data across those transitions.
    var listByFilter by remember { mutableStateOf<Pair<LibraryFilter, List<LibraryTrack>>>(LibraryFilter() to emptyList()) }
    var tracksLoaded by remember { mutableStateOf(false) }
    var pendingGrant by remember { mutableStateOf(StagedGrantRegistry.grant) }
    var message by remember { mutableStateOf("") }
    var ingesting by remember { mutableStateOf(false) }
    var pickerOpen by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf(configStore.load().activeFilter) }
    var filterOptions by remember { mutableStateOf(LibraryFilterOptions()) }
    var librarySize by remember { mutableStateOf<Long?>(null) }
    var reloadTick by remember { mutableStateOf(0) }
    var grantBroken by remember { mutableStateOf(false) }
    // review, Story 1.6 code review: rememberSaveable so a fold/rotate keeps the user on the
    // Settings screen instead of silently dropping them back to Library (partial recreation-
    // survival fix; the in-flight-rename state itself is not process-death-safe — deferred).
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var settingsError by remember { mutableStateOf("") }
    var renaming by remember { mutableStateOf(false) }
    // App-lifetime scope: survives activity recreation so an in-flight ingest completes and lands
    // its DB write even across a fold/rotation (a composition-scoped scope would be cancelled).
    val scope = remember { CoroutineScope(Dispatchers.Default) }
    // Story 1.6: reactive (was a one-shot `remember`) so a successful rename is reflected
    // immediately everywhere it's used (e.g. a future GrantProposal re-grant) without an app restart.
    var managedFolderName by remember { mutableStateOf(configStore.load().managedFolderName) }
    // review, Story 1.6 code review: cached once instead of re-read synchronously on the UI thread
    // on every recomposition of the Settings branch.
    var libraryLocation by remember { mutableStateOf(configStore.load().libraryRootUri) }
    // Story 2.23 (AC-2/AC-8): the selected BPM analysis range — mirrored in the config layer so it
    // persists across restarts and is read live by the resolver (no restart needed to take effect).
    var analysisRange by remember { mutableStateOf(configStore.load().analysisRange) }
    // Story 5.9 (AC-4): the selected theme — loaded once from config at composition, persisted on
    // change.  Defaults to DARK so cold-start with no prior config gives the original appearance.
    var themePreference by remember { mutableStateOf(configStore.load().themePreference) }
    // Library BPM/Camelot-key scan: mirrors `ingesting`'s own "long-running background op" gate
    // shape. Neither field is routed through MixerState/Command (AD-3) — a scan is a transient,
    // maintenance-only side channel, not a mixing/automation concept, exactly like `ingesting`/
    // `message` already are for library ingest. Raw counts (not just formatted text) are kept so
    // the progress-bar UI can compute a live fill fraction, not just display a label.
    var scanningLibrary by remember { mutableStateOf(false) }
    var libraryScanProcessed by remember { mutableStateOf(0) }
    var libraryScanTotal by remember { mutableStateOf(0) }

    // Story 2.5 (AD-3): the single authoritative MixerState, read as Compose state - this
    // composable never mutates deck-related fields directly, only reads this projection and
    // emits commands via mixerController.onTrackTap/onPlayPause/onStop.
    val mixerState by mixerController.state.collectAsState()
    // Story 7.5 (AD-35): the committed blend-timing projection — same side-band discipline as the
    // waveforms below (display data, never mixer state). Collected as state so an arm/clear event
    // recomposes exactly the deck strips that display it.
    val blendTimingMarkers by mixerController.blendTimingMarkers.collectAsState()
    val deck1State = mixerState.decks.getValue(DeckId.DECK_1)
    val deck2State = mixerState.decks.getValue(DeckId.DECK_2)
    // Story 5-4 (AC: session-safe): waveform overview bins fetched per nowPlayingTrackId from the
    // sidecar and memoized at the composition boundary - display data only (Dev Notes contract
    // boundary), deliberately NOT MixerState, so the frozen session schema (Story 3.7) and AD-5
    // are untouched. Like every other DB read in this file the query runs off the UI thread; a
    // dead row / corrupt blob degrades to null = no strip, never a zero-guess. Keyed on
    // nowPlayingTrackId so the same track's pixels are fetched once and a load/stop/reload
    // re-fetches only on actual change.
    var deck1Waveform by remember { mutableStateOf<List<Float>?>(null) }
    var deck2Waveform by remember { mutableStateOf<List<Float>?>(null) }
    // Diagnosis fix 2026-09-16 (session-2): keying on nowPlayingTrackId alone meant the fetch ran
    // the moment a track loaded — BEFORE the analysis lane resolved — and never re-ran, so a
    // successful in-session detection (bpm lands later via DeckAnalysisResolved, DeckState.kt:60)
    // never painted its waveform strip for the rest of the session. Re-keying on (trackId, bpm)
    // re-fetches exactly when this track's analysis resolves; a reload is still covered because
    // DeckTrackLoaded resets bpm to null first (same trackId, changed bpm = new key).
    LaunchedEffect(deck1State.nowPlayingTrackId, deck1State.bpm) {
        val trackId = deck1State.nowPlayingTrackId
        // Story 5-4 review patch (2026-09-18): fail closed the instant this key changes — a
        // non-null->non-null track swap (every auto-mix transition loads the incoming deck
        // mid-crossfade) must never keep rendering the previous track's bins behind the new
        // track's progress line while the per-track fetch below is in flight. null first, then the
        // fresh read repaints from whatever this track's sidecar row holds (or stays null if it
        // holds a dead/corrupt row — no strip, never a wrong-track guess).
        deck1Waveform = null
        deck1Waveform = if (trackId == null) {
            null
        } else {
            withContext(Dispatchers.Default) {
                runCatching { analysisRepository.loadAnalysis(trackId) }.getOrNull()?.waveformOverview
            }
        }
    }
    LaunchedEffect(deck2State.nowPlayingTrackId, deck2State.bpm) {
        // (mirror of deck 1: same fail-closed-on-swap contract, same patch)
        val trackId = deck2State.nowPlayingTrackId
        deck2Waveform = null
        deck2Waveform = if (trackId == null) {
            null
        } else {
            withContext(Dispatchers.Default) {
                runCatching { analysisRepository.loadAnalysis(trackId) }.getOrNull()?.waveformOverview
            }
        }
    }
    // Story 8.1 (UX-DR26/OGC FR-2): the Editor Overlay's open state — trackId-keyed
    // (Settings-style root state) plus the one-shot snapshot it renders. Snapshot-at-open: ONE
    // `loadAnalysis` call keyed on the opened trackId, mirroring the per-deck fetch above
    // (null-first fail-closed, `Dispatchers.Default` + runCatching, re-key pattern) — the
    // overlay never re-renders on deck state changes (no live-follow; deck transitions neither
    // repaint nor close it) and never triggers analysis (AD-8).
    //
    // Story 8.3: the hoisted calibration edit state (remembered per snapshot — the candidate the
    // canvas previews, the ±2% baseline, the primitive provenance), the OWNER-badge presence
    // (the row's at snapshot time ORed with "a save landed this session"), the booth-voice
    // status line (most recent action wins: save outcome / audition refusal / SET AS BAR 1),
    // the snapshot-open audition gate, and the two App-root modal decisions (the save-or-discard
    // prompt and the audition confirm). All reset on every snapshot landing below.
    var editorEdit by remember { mutableStateOf<EditorEditState?>(null) }
    // Story 8.5: the badge's owner-doc presence, split into the row's two halves and kept
    // current with THIS session's landed saves/clears (the row is not refetched on save): a
    // landed grid save flips the grid half; a landed cue save/clear moves the cue half — so a
    // landed cue clear on a row with no calibration reads ENGINE (the I/O matrix's badge rule).
    var editorOwnerGridPresent by remember { mutableStateOf(false) }
    var editorOwnerCuePresent by remember { mutableStateOf(false) }
    var editorStatus by remember { mutableStateOf<String?>(null) }
    var editorAuditionBlocked by remember { mutableStateOf(false) }
    var editorPendingClose by remember { mutableStateOf(false) }
    var editorPendingAudition by remember { mutableStateOf<EditorPendingAudition?>(null) }
    var editorTrack by remember { mutableStateOf<EditorTrackRef?>(null) }
    var editorSnapshot by remember { mutableStateOf<EditorSnapshot?>(null) }
    LaunchedEffect(editorTrack?.trackId) {
        val ref = editorTrack
        // Story 8.3: the per-session editor state resets with every fetch — a fresh open (or a
        // close) never inherits a previous track's candidate, status, or audition gate.
        editorEdit = null
        editorOwnerGridPresent = false
        editorOwnerCuePresent = false
        editorStatus = null
        editorAuditionBlocked = false
        if (ref == null) {
            editorSnapshot = null
            return@LaunchedEffect
        }
        editorSnapshot = null
        val snapshot = withContext(Dispatchers.Default) {
            runCatching { analysisRepository.loadAnalysis(ref.trackId) }
                .getOrNull()
                ?.let { analysis -> buildEditorSnapshot(ref.trackId, ref.title, analysis) }
        }
        editorSnapshot = snapshot
        if (editorPresentation(ref.trackId, snapshot) == EditorPresentation.Loading) {
            // Fail-closed: the row cannot render an editor (presence drifted between the entry
            // gate and the fetch, a degenerate grid, a missing verified length) — never a stuck
            // invisible blocker, never a broken overlay. Nothing was written; the owner simply
            // stays where they were.
            editorTrack = null
            return@LaunchedEffect
        }
        // Story 8.3: the hoisted edit state seeds from the fresh snapshot's Effective Grid — the
        // App callbacks mutate THIS instance (the render's `?: EditorEditState.of(...)` fallback
        // covers only the fetch-in-flight window; without this seed every primitive, SAVE, and
        // audition press would no-op silently on a null editorEdit). A null snapshot (the
        // fail-closed auto-close below) has nothing to seed.
        // Story 8.5: the saved cue rides the same seed (the edit state's cue baseline), and the
        // badge halves seed from the row's decoded owner documents.
        snapshot?.let { built ->
            editorEdit = EditorEditState.of(built.grid, built.cueFrame)
            editorOwnerGridPresent = built.ownerGridSet
            editorOwnerCuePresent = built.cueFrame != null
        }
        // Story 8.3 (Design Note, audition-disabled evaluation): the armed/in-flight gate is
        // evaluated ONCE at snapshot-open (8.1's no-live-follow contract) and enforced AGAIN at
        // press time in the controller — a track that becomes armed while the overlay is open
        // gets the press-time refusal + microcopy instead of a live-following disabled state.
        editorAuditionBlocked = mixerController.isTrackAnchoringMixCycle(ref.trackId)
    }
    // Story 2.10 (AC-1): which deck the Library load flow targets — set by the deck's own Load
    // button before navigating to the Library screen, consumed by onTrackTap (dispatch + new-load
    // check) and LibraryScreen's now-playing highlight. Defaults to Deck 1 (the pre-2.10 behavior).
    var loadTargetDeck by remember { mutableStateOf(DeckId.DECK_1) }
    // Story 2.6 (AD-19): Mixer is the default/root screen; Library is reached from it via the
    // deck's "Load" affordance and returned from either automatically (after a track loads) or
    // via LibraryScreen's own "Back to Mixer" button.
    var screen by remember { mutableStateOf(AppScreen.MIXER) }
    // Story 8.1: bulk presence for the library rows' editor entries — re-fetched whenever the
    // rendered library view changes (filter, ingest, reload tick) AND on every library
    // re-entry, so a row whose analysis completes in the background picks up its entry the
    // next time the library view is shown (review: the deck entry re-keys on (trackId, bpm)
    // and enables promptly; the library rows re-key on the view instead). Fail-closed: a
    // failed query leaves the set empty (every entry disabled) — decode/row failures never
    // enable an entry.
    var editorPresentTrackIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    LaunchedEffect(listByFilter, tracksLoaded, screen) {
        if (!tracksLoaded) return@LaunchedEffect
        editorPresentTrackIds = withContext(Dispatchers.Default) {
            runCatching { analysisRepository.trackIdsWithWaveformAndGrid() }.getOrDefault(emptySet())
        }
    }
    var userSelectedViewState by remember { mutableStateOf(MixerViewState.UNFOLDED) }
    val viewState = rememberMixerViewState(userSelectedViewState)
    // Story 2.22 (AC-5): surface the resolved view state to the composition root so the desktop
    // main.kt can resize the OS window to match the Fold7 AVD per state (Android passes null).
    LaunchedEffect(viewState) {
        onViewStateChanged?.invoke(viewState)
    }
    LaunchedEffect(Unit) {
        // review, code review 2026-08-15: restores the pre-Story-2.5 user-visible feedback for an
        // audio-engine start failure (previously `message = "Could not start the audio engine."`
        // was lost when the LaunchedEffect poller was replaced by mixerController.start()).
        mixerController.start(onEngineStartFailed = { message = "Could not start the audio engine." })
    }

    /**
     * Story 8.1 (UX-DR26/OGC FR-2): opens the Editor Overlay for a track — the composition
     * root's trackId-keyed open record; the one-shot snapshot fetch is the LaunchedEffect above.
     */
    fun openEditor(trackId: Long, title: String) {
        editorTrack = EditorTrackRef(trackId = trackId, title = title)
    }

    /** Story 8.3: close the editor and every piece of per-session editor state with it. */
    fun closeEditorNow() {
        editorTrack = null
        editorSnapshot = null
        editorEdit = null
        editorOwnerGridPresent = false
        editorOwnerCuePresent = false
        editorStatus = null
        editorAuditionBlocked = false
        editorPendingClose = false
        editorPendingAudition = null
    }

    /**
     * Story 8.3 (UX-DR35/State Patterns "Unsaved in-editor edits"): every close affordance — the
     * CLOSE pill, the system back seam, and the fold effect — routes through the same pure
     * decision ([editorCloseRequest]): a clean editor closes silently (the 8.1 contract), unsaved
     * edits raise the App-root save-or-discard prompt instead (never silent loss).
     *
     * Review 2026-11-11 (l): one editor modal at a time — raising the close prompt clears the
     * audition confirm (and vice versa in [requestAuditionFrom]). The BACK seam's own
     * prompt-up dismissal is routed at the [EditorBackHandler] call site: a second back press
     * dismisses the prompt (its "keep editing"), while the fold effect keeps re-asserting it.
     */
    fun requestCloseEditor() {
        when (editorCloseRequest(hasUnsavedEdits = editorEdit?.hasUnsavedEdits == true)) {
            EditorCloseOutcome.CloseSilently -> closeEditorNow()
            EditorCloseOutcome.PromptUnsaved -> {
                editorPendingClose = true
                editorPendingAudition = null
            }
        }
    }

    // Story 8.1 (I/O matrix): a view-state change to folded closes the overlay — Story 8.3
    // renegotiates the mid-edit case: folding with unsaved edits prompts "save or discard?" at
    // the App root instead of closing (never silent loss). The FOLDED decision lives in the
    // model's [editorClosesOn] and the prompt routing in [editorCloseRequest] — both pure and
    // unit-tested (the windowSizeFor precedent — App itself has no composable harness).
    LaunchedEffect(viewState) {
        if (editorClosesOn(viewState) && editorTrack != null) {
            requestCloseEditor()
        }
    }

    /**
     * Story 8.3 (UX-DR35): builds the calibration request from the hoisted candidate and commits
     * it through 8.2's [MixerController.saveOwnerGridCalibration] (the AD-3 dispatch + the
     * control-thread guarded write). Outcomes surface as booth-voice status lines; a Saved
     * outcome ADOPTS the candidate as the new baseline (dirty clears, the badge flips OWNER SET)
     * and runs [onSaved] (the prompt's save-and-close path); every failure keeps the edits
     * retained and (when the save came from the prompt) keeps the editor open to retry.
     *
     * Story 8.5: the save is TWO-PART when both the grid and the cue are dirty — the GRID write
     * first (the Design Note: the cue write's internal snap must see the post-calibration row),
     * then the CUE write through [MixerController.saveOwnerCue]/[MixerController.clearOwnerCue]
     * (the same guarded writer — never a new write path), SKIPPED whenever the live edit
     * instance was replaced by an interim press (the stale capture never writes — `cueRan=false`
     * for the compose, regardless of the grid part's outcome). The composed outcome is the pure
     * [editorComposeSaveOutcome]: close only when every dirty part landed, the grid part's line
     * wins on its failure, a landed part adopts its baseline even when the other failed, and a
     * landed cue save/clear moves the badge's cue half (counting this session's landed writes).
     *
     * Review 2026-11-11 (j): the two save-in-flight race guards, both keyed on captures taken at
     * launch — (1) the editor-SESSION token ([editorTrack]): an outcome landing after the editor
     * was closed/reopened belongs to a dead session and mutates NOTHING (status/baseline/
     * pendingClose), checked after EACH part; (2) the [EditorEditState] INSTANCE, checked once at
     * COMPOSE time (after both writes settled): an interim press replaced the live state while a
     * part flew, so no landed write adopts over it — the newer edits stay and the status line
     * asks for a second save (a landed part still counts for the badge — the DB truth).
     */
    fun saveEditorCalibration(onSaved: () -> Unit = {}) {
        val snapshot = editorSnapshot ?: return
        val edit = editorEdit ?: return
        if (!edit.hasUnsavedEdits) return
        val sessionAtLaunch = editorTrack
        scope.launch {
            // Part 1 — the grid write (when the grid is dirty).
            var gridOutcome: OwnerDocumentOutcome? = null
            if (edit.dirty) {
                val request = OwnerGridCalibrationRequest(
                    anchorFrame = edit.candidateAnchorFrame,
                    intervalFrames = edit.candidateIntervalFrames,
                    primitivesApplied = edit.primitivesApplied,
                )
                val outcome = runCatching { mixerController.saveOwnerGridCalibration(snapshot.trackId, request) }
                if (editorTrack !== sessionAtLaunch) return@launch
                // The badge's grid half flips on every landed grid save for THIS session.
                if (outcome.getOrNull() is OwnerDocumentOutcome.Saved) editorOwnerGridPresent = true
                gridOutcome = outcome.getOrNull()
            }
            // Part 2 — the cue write (when the cue is dirty AND the live edit state is still the
            // captured instance). The interim-instance guard runs here REGARDLESS of the grid
            // part's outcome: an interim press replaced the edit while a part flew, so part 2
            // never writes from the stale capture — the replaced edits ask for their own save
            // (the landed grid still counts for the badge). The pending edit picks the guarded
            // entry point: Set → saveOwnerCue (the exact frame; the writer snaps the reading
            // against the CURRENT row), Cleared → clearOwnerCue (idempotent).
            var cueRan = false
            var cueOutcome: OwnerDocumentOutcome? = null
            if (edit.cueDirty && editorEdit === edit) {
                cueRan = true
                val outcome = when (val pending = edit.pendingCue) {
                    is EditorCueEdit.Set -> runCatching { mixerController.saveOwnerCue(snapshot.trackId, pending.exactFrame) }
                    EditorCueEdit.Cleared, null -> runCatching { mixerController.clearOwnerCue(snapshot.trackId) }
                }
                if (editorTrack !== sessionAtLaunch) return@launch
                // The badge's cue half moves on every landed cue save/clear for THIS session.
                when (outcome.getOrNull()) {
                    is OwnerDocumentOutcome.Saved -> editorOwnerCuePresent = edit.pendingCue !is EditorCueEdit.Cleared
                    else -> Unit
                }
                cueOutcome = outcome.getOrNull()
            }
            // The composed outcome — the pure decision (the [editorCloseRequest] precedent). The
            // compose-time instance check covers BOTH parts: a landed write never adopts over
            // newer edits. The (j) dead-session discipline closes here too: a session that died
            // before the body ran (a clean grid never passes part 1's check) mutates NOTHING —
            // the compose's own dead-session branch stays as defensive depth only.
            if (editorTrack !== sessionAtLaunch) return@launch
            val composed = editorComposeSaveOutcome(
                edit = edit,
                sessionUnchanged = editorTrack === sessionAtLaunch,
                sameEditInstance = editorEdit === edit,
                gridRan = edit.dirty,
                gridOutcome = gridOutcome,
                cueRan = cueRan,
                cueOutcome = cueOutcome,
            )
            composed.nextEdit?.let { editorEdit = it }
            editorStatus = composed.statusLine
            if (composed.closeEditor) onSaved() else editorPendingClose = false
        }
    }

    /**
     * Story 8.3: the confirmed audition — resolve the source, build the transient, start it.
     * Review 2026-11-11: (h) a tombstoned row still resolves through [repository.getById] — it
     * refuses with accurate copy instead of auditioning into a guaranteed load failure; (i) the
     * row's artist rides the load so the deck strip keeps it (the manual tap path's precedent);
     * (g) a cancelled launch rethrows ([CancellationException]) instead of masquerading as a
     * LOAD_FAILED refusal; (k) the audition action starts by clearing the stale status line so
     * the audition-disabled fallback can show again.
     */
    fun startAudition(deckId: DeckId, startFrame: Long) {
        val snapshot = editorSnapshot ?: return
        val edit = editorEdit ?: return
        editorStatus = null
        editorPendingAudition = null
        scope.launch {
            // The editor keys on the trackId; the library row carries the URI the engine path
            // needs. A row that vanished under the editor refuses with a status line.
            val track = runCatching { repository.getById(snapshot.trackId) }.getOrNull()
            if (track == null) {
                editorStatus = "This track is no longer in your library."
                return@launch
            }
            // Review 2026-11-11 (h): the tombstone sweep keeps removed files' rows (flagged
            // `missing`) — a tombstoned track's URI cannot load; refuse with accurate copy.
            if (track.missing) {
                editorStatus = "This track's file is no longer in your folder."
                return@launch
            }
            val source = audioSourceFor(track.uri)
            // Story 8.3 (AD-29): the UNSAVED in-editor grid rides the load as a one-generation
            // transient — never written to the sidecar (the pure [editorTransientGrid] pins the
            // transient-only-when-dirty rule).
            val transient = editorTransientGrid(edit, dirty = edit.dirty)
            val outcome = runCatching {
                mixerController.onAuditionTrack(
                    deckId = deckId,
                    trackId = snapshot.trackId,
                    title = snapshot.title,
                    source = source,
                    artist = track.artist,
                    transientGrid = transient,
                    startFrame = startFrame,
                )
            }.getOrElse {
                // Review 2026-11-11 (g): a cancelled launch rethrows — only a real failure
                // masquerades as the LOAD_FAILED refusal.
                if (it is CancellationException) throw it
                AuditionOutcome.Refused(AuditionOutcome.Refused.Reason.LOAD_FAILED)
            }
            when (outcome) {
                is AuditionOutcome.Started -> Unit // the deck playing from the cursor is the feedback
                is AuditionOutcome.Refused -> editorStatus = when (outcome.reason) {
                    AuditionOutcome.Refused.Reason.ARMED_IN_FLIGHT ->
                        "Track is mid-transition — audition unavailable."
                    AuditionOutcome.Refused.Reason.UNDECODABLE -> Command.CANNOT_PLAY_MESSAGE
                    AuditionOutcome.Refused.Reason.LOAD_FAILED ->
                        "The audition couldn't load that track. Try again."
                }
            }
        }
    }

    /**
     * Story 8.3 (UX-DR33): the AUDITION press — the deck policy ([editorAuditionPlan], evaluated
     * from the live mixer state at press time) either starts the audition or raises the confirm
     * dialog for a merely-PLAYING target. The controller re-refuses at press time (armed/in-flight,
     * undecodable) and the refusal surfaces as the status line.
     *
     * Review 2026-11-11 (l): one editor modal at a time — raising the audition confirm clears
     * the save-or-discard prompt (and vice versa in [requestCloseEditor]).
     */
    fun requestAuditionAtFrame(startFrame: Long, origin: String = "cursor") {
        val snapshot = editorSnapshot ?: return
        val state = mixerController.state.value
        when (val plan = editorAuditionPlan(state.decks[DeckId.DECK_1], state.decks[DeckId.DECK_2], snapshot.trackId)) {
            is EditorAuditionPlan.Direct -> startAudition(plan.deckId, startFrame)
            is EditorAuditionPlan.NeedsConfirm -> {
                editorPendingClose = false
                editorPendingAudition = EditorPendingAudition(plan.deckId, startFrame, plan.holdsThisTrack, origin)
            }
        }
    }

    /** The cursor-driven AUDITION press (the audition row) — the same policy, cursor frame as the start. */
    fun requestAuditionFrom(cursor: EditorCursor?) {
        val startFrame = cursor?.frame ?: return
        requestAuditionAtFrame(startFrame)
    }

    /**
     * Story 8.4 (OGC FR-6): a Suggest chip's tap — audition that persisted candidate frame through
     * the existing policy path. The chip tap never moves the audition cursor and never touches the
     * grid (UX-DR31: Suggest proposes, the owner disposes).
     */
    fun auditionEditorSuggestion(frame: Long) {
        // Review loop 1 (G3): a chip audition's confirm copy names the suggestion, not a cursor.
        requestAuditionAtFrame(frame, origin = "selected suggestion")
    }

    /**
     * Story 8.4 (OGC FR-6, the settled APPLY rule): the selected chip's bar line becomes the
     * candidate anchor as ONE `BAR_INDEX_NUDGE` primitive — the same edit flow as the bar-index
     * primitives, so the dirty dot lights and nothing is written until SAVE.
     */
    fun applyEditorSuggestion(suggestion: EditorSuggestion) {
        val snapshot = editorSnapshot ?: return
        // Review loop 1 (G2): the sibling primitives' discipline — clear the stale status line
        // first and claim "Bar 1 set at …" only when the transform actually moved the anchor;
        // a no-op APPLY (chip at the current anchor) claims nothing and dirties nothing.
        val before = editorEdit
        editorStatus = null
        val moved = before?.applySuggestedAnchor(suggestion.frame, snapshot.grid.totalFrames)
        editorEdit = moved
        if (moved != null && moved != before) {
            editorStatus = "Bar 1 set at ${EditorViewportMath.formatTime(suggestion.frame)}."
        }
    }

    /**
     * Story 8.5 (OGC FR-7, UX-DR32): SET CUE at the audition cursor — the pending cue is an
     * in-editor preview (nothing writes until SAVE). Review loop G2 discipline (NOT
     * [setEditorAnchorFromCursor]'s unconditional claim — the G2k defer): the stale status line
     * clears first, "Cue set at bar n." claims only on a REAL state change (a re-set at the
     * already-pending exact frame claims nothing), and the pre-anchor refusal claims its own
     * line without creating a cue.
     */
    fun setEditorCue(cursor: EditorCursor?) {
        val snapshot = editorSnapshot ?: return
        val before = editorEdit ?: return
        val frame = cursor?.frame ?: return
        editorStatus = null
        when (val result = before.setCueAt(frame, before.candidateSpan(snapshot.grid.totalFrames))) {
            is EditorCueSetResult.Applied ->
                if (result.edit != before) {
                    editorEdit = result.edit
                    editorStatus = editorCueSetStatus(result.barNumber)
                }
            EditorCueSetResult.PreAnchor -> editorStatus = EDITOR_CUE_PRE_ANCHOR_LINE
        }
    }

    /** Story 8.5 (OGC FR-7): CLEAR CUE — the pending removal is a preview; the guarded clear happens on SAVE. G2: claims only when something was actually cleared. */
    fun clearEditorCue() {
        val before = editorEdit ?: return
        editorStatus = null
        val cleared = before.clearedCue() ?: return
        editorEdit = cleared
        editorStatus = EDITOR_CUE_CLEARED_LINE
    }

    /** Story 8.3 (UX-DR28): SET AS BAR 1 — the bar line the cursor grips becomes the anchor. */
    fun setEditorAnchorFromCursor(cursor: EditorCursor?) {
        val element = editorAnchorSelection(cursor) ?: return
        val snapshot = editorSnapshot ?: return
        editorEdit = editorEdit?.setAnchorToBarLine(element)
        editorStatus = "Bar 1 set at ${EditorViewportMath.formatTime(element.frame)}."
    }

    /**
     * Story 8.3 (UX-DR28): ±1 BAR — the anchor nudges whole bars; a refused step changes nothing.
     * Review 2026-11-11 (k): each primitive action clears the stale status line first, so the
     * audition-disabled fallback ("No audition cursor yet.") can show again after any action.
     */
    fun nudgeEditorAnchor(bars: Long) {
        val snapshot = editorSnapshot ?: return
        editorStatus = null
        editorEdit = editorEdit?.nudgeBars(bars, snapshot.grid.totalFrames)
    }

    /** Story 8.3 (UX-DR29): ±1/±½ BEAT — the anchor rotates within the bar (status line cleared first). */
    fun rotateEditorAnchor(halfBeats: Int) {
        val snapshot = editorSnapshot ?: return
        editorStatus = null
        editorEdit = editorEdit?.rotateHalfBeats(halfBeats, snapshot.grid.totalFrames)
    }

    /** Story 8.3 (UX-DR30): the interval micro-stretch ± step (±0.1 BPM, AD-29 bound; status cleared first). */
    fun stretchEditorInterval(steps: Long) {
        editorStatus = null
        editorEdit = editorEdit?.stretchInterval(steps)
    }

    /** Story 8.3 (UX-DR35): REVERT restores the last saved state (status line cleared first). */
    fun revertEditorEdits() {
        editorStatus = null
        editorEdit = editorEdit?.reverted()
    }

    fun onTrackTap(track: LibraryTrack) {
        // Story 3.1 (Task 1): the content://-prefix-vs-plain-path check previously lived inline
        // here; promoted to sharedCore's audioSourceFor(uri) so HarmonicBpmPicker (sharedCore) can
        // build the same AudioSource without depending on composeApp (AD-18). Behavior unchanged.
        val source = audioSourceFor(track.uri)
        // Story 2.10 (AC-1): the Library load flow targets whichever deck asked for it — dispatch
        // and the "new load" navigation check both compare against loadTargetDeck's state.
        val targetState = when (loadTargetDeck) {
            DeckId.DECK_1 -> deck1State
            DeckId.DECK_2 -> deck2State
        }
        // review, code review 2026-08-15: only navigate back to Mixer when a genuinely NEW track
        // is being loaded — re-tapping the already-loaded track is a pure play/pause toggle
        // (MixerController.onTrackTap's own first check) and must not yank the user out of the
        // Library screen while they're just toggling playback mid-browse.
        val isNewLoad = targetState.nowPlayingTrackId != track.id
        mixerController.onTrackTap(loadTargetDeck, track.id, track.title, source, track.artist)
        if (isNewLoad) {
            // Story 2.6 (EXPERIENCE.md IA: "Library browser reached from Mixer -> load Deck 1/2"):
            // return to the deck the user just loaded.
            screen = AppScreen.MIXER
        }
    }

    // Startup grant verification + open-time tombstone sweep (AC-1/AC-3, AD-22): a revoked or dead
    // root is flagged for re-grant (never silently dropped); a live root is swept so removed files
    // are tombstoned (hidden) at open. All I/O runs off the UI thread; the sweep never deletes rows.
    LaunchedEffect(Unit) {
        val initial = runCatching { configStore.load() }.getOrNull() ?: return@LaunchedEffect
        val root = initial.libraryRootUri
        if (root.isNullOrBlank()) return@LaunchedEffect
        val verify = withContext(Dispatchers.Default) { runCatching { grantVerifier.verify(root) } }
        val alive = verify.getOrDefault(false)
        if (verify.isFailure) message = "Could not check your library folder."
        if (alive) {
            val sweep = withContext(Dispatchers.Default) {
                runCatching {
                    // Story 1.7 (W1): scan excludes the app's own managed folder so its copies
                    // are never indexed; because those URIs drop out of `present`, the sweep's
                    // tombstoneSweep marks any pre-existing managed-folder rows missing (kept, not
                    // deleted) — the automatic heal for libraries that already have duplicates.
                    val present = libraryScanner.scan(root, managedFolderName).map { it.uri }
                    repository.tombstoneSweep(root, present)
                }
            }
            if (sweep.isFailure) message = "Could not refresh your library."
        }
        grantBroken = !alive
        if (initial.libraryGrantBroken != grantBroken) {
            runCatching { configStore.save(initial.copy(libraryGrantBroken = grantBroken)) }
        }
        // Re-query so tombstoned rows disappear from the projection immediately.
        reloadTick += 1
    }

    // Library projection (Story 1.4, AD-11): re-queries list + chip options + total count together
    // off the UI thread on every filter change and after each ingest, so the rendered filter pair,
    // the empty-state gate, and the chip bar are always consistent with each other. The extra
    // options/count refresh per chip tap is a handful of DISTINCT full scans at MVP scale (defer
    // item on NFR-3 indexing).
    LaunchedEffect(filter, reloadTick) {
        withContext(Dispatchers.Default) {
            runCatching {
                val list = repository.list(filter)
                val options = repository.filterOptions()
                val count = repository.count()
                Triple(list, options, count)
            }
        }.onSuccess { (list, options, count) ->
            listByFilter = filter to list
            filterOptions = options
            librarySize = count
            // review, Story 1.5: a prior error (e.g. "Could not check your library folder.") must
            // not linger once a load genuinely succeeds afterward — never a stale failure message.
            message = ""
        }.onFailure { message = "Could not load the library." }
        tracksLoaded = true
    }

    fun stageGrant(grant: FolderGrant?) {
        StagedGrantRegistry.grant = grant
        pendingGrant = grant
    }

    fun pickAndStage() {
        if (pickerOpen || ingesting) return
        pickerOpen = true
        libraryPicker.pickFolder { grant ->
            pickerOpen = false
            if (grant == null) {
                message = "No folder selected."
            } else {
                stageGrant(grant)
                message = ""
            }
        }
    }

    /**
     * Story 4.1 review decision D3: the active filter also persists via the config layer
     * (`LibraryConfig.activeFilter`) so it survives app kill/restart — the frozen `SessionSnapshot`
     * v1 schema deliberately has no filter carrier. Same load-copy-save discipline as
     * [persistConfig]; a config write failure never disturbs the in-memory filter (runCatching).
     */
    fun setFilter(newFilter: LibraryFilter) {
        filter = newFilter
        runCatching {
            configStore.save(configStore.load().copy(activeFilter = newFilter))
        }
    }

    fun onIngestDone(result: IngestResult) {
        ingesting = false
        message = if (result.total == 0) {
            "No audio files found in that folder."
        } else {
            "Indexed ${result.added} new, ${result.updated} refreshed, ${result.failed} failed."
        }
    }

    fun startIngest(sources: List<AudioSource>) {
        ingesting = true
        scope.launch {
            val result = runCatching { repository.ingest(sources) }
            withContext(Dispatchers.Main) {
                result.onSuccess(::onIngestDone).onFailure {
                    ingesting = false
                    message = "Ingest failed."
                }
                // Re-query with the CURRENT filter (never the filter captured at launch — review
                // P1): the LaunchedEffect above reads `filter` at completion time, so a chip tapped
                // mid-ingest wins.
                reloadTick += 1
            }
        }
    }

    /**
     * Renames the managed folder and persists the new label (AC-3, AC-4, Story 1.6). Runs off the
     * UI thread (the `scope` here is already `Dispatchers.Default`, matching every other SAF/file
     * call in this codebase). On success, reconciles the library against the (possibly) renamed
     * folder by reusing Story 1.5's `LibraryScanner`/`ingest`/`tombstoneSweep` pipeline verbatim —
     * unconditionally, whether or not a physical rename actually occurred: re-scanning an
     * unchanged folder is idempotent (no duplicate rows, nothing new to tombstone), so this is
     * simpler than distinguishing "renamed" from "label-only" at the call site and costs one
     * extra full-tree scan on this rare, deliberate user action.
     *
     * [onDone] receives `(success, errorMessage)` — `errorMessage` is only meaningful when
     * `success` is `false`, distinguishing *why* it failed (review, Story 1.6 code review: this
     * used to swallow config-save/reconciliation failures silently).
     */
    fun applyManagedFolderRename(newName: String, onDone: (Boolean, String) -> Unit) {
        scope.launch {
            val current = runCatching { configStore.load() }.getOrNull()
            if (current == null) {
                withContext(Dispatchers.Main) { onDone(false, "Could not read your library settings.") }
                return@launch
            }
            val root = current.libraryRootUri
            if (root.isNullOrBlank()) {
                withContext(Dispatchers.Main) { onDone(false, "Grant a library folder first.") }
                return@launch
            }
            var success = false
            libraryPicker.renameManagedFolder(root, current.managedFolderName, newName) { result ->
                success = result
            }
            var errorMessage = ""
            if (success) {
                val saved = runCatching { configStore.save(current.copy(managedFolderName = newName)) }
                if (saved.isFailure) {
                    success = false
                    errorMessage = "Renamed the folder, but couldn't save the new name. Try again."
                } else {
                    val reconciled = runCatching {
                        // Story 1.7 (W1): at reconcile time the physical folder has already been
                        // renamed to `newName`, and `managedFolderName` state is not yet updated
                        // (it flips below)—so pass `newName`, the folder's actual name on disk, to
                        // exclude it from the scan (its copies must never be indexed). The stale
                        // old-name rows are under root and absent from `present`, so tombstoneSweep
                        // marks them missing (kept, never deleted) — the auto-heal.
                        val sources = libraryScanner.scan(root, newName)
                        repository.ingest(sources)
                        repository.tombstoneSweep(root, sources.map { it.uri })
                    }
                    if (reconciled.isFailure) message = "Renamed the folder, but couldn't refresh your library."
                }
            } else {
                errorMessage = "Couldn't rename the folder. Try a different name."
            }
            withContext(Dispatchers.Main) {
                if (success) {
                    managedFolderName = newName
                    reloadTick += 1
                }
                onDone(success, errorMessage)
            }
        }
    }

    /**
     * Triggers `MixerController.onScanLibrary` (a no-op there if a scan is already running, no
     * library repository is wired, or any deck is PLAYING — the button itself is also disabled in
     * those cases, this call is a defensive backstop, not the primary gate). `onProgress`/
     * `onComplete` fire from the controller's own background scan coroutine
     * (`Dispatchers.Default`, never the main thread) — Compose's snapshot-state writes are safe
     * from any thread, so these mutate `scanningLibrary`/`libraryScanProcessed`/`libraryScanTotal`/
     * `message` directly with no explicit main-thread hop, unlike `startIngest`/
     * `applyManagedFolderRename` above (which hop to `Dispatchers.Main` because they also touch
     * non-Compose-state work afterward) — this callback only ever writes plain Compose state.
     */
    fun onScanLibrary() {
        scanningLibrary = true
        libraryScanProcessed = 0
        libraryScanTotal = 0
        val started = mixerController.onScanLibrary(
            onProgress = { processed, total ->
                libraryScanProcessed = processed
                libraryScanTotal = total
            },
            onComplete = { analyzed, verified, total ->
                scanningLibrary = false
                libraryScanProcessed = 0
                libraryScanTotal = 0
                message = when {
                    total == 0 -> "No tracks in the library to scan."
                    analyzed == 0 && verified == 0 -> "Library scan complete — every track already analyzed and length-verified."
                    analyzed == 0 -> "Library scan complete — verified decode lengths for $verified of $total tracks."
                    else -> "Library scan complete — analyzed $analyzed of $total tracks."
                }
            },
        )
        if (!started) {
            // Refused (a scan is already running, no library is granted yet, or a deck is
            // PLAYING) - the button's own disabled state already communicates why in the common
            // case; revert the optimistic scanning state immediately rather than leave it stuck
            // showing progress for work that never started.
            scanningLibrary = false
            libraryScanProcessed = 0
            libraryScanTotal = 0
        }
    }


    UiTheme(preference = themePreference) {
        // Owner-reported on the Fold7 (Android 15+/API 36 enforced edge-to-edge): the bottom-most
        // row of every screen (the mixer's crossfader + transport/fade-length cluster, the library
        // list's last rows, Settings' last control) rendered UNDER the system navigation/taskbar
        // icon strip, which both hid it and swallowed its taps. The individual screens already
        // self-inset the TOP edge (statusBarsPadding in MixerScreen/LibraryScreen) - the matching
        // bottom inset belongs here, once, so every screen clears the system icon bar by exactly
        // its own height and nothing has to be nudged by hand. Zero on desktop (no insets).
        // Story 8.1: a Box wraps this Column so the Editor Overlay (below) can cover the whole
        // app root — banner and message rows included — while it owns input.
        Box(modifier = Modifier.fillMaxSize().navigationBarsPadding()) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Re-grant flag (AC-1, UX-DR24): failure-token border + glyph, no fills — visible above
                // both the browse list and the empty state, never silently dropped. Tapping it re-runs
                // the existing grant flow; a successful grant clears the flag (persistConfig).
                // review, Story 1.6 code review: suppressed while Settings is open — the `when` block
                // below checks `showSettings` first, so a staged grant from tapping this banner would
                // otherwise never visibly render (GrantProposal's branch is unreachable behind Settings).
                if (grantBroken && pendingGrant == null && !showSettings) {
                    ReGrantBanner(
                        onClick = ::pickAndStage,
                        modifier = Modifier.padding(horizontal = UiSpacing.S4, vertical = UiSpacing.S3),
                    )
                }
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    when {
                        // Story 2.6 (AD-19): Mixer is the default/root screen — checked first so every
                        // other branch below (unchanged from Story 1.x/2.x) only ever evaluates while
                        // screen == AppScreen.LIBRARY.
                        screen == AppScreen.MIXER -> {
                            // Story 2.20 (AC-5): resolves which deck the shared Play/Pause/Stop
                            // control acts on (unfolded only - the folded branch inside MixerScreen
                            // itself always targets Deck 1 directly, never this resolution).
                            val sharedTransportDeckId = mixerState.resolveSharedTransportDeck()
                            MixerScreen(
                                viewState = viewState,
                                viewStateSelectable = MixerViewStateSelectable,
                                onViewStateSelect = { userSelectedViewState = it },
                                deck1 = deck1State,
                                deck2 = deck2State,
                                // Story 2.20 review (deck-switch affordance): the tapped deck's header aims
                                // the shared transport at that deck via MixerState.transportTargetDeckId
                                // (memoized per deck id; DeckId is a stable enum so equality is fine). The
                                // same deck's header shows the target state through its own true-state flag
                                // (isTransportTargeted), keeping the target selection a pure projection.
                                sharedTransportTargetDeckId = mixerState.transportTargetDeckId,
                                onSelectTransportDeck1 = { mixerController.onSelectTransportDeck(DeckId.DECK_1) },
                                onSelectTransportDeck2 = { mixerController.onSelectTransportDeck(DeckId.DECK_2) },
                                // Story 2.30 (request 12): manual click-to-sync — a thin dispatch, the
                                // reducer owns the no-op guards (target-is-playing / missing BPM) and
                                // the lockedTempo math.
                                onSyncToPlayingDeck1 = { mixerController.onSyncToPlaying(DeckId.DECK_1) },
                                onSyncToPlayingDeck2 = { mixerController.onSyncToPlaying(DeckId.DECK_2) },
                                onLoadDeck1 = {
                                    if (tracksLoaded) {
                                        loadTargetDeck = DeckId.DECK_1
                                        screen = AppScreen.LIBRARY
                                    }
                                },
                                onLoadDeck2 = {
                                    if (tracksLoaded) {
                                        loadTargetDeck = DeckId.DECK_2
                                        screen = AppScreen.LIBRARY
                                    }
                                },
                                // Story 2.20: Deck 1's own direct Play/Stop wiring survives — still needed
                                // by MixerScreen's folded branch, which always targets Deck 1 directly.
                                onPlayPauseDeck1 = { mixerController.onPlayPause(DeckId.DECK_1) },
                                onStopDeck1 = { mixerController.onStop(DeckId.DECK_1) },
                                onEqChangedDeck1 = { band, value -> mixerController.onEqChanged(DeckId.DECK_1, band, value) },
                                onGainChangedDeck1 = { value -> mixerController.onGainChanged(DeckId.DECK_1, value) },
                                onTempoChangedDeck1 = { value -> mixerController.onTempoChanged(DeckId.DECK_1, value) },
                                onSpeedBumpDeck1 = { delta -> mixerController.onSpeedBump(DeckId.DECK_1, delta) },
                                onJogNudgeDeck1 = { delta -> mixerController.onJogNudge(DeckId.DECK_1, delta) },
                                onSeekRequestedDeck1 = { frame -> mixerController.onSeekRequested(DeckId.DECK_1, frame) },
                                onEqChangedDeck2 = { band, value -> mixerController.onEqChanged(DeckId.DECK_2, band, value) },
                                onGainChangedDeck2 = { value -> mixerController.onGainChanged(DeckId.DECK_2, value) },
                                onTempoChangedDeck2 = { value -> mixerController.onTempoChanged(DeckId.DECK_2, value) },
                                onSpeedBumpDeck2 = { delta -> mixerController.onSpeedBump(DeckId.DECK_2, delta) },
                                onJogNudgeDeck2 = { delta -> mixerController.onJogNudge(DeckId.DECK_2, delta) },
                                onSeekRequestedDeck2 = { frame -> mixerController.onSeekRequested(DeckId.DECK_2, frame) },
                                masterVolume = mixerState.masterVolume,
                                onMasterVolumeChanged = mixerController::onMasterVolumeChanged,
                                crossfader = mixerState.crossfader,
                                onCrossfaderChanged = mixerController::onCrossfaderChanged,
                                // Story 3.4 Task 7: fade-length chips — pure projection + command dispatch.
                                mixWindowBars = mixerState.mixWindowBars,
                                onMixWindowChanged = mixerController::onMixWindowChanged,
                                // Story 2.20 (AC-4/AC-5): the one shared transport cluster (unfolded) — a
                                // null sharedTransportDeckId is a genuine no-op (AC-6), never an undefined
                                // dispatch. Skip is the single shared callback for BOTH view states -
                                // onSkip() was already deck-agnostic since Story 3.6.
                                sharedTransportState = sharedTransportDeckId?.let { mixerState.decks[it] },
                                onSharedPlayPause = { sharedTransportDeckId?.let { mixerController.onPlayPause(it) } },
                                onSharedStop = { sharedTransportDeckId?.let { mixerController.onStop(it) } },
                                onSkip = mixerController::onSkip,
                                libraryScanning = scanningLibrary,
                                libraryScanProcessed = libraryScanProcessed,
                                libraryScanTotal = libraryScanTotal,
                                onScanLibrary = ::onScanLibrary,
                                // Story 5-4: waveform bins for both decks (sidecar display data).
                                deck1Waveform = deck1Waveform,
                                deck2Waveform = deck2Waveform,
                                // Story 7.5 (AD-35): the committed blend-timing projections —
                                // source-frame S/A/E per deck, side-band from the controller.
                                deck1BlendMarkers = blendTimingMarkers[DeckId.DECK_1],
                                deck2BlendMarkers = blendTimingMarkers[DeckId.DECK_2],
                                // Story 2.27: one-touch Reset Decks — the controller interrupts any
                                // armed transition, tears down both decks, and dispatches
                                // Command.ResetDecks (master volume / mix window survive; auto-DJ is
                                // deterministically disengaged by the reducer, review decision 2026-09-15).
                                onResetDecks = { mixerController.onResetDecks() },
                                // Story 5.10: AUTO MIX toggle — pure projection of the engaged flag
                                // plus the single toggle entry point (onToggleAutoDj). Disabling lets a
                                // windowed transition finish but starts no new cycle; enabling re-arms
                                // immediately from the playing deck (AC-2/AC-3).
                                autoDjEngaged = mixerState.autoDjEngaged,
                                onToggleAutoDj = mixerController::onToggleAutoDj,
                                // Story 5.10 review (decision 2026-10-10): pure projection of the
                                // transient engaged-but-waiting flag (HELD / both decks PLAYING on a
                                // fresh enable) — surfaces a visible wait on the toggle.
                                autoDjWaiting = mixerState.autoDjPendingFreeDeck,
                                // Story 5.11 (FR-2.6): per-deck START/STOP + CUE — visible while auto-DJ is
                                // DISENGAGED (control-mode gate, D3/D4). Deck-scoped callbacks: the
                                // controller already resolves the deck id, so the gate inside each
                                // DeckColumn just needs these three.
                                onStartStopDeck1 = { mixerController.onStartStop(DeckId.DECK_1) },
                                onCuePressedDeck1 = { mixerController.onCuePressed(DeckId.DECK_1) },
                                onCueReleasedDeck1 = { mixerController.onCueReleased(DeckId.DECK_1) },
                                onStartStopDeck2 = { mixerController.onStartStop(DeckId.DECK_2) },
                                onCuePressedDeck2 = { mixerController.onCuePressed(DeckId.DECK_2) },
                                onCueReleasedDeck2 = { mixerController.onCueReleased(DeckId.DECK_2) },
                                // Story 8.1 (UX-DR26/OGC FR-2): the decks' editor entries open the
                                // overlay on the loaded track (snapshot at open carries its title).
                                onOpenEditorDeck1 = {
                                    deck1State.nowPlayingTrackId?.let { trackId ->
                                        openEditor(trackId, deck1State.nowPlayingTitle ?: "")
                                    }
                                },
                                onOpenEditorDeck2 = {
                                    deck2State.nowPlayingTrackId?.let { trackId ->
                                        openEditor(trackId, deck2State.nowPlayingTitle ?: "")
                                    }
                                },
                            )
                        }

                        !tracksLoaded -> Unit

                        // Story 1.6: Settings takes priority over everything except the loading gate —
                        // reachable from LibraryScreen's app-bar entry point.
                        showSettings -> SettingsScreen(
                            libraryLocation = libraryLocation,
                            managedFolderName = managedFolderName,
                            saving = renaming,
                            errorMessage = settingsError,
                            analysisRange = analysisRange,
                            onAnalysisRangeSelected = { range ->
                                analysisRange = range
                                // Code review 2026-09-02 (Blind Hunter): mirrors onSave's own
                                // failure-surfacing convention below - a bare runCatching previously
                                // swallowed a save failure silently, leaving the UI showing a selection
                                // that would revert with no indication anything went wrong on restart.
                                val saved = runCatching { configStore.save(configStore.load().copy(analysisRange = range)) }
                                settingsError = if (saved.isFailure) "Couldn't save the analysis range. Try again." else ""
                            },
                            onSave = { raw ->
                                when (val validation = validateManagedFolderName(raw)) {
                                    is NameValidationResult.Invalid -> settingsError = validation.reason
                                    is NameValidationResult.Valid -> {
                                        val newName = validation.trimmed
                                        when {
                                            newName == managedFolderName -> {
                                                showSettings = false
                                                settingsError = ""
                                            }
                                            // Edge case (AC-3): a dead grant has no live root to rename
                                            // against — Settings stays honest but Save requires a live root.
                                            grantBroken -> settingsError =
                                                "This folder was unlinked — tap to re-grant access before renaming."
                                            libraryLocation.isNullOrBlank() -> settingsError =
                                                "Grant a library folder first."
                                            else -> {
                                                settingsError = ""
                                                renaming = true
                                                applyManagedFolderRename(newName) { success, error ->
                                                    renaming = false
                                                    if (success) {
                                                        showSettings = false
                                                    } else {
                                                        settingsError = error
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            },
                            onBack = {
                                showSettings = false
                                settingsError = ""
                            },
                            // Story 5.9 (AC-5): theme selector — immediate apply + persist, matching
                            // the analysisRange pattern above (no separate Save step).
                            themePreference = themePreference,
                            onThemeSelected = { pref ->
                                themePreference = pref
                                // Review patch 2: mirror analysisRange's else-"" pattern so a stale
                                // folder-rename error is cleared on a successful theme tap, and a
                                // theme-save failure surfaces immediately (same error slot, consistent
                                // with the rest of this screen's single-error-slot convention).
                                val saved = runCatching { configStore.save(configStore.load().copy(themePreference = pref)) }
                                settingsError = if (saved.isFailure) "Couldn't save the theme. Try again." else ""
                            },
                        )

                        pendingGrant != null -> {
                            // User requested: stop creating the managed "OCBP Auto Mixer Files" folder.
                            // Index the granted folder as-is immediately (treat grant like "keep existing structure").
                            val grant = pendingGrant
                            if (grant != null) {
                                stageGrant(null)
                                startIngest(grant.audioSources)
                                persistConfig(configStore, grant, managedFolderName)
                                libraryLocation = grant.identifier
                            }
                        }

                        librarySize == 0L -> EmptyLibraryState(onAddLibrary = ::pickAndStage)

                        filter.isActive && listByFilter.first == filter && listByFilter.second.isEmpty() -> FilterEmptyState(
                            filter = filter,
                            onIncludeAll = { setFilter(filter.cleared()) },
                        )

                        // Re-query in flight for the selected filter: show a loading placeholder rather
                        // than the previous filter's rows (review P2) — never a stale list, never blank.
                        listByFilter.first != filter -> LibraryLoading()

                        else -> LibraryScreen(
                            tracks = listByFilter.second,
                            options = filterOptions,
                            filter = filter,
                            onFilterChange = ::setFilter,
                            onAddLibrary = ::pickAndStage,
                            onOpenSettings = { showSettings = true },
                            onBackToMixer = { screen = AppScreen.MIXER },
                            // Story 2.10 (AC-1): the now-playing highlight follows the deck the load
                            // flow is targeting — not a hardcoded Deck 1.
                            nowPlayingTrackId = when (loadTargetDeck) {
                                DeckId.DECK_1 -> deck1State.nowPlayingTrackId
                                DeckId.DECK_2 -> deck2State.nowPlayingTrackId
                            },
                            onTrackTap = ::onTrackTap,
                            // Story 8.1 (UX-DR26/OGC FR-2): the library rows' editor entries gate
                            // on the bulk presence set; opening carries the row's own title.
                            // Review: both the entries and the open callback are gated on the
                            // view state — the folded view hosts no editor entry anywhere
                            // (UX-DR19/20), and an open must not start from a fold (one pure
                            // rule in [editorClosesOn]).
                            editorPresentTrackIds = editorPresentTrackIds,
                            onOpenEditor = { track ->
                                if (!editorClosesOn(viewState)) openEditor(track.id, track.title)
                            },
                            editorEntriesVisible = !editorClosesOn(viewState),
                        )
                    }
                }
                if (message.isNotEmpty()) {
                    Text(
                        text = message,
                        color = UiColors.InkSecondary,
                        style = UiType.Meta,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = UiSpacing.S4, vertical = UiSpacing.S2),
                    )
                }
            }
            // Story 8.1 (UX-DR26): the Editor Overlay — an in-place modal sheet over the whole app
            // root (banner and message rows included), per the folded-crossfader overlay precedent.
            // While open it owns input (the surface beneath is not gesture-targetable, UX-DR26) and
            // the live set continues unimpeded underneath; it is keyed to the track it opened for
            // (the snapshot never re-renders on deck state changes). The render decision is the
            // model's [editorPresentation] — Closed renders nothing, Loading renders the
            // transparent blocker (a fetch in flight, or a snapshot about to auto-close), Open
            // renders the overlay — reviewed so the fail-closed pairing stays unit-tested.
            // Review: Android system back while open routes through the same save-or-discard
            // decision as CLOSE and the fold (Story 8.3 — [requestCloseEditor]); desktop has no
            // back affordance and CLOSE owns it. Review 2026-11-11 (l): a back press while the
            // prompt is already up DISMISSES the prompt (its "keep editing") instead of
            // re-asserting it.
            EditorBackHandler(
                enabled = editorTrack != null,
                onBack = {
                    if (editorPendingClose) editorPendingClose = false else requestCloseEditor()
                },
            )
            when (val presentation = editorPresentation(editorTrack?.trackId, editorSnapshot)) {
                EditorPresentation.Closed -> Unit
                EditorPresentation.Loading -> {
                    // The one-shot snapshot fetch is in flight — a transparent blocker keeps the
                    // "overlay opening" moment atomic (the surface beneath is already not
                    // gesture-targetable). A snapshot that cannot render auto-closes in the
                    // fetch effect instead of leaving a permanent invisible blocker.
                    EditorInputBlocker(modifier = Modifier.fillMaxSize())
                }
                is EditorPresentation.Open -> EditorOverlay(
                    snapshot = presentation.snapshot,
                    edit = editorEdit ?: EditorEditState.of(presentation.snapshot.grid, presentation.snapshot.cueFrame),
                    statusLine = editorStatus,
                    auditionBlocked = editorAuditionBlocked,
                    // The badge (Story 8.5): OWNER SET iff an owner calibration or cue is present
                    // — the row's halves at snapshot time kept current with this session's
                    // landed saves/clears (a landed cue clear on a row with no calibration
                    // returns ENGINE).
                    ownerSet = editorOwnerGridPresent || editorOwnerCuePresent,
                    onSetAnchorFromCursor = ::setEditorAnchorFromCursor,
                    onNudgeBars = ::nudgeEditorAnchor,
                    onRotateHalfBeats = ::rotateEditorAnchor,
                    onStretchInterval = ::stretchEditorInterval,
                    onSave = { saveEditorCalibration() },
                    onRevert = ::revertEditorEdits,
                    onAudition = ::requestAuditionFrom,
                    onAuditionSuggestion = ::auditionEditorSuggestion,
                    onApplySuggestion = ::applyEditorSuggestion,
                    onSetCue = ::setEditorCue,
                    onClearCue = ::clearEditorCue,
                    onClose = ::requestCloseEditor,
                )
            }
            // Story 8.3 (UX-DR35): the save-or-discard prompt — App-root, ABOVE the editor (the
            // editor's blocker keeps input beneath it; the prompt sits on top of it). Raised by
            // the fold effect, the CLOSE pill, and the system back whenever unsaved edits exist.
            // Story 8.5: cue edits raise it too (never silent loss).
            if (editorTrack != null && editorPendingClose && editorEdit?.hasUnsavedEdits == true) {
                EditorUnsavedEditsPrompt(
                    onSave = { saveEditorCalibration(onSaved = ::closeEditorNow) },
                    onDiscard = {
                        revertEditorEdits()
                        closeEditorNow()
                    },
                    onKeepEditing = { editorPendingClose = false },
                )
            }
            // Story 8.3 (UX-DR33): the audition confirm for a merely-PLAYING target deck.
            editorPendingAudition?.let { pending ->
                EditorAuditionConfirm(
                    message = editorAuditionConfirmCopy(pending.deckId, pending.holdsThisTrack, pending.origin),
                    onConfirm = { startAudition(pending.deckId, pending.startFrame) },
                    onCancel = { editorPendingAudition = null },
                )
            }
        }
    }
}

/**
 * Re-grant flag (AC-1, UX-DR24/DR25): `failure` token per DESIGN.md — border + glyph only, no red
 * fills. ≥48dp tap target re-runs the grant flow; TalkBack sees a button whose state is "unlinked".
 */
@Composable
private fun ReGrantBanner(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = UiColors.SurfaceRaised,
        shape = UiShapes.Sm,
        border = BorderStroke(1.dp, UiColors.Failure),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            // review, Story 1.5: mergeDescendants so TalkBack announces the glyph + microcopy as one
            // coherent button, and a stateDescription so the "unlinked" state is actually conveyed
            // (UX-DR23 role + state), not just the visible text.
            .semantics(mergeDescendants = true) {
                role = Role.Button
                stateDescription = "unlinked"
            }
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = UiSpacing.S4, vertical = UiSpacing.S3),
            horizontalArrangement = Arrangement.spacedBy(UiSpacing.S2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("!", color = UiColors.Failure, style = UiType.ControlLabel)
            Text(
                "This folder was unlinked — tap to re-grant access.",
                color = UiColors.InkPrimary,
                style = UiType.ControlLabel,
            )
        }
    }
}

/** Empty-library ingest prompt state (UX-DR24): never a blank list. */
@Composable
private fun EmptyLibraryState(onAddLibrary: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(UiSpacing.S5),
        verticalArrangement = Arrangement.spacedBy(UiSpacing.S3),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("OCBP Auto Mixer", color = UiColors.InkPrimary, style = UiType.Display)
        Text(
            "No music in your library yet. Grant a folder to get started.",
            color = UiColors.InkSecondary,
            style = UiType.Meta,
        )
        Button(onClick = onAddLibrary) {
            Text("Add a library folder")
        }
    }
}

/** Brief loading placeholder while the filtered list re-queries (review P2): never a stale list, never a blank screen. */
@Composable
private fun LibraryLoading() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text("Loading\u2026", color = UiColors.InkSecondary, style = UiType.Meta)
    }
}

/** Filter-empty-results state (UX-DR24): shows the active filter, include-all is the escape. */
@Composable
private fun FilterEmptyState(
    filter: LibraryFilter,
    onIncludeAll: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(UiSpacing.S5),
        verticalArrangement = Arrangement.spacedBy(UiSpacing.S3),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("No tracks match your filters.", color = UiColors.InkPrimary, style = UiType.Display)
        Text(
            text = "Active filters: ${filter.activeLabels.joinToString(", ")}",
            color = UiColors.InkSecondary,
            style = UiType.Meta,
        )
        Button(onClick = onIncludeAll) {
            Text("Include all")
        }
    }
}

// GrantProposal UI removed: managed folder creation disabled (app now indexes granted folders as-is).

/**
 * Story 8.3 (UX-DR35): the save-or-discard prompt card — App-root, rendered above the open
 * editor (the editor's own blocker keeps the surface beneath untappable; the prompt sits on top
 * of it). Flat tonal layering, tokens by name, ≥48dp actions, TalkBack role + state per the
 * accessibility floor; copy is the UX spine's pinned "Unsaved grid edits — save or discard?"
 * (its fold-mid-edit row explicitly covers unsaved cue edits too — the owner-confirmed
 * restoration, review loop 1).
 */
@Composable
private fun EditorUnsavedEditsPrompt(
    onSave: () -> Unit,
    onDiscard: () -> Unit,
    onKeepEditing: () -> Unit,
) {
    EditorPromptCard(title = "Unsaved grid edits — save or discard?") {
        Text(
            text = "Unsaved grid edits — save or discard?",
            color = UiColors.InkPrimary,
            style = UiType.ControlLabel,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(UiSpacing.S2)) {
            EditorPillButton(
                label = "SAVE",
                contentDescription = "Save the grid edits and close the editor",
                onClick = onSave,
            )
            EditorPillButton(
                label = "DISCARD",
                contentDescription = "Discard the grid edits and close the editor",
                onClick = onDiscard,
                labelColor = UiColors.InkSecondary,
            )
            EditorPillButton(
                label = "KEEP EDITING",
                contentDescription = "Keep editing with the unsaved grid edits",
                onClick = onKeepEditing,
                labelColor = UiColors.InkSecondary,
            )
        }
    }
}

/**
 * Story 8.3 (UX-DR33): the audition confirm for a merely-PLAYING target deck — accurate copy
 * ([editorAuditionConfirmCopy]: "Deck 1 will restart at the cursor." when it holds this track;
 * "Auditioning replaces Deck 1's current track." otherwise).
 */
@Composable
private fun EditorAuditionConfirm(
    message: String,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    EditorPromptCard(title = message) {
        Text(text = message, color = UiColors.InkPrimary, style = UiType.ControlLabel)
        Row(horizontalArrangement = Arrangement.spacedBy(UiSpacing.S2)) {
            EditorPillButton(
                label = "AUDITION",
                contentDescription = "Confirm audition — $message",
                onClick = onConfirm,
            )
            EditorPillButton(
                label = "CANCEL",
                contentDescription = "Cancel audition",
                onClick = onCancel,
                labelColor = UiColors.InkSecondary,
            )
        }
    }
}

/**
 * The shared prompt shell: centered on the app root. The editor's input blocker idiom (no
 *  scrim — the token system defines none, the 8-1 review precedent) keeps the surface beneath
 *  the prompt untappable while it is up.
 *
 * Review 2026-11-11 (l): the card carries `paneTitle` dialog semantics so TalkBack treats the
 * prompt as its own pane/dialog (the [editorClosesOn]/[editorPresentation] App-root decisions'
 * sibling — one source of truth for the prompt family), with the content's controls kept
 * separate stops (`mergeDescendants = false`).
 */
@Composable
private fun EditorPromptCard(title: String, content: @Composable () -> Unit) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        EditorInputBlocker(modifier = Modifier.fillMaxSize())
        Surface(
            color = UiColors.SurfaceRaised,
            shape = UiShapes.Md,
            border = BorderStroke(1.dp, UiColors.BorderHairline),
            modifier = Modifier.semantics(mergeDescendants = false) { paneTitle = title },
        ) {
            Column(
                modifier = Modifier
                    .padding(UiSpacing.S5)
                    .widthIn(max = 560.dp),
                verticalArrangement = Arrangement.spacedBy(UiSpacing.S3),
            ) {
                content()
            }
        }
    }
}

private fun persistConfig(
    configStore: LibraryConfigStore,
    grant: FolderGrant,
    managedFolderName: String,
) {
    runCatching {
        configStore.save(
            configStore.load().copy(
                libraryRootUri = grant.identifier,
                managedFolderName = managedFolderName,
                // AC-1/AC-2: a successful grant clears the dead-grant flag. Re-granting the same
                // folder re-ingests the same URIs, which is idempotent (no duplicate rows).
                libraryGrantBroken = false,
            )
        )
    }
}
