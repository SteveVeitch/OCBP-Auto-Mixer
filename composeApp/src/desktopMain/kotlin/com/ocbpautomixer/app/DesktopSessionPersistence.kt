package com.ocbpautomixer.app

import com.ocbpautomixer.core.persist.SessionPersistence
import java.io.File
import java.io.FileNotFoundException

/**
 * Story 4.1 (FR-4.2, AD-5): [SessionPersistence] over a desktop file at
 * `~/.ocbp-automixer/session.json`. The parent directory is created lazily on first save.
 *
 * A missing file on first launch reads as `null` (cold open), never throws.
 */
class DesktopSessionPersistence(
    private val file: File = File(
        System.getProperty("user.home"),
        ".ocbp-automixer",
    ).resolve(FILE_NAME),
) : SessionPersistence {

    override fun save(json: String) {
        file.parentFile?.mkdirs()
        file.writeText(json, Charsets.UTF_8)
    }

    override fun load(): String? {
        return try {
            if (!file.exists()) null else file.readText(Charsets.UTF_8)
        } catch (e: FileNotFoundException) {
            null
        } catch (e: Exception) {
            null
        }
    }

    override fun clear() {
        file.delete()
    }

    private companion object {
        const val FILE_NAME = "session.json"
    }
}
