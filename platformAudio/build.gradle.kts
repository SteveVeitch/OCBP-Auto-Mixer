import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidLibrary)
}

kotlin {
    jvmToolchain(17)

    androidTarget {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }

    jvm("desktop") {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }

    sourceSets {
        val commonMain by getting {
            dependencies {
                // sharedCore defines the AudioEnginePort port + RenderSnapshot seed type
                // (AD-18: platformAudio implements the concrete engine, adapting
                // sharedCore's graph to a real sink - sharedCore never depends back).
                implementation(project(":sharedCore"))
            }
        }
        val androidMain by getting {
            dependencies {
                // Prefab-packaged Oboe binaries + headers (pre-built path, not build-from-source).
                implementation(libs.oboe.android)
            }
        }
        val desktopMain by getting {
            dependencies {
                // MP3 decode (AD-23) - WAV decode reuses javax.sound.sampled, already on the JVM.
                implementation(libs.jlayer)
            }
        }
        val commonTest by getting {
            dependencies {
                implementation(kotlin("test"))
            }
        }
    }
}

android {
    namespace = "com.ocbpautomixer.audio"
    compileSdk = libs.versions.android.compileSdk.get().toInt()
    ndkVersion = libs.versions.ndk.get()

    defaultConfig {
        minSdk = libs.versions.android.minSdk.get().toInt()

        externalNativeBuild {
            cmake {
                // arm64-v8a: real Fold7 device deploy. x86_64: the ocbp_fold AVD used for
                // every prior story's emulator verification. Both are required - building
                // only one would silently break the other verification surface.
                abiFilters += listOf("arm64-v8a", "x86_64")
                arguments += listOf("-DANDROID_STL=c++_shared")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/androidMain/cpp/CMakeLists.txt")
            version = libs.versions.cmake.get()
        }
    }

    buildFeatures {
        prefab = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// Story 2.1 build-spike verification: runs the desktop soak-test harness
// (DesktopAudioEngineSoakMain.kt) with the desktop compilation's own classpath - no
// `application` plugin / composeApp involvement needed for the desktop target.
tasks.register<JavaExec>("runDesktopAudioSoak") {
    group = "verification"
    description = "Runs the Story 2.1 desktop audio engine soak-test harness. Pass duration in seconds as an arg (default 1200)."
    val mainCompilation = kotlin.targets.getByName("desktop").compilations.getByName("main")
    dependsOn(mainCompilation.compileTaskProvider)
    classpath = mainCompilation.output.allOutputs + (mainCompilation.runtimeDependencyFiles ?: files())
    mainClass.set("com.ocbpautomixer.audio.DesktopAudioEngineSoakMainKt")
}

// Story 2.3 build-spike verification: runs the REAL decode-ahead pipeline soak
// (DesktopDecodeSoakMain.kt) - distinct from the Story 2.1 synthetic-test-tone soak above.
tasks.register<JavaExec>("runDesktopDecodeSoak") {
    group = "verification"
    description = "Runs the Story 2.3 real-decode-path soak test. Pass duration in seconds as an arg (default 300)."
    val mainCompilation = kotlin.targets.getByName("desktop").compilations.getByName("main")
    dependsOn(mainCompilation.compileTaskProvider)
    classpath = mainCompilation.output.allOutputs + (mainCompilation.runtimeDependencyFiles ?: files())
    mainClass.set("com.ocbpautomixer.audio.DesktopDecodeSoakMainKt")
}

// Story 2.3 build-spike verification: generates a long WAV fixture for manual on-device
// (Android) soak/pause verification. Args via --args="path seconds".
tasks.register<JavaExec>("generateFixture") {
    group = "verification"
    val mainCompilation = kotlin.targets.getByName("desktop").compilations.getByName("main")
    dependsOn(mainCompilation.compileTaskProvider)
    classpath = mainCompilation.output.allOutputs + (mainCompilation.runtimeDependencyFiles ?: files())
    mainClass.set("com.ocbpautomixer.audio.GenerateFixtureMainKt")
}
