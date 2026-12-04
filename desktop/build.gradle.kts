// The Windows app: Kotlin + Compose for Desktop, playing through libmpv (bundled as libmpv-2.dll,
// fetched by CI into resources/windows before packaging). Uses :core for linked shuffle, the server
// sync format and merge, the shared Last.fm history format and the stats engine.
import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import java.util.Properties

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.compose.multiplatform)
}

kotlin { jvmToolchain(17) }

// The version shown in About; MSI versions must be numbers (major.minor.build).
val appVersion = "1.8"
val buildNumber = System.getenv("GITHUB_RUN_NUMBER") ?: "0"

// Last.fm keys come from the GitHub secrets (or local.properties), never from the repository.
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun secret(name: String): String =
    (System.getenv(name)?.takeIf { it.isNotBlank() } ?: localProps.getProperty(name) ?: "").trim().replace("\"", "")

val generatedDir = layout.buildDirectory.dir("generated/buildinfo")
val buildInfo by tasks.registering {
    val out = generatedDir
    val key = secret("LASTFM_API_KEY")
    val sec = secret("LASTFM_API_SECRET")
    inputs.property("v", "$appVersion|$buildNumber|${key.hashCode()}|${sec.hashCode()}")
    outputs.dir(out)
    doLast {
        val f = out.get().file("com/linkedplayer/desktop/BuildInfo.kt").asFile
        f.parentFile.mkdirs()
        f.writeText(
            "package com.linkedplayer.desktop\n\n" +
                "object BuildInfo {\n" +
                "    const val VERSION = \"$appVersion\"\n" +
                "    const val BUILD = \"$buildNumber\"\n" +
                "    const val LASTFM_API_KEY = \"$key\"\n" +
                "    const val LASTFM_API_SECRET = \"$sec\"\n" +
                "}\n"
        )
    }
}
kotlin.sourceSets.named("main") { kotlin.srcDir(buildInfo) }

dependencies {
    implementation(project(":core"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(libs.compose.desktop.icons)
    implementation(libs.coroutines.swing)
    implementation(libs.jna)
    implementation(libs.jna.platform)
    implementation(libs.jaudiotagger)
    implementation(libs.reorderable)
    testImplementation(libs.junit)
}

compose.desktop {
    application {
        mainClass = "com.linkedplayer.desktop.MainKt"
        jvmArgs += listOf("-Dfile.encoding=UTF-8", "-Dsun.java2d.d3d=true")
        nativeDistributions {
            targetFormats(TargetFormat.Msi)
            packageName = "Linked Player"
            packageVersion = "$appVersion.$buildNumber"
            description = "Music player that keeps linked songs together"
            vendor = "Linked Player"
            // Every module, so nothing the libraries need at run time is missing (untested on a PC).
            includeAllModules = true
            // libmpv-2.dll lands in resources/windows (CI downloads it; it's too big to commit).
            appResourcesRootDir.set(project.layout.projectDirectory.dir("resources"))
            windows {
                menu = true
                menuGroup = "Linked Player"
                shortcut = true
                dirChooser = true
                perUserInstall = true
                // Keep this id: it's what lets a new installer replace the old version.
                upgradeUuid = "6f0d9a52-6c3e-4e4f-9f6e-1c2b9a7d4e31"
                iconFile.set(project.layout.projectDirectory.file("icon.ico"))
            }
        }
    }
}
