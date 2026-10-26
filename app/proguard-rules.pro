# ---------------------------------------------------------------------------
# Dialync release keep rules.
# Conservative by design: this app's networking, JSON and crypto paths all use
# reflection somewhere, so anything reachable only by reflection is kept.
# ---------------------------------------------------------------------------

# --- Strip logging from the release build -------------------------------------
# android.util.Log calls have no side effects we rely on, so R8 removes the call
# and the string/expression building that fed it. Needs the -optimize default
# ProGuard file (configured in build.gradle.kts) to take effect.
-assumenosideeffects class android.util.Log {
    public static *** v(...);
    public static *** d(...);
    public static *** i(...);
    public static *** w(...);
    public static *** e(...);
    public static *** wtf(...);
    public static *** println(...);
    public static boolean isLoggable(...);
    public static *** getStackTraceString(...);
}

# --- OkHttp / Okio -----------------------------------------------------------
# OkHttp reflectively probes for optional platform classes (Conscrypt, BouncyCastle,
# OpenJSSE, Android's internal TLS) and ships JVM-only classes Android never loads.
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn okio.**
-keepnames class okhttp3.internal.publicsuffix.PublicSuffixDatabase
-keepclassmembers class okhttp3.internal.publicsuffix.PublicSuffixDatabase {
    private static final java.lang.String PUBLIC_SUFFIX_RESOURCE;
}
# Publicsuffix list is loaded as a resource next to that class.
-adaptresourcefilenames okhttp3/internal/publicsuffix/*

# --- org.json (JSON parsing is hand-written against the platform classes) -----
# org.json is part of the Android framework, nothing to keep, but keep our own
# payload/response model classes and their members intact: they are small, and
# renaming them buys nothing while a mistake here silently breaks parsing.
-keep class com.example.calltrackerpoc.CallEntry { *; }
-keep class com.example.calltrackerpoc.ApiClient$PendingRecording { *; }
-keepclassmembers class com.example.calltrackerpoc.** {
    <init>(...);
}

# --- Gson / Moshi (not currently depended on; rules kept harmless by -dontwarn) ---
# If a JSON library is added later these are the rules it needs; they are inert
# while the classes are absent.
-keepattributes Signature, InnerClasses, EnclosingMethod
-keepattributes RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations
-keepattributes AnnotationDefault
-keepclassmembers,allowobfuscation class * {
    @com.google.gson.annotations.SerializedName <fields>;
}
-dontwarn com.google.gson.**
-dontwarn com.squareup.moshi.**

# --- EncryptedSharedPreferences / Tink ---------------------------------------
# Tink finds its key managers and proto classes by reflection on registration.
-keep class com.google.crypto.tink.** { *; }
-keepclassmembers class * extends com.google.crypto.tink.shaded.protobuf.GeneratedMessageLite {
    <fields>;
}
-keep class androidx.security.crypto.** { *; }
-dontwarn com.google.crypto.tink.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**

# --- WorkManager -------------------------------------------------------------
# Workers are instantiated by class name via reflection; the two-arg constructor
# must survive. Keep ours explicitly as well as the framework contract.
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class com.example.calltrackerpoc.SyncWorker { *; }
-keep class * extends androidx.work.Worker
-keep class * extends androidx.work.InputMerger
-keep class androidx.work.impl.** { *; }

# --- Jetpack Compose ---------------------------------------------------------
# The Compose runtime and the tooling/preview inspection hooks use reflection.
-keep class androidx.compose.runtime.** { *; }
-keepclassmembers class androidx.compose.** {
    <init>(...);
}
-keep class androidx.compose.ui.tooling.** { *; }
-dontwarn androidx.compose.**

# --- Kotlin / coroutines -----------------------------------------------------
-keep class kotlin.Metadata { *; }
-keepclassmembers class kotlin.Metadata { public <methods>; }
-keepclassmembernames class kotlinx.coroutines.** { volatile <fields>; }
-keepclassmembers class kotlinx.coroutines.internal.MainDispatcherFactory { *; }
-keep class kotlinx.coroutines.android.AndroidDispatcherFactory { *; }
-dontwarn kotlinx.coroutines.**
-dontwarn kotlin.**

# --- Android entry points declared in the manifest ---------------------------
# AGP keeps these already; stated here so a manifest rename can't silently break.
-keep class com.example.calltrackerpoc.MainActivity
-keep class com.example.calltrackerpoc.SetupActivity

# Keep line numbers for readable crash reports, hide the original file name.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
