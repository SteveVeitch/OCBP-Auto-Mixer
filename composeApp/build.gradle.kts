import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// --- Release build inputs (recipe: make-release.bat at the repo root) ---
// Android release signing credentials live in the gitignored <root>/keystore.properties;
// when it is absent builds still succeed and the release buildType simply produces an
// unsigned APK. The app version is centralized in <root>/gradle.properties
// (app.versionName / app.versionCode) so a release is a one-line bump.
val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.exists()) keystorePropertiesFile.inputStream().use { load(it) }
}

val appVersionName = (project.findProperty("app.versionName") as String?) ?: "0.1.0"
val appVersionCode = ((project.findProperty("app.versionCode") as String?)?.toIntOrNull()) ?: 1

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
                // CMP 1.11 deprecated the compose.* String accessors ("Specify dependency
                // directly"); the compose-* catalog entries carry the same pins.
                implementation(libs.compose.runtime)
                implementation(libs.compose.foundation)
                implementation(libs.compose.material)
                implementation(libs.compose.ui)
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
            // Story 8.7 (AC-6): the shared editor parity smoke runs on desktop and Android.
            kotlin.srcDir("src/parityTest/kotlin")
            dependencies {
                implementation(kotlin("test"))
                // Story 2.21 (AC-9): gesture tests for tap-to-set on the master volume fader, EQ
                // faders and crossfader need a Compose UI-test harness — real pointer events, not
                // pure-menu math. runComposeUiTest drives down/up/perfInput against the desktop
                // Skiko renderer. Test-only; production code adds no new dependency (AC-3).
                // Catalog entry replaces the deprecated compose.desktop.uiTestJUnit4 accessor.
                implementation(libs.compose.desktop.ui.test.junit4)
                implementation(libs.compose.ui.test.junit4)
            }
        }
        // Story 4.2: instrumented tests running on ART via connectedDebugAndroidTest, mirroring
        // platformAudio's Story 2.17 harness (runner 1.6.2, ext-junit 1.2.1, junit 4.13.2).
        // These prove the foreground-service + media-session glue that Robolectric cannot
        // exercise (real NotificationManager, real foreground-service transition, real activity
        // relaunch). Written against org.junit.* like the 2.17 suite — no kotlin("test") here.
        val androidInstrumentedTest by getting {
            // Story 8.7 (AC-6): the SAME shared editor parity smoke on the Fold7.
            kotlin.srcDir("src/parityTest/kotlin")
            dependencies {
                implementation(libs.androidx.test.runner)
                implementation(libs.androidx.test.ext.junit)
                implementation(libs.junit)
                // Story 8.7: Compose UI-test harness for the shared parity smoke.
                implementation(libs.compose.ui.test.junit4)
                // Story 8.7 (2026-12-04): force current espresso - the transitive 3.5.0 calls
                // InputManager.getInstance() by reflection, which Android 17 removed.
                implementation(libs.androidx.test.espresso.core)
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
        versionCode = appVersionCode
        versionName = appVersionName
        // Story 4.2: required for connectedDebugAndroidTest to run instrumented tests.
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    sourceSets["main"].manifest.srcFile("src/androidMain/AndroidManifest.xml")

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    signingConfigs {
        if (keystorePropertiesFile.exists()) {
            create("release") {
                storeFile = rootProject.file(keystoreProperties["storeFile"] as String)
                storePassword = keystoreProperties["storePassword"] as String
                keyAlias = keystoreProperties["keyAlias"] as String
                keyPassword = keystoreProperties["keyPassword"] as String
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (keystorePropertiesFile.exists()) {
                // Signed with the self-signed release key so the APK sideloads onto the Fold7
                // and future releases install over it (same signature required by Android).
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

// Story 8.7: the Android Compose UI-test manifest activity host for the shared parity smoke.
dependencies {
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

compose.desktop {
    application {
        mainClass = "com.ocbpautomixer.app.MainKt"
        nativeDistributions {
            // GitHub-Release packaging of the Windows app: a self-contained jpackage app
            // image (bundles its own JRE — recipients need no Java installed). No installer
            // format is configured: :composeApp:createDistributable emits the app image and
            // make-release.bat zips it as the release artifact.
            packageName = "OCBPAutoMixer"
            packageVersion = appVersionName

            // jpackage's default module trim omits java.sql, so the packaged app could not
            // load SQLDelight's SQLite JDBC driver (finding documented in
            // _bmad-output/planning-artifacts/sprint-change-proposal-2026-09-09.md). CMP's
            // recommended-module set remains active around this, so this is additive.
            modules("java.sql")
        }
    }
}