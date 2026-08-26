package com.ocbpautomixer.app

import com.ocbpautomixer.core.core.MixerController

/**
 * Story 4.0: process-scoped holder for the [MixerController] singleton. The controller is
 * constructed inside `MainActivity.setContent{}` (the composition root) but must be reachable
 * from `MediaPlaybackService` (an Android `Service` that lives outside the composition tree).
 *
 * Thread-safety: [MixerController] is itself thread-safe (its internal `MixerStore` uses
 * `MutableStateFlow` which is safe from any thread); the holder's `var` is written once in
 * `onCreate` and read from the service's `onCreate` — effectively single-write, so no
 * synchronization is needed beyond the one-time assignment.
 */
object MediaSessionHolder {
    var controller: MixerController? = null
        private set

    fun attach(controller: MixerController) {
        this.controller = controller
    }

    fun detach() {
        this.controller = null
    }
}
