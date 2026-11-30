// Top-level build file. Modules: :ai-kit (the SDK), :ai-kit-play (Play Asset Delivery add-on),
// :sample (a test app) and :whisper_base (the model as a Play asset pack).
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.android.asset.pack) apply false
}
