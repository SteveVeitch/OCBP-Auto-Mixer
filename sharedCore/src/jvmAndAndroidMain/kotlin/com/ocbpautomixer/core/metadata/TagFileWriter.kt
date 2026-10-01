package com.ocbpautomixer.core.metadata

import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.logging.Level
import java.util.logging.Logger
import kotlin.math.roundToInt

private val LOG = Logger.getLogger("OcbpTagWriter")

/**
 * Shared jaudiotagger write-back logic (Story 2.4, AD-9) — the production counterpart to
 * [readTagsFromFile]. Uses `AudioFile.getTagOrCreateAndSetDefault()` (the generic jaudiotagger
 * idiom, same one [TaggedFixtureGeneratorTest]'s WAV-specific pattern is a special case of) so
 * this one call site works for every format jaudiotagger supports (mp3/wav at MVP scale, AD-23),
 * not just WAV. Fail-closed like every other tag operation in this project (AC-4's discipline
 * carried into the write direction): any read/write/commit failure is caught and returns `false`,
 * never throws, never crashes or blocks the caller.
 *
 * BPM is written as a rounded integer string (`"128"`), matching the conventional ID3v2 `TBPM`
 * frame's historical integer-only usage — the sidecar (`analysis.bpm`, a SQL `REAL`) retains the
 * full float precision `Analyzer` detected; only the tag's interop copy is rounded. A non-finite
 * or implausible `bpm` (review, code review 2026-08-15: e.g. `Float.POSITIVE_INFINITY`, which
 * would otherwise silently clamp to `Int.MAX_VALUE` via `roundToInt()`) is rejected — the caller
 * ([com.ocbpautomixer.core.analysis.TrackAnalysisResolver]) is expected to have already validated
 * this, but this function never trusts a caller's validation alone for something this cheap to
 * re-check at the one place that actually writes to a user's real file.
 *
 * **Write-then-atomic-replace (review, code review 2026-08-15):** tags are written to a *copy* of
 * [file] in the same directory, then that copy atomically replaces the original via
 * [Files.move]/`ATOMIC_MOVE` (falling back to a plain replace where the filesystem doesn't support
 * atomic moves across the same volume, which this always is since the copy lives alongside the
 * original). This was a real gap in the original implementation, which called `AudioFileIO.write`
 * directly on the user's real file with no safety net — a jaudiotagger failure or process
 * interruption mid-write could corrupt the user's actual file with no recovery path. Writing to a
 * copy first means any failure leaves the original completely untouched; a successful move only
 * ever replaces the whole file in one atomic filesystem operation, never a partial in-place edit.
 */
internal fun writeAnalysisTagsToFile(file: File, bpm: Float, musicalKey: String?): Boolean {
    if (!bpm.isFinite() || bpm !in MIN_PLAUSIBLE_BPM..MAX_PLAUSIBLE_BPM) {
        LOG.log(Level.FINE, "Refusing to write implausible bpm=$bpm for ${file.name}")
        return false
    }
    val tempFile = File(file.parentFile, "${file.nameWithoutExtension}.ocbp-tagwrite-${System.nanoTime()}.${file.extension}")
    return try {
        Files.copy(file.toPath(), tempFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        val audioFile = AudioFileIO.read(tempFile)
        val tag = audioFile.tagOrCreateAndSetDefault
        tag.setField(FieldKey.BPM, bpm.roundToInt().toString())
        if (musicalKey != null) {
            tag.setField(FieldKey.KEY, musicalKey)
        } else {
            // No key was detected — leave any pre-existing KEY field alone rather than guessing
            // whether clearing it is wanted; only BPM is guaranteed non-null by this function's
            // caller contract (Story 2.4's TrackAnalysisResolver only calls this when bpm is
            // plausible, never merely non-null).
        }
        AudioFileIO.write(audioFile)
        try {
            Files.move(tempFile.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (unsupported: java.nio.file.AtomicMoveNotSupportedException) {
            // Some filesystems (network mounts, certain FAT variants) don't support atomic moves —
            // fall back to a plain replace; still a single whole-file replace, just not guaranteed
            // atomic against a concurrent reader on that specific filesystem type.
            Files.move(tempFile.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        true
    } catch (t: Throwable) {
        LOG.log(Level.FINE, "Tag write-back failed for ${file.name}: ${t.message}")
        tempFile.delete()
        false
    }
}

/**
 * Removes [file]'s BPM field only, preserving every other tag field (Story 5-8).
 *
 * Deliberately additive rather than a "clear all analysis" call: the musical key was detected by
 * an algorithm this story did not change, so discarding a good `TKEY` would throw away correct data
 * and force the key-detection lane to re-derive it.
 *
 * Same write-then-atomic-replace discipline as [writeAnalysisTagsToFile] — this operates on a user's
 * real file, so a failure anywhere leaves the original byte-for-byte untouched and returns `false`.
 * A file with no BPM field to begin with is not an error: the post-condition (no BPM tag) already
 * holds, so it returns `true`.
 */
internal fun clearBpmTagFromFile(file: File): Boolean {
    val tempFile = File(file.parentFile, "${file.nameWithoutExtension}.ocbp-tagclear-${System.nanoTime()}.${file.extension}")
    return try {
        Files.copy(file.toPath(), tempFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        val audioFile = AudioFileIO.read(tempFile)
        val tag = audioFile.tagOrCreateAndSetDefault
        val hadBpm = tag.hasField(FieldKey.BPM)
        tag.deleteField(FieldKey.BPM)
        if (!hadBpm) {
            // Nothing to remove, and the file is already in the state we want - do not rewrite it.
            tempFile.delete()
            return true
        }
        AudioFileIO.write(audioFile)
        try {
            Files.move(tempFile.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (unsupported: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(tempFile.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        true
    } catch (t: Throwable) {
        LOG.log(Level.FINE, "BPM tag clear failed for ${file.name}: ${t.message}")
        tempFile.delete()
        false
    }
}

private const val MIN_PLAUSIBLE_BPM = 20f
private const val MAX_PLAUSIBLE_BPM = 400f
