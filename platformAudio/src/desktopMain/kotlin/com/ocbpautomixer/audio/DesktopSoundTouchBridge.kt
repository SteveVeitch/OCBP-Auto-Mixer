package com.ocbpautomixer.audio

import java.io.File

/**
 * Desktop implementation of [SoundTouchPort] via JNI to the vendored SoundTouch 2.4.1
 * native library (LGPL-2.1). The native library is built by `platformAudio/src/desktopMain/cpp/CMakeLists.txt`
 * (task `buildDesktopSoundTouch`) and loaded at class-init time from the classpath resources.
 */
class DesktopSoundTouchBridge : SoundTouchPort {

    companion object {
        init {
            val libName = "ocbp_soundtouch"
            val ext = if (System.getProperty("os.name").lowercase().contains("win")) ".dll" else ".so"
            val resourcePath = "$libName$ext"

            // Extract from classpath to a temp file and load.
            val stream = DesktopSoundTouchBridge::class.java.classLoader.getResourceAsStream(resourcePath)
                ?: error("Native library not found on classpath: $resourcePath — run buildDesktopSoundTouch first")
            val tempFile = File.createTempFile(libName, ext)
            tempFile.deleteOnExit()
            stream.use { input -> tempFile.outputStream().use { output -> input.copyTo(output) } }
            System.load(tempFile.absolutePath)
        }
    }

    private var handle: Long = nativeCreate()

    override fun setTempo(tempo: Float) {
        nativeSetTempo(handle, tempo)
    }

    override fun setPitch(pitch: Float) {
        nativeSetPitch(handle, pitch)
    }

    override fun process(input: FloatArray, inputFrames: Int, output: FloatArray, outputFrames: Int): Int {
        return nativeProcess(handle, input, inputFrames, output, outputFrames)
    }

    override fun close() {
        if (handle != 0L) {
            nativeDestroy(handle)
            handle = 0L
        }
    }

    private external fun nativeCreate(): Long
    private external fun nativeDestroy(handle: Long)
    private external fun nativeSetTempo(handle: Long, tempo: Float)
    private external fun nativeSetPitch(handle: Long, pitch: Float)
    private external fun nativeProcess(handle: Long, input: FloatArray, inputFrames: Int, output: FloatArray, outputFrames: Int): Int
}
