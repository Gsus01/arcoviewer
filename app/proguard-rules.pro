# ArcoViewer release R8/ProGuard rules

# Preserve WorkManager worker constructor instantiated via reflection
-keep class com.arcoviewer.app.drive.DriveSyncWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# Preserve kotlinx.serialization DTOs & symbol models
-keep @kotlinx.serialization.Serializable class com.arcoviewer.app.** { *; }
-keepclassmembers class com.arcoviewer.app.** {
    *** Companion;
}

# Preserve LiteRT & Jetpack Ink JNI entrypoints
-keep class com.google.ai.edge.litert.** { *; }
-keep class androidx.ink.** { *; }

# PDFBox-Android uses reflection for standard fonts/filters and optional BouncyCastle
-keep class com.tom_roush.pdfbox.** { *; }
-dontwarn com.tom_roush.pdfbox.**
-dontwarn org.bouncycastle.**
-dontwarn java.awt.**
-dontwarn javax.imageio.**
