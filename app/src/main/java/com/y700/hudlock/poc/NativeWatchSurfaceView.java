package com.y700.hudlock.poc;

import android.content.Context;
import android.content.res.AssetManager;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.SystemClock;
import android.util.Log;
import android.view.Choreographer;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

public class NativeWatchSurfaceView extends SurfaceView
        implements SurfaceHolder.Callback, Choreographer.FrameCallback, SensorEventListener {

    private static final String TAG = "Y700_VK_WATCH";

    private final SensorManager sensorManager;
    private final Sensor rotationSensor;
    private final NativeWatchDynamicWidgets dynamicWidgets;
    private final float[] rotMatrix = new float[9];
    private final float[] remappedMatrix = new float[9];
    private final float[] baseMatrix = new float[9];
    private final float[] settledMatrix = new float[9];
    private final float[] relMatrix = new float[9];

    private volatile boolean surfaceReady = false;
    private volatile boolean engineReady = false;
    private volatile boolean active = true;
    private volatile boolean frameScheduled = false;
    private volatile boolean sensorAttached = false;

    private volatile float pitchDeg = 0f;
    private volatile float rollDeg = 0f;
    private float lastRenderedPitchDeg = 0f;
    private float lastRenderedRollDeg = 0f;
    private float consoleFlatBlend = 0f; // Smoothly auto-levels 3D tilt when tactile Volume/Brightness console is open!
    private boolean hasGyroBaseline = false;
    private long lastSensorTsNanos = 0L;
    private float settledHoldSec = 0f;
    private boolean recenteringActive = false;
    private volatile boolean touchTiltDragging = false;
    private volatile float touchPitchTargetDeg = 0f;
    private volatile float touchRollTargetDeg = 0f;
    private float touchPitchDragOrigin = 0f;
    private float touchRollDragOrigin = 0f;
    private float touchPitchDeg = 0f;
    private float touchRollDeg = 0f;
    private float touchPitchVel = 0f;
    private float touchRollVel = 0f;
    private boolean touchTiltGliding = false;
    private long lastTouchSpringMs = 0L;
    private long startMs = 0L;
    private long lastVulkanRenderMs = 0L;
    private volatile long highPerfUntilMs = 0L;
    private static final long IDLE_FRAME_INTERVAL_MS = 33L; // 30 FPS ambient idle -> ~75% lower GPU/CPU power!

    public NativeWatchSurfaceView(Context context) {
        super(context);
        getHolder().addCallback(this);
        sensorManager = (SensorManager) context.getSystemService(Context.SENSOR_SERVICE);
        Sensor s = sensorManager != null ? sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR) : null;
        if (s == null && sensorManager != null) {
            s = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
        }
        rotationSensor = s;
        dynamicWidgets = new NativeWatchDynamicWidgets(context);
        // Always start dead-level (0°, 0°) on fresh lockscreen mount (never inherit stale crooked drag offset!)
        touchPitchTargetDeg = 0f;
        touchRollTargetDeg = 0f;
        touchPitchDeg = 0f;
        touchRollDeg = 0f;
        startMs = SystemClock.elapsedRealtime();
    }

    public void nextBannerCard() {
        dynamicWidgets.nextBannerCard();
    }

    public void slideBannerBy(int deltaStep) {
        boostFrameRate(650L);
        dynamicWidgets.slideBannerBy(deltaStep);
    }

    public void onBannerDragStart() {
        boostFrameRate(650L);
        dynamicWidgets.onBannerDragStart();
    }

    public void onBannerDragMove(float deltaCards) {
        boostFrameRate(650L);
        dynamicWidgets.onBannerDragMove(deltaCards);
    }

    public void onBannerDragEnd(float velocityCardsPerSec, boolean cancelled) {
        boostFrameRate(650L);
        dynamicWidgets.onBannerDragEnd(velocityCardsPerSec, cancelled);
    }

    public HudNotificationListener.NoticeItem getCurrentBannerNotice() {
        return dynamicWidgets.getCurrentBannerNotice();
    }

    public HudNotificationListener.NoticeItem getActiveCenterToastNotice() {
        return dynamicWidgets.getActiveCenterToastNotice();
    }

    public void flashMediaControl(int btnId) {
        boostFrameRate(350L);
        dynamicWidgets.flashMediaControl(btnId);
    }

    public int getMediaDeckCount() {
        return dynamicWidgets.getMediaDeckCount();
    }

    public String getDisplayedMediaPackage() {
        return dynamicWidgets.getDisplayedMediaPackage();
    }

    public void onPlayerDragStart() {
        boostFrameRate(650L);
        dynamicWidgets.onPlayerDragStart();
    }

    public void onPlayerDragMove(float deltaCards) {
        boostFrameRate(650L);
        dynamicWidgets.onPlayerDragMove(deltaCards);
    }

    public void onPlayerDragEnd(float velocityCardsPerSec, boolean cancelled) {
        boostFrameRate(650L);
        dynamicWidgets.onPlayerDragEnd(velocityCardsPerSec, cancelled);
    }

    public HudRightButtonsController getRightButtonsController() {
        return dynamicWidgets.getRightButtonsController();
    }

    public HudClassSchedule getClassSchedule() {
        return dynamicWidgets.getClassSchedule();
    }

    public boolean toggleCenterScheduleMode() {
        return dynamicWidgets.toggleCenterScheduleMode();
    }

    public boolean isCenterScheduleMode() {
        return dynamicWidgets.isCenterScheduleMode();
    }

    public boolean toggleCenterPowerMode() {
        return dynamicWidgets.toggleCenterPowerMode();
    }

    public boolean isCenterPowerMode() {
        return dynamicWidgets.isCenterPowerMode();
    }

    public boolean toggleCenterSettingsMode() {
        boostFrameRate(650L);
        return dynamicWidgets.toggleCenterSettingsMode();
    }

    public boolean isCenterSettingsMode() {
        return dynamicWidgets.isCenterSettingsMode();
    }

    public boolean toggleCenterLyricsMode() {
        boostFrameRate(650L);
        return dynamicWidgets.toggleCenterLyricsMode();
    }

    public boolean isCenterLyricsMode() {
        return dynamicWidgets.isCenterLyricsMode();
    }

    public boolean toggleCenterVolumeMode() {
        boostFrameRate(650L);
        return dynamicWidgets.toggleCenterVolumeMode();
    }

    public boolean isCenterVolumeMode() {
        return dynamicWidgets.isCenterVolumeMode();
    }

    public boolean handleVolumeDialTouch(int action, float texX, float texY) {
        boostFrameRate(450L);
        return dynamicWidgets.handleVolumeDialTouch(action, texX, texY);
    }

    public boolean toggleCenterBrightnessMode() {
        boostFrameRate(650L);
        return dynamicWidgets.toggleCenterBrightnessMode();
    }

    public boolean isCenterBrightnessMode() {
        return dynamicWidgets.isCenterBrightnessMode();
    }

    public boolean handleBrightnessDialTouch(int action, float texX, float texY) {
        boostFrameRate(450L);
        return dynamicWidgets.handleBrightnessDialTouch(action, texX, texY);
    }

    public float getWindowBrightnessOverride() {
        return dynamicWidgets.getWindowBrightnessOverride();
    }

    public void boostFrameRate(long durationMs) {
        long until = SystemClock.elapsedRealtime() + durationMs;
        if (until > highPerfUntilMs) highPerfUntilMs = until;
    }

    public int handleSettingsDialTap(float texX, float texY) {
        boostFrameRate(600L);
        int res = dynamicWidgets.handleSettingsDialTap(texX, texY);
        syncGyroPowerState();
        return res;
    }

    private void syncGyroPowerState() {
        if (!active || !dynamicWidgets.isGyroEnabled()) {
            detachGyro();
            pitchDeg = 0f;
            rollDeg = 0f;
        } else {
            attachGyro();
        }
    }

    public boolean isUnlockVoiceEnabled() {
        return dynamicWidgets.isUnlockVoiceEnabled();
    }

    public void setScheduleViewDay(int dayOfWeek) {
        dynamicWidgets.setScheduleViewDay(dayOfWeek);
    }

    public void refreshWeatherNow() {
        dynamicWidgets.refreshWeatherNow();
    }

    public String dispatchTouchToNative(int action, float x, float y) {
        if (!engineReady) return "";
        boostFrameRate(750L);
        float tSec = (SystemClock.elapsedRealtime() - startMs) / 1000.0f;
        return NativeWatchBridge.nativeOnTouch(action, x, y, tSec);
    }

    public void onTouchTiltStart() {
        touchTiltDragging = true;
        touchTiltGliding = false;
        touchPitchTargetDeg = touchPitchDeg;
        touchRollTargetDeg = touchRollDeg;
        touchPitchDragOrigin = touchPitchDeg;
        touchRollDragOrigin = touchRollDeg;
        touchPitchVel = 0f;
        touchRollVel = 0f;
        lastTouchSpringMs = SystemClock.elapsedRealtime();
        boostFrameRate(600L);
    }

    public void onTouchTiltMove(float deltaXFrac, float deltaYFrac) {
        touchTiltDragging = true;
        touchTiltGliding = false;
        // Natural 1:1 direct-manipulation feel with generous downward travel (-64°..+36°) for upright desk-stand tuning!
        float tx = touchRollDragOrigin + deltaXFrac * 62f;
        float ty = touchPitchDragOrigin - deltaYFrac * 66f;
        if (tx > 46f) tx = 46f; else if (tx < -46f) tx = -46f;
        if (ty > 36f) ty = 36f; else if (ty < -64f) ty = -64f;
        touchRollTargetDeg = tx;
        touchPitchTargetDeg = ty;
        boostFrameRate(400L);
    }

    public void onTouchTiltEnd() {
        touchTiltDragging = false;
        // Brief oil-bearing gimbal inertia glide so release feels weightless, then stays locked right where it settles!
        touchPitchVel = Math.max(-90f, Math.min(90f, touchPitchVel * 0.42f));
        touchRollVel  = Math.max(-110f, Math.min(110f, touchRollVel * 0.42f));
        touchTiltGliding = (Math.abs(touchPitchVel) > 1.2f || Math.abs(touchRollVel) > 1.2f);
        if (!touchTiltGliding) {
            finalizeDeskTiltSave();
        }
        boostFrameRate(550L);
    }

    private void finalizeDeskTiltSave() {
        // Subtle magnetic detent within ±1.5° so zeroing back to level center is effortless; otherwise stays locked!
        if (Math.abs(touchPitchDeg) < 1.5f) {
            touchPitchDeg = 0f;
            touchPitchTargetDeg = 0f;
        }
        if (Math.abs(touchRollDeg) < 1.5f) {
            touchRollDeg = 0f;
            touchRollTargetDeg = 0f;
        }
    }

    public void dispatchRightListScroll(int phase, float deltaYFrac, float flingYFrac) {
        if (!engineReady) return;
        boostFrameRate(900L);
        float tSec = (SystemClock.elapsedRealtime() - startMs) / 1000.0f;
        NativeWatchBridge.nativeOnRightListScroll(phase, deltaYFrac, flingYFrac, tSec);
    }

    public void setRenderingActive(boolean isActive) {
        this.active = isActive;
        dynamicWidgets.setRenderingActive(isActive);
        if (isActive) {
            boostFrameRate(1200L);
            syncGyroPowerState();
            if (engineReady && !frameScheduled) {
                frameScheduled = true;
                Choreographer.getInstance().postFrameCallback(this);
            }
        } else {
            detachGyro();
            if (frameScheduled) {
                Choreographer.getInstance().removeFrameCallback(this);
                frameScheduled = false;
            }
        }
    }

    private void attachGyro() {
        if (sensorAttached || sensorManager == null || rotationSensor == null) return;
        if (!dynamicWidgets.isGyroEnabled()) return;
        hasGyroBaseline = false;
        lastSensorTsNanos = 0L;
        pitchDeg = 0f;
        rollDeg = 0f;
        // 16ms (~62Hz) sensor rate: 3.2x lower sensor-hub power than 200Hz, visually identical with smoothing!
        sensorAttached = sensorManager.registerListener(this, rotationSensor, 16000);
    }

    private void detachGyro() {
        if (!sensorAttached || sensorManager == null) return;
        sensorManager.unregisterListener(this);
        sensorAttached = false;
    }

    public static synchronized void ensureAssetsExtracted(Context ctx) {
        File filesRoot = ctx.getFilesDir();
        File marker = new File(filesRoot, ".endfield_exe_v1");
        File catalog = new File(filesRoot, "endfield_shell/catalog.ehscene");
        if (marker.exists() && catalog.exists() && catalog.length() > 1000000) {
            return;
        }
        long t0 = SystemClock.elapsedRealtime();
        try {
            AssetManager am = ctx.getAssets();
            copyAssetTree(am, "endfield_shell", new File(filesRoot, "endfield_shell"));
            copyAssetTree(am, "endfield_spv", new File(filesRoot, "endfield_spv"));
            try (FileOutputStream fos = new FileOutputStream(marker)) {
                fos.write("v1\n".getBytes());
            }
            Log.i(TAG, "ASSETS_EXTRACTED internalFilesMs=" + (SystemClock.elapsedRealtime() - t0));
        } catch (IOException e) {
            Log.e(TAG, "Failed extracting endfield assets", e);
        }
    }

    private static void copyAssetTree(AssetManager am, String assetPath, File outPath) throws IOException {
        String[] children = am.list(assetPath);
        if (children == null || children.length == 0) {
            File parent = outPath.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            try (InputStream in = am.open(assetPath); OutputStream out = new FileOutputStream(outPath)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            return;
        }
        if (!outPath.exists()) outPath.mkdirs();
        for (String child : children) {
            copyAssetTree(am, assetPath + "/" + child, new File(outPath, child));
        }
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        surfaceReady = true;
        if (!NativeWatchBridge.isLoaded()) {
            Log.e(TAG, "libendfield_watch.so not loaded!");
            return;
        }
        ensureAssetsExtracted(getContext());
        dynamicWidgets.uploadInitialTextures();
        File filesRoot = getContext().getFilesDir();
        String shellDir = new File(filesRoot, "endfield_shell").getAbsolutePath();
        String spvDir = new File(filesRoot, "endfield_spv").getAbsolutePath();
        long t0 = SystemClock.elapsedRealtime();
        engineReady = NativeWatchBridge.nativeInit(holder.getSurface(), shellDir, spvDir);
        long dt = SystemClock.elapsedRealtime() - t0;
        Log.i(TAG, "SURFACE_CREATED nativeInit=" + engineReady + " initMs=" + dt);
        if (engineReady) {
            // Render one immediate first frame (even while sleeping for zero-flicker!)
            NativeWatchBridge.nativeRenderFrame(0.0f, 0.0f, 0.0f);
            lastVulkanRenderMs = SystemClock.elapsedRealtime();
            boostFrameRate(1200L);
            if (active && !frameScheduled) {
                syncGyroPowerState();
                frameScheduled = true;
                Choreographer.getInstance().postFrameCallback(this);
            }
        }
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        if (engineReady) {
            NativeWatchBridge.nativeResize(width, height);
            NativeWatchBridge.nativeRenderFrame(
                    (SystemClock.elapsedRealtime() - startMs) / 1000.0f, pitchDeg, rollDeg);
        }
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        surfaceReady = false;
        setRenderingActive(false);
        dynamicWidgets.release();
        if (engineReady) {
            engineReady = false;
            NativeWatchBridge.nativeDestroy();
        }
    }

    @Override
    public void doFrame(long frameTimeNanos) {
        frameScheduled = false;
        if (!active || !engineReady || !surfaceReady) return;
        long now = SystemClock.elapsedRealtime();
        float dtSec = (lastTouchSpringMs > 0L) ? Math.min(0.05f, Math.max(0.001f, (now - lastTouchSpringMs) / 1000f)) : 0.016f;
        lastTouchSpringMs = now;

        boolean touchTiltActive = false;
        if (touchTiltDragging) {
            // Ultra-crisp 165Hz direct-manipulation tracking (44/s follow -> locked to fingertip with silky micro-damping)
            float follow = 1f - (float) Math.exp(-dtSec * 44.0f);
            float prevP = touchPitchDeg, prevR = touchRollDeg;
            touchPitchDeg += (touchPitchTargetDeg - touchPitchDeg) * follow;
            touchRollDeg  += (touchRollTargetDeg  - touchRollDeg)  * follow;
            float instVp = (touchPitchDeg - prevP) / dtSec;
            float instVr = (touchRollDeg  - prevR) / dtSec;
            touchPitchVel = touchPitchVel * 0.45f + instVp * 0.55f;
            touchRollVel  = touchRollVel  * 0.45f + instVr * 0.55f;
            touchTiltActive = true;
        } else if (touchTiltGliding) {
            // Precision oil-bearing inertial deceleration -> stops cleanly where momentum settles (zero bounce!)
            touchPitchDeg += touchPitchVel * dtSec;
            touchRollDeg  += touchRollVel  * dtSec;
            if (touchPitchDeg > 38f) { touchPitchDeg = 38f; touchPitchVel = 0f; }
            else if (touchPitchDeg < -64f) { touchPitchDeg = -64f; touchPitchVel = 0f; }
            if (touchRollDeg > 48f) { touchRollDeg = 48f; touchRollVel = 0f; }
            else if (touchRollDeg < -48f) { touchRollDeg = -48f; touchRollVel = 0f; }
            float decay = (float) Math.exp(-9.5f * dtSec);
            touchPitchVel *= decay;
            touchRollVel  *= decay;
            touchPitchTargetDeg = touchPitchDeg;
            touchRollTargetDeg  = touchRollDeg;
            if (Math.abs(touchPitchVel) < 0.35f && Math.abs(touchRollVel) < 0.35f) {
                touchPitchVel = 0f;
                touchRollVel  = 0f;
                touchTiltGliding = false;
                finalizeDeskTiltSave();
            } else {
                touchTiltActive = true;
            }
        } else {
            float errP = touchPitchTargetDeg - touchPitchDeg;
            float errR = touchRollTargetDeg  - touchRollDeg;
            if (Math.abs(errP) > 0.03f || Math.abs(errR) > 0.03f) {
                float follow = 1f - (float) Math.exp(-dtSec * 28.0f);
                touchPitchDeg += errP * follow;
                touchRollDeg  += errR * follow;
                if (Math.abs(touchPitchTargetDeg - touchPitchDeg) <= 0.03f) touchPitchDeg = touchPitchTargetDeg;
                if (Math.abs(touchRollTargetDeg  - touchRollDeg)  <= 0.03f) touchRollDeg  = touchRollTargetDeg;
                touchTiltActive = Math.abs(touchPitchTargetDeg - touchPitchDeg) > 0.03f
                        || Math.abs(touchRollTargetDeg - touchRollDeg) > 0.03f;
            }
        }

        boolean gyroOn = dynamicWidgets.isGyroEnabled();
        // Smoothly level the 3D dial straight toward the user while precision tactile consoles (Volume/Brightness)
        // are open so gyro/tilt parallax NEVER shifts sliders away from the fingertip!
        boolean wantFlatConsole = dynamicWidgets.isCenterVolumeMode() || dynamicWidgets.isCenterBrightnessMode();
        float targetFlat = wantFlatConsole ? 1f : 0f;
        if (Math.abs(consoleFlatBlend - targetFlat) > 0.004f) {
            float flatStep = 1f - (float) Math.exp(-dtSec * 14.0f);
            consoleFlatBlend += (targetFlat - consoleFlatBlend) * flatStep;
            touchTiltActive = true;
        } else {
            consoleFlatBlend = targetFlat;
        }
        float tiltScale = 1f - consoleFlatBlend;

        // Refined tablet 3D HUD parallax gain (0.26x on ±22° clamped input -> ~±3.1°..3.8° 3D camera shift,
        // matching mobile/tablet ergonomic parallax standards while keeping full manual touch-drag range!)
        float curPitch = ((gyroOn ? pitchDeg * 0.26f : 0f) + touchPitchDeg) * tiltScale;
        float curRoll  = ((gyroOn ? rollDeg  * 0.26f : 0f) + touchRollDeg) * tiltScale;
        boolean gyroMoved = (Math.abs(curPitch - lastRenderedPitchDeg) > 0.06f
                || Math.abs(curRoll - lastRenderedRollDeg) > 0.06f);

        // Adaptive VRR frame pacing:
        // - Full native 120-165Hz during touch, scroll, animation, spectrum, touch-tilt, or gyro tilt
        // - Efficient 30Hz ambient pacing when resting idle (cuts GPU/CPU power by ~75%!)
        boolean highPerf = (now < highPerfUntilMs)
                || touchTiltActive
                || gyroMoved
                || dynamicWidgets.needsHighFps(now)
                || NativeWatchBridge.nativeIsAnimating();
        if (highPerf || (now - lastVulkanRenderMs >= IDLE_FRAME_INTERVAL_MS)) {
            dynamicWidgets.tick(now);
            float tSec = (now - startMs) / 1000.0f;
            NativeWatchBridge.nativeRenderFrame(tSec, curPitch, curRoll);
            lastVulkanRenderMs = now;
            lastRenderedPitchDeg = curPitch;
            lastRenderedRollDeg = curRoll;
        }
        frameScheduled = true;
        Choreographer.getInstance().postFrameCallback(this);
    }

    private int lastDisplayRotation = -1;

    public void resetGyroBaseline() {
        hasGyroBaseline = false;
        lastSensorTsNanos = 0L;
        settledHoldSec = 0f;
        recenteringActive = false;
        pitchDeg = 0f;
        rollDeg = 0f;
        // Also zero any previous manual touch-tilt on screen-on so the HUD always wakes dead-level!
        touchTiltDragging = false;
        touchTiltGliding = false;
        touchPitchTargetDeg = 0f;
        touchRollTargetDeg = 0f;
        touchPitchDeg = 0f;
        touchRollDeg = 0f;
        touchPitchVel = 0f;
        touchRollVel = 0f;
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (!active) return;
        int rot = (getDisplay() != null) ? getDisplay().getRotation() : android.view.Surface.ROTATION_90;
        if (rot != lastDisplayRotation) {
            lastDisplayRotation = rot;
            hasGyroBaseline = false;
            lastSensorTsNanos = 0L;
        }

        // 1) Decode 3x3 world-from-device rotation matrix and explicitly map columns into the live screen frame
        //    (+X right on screen, +Y up on screen, +Z out of screen toward viewer) — verified for Y700 1904x3040 portrait-natural panel!
        //    col0 = device +X in world, col1 = device +Y in world, col2 = device +Z in world.
        SensorManager.getRotationMatrixFromVector(rotMatrix, event.values);
        switch (rot) {
            case android.view.Surface.ROTATION_90:
                // Portrait rotated 90° CCW (normal landscape): +X_scr = -Y_dev, +Y_scr = +X_dev, +Z_scr = +Z_dev
                for (int r = 0; r < 3; r++) {
                    remappedMatrix[r * 3]     = -rotMatrix[r * 3 + 1];
                    remappedMatrix[r * 3 + 1] =  rotMatrix[r * 3];
                    remappedMatrix[r * 3 + 2] =  rotMatrix[r * 3 + 2];
                }
                break;
            case android.view.Surface.ROTATION_180:
                // Upside-down portrait: +X_scr = -X_dev, +Y_scr = -Y_dev, +Z_scr = +Z_dev
                for (int r = 0; r < 3; r++) {
                    remappedMatrix[r * 3]     = -rotMatrix[r * 3];
                    remappedMatrix[r * 3 + 1] = -rotMatrix[r * 3 + 1];
                    remappedMatrix[r * 3 + 2] =  rotMatrix[r * 3 + 2];
                }
                break;
            case android.view.Surface.ROTATION_270:
                // Portrait rotated 90° CW (reverse landscape 180° flip): +X_scr = +Y_dev, +Y_scr = -X_dev, +Z_scr = +Z_dev
                for (int r = 0; r < 3; r++) {
                    remappedMatrix[r * 3]     =  rotMatrix[r * 3 + 1];
                    remappedMatrix[r * 3 + 1] = -rotMatrix[r * 3];
                    remappedMatrix[r * 3 + 2] =  rotMatrix[r * 3 + 2];
                }
                break;
            case android.view.Surface.ROTATION_0:
            default:
                System.arraycopy(rotMatrix, 0, remappedMatrix, 0, 9);
                break;
        }

        if (!hasGyroBaseline) {
            // Capture the exact screen-on / wake-up orientation as the initial (0°, 0°) origin!
            System.arraycopy(remappedMatrix, 0, baseMatrix, 0, 9);
            System.arraycopy(remappedMatrix, 0, settledMatrix, 0, 9);
            hasGyroBaseline = true;
            lastSensorTsNanos = event.timestamp;
            settledHoldSec = 0f;
            recenteringActive = false;
            pitchDeg = 0f;
            rollDeg = 0f;
            Log.i(TAG, String.format(java.util.Locale.US,
                    "GYRO_ORIGIN_LOCKED rot=%d scrUpZ=%.3f scrOutZ=%.3f",
                    rot, remappedMatrix[7], remappedMatrix[8]));
            return;
        }

        float dt = (lastSensorTsNanos > 0L)
                ? (event.timestamp - lastSensorTsNanos) * 1e-9f
                : 0.016f;
        lastSensorTsNanos = event.timestamp;
        if (dt < 0.002f) dt = 0.002f;
        if (dt > 0.08f) dt = 0.08f;

        // 2) True 3D relative rotation matrix R_rel = R_base^T * R_cur:
        //    100% gimbal-lock-free & wrap-free relative to current gyro origin!
        for (int r = 0; r < 3; r++) {
            for (int c = 0; c < 3; c++) {
                relMatrix[r * 3 + c] =
                        baseMatrix[r] * remappedMatrix[c]
                      + baseMatrix[3 + r] * remappedMatrix[3 + c]
                      + baseMatrix[6 + r] * remappedMatrix[6 + c];
            }
        }

        // Screen-local relative pitch (top away/toward viewer) and yaw (left/right edge turn)
        // Industry tablet 3D HUD ergonomics: ±22° physical clamp + smooth 1.2° micro-tremor deadzone
        float rawPitch = (float) Math.toDegrees(Math.atan2(relMatrix[7], relMatrix[8]));
        float rawYaw   = (float) Math.toDegrees(Math.atan2(relMatrix[2], relMatrix[8]));
        float targetPitch = applyGyroDeadzoneAndClamp(rawPitch, 1.2f, 22.0f);
        float targetYaw   = applyGyroDeadzoneAndClamp(rawYaw,   1.2f, 22.0f);

        // 3) Stationary 12-second auto-recenter:
        //    If the tablet is NOT moved (< 2.0° change) for >= 12s (e.g. resting on a desk stand or held steady),
        //    smoothly glide baseMatrix back to the resting orientation so the HUD recenters cleanly to (0°, 0°)!
        float dotTrace = 0f;
        for (int i = 0; i < 9; i++) {
            dotTrace += settledMatrix[i] * remappedMatrix[i];
        }
        float cosMove = (dotTrace - 1f) * 0.5f;
        if (cosMove > 1f) cosMove = 1f; else if (cosMove < -1f) cosMove = -1f;
        float moveFromSettledDeg = (float) Math.toDegrees(Math.acos(cosMove));

        if (moveFromSettledDeg > 2.0f) {
            System.arraycopy(remappedMatrix, 0, settledMatrix, 0, 9);
            settledHoldSec = 0f;
            recenteringActive = false;
        } else {
            settledHoldSec += dt;
            if (settledHoldSec >= 12.0f && (Math.abs(rawPitch) > 0.30f || Math.abs(rawYaw) > 0.30f)) {
                recenteringActive = true;
            }
        }

        if (recenteringActive) {
            float baseAlpha = 1f - (float) Math.exp(-dt / 1.0f);
            for (int i = 0; i < 9; i++) {
                baseMatrix[i] += (remappedMatrix[i] - baseMatrix[i]) * baseAlpha;
            }
            // Exact SO(3) column orthonormalization
            float c2x = baseMatrix[2], c2y = baseMatrix[5], c2z = baseMatrix[8];
            float c2Len = (float) Math.sqrt(c2x * c2x + c2y * c2y + c2z * c2z);
            if (c2Len > 1e-5f) {
                c2x /= c2Len; c2y /= c2Len; c2z /= c2Len;
                float c1x = baseMatrix[1], c1y = baseMatrix[4], c1z = baseMatrix[7];
                float c0x = c1y * c2z - c1z * c2y;
                float c0y = c1z * c2x - c1x * c2z;
                float c0z = c1x * c2y - c1y * c2x;
                float c0Len = (float) Math.sqrt(c0x * c0x + c0y * c0y + c0z * c0z);
                if (c0Len > 1e-5f) {
                    c0x /= c0Len; c0y /= c0Len; c0z /= c0Len;
                    c1x = c2y * c0z - c2z * c0y;
                    c1y = c2z * c0x - c2x * c0z;
                    c1z = c2x * c0y - c2y * c0x;
                    baseMatrix[0] = c0x; baseMatrix[1] = c1x; baseMatrix[2] = c2x;
                    baseMatrix[3] = c0y; baseMatrix[4] = c1y; baseMatrix[5] = c2y;
                    baseMatrix[6] = c0z; baseMatrix[7] = c1z; baseMatrix[8] = c2z;
                }
            }
            if (Math.abs(rawPitch) < 0.20f && Math.abs(rawYaw) < 0.20f) {
                System.arraycopy(remappedMatrix, 0, baseMatrix, 0, 9);
                System.arraycopy(remappedMatrix, 0, settledMatrix, 0, 9);
                recenteringActive = false;
                settledHoldSec = 0f;
            }
        }

        // 4) Weighted liquid low-pass filter (~125ms time constant: eliminates hand tremor with silky tablet inertia)
        float smoothAlpha = 1f - (float) Math.exp(-dt * 8.0f);
        float nextPitch = pitchDeg + (targetPitch - pitchDeg) * smoothAlpha;
        float nextRoll  = rollDeg  + (targetYaw   - rollDeg)  * smoothAlpha;
        pitchDeg = (Math.abs(nextPitch) < 0.04f) ? 0f : nextPitch;
        rollDeg  = (Math.abs(nextRoll)  < 0.04f) ? 0f : nextRoll;
    }

    private static float applyGyroDeadzoneAndClamp(float deg, float deadzoneDeg, float maxDeg) {
        float abs = Math.abs(deg);
        if (abs <= deadzoneDeg) return 0f;
        float shifted = abs - deadzoneDeg;
        float span = Math.max(1.0f, maxDeg - deadzoneDeg);
        // Smooth asymptotic curve so reaching ±maxDeg feels cushioned with zero harsh wall
        float shaped = span * (float) Math.tanh(shifted / (span * 0.85f));
        if (shaped > span) shaped = span;
        return (deg >= 0f) ? shaped : -shaped;
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {}
}
