package com.y700.hudlock.poc;

import android.accessibilityservice.AccessibilityService;
import android.os.Build;
import android.view.accessibility.AccessibilityEvent;

/**
 * Zero-overhead non-root AccessibilityService dedicated solely to executing
 * GLOBAL_ACTION_LOCK_SCREEN when tapping the bottom-left red Power button.
 * Does not inspect window content or intercept accessibility events.
 */
public final class HudScreenOffAccessibilityService extends AccessibilityService {
    private static volatile HudScreenOffAccessibilityService activeInstance;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        activeInstance = this;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // Intentionally empty: zero event processing / zero CPU overhead
    }

    @Override
    public void onInterrupt() {
        // Nothing to interrupt
    }

    @Override
    public void onDestroy() {
        if (activeInstance == this) {
            activeInstance = null;
        }
        super.onDestroy();
    }

    public static boolean isConnected() {
        return activeInstance != null;
    }

    public static boolean lockScreen() {
        HudScreenOffAccessibilityService svc = activeInstance;
        if (svc == null) return false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                return svc.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN);
            } catch (Throwable ignored) {
                return false;
            }
        }
        return false;
    }
}
