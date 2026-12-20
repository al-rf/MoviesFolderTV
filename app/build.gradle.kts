import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) {
        file.inputStream().use { load(it) }
    }
}

val tmdbApiKey: String = (
    System.getenv("TMDB_API_KEY")
        ?: localProps.getProperty("tmdb.apiKey")
        ?: ""
).trim()

val escapedTmdbKey: String = tmdbApiKey
    .replace("\\", "\\\\")
    .replace("\"", "\\\"")

android {
    namespace = "com.example.moviesfoldertv"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.example.moviesfoldertv"
        minSdk = 23
        targetSdk = 32
        versionCode = 26
        versionName = "3.4.1"
        buildConfigField("String", "TMDB_API_KEY", "\"$escapedTmdbKey\"")
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}
