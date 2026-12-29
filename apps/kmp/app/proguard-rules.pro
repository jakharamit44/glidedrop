# GlideDrop ProGuard / R8 keep rules
-repackageclasses ''
-allowaccessmodification

# Entry points & Android components
-keep public class io.github.jakharamit44.glidedrop.MainActivity { *; }
-keep public class io.github.jakharamit44.glidedrop.GlideDropService { *; }
-keep class io.github.jakharamit44.glidedrop.GlideDropViewModel { *; }

# Native Rust JNI bridge (symbol names & descriptors must match crates/glidedrop-jni)
-keep class io.github.jakharamit44.glidedrop.NativeCoreBridge { *; }
-keep interface io.github.jakharamit44.glidedrop.NativeCoreBridge$NativeEventCallback { *; }
-keep class * implements io.github.jakharamit44.glidedrop.NativeCoreBridge$NativeEventCallback {
    public void onEvent(java.lang.String);
}
-keep interface io.github.jakharamit44.glidedrop.NativeCoreBridge$NativeChunkSink { *; }
-keep class * implements io.github.jakharamit44.glidedrop.NativeCoreBridge$NativeChunkSink {
    public boolean onOpen(int, java.lang.String, long);
    public boolean onChunk(int, byte[]);
    public java.lang.String onCommit(int);
    public void onAbort(int);
}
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

# Strip verbose, debug, and info logs in release while preserving w/e diagnostics
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}

-keepattributes SourceFile,LineNumberTable
