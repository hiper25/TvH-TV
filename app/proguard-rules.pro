# TvH-TV R8 / ProGuard rules (full-mode optimization with safe JNI & Media3 keeps)

# Preserve JNI methods for Jellyfin Media3 FFmpeg audio decoder
-keep class androidx.media3.decoder.ffmpeg.** { *; }
-keep class org.jellyfin.media3.decoder.ffmpeg.** { *; }

# Keep native methods everywhere so JNI bindings never get stripped or renamed
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

# Preserve Media3 player/renderer reflection entrypoints
-keep class androidx.media3.exoplayer.** { *; }
-keep class androidx.media3.effect.** { *; }
-keep class androidx.media3.ui.** { *; }

# Keep Kotlin coroutines & Compose runtime essentials cleanly
-dontwarn kotlin.annotations.**
-dontwarn org.checkerframework.**
-dontwarn com.google.errorprone.**
-dontwarn javax.annotation.**
