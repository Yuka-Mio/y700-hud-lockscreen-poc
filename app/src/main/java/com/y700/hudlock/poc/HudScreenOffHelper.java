package com.y700.hudlock.poc;

import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.provider.Settings;

/**
 * Non-root instant screen-off dispatcher for the bottom-left red Power button (QuitBtn).
 * Priority:
 *  1) HudScreenOffAccessibilityService -> GLOBAL_ACTION_LOCK_SCREEN (instant, keeps fingerprint/face unlock)
 *  2) HudDeviceAdminReceiver -> DevicePolicyManager.lockNow() (instant fallback)
 */
public final class HudScreenOffHelper {
    private HudScreenOffHelper() {}

    public static ComponentName adminComponent(Context ctx) {
        return new ComponentName(ctx.getApplicationContext(), HudDeviceAdminReceiver.class);
    }

    public static boolean isDeviceAdminActive(Context ctx) {
        try {
            DevicePolicyManager dpm = (DevicePolicyManager) ctx.getSystemService(Context.DEVICE_POLICY_SERVICE);
            return dpm != null && dpm.isAdminActive(adminComponent(ctx));
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isScreenOffReady(Context ctx) {
        return HudScreenOffAccessibilityService.isConnected() || isDeviceAdminActive(ctx);
    }

    public static String getStatusLabel(Context ctx) {
        if (HudScreenOffAccessibilityService.isConnected()) {
            return "GRANTED (无障碍息屏 · 保留生物识别)";
        }
        if (isDeviceAdminActive(ctx)) {
            return "GRANTED (设备管理员息屏)";
        }
        return "NOT_SET (点下方按钮开启)";
    }

    public static boolean lockScreenNow(Context ctx) {
        // Tier 1: Accessibility GLOBAL_ACTION_LOCK_SCREEN (hardware power-button equivalent)
        if (HudScreenOffAccessibilityService.lockScreen()) {
            return true;
        }
        // Tier 2: DevicePolicyManager.lockNow()
        try {
            DevicePolicyManager dpm = (DevicePolicyManager) ctx.getSystemService(Context.DEVICE_POLICY_SERVICE);
            if (dpm != null && dpm.isAdminActive(adminComponent(ctx))) {
                dpm.lockNow();
                return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    public static Intent buildAccessibilitySettingsIntent() {
        Intent i = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return i;
    }

    public static Intent buildEnableDeviceAdminIntent(Context ctx) {
        Intent i = new Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN);
        i.putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, adminComponent(ctx));
        i.putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                ctx.getString(R.string.hud_device_admin_desc));
        return i;
    }
}
