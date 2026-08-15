package com.ocbpautomixer.core.metadata

/**
 * Outcome of validating a proposed managed-folder name (AC-2, Story 1.6). [Valid.trimmed] is the
 * exact value to store/use — leading/trailing whitespace is normalized here so callers never have
 * to trim again.
 */
sealed interface NameValidationResult {
    data class Valid(val trimmed: String) : NameValidationResult
    data class Invalid(val reason: String) : NameValidationResult
}

private const val MAX_NAME_LENGTH = 200

/** Forbidden on Windows; harmless-but-uniformly-applied restriction on Android's more permissive local-storage SAF provider. */
private val FORBIDDEN_CHARS = charArrayOf('<', '>', ':', '"', '/', '\\', '|', '?', '*')

/** Windows reserved device names (case-insensitive, with or without an extension). */
private val RESERVED_NAMES = setOf(
    "CON", "PRN", "AUX", "NUL",
    "COM0", "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
    "LPT0", "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9",
)

/**
 * Validates a proposed managed-folder name against the Windows/NTFS restriction set (a superset
 * of what Android's local-storage SAF provider actually requires, applied uniformly on both
 * targets so the validator stays single-sourced in `sharedCore`, AD-18). Fail-closed with a short,
 * clear, non-technical reason suitable to show directly in a UI error slot (no exclamation
 * marks/emojis, matching the app's established voice/tone).
 */
fun validateManagedFolderName(raw: String): NameValidationResult {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) {
        return NameValidationResult.Invalid("Folder names can't be empty.")
    }
    if (trimmed.length > MAX_NAME_LENGTH) {
        return NameValidationResult.Invalid("That name is too long.")
    }
    if (trimmed.any { it in FORBIDDEN_CHARS || it.code in 0x00..0x1F }) {
        return NameValidationResult.Invalid("That name isn't allowed — remove special characters.")
    }
    // trim() only strips whitespace, never a trailing dot — a trailing dot would still reach the
    // filesystem, where Windows silently strips it, desyncing the stored label from the actual
    // on-disk name. Reject explicitly instead.
    if (trimmed.last() == '.') {
        return NameValidationResult.Invalid("Folder names can't end with a dot.")
    }
    val baseName = trimmed.substringBefore('.').uppercase()
    if (baseName in RESERVED_NAMES) {
        return NameValidationResult.Invalid("That name is reserved by Windows — choose another.")
    }
    return NameValidationResult.Valid(trimmed)
}
