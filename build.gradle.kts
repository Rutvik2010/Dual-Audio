// Top-level build file: declares plugins used by modules, without applying them here.

buildscript {
    repositories {
        google()
        mavenCentral()
    }
    dependencies {
        // AGP 9 has Kotlin built in (version 2.2.10). This line upgrades that built-in Kotlin
        // so it matches the Compose compiler plugin below. KEEP THIS IN SYNC with "kotlin" in
        // gradle/libs.versions.toml.
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.20")
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
}
