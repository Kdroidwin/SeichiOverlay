plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.example.seichi"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.example.seichi"
        minSdk = 28
        targetSdk = 34
        versionCode = 14
        versionName = "3.1"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
