package com.ocbpautomixer.app

import android.content.Context
import com.ocbpautomixer.core.persist.SessionPersistence
import java.io.FileNotFoundException

/**
 * Story 4.1 (FR-4.2, AD-5): [SessionPersistence] over Android internal storage —
 * `filesDir/session.json` via `Context.openFileOutput` / `openFileInput`. Internal storage
 * (not SAF) is correct here: the session JSON is app-owned state, not user library media —
 * it must survive alongside the app's other data and needs no user-granted URI.
 *
 * Can only be constructed off the UI thread for read/write (called by the composition root's
 * `Dispatchers.Default` startup/shutdown paths). A missing file on first launch reads as `null`
 * (cold open), never throws.
 */
class AndroidSessionPersistence(context: Context) : SessionPersistence {

    private val filesDir = context.filesDir

    override fun save(json: String) {
        val file = java.io.File(filesDir, FILE_NAME)
        file.writeText(json, Charsets.UTF_8)
    }

    override fun load(): String? {
        val file = java.io.File(filesDir, FILE_NAME)
        return try {
            file.readText(Charsets.UTF_8)
        } catch (e: FileNotFoundException) {
            null
        } catch (e: Exception) {
            // Unreadable/corrupt file — surface as a cold open; the serialized bytes are not
            // worth crashing over (AD-5 survival). Never silently drop a *valid* session though:
            // corruption only when the read itself fails.
            null
        }
    }

    override fun clear() {
        java.io.File(filesDir, FILE_NAME).delete()
    }

    private companion object {
        const val FILE_NAME = "session.json"
    }
}
