plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.personal.ytmrs"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.personal.ytmrs"
        minSdk = 26
        targetSdk = 35
        // Each CI build is newer than the last, so it installs over it.
        versionCode = System.getenv("GITHUB_RUN_NUMBER")?.toInt()?.plus(1) ?: 1
        versionName = "2.8"
    }
    val keystore = System.getenv("KEYSTORE_FILE")
    if (keystore != null) {
        signingConfigs.getByName("debug") {
            storeFile = file(keystore)
            storePassword = System.getenv("KEYSTORE_PASSWORD")
            keyAlias = "ytm"
            keyPassword = System.getenv("KEYSTORE_PASSWORD")
        }
    }
    // The app holds a Google session: no debugger gets to its data.
    buildTypes { getByName("debug") { isDebuggable = false } }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-session:1.5.1")
    implementation("androidx.media3:media3-datasource:1.5.1")
    implementation("androidx.media3:media3-database:1.5.1")
    implementation("io.coil-kt:coil-compose:2.7.0")
}
