# Both libraries call into Java from native code (JNI): keep their classes as they are.
-keep class com.microsoft.cognitiveservices.speech.** { *; }
-keep class com.google.android.filament.** { *; }
-dontwarn com.microsoft.cognitiveservices.speech.**
-dontwarn com.google.android.filament.**
# MediaPipe hand tracking: native code calls into these classes, and it reads its
# settings with protobuf reflection.
-keep class com.google.mediapipe.** { *; }
-keep class * extends com.google.protobuf.GeneratedMessageLite { *; }
-dontwarn com.google.mediapipe.**
-dontwarn com.google.protobuf.**
-dontwarn com.google.auto.value.**
-dontwarn javax.annotation.**
-dontwarn org.checkerframework.**
