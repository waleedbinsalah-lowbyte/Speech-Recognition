// Optional add-on to :ai-kit: gets Whisper models through Google Play Asset Delivery,
// falling back to AiKit's own HTTP download when the app was not installed from Play.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.lowbyte.aikit.play"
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
    api(libs.play.asset.delivery.ktx)
    implementation(libs.kotlinx.coroutines.android)
}
