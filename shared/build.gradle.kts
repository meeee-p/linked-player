// The phone app's Android-only shared code: the phone↔watch protocol (its other side, the watch app, was
// deleted in 3.0.7) and the file-or-stream data source. Brings in :core.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.linkedplayer.shared"
    // 37.1: Compose 1.13 needs the Android 17 minor SDK to compile against (runtime is still targetSdk).
    compileSdk { version = release(37) { minorApiLevel = 1 } }

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions { unitTests.isReturnDefaultValues = true }
    lint { abortOnError = false }
}

dependencies {
    api(libs.media3.common)
    api(libs.media3.datasource)
    // The pure shared code (shuffle, names, sync format), also built for iOS.
    api(project(":core"))
    testImplementation(libs.junit)
}
