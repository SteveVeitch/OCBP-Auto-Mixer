package com.ocbpautomixer.core.metadata

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ManagedFolderNameTest {

    @Test
    fun `accepts an ordinary name`() {
        val result = validateManagedFolderName("My Mix Files")
        assertEquals(NameValidationResult.Valid("My Mix Files"), result)
    }

    @Test
    fun `trims leading and trailing whitespace before validating and storing`() {
        val result = validateManagedFolderName("  My Mix Files  ")
        assertEquals(NameValidationResult.Valid("My Mix Files"), result)
    }

    @Test
    fun `rejects an empty name`() {
        val result = validateManagedFolderName("")
        assertTrue(result is NameValidationResult.Invalid)
    }

    @Test
    fun `rejects a whitespace-only name`() {
        val result = validateManagedFolderName("   ")
        assertTrue(result is NameValidationResult.Invalid)
    }

    @Test
    fun `rejects each forbidden character`() {
        val forbidden = listOf('<', '>', ':', '"', '/', '\\', '|', '?', '*')
        forbidden.forEach { char ->
            val result = validateManagedFolderName("My${char}Files")
            assertTrue(result is NameValidationResult.Invalid, "expected '$char' to be rejected")
        }
    }

    @Test
    fun `rejects ASCII control characters`() {
        val result = validateManagedFolderName("My\u0007Files")
        assertTrue(result is NameValidationResult.Invalid)
    }

    @Test
    fun `rejects Windows reserved device names bare and cased`() {
        val reserved = listOf(
            "CON", "con", "Con", "PRN", "AUX", "NUL",
            "COM0", "COM1", "COM9", "LPT0", "LPT1", "LPT9",
        )
        reserved.forEach { name ->
            val result = validateManagedFolderName(name)
            assertTrue(result is NameValidationResult.Invalid, "expected '$name' to be rejected")
        }
    }

    @Test
    fun `rejects Windows reserved device names with an extension`() {
        val result = validateManagedFolderName("con.txt")
        assertTrue(result is NameValidationResult.Invalid)
    }

    @Test
    fun `a reserved-looking name that is actually longer is accepted`() {
        // "Console" starts with CON but is not the reserved device name itself.
        val result = validateManagedFolderName("Console")
        assertEquals(NameValidationResult.Valid("Console"), result)
    }

    @Test
    fun `rejects a trailing dot`() {
        val result = validateManagedFolderName("My Files.")
        assertTrue(result is NameValidationResult.Invalid)
    }

    @Test
    fun `a trailing space is trimmed rather than rejected`() {
        // Leading/trailing whitespace is not user-visible/meaningful for a folder name — the
        // validator normalizes it via trim() rather than rejecting, matching ordinary text-field
        // conventions. A trailing DOT is different (trim() does not remove it) and is rejected below.
        val result = validateManagedFolderName("My Files ")
        assertEquals(NameValidationResult.Valid("My Files"), result)
    }

    @Test
    fun `accepts a name at exactly the length cap`() {
        val name = "a".repeat(200)
        val result = validateManagedFolderName(name)
        assertEquals(NameValidationResult.Valid(name), result)
    }

    @Test
    fun `rejects a name one character over the length cap`() {
        val name = "a".repeat(201)
        val result = validateManagedFolderName(name)
        assertTrue(result is NameValidationResult.Invalid)
    }

    @Test
    fun `invalid reasons are non-blank and contain no exclamation marks`() {
        val cases = listOf("", "   ", "My/Files", "CON", "My Files.", "a".repeat(201))
        cases.forEach { raw ->
            val result = validateManagedFolderName(raw) as NameValidationResult.Invalid
            assertTrue(!result.reason.contains("!"), "reason should not contain '!': ${result.reason}")
            assertTrue(result.reason.isNotBlank())
        }
    }
}
