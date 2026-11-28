// Pure Kotlin shared by the Android app, the watch and the iPhone app: linked shuffle, names and
// counts, the play rule, and the server sync format and merge. Built for the JVM (Android uses that)
// and for iOS, where it becomes the LinkedCore framework the Swift app links.
// iOS targets only build on a Mac (the CI's ios job); on Linux Gradle skips them.
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvmToolchain(17)
    jvm()
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "LinkedCore"
            isStatic = true
        }
    }
    sourceSets {
        commonMain.dependencies {
            api(libs.kotlinx.serialization.json)
        }
        jvmTest.dependencies {
            implementation(libs.junit)
        }
    }
}
