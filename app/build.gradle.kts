plugins {
    id("com.android.application") version "8.8.2"
    id("org.jetbrains.kotlin.android") version "2.1.20"
}
android {
    namespace = "dev.inkrelay"
    compileSdk = 35
    defaultConfig {
        applicationId = "dev.inkrelay"
        minSdk = 28
        targetSdk = 35
        versionCode = 1
        versionName = "0.1"
    }
}
