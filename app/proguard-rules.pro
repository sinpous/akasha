-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}
-assumenosideeffects class timber.log.Timber {
    public static void v(...);
    public static void d(...);
}

# Tink references compile-time-only Error Prone annotations.
-dontwarn com.google.errorprone.annotations.**
