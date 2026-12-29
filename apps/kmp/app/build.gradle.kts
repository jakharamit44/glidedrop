plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.compose.compiler)
}

val versionFile = rootProject.file("../../VERSION")
require(versionFile.isFile) { "VERSION file not found: ${versionFile.path}" }
val appVersionName = versionFile.readText().trim()
val versionMatch = Regex("""(0|[1-9]\d{0,5})\.(0|[1-9]\d?)\.(0|[1-9]\d?)""").matchEntire(appVersionName)
    ?: throw GradleException("VERSION must match MAJOR.MINOR.PATCH (minor/patch 0..99): $appVersionName")
val versionMajor = versionMatch.groupValues[1].toInt()
val versionMinor = versionMatch.groupValues[2].toInt()
val versionPatch = versionMatch.groupValues[3].toInt()
require(versionMajor <= 209_999) {
    "VERSION major must be at most 209999 for Android versionCode encoding: $appVersionName"
}
val appVersionCode = (versionMajor * 10_000) + (versionMinor * 100) + versionPatch

android {
    namespace = "io.github.jakharamit44.glidedrop"
    compileSdk = 37
    defaultConfig {
        applicationId = "io.github.jakharamit44.glidedrop"
        minSdk = 30
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersionName
        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86_64")
        }
    }

    val releaseKeystorePath = providers.environmentVariable("GLIDEDROP_KEYSTORE_PATH").orNull?.trim()?.takeIf { it.isNotEmpty() }
    val releaseStorePassword = providers.environmentVariable("GLIDEDROP_KEYSTORE_PASSWORD").orNull
    val releaseKeyAlias = providers.environmentVariable("GLIDEDROP_KEY_ALIAS").orNull?.trim()?.takeIf { it.isNotEmpty() }
    val releaseKeyPassword = providers.environmentVariable("GLIDEDROP_KEY_PASSWORD").orNull?.takeIf { it.isNotEmpty() } ?: releaseStorePassword

    val hasReleaseSigning = releaseKeystorePath != null &&
        file(releaseKeystorePath).isFile &&
        !releaseStorePassword.isNullOrEmpty() &&
        releaseKeyAlias != null &&
        !releaseKeyPassword.isNullOrEmpty()

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(releaseKeystorePath)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
      compose = true
      aidl = false
      buildConfig = false
      shaders = false
    }

    packaging {
      dex {
        // Benchmarked on assembleRelease: true = 3.09 MB APK (compressed DEX) vs false = 4.52 MB APK
        useLegacyPackaging = true
      }
      resources {
        excludes += listOf(
            "/META-INF/{AL2.0,LGPL2.1}",
            "/META-INF/native/**",
            "/META-INF/androidx/**",
            "/META-INF/*.version",
            "/META-INF/LICENSE*",
            "/META-INF/NOTICE*",
            "DebugProbesKt.bin",
            "kotlin/*.kotlin_builtins",
            "kotlin/**/*.kotlin_builtins",
            "kotlin-tooling-metadata.json"
        )
      }
    }

    sourceSets.named("main") {
        jniLibs.srcDirs(rootProject.file("../../packages/glidedrop-core/jni/android"))
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
  implementation(project(":shared"))

  val composeBom = platform(libs.androidx.compose.bom)
  implementation(composeBom)

  // Core Android dependencies
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.activity.compose)

  // Compose
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.material3)

  // Local tests: jUnit, coroutines
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
}
