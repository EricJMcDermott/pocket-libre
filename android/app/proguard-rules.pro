-keep class org.pocketlibre.android.transcribe.WhisperNative { *; }
-keep class org.pocketlibre.android.audio.Mp3Native { *; }
-keepclassmembers class * {
    native <methods>;
}
-keep class org.pocketlibre.android.data.db.** { *; }
-dontwarn okhttp3.**
-dontwarn okio.**
