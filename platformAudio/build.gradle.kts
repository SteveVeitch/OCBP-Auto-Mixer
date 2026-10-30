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
        val desktopTest by getting {
            kotlin.srcDir("src/diagnosticTest/kotlin")
            dependencies {
                implementation(libs.sqldelight.sqlite.driver)
                implementation(libs.kotlinx.coroutines.core)
                implementation(libs.kotlinx.serialization.json)
            }
        }
        // Story 2.17 (Prep H): instrumented tests running on real ART + the real ocbp_audio
        // native library via connectedAndroidTest - the only mechanism that can exercise the
        // Oboe/JNI path (Robolectric shadows the Android framework but never loads real
        // native code). KGP auto-creates this source set for any androidTarget(); `by getting`
        // resolves it directly, matching the existing commonMain/androidMain/desktopMain style.
        val androidInstrumentedTest by getting {
            kotlin.srcDir("src/diagnosticTest/kotlin")
            dependencies {
                implementation(libs.sqldelight.android.driver)
                implementation(libs.kotlinx.coroutines.core)
                implementation(libs.kotlinx.serialization.json)
                implementation(libs.androidx.test.runner)
                implementation(libs.androidx.test.ext.junit)
                // Deliberately no kotlin("test") here - this suite is written entirely against
                // org.junit.* (unlike commonTest/desktopTest, which use kotlin.test); adding it
                // back would be an unused dependency (code review, Story 2.17).
                implementation(libs.junit)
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
        // Story 2.17 (Prep H): required for connectedAndroidTest to run instrumented tests.
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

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

// Story 2.15 (Prep F): builds the desktop SoundTouch JNI native library via CMake + MSVC.
// The resulting DLL is copied to platformAudio/src/desktopMain/resources/ so it lands on the
// desktop classpath and can be extracted by DesktopSoundTouchBridge at load time.
tasks.register<Exec>("buildDesktopSoundTouch") {
    group = "verification"
    description = "Builds the desktop SoundTouch JNI library (ocbp_soundtouch.dll) via CMake + MSVC."
    val cmakePath = System.getenv("CMAKE_PATH")
        ?: "C:/Program Files/Microsoft Visual Studio/18/Community/Common7/IDE/CommonExtensions/Microsoft/CMake/CMake/bin/cmake.exe"
    val srcDir = file("src/desktopMain/cpp")
    val buildDir = file("src/desktopMain/cpp/build")
    val javaHome = System.getenv("JAVA_HOME") ?: "C:/Users/steve/.gradle/jdks/eclipse_adoptium-17-amd64-windows.2"
    commandLine(
        cmakePath,
        "-S", srcDir.absolutePath,
        "-B", buildDir.absolutePath,
        "-G", "Visual Studio 18 2026",
        "-A", "x64",
        "-DJAVA_HOME=$javaHome",
    )
    doLast {
        exec {
            commandLine(
                cmakePath,
                "--build", buildDir.absolutePath,
                "--config", "Release",
            )
        }
        // Copy DLL to classpath resources so DesktopSoundTouchBridge can extract it.
        val resourcesDir = file("src/desktopMain/resources")
        resourcesDir.mkdirs()
        copy {
            from(buildDir.resolve("Release/ocbp_soundtouch.dll"))
            into(resourcesDir)
        }
    }
}
