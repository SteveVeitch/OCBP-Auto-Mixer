package com.ocbpautomixer.core.metadata

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * Story 3.1 (Task 1): `audioSourceFor` promotes the URI -> [AudioSource] conversion previously
 * duplicated inline in composeApp's `App.kt` (`onTrackTap`) into `sharedCore`, so the new
 * `HarmonicBpmPicker` (and anything else in `sharedCore`) can build an [AudioSource] from a
 * [com.ocbpautomixer.core.metadata.LibraryRepository]-sourced `uri` string without depending on
 * composeApp (AD-18 layering).
 */
class AudioSourceTest {

    @Test
    fun `audioSourceFor returns ContentUri for a content colon slash slash uri`() {
        val source = audioSourceFor("content://com.android.providers/tree/1234/document/5678")

        assertIs<AudioSource.ContentUri>(source)
        assertEquals("content://com.android.providers/tree/1234/document/5678", source.uri)
    }

    @Test
    fun `audioSourceFor returns FilePath for a plain absolute path`() {
        val source = audioSourceFor("""C:\Music\track.mp3""")

        assertIs<AudioSource.FilePath>(source)
        assertEquals("""C:\Music\track.mp3""", source.uri)
        assertEquals("""C:\Music\track.mp3""", source.path)
    }
}
