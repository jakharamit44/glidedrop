# GlideDrop ProGuard / R8 keep rules
-repackageclasses ''
-allowaccessmodification

# Entry points & Android components
-keep public class io.github.jakharamit44.glidedrop.MainActivity { *; }
-keep public class io.github.jakharamit44.glidedrop.GlideDropService { *; }
-keep class io.github.jakharamit44.glidedrop.GlideDropViewModel { *; }

# Native Rust JNI bridge (symbol names & descriptors must match crates/glidedrop-jni)
-keep class io.github.jakharamit44.glidedrop.NativeCoreBridge { *; }
-keepclasseswithmembernames,includedescriptorclasses class io.github.jakharamit44.glidedrop.** {
    native <methods>;
}

# Kotlin Coroutines MainDispatcherFactory ServiceLoader
-keepnames class kotlinx.coroutines.android.AndroidDispatcherFactory
-keepnames class kotlinx.coroutines.test.internal.TestMainDispatcherFactory
-keepclassmembers class kotlinx.coroutines.** {
    volatile <fields>;
}

# Compose Runtime / UI safety under R8 full mode
-keepclassmembers class androidx.compose.runtime.** {
    <init>(...);
}
-keepclassmembers class * extends androidx.compose.runtime.State { *; }

# Strip verbose & debug logs in release while preserving i/w/e diagnostics
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}

-keepattributes SourceFile,LineNumberTable
