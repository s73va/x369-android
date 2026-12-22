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
        // The Zcash library's releases since the NU8 network upgrade are only published here.
        // The versions are pinned to one upload, and their checksums are verified.
        maven("https://central.sonatype.com/repository/maven-snapshots/") {
            mavenContent { snapshotsOnly() }
            content { includeGroup("com.zodl.android") }
        }
    }
}

rootProject.name = "bitchat-android"
include(":app")
include(":wear")
// Using published Arti AAR; local module not included
