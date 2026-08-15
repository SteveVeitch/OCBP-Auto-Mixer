package com.ocbpautomixer.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.Button
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ocbpautomixer.audio.OboeAudioEngine
import com.ocbpautomixer.core.audio.AudioEnginePort
import com.ocbpautomixer.core.audio.RenderSnapshot
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Story 2.1 build-spike verification harness ONLY - not part of the product UI (see the
 * dependency comment in `composeApp/build.gradle.kts`). Exercises [OboeAudioEngine] end-to-end
 * for the AC-4 20-minute sustained-output soak test: Start opens the stream and publishes a
 * quiet 440 Hz test tone; the frame count, underrun count, resolved sample rate, and whether the
 * low-latency (AAudio) or OpenSL ES fallback path was used are polled and displayed once a
 * second so a human can watch them for the full soak duration.
 *
 * Registered ONLY in the debug-build manifest (`composeApp/src/debug/AndroidManifest.xml`,
 * `exported="true"` so adb can launch it directly) - a release build never merges that entry
 * in, so the component does not exist to launch even though this class still compiles into the
 * APK (review, code review 2026-08-15: the original single-manifest `exported="true"` shipped
 * into every build type, not just debug). Never reachable from the launcher either way (no
 * intent-filter) - invoke explicitly via
 * `adb shell am start -n com.ocbpautomixer.app/.AudioEngineSoakActivity`.
 *
 * Story 2.5's command-pipeline wiring supersedes this; remove once the real MixerState/reducer
 * owns engine lifecycle.
 */
class AudioEngineSoakActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            // Held as the port type, not the concrete OboeAudioEngine, so this harness exercises
            // exactly the same contract composeApp's eventual real composition root will use
            // (review, code review 2026-08-15).
            val engine: AudioEnginePort = remember { OboeAudioEngine() }
            var running by remember { mutableStateOf(false) }
            var frameCount by remember { mutableStateOf(0L) }
            var underrunCount by remember { mutableStateOf(0L) }
            var sampleRate by remember { mutableStateOf(0) }
            var framesPerBurst by remember { mutableStateOf(0) }
            var lowLatency by remember { mutableStateOf(false) }
            var openResult by remember { mutableStateOf(0) }
            var errorMessage by remember { mutableStateOf("") }

            // review, code review 2026-08-15: stops the engine if the Activity is destroyed or
            // backgrounded while running, regardless of button state - previously only the Stop
            // button ever called engine.stop(), so leaving mid-soak left the native stream playing.
            DisposableEffect(Unit) {
                onDispose { if (running) engine.stop() }
            }

            DisposableEffect(running) {
                if (!running) return@DisposableEffect onDispose { }
                val scope = MainScope()
                scope.launch {
                    while (isActive) {
                        frameCount = engine.currentFrame()
                        underrunCount = engine.underrunCount()
                        if (engine is OboeAudioEngine) {
                            sampleRate = engine.sampleRate()
                            framesPerBurst = engine.framesPerBurst()
                            lowLatency = engine.isUsingLowLatencyPath()
                        }
                        delay(1_000)
                    }
                }
                onDispose { scope.cancel() }
            }

            MaterialTheme {
                Column(
                    modifier = Modifier.fillMaxSize().padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("Audio Engine Soak Test (Story 2.1 build spike)")
                    Text("Frame count: $frameCount")
                    Text("Underrun count: $underrunCount")
                    Text("Sample rate: $sampleRate Hz  |  frames/burst: $framesPerBurst")
                    Text("Low-latency (AAudio) path: $lowLatency")
                    Text("Last open result code: $openResult")
                    if (errorMessage.isNotEmpty()) {
                        Text(errorMessage)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(
                            // review, code review 2026-08-15: re-entry guard - a double-tap
                            // used to re-invoke engine.start() on top of an already-open stream.
                            enabled = !running,
                            onClick = {
                                engine.publish(RenderSnapshot(testToneAmplitude = 0.05f, testToneFrequencyHz = 440f))
                                engine.start()
                                val result = (engine as? OboeAudioEngine)?.lastOpenResultCode ?: 0
                                openResult = result
                                // review, code review 2026-08-15: only report "running" when the
                                // stream actually opened (result 0 = oboe::Result::OK) - previously
                                // this was set unconditionally, so the UI polled/reported as if
                                // playing even after a failed open.
                                if (result == 0) {
                                    errorMessage = ""
                                    running = true
                                } else {
                                    errorMessage = "Failed to start (result code $result)."
                                    engine.stop()
                                }
                            },
                        ) { Text("Start") }
                        Button(
                            enabled = running,
                            onClick = {
                                engine.stop()
                                running = false
                            },
                        ) { Text("Stop") }
                    }
                }
            }
        }
    }
}
