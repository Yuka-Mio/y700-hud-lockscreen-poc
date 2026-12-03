package com.y700.hudlock.poc;

import android.view.Surface;

public final class NativeWatchBridge {
    private static volatile boolean loaded = false;

    static {
        try {
            System.loadLibrary("endfield_watch");
            loaded = true;
        } catch (Throwable t) {
            android.util.Log.e("Y700_VK_WATCH", "Failed to load libendfield_watch.so", t);
        }
    }

    private NativeWatchBridge() {}

    public static boolean isLoaded() {
        return loaded;
    }

    public static native void nativeRegisterTexture(String id, int width, int height, byte[] rgbaBottomUp);
    public static native boolean nativeInit(Surface surface, String shellDir, String spvDir);
    public static native void nativeResize(int width, int height);
    public static native void nativeRenderFrame(float timeSeconds, float pitchDeg, float rollDeg);
    public static native String nativeOnTouch(int action, float x, float y, float timeSeconds);
    public static native void nativeOnRightListScroll(int phase, float deltaYFrac, float flingYFrac, float timeSeconds);
    public static native boolean nativeIsAnimating();
    public static native void nativeDestroy();
}
