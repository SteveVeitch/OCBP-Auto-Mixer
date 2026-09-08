package com.ocbpautomixer.audio

import java.util.concurrent.atomic.AtomicInteger

/**
 * Lock-free single-producer/single-consumer ring buffer of interleaved stereo float frames
 * (Story 2.3, AD-13). Desktop-only: Android's real-time reader is native C++ (Story 2.1's
 * architectural fork - the real-time thread there is `OboeEngine::onAudioReady`), so the
 * equivalent ring buffer for Android lives in `OboeEngine.{h,cpp}` instead. Desktop's real-time
 * reader IS a Kotlin thread (`DesktopAudioEngine`'s writer thread), so a pure-Kotlin ring buffer
 * here is both correct and sufficient - no native twin is needed on this platform.
 *
 * [tryWrite] is called from a deck's decode-ahead IO thread (producer); [tryRead] is called from
 * the real-time writer thread (consumer). Never blocks, never allocates on either side's hot path.
 */
class DecodeRingBuffer(capacityFrames: Int, private val channels: Int = 2) {
    private val capacity = capacityFrames
    private val buffer = FloatArray(capacityFrames * channels)
    private val writeIndex = AtomicInteger(0)
    private val readIndex = AtomicInteger(0)

    /** Frames currently queued, ready to read. */
    fun availableToRead(): Int {
        val w = writeIndex.get()
        val r = readIndex.get()
        return (w - r + capacity) % capacity
    }

    /** Frames the SPSC producer may still write before the ring is full (capacity - 1 keeps the
     *  single-cursor wrap unambiguous). Internal so the stretch producer and desktop tests can gate
     *  on ring space. */
    internal fun availableToWrite(): Int = capacity - 1 - availableToRead()

    /** Producer side (IO thread). Returns the number of frames actually written (may be less than [count] if the ring is nearly full). */
    fun tryWrite(frames: FloatArray, count: Int): Int {
        val writable = minOf(count, availableToWrite())
        if (writable <= 0) return 0
        var w = writeIndex.get()
        for (i in 0 until writable) {
            for (c in 0 until channels) {
                buffer[w * channels + c] = frames[i * channels + c]
            }
            w = (w + 1) % capacity
        }
        writeIndex.set(w)
        return writable
    }

    /** Consumer side (real-time writer thread). Returns the number of frames actually read - less than [count] means underrun; caller must silence-fill the remainder (AD-13). */
    fun tryRead(out: FloatArray, count: Int): Int = tryRead(out, 0, count)

    /** Offset variant: writes frames starting at [offsetFrames] in [out] (Story 3.4 review: lets a
     *  caller prepend already-produced frames - e.g. a stranded stretch backlog - before the fresh
     *  ring read inside one chunk). Same lock-free discipline as [tryRead]. */
    fun tryRead(out: FloatArray, offsetFrames: Int, count: Int): Int {
        val readable = minOf(count, availableToRead())
        if (readable <= 0) return 0
        var r = readIndex.get()
        var o = offsetFrames
        for (i in 0 until readable) {
            for (c in 0 until channels) {
                out[o * channels + c] = buffer[r * channels + c]
            }
            r = (r + 1) % capacity
            o++
        }
        readIndex.set(r)
        return readable
    }

    /** Discards any queued frames (e.g. on stop/seek) - not real-time-safe, control-thread only. */
    fun clear() {
        readIndex.set(writeIndex.get())
    }
}
