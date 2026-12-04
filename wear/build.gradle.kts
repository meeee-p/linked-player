plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.linkedplayer.app.wear"
    // 37.1: Compose 1.13 needs the Android 17 minor SDK to compile against (runtime is still targetSdk).
    compileSdk { version = release(37) { minorApiLevel = 1 } }

    defaultConfig {
        // Same app id and signing key as the phone app: Wear OS only lets the two talk if they match.
        applicationId = "com.linkedplayer.app"
        minSdk = 30
        targetSdk = 35
        // The GitHub Actions build number (see app/build.gradle.kts); versionName is set by hand.
        versionCode = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
        versionName = "2.4"
    }

    signingConfigs {
        getByName("debug") {
            storeFile = file("../app/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // Android classes used only in passing (e.g. Uri getters) return defaults in unit tests.
    testOptions { unitTests.isReturnDefaultValues = true }

    // Lint runs in CI as a report (see the "lint" job); it never stops a build.
    lint { abortOnError = false; checkReleaseBuilds = false }

    buildFeatures { compose = true }
}

dependencies {
    implementation(project(":shared"))
    // Unit tests of the pure logic, run by CI before every build.
    testImplementation(libs.junit)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.icons.extended)
    implementation(libs.wear.compose.material)
    implementation(libs.wear.compose.foundation)
    implementation(libs.wear.compose.navigation)
    implementation(libs.activity.compose)
    implementation(libs.core.ktx)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.play.services.wearable)
    implementation(libs.coroutines.play.services)
    // Playing music copied to the watch
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    implementation(libs.media3.datasource)
    implementation(libs.media3.database)
    // Overnight sync while charging
    implementation(libs.work.runtime)
    // The Tile and the watch-face shortcut
    implementation(libs.wear.tiles)
    implementation(libs.protolayout)
    implementation(libs.protolayout.material)
    implementation(libs.complications.data.source)
}
