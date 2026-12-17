pluginManagement {
    repositories {
        // Maven Central rate-limits CI runners (HTTP 429) while resolving the build classpath, which fails the whole
        // build before anything compiles. Google's mirror of Maven Central serves the same artefacts from another host,
        // so it is asked first and Central stays as the fallback instead of being the only door.
        maven("https://maven-central.storage-download.googleapis.com/maven2/") { name = "CentralMirror" }
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        // Maven Central rate-limits CI runners (HTTP 429) while resolving the build classpath, which fails the whole
        // build before anything compiles. Google's mirror of Maven Central serves the same artefacts from another host,
        // so it is asked first and Central stays as the fallback instead of being the only door.
        maven("https://maven-central.storage-download.googleapis.com/maven2/") { name = "CentralMirror" }
        google()
        mavenCentral()
        maven("https://jitpack.io")
    }
}
rootProject.name = "VidGrab"
include(":app")
