# Refermate Android Attribution SDK (Kotlin / Gradle)

Pure Kotlin attribution SDK split into a zero-Android-dependency `:core` JVM module and a thin `:android` AAR wrapper.

## Modules

- **`:core`** — Pure Kotlin/JVM parser, RFC 8259 flat JSON codec (no `org.json`), `Mutex`-serialized `RefermateAttributionClient`, revision-safe `syncClickId`, and bundled cross-language `contract-vectors.json` test suite.
- **`:android`** — Thin Android AAR (`minSdk 23`) wrapping `context.noBackupFilesDir` atomic file storage (immune to Auto Backup / D2D with zero manifest merge conflicts), `PackageInfo.firstInstallTime` reinstall detection, and `PlayInstallReferrerBridge` (`com.android.installreferrer:installreferrer`).

## Installation (Gradle via JitPack)

Add JitPack to your `settings.gradle.kts`:

```kotlin
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io")
    }
}
```

Then add the Android SDK dependency to your app's `build.gradle.kts`:

```kotlin
dependencies {
    implementation("com.github.refermate-dev.refermate-android-sdk:attribution-android:0.3.0")
}
```

For pure JVM / KMP tests without Android dependencies, you can depend on `attribution-core` directly:

```kotlin
dependencies {
    implementation("com.github.refermate-dev.refermate-android-sdk:attribution-core:0.3.0")
}
```

## Quick Start

```kotlin
import com.refermate.attribution.android.RefermateAndroidAttribution

val refermate = RefermateAndroidAttribution.create(applicationContext)

// 1. On cold start / first launch:
lifecycleScope.launch {
    intent?.dataString?.let { refermate.captureUrl(it) }
    refermate.capturePlayInstallReferrer()
    refermate.syncClickId { ctx ->
        yourApi.confirmInstall(
            clickId = ctx.clickId,
            platform = ctx.platform,
            matchConfidence = ctx.matchConfidence?.wireValue ?: "deterministic",
        )
    }
}
```

## Verification

```bash
./gradlew :core:test
```
