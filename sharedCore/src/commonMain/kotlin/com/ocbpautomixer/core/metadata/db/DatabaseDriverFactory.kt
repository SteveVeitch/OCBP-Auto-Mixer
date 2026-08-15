package com.ocbpautomixer.core.metadata.db

import app.cash.sqldelight.db.SqlDriver

/**
 * Platform seam for creating the SQLDelight driver (AD-11). Implementations live in the
 * platform UI module so sharedCore's commonMain stays pure zero-platform Kotlin.
 */
interface DatabaseDriverFactory {
    fun createDriver(): SqlDriver
}
