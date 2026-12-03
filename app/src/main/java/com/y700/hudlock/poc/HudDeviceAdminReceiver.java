package com.y700.hudlock.poc;

import android.app.admin.DeviceAdminReceiver;

/**
 * Optional Tier-2 DeviceAdminReceiver fallback for instant DevicePolicyManager.lockNow()
 * screen-off if the user prefers Device Admin over Accessibility Service.
 */
public final class HudDeviceAdminReceiver extends DeviceAdminReceiver {
}
