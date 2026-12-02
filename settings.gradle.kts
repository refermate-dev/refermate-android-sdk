pluginManagement {
    repositories {
        gradlePluginPortal()
        google()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "refermate-android-sdk"

include(":core")

// Include the thin :android AAR module when an Android SDK is configured locally or via CI.
val hasAndroidSdk = System.getenv("ANDROID_HOME")?.isNotBlank() == true ||
    System.getenv("ANDROID_SDK_ROOT")?.isNotBlank() == true ||
    file("local.properties").takeIf { it.exists() }?.readText()?.contains("sdk.dir=") == true

if (hasAndroidSdk) {
    include(":android")
}
