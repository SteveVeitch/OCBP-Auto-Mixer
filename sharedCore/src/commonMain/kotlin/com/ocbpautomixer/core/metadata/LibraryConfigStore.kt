package com.ocbpautomixer.core.metadata

/** Platform seam for loading/saving [LibraryConfig]. Persistence (file/SharedPreferences) is platform-owned. */
interface LibraryConfigStore {
    fun load(): LibraryConfig
    fun save(config: LibraryConfig)
}
