# Both libraries call into Java from native code (JNI): keep their classes as they are.
-keep class com.microsoft.cognitiveservices.speech.** { *; }
-keep class com.google.android.filament.** { *; }
-dontwarn com.microsoft.cognitiveservices.speech.**
-dontwarn com.google.android.filament.**
