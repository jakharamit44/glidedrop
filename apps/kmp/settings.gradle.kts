pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("androidx.*")
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("org\\.jetbrains.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google {
            content {
                includeGroupByRegex("androidx.*")
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("org\\.jetbrains.*")
            }
        }
        mavenCentral()
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "GlideDrop"
include(":app")
include(":shared")

val privateCoreJvmDir = file("../../core/jvm")
val usePrebuiltCore =
    providers.environmentVariable("GLIDEDROP_USE_PREBUILT_CORE").orNull == "1" ||
        providers.gradleProperty("glidedropUsePrebuiltCore").orNull?.toBooleanStrictOrNull() == true
if (!usePrebuiltCore && privateCoreJvmDir.isDirectory) {
    include(":core-jvm")
    project(":core-jvm").projectDir = privateCoreJvmDir
}
