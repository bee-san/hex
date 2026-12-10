# libhexspeech and libhexenglish resolve these classes and methods by their JNI names.
-keep class ly.anoma.hex.speech.Whisper {
    native <methods>;
}
-keep class ly.anoma.hex.speech.Parakeet {
    native <methods>;
}

# Drop diagnostic calls from managed release code, including dependencies.
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int) return false;
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
    public static int e(...);
    public static int wtf(...);
    public static int println(...);
}

# libmozc.so registers all of Mozc's natives at once (MozcJni.initialize) and fails if any is missing, so none may be
# removed, even getDataVersion, which nothing calls.
-keep class com.google.android.apps.inputmethod.libs.mozc.session.MozcJni {
    native <methods>;
}
