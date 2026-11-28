// Build file for the app module.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    // No "kotlin-android" plugin: AGP 9+ compiles Kotlin by itself ("built-in Kotlin").
}

android {
    namespace = "app.dualaudio"
    compileSdk = 37
    ndkVersion = "27.0.12077973"

    defaultConfig {
        applicationId = "app.dualaudio"
        minSdk = 29     // Android 10: needed later for capturing other apps' audio
        targetSdk = 35
        versionCode = 2
        versionName = "1.0.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false // signing + shrinking come in Phase 7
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
    testImplementation(libs.junit)
}
