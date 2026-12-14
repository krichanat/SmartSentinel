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
        // Google Home APIs SDK: not on Google Maven, downloaded by tools/get-home-sdk.sh.
        maven(url = rootDir.resolve("third_party/home-sdk")) {
            content { includeModule("com.google.android.gms", "play-services-home"); includeModule("com.google.android.gms", "play-services-home-types") }
        }
        google()
        mavenCentral()
    }
}
rootProject.name = "SmartSentinel"
include(":app")
include(":baselineprofile")
