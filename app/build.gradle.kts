plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.moviesfoldertv"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.example.moviesfoldertv"
        minSdk = 23
        targetSdk = 32
        versionCode = 15
        versionName = "2.4"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}
