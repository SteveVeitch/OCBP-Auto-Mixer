package com.ocbpautomixer.app

import com.ocbpautomixer.core.metadata.LibraryConfig
import com.ocbpautomixer.core.metadata.LibraryConfigStore
import kotlinx.serialization.json.Json
import java.io.File

/** [LibraryConfigStore] persisted via kotlinx.serialization in a JSON file under the user's home (AD-12). */
class DesktopLibraryConfigStore(
    private val file: File = File(System.getProperty("user.home"), ".ocbp_auto_mixer/config.json"),
) : LibraryConfigStore {
    private val json = Json { ignoreUnknownKeys = true }

    override fun load(): LibraryConfig {
        if (!file.exists()) return LibraryConfig()
        return runCatching {
            json.decodeFromString<LibraryConfig>(file.readText())
        }.getOrDefault(LibraryConfig())
    }

    override fun save(config: LibraryConfig) {
        file.parentFile?.mkdirs()
        file.writeText(json.encodeToString(LibraryConfig.serializer(), config))
    }
}
