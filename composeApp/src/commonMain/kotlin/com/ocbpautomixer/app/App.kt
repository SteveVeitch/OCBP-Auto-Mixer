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
import androidx.compose.foundation.layout.padding
import androidx.compose.material.Button
import androidx.compose.material.MaterialTheme
import androidx.compose.material.OutlinedButton
import androidx.compose.material.Surface
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.unit.dp
import com.ocbpautomixer.app.ui.UiColors
import com.ocbpautomixer.app.ui.UiShapes
import com.ocbpautomixer.app.ui.UiSpacing
import com.ocbpautomixer.app.ui.UiTheme
import com.ocbpautomixer.app.ui.UiType
import com.ocbpautomixer.core.analysis.TrackAnalysisResolver
import com.ocbpautomixer.core.audio.AudioEnginePort
import com.ocbpautomixer.core.audio.Deck
import com.ocbpautomixer.core.audio.DeckTransportState
import com.ocbpautomixer.core.audio.DecodePort
import com.ocbpautomixer.core.metadata.AudioSource
import com.ocbpautomixer.core.metadata.IngestResult
import com.ocbpautomixer.core.metadata.LibraryConfigStore
import com.ocbpautomixer.core.metadata.LibraryFilter
import com.ocbpautomixer.core.metadata.LibraryFilterOptions
import com.ocbpautomixer.core.metadata.LibraryRepository
import com.ocbpautomixer.core.metadata.LibraryTrack
import com.ocbpautomixer.core.metadata.NameValidationResult
import com.ocbpautomixer.core.metadata.validateManagedFolderName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Process-wide holder for the staged grant so a rotation/fold mid-proposal restores it (same
 * recreation-survival strategy as the SAF picker's `PendingPickRegistry`).
 */
private object StagedGrantRegistry {
    var grant: FolderGrant? = null
}

/** Story 2.4 (AD-8): minimal, temporary loading-state microcopy while detection runs in the background. */
private const val ANALYZING_MESSAGE = "Detecting BPM/key\u2026"

/**
 * App root (Story 1.3, FR-1.1): a pure projection of the library — non-empty shows the SQL-backed
 * browse list, empty shows the ingest prompt (UX-DR24). The Story 1.2 grant flow (managed-folder
 * proposal + off-thread ingest) is unchanged and reachable from both states.
 *
 * Story 2.3: [audioEngine]/[decodePort] wire Deck 1's real playback — a minimal, temporary,
 * disclosed reuse of the existing Library screen (Story 1.3's own Dev Notes reserved row taps for
 * "Story 2.3"); Story 2.5's command pipeline and Story 2.6's real deck UI supersede this wiring.
 *
 * Story 2.4: [trackAnalysisResolver] wires the read-tag-or-detect-then-write-back policy (FR-1.4)
 * into the same track-load flow — a sidecar/tag hit is instant (AC-1/AC-4); a miss runs detection
 * in the background (AC-2) without ever blocking the load/play sequence above.
 */
@Composable
fun App(
    libraryPicker: LibraryPicker,
    repository: LibraryRepository,
    configStore: LibraryConfigStore,
    grantVerifier: LibraryGrantVerifier,
    libraryScanner: LibraryScanner,
    audioEngine: AudioEnginePort,
    decodePort: DecodePort,
    trackAnalysisResolver: TrackAnalysisResolver,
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
    var filter by remember { mutableStateOf(LibraryFilter()) }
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

    // Story 2.3: Deck 1 seed transport state (NOT Story 2.5's real MixerState/command pipeline —
    // see Deck's KDoc). The audio engine starts once, app-lifetime, so playback survives fold/rotate.
    val deck = remember { Deck(decodePort) { frames, count -> audioEngine.pushDecodedFrames(frames, count) } }
    var nowPlayingTrackId by remember { mutableStateOf<Long?>(null) }
    // review, code review 2026-08-15: tracked independently of the (filtered) `tracks` list — the
    // transport bar must not disappear (taking its Stop button with it) just because a filter chip
    // hides the now-playing track's row.
    var nowPlayingTitle by remember { mutableStateOf<String?>(null) }
    var deckTransportState by remember { mutableStateOf(DeckTransportState.STOPPED) }
    var deckMessage by remember { mutableStateOf("") }
    // review, code review 2026-08-15: holds the currently in-flight BPM/key analysis coroutine (if
    // any) so a rapid track switch cancels the previous track's analysis rather than letting two
    // concurrent detectAndPersist passes race each other and clobber each other's loading-state
    // message (Edge Case Hunter finding). Cancellation is cooperative — an already-running
    // detectAndPersist's blocking decode loop still finishes its current pass (it has no internal
    // cancellation checkpoints), but its result is discarded and it can never overwrite a newer
    // track's own UI state once cancelled, which is the concrete bug this fixes.
    var analysisJob by remember { mutableStateOf<Job?>(null) }
    LaunchedEffect(Unit) {
        runCatching { audioEngine.start() }.onFailure { message = "Could not start the audio engine." }
    }
    // review, code review 2026-08-15: reflects the deck's own transport state (e.g. reaching
    // end-of-stream on its own background IO thread) even when the user never taps a button —
    // previously the UI only ever refreshed on an explicit tap, so it could keep showing
    // "(playing)" long after the track had actually finished and stopped itself.
    LaunchedEffect(Unit) {
        while (true) {
            deckTransportState = deck.transportState
            if (deck.isAtEndOfStream && nowPlayingTrackId != null) {
                nowPlayingTrackId = null
                nowPlayingTitle = null
            }
            deck.lastError?.let { deckMessage = it }
            kotlinx.coroutines.delay(200)
        }
    }

    fun onTrackTap(track: LibraryTrack) {
        if (nowPlayingTrackId == track.id) {
            // Tapping the already-loaded track toggles play/pause.
            if (deckTransportState == DeckTransportState.PLAYING) {
                deck.pause()
                audioEngine.setDecodedSourcePaused(true)
            } else {
                audioEngine.setDecodedSourcePaused(false)
                deck.play()
            }
            deckTransportState = deck.transportState
            return
        }
        val source = AudioSource.FilePath(uri = track.uri, path = track.uri).let {
            // The stored uri may be a content:// URI (Android) or a plain path (desktop) — both
            // AudioSource variants carry the same string; DecodePort implementations dispatch on
            // the concrete type they expect for their platform (matches Story 1.2's precedent).
            if (track.uri.startsWith("content://")) AudioSource.ContentUri(track.uri) else it
        }
        if (!deck.canLoad(source)) {
            deckMessage = "This file can't be played on this device."
            return
        }
        deckMessage = ""
        // review, code review 2026-08-15: blocking (decoder open, IO-thread join inside
        // deck.stop()) — off the UI thread, matching every other I/O call in this file. Also
        // clears any stale buffered audio from a previously-loaded track before the new one loads
        // (previously only explicit Stop did this, so switching tracks could play a moment of the
        // old track's tail first).
        scope.launch {
            audioEngine.clearDecodedTrackSource()
            deck.load(source)
            withContext(Dispatchers.Main) {
                val loadError = deck.lastError
                if (loadError != null) {
                    deckMessage = loadError
                    return@withContext
                }
                audioEngine.useDecodedTrackSource()
                audioEngine.setDecodedSourcePaused(false)
                deck.play()
                nowPlayingTrackId = track.id
                nowPlayingTitle = track.title
                deckTransportState = deck.transportState
            }
            if (deck.lastError != null) return@launch
            // Story 2.4 (FR-1.4, AC-1/AC-2/AC-4): resolve BPM/key after playback has already
            // started. review, code review 2026-08-15: launched as its own, separate coroutine
            // (Task 3's literal "a separate background coroutine" wording) and the prior track's
            // still-running analysis (if any) is cancelled first — prevents two concurrent
            // detectAndPersist passes (each opening its own decoder) from compounding the exact
            // codec-contention problem this class's own KDoc documents, and prevents a stale
            // analysis pass from clobbering a newer track's own loading-state message.
            analysisJob?.cancel()
            analysisJob = scope.launch {
                val resolution = trackAnalysisResolver.resolve(track.id, source)
                if (resolution is TrackAnalysisResolver.Resolution.NeedsDetection) {
                    withContext(Dispatchers.Main) { deckMessage = ANALYZING_MESSAGE }
                    // review, code review 2026-08-15: Dispatchers.IO (not the inherited
                    // Dispatchers.Default) — detectAndPersist's paced decode loop calls
                    // Thread.sleep repeatedly for real wall-clock time, which blocks whichever
                    // pool thread runs it; Dispatchers.IO's much larger elastic thread pool is the
                    // idiomatic place for blocking-style work so it never starves Default's
                    // CPU-core-sized pool (shared by library ingest, filter queries, etc.).
                    val detected = withContext(Dispatchers.IO) {
                        trackAnalysisResolver.detectAndPersist(track.id, source)
                    }
                    withContext(Dispatchers.Main) {
                        // Never clobber a real playback error/message that may have appeared meanwhile.
                        if (deckMessage == ANALYZING_MESSAGE) {
                            // review, code review 2026-08-15: a Failed result was previously
                            // silently swallowed (cleared identically to success) - now surfaced
                            // distinctly, matching every other failure path in this file.
                            deckMessage = if (detected is TrackAnalysisResolver.Resolution.Failed) {
                                "Couldn't detect BPM/key for this track."
                            } else {
                                ""
                            }
                        }
                    }
                }
            }
        }
    }

    fun onPlayPause() {
        if (deckTransportState == DeckTransportState.PLAYING) {
            deck.pause()
            audioEngine.setDecodedSourcePaused(true)
        } else {
            audioEngine.setDecodedSourcePaused(false)
            deck.play()
        }
        deckTransportState = deck.transportState
    }

    fun onStopDeck() {
        // review, code review 2026-08-15: an explicit Stop makes any in-flight analysis for the
        // now-stopped track moot — cancel it rather than letting it finish and post a stale
        // "Detecting BPM/key…"-clear/failure message onto whatever loads next.
        analysisJob?.cancel()
        scope.launch {
            deck.stop()
            audioEngine.clearDecodedTrackSource()
            withContext(Dispatchers.Main) {
                nowPlayingTrackId = null
                nowPlayingTitle = null
                deckTransportState = DeckTransportState.STOPPED
            }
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
                    val present = libraryScanner.scan(root).map { it.uri }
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
                        val sources = libraryScanner.scan(root)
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

    UiTheme {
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
                    !tracksLoaded -> Unit

                    // Story 1.6: Settings takes priority over everything except the loading gate —
                    // reachable from LibraryScreen's app-bar entry point.
                    showSettings -> SettingsScreen(
                        libraryLocation = libraryLocation,
                        managedFolderName = managedFolderName,
                        saving = renaming,
                        errorMessage = settingsError,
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
                    )

                    pendingGrant != null -> GrantProposal(
                        managedFolderName = managedFolderName,
                        ingesting = ingesting,
                        onCreate = {
                            val grant = pendingGrant ?: return@GrantProposal
                            stageGrant(null)
                            libraryPicker.createManagedFolder(grant, managedFolderName) { managed ->
                                // null = could not create (usually the managed folder already exists
                                // on a re-grant) — the grant is still valid: keep the existing
                                // structure and ingest the full granted tree (idempotent re-grant).
                                startIngest((managed ?: grant).audioSources)
                                persistConfig(configStore, grant, managedFolderName)
                                libraryLocation = grant.identifier
                            }
                        },
                        onKeepExisting = {
                            val grant = pendingGrant ?: return@GrantProposal
                            stageGrant(null)
                            startIngest(grant.audioSources)
                            persistConfig(configStore, grant, managedFolderName)
                            libraryLocation = grant.identifier
                        },
                    )

                    librarySize == 0L -> EmptyLibraryState(onAddLibrary = ::pickAndStage)

                    filter.isActive && listByFilter.first == filter && listByFilter.second.isEmpty() -> FilterEmptyState(
                        filter = filter,
                        onIncludeAll = { filter = filter.cleared() },
                    )

                    // Re-query in flight for the selected filter: show a loading placeholder rather
                    // than the previous filter's rows (review P2) — never a stale list, never blank.
                    listByFilter.first != filter -> LibraryLoading()

                    else -> LibraryScreen(
                        tracks = listByFilter.second,
                        options = filterOptions,
                        filter = filter,
                        onFilterChange = { filter = it },
                        onAddLibrary = ::pickAndStage,
                        onOpenSettings = { showSettings = true },
                        nowPlayingTrackId = nowPlayingTrackId,
                        nowPlayingTitle = nowPlayingTitle,
                        transportState = deckTransportState,
                        transportMessage = deckMessage,
                        onTrackTap = ::onTrackTap,
                        onPlayPause = ::onPlayPause,
                        onStop = ::onStopDeck,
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

/** Story 1.2 managed-folder proposal: create `managedFolderName` inside the grant or keep the existing structure. */
@Composable
private fun GrantProposal(
    managedFolderName: String,
    ingesting: Boolean,
    onCreate: () -> Unit,
    onKeepExisting: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(UiSpacing.S5),
        verticalArrangement = Arrangement.spacedBy(UiSpacing.S3),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            "Create managed folder \"$managedFolderName\" inside the granted location?",
            color = UiColors.InkPrimary,
            style = MaterialTheme.typography.body1,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(UiSpacing.S3)) {
            Button(enabled = !ingesting, onClick = onCreate) {
                Text("Create and ingest")
            }
            OutlinedButton(enabled = !ingesting, onClick = onKeepExisting) {
                Text("Keep existing structure")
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
