package com.y700.hudlock.poc;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.ServiceInfo;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.Display;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.WebView;
import android.widget.FrameLayout;

public class HudGuardService extends Service {
    private static final String TAG = "Y700_HUD_POC";
    private static final String CHANNEL_ID = "y700_hud_guard";
    private static final int NOTIF_ID = 7001;

    public static final String ACTION_DEBUG_CMD = "com.y700.hudlock.poc.DEBUG_CMD";
    public static volatile boolean isRunning = false;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private FrameLayout overlayRoot;
    private WindowManager windowManager;

    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            long now = SystemClock.elapsedRealtime();
            String action = intent.getAction();
            if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                Log.i(TAG, "EVENT_SCREEN_OFF ts=" + now + " mode=" + HudWebViewHost.get(context).getLaunchMode());
                HudWebViewHost.get(context).markScreenOff(now);
                HudLockActivity.notifyScreenInteractive(false);
                showHud("SCREEN_OFF");
            } else if (Intent.ACTION_SCREEN_ON.equals(action)) {
                Log.i(TAG, "EVENT_SCREEN_ON ts=" + now);
                HudWebViewHost.get(context).markScreenOn(now);
                HudLockActivity.notifyScreenInteractive(true);
            } else if (Intent.ACTION_USER_PRESENT.equals(action)) {
                Log.i(TAG, "EVENT_USER_PRESENT ts=" + now + " (system_keyguard_dismissed)");
            }
        }
    };

    private final BroadcastReceiver debugReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            String cmd = intent.getStringExtra("cmd");
            Log.i(TAG, "DEBUG_CMD cmd=" + cmd);
            if ("show".equals(cmd)) {
                showHud("ADB_DEBUG");
            } else if ("hide".equals(cmd)) {
                hideOverlayIfShown();
                HudLockActivity.finishIfRunning();
            } else if ("mode_activity".equals(cmd)) {
                hideOverlayIfShown();
                HudWebViewHost.get(context).setLaunchMode("ACTIVITY");
            } else if ("mode_overlay".equals(cmd)) {
                HudLockActivity.finishIfRunning();
                HudWebViewHost.get(context).setLaunchMode("OVERLAY");
            } else if ("audio_soundpool".equals(cmd)) {
                HudWebViewHost.get(context).setUseWebAudio(false);
            } else if ("audio_webaudio".equals(cmd)) {
                HudWebViewHost.get(context).setUseWebAudio(true);
            } else if ("class_urgent".equals(cmd)) {
                HudClassSchedule.setSimulationMode(2);
            } else if ("class_caution".equals(cmd)) {
                HudClassSchedule.setSimulationMode(1);
            } else if ("class_off".equals(cmd)) {
                HudClassSchedule.setSimulationMode(0);
            } else if ("status".equals(cmd)) {
                HudWebViewHost host = HudWebViewHost.get(context);
                Log.i(TAG, "STATUS mode=" + host.getLaunchMode()
                        + " sensorRegistered=" + host.isSensorRegistered()
                        + " soundPoolLoaded=" + HudAudioEngine.isLoaded()
                        + " overlayAttached=" + (overlayRoot != null));
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        createNotificationChannel();
        Notification notif = buildNotification();
        startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        isRunning = true;

        // Pre-warm audio & WebView immediately so SCREEN_OFF has 0ms cold load
        HudAudioEngine.init(this);
        HudWebViewHost.get(this);

        IntentFilter screenFilter = new IntentFilter();
        screenFilter.addAction(Intent.ACTION_SCREEN_OFF);
        screenFilter.addAction(Intent.ACTION_SCREEN_ON);
        screenFilter.addAction(Intent.ACTION_USER_PRESENT);
        registerReceiver(screenReceiver, screenFilter, Context.RECEIVER_NOT_EXPORTED);

        IntentFilter debugFilter = new IntentFilter(ACTION_DEBUG_CMD);
        registerReceiver(debugReceiver, debugFilter, Context.RECEIVER_EXPORTED);

        Log.i(TAG, "SERVICE_STARTED prewarm_ready canDrawOverlays=" + Settings.canDrawOverlays(this));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && "STOP".equals(intent.getAction())) {
            hideOverlayIfShown();
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        isRunning = false;
        HudNotificationListener.setLockscreenPopupSuppression(this, false);
        hideOverlayIfShown();
        try {
            unregisterReceiver(screenReceiver);
        } catch (Exception ignored) {}
        try {
            unregisterReceiver(debugReceiver);
        } catch (Exception ignored) {}
        Log.i(TAG, "SERVICE_STOPPED");
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    public void showHud(String trigger) {
        long now = SystemClock.elapsedRealtime();
        HudWebViewHost host = HudWebViewHost.get(this);
        host.markShowTrigger(now);
        String mode = host.getLaunchMode();
        if ("OVERLAY".equals(mode)) {
            showOverlayHud(trigger, now);
        } else {
            showActivityHud(trigger, now);
        }
    }

    private void showActivityHud(String trigger, long triggerMs) {
        hideOverlayIfShown();
        Intent i = new Intent(this, HudLockActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_NO_ANIMATION
                | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        i.putExtra("trigger", trigger);
        i.putExtra("triggerMs", triggerMs);
        try {
            startActivity(i);
            long dt = SystemClock.elapsedRealtime() - triggerMs;
            Log.i(TAG, "ACTIVITY_LAUNCH_DISPATCHED trigger=" + trigger + " dispatchMs=" + dt);
        } catch (Exception e) {
            Log.e(TAG, "ACTIVITY_LAUNCH_FAILED trigger=" + trigger, e);
        }
    }

    private void showOverlayHud(String trigger, long triggerMs) {
        if (!Settings.canDrawOverlays(this)) {
            Log.e(TAG, "OVERLAY_PERMISSION_MISSING falling back to ACTIVITY");
            showActivityHud(trigger, triggerMs);
            return;
        }
        mainHandler.post(() -> {
            if (overlayRoot != null) {
                HudWebViewHost.get(this).pushTelemetrySnapshot();
                return;
            }
            FrameLayout root = new FrameLayout(this);
            root.setBackgroundColor(Color.BLACK);

            HudWebViewHost host = HudWebViewHost.get(this);
            WebView wv = host.attachTo(this, exitDelayMs -> {
                if (exitDelayMs > 0) {
                    mainHandler.postDelayed(this::hideOverlayIfShown, exitDelayMs);
                } else {
                    hideOverlayIfShown();
                }
            });
            root.addView(wv, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                            | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                    PixelFormat.OPAQUE);
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            lp.screenOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE;
            lp.windowAnimations = 0;

            Display display = windowManager.getDefaultDisplay();
            int bestHz = 0;
            if (display != null) {
                Display.Mode best = null;
                for (Display.Mode m : display.getSupportedModes()) {
                    if (best == null || m.getRefreshRate() > best.getRefreshRate()) {
                        best = m;
                    }
                }
                if (best != null) {
                    lp.preferredDisplayModeId = best.getModeId();
                    lp.preferredRefreshRate = best.getRefreshRate();
                    bestHz = Math.round(best.getRefreshRate());
                }
            }

            final int targetHz = bestHz;
            root.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
                @Override
                public boolean onPreDraw() {
                    root.getViewTreeObserver().removeOnPreDrawListener(this);
                    host.markFirstFrame(SystemClock.elapsedRealtime(), targetHz);
                    return true;
                }
            });

            windowManager.addView(root, lp);
            WindowInsetsController insetsController = root.getWindowInsetsController();
            if (insetsController != null) {
                insetsController.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                insetsController.setSystemBarsBehavior(
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
            overlayRoot = root;
            long dt = SystemClock.elapsedRealtime() - triggerMs;
            Log.i(TAG, "OVERLAY_ATTACHED trigger=" + trigger + " attachMs=" + dt + " targetHz=" + targetHz);
        });
    }

    private void hideOverlayIfShown() {
        mainHandler.post(() -> {
            if (overlayRoot != null) {
                FrameLayout root = overlayRoot;
                overlayRoot = null;
                HudWebViewHost.get(this).detachFrom(root);
                try {
                    windowManager.removeViewImmediate(root);
                } catch (Exception e) {
                    Log.e(TAG, "OVERLAY_REMOVE_ERR", e);
                }
                Log.i(TAG, "OVERLAY_REMOVED ts=" + SystemClock.elapsedRealtime());
            }
        });
    }

    private void createNotificationChannel() {
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID,
                "Y700 HUD Lockscreen Guard",
                NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) {
            nm.createNotificationChannel(ch);
        }
    }

    private Notification buildNotification() {
        Intent openIntent = new Intent(this, HudControlActivity.class);
        PendingIntent pi = PendingIntent.getActivity(
                this, 0, openIntent, PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("Y700 HUD 锁屏守护运行中")
                .setContentText("正在监听 SCREEN_OFF / SCREEN_ON 事件")
                .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }
}
