# JARVIS AI Assistant — Pure Native R8 / ProGuard Rules

-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod

# Room, SQLCipher & Native Vault / V1-V5 Models
-keep class androidx.room.** { *; }
-keep class net.sqlcipher.** { *; }
-keep class net.zetetic.** { *; }
-keep class com.jarvis.assistant.data.** { *; }
-keep class com.jarvis.assistant.autoreply.** { *; }
-keep class com.jarvis.assistant.pcautomation.** { *; }
-keep class com.google.zxing.** { *; }
-dontwarn com.google.zxing.**
-keep class com.jarvis.assistant.hyperawareness.** { *; }
-keep class com.jarvis.assistant.reminders.** { *; }
-keep class com.jarvis.assistant.audio.** { *; }
-keep class com.jarvis.assistant.context.** { *; }
-keep class com.jarvis.assistant.macro.** { *; }
-keep class com.jarvis.assistant.privacy.** { *; }
-keep class com.google.mlkit.** { *; }
-dontwarn com.google.mlkit.**
-dontwarn com.google.android.gms.**

# Preserve @Keep annotated DTOs, JSON payloads, and enum serialization
-keep @androidx.annotation.Keep class * { *; }
-keepclassmembers class * {
    @androidx.annotation.Keep *;
}
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keep class org.json.** { *; }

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

# Accessibility, Vision, Offline Speech & Foreground Services
-keep public class com.jarvis.assistant.JarvisAccessibilityService {
    public <init>();
    *;
}
-keep class com.jarvis.assistant.JarvisAccessibilityService$* { *; }
-keep class com.jarvis.assistant.JarvisVoiceService { *; }
-keep class com.jarvis.assistant.JarvisScreenShareService { *; }
-keep class com.jarvis.assistant.voice.JarvisLiveForegroundService { *; }
-keep class com.jarvis.assistant.vision.** { *; }
-keep class com.jarvis.assistant.speech.** { *; }
-keep class com.jarvis.assistant.diagnostics.** { *; }
-keep class com.jarvis.assistant.automation.** { *; }
-keep class com.jarvis.assistant.voice.** { *; }
-keep class com.jarvis.assistant.sentinel.** { *; }
-keep class com.jarvis.assistant.sos.** { *; }
-keep class com.jarvis.assistant.vault.** { *; }
-keep class com.jarvis.assistant.studio.** { *; }
-keep class com.jarvis.assistant.youtube.** { *; }
-keep class com.jarvis.assistant.handoff.** { *; }
-keep class com.jarvis.assistant.sky.** { *; }
-keep class com.jarvis.assistant.data.JarvisAutoBackupWorker { *; }

# JDK reflection safety under R8 full mode
-dontwarn sun.misc.Unsafe
-dontwarn java.lang.invoke.**
-dontwarn org.codehaus.mojo.animal_sniffer.**
-dontwarn javax.naming.**
-dontwarn java.awt.**
