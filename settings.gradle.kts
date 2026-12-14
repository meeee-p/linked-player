pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "LinkedPlayer"
include(":app")
include(":shared")
include(":core")
// No longer built (Dec 2026): the Wear OS app (wear/) and the Kotlin Windows app (desktop/), replaced
// by the Rust Windows app (desktop-rs/). Their code stays in the repo; add them back here to build them.
// include(":wear")
// include(":desktop")
