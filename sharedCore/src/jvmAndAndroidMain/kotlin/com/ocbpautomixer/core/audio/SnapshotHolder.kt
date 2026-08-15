package com.ocbpautomixer.core.audio

import java.util.concurrent.atomic.AtomicReference

/**
 * Lock-free publish/read for [RenderSnapshot].
 *
 * The control side calls [publish]; the render callback / writer thread calls
 * [current] on every cycle. Backed by [AtomicReference] (JVM-only API) - per the
 * `jvmAndAndroidMain` intermediate source set already established in Story 1.2 for
 * jaudiotagger, this JVM-specific code lives here rather than in `commonMain` (which
 * stays pure zero-platform Kotlin with no `java.util` imports).
 *
 * [publish]/[current] never block and never allocate beyond the reference swap
 * itself, satisfying AD-14's lock-free discipline for the hot path.
 */
class SnapshotHolder(initial: RenderSnapshot = RenderSnapshot()) {
    private val ref = AtomicReference(initial)

    fun publish(snapshot: RenderSnapshot) {
        ref.set(snapshot)
    }

    fun current(): RenderSnapshot = ref.get()
}
