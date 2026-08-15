package com.ocbpautomixer.app

import android.content.Context
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import app.cash.sqldelight.db.SqlDriver
import com.ocbpautomixer.core.metadata.DEFAULT_DATABASE_NAME
import com.ocbpautomixer.core.metadata.db.AppDatabase
import com.ocbpautomixer.core.metadata.db.DatabaseDriverFactory

/** Android [DatabaseDriverFactory] (AD-11): SQLDelight on the app's SQLite database. */
class AndroidDatabaseDriverFactory(private val context: Context) : DatabaseDriverFactory {
    override fun createDriver(): SqlDriver =
        AndroidSqliteDriver(AppDatabase.Schema, context, DEFAULT_DATABASE_NAME)
}
