import java.util.Properties

// Build file for the app module.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    // No "kotlin-android" plugin: AGP 9+ compiles Kotlin by itself ("built-in Kotlin").
}

// Made by tools/create-signing-key.ps1. Without it, release builds are simply left unsigned.
val signingDir = File(System.getProperty("user.home"), "DualAudio-signing")
val signingSettings = File(signingDir, "keystore.properties")

android {
    namespace = "app.dualaudio"
    compileSdk = 37
    ndkVersion = "27.0.12077973"

    defaultConfig {
        applicationId = "app.dualaudio"
        minSdk = 29     // Android 10: needed later for capturing other apps' audio
        targetSdk = 35
        versionCode = 4
        versionName = "1.2.0"
    }

    signingConfigs {
        if (signingSettings.exists()) {
            create("release") {
                val settings = Properties().apply { signingSettings.inputStream().use { load(it) } }
                storeFile = File(signingDir, "dualaudio-release.jks")
                storePassword = settings.getProperty("password")
                keyAlias = "dualaudio"
                keyPassword = storePassword
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = false // shrinking comes in Phase 7
        }
    }

    compileOptions {
        // Kotlin automatically uses the same Java target (built-in Kotlin behaviour).
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.zxing.core)
    testImplementation(libs.junit)
}
