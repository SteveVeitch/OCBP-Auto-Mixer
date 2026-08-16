package com.ocbpautomixer.core.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Thread-safe, lock-free dispatch + [StateFlow] projection over [MixerReducer] (Story 2.5, AD-3:
 * "all user input and automation emit commands into one action pipeline; a single reducer applies
 * them"; AD-14-adjacent: this store itself never blocks or uses a `Mutex`).
 *
 * [dispatch] uses [MutableStateFlow.compareAndSet] in a retry loop rather than a plain
 * read-modify-write — a straight `state.value = reduce(state.value, command)` would lose updates
 * under concurrent dispatch from multiple coroutines/threads (both readers could observe the same
 * stale `prev` and the second writer's result would silently clobber the first's). This mirrors
 * the same atomic-publish discipline `SnapshotHolder` established in Story 2.1, just built on
 * `MutableStateFlow`'s own built-in CAS instead of a raw `AtomicReference`, since `MutableStateFlow`
 * is itself `commonMain`-available (no `jvmAndAndroidMain`/platform-specific placement needed).
 */
class MixerStore {
    private val _state = MutableStateFlow(MixerState())
    val state: StateFlow<MixerState> = _state.asStateFlow()

    fun dispatch(command: Command) {
        while (true) {
            val prev = _state.value
            val next = MixerReducer.reduce(prev, command)
            if (_state.compareAndSet(prev, next)) return
        }
    }
}
