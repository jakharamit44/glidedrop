plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.compose.compiler)
}

android {
    val appVersionName: String = run {
        val vf = rootProject.file("../../VERSION")
        if (vf.exists()) vf.readText().trim() else "1.0.0"
    }
    val versionParts = appVersionName.split(".").map { it.toIntOrNull() ?: 0 }
    val versionMajor = versionParts.getOrElse(0) { 1 }
    val versionMinor = versionParts.getOrElse(1) { 0 }
    val versionPatch = versionParts.getOrElse(2) { 0 }
    require(versionMinor in 0..99 && versionPatch in 0..99) {
        "Invalid semantic version for versionCode encoding: $appVersionName (minor/patch must be 0..99)"
    }
    val appVersionCode = (versionMajor * 10_000) + (versionMinor * 100) + versionPatch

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
    val allowDebugSignRelease = providers.gradleProperty("glidedropDebugSignRelease")
        .orNull
        ?.toBooleanStrictOrNull() == true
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
            } else if (allowDebugSignRelease) {
                signingConfig = signingConfigs.getByName("debug")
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
