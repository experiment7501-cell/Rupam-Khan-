# JARVIS AI Assistant — Pure Native R8 / ProGuard Rules

-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod

# AIDL Two-Way Inter-App Bridge (JARVIS Phone com.rupam.jarvis.phone)
-keep interface com.rupam.jarvis.bridge.** { *; }
-keep class com.rupam.jarvis.bridge.** { *; }
-keep class * implements android.os.IInterface { *; }
-keep class * implements android.os.Parcelable {
    public static final android.os.Parcelable$Creator *;
}

# Room, SQLCipher & Native Vault Models
-keep class androidx.room.** { *; }
-keep class net.sqlcipher.** { *; }
-keep class net.zetetic.** { *; }
-keep class com.jarvis.assistant.data.** { *; }
-keep class com.jarvis.assistant.autopilot.** { *; }
-keep class com.jarvis.assistant.bridge.** { *; }
-keep class com.jarvis.assistant.companion.** { *; }

# OkHttp & Okio
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# CameraX
-keep class androidx.camera.** { *; }
-keep class * implements androidx.camera.core.impl.CameraFactory$Provider { *; }
-keep class * implements androidx.camera.core.impl.CameraDeviceSurfaceManager$Provider { *; }
-keep class * implements androidx.camera.core.impl.UseCaseConfigFactory$Provider { *; }

# WorkManager
-keep class * extends androidx.work.Worker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class * extends androidx.work.CoroutineWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# Media3 ExoPlayer
-keep class androidx.media3.** { *; }

# Accessibility, Vision, Offline Speech & Foreground Services
-keep class com.jarvis.assistant.JarvisAccessibilityService { *; }
-keep class com.jarvis.assistant.JarvisVoiceService { *; }
-keep class com.jarvis.assistant.JarvisScreenShareService { *; }
-keep class com.jarvis.assistant.voice.JarvisLiveForegroundService { *; }
-keep class com.jarvis.assistant.vision.** { *; }
-keep class com.jarvis.assistant.speech.** { *; }
-keep class com.jarvis.assistant.calling.** { *; }
-keep class com.jarvis.assistant.diagnostics.** { *; }
-keep class com.jarvis.assistant.automation.** { *; }
-keep class com.jarvis.assistant.voice.** { *; }
-keep class com.jarvis.assistant.data.JarvisAutoBackupWorker { *; }

# Google libphonenumber & JDK reflection safety under R8 full mode
-keep class com.google.i18n.phonenumbers.** { *; }
-dontwarn com.google.i18n.phonenumbers.**
-dontwarn sun.misc.Unsafe
-dontwarn java.lang.invoke.**
-dontwarn org.codehaus.mojo.animal_sniffer.**
-dontwarn javax.naming.**
-dontwarn java.awt.**
