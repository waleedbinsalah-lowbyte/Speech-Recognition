pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "AiKit"
include(":ai-kit")
include(":whisper_base")      // Play Asset Delivery pack with the model (example for apps)
include(":ai-kit-play")      // optional add-on: get models from Play Asset Delivery
include(":ai-kit-translate") // optional add-on: translate captions on the phone (Google ML Kit)
