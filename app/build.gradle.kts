import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

// Last.fm keys come from environment variables (GitHub Actions secrets) or local.properties,
// so they never have to be committed to the repository.
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun secret(name: String): String =
    (System.getenv(name)?.takeIf { it.isNotBlank() } ?: localProps.getProperty(name) ?: "")
        .trim().replace("\"", "")

android {
    namespace = "com.linkedplayer.app"
    // 37.1: Compose 1.13 needs the Android 17 minor SDK to compile against (runtime is still targetSdk).
    compileSdk { version = release(37) { minorApiLevel = 1 } }

    defaultConfig {
        applicationId = "com.linkedplayer.app"
        minSdk = 26
        targetSdk = 35
        // The build number from GitHub Actions, so every release installs over the last one
        // without anyone having to remember to raise it. versionName is only a stand-in:
        // each build puts the next release's number in (tools/release/next-version.sh).
        versionCode = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
        versionName = "0.0.0"

        buildConfigField("String", "LASTFM_API_KEY", "\"${secret("LASTFM_API_KEY")}\"")
        buildConfigField("String", "LASTFM_API_SECRET", "\"${secret("LASTFM_API_SECRET")}\"")
    }

    // A fixed debug key, so each new APK installs as an update over the previous one.
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            // Shrink: strip unused code, icons and resources so the APK is a few MB instead of ~19.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Same key as debug builds, so either kind installs as an update over the other.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // Android classes used only in passing (e.g. Uri getters) return defaults in unit tests.
    testOptions {
        unitTests.isReturnDefaultValues = true
        // PhoneTour opens the real app and takes pictures of it (tools/dev/phone-tour.py); not part of the tests.
        val tour = providers.gradleProperty("tour").orNull
        unitTests.isIncludeAndroidResources = tour != null
        unitTests.all { test ->
            if (tour == null) test.exclude("**/PhoneTour*")
            else {
                test.filter.includeTestsMatching("*PhoneTour" + if (tour == "all") "*" else tour)
                test.setForkEvery(1) // each tour is a phone of its own
                test.maxParallelForks = 3
                test.maxHeapSize = "2g"
                test.testLogging.showStandardStreams = true
                test.testLogging.exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
                // Android itself (200 MB, the first time), from Google's copy of Maven Central.
                test.systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2")
                System.getProperties().filterKeys { "$it".startsWith("tour.") }.forEach { (k, v) -> test.systemProperty("$k", v) }
            }
        }
    }

    // Lint runs in CI as a report (see the "lint" job); it never stops a build.
    lint { abortOnError = false; checkReleaseBuilds = false }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(project(":shared"))
    // Unit tests of the pure logic, run by CI before every build.
    testImplementation(libs.junit)
    testImplementation(libs.org.json)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.espresso.core)
    testImplementation(libs.media3.test.utils.robolectric)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.icons.extended)

    implementation(libs.core.ktx)
    implementation(libs.activity.compose)

    implementation(libs.palette)
    implementation(libs.jaudiotagger)
    implementation(libs.reorderable)
    implementation(libs.haze)
    implementation(libs.haze.blur)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    implementation(libs.media3.datasource)
    implementation(libs.media3.database)
    implementation(libs.guava)
    // Library data (links, playlists, favorites) in a small database
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    // Talking to the watch
    implementation(libs.play.services.wearable)
    // Chrome tab for signing in to Last.fm
    implementation(libs.browser)
}
