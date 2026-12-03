package com.y700.hudlock.poc;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.MutableContextWrapper;
import android.graphics.Color;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Display;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONObject;

public final class HudWebViewHost implements SensorEventListener {
    private static final String TAG = "Y700_HUD_POC";

    public interface UnlockCallback {
        void onUnlockRequested(int exitDelayMs);
    }

    private static HudWebViewHost instance;

    private final Context appContext;
    private final MutableContextWrapper contextWrapper;
    private final WebView webView;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final SensorManager sensorManager;
    private final Sensor rotationSensor;

    private volatile UnlockCallback unlockCallback;
    private volatile boolean pageLoaded = false;
    private volatile boolean hudActive = false;
    private volatile boolean sensorRegistered = false;
    private volatile boolean useWebAudio = false;
    private volatile String launchMode = "ACTIVITY";

    private long lastScreenOffMs = 0L;
    private long lastScreenOnMs = 0L;
    private long lastShowTriggerMs = 0L;
    private long lastFirstFrameMs = 0L;
    private int activeRefreshRate = 0;

    private final float[] rotMatrix = new float[9];
    private final float[] orientationVals = new float[3];
    private long lastGyroPushNs = 0L;
    private long gyroSampleCount = 0L;
    private long gyroWindowStartNs = 0L;
    private int measuredNativeGyroHz = 0;

    public static synchronized HudWebViewHost get(Context context) {
        if (instance == null) {
            instance = new HudWebViewHost(context.getApplicationContext());
        }
        return instance;
    }

    private HudWebViewHost(Context appContext) {
        this.appContext = appContext;
        this.contextWrapper = new MutableContextWrapper(appContext);
        this.sensorManager = (SensorManager) appContext.getSystemService(Context.SENSOR_SERVICE);
        Sensor s = sensorManager != null ? sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR) : null;
        if (s == null && sensorManager != null) {
            s = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
        }
        this.rotationSensor = s;

        WebView.setWebContentsDebuggingEnabled(true);
        this.webView = new WebView(contextWrapper);
        this.webView.setBackgroundColor(Color.BLACK);
        this.webView.setOverScrollMode(WebView.OVER_SCROLL_NEVER);
        this.webView.setVerticalScrollBarEnabled(false);
        this.webView.setHorizontalScrollBarEnabled(false);

