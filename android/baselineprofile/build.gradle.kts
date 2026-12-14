// Generates the app's Baseline Profile and measures jank, on a real phone connected over adb:
//   ./gradlew :app:generateBaselineProfile          (writes app/src/release/generated/baselineProfiles)
//   ./gradlew :baselineprofile:connectedBenchmarkReleaseAndroidTest   (frame timings, see HomeScrollBenchmark)
plugins {
    id("com.android.test")
    id("androidx.baselineprofile")
}

android {
    namespace = "com.smartsentinel.baselineprofile"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    defaultConfig {
        minSdk = 33
        targetSdk = 36
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    targetProjectPath = ":app"
}

baselineProfile {
    useConnectedDevices = true
}

dependencies {
    implementation("androidx.test.ext:junit:1.3.0")
    implementation("androidx.test.uiautomator:uiautomator:2.4.1")
    implementation("androidx.benchmark:benchmark-macro-junit4:1.5.0")
}
