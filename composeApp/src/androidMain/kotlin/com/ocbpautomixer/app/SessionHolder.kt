package com.ocbpautomixer.app

import com.ocbpautomixer.core.core.MixerController
import com.ocbpautomixer.core.persist.SessionStore

/**
 * Story 4.1: process-scoped holder bridging the composition root (where [MixerController] +
 * [SessionStore] are constructed) and `MainActivity.onDestroy()` / `onTaskRemoved()`, which run
 * outside the composition tree but must persist the session before process teardown. Same
 * single-write-then-read shape as [MediaSessionHolder].
 */
object SessionHolder {
    var sessionStore: SessionStore? = null
        private set
    var mixerController: MixerController? = null
        private set

    fun attach(sessionStore: SessionStore?, mixerController: MixerController) {
        this.sessionStore = sessionStore
        this.mixerController = mixerController
    }

    fun detach() {
        this.sessionStore = null
        this.mixerController = null
    }
}