        WebSettings settings = this.webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setAllowFileAccess(true);
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);

        this.webView.addJavascriptInterface(new JsBridge(), "HudBridge");
        long t0 = SystemClock.elapsedRealtime();
        this.webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                pageLoaded = true;
                long dt = SystemClock.elapsedRealtime() - t0;
                Log.i(TAG, "WEBVIEW_PREWARM_FINISHED loadMs=" + dt + " url=" + url);
                pushActiveState();
                pushTelemetrySnapshot();
            }
        });
        this.webView.loadUrl("file:///android_asset/hud.html");
    }

    public WebView attachTo(Context hostContext, UnlockCallback callback) {
        this.unlockCallback = callback;
        this.contextWrapper.setBaseContext(hostContext);
        if (webView.getParent() instanceof ViewGroup) {
            ((ViewGroup) webView.getParent()).removeView(webView);
        }
        return webView;
    }

    public void detachFrom(ViewGroup parent) {
        if (webView.getParent() == parent) {
            parent.removeView(webView);
        }
        this.contextWrapper.setBaseContext(appContext);
        this.unlockCallback = null;
        setActive(false, "detach");
    }

    public void setLaunchMode(String mode) {
        this.launchMode = mode;
        pushTelemetrySnapshot();
    }

    public String getLaunchMode() {
        return launchMode;
    }

    public void setUseWebAudio(boolean enabled) {
        this.useWebAudio = enabled;
        pushTelemetrySnapshot();
    }

    public boolean isUseWebAudio() {
        return useWebAudio;
    }

    public void markScreenOff(long elapsedMs) {
        this.lastScreenOffMs = elapsedMs;
        setActive(false, "SCREEN_OFF");
    }

    public void markScreenOn(long elapsedMs) {
        this.lastScreenOnMs = elapsedMs;
        boolean attached = webView.getParent() != null;
        if (attached) {
            setActive(true, "SCREEN_ON");
        }
        pushTelemetrySnapshot();
    }

    public void markShowTrigger(long elapsedMs) {
        this.lastShowTriggerMs = elapsedMs;
    }

    public void markFirstFrame(long elapsedMs, int refreshRate) {
        this.lastFirstFrameMs = elapsedMs;
        this.activeRefreshRate = refreshRate;
        PowerManager pm = (PowerManager) appContext.getSystemService(Context.POWER_SERVICE);
        boolean interactive = pm != null && pm.isInteractive();
        Log.i(TAG, "HUD_FIRST_FRAME interactive=" + interactive
                + " sinceTriggerMs=" + (lastShowTriggerMs > 0 ? (elapsedMs - lastShowTriggerMs) : -1)
                + " sinceScreenOffMs=" + (lastScreenOffMs > 0 ? (elapsedMs - lastScreenOffMs) : -1)
                + " refreshHz=" + refreshRate
                + " mode=" + launchMode);
        setActive(interactive, "firstFrame");
        pushTelemetrySnapshot();
    }

    public void setActive(boolean active, String reason) {
        this.hudActive = active;
        if (active) {
            registerSensor(reason);
        } else {
            unregisterSensor(reason);
        }
        pushActiveState();
    }

    private void registerSensor(String reason) {
        if (HudLockActivity.useNativeVulkan || sensorRegistered || sensorManager == null || rotationSensor == null) {
            return;
        }
        // SENSOR_DELAY_FASTEST or 5000us (~200Hz) to test 165Hz smoothness
        boolean ok = sensorManager.registerListener(this, rotationSensor, 5000);
        sensorRegistered = ok;
        gyroSampleCount = 0L;
        gyroWindowStartNs = SystemClock.elapsedRealtimeNanos();
        Log.i(TAG, "GYRO_SENSOR_ATTACHED ok=" + ok + " reason=" + reason);
    }

    private void unregisterSensor(String reason) {
        if (!sensorRegistered || sensorManager == null) {
            return;
        }
        sensorManager.unregisterListener(this);
        sensorRegistered = false;
        Log.i(TAG, "GYRO_SENSOR_DETACHED reason=" + reason + " (standby_power_safe)");
    }

    public boolean isSensorRegistered() {
        return sensorRegistered;
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (!hudActive || !pageLoaded) {
            return;
        }
        long nowNs = SystemClock.elapsedRealtimeNanos();
        gyroSampleCount++;
        if (nowNs - gyroWindowStartNs >= 1_000_000_000L) {
            measuredNativeGyroHz = (int) gyroSampleCount;
            gyroSampleCount = 0L;
            gyroWindowStartNs = nowNs;
        }
        // Push up to ~165Hz (every 5.8ms)
        if (nowNs - lastGyroPushNs < 5_800_000L) {
            return;
        }
        lastGyroPushNs = nowNs;
        SensorManager.getRotationMatrixFromVector(rotMatrix, event.values);
        SensorManager.getOrientation(rotMatrix, orientationVals);
        final float pitchDeg = (float) Math.toDegrees(orientationVals[1]);
        final float rollDeg = (float) Math.toDegrees(orientationVals[2]);
        final int hz = measuredNativeGyroHz;
        mainHandler.post(() -> {
            if (hudActive && pageLoaded) {
                webView.evaluateJavascript(
                        "window.__hudNativeGyro && window.__hudNativeGyro("
                                + pitchDeg + "," + rollDeg + "," + hz + ");",
                        null);
            }
        });
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {}

    private void pushActiveState() {
        if (!pageLoaded) return;
        final boolean act = hudActive;
        mainHandler.post(() -> webView.evaluateJavascript(
                "window.__hudSetActive && window.__hudSetActive(" + act + ");", null));
    }

    public void pushTelemetrySnapshot() {
        if (!pageLoaded) return;
        final String json = buildDeviceInfoJson();
        mainHandler.post(() -> webView.evaluateJavascript(
                "window.__hudUpdateNativeInfo && window.__hudUpdateNativeInfo(" + json + ");", null));
    }

    private String buildDeviceInfoJson() {
        try {
            WindowManager wm = (WindowManager) appContext.getSystemService(Context.WINDOW_SERVICE);
            Display display = wm != null ? wm.getDefaultDisplay() : null;
            DisplayMetrics dm = new DisplayMetrics();
            if (display != null) {
                display.getRealMetrics(dm);
            }
            int batteryPct = -1;
            boolean isCharging = false;
            Intent bat = appContext.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (bat != null) {
                int level = bat.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = bat.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                int status = bat.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                isCharging = (status == BatteryManager.BATTERY_STATUS_CHARGING
                        || status == BatteryManager.BATTERY_STATUS_FULL);
                if (level >= 0 && scale > 0) {
                    batteryPct = (level * 100) / scale;
                }
            }
            JSONObject obj = new JSONObject();
            obj.put("physW", dm.widthPixels);
            obj.put("physH", dm.heightPixels);
            obj.put("densityDpi", dm.densityDpi);
            obj.put("density", dm.density);
            obj.put("rotation", display != null ? display.getRotation() : -1);
            obj.put("displayHz", display != null ? Math.round(display.getRefreshRate()) : activeRefreshRate);
            obj.put("batteryPct", batteryPct);
            obj.put("isCharging", isCharging);
            obj.put("launchMode", launchMode);
            obj.put("audioEngine", useWebAudio ? "WebAudio" : "SoundPool");
            obj.put("soundPoolReady", HudAudioEngine.isLoaded());
            obj.put("sensorActive", sensorRegistered);
            obj.put("triggerToFrameMs", (lastFirstFrameMs > 0 && lastShowTriggerMs > 0)
                    ? (lastFirstFrameMs - lastShowTriggerMs) : -1);
            obj.put("screenOffToFrameMs", (lastFirstFrameMs > 0 && lastScreenOffMs > 0 && lastFirstFrameMs >= lastScreenOffMs)
                    ? (lastFirstFrameMs - lastScreenOffMs) : -1);
            obj.put("lastScreenOnMs", lastScreenOnMs);
            return obj.toString();
        } catch (Exception e) {
            return "{}";
        }
    }

    private final class JsBridge {
        @JavascriptInterface
        public String getDeviceInfo() {
            return buildDeviceInfoJson();
        }

        @JavascriptInterface
        public long unlock(long jsElapsedSinceGestureMs, int exitDelayMs) {
            long audioCallUs = 0L;
            if (!useWebAudio) {
                audioCallUs = HudAudioEngine.playUnlock(jsElapsedSinceGestureMs);
            } else {
                Log.i(TAG, "AUDIO_PLAY_TRIGGERED engine=WebAudio jsDeltaMs=" + jsElapsedSinceGestureMs);
            }
            Log.i(TAG, "HUD_UNLOCK_REQUESTED mode=" + launchMode
                    + " jsDeltaMs=" + jsElapsedSinceGestureMs
                    + " exitDelayMs=" + exitDelayMs
                    + " audioCallUs=" + audioCallUs);
            mainHandler.post(() -> {
                UnlockCallback cb = unlockCallback;
                if (cb != null) {
                    cb.onUnlockRequested(exitDelayMs);
                }
            });
            return audioCallUs;
        }

        @JavascriptInterface
        public void logMetric(String key, String value) {
            Log.i(TAG, "JS_METRIC " + key + "=" + value);
        }
    }
}
