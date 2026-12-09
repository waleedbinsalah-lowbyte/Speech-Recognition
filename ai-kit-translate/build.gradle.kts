// Optional add-on to :ai-kit: translates captions on the phone with Google ML Kit. Kept apart so
// apps that only transcribe don't pull in ML Kit and Google Play services.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.lowbyte.aikit.translate"
    compileSdk {
        version = release(37)
    }
    defaultConfig {
        minSdk = 26
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    api(project(":ai-kit"))
    implementation(libs.mlkit.translate)
    implementation(libs.kotlinx.coroutines.android)
}
