package com.google.android.apps.inputmethod.libs.mozc.session;

/** Mozc's own JNI class (google/mozc src/android/jni/mozcjni.cc): libmozc.so looks for it by this name and registers
 * the three natives below on it from {@link #initialize}. Used by ly.anoma.hex.keyboard.japanese.Mozc only. */
public final class MozcJni {
    private MozcJni() {}

    /** Registers the natives; false when they couldn't be. */
    public static native boolean initialize();

    /** One protocol Command (commands.proto), serialized, and Mozc's answer, the Command with its Output. */
    public static native byte[] evalCommand(byte[] command);

    /** Starts the engine with its user files in {@code userProfileDirectory} and its dictionary at {@code dataFile}. */
    public static native boolean onPostLoad(String userProfileDirectory, String dataFile);

    public static native String getDataVersion();
}
