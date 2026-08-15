package com.ocbpautomixer.app

import android.content.Context
import com.ocbpautomixer.core.metadata.LibraryConfig
import com.ocbpautomixer.core.metadata.LibraryConfigStore
import kotlinx.serialization.json.Json

/** [LibraryConfigStore] persisted via kotlinx.serialization in SharedPreferences (AD-12). */
class AndroidLibraryConfigStore(context: Context) : LibraryConfigStore {
    private val prefs = context.getSharedPreferences("ocbp_auto_mixer_config", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    override fun load(): LibraryConfig =
        prefs.getString(KEY, null)
            ?.let { runCatching { json.decodeFromString<LibraryConfig>(it) }.getOrNull() }
            ?: LibraryConfig()

    override fun save(config: LibraryConfig) {
        // commit() (not apply()): the grant's libraryRootUri must survive an immediate process
        // death right after the SAF picker returns (AC-2 "survives restart").
        prefs.edit().putString(KEY, json.encodeToString(LibraryConfig.serializer(), config)).commit()
    }

    private companion object {
        const val KEY = "library_config"
    }
}
