import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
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
                implementation(compose.runtime)
                implementation(compose.foundation)
                implementation(compose.material)
                implementation(compose.ui)
                implementation(project(":sharedCore"))
                implementation(libs.kotlinx.serialization.json)
            }
        }
        val androidMain by getting {
            dependencies {
                implementation(libs.androidx.activity.compose)
                implementation(libs.androidx.documentfile)
                implementation(libs.sqldelight.android.driver)
                // Story 4.0: MediaSessionCompat for Android Auto / foreground service.
                implementation(libs.media.session)
                // Story 2.1 diagnostic harness dependency, now also the real Story 2.3
                // composition-root need: MainActivity constructs the concrete OboeAudioEngine +
                // AndroidDecodePort here, same DI pattern as Story 1.2's DatabaseDriverFactory.
                // (AudioEngineSoakActivity's own temporary-debt framing is unchanged - see its KDoc.)
                implementation(project(":platformAudio"))
            }
        }
        val desktopMain by getting {
            dependencies {
                implementation(compose.desktop.currentOs)
                implementation(libs.sqldelight.sqlite.driver)
                // Desktop Dispatchers.Main (AWT/Swing EDT) — Compose Desktop does not pull
                // kotlinx-coroutines-swing transitively; App.kt's common code hops to Main.
                implementation(libs.kotlinx.coroutines.swing)
                // Story 2.3: main.kt constructs the concrete DesktopAudioEngine + DesktopDecodePort.
                implementation(project(":platformAudio"))
            }
        }
        val desktopTest by getting {
            dependencies {
                implementation(kotlin("test"))
            }
        }
    }
}

android {
    namespace = "com.ocbpautomixer.app"
    compileSdk = libs.versions.android.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "com.ocbpautomixer.app"
        minSdk = libs.versions.android.minSdk.get().toInt()
        targetSdk = libs.versions.android.targetSdk.get().toInt()
        versionCode = 1
        versionName = "0.1.0"
    }

    sourceSets["main"].manifest.srcFile("src/androidMain/AndroidManifest.xml")

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

compose.desktop {
    application {
        mainClass = "com.ocbpautomixer.app.MainKt"
    }
}
