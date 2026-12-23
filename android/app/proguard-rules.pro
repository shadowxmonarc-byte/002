# Keep Google Filament & gltfio native JNI entry points
-keep class com.google.android.filament.** { *; }
-keep class com.google.android.filament.gltfio.** { *; }
-keep class com.google.android.filament.utils.** { *; }

# Keep OkHttp / Kotlin coroutines
-dontwarn okhttp3.**
-dontwarn okio.**
