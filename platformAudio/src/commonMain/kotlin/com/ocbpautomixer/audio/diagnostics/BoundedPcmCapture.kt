package com.ocbpautomixer.audio.diagnostics

/** Single render-writer. Allocate/attach before start; inspect only after stop/join.
 * No callback allocation, I/O, locks, resizing or clock reads. Saturates instead of overwriting. */
class BoundedPcmCapture(val capacityFrames: Int) {
    init { require(capacityFrames in 1..48_000 * 600) }
    val samples = FloatArray(capacityFrames * 2)
    var frames = 0; private set
    var overflowFrames = 0L; private set
    var startMasterFrame = -1L; private set
    val firstConsumptionMaster = longArrayOf(-1, -1)
    val firstConsumptionPosition = longArrayOf(-1, -1)
    fun consumed(deck: Int, master: Long, position: Long, count: Int) {
        if (count > 0 && firstConsumptionMaster[deck] < 0) {
            firstConsumptionMaster[deck] = master
            firstConsumptionPosition[deck] = position
        }
    }
    fun append(pcm: FloatArray, count: Int, master: Long, hasData: Boolean) {
        if (startMasterFrame < 0) startMasterFrame = master
        val accepted = minOf(count, capacityFrames - frames)
        var i = 0
        while (i < accepted * 2) {
            samples[frames * 2 + i] = if (hasData) pcm[i].coerceIn(-1f, 1f) else 0f
            i++
        }
        frames += accepted
        overflowFrames += count - accepted
    }
}
