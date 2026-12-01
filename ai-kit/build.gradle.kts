plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.lowbyte.aikit"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")

        ndk {
            // Real phones are arm64. x86_64 is only for the emulator.
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
        externalNativeBuild {
            cmake {
                arguments += listOf("-DANDROID_STL=c++_shared")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildTypes {
        // Whisper is very slow without optimisation, so native code is always built optimised,
        // also in debug builds.
        debug {
            externalNativeBuild {
                cmake {
                    arguments += listOf("-DCMAKE_BUILD_TYPE=Release")
                }
            }
        }
    }

    packaging {
        // whisper.cpp also builds a Parakeet model library, and ggml builds more CPU variants
        // than AiKit loads (see src/main/cpp/CMakeLists.txt). Ship only what is used.
        jniLibs.excludes += listOf(
            "**/libparakeet.so",
            "**/libggml-cpu-android_armv8.2_1.so",
            "**/libggml-cpu-android_armv9.*.so",
        )
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.work.runtime.ktx)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.work.testing)
}
