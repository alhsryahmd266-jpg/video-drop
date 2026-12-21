plugins {
    id("com.android.application")
    kotlin("android")
}

android {
    namespace = "app.videodrop"
    compileSdk = 34

    defaultConfig {
        applicationId = "app.videodrop"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }
    buildTypes {
        getByName("debug") { isMinifyEnabled = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("org.json:json:20240303")
}
