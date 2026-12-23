# OpenCV : les classes Java sont appelées depuis le code natif (JNI).
-keep class org.opencv.** { *; }

# Aucun journal de débogage dans la version distribuée (section 8 du brief).
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}
