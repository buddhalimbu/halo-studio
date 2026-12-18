pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

@Suppress("UnstableApiUsage")
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io") // RootEncoder
    }
}

rootProject.name = "HaloStudio"
include(":app", ":core", ":compositor", ":capture", ":audio", ":streaming", ":airplay")
