# GlideDrop Desktop (Windows x64) ProGuard Rules
-dontoptimize
-allowaccessmodification
-repackageclasses 'o'
-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod,Exceptions

# Entrypoint, JNI bridge, and package-version anchor
-keep public class io.github.jakharamit44.glidedrop.MainKt {
    public static void main(java.lang.String[]);
}
-keep class io.github.jakharamit44.glidedrop.DesktopGlideDropNode { *; }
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

# Keep all native JNI methods across app and Skiko/Skia
-keepclassmembers class * {
    native <methods>;
}

# Keep Skiko / Skia JNI callback targets intact (kotlin::onLoad looks up kotlin/jvm/functions/Function0.invoke)
-keep class org.jetbrains.skiko.** { *; }
-keep class org.jetbrains.skia.** { *; }
-keep interface kotlin.jvm.functions.Function0 { *; }

# Keep ServiceLoader providers & Coroutines internals
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-keep class * implements kotlinx.coroutines.internal.MainDispatcherFactory { *; }
-keep class * implements kotlinx.coroutines.CoroutineExceptionHandler { *; }

# Atomic*FieldUpdater volatile fields (Coroutines, Kotlin stdlib, AtomicFU, Compose)
-keepclassmembers class kotlinx.coroutines.** {
    volatile <fields>;
}
-keepclassmembers class kotlin.coroutines.SafeContinuation {
    volatile <fields>;
}
-keepclassmembers class kotlinx.atomicfu.** {
    volatile <fields>;
}
-keepclassmembers class androidx.compose.** {
    volatile <fields>;
}
-keepclassmembers class kotlinx.coroutines.flow.ReadonlySharedFlow {
    kotlinx.coroutines.Job job;
}
-keepclassmembers class kotlinx.coroutines.flow.ReadonlyStateFlow {
    kotlinx.coroutines.Job job;
}

# AndroidX / Compose annotations
-keep,allowobfuscation @interface androidx.annotation.Keep
-keep @androidx.annotation.Keep class * { *; }
-keepclasseswithmembers class * {
    @androidx.annotation.Keep <methods>;
    @androidx.annotation.Keep <fields>;
    @androidx.annotation.Keep <init>(...);
}
-keepclassmembers,allowobfuscation class * {
    @androidx.annotation.DoNotInline <methods>;
}

# Kotlinx Serialization
-keepclassmembers class **$$serializer {
    private ** descriptor;
}
-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1> {
    static <1>$* Companion;
}

# Expected optional / platform-guarded references
-dontwarn android.annotation.SuppressLint
-dontwarn java.lang.instrument.**
-dontwarn sun.misc.Signal*
-dontwarn org.codehaus.mojo.animal_sniffer.IgnoreJRERequirement
-dontwarn com.jetbrains.**
-dontwarn sun.awt.**
-dontwarn sun.font.**
-dontwarn sun.java2d.**
-dontwarn java.awt.**
-dontwarn org.jetbrains.skiko.**
-dontwarn kotlinx.serialization.**
-dontwarn kotlin.**
-dontnote **
