plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.lowbyte.aikit.sample"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.lowbyte.aikit.sample"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
    }
    // The Whisper model as an on-demand Play asset pack (only in app bundles, not in plain APKs).
    assetPacks += listOf(":whisper_base")
}

// Puts the model file into the asset pack before building.
tasks.named("preBuild") { dependsOn(":whisper_base:fetchWhisperModel") }

dependencies {
    implementation(project(":ai-kit-play"))

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.ui)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
