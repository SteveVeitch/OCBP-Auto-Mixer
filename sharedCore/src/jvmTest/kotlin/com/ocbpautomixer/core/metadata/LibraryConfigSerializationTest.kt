package com.ocbpautomixer.core.metadata

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals

class LibraryConfigSerializationTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `round-trips the defaults`() {
        val original = LibraryConfig()
        val decoded = json.decodeFromString<LibraryConfig>(json.encodeToString(LibraryConfig.serializer(), original))
        assertEquals(original, decoded)
    }

    @Test
    fun `round-trips a custom config`() {
        val original = LibraryConfig(
            managedFolderName = "My Mix Files",
            libraryRootUri = "content://com.android.externalstorage.documents/tree/primary%3AMusic",
            libraryGrantBroken = true,
        )
        val decoded = json.decodeFromString<LibraryConfig>(json.encodeToString(LibraryConfig.serializer(), original))
        assertEquals(original, decoded)
    }

    @Test
    fun `is tolerant of unknown keys`() {
        val stale = """{"managedFolderName":"Old","libraryRootUri":null,"futureField":42}"""
        val decoded = json.decodeFromString<LibraryConfig>(stale)
        assertEquals("Old", decoded.managedFolderName)
    }

    @Test
    fun `a saved config from before Story 1_5 deserializes with libraryGrantBroken defaulting to false`() {
        val preStory15Json = """{"managedFolderName":"OCBP Auto Mixer Files","libraryRootUri":"/home/steve/Music"}"""
        val decoded = json.decodeFromString<LibraryConfig>(preStory15Json)
        assertEquals(false, decoded.libraryGrantBroken)
    }

    @Test
    fun `libraryGrantBroken round-trips`() {
        val original = LibraryConfig(libraryGrantBroken = true)
        val decoded = json.decodeFromString<LibraryConfig>(json.encodeToString(LibraryConfig.serializer(), original))
        assertEquals(true, decoded.libraryGrantBroken)
    }

    @Test
    fun `activeFilter round-trips (Story 4_1 review decision D3)`() {
        val original = LibraryConfig(activeFilter = LibraryFilter(genre = "Drum & Bass", artist = "DLR"))
        val decoded = json.decodeFromString<LibraryConfig>(json.encodeToString(LibraryConfig.serializer(), original))
        assertEquals(original.activeFilter, decoded.activeFilter)
    }

    @Test
    fun `config saved before Story 4_1 deserializes with activeFilter defaulting to include-all`() {
        val preStory41Json = """{"managedFolderName":"OCBP Auto Mixer Files","libraryRootUri":null,"libraryGrantBroken":false}"""
        val decoded = json.decodeFromString<LibraryConfig>(preStory41Json)
        assertEquals(LibraryFilter(), decoded.activeFilter)
        assertEquals(false, decoded.activeFilter.isActive)
    }

    @Test
    fun `analysisRange round-trips (Story 2_23)`() {
        val original = LibraryConfig(analysisRange = AnalysisRange.RANGE_100_200)
        val decoded = json.decodeFromString<LibraryConfig>(json.encodeToString(LibraryConfig.serializer(), original))
        assertEquals(original.analysisRange, decoded.analysisRange)
    }

    @Test
    fun `config saved before Story 2_23 deserializes with analysisRange defaulting to RANGE_80_180`() {
        val preStory223Json = """{"managedFolderName":"OCBP Auto Mixer Files","libraryRootUri":null,"libraryGrantBroken":false,"activeFilter":{"genre":null,"artist":null,"album":null,"year":null}}"""
        val decoded = json.decodeFromString<LibraryConfig>(preStory223Json)
        assertEquals(AnalysisRange.RANGE_80_180, decoded.analysisRange)
    }

    // Story 5.9 (AC-4, review patch 7): ThemePreference serialization coverage.

    @Test
    fun `themePreference round-trips all values (Story 5_9)`() {
        ThemePreference.entries.forEach { pref ->
            val original = LibraryConfig(themePreference = pref)
            val encoded = json.encodeToString(LibraryConfig.serializer(), original)
            val decoded = json.decodeFromString<LibraryConfig>(encoded)
            assertEquals(pref, decoded.themePreference, "round-trip failed for $pref")
        }
    }

    @Test
    fun `config saved before Story 5_9 deserializes with themePreference defaulting to DARK`() {
        val preStory59Json = """{"managedFolderName":"OCBP Auto Mixer Files","libraryRootUri":null,"libraryGrantBroken":false,"activeFilter":{"genre":null,"artist":null,"album":null,"year":null},"analysisRange":"RANGE_80_180"}"""
        val decoded = json.decodeFromString<LibraryConfig>(preStory59Json)
        assertEquals(ThemePreference.DARK, decoded.themePreference)
    }

    @Test
    fun `a managedFolderName-only change preserves libraryRootUri and libraryGrantBroken (Story 1_6, AC-3)`() {
        val original = LibraryConfig(
            managedFolderName = "OCBP Auto Mixer Files",
            libraryRootUri = "content://com.android.externalstorage.documents/tree/primary%3AMusic",
            libraryGrantBroken = true,
        )
        val renamed = original.copy(managedFolderName = "My Renamed Folder")
        val decoded = json.decodeFromString<LibraryConfig>(json.encodeToString(LibraryConfig.serializer(), renamed))

        assertEquals("My Renamed Folder", decoded.managedFolderName)
        assertEquals(original.libraryRootUri, decoded.libraryRootUri)
        assertEquals(original.libraryGrantBroken, decoded.libraryGrantBroken)
    }
}
