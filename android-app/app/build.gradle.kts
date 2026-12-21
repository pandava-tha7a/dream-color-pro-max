plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.dreamcolor.swipe"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.dreamcolor.swipe"
        minSdk = 29
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }
}
