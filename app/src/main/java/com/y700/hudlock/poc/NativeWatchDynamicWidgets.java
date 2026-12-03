package com.y700.hudlock.poc;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.media.AudioManager;
import android.os.BatteryManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.MotionEvent;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Generates and updates all 3 dynamic HiDPI Vulkan textures natively on Android Canvas:
 * 1) Center Core Holographic Digital Clock ("desktop.center.clock", 1024x640)
 *    - Inspired by GitHub holographic HUD clocks (cyberpunk-clock-widget / HoloClock / scifi-ui-kit)
 * 2) Top-Right Notification Carousel Banner ("desktop.banner.bg/news/prgs")
 * 3) Bottom-Left Character ID Card linked to NetEase Cloud Music ("desktop.profile.avatar/background")
 */
public final class NativeWatchDynamicWidgets {
    private final Context appCtx;

    // Reusable bitmaps & buffers to avoid GC churn at 120-165 FPS
    private final Bitmap clockBmp = Bitmap.createBitmap(1024, 980, Bitmap.Config.ARGB_8888);
    private final Canvas clockCanvas = new Canvas(clockBmp);
    private final Bitmap bannerBgBmp = Bitmap.createBitmap(1206, 462, Bitmap.Config.ARGB_8888);
    private final Canvas bannerBgCanvas = new Canvas(bannerBgBmp);
    private final Bitmap bannerNewsBmp = Bitmap.createBitmap(720, 84, Bitmap.Config.ARGB_8888);
    private final Canvas bannerNewsCanvas = new Canvas(bannerNewsBmp);
    private final Bitmap bannerPrgsBmp = Bitmap.createBitmap(64, 8, Bitmap.Config.ARGB_8888);
    private final Canvas bannerPrgsCanvas = new Canvas(bannerPrgsBmp);
    private final Bitmap avatarBmp = Bitmap.createBitmap(272, 272, Bitmap.Config.ARGB_8888);
    private final Canvas avatarCanvas = new Canvas(avatarBmp);
    private final Bitmap profileBgBmp = Bitmap.createBitmap(1060, 408, Bitmap.Config.ARGB_8888);
    private final Canvas profileBgCanvas = new Canvas(profileBgBmp);
    private Bitmap blurredArtCache;
    private long blurredArtCacheVer = -1L;
    private volatile int pressedMediaBtn = 0; // 0=none, 1=prev, 2=play, 3=next
    private volatile long pressedMediaBtnUntilMs = 0L;

    private long lastClockUploadMs = 0L;
    private long lastBannerRotateMs = 0L;
    private long lastBannerVer = -1L;
    private long lastBannerRenderMs = 0L;
    private int bannerIndex = 0;
    private boolean forceBannerRefresh = true;

    // Interactive sliding carousel & finger-drag state for top-right BannerNode
    private final Object bannerLock = new Object();
    private float bannerScrollPos = 0f;       // Continuous card position (e.g. 1.35 = 35% from card 1 to card 2)
    private boolean bannerDragging = false;
    private float bannerDragStartPos = 0f;
    private float bannerDragDeltaCards = 0f;  // Positive when finger drags right (toward prev), negative when left (toward next)
    private boolean bannerAnimating = false;
    private float bannerAnimFromPos = 0f;
    private float bannerAnimToPos = 0f;
    private long bannerAnimStartMs = 0L;
    private long bannerAnimDurMs = 340L;
    private float lastRenderedBannerPos = Float.NaN;
    private int lastRenderedBannerCount = -1;
    private boolean lastRenderedBannerDragging = false;
    private List<HudNotificationListener.NoticeItem> cachedBannerNotices = java.util.Collections.emptyList();
    private String lastBannerNewsKey = null;
    private boolean bannerPrgsCleared = false;
    private volatile boolean hotHighFpsNeeded = false;

    // Reusable formatters & Date to eliminate per-frame GC churn
    private final SimpleDateFormat clockDateFmt = new SimpleDateFormat("yyyy.MM.dd  EEE", Locale.US);
    private final SimpleDateFormat bannerTimeFmt = new SimpleDateFormat("HH:mm", Locale.getDefault());
    private final Date reusableDate = new Date();

    // Synchronized incoming-message arrival state (center lower toast + top-right center-pop eviction!)
    private long lastHandledIncomingSeq = -1L;
    private HudNotificationListener.NoticeItem centerToastNotice = null;
    private long centerToastStartMs = 0L;
    private static final long CENTER_TOAST_DUR_MS = 5600L;
    private boolean bannerPopActive = false;
    private long bannerPopStartMs = 0L;
    private static final long BANNER_POP_DUR_MS = 520L;
    private HudNotificationListener.NoticeItem bannerEvictedNotice = null;
    private HudNotificationListener.NoticeItem bannerPopNewNotice = null;
    private HudNotificationListener.NoticeItem lastDisplayedBannerNotice = null;

    private long lastMediaUploadMs = 0L;
    private long lastMediaVer = -1L;
    private long lastArtVer = -1L;
    private long lastMediaDeckPruneCheckMs = 0L;
    private long lastHandledPlayingTopSeq = -1L;

    // Multi-source vertical cut-the-deck ("上下切牌式翻页") state for bottom-left Player Card
    private final Object playerDeckLock = new Object();
    private List<HudNotificationListener.MediaSnapshot> cachedMediaDeck = java.util.Collections.emptyList();
    private float playerScrollPos = 0f;
    private boolean playerDragging = false;
    private float playerDragStartPos = 0f;
    private float playerDragDeltaCards = 0f;
    private boolean playerAnimating = false;
    private float playerAnimFromPos = 0f;
    private float playerAnimToPos = 0f;
    private long playerAnimStartMs = 0L;
    private long playerAnimDurMs = 280L;
    private boolean forcePlayerRefresh = true;
    private float lastRenderedPlayerPos = Float.NaN;
    private final java.util.HashMap<Long, Bitmap> blurredArtMap = new java.util.HashMap<>();

    private int batteryPct = 100;
    private boolean batteryCharging = false;
    private long batteryChargeRemainMs = -1L;
    private float batteryWatts = 0f;
    private int batteryCurMah = 1200;
    private int batteryMaxMah = 7600;
    private int batteryVoltageMv = 3800;
    private int batteryTempDeciC = 320;
    private long lastBatteryPollMs = 0L;

    private final HudAudioSpectrum audioSpectrum;
    private final HudClassSchedule classSchedule;
    private final HudRightButtonsController rightButtons;
    private final HudWeatherService weatherService;
    private final HudTopArcRenderer topArcRenderer;
    private final HudLyricsService lyricsService;
    private final float[] specBands = new float[HudAudioSpectrum.HALF_BANDS];
    private final float[] specPeaks = new float[HudAudioSpectrum.HALF_BANDS];
    private volatile boolean renderingActive = true;

    // In-dial Holographic Timetable, Power Wheel, HUD Settings, and Lyrics+Circular-Wave modes (mutually exclusive!)
    private volatile boolean centerScheduleMode = false;
    private volatile int selectedScheduleDay = 0; // 1=Mon..5=Fri (0 = auto today)
    private long scheduleAnimStartMs = 0L;
    private float scheduleAnimFrom = 0f;
    private float scheduleAnimTo = 0f;
    private float scheduleBlend = 0f;

    private volatile boolean centerPowerMode = false;
    private long powerAnimStartMs = 0L;
    private float powerAnimFrom = 0f;
    private float powerAnimTo = 0f;
    private float powerBlend = 0f;

    // In-dial HUD Settings Panel mode (toggled by upper-left Gear icon)
    private volatile boolean centerSettingsMode = false;
    private long settingsAnimStartMs = 0L;
    private float settingsAnimFrom = 0f;
    private float settingsAnimTo = 0f;
    private float settingsBlend = 0f;

    // In-dial Holographic Synced Lyrics + 360° Circular Audio Wave mode (double-tap bottom-left Player Card!)
    private volatile boolean centerLyricsMode = false;
    private long lyricsAnimStartMs = 0L;
    private float lyricsAnimFrom = 0f;
    private float lyricsAnimTo = 0f;
    private float lyricsBlend = 0f;
    private float lyricsSmoothIdx = 0f;
    private String lastLyricsTrackKey = "";

    // In-dial Dual-Page Endfield Tactical Audio Deck (Left Slot #2 -> 音量):
    // Page 0: 4 truly independent Android hardware buses (媒体 / 铃声·通知 / 闹钟 / 通话)
    // Page 1: Master Media Console + Live Active Audio Apps Deck (网易云音乐 / 哔哩哔哩 / etc.) with cut-the-deck vertical paging!
    private volatile boolean centerVolumeMode = false;
    private long volumeAnimStartMs = 0L;
    private float volumeAnimFrom = 0f;
    private float volumeAnimTo = 0f;
    private float volumeBlend = 0f;
    private volatile int activeVolumeDragCol = -1; // 0..3 = Page 0 buses, 10 = Page 1 master media, 20..21 = Page 1 remote app vol
    private static final int VOL_GESTURE_NONE = 0;
    private static final int VOL_GESTURE_SLIDER = 1;
    private static final int VOL_GESTURE_PAGE = 2;
    private volatile int volumeGestureMode = VOL_GESTURE_NONE;
    private float volumeDownTexX = 0f;
    private float volumeDownTexY = 0f;
    private float volumeLastTexY = 0f;
    private long volumeLastMoveMs = 0L;
    private int volumePendingRow = -1;
    private int volumePageIndex = 0;         // 0 = System 4-Bus Mixer, 1 = Media Master & Active Audio Apps
    private float volumePageScrollPos = 0f;  // Continuous cut-the-deck position in [0f, 1f]
    private boolean volumePageDragging = false;
    private float volumePageDragStartPos = 0f;
    private float volumePageDragDelta = 0f;
    private float volumePageVel = 0f;
    private boolean volumePageAnimating = false;
    private float volumePageAnimFrom = 0f;
    private float volumePageAnimTo = 0f;
    private long volumePageAnimStartMs = 0L;
    private long volumePageAnimDurMs = 280L;
    private final java.util.Map<String, Bitmap> volumeAppIconCache = new java.util.LinkedHashMap<>();
    private volatile String volumeAppFlashTag = "";
    private volatile long volumeAppFlashUntilMs = 0L;
    private static final int[] MIXER_STREAMS = {
            AudioManager.STREAM_MUSIC,
            AudioManager.STREAM_RING,
            AudioManager.STREAM_ALARM,
            AudioManager.STREAM_VOICE_CALL
    };
    private static final String[] MIXER_LABELS_CN = {"媒体", "铃声·通知", "闹钟", "通话"};
    private static final String[] MIXER_LABELS_EN = {"BUS-01 MEDIA", "BUS-02 RING", "BUS-03 ALARM", "BUS-04 CALL"};
    private final int[] savedStreamVols = {6, 5, 5, 4};

    // In-dial Linear Optical Brightness Console (Left Slot #3 -> 亮度: wide horizontal precision gauge + 4 presets!)
    private volatile boolean centerBrightnessMode = false;
    private long brightnessAnimStartMs = 0L;
    private float brightnessAnimFrom = 0f;
    private float brightnessAnimTo = 0f;
    private float brightnessBlend = 0f;
    private volatile boolean brightnessAutoMode = false;
    private volatile float brightnessFrac = 0.55f;
    private volatile float windowBrightnessOverride = -1f; // -1f = follow system auto, 0.008f..1.0f = manual lockscreen luminance
    private volatile int activeBrightnessDragTarget = 0;   // 0=none, 2=wide horizontal precision slider
    private volatile boolean gyroEnabled = true;
    private volatile boolean unlockVoiceEnabled = true;
    private volatile boolean audioSpectrumEnabled = true;
    private volatile long weatherRefreshFlashUntilMs = 0L;
    private static final String HUD_PREFS_NAME = "y700_hud_prefs";
    private static final long SCHEDULE_ANIM_MS = 320L;

    public NativeWatchDynamicWidgets(Context ctx) {
        this.appCtx = ctx.getApplicationContext();
        this.audioSpectrum = new HudAudioSpectrum(this.appCtx);
        this.classSchedule = new HudClassSchedule(this.appCtx);
        this.rightButtons = new HudRightButtonsController(this.appCtx);
        this.weatherService = new HudWeatherService(this.appCtx);
        this.topArcRenderer = new HudTopArcRenderer(this.appCtx);
        this.lyricsService = new HudLyricsService(this.appCtx);
        loadHudPrefs();
    }

    private void loadHudPrefs() {
        try {
            android.content.SharedPreferences sp = appCtx.getSharedPreferences(HUD_PREFS_NAME, Context.MODE_PRIVATE);
            gyroEnabled = sp.getBoolean("gyro_enabled", true);
            unlockVoiceEnabled = sp.getBoolean("unlock_voice", true);
            audioSpectrumEnabled = sp.getBoolean("audio_spectrum", true);
            int savedAlertMode = sp.getInt("class_alert_mode", 0);
            HudClassSchedule.setSimulationMode(savedAlertMode);
        } catch (Throwable ignored) {}
    }

    private void saveHudPrefs() {
        try {
            appCtx.getSharedPreferences(HUD_PREFS_NAME, Context.MODE_PRIVATE).edit()
                    .putBoolean("gyro_enabled", gyroEnabled)
                    .putBoolean("unlock_voice", unlockVoiceEnabled)
                    .putBoolean("audio_spectrum", audioSpectrumEnabled)
                    .putInt("class_alert_mode", HudClassSchedule.getSimulationMode())
                    .apply();
        } catch (Throwable ignored) {}
    }

    public boolean isGyroEnabled() { return gyroEnabled; }
    public boolean isUnlockVoiceEnabled() { return unlockVoiceEnabled; }
    public boolean isAudioSpectrumEnabled() { return audioSpectrumEnabled; }
    public boolean isCenterSettingsMode() { return centerSettingsMode; }
    public boolean isCenterLyricsMode() { return centerLyricsMode; }
    public boolean isCenterVolumeMode() { return centerVolumeMode; }
    public boolean isCenterBrightnessMode() { return centerBrightnessMode; }
    public float getWindowBrightnessOverride() { return windowBrightnessOverride; }

    public void refreshWeatherNow() {
        weatherRefreshFlashUntilMs = SystemClock.elapsedRealtime() + 1800L;
        weatherService.maybeRefresh(true);
        lastClockUploadMs = 0L;
    }

    private void closeOtherInDialModes(long now, boolean keepSchedule, boolean keepPower,
                                       boolean keepSettings, boolean keepLyrics,
                                       boolean keepVolume, boolean keepBrightness) {
        if (!keepSchedule && centerScheduleMode) {
            float curS = evaluateScheduleBlend(now);
            centerScheduleMode = false;
            scheduleAnimFrom = curS;
            scheduleAnimTo = 0f;
            scheduleAnimStartMs = now;
            rightButtons.setScheduleViewActive(false);
        }
        if (!keepPower && centerPowerMode) {
            float curP = evaluatePowerBlend(now);
            centerPowerMode = false;
            powerAnimFrom = curP;
            powerAnimTo = 0f;
            powerAnimStartMs = now;
            topArcRenderer.updateBatteryIfNeeded(batteryPct, batteryCharging, batteryWatts, false);
        }
        if (!keepSettings && centerSettingsMode) {
            float curCfg = evaluateSettingsBlend(now);
            centerSettingsMode = false;
            settingsAnimFrom = curCfg;
            settingsAnimTo = 0f;
            settingsAnimStartMs = now;
            topArcRenderer.updateTopLeftIconsIfNeeded(false);
        }
        if (!keepLyrics && centerLyricsMode) {
            float curL = evaluateLyricsBlend(now);
            centerLyricsMode = false;
            lyricsAnimFrom = curL;
            lyricsAnimTo = 0f;
            lyricsAnimStartMs = now;
        }
        if (!keepVolume && centerVolumeMode) {
            float curV = evaluateVolumeBlend(now);
            centerVolumeMode = false;
            activeVolumeDragCol = -1;
            volumeAnimFrom = curV;
            volumeAnimTo = 0f;
            volumeAnimStartMs = now;
            rightButtons.setVolumeViewActive(false);
        }
        if (!keepBrightness && centerBrightnessMode) {
            float curB = evaluateBrightnessBlend(now);
            centerBrightnessMode = false;
            activeBrightnessDragTarget = 0;
            brightnessAnimFrom = curB;
            brightnessAnimTo = 0f;
            brightnessAnimStartMs = now;
            rightButtons.setBrightnessViewActive(false);
        }
    }

    public boolean toggleCenterScheduleMode() {
        long now = SystemClock.elapsedRealtime();
        float curS = evaluateScheduleBlend(now);
        centerScheduleMode = !centerScheduleMode;
        if (centerScheduleMode) {
            selectedScheduleDay = resolveDefaultScheduleDay();
            closeOtherInDialModes(now, true, false, false, false, false, false);
        }
        scheduleAnimFrom = curS;
        scheduleAnimTo = centerScheduleMode ? 1f : 0f;
        scheduleAnimStartMs = now;
        lastClockUploadMs = 0L;
        rightButtons.setScheduleViewActive(centerScheduleMode);
        return centerScheduleMode;
    }

    public boolean toggleCenterPowerMode() {
        long now = SystemClock.elapsedRealtime();
        float curP = evaluatePowerBlend(now);
        centerPowerMode = !centerPowerMode;
        if (centerPowerMode) {
            closeOtherInDialModes(now, false, true, false, false, false, false);
        }
        powerAnimFrom = curP;
        powerAnimTo = centerPowerMode ? 1f : 0f;
        powerAnimStartMs = now;
        lastClockUploadMs = 0L;
        pollBattery(true);
        topArcRenderer.updateBatteryIfNeeded(batteryPct, batteryCharging, batteryWatts, centerPowerMode);
        return centerPowerMode;
    }

    public boolean toggleCenterSettingsMode() {
        long now = SystemClock.elapsedRealtime();
        float curCfg = evaluateSettingsBlend(now);
        centerSettingsMode = !centerSettingsMode;
        if (centerSettingsMode) {
            closeOtherInDialModes(now, false, false, true, false, false, false);
        }
        settingsAnimFrom = curCfg;
        settingsAnimTo = centerSettingsMode ? 1f : 0f;
        settingsAnimStartMs = now;
        lastClockUploadMs = 0L;
        topArcRenderer.updateTopLeftIconsIfNeeded(centerSettingsMode);
        return centerSettingsMode;
    }

    public boolean toggleCenterLyricsMode() {
        long now = SystemClock.elapsedRealtime();
        float curL = evaluateLyricsBlend(now);
        centerLyricsMode = !centerLyricsMode;
        if (centerLyricsMode) {
            closeOtherInDialModes(now, false, false, false, true, false, false);
            HudNotificationListener.MediaSnapshot m = HudNotificationListener.getMediaSnapshot();
            if (m != null && m.active) {
                lyricsService.syncForTrack(m.title, m.artist);
            }
        }
        lyricsAnimFrom = curL;
        lyricsAnimTo = centerLyricsMode ? 1f : 0f;
        lyricsAnimStartMs = now;
        lastClockUploadMs = 0L;
        return centerLyricsMode;
    }

    public boolean toggleCenterVolumeMode() {
        long now = SystemClock.elapsedRealtime();
        float curV = evaluateVolumeBlend(now);
        centerVolumeMode = !centerVolumeMode;
        activeVolumeDragCol = -1;
        volumeGestureMode = VOL_GESTURE_NONE;
        volumePageDragging = false;
        volumePendingRow = -1;
        if (centerVolumeMode) {
            closeOtherInDialModes(now, false, false, false, false, true, false);
        }
        volumeAnimFrom = curV;
        volumeAnimTo = centerVolumeMode ? 1f : 0f;
        volumeAnimStartMs = now;
        lastClockUploadMs = 0L;
        rightButtons.setVolumeViewActive(centerVolumeMode);
        return centerVolumeMode;
    }

    private float evaluateVolumePagePos(long nowMs) {
        if (volumePageDragging) {
            return volumePageScrollPos;
        }
        if (volumePageAnimating) {
            float t = (volumePageAnimDurMs > 0L)
                    ? Math.max(0f, Math.min(1f, (nowMs - volumePageAnimStartMs) / (float) volumePageAnimDurMs))
                    : 1f;
            float ease = 1f - (1f - t) * (1f - t) * (1f - t);
            volumePageScrollPos = volumePageAnimFrom + (volumePageAnimTo - volumePageAnimFrom) * ease;
            if (t >= 1f) {
                volumePageScrollPos = volumePageAnimTo;
                volumePageAnimating = false;
            }
        }
        return volumePageScrollPos;
    }

    private void animateVolumePageTo(int targetPage) {
        int clamped = Math.max(0, Math.min(1, targetPage));
        long now = SystemClock.elapsedRealtime();
        float cur = evaluateVolumePagePos(now);
        volumePageIndex = clamped;
        volumePageDragging = false;
        volumePageDragDelta = 0f;
        volumePageAnimFrom = cur;
        volumePageAnimTo = (float) clamped;
        volumePageAnimStartMs = now;
        float dist = Math.abs(volumePageAnimTo - cur);
        volumePageAnimDurMs = Math.max(180L, Math.min(300L, Math.round(190f + dist * 110f)));
        volumePageAnimating = (dist > 0.002f);
        if (!volumePageAnimating) {
            volumePageScrollPos = volumePageAnimTo;
        }
        lastClockUploadMs = 0L;
    }

    public boolean toggleCenterBrightnessMode() {
        long now = SystemClock.elapsedRealtime();
        float curB = evaluateBrightnessBlend(now);
        centerBrightnessMode = !centerBrightnessMode;
        activeBrightnessDragTarget = 0;
        if (centerBrightnessMode) {
            syncSystemBrightnessSnapshot();
            closeOtherInDialModes(now, false, false, false, false, false, true);
        }
        brightnessAnimFrom = curB;
        brightnessAnimTo = centerBrightnessMode ? 1f : 0f;
        brightnessAnimStartMs = now;
        lastClockUploadMs = 0L;
        rightButtons.setBrightnessViewActive(centerBrightnessMode);
        return centerBrightnessMode;
    }

    private float evaluateVolumeBlend(long nowMs) {
        if (volumeAnimStartMs <= 0L) {
            volumeBlend = centerVolumeMode ? 1f : 0f;
            return volumeBlend;
        }
        float t = Math.max(0f, Math.min(1f, (nowMs - volumeAnimStartMs) / (float) SCHEDULE_ANIM_MS));
        float ease = 1f - (1f - t) * (1f - t) * (1f - t);
        volumeBlend = volumeAnimFrom + (volumeAnimTo - volumeAnimFrom) * ease;
        return volumeBlend;
    }

    private float evaluateBrightnessBlend(long nowMs) {
        if (brightnessAnimStartMs <= 0L) {
            brightnessBlend = centerBrightnessMode ? 1f : 0f;
            return brightnessBlend;
        }
        float t = Math.max(0f, Math.min(1f, (nowMs - brightnessAnimStartMs) / (float) SCHEDULE_ANIM_MS));
        float ease = 1f - (1f - t) * (1f - t) * (1f - t);
        brightnessBlend = brightnessAnimFrom + (brightnessAnimTo - brightnessAnimFrom) * ease;
        return brightnessBlend;
    }

    private void syncSystemBrightnessSnapshot() {
        try {
            int mode = Settings.System.getInt(appCtx.getContentResolver(),
                    Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
            brightnessAutoMode = (mode == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC);
            int cur = Settings.System.getInt(appCtx.getContentResolver(),
                    Settings.System.SCREEN_BRIGHTNESS, 100);
            // Perceptual gamma mapping (gamma = 2.2) matching Android SystemUI brightness slider ergonomics
            float linear = Math.max(0.004f, Math.min(1f, cur / 255f));
            brightnessFrac = Math.max(0.03f, Math.min(1f, (float) Math.pow(linear, 1.0 / 2.2)));
            if (brightnessAutoMode) {
                windowBrightnessOverride = -1f;
            }
        } catch (Throwable ignored) {}
    }

    private void applyManualBrightness(float frac) {
        float clamped = Math.max(0.03f, Math.min(1f, frac));
        float linear = Math.max(0.008f, Math.min(1f, (float) Math.pow(clamped, 2.2)));
        brightnessAutoMode = false;
        brightnessFrac = clamped;
        windowBrightnessOverride = linear;
        try {
            if (Settings.System.canWrite(appCtx)) {
                Settings.System.putInt(appCtx.getContentResolver(),
                        Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
                int val = Math.max(2, Math.min(255, Math.round(linear * 255f)));
                Settings.System.putInt(appCtx.getContentResolver(),
                        Settings.System.SCREEN_BRIGHTNESS, val);
            }
        } catch (Throwable ignored) {}
        lastClockUploadMs = 0L;
    }

    private void applyAutoBrightnessToggle() {
        boolean nextAuto = !brightnessAutoMode;
        brightnessAutoMode = nextAuto;
        if (nextAuto) {
            windowBrightnessOverride = -1f;
            try {
                if (Settings.System.canWrite(appCtx)) {
                    Settings.System.putInt(appCtx.getContentResolver(),
                            Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC);
                }
            } catch (Throwable ignored) {}
        } else {
            applyManualBrightness(brightnessFrac);
            return;
        }
        lastClockUploadMs = 0L;
    }

    /**
     * Intent-locked touch & gesture controller for the Dual-Page Cut-the-Deck Endfield Audio Console:
     * - NEVER jumps a slider on ACTION_DOWN; waits for clear horizontal vs vertical intent!
     * - Vertical swipe inside deck (y: 210..744) performs buttery cut-the-deck flip between Page 0 & Page 1.
     * - Horizontal drag locks strictly onto the starting slider row with zero dead zone up to right edge.
     * - Clean single taps trigger header tabs, dedicated speaker mute pods, ±1 step buttons, app play/pause/skip, or presets.
     */
    public boolean handleVolumeDialTouch(int action, float texX, float texY) {
        if (!centerVolumeMode) return false;
        long now = SystemClock.elapsedRealtime();
        final float deckHeightTex = 460f;
        // Page 0 geometry: 4 bus rows (y0=224, rowH=94, step=106, track=326..740, scrub zone=314..848)
        final float p0RowStartY = 224f;
        final float p0RowStepY = 106f;
        final float p0TrackLeft = 326f;
        final float p0TrackRight = 740f;
        // Page 1 geometry: Master Media fader (y: 310..396, track=270..754, scrub zone=262..760)
        final float p1TrackLeft = 270f;
        final float p1TrackRight = 754f;

        if (action == MotionEvent.ACTION_DOWN) {
            activeVolumeDragCol = -1;
            volumeGestureMode = VOL_GESTURE_NONE;
            volumeDownTexX = texX;
            volumeDownTexY = texY;
            volumeLastTexY = texY;
            volumeLastMoveMs = now;
            volumePageVel = 0f;
            volumePendingRow = -1;

            // Identify candidate slider row ONLY (do NOT mutate volume yet until horizontal drag or clean tap!)
            if (volumePageIndex == 0) {
                if (texY >= 218f && texY <= 644f && texX >= 314f && texX <= 848f) {
                    int row = (int) Math.floor((texY - p0RowStartY + 6f) / p0RowStepY);
                    if (row >= 0 && row < MIXER_STREAMS.length) {
                        volumePendingRow = row;
                    }
                }
            } else {
                if (texY >= 306f && texY <= 402f && texX >= 262f && texX <= 760f) {
                    volumePendingRow = 10; // Master Media fader
                } else if (texY >= 444f && texY <= 648f && texX >= 278f && texX <= 582f) {
                    int appIdx = (texY < 548f) ? 0 : 1;
                    List<HudNotificationListener.MediaSnapshot> apps = resolveMixerMediaApps();
                    if (appIdx < apps.size()) {
                        int[] volInfo = HudNotificationListener.getSessionVolumeInfo(apps.get(appIdx).packageName);
                        if (volInfo != null && volInfo[3] > 0) {
                            volumePendingRow = 20 + appIdx; // Independent remote session volume bar
                        }
                    }
                }
            }
            return true;
        } else if (action == MotionEvent.ACTION_MOVE) {
            float dx = texX - volumeDownTexX;
            float dy = texY - volumeDownTexY;
            float absDx = Math.abs(dx);
            float absDy = Math.abs(dy);

            if (volumeGestureMode == VOL_GESTURE_NONE) {
                // Disambiguate vertical page swipe vs horizontal slider drag after crisp 14px slop
                boolean inDeckArea = (volumeDownTexY >= 205f && volumeDownTexY <= 748f);
                if (inDeckArea && absDy > 20f && absDy > absDx * 1.25f) {
                    volumeGestureMode = VOL_GESTURE_PAGE;
                    volumePageDragging = true;
                    volumePageAnimating = false;
                    volumePageDragStartPos = evaluateVolumePagePos(now);
                    volumeDownTexY = texY; // Re-anchor for zero initial jump
                    volumeLastTexY = texY;
                    volumeLastMoveMs = now;
                    activeVolumeDragCol = -1;
                } else if (volumePendingRow >= 0 && absDx > 11f && absDx >= absDy * 0.9f) {
                    volumeGestureMode = VOL_GESTURE_SLIDER;
                    activeVolumeDragCol = volumePendingRow;
                }
            }

            if (volumeGestureMode == VOL_GESTURE_PAGE) {
                long dtMs = Math.max(1L, now - volumeLastMoveMs);
                float instVel = (-(texY - volumeLastTexY) / deckHeightTex) / (dtMs / 1000f);
                volumePageVel = volumePageVel * 0.45f + instVel * 0.55f;
                volumeLastTexY = texY;
                volumeLastMoveMs = now;

                float rawDelta = -(texY - volumeDownTexY) / deckHeightTex; // Swipe UP -> +delta -> Page 1
                float target = volumePageDragStartPos + rawDelta;
                // Gentle rubber-band past ends [0, 1]
                if (target < 0f) target = target * 0.28f;
                else if (target > 1f) target = 1f + (target - 1f) * 0.28f;
                volumePageDragDelta = target - volumePageDragStartPos;
                volumePageScrollPos = target;
                lastClockUploadMs = 0L;
                return true;
            } else if (volumeGestureMode == VOL_GESTURE_SLIDER) {
                applyVolumeDragTarget(activeVolumeDragCol, texX, p0TrackLeft, p0TrackRight, p1TrackLeft, p1TrackRight);
                return true;
            }
            return true;
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            int finishedMode = volumeGestureMode;
            int pendingRow = volumePendingRow;
            volumeGestureMode = VOL_GESTURE_NONE;
            volumePendingRow = -1;
            activeVolumeDragCol = -1;

            if (finishedMode == VOL_GESTURE_PAGE) {
                int origin = Math.round(volumePageDragStartPos);
                int target = origin;
                if (action != MotionEvent.ACTION_CANCEL) {
                    if (volumePageDragDelta > 0.20f || volumePageVel > 0.70f) {
                        target = Math.min(1, origin + 1);
                    } else if (volumePageDragDelta < -0.20f || volumePageVel < -0.70f) {
                        target = Math.max(0, origin - 1);
                    }
                }
                animateVolumePageTo(target);
                return true;
            }
            if (finishedMode == VOL_GESTURE_SLIDER || action == MotionEvent.ACTION_CANCEL) {
                lastClockUploadMs = 0L;
                return true;
            }

            // ---- Clean Single Tap Dispatch (guaranteed zero drag conflict!) ----
            // 1) Top Mode Tabs (y: 138..212) -> switch smoothly between Page 0 & Page 1
            if (texY >= 138f && texY <= 212f) {
                if (texX >= 232f && texX <= 510f) {
                    animateVolumePageTo(0);
                    return true;
                } else if (texX >= 514f && texX <= 792f) {
                    animateVolumePageTo(1);
                    return true;
                }
            }
            // 2) Bottom Close Pill (y: 744..832, x: 300..724)
            if (texY >= 744f && texY <= 832f && texX >= 300f && texX <= 724f) {
                toggleCenterVolumeMode();
                return true;
            }

            if (volumePageIndex == 0) {
                // Page 0: Left dedicated Speaker Mute Pod (x: 180..312, y: 218..644)
                if (texY >= 218f && texY <= 644f && texX >= 180f && texX <= 312f) {
                    int row = (int) Math.floor((texY - p0RowStartY + 6f) / p0RowStepY);
                    if (row >= 0 && row < MIXER_STREAMS.length) {
                        toggleMixerChannelMute(row);
                        return true;
                    }
                }
                // Page 0: Tap directly on slider track -> clean jump to tapped level!
                if (pendingRow >= 0 && pendingRow < MIXER_STREAMS.length) {
                    setMixerChannelByX(pendingRow, texX, p0TrackLeft, p0TrackRight);
                    return true;
                }
                // Page 0: Bottom 3 tactical preset buttons (y: 656..734)
                if (texY >= 656f && texY <= 734f) {
                    if (texX >= 182f && texX <= 398f) {
                        toggleAllNonAlarmMute();
                        return true;
                    } else if (texX >= 404f && texX <= 620f) {
                        applyMixerPreset(0.50f, 0.50f, 0.60f, 0.60f);
                        return true;
                    } else if (texX >= 626f && texX <= 842f) {
                        applyMixerPreset(1.00f, 0.80f, 0.85f, 0.85f);
                        return true;
                    }
                }
            } else {
                // Page 1: Master Media Speaker Mute icon (x: 184..280, y: 224..304)
                if (texY >= 224f && texY <= 304f && texX >= 184f && texX <= 310f) {
                    toggleMixerChannelMute(0);
                    return true;
                }
                // Page 1: Master Media [-] and [+] exact hardware step buttons (y: 306..398)
                if (texY >= 306f && texY <= 398f) {
                    if (texX >= 186f && texX <= 262f) {
                        nudgeMediaVolume(-1);
                        return true;
                    } else if (texX >= 760f && texX <= 838f) {
                        nudgeMediaVolume(+1);
                        return true;
                    } else if (pendingRow == 10) {
                        setMixerChannelByX(0, texX, p1TrackLeft, p1TrackRight);
                        return true;
                    }
                }
                // Page 1: Active Audio Apps Cards (y: 444..648) -> Prev / Play-Pause / Next per app!
                if (texY >= 444f && texY <= 648f && texX >= 186f && texX <= 840f) {
                    int appIdx = (texY < 548f) ? 0 : 1;
                    List<HudNotificationListener.MediaSnapshot> apps = resolveMixerMediaApps();
                    if (appIdx < apps.size()) {
                        HudNotificationListener.MediaSnapshot app = apps.get(appIdx);
                        if (texX >= 586f && texX <= 666f) {
                            HudNotificationListener.skipPrevious(app.packageName);
                            flashVolumeAppButton(app.packageName + ":prev");
                            return true;
                        } else if (texX >= 668f && texX <= 752f) {
                            HudNotificationListener.togglePlayPause(appCtx, app.packageName);
                            flashVolumeAppButton(app.packageName + ":play");
                            return true;
                        } else if (texX >= 754f && texX <= 838f) {
                            HudNotificationListener.skipNext(app.packageName);
                            flashVolumeAppButton(app.packageName + ":next");
                            return true;
                        } else if (pendingRow == 20 + appIdx) {
                            applyRemoteAppVolumeByX(app.packageName, texX, 282f, 574f);
                            return true;
                        } else if (texX >= 186f && texX <= 276f) {
                            // Tap app icon -> quick toggle play/pause for that app
                            HudNotificationListener.togglePlayPause(appCtx, app.packageName);
                            flashVolumeAppButton(app.packageName + ":play");
                            return true;
                        }
                    }
                }
                // Page 1: Bottom 2 Action Buttons (y: 656..734)
                if (texY >= 656f && texY <= 734f) {
                    if (texX >= 182f && texX <= 510f) {
                        openSystemVolumePanel();
                        return true;
                    } else if (texX >= 516f && texX <= 842f) {
                        toggleMixerChannelMute(0);
                        return true;
                    }
                }
            }
            return true;
        }
        return false;
    }

    private void applyVolumeDragTarget(int dragCol, float texX,
                                       float p0TrackLeft, float p0TrackRight,
                                       float p1TrackLeft, float p1TrackRight) {
        if (dragCol >= 0 && dragCol < MIXER_STREAMS.length) {
            setMixerChannelByX(dragCol, texX, p0TrackLeft, p0TrackRight);
        } else if (dragCol == 10) {
            setMixerChannelByX(0, texX, p1TrackLeft, p1TrackRight);
        } else if (dragCol >= 20 && dragCol <= 21) {
            int appIdx = dragCol - 20;
            List<HudNotificationListener.MediaSnapshot> apps = resolveMixerMediaApps();
            if (appIdx < apps.size()) {
                applyRemoteAppVolumeByX(apps.get(appIdx).packageName, texX, 282f, 574f);
            }
        }
    }

    private void applyRemoteAppVolumeByX(String pkg, float texX, float left, float right) {
        int[] info = HudNotificationListener.getSessionVolumeInfo(pkg);
        if (info == null || info[3] <= 0) return;
        float frac = Math.max(0f, Math.min(1f, (texX - left) / (right - left)));
        int target = Math.round(frac * info[3]);
        HudNotificationListener.setSessionVolume(pkg, target);
        lastClockUploadMs = 0L;
    }

    private void nudgeMediaVolume(int deltaStep) {
        try {
            AudioManager am = (AudioManager) appCtx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            int stream = AudioManager.STREAM_MUSIC;
            int max = Math.max(1, am.getStreamMaxVolume(stream));
            int min = (android.os.Build.VERSION.SDK_INT >= 28) ? am.getStreamMinVolume(stream) : 0;
            int cur = am.getStreamVolume(stream);
            int next = Math.max(min, Math.min(max, cur + deltaStep));
            if (next != cur) {
                am.setStreamVolume(stream, next, 0);
                if (next > min) savedStreamVols[0] = next;
                rightButtons.forceRefresh();
            }
            lastClockUploadMs = 0L;
        } catch (Throwable ignored) {}
    }

    private void openSystemVolumePanel() {
        try {
            AudioManager am = (AudioManager) appCtx.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_SAME, AudioManager.FLAG_SHOW_UI);
            }
        } catch (Throwable ignored) {}
        lastClockUploadMs = 0L;
    }

    private void flashVolumeAppButton(String tag) {
        volumeAppFlashTag = tag;
        volumeAppFlashUntilMs = SystemClock.elapsedRealtime() + 260L;
        lastClockUploadMs = 0L;
    }

    private List<HudNotificationListener.MediaSnapshot> resolveMixerMediaApps() {
        List<HudNotificationListener.MediaSnapshot> deck = HudNotificationListener.getMediaDeckSnapshot();
        List<HudNotificationListener.MediaSnapshot> out = new java.util.ArrayList<>();
        boolean hasBili = false;
        if (deck != null) {
            for (HudNotificationListener.MediaSnapshot s : deck) {
                if (s == null) continue;
                out.add(s);
                if (s.packageName != null && s.packageName.contains("bilibili")) hasBili = true;
                if (out.size() >= 2) break;
            }
        }
        // Keep Bilibili immediately accessible as slot #2 standby if installed and only NetEase is currently active
        if (out.size() < 2 && !hasBili) {
            String biliPkg = "tv.danmaku.bilibilihd";
            try {
                appCtx.getPackageManager().getPackageInfo(biliPkg, 0);
                out.add(new HudNotificationListener.MediaSnapshot(
                        false, false, false, biliPkg, "BILIBILI",
                        "哔哩哔哩 · 待机", "点击播放键快捷唤醒", "", 0L, 0L, 0L, null, 0L));
            } catch (Throwable ignored) {}
        }
        return out;
    }

    private Bitmap getVolumeAppIcon(String pkg) {
        if (pkg == null || pkg.isEmpty()) return null;
        Bitmap cached = volumeAppIconCache.get(pkg);
        if (cached != null && !cached.isRecycled()) return cached;
        try {
            android.graphics.drawable.Drawable d = appCtx.getPackageManager().getApplicationIcon(pkg);
            if (d != null) {
                Bitmap b = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888);
                Canvas cv = new Canvas(b);
                d.setBounds(0, 0, 96, 96);
                d.draw(cv);
                volumeAppIconCache.put(pkg, b);
                return b;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private String resolveAudioOutputRouteLabel(AudioManager am) {
        if (am == null) return "SPEAKER 扬声器";
        try {
            android.media.AudioDeviceInfo[] devs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
            if (devs != null) {
                for (android.media.AudioDeviceInfo d : devs) {
                    int t = d.getType();
                    if (t == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                            || t == android.media.AudioDeviceInfo.TYPE_BLE_HEADSET
                            || t == android.media.AudioDeviceInfo.TYPE_BLE_SPEAKER) {
                        CharSequence pn = d.getProductName();
                        if (pn != null && pn.length() > 0 && pn.length() <= 14) {
                            return "BT · " + pn;
                        }
                        return "BT 蓝牙音频";
                    }
                }
                for (android.media.AudioDeviceInfo d : devs) {
                    int t = d.getType();
                    if (t == android.media.AudioDeviceInfo.TYPE_USB_HEADSET
                            || t == android.media.AudioDeviceInfo.TYPE_USB_DEVICE) {
                        return "USB 音频";
                    }
                    if (t == android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET
                            || t == android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES) {
                        return "WIRED 耳机";
                    }
                }
            }
        } catch (Throwable ignored) {}
        return "SPEAKER 扬声器";
    }

    private void ensureNormalRingerForStream(AudioManager am, int stream, int targetVol) {
        if (targetVol > 0 && (stream == AudioManager.STREAM_RING || stream == AudioManager.STREAM_NOTIFICATION)) {
            try {
                if (am.getRingerMode() != AudioManager.RINGER_MODE_NORMAL) {
                    am.setRingerMode(AudioManager.RINGER_MODE_NORMAL);
                }
            } catch (Throwable ignored) {}
        }
    }

    private void setMixerChannelByX(int row, float texX, float trackLeft, float trackRight) {
        try {
            AudioManager am = (AudioManager) appCtx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            int stream = MIXER_STREAMS[row];
            int max = Math.max(1, am.getStreamMaxVolume(stream));
            int min = (android.os.Build.VERSION.SDK_INT >= 28) ? am.getStreamMinVolume(stream) : 0;
            float frac = Math.max(0f, Math.min(1f, (texX - trackLeft) / (trackRight - trackLeft)));
            int target = Math.max(min, Math.min(max, Math.round(min + frac * (max - min))));
            ensureNormalRingerForStream(am, stream, target);
            if (am.getStreamVolume(stream) != target) {
                am.setStreamVolume(stream, target, 0);
                if (target > min) savedStreamVols[row] = target;
                rightButtons.forceRefresh();
            }
            lastClockUploadMs = 0L;
        } catch (Throwable ignored) {}
    }

    private void toggleMixerChannelMute(int col) {
        try {
            AudioManager am = (AudioManager) appCtx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            int stream = MIXER_STREAMS[col];
            int max = Math.max(1, am.getStreamMaxVolume(stream));
            int min = (android.os.Build.VERSION.SDK_INT >= 28) ? am.getStreamMinVolume(stream) : 0;
            int cur = am.getStreamVolume(stream);
            if (cur > min) {
                savedStreamVols[col] = cur;
                am.setStreamVolume(stream, min, 0);
            } else {
                int restore = Math.max(min + 1, Math.min(max, savedStreamVols[col] > min ? savedStreamVols[col] : Math.max(1, max / 2)));
                ensureNormalRingerForStream(am, stream, restore);
                am.setStreamVolume(stream, restore, 0);
            }
            rightButtons.forceRefresh();
            lastClockUploadMs = 0L;
        } catch (Throwable ignored) {}
    }

    private void toggleAllNonAlarmMute() {
        try {
            AudioManager am = (AudioManager) appCtx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            int[] cols = {0, 1}; // Media & Ring/Notif (keeps Alarm & Call safe!)
            boolean anyOn = false;
            for (int col : cols) {
                if (am.getStreamVolume(MIXER_STREAMS[col]) > 0) anyOn = true;
            }
            for (int col : cols) {
                int stream = MIXER_STREAMS[col];
                int max = Math.max(1, am.getStreamMaxVolume(stream));
                if (anyOn) {
                    int cur = am.getStreamVolume(stream);
                    if (cur > 0) savedStreamVols[col] = cur;
                    am.setStreamVolume(stream, 0, 0);
                } else {
                    int restore = Math.max(1, Math.min(max, savedStreamVols[col] > 0 ? savedStreamVols[col] : Math.max(1, max / 2)));
                    ensureNormalRingerForStream(am, stream, restore);
                    am.setStreamVolume(stream, restore, 0);
                }
            }
            rightButtons.forceRefresh();
            lastClockUploadMs = 0L;
        } catch (Throwable ignored) {}
    }

    private void applyMixerPreset(float... fracs) {
        try {
            AudioManager am = (AudioManager) appCtx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            int n = Math.min(MIXER_STREAMS.length, fracs.length);
            for (int i = 0; i < n; i++) {
                int stream = MIXER_STREAMS[i];
                int max = Math.max(1, am.getStreamMaxVolume(stream));
                int min = (android.os.Build.VERSION.SDK_INT >= 28) ? am.getStreamMinVolume(stream) : 0;
                int val = Math.max(min, Math.min(max, Math.round(min + fracs[i] * (max - min))));
                ensureNormalRingerForStream(am, stream, val);
                am.setStreamVolume(stream, val, 0);
                if (val > min) savedStreamVols[i] = val;
            }
            rightButtons.forceRefresh();
            lastClockUploadMs = 0L;
        } catch (Throwable ignored) {}
    }

    /**
     * Handles live tap & horizontal drag inside the In-Dial Linear Optical Brightness Console (ZERO circular drag!).
     * - Giant horizontal Endfield brightness bar (x: 176..848, y: 426..548)
     * - Mode pill tap (y: 348..404) toggles Auto/Manual
     * - 4 preset pills (y: 590..672) + Close pill (y: 714..788)
     */
    public boolean handleBrightnessDialTouch(int action, float texX, float texY) {
        if (!centerBrightnessMode) return false;
        final float barLeft = 176f;
        final float barRight = 848f;

        if (action == MotionEvent.ACTION_DOWN) {
            activeBrightnessDragTarget = 0;
            // Giant horizontal brightness slider (generous vertical grab zone y: 412..562)
            if (texY >= 412f && texY <= 562f && texX >= 152f && texX <= 872f) {
                activeBrightnessDragTarget = 2;
                float frac = Math.max(0.03f, Math.min(1f, (texX - barLeft) / (barRight - barLeft)));
                applyManualBrightness(frac);
                return true;
            }
            return true;
        } else if (action == MotionEvent.ACTION_MOVE) {
            if (activeBrightnessDragTarget == 2) {
                float frac = Math.max(0.03f, Math.min(1f, (texX - barLeft) / (barRight - barLeft)));
                applyManualBrightness(frac);
                return true;
            }
            return true;
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            boolean wasDragging = (activeBrightnessDragTarget != 0);
            activeBrightnessDragTarget = 0;
            if (action == MotionEvent.ACTION_CANCEL || wasDragging) {
                lastClockUploadMs = 0L;
                return true;
            }
            // Tap Auto/Manual badge under big percentage (y: 342..406, x: 370..654)
            if (texY >= 342f && texY <= 406f && texX >= 370f && texX <= 654f) {
                applyAutoBrightnessToggle();
                return true;
            }
            // 4 Tactical Preset Pills (y: 586..676, x: 186..838)
            if (texY >= 586f && texY <= 676f && texX >= 186f && texX <= 838f) {
                int idx = (int) Math.floor((texX - 192f) / 160f);
                if (idx == 0) {
                    applyAutoBrightnessToggle();
                } else if (idx == 1) {
                    applyManualBrightness(0.15f);
                } else if (idx == 2) {
                    applyManualBrightness(0.50f);
                } else if (idx == 3) {
                    applyManualBrightness(0.95f);
                }
                return true;
            }
            // Bottom Close Pill (y: 710..796, x: 320..704)
            if (texX >= 320f && texX <= 704f && texY >= 710f && texY <= 796f) {
                toggleCenterBrightnessMode();
                return true;
            }
            return true;
        }
        return false;
    }

    private float evaluateLyricsBlend(long nowMs) {
        if (lyricsAnimStartMs <= 0L) {
            lyricsBlend = centerLyricsMode ? 1f : 0f;
            return lyricsBlend;
        }
        float t = Math.max(0f, Math.min(1f, (nowMs - lyricsAnimStartMs) / (float) SCHEDULE_ANIM_MS));
        float ease = 1f - (1f - t) * (1f - t) * (1f - t);
        lyricsBlend = lyricsAnimFrom + (lyricsAnimTo - lyricsAnimFrom) * ease;
        return lyricsBlend;
    }

    /**
     * Handles touch inside the central Watch dial when HUD Settings mode is open.
     * Coordinates are in clockBmp pixel space (0..1024 x 0..980).
     * Returns: 0 = outside interactive controls, 1 = toggled/handled in-place,
     *          2 = open Android System Settings, 3 = open Notification Access Settings.
     */
    public int handleSettingsDialTap(float texX, float texY) {
        if (!centerSettingsMode) return 0;
        // 5 settings rows: x in [190, 834], y0 = 232, rowH = 80, step = 94
        if (texX >= 190f && texX <= 834f && texY >= 224f && texY <= 696f) {
            int row = (int) Math.floor((texY - 228f) / 94f);
            if (row == 0) {
                gyroEnabled = !gyroEnabled;
                saveHudPrefs();
                lastClockUploadMs = 0L;
                return 1;
            } else if (row == 1) {
                unlockVoiceEnabled = !unlockVoiceEnabled;
                saveHudPrefs();
                lastClockUploadMs = 0L;
                return 1;
            } else if (row == 2) {
                audioSpectrumEnabled = !audioSpectrumEnabled;
                if (!audioSpectrumEnabled) audioSpectrum.setActive(false);
                saveHudPrefs();
                lastClockUploadMs = 0L;
                return 1;
            } else if (row == 3) {
                int cur = HudClassSchedule.getSimulationMode();
                int next = (cur == 0) ? 1 : (cur == 1 ? 2 : (cur == 2 ? -1 : 0));
                HudClassSchedule.setSimulationMode(next);
                saveHudPrefs();
                lastClockUploadMs = 0L;
                return 1;
            } else if (row == 4) {
                refreshWeatherNow();
                return 1;
            }
        }
        // Bottom 2-button action bar: y in [706, 788]
        if (texY >= 706f && texY <= 788f) {
            if (texX >= 236f && texX <= 504f) {
                return 2; // Open Android System Settings
            }
            if (texX >= 520f && texX <= 788f) {
                return 3; // Open Notification Listener Settings
            }
        }
        // Bottom Close Settings pill: y in [798, 876], x in [324, 700]
        if (texX >= 324f && texX <= 700f && texY >= 798f && texY <= 876f) {
            toggleCenterSettingsMode();
            return 1;
        }
        return 0;
    }

    private float evaluateSettingsBlend(long nowMs) {
        if (settingsAnimStartMs <= 0L) {
            settingsBlend = centerSettingsMode ? 1f : 0f;
            return settingsBlend;
        }
        float t = Math.max(0f, Math.min(1f, (nowMs - settingsAnimStartMs) / (float) SCHEDULE_ANIM_MS));
        float ease = 1f - (1f - t) * (1f - t) * (1f - t);
        settingsBlend = settingsAnimFrom + (settingsAnimTo - settingsAnimFrom) * ease;
        return settingsBlend;
    }

    public boolean isCenterPowerMode() {
        return centerPowerMode;
    }

    public boolean isCenterScheduleMode() {
        return centerScheduleMode;
    }

    public void setScheduleViewDay(int dayOfWeek) {
        if (dayOfWeek < 1 || dayOfWeek > 5) return;
        selectedScheduleDay = dayOfWeek;
        lastClockUploadMs = 0L;
    }

    private int resolveDefaultScheduleDay() {
        Calendar cal = Calendar.getInstance();
        int dowCal = cal.get(Calendar.DAY_OF_WEEK);
        int dow = (dowCal == Calendar.SUNDAY) ? 7 : (dowCal - 1);
        return (dow >= 1 && dow <= 5) ? dow : 1;
    }

    private float evaluateScheduleBlend(long nowMs) {
        if (scheduleAnimStartMs <= 0L) {
            scheduleBlend = centerScheduleMode ? 1f : 0f;
            return scheduleBlend;
        }
        float t = Math.max(0f, Math.min(1f, (nowMs - scheduleAnimStartMs) / (float) SCHEDULE_ANIM_MS));
        float ease = 1f - (1f - t) * (1f - t) * (1f - t);
        scheduleBlend = scheduleAnimFrom + (scheduleAnimTo - scheduleAnimFrom) * ease;
        return scheduleBlend;
    }

    private float evaluatePowerBlend(long nowMs) {
        if (powerAnimStartMs <= 0L) {
            powerBlend = centerPowerMode ? 1f : 0f;
            return powerBlend;
        }
        float t = Math.max(0f, Math.min(1f, (nowMs - powerAnimStartMs) / (float) SCHEDULE_ANIM_MS));
        float ease = 1f - (1f - t) * (1f - t) * (1f - t);
        powerBlend = powerAnimFrom + (powerAnimTo - powerAnimFrom) * ease;
        return powerBlend;
    }

    public HudRightButtonsController getRightButtonsController() {
        return rightButtons;
    }

    public HudClassSchedule getClassSchedule() {
        return classSchedule;
    }

    public void setRenderingActive(boolean active) {
        this.renderingActive = active;
        if (!active) {
            audioSpectrum.setActive(false);
        }
    }

    public void release() {
        audioSpectrum.release();
        rightButtons.release();
    }

    public void flashMediaControl(int btnId) {
        pressedMediaBtn = btnId;
        pressedMediaBtnUntilMs = SystemClock.elapsedRealtime() + 220L;
        lastMediaUploadMs = 0L;
    }

    private Bitmap loadAssetBitmap(String path) {
        try (InputStream is = appCtx.getAssets().open(path)) {
            return BitmapFactory.decodeStream(is);
        } catch (Exception ignored) {
            return null;
        }
    }

    public void uploadInitialTextures() {
        pollBattery(true);
        lastClockUploadMs = 0L;
        lastBannerVer = -1L;
        lastBannerRotateMs = SystemClock.elapsedRealtime();
        lastMediaVer = -1L;
        lastArtVer = -1L;
        forceBannerRefresh = true;
        if (lastHandledIncomingSeq < 0L) {
            lastHandledIncomingSeq = HudNotificationListener.getLatestIncomingSeq();
        }
        rightButtons.uploadAllInitial();
        topArcRenderer.resetDirty();
        topArcRenderer.updateTopLeftIconsIfNeeded(centerSettingsMode);
        weatherService.maybeRefresh(false);
        topArcRenderer.updateWeatherIfNeeded(weatherService.getSnapshot());
        topArcRenderer.updateBatteryIfNeeded(batteryPct, batteryCharging, batteryWatts, centerPowerMode);
        // Clear legacy PageTabList texture ONCE at startup (never waste bandwidth re-uploading every frame!)
        bannerPrgsCanvas.drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR);
        uploadBitmap("desktop.banner.prgs", bannerPrgsBmp);
        bannerPrgsCleared = true;
        lastBannerNewsKey = null;
        tick(SystemClock.elapsedRealtime());
    }

    public HudNotificationListener.NoticeItem getActiveCenterToastNotice() {
        synchronized (bannerLock) {
            if (centerToastNotice == null) return null;
            long age = SystemClock.elapsedRealtime() - centerToastStartMs;
            return (age >= 0L && age < CENTER_TOAST_DUR_MS) ? centerToastNotice : null;
        }
    }

    public void nextBannerCard() {
        slideBannerBy(1);
    }

    public HudNotificationListener.NoticeItem getCurrentBannerNotice() {
        List<HudNotificationListener.NoticeItem> notices = HudNotificationListener.getNoticesSnapshot();
        if (notices.isEmpty()) return null;
        int idx;
        synchronized (bannerLock) {
            float pos = evaluateBannerScrollPosLocked(SystemClock.elapsedRealtime());
            idx = Math.floorMod(Math.round(pos), notices.size());
        }
        return notices.get(idx);
    }

    private int getEffectiveBannerCount() {
        List<HudNotificationListener.NoticeItem> list = cachedBannerNotices;
        if (list == null || list.isEmpty()) {
            list = HudNotificationListener.getNoticesSnapshot();
            cachedBannerNotices = list;
        }
        return !list.isEmpty() ? list.size() : 3;
    }

    public boolean needsHighFps(long nowMs) {
        if (hotHighFpsNeeded) return true;
        synchronized (bannerLock) {
            if (bannerDragging || bannerAnimating || bannerPopActive) return true;
            if (centerToastNotice != null && (nowMs - centerToastStartMs) < CENTER_TOAST_DUR_MS) return true;
        }
        synchronized (playerDeckLock) {
            if (playerDragging || playerAnimating) return true;
        }
        return false;
    }

    public int getMediaDeckCount() {
        List<HudNotificationListener.MediaSnapshot> deck = HudNotificationListener.getMediaDeckSnapshot();
        synchronized (playerDeckLock) {
            cachedMediaDeck = deck;
            return deck.size();
        }
    }

    public HudNotificationListener.MediaSnapshot getDisplayedMediaSnapshot() {
        List<HudNotificationListener.MediaSnapshot> deck = HudNotificationListener.getMediaDeckSnapshot();
        if (deck.isEmpty()) return HudNotificationListener.getMediaSnapshot();
        int idx;
        synchronized (playerDeckLock) {
            cachedMediaDeck = deck;
            float pos = evaluatePlayerScrollPosLocked(SystemClock.elapsedRealtime());
            idx = (deck.size() <= 1) ? 0 : Math.floorMod(Math.round(pos), deck.size());
        }
        return deck.get(idx);
    }

    public String getDisplayedMediaPackage() {
        HudNotificationListener.MediaSnapshot s = getDisplayedMediaSnapshot();
        return s != null ? s.packageName : HudNotificationListener.PKG_NETEASE;
    }

    public void onPlayerDragStart() {
        long now = SystemClock.elapsedRealtime();
        synchronized (playerDeckLock) {
            float cur = evaluatePlayerScrollPosLocked(now);
            playerScrollPos = cur;
            playerDragStartPos = cur;
            playerDragDeltaCards = 0f;
            playerDragging = true;
            playerAnimating = false;
            forcePlayerRefresh = true;
        }
    }

    /**
     * @param deltaCards Vertical finger drag divided by player card height.
     *                   Negative = dragged UP (flips top card up, revealing next source underneath).
     *                   Positive = dragged DOWN (pulls previous source down).
     */
    public void onPlayerDragMove(float deltaCards) {
        synchronized (playerDeckLock) {
            if (!playerDragging) {
                float cur = evaluatePlayerScrollPosLocked(SystemClock.elapsedRealtime());
                playerDragStartPos = cur;
                playerDragging = true;
                playerAnimating = false;
            }
            float clamped = deltaCards;
            if (Math.abs(clamped) > 0.90f) {
                float sign = Math.signum(clamped);
                clamped = sign * (0.90f + (Math.abs(clamped) - 0.90f) * 0.25f);
            }
            clamped = Math.max(-1.15f, Math.min(1.15f, clamped));
            playerDragDeltaCards = clamped;
            playerScrollPos = playerDragStartPos - clamped;
            forcePlayerRefresh = true;
        }
    }

    public void onPlayerDragEnd(float velocityCardsPerSec, boolean cancelled) {
        long now = SystemClock.elapsedRealtime();
        int deckSize = getMediaDeckCount();
        synchronized (playerDeckLock) {
            float cur = playerScrollPos;
            int originIdx = Math.round(playerDragStartPos);
            int targetIdx = originIdx;
            if (!cancelled && deckSize > 1) {
                if (playerDragDeltaCards < -0.20f || velocityCardsPerSec < -0.80f) {
                    targetIdx = originIdx + 1;
                } else if (playerDragDeltaCards > 0.20f || velocityCardsPerSec > 0.80f) {
                    targetIdx = originIdx - 1;
                }
            }
            playerDragging = false;
            playerDragDeltaCards = 0f;
            playerAnimFromPos = cur;
            playerAnimToPos = (float) targetIdx;
            playerAnimStartMs = now;
            float dist = Math.abs(playerAnimToPos - cur);
            playerAnimDurMs = Math.max(180L, Math.min(320L, Math.round(190f + dist * 130f)));
            playerAnimating = (dist > 0.002f);
            if (!playerAnimating) playerScrollPos = (float) targetIdx;
            forcePlayerRefresh = true;
        }
    }

    private float evaluatePlayerScrollPosLocked(long nowMs) {
        if (playerDragging) return playerScrollPos;
        if (playerAnimating) {
            float t = playerAnimDurMs > 0 ? Math.max(0f, Math.min(1f, (nowMs - playerAnimStartMs) / (float) playerAnimDurMs)) : 1f;
            float ease = 1f - (1f - t) * (1f - t) * (1f - t);
            playerScrollPos = playerAnimFromPos + (playerAnimToPos - playerAnimFromPos) * ease;
            if (t >= 1f) {
                playerScrollPos = playerAnimToPos;
                playerAnimating = false;
                forcePlayerRefresh = true;
            }
        }
        return playerScrollPos;
    }

    public void slideBannerBy(int deltaStep) {
        if (getEffectiveBannerCount() <= 1) return; // Single page: stay rock-steady, never scroll/flash!
        long now = SystemClock.elapsedRealtime();
        synchronized (bannerLock) {
            bannerDragging = false;
            bannerDragDeltaCards = 0f;
            float current = evaluateBannerScrollPosLocked(now);
            int targetIdx = Math.round(current) + deltaStep;
            bannerIndex = targetIdx;
            bannerAnimFromPos = current;
            bannerAnimToPos = (float) targetIdx;
            bannerAnimStartMs = now;
            bannerAnimDurMs = 340L;
            bannerAnimating = true;
            lastBannerRotateMs = now;
            forceBannerRefresh = true;
        }
    }

    public void onBannerDragStart() {
        long now = SystemClock.elapsedRealtime();
        synchronized (bannerLock) {
            float current = evaluateBannerScrollPosLocked(now);
            bannerScrollPos = current;
            bannerDragStartPos = current;
            bannerDragDeltaCards = 0f;
            bannerDragging = true;
            bannerAnimating = false;
            lastBannerRotateMs = now;
            forceBannerRefresh = true;
        }
    }

    /**
     * @param deltaCards Horizontal finger displacement divided by banner pixel width.
     *                   Negative = finger dragged left (reveals next card on right).
     *                   Positive = finger dragged right (reveals previous card on left).
     */
    public void onBannerDragMove(float deltaCards) {
        long now = SystemClock.elapsedRealtime();
        synchronized (bannerLock) {
            if (!bannerDragging) {
                float current = evaluateBannerScrollPosLocked(now);
                bannerDragStartPos = current;
                bannerDragging = true;
                bannerAnimating = false;
            }
            // Soft elastic resistance past +/- 0.92 cards so dragging feels tactile & never teleports
            float clamped = deltaCards;
            if (Math.abs(clamped) > 0.92f) {
                float sign = Math.signum(clamped);
                float extra = Math.abs(clamped) - 0.92f;
                clamped = sign * (0.92f + extra * 0.25f);
            }
            clamped = Math.max(-1.18f, Math.min(1.18f, clamped));
            bannerDragDeltaCards = clamped;
            bannerScrollPos = bannerDragStartPos - clamped;
            lastBannerRotateMs = now;
        }
    }

    /**
     * @param velocityCardsPerSec Horizontal finger velocity in cards/sec (negative = flicked left -> next card).
     * @param cancelled           True if gesture was cancelled (always spring back to origin).
     */
    public void onBannerDragEnd(float velocityCardsPerSec, boolean cancelled) {
        long now = SystemClock.elapsedRealtime();
        int pageCount = getEffectiveBannerCount();
        synchronized (bannerLock) {
            float current = bannerScrollPos;
            int originIdx = Math.round(bannerDragStartPos);
            int targetIdx = originIdx;
            if (!cancelled && pageCount > 1) {
                // Swipe left (dragDelta < 0 or flick left) -> next card (+1)
                // Swipe right (dragDelta > 0 or flick right) -> prev card (-1)
                if (bannerDragDeltaCards < -0.22f || velocityCardsPerSec < -0.85f) {
                    targetIdx = originIdx + 1;
                } else if (bannerDragDeltaCards > 0.22f || velocityCardsPerSec > 0.85f) {
                    targetIdx = originIdx - 1;
                }
            }
            bannerDragging = false;
            bannerDragDeltaCards = 0f;
            bannerIndex = targetIdx;
            bannerAnimFromPos = current;
            bannerAnimToPos = (float) targetIdx;
            bannerAnimStartMs = now;
            float dist = Math.abs(bannerAnimToPos - current);
            bannerAnimDurMs = Math.max(180L, Math.min(340L, Math.round(210f + dist * 140f)));
            bannerAnimating = (dist > 0.002f);
            if (!bannerAnimating) {
                bannerScrollPos = (float) targetIdx;
            }
            lastBannerRotateMs = now;
            forceBannerRefresh = true;
        }
    }

    private float evaluateBannerScrollPosLocked(long nowMs) {
        if (bannerDragging) {
            return bannerScrollPos;
        }
        if (bannerAnimating) {
            float t = bannerAnimDurMs > 0 ? Math.max(0f, Math.min(1f, (nowMs - bannerAnimStartMs) / (float) bannerAnimDurMs)) : 1f;
            // Smooth cubic ease-out: 1 - (1 - t)^3
            float ease = 1f - (1f - t) * (1f - t) * (1f - t);
            bannerScrollPos = bannerAnimFromPos + (bannerAnimToPos - bannerAnimFromPos) * ease;
            if (t >= 1f) {
                bannerScrollPos = bannerAnimToPos;
                bannerAnimating = false;
                forceBannerRefresh = true; // Guarantee final crisp resting frame always uploads!
            }
        }
        return bannerScrollPos;
    }

    public void tick(long nowMs) {
        pollBattery(false);
        rightButtons.tick(nowMs);
        weatherService.maybeRefresh(false);
        topArcRenderer.updateTopLeftIconsIfNeeded(centerSettingsMode);
        topArcRenderer.updateWeatherIfNeeded(weatherService.getSnapshot());
        topArcRenderer.updateBatteryIfNeeded(batteryPct, batteryCharging, batteryWatts, centerPowerMode);

        // 0) Detect fresh incoming notification -> simultaneously fire:
        //    (a) Center lower Endfield incoming toast (red-circled zone below telemetry strip)
        //    (b) Top-right banner center-pop eviction (pops out from center, bumping out current card!)
        long inSeq = HudNotificationListener.getLatestIncomingSeq();
        if (lastHandledIncomingSeq < 0L) {
            lastHandledIncomingSeq = inSeq;
        } else if (inSeq != lastHandledIncomingSeq) {
            lastHandledIncomingSeq = inSeq;
            HudNotificationListener.NoticeItem fresh = HudNotificationListener.getLatestIncomingNotice();
            if (fresh != null) {
                synchronized (bannerLock) {
                    centerToastNotice = fresh;
                    centerToastStartMs = nowMs;

                    bannerEvictedNotice = lastDisplayedBannerNotice;
                    bannerPopNewNotice = fresh;
                    bannerPopActive = true;
                    bannerPopStartMs = nowMs;

                    bannerDragging = false;
                    bannerAnimating = false;
                    bannerIndex = 0;
                    bannerScrollPos = 0f;
                    lastBannerRotateMs = nowMs;
                    forceBannerRefresh = true;
                }
                if (unlockVoiceEnabled) {
                    HudAudioEngine.playNotificationArrived(appCtx, inSeq);
                }
                lastClockUploadMs = 0L; // Force immediate center-toast frame
            }
        }

        // 1) Center Holographic Digital Clock + Top Class Alert Box + 60-Bar Audio Spectrum + Lower Incoming Toast:
        //    60Hz (16ms) whenever class alert is active, music is playing, spectrum is settling, or toast is visible!
        HudNotificationListener.MediaSnapshot mediaNow = getDisplayedMediaSnapshot();
        HudClassSchedule.ClassAlertSnapshot classAlert = classSchedule.evaluate(nowMs);
        if (centerLyricsMode && mediaNow != null && mediaNow.active) {
            lyricsService.syncForTrack(mediaNow.title, mediaNow.artist);
        }
        boolean effectiveMusic = (audioSpectrumEnabled || centerLyricsMode || centerVolumeMode) && mediaNow.playing;
        audioSpectrum.setActive(renderingActive && effectiveMusic);
        boolean toastActive = false;
        synchronized (bannerLock) {
            if (centerToastNotice != null) {
                long age = nowMs - centerToastStartMs;
                if (age >= CENTER_TOAST_DUR_MS) {
                    centerToastNotice = null;
                    lastClockUploadMs = 0L; // Clean final clear frame
                } else {
                    toastActive = true;
                }
            }
        }
        boolean spectrumActive = effectiveMusic || audioSpectrum.getSpectrumBlend() > 0.008f;
        boolean classAlertActive = (classAlert.level != HudClassSchedule.AlertLevel.NONE);
        float schedBlendNow = evaluateScheduleBlend(nowMs);
        float powerBlendNow = evaluatePowerBlend(nowMs);
        float settingsBlendNow = evaluateSettingsBlend(nowMs);
        float lyricsBlendNow = evaluateLyricsBlend(nowMs);
        float volumeBlendNow = evaluateVolumeBlend(nowMs);
        float brightnessBlendNow = evaluateBrightnessBlend(nowMs);
        boolean modeCrossfading = (schedBlendNow > 0.004f && schedBlendNow < 0.996f)
                || (powerBlendNow > 0.004f && powerBlendNow < 0.996f)
                || (settingsBlendNow > 0.004f && settingsBlendNow < 0.996f)
                || (lyricsBlendNow > 0.004f && lyricsBlendNow < 0.996f)
                || (volumeBlendNow > 0.004f && volumeBlendNow < 0.996f)
                || (brightnessBlendNow > 0.004f && brightnessBlendNow < 0.996f);
        boolean activeConsoleDrag = (activeVolumeDragCol >= 0 || activeBrightnessDragTarget != 0
                || volumePageDragging || volumePageAnimating || volumeGestureMode != VOL_GESTURE_NONE
                || (nowMs < volumeAppFlashUntilMs));
        boolean powerWaveActive = (powerBlendNow > 0.01f);
        boolean lyricsWaveActive = (lyricsBlendNow > 0.01f);
        hotHighFpsNeeded = (toastActive || spectrumActive || modeCrossfading || activeConsoleDrag || (lyricsWaveActive && mediaNow.playing));

        // Smart power-optimized Canvas upload intervals (avoids wasteful 240 MB/s 60Hz redraws during idle/alerts!):
        // - 60Hz (16ms): active mode crossfade, live slider drag, live music spectrum, active lyrics wave, or incoming toast
        // - 30Hz (33ms): full-dial Power Wheel wave or paused Lyrics idle breathing
        // - 8Hz (125ms): class alert countdown / subtle pulse
        // - 4Hz (250ms): idle digital clock / schedule / settings / mixer / brightness
        long clockInterval;
        if (toastActive || spectrumActive || modeCrossfading || activeConsoleDrag || (lyricsWaveActive && mediaNow.playing)) {
            clockInterval = 16L;
        } else if (powerWaveActive || lyricsWaveActive) {
            clockInterval = 33L;
        } else if (classAlertActive) {
            clockInterval = 125L;
        } else {
            clockInterval = 250L;
        }
        if (nowMs - lastClockUploadMs >= clockInterval) {
            lastClockUploadMs = nowMs;
            renderHoloClock(nowMs, effectiveMusic, mediaNow, classAlert,
                    schedBlendNow, powerBlendNow, settingsBlendNow, lyricsBlendNow, volumeBlendNow, brightnessBlendNow);
            uploadBitmap("desktop.center.clock", clockBmp);
        }

        // 2) Top-Right Notification Carousel Banner: smooth sliding + live drag + center-pop eviction!
        long nVer = HudNotificationListener.getNoticesVersion();
        if (nVer != lastBannerVer || lastRenderedBannerCount < 0) {
            cachedBannerNotices = HudNotificationListener.getNoticesSnapshot();
        }
        int activeBannerCount = !cachedBannerNotices.isEmpty() ? cachedBannerNotices.size() : 3;
        float scrollPos;
        boolean draggingNow;
        boolean popActiveNow = false;
        float popProgress = 1f;
        HudNotificationListener.NoticeItem evictedSnap = null;
        HudNotificationListener.NoticeItem popNewSnap = null;
        boolean needBannerUpload = false;
        synchronized (bannerLock) {
            if (nVer != lastBannerVer) {
                lastBannerVer = nVer;
                // Keep current continuous scroll position instead of snapping back to card 0 on silent updates!
                forceBannerRefresh = true;
            }
            if (activeBannerCount <= 1 && !bannerDragging && !bannerAnimating) {
                // Single-page lock: keep strictly anchored at 0.0 (never drift or sawtooth-flash!)
                if (Math.abs(bannerScrollPos) > 0.0001f || bannerIndex != 0) {
                    bannerScrollPos = 0f;
                    bannerIndex = 0;
                    forceBannerRefresh = true;
                }
            }
            if (lastBannerRotateMs <= 0L) {
                lastBannerRotateMs = nowMs;
            }
            if (!bannerDragging && !bannerAnimating && !bannerPopActive
                    && activeBannerCount > 1
                    && (nowMs - lastBannerRotateMs >= 4500L)) {
                bannerAnimFromPos = bannerScrollPos;
                bannerIndex = Math.round(bannerScrollPos) + 1;
                bannerAnimToPos = (float) bannerIndex;
                bannerAnimStartMs = nowMs;
                bannerAnimDurMs = 460L;
                bannerAnimating = true;
                lastBannerRotateMs = nowMs;
                forceBannerRefresh = true;
            }

            if (bannerPopActive) {
                float p = (nowMs - bannerPopStartMs) / (float) BANNER_POP_DUR_MS;
                if (p >= 1f) {
                    bannerPopActive = false;
                    bannerEvictedNotice = null;
                    bannerPopNewNotice = null;
                    forceBannerRefresh = true;
                } else {
                    popActiveNow = true;
                    popProgress = Math.max(0f, Math.min(1f, p));
                    evictedSnap = bannerEvictedNotice;
                    popNewSnap = bannerPopNewNotice;
                }
            }

            scrollPos = evaluateBannerScrollPosLocked(nowMs);
            draggingNow = bannerDragging;

            boolean posChanged = Float.isNaN(lastRenderedBannerPos) || Math.abs(scrollPos - lastRenderedBannerPos) > 0.0015f;
            boolean stateChanged = forceBannerRefresh || (draggingNow != lastRenderedBannerDragging)
                    || (activeBannerCount != lastRenderedBannerCount);
            if (stateChanged || ((posChanged || popActiveNow) && (nowMs - lastBannerRenderMs >= 16L))) {
                needBannerUpload = true;
                forceBannerRefresh = false;
                lastBannerRenderMs = nowMs;
                lastRenderedBannerPos = scrollPos;
                lastRenderedBannerDragging = draggingNow;
                lastRenderedBannerCount = activeBannerCount;
            }
        }
        if (needBannerUpload) {
            boolean newsDirty = renderNotificationBanner(cachedBannerNotices, scrollPos, draggingNow,
                    popActiveNow, popProgress, evictedSnap, popNewSnap);
            uploadBitmap("desktop.banner.bg", bannerBgBmp);
            if (newsDirty) {
                uploadBitmap("desktop.banner.news", bannerNewsBmp);
            }
            if (!bannerPrgsCleared) {
                uploadBitmap("desktop.banner.prgs", bannerPrgsBmp);
                bannerPrgsCleared = true;
            }
        }

        // 3) Bottom-Left Multi-Source Cut-the-Deck Player Card:
        //    - Actively playing source automatically jumps to top (e.g., Bilibili while playing)
        //    - Swipe up/down to cut-the-deck flip between active sources (e.g., Bilibili <-> NetEase)
        //    - Paused non-NetEase sources auto-expire after 90s -> reverts cleanly to NetEase Tier-1 card!
        if (nowMs - lastMediaDeckPruneCheckMs >= 2000L) {
            lastMediaDeckPruneCheckMs = nowMs;
            HudNotificationListener.getMediaDeckSnapshot(); // Triggers paused non-NetEase 90s auto-prune
        }
        long mVer = HudNotificationListener.getMediaVersion();
        long topPlaySeq = HudNotificationListener.getPlayingTopSeq();
        List<HudNotificationListener.MediaSnapshot> deckNow;
        if (mVer != lastMediaVer || cachedMediaDeck.isEmpty()) {
            deckNow = HudNotificationListener.getMediaDeckSnapshot();
        } else {
            deckNow = cachedMediaDeck;
        }
        float pScrollPos;
        boolean pDragging;
        boolean needPlayerUpload = false;
        boolean flashActive = (pressedMediaBtn != 0 && nowMs <= pressedMediaBtnUntilMs);
        boolean flashJustEnded = (pressedMediaBtn != 0 && nowMs > pressedMediaBtnUntilMs);
        if (flashJustEnded) pressedMediaBtn = 0;

        synchronized (playerDeckLock) {
            cachedMediaDeck = deckNow;
            int deckSize = deckNow.size();
            if (lastHandledPlayingTopSeq < 0L) {
                lastHandledPlayingTopSeq = topPlaySeq;
            } else if (topPlaySeq != lastHandledPlayingTopSeq) {
                // A new source (e.g., Bilibili) just started playing -> smoothly flip deck to top card (0)!
                lastHandledPlayingTopSeq = topPlaySeq;
                if (!playerDragging) {
                    float cur = evaluatePlayerScrollPosLocked(nowMs);
                    int modCur = (deckSize > 0) ? Math.floorMod(Math.round(cur), deckSize) : 0;
                    if (modCur != 0) {
                        playerAnimFromPos = cur;
                        playerAnimToPos = Math.round(cur) + (deckSize - modCur);
                        playerAnimStartMs = nowMs;
                        playerAnimDurMs = 300L;
                        playerAnimating = true;
                    } else {
                        playerScrollPos = 0f;
                        playerAnimating = false;
                    }
                    forcePlayerRefresh = true;
                }
            }
            if (deckSize <= 1 && !playerDragging && !playerAnimating) {
                if (Math.abs(playerScrollPos) > 0.0001f) {
                    playerScrollPos = 0f;
                    forcePlayerRefresh = true;
                }
            }
            pScrollPos = evaluatePlayerScrollPosLocked(nowMs);
            pDragging = playerDragging;

            int shownIdx = (deckSize <= 1) ? 0 : Math.floorMod(Math.round(pScrollPos), deckSize);
            HudNotificationListener.MediaSnapshot shownMedia = deckNow.get(shownIdx);
            boolean posChanged = Float.isNaN(lastRenderedPlayerPos) || Math.abs(pScrollPos - lastRenderedPlayerPos) > 0.0015f;
            boolean periodicPlay = shownMedia.playing && (nowMs - lastMediaUploadMs >= 360L);
            boolean animFrame = (posChanged || pDragging || playerAnimating) && (nowMs - lastMediaUploadMs >= 16L);
            if (mVer != lastMediaVer || forcePlayerRefresh || flashActive || flashJustEnded
                    || periodicPlay || animFrame || lastMediaUploadMs == 0L) {
                needPlayerUpload = true;
                forcePlayerRefresh = false;
                lastMediaVer = mVer;
                lastMediaUploadMs = nowMs;
                lastRenderedPlayerPos = pScrollPos;
            }
        }
        if (needPlayerUpload && !deckNow.isEmpty()) {
            int shownIdx = (deckNow.size() <= 1) ? 0 : Math.floorMod(Math.round(pScrollPos), deckNow.size());
            HudNotificationListener.MediaSnapshot shownMedia = deckNow.get(shownIdx);
            if (shownMedia.artVersion != lastArtVer || lastArtVer < 0) {
                lastArtVer = shownMedia.artVersion;
                renderMusicAvatar(shownMedia);
                uploadBitmap("desktop.profile.avatar", avatarBmp);
            }
            renderMusicProfileCardDeck(deckNow, pScrollPos, pDragging, nowMs);
            uploadBitmap("desktop.profile.background", profileBgBmp);
        }
    }

    private void pollBattery(boolean force) {
        long now = SystemClock.elapsedRealtime();
        if (!force && now - lastBatteryPollMs < 10000L) return;
        lastBatteryPollMs = now;
        try {
            Intent bi = appCtx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            int voltageMv = 4000;
            if (bi != null) {
                int lv = bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int sc = bi.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                if (lv >= 0 && sc > 0) batteryPct = Math.round(lv * 100f / sc);
                int st = bi.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                batteryCharging = (st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL);
                int v = bi.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 3800);
                if (v > 1000) {
                    voltageMv = v;
                    batteryVoltageMv = v;
                }
                int t = bi.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 320);
                if (t > 0) batteryTempDeciC = t;
            }
            BatteryManager bm = (BatteryManager) appCtx.getSystemService(Context.BATTERY_SERVICE);
            if (bm != null) {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                    batteryChargeRemainMs = batteryCharging ? bm.computeChargeTimeRemaining() : -1L;
                }
                int curUa = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
                if (curUa != Integer.MIN_VALUE && curUa != 0) {
                    float amps = Math.abs(curUa) / (Math.abs(curUa) > 10000 ? 1_000_000f : 1000f);
                    batteryWatts = amps * (voltageMv / 1000f);
                }
                int ccUah = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER);
                if (ccUah > 0) {
                    batteryCurMah = Math.round(ccUah / 1000f);
                    if (batteryPct >= 10) {
                        int est = Math.round(batteryCurMah * 100f / batteryPct);
                        if (est >= 4500 && est <= 12000) {
                            batteryMaxMah = Math.max(batteryCurMah, (est + 50) / 100 * 100);
                        }
                    }
                } else {
                    batteryCurMah = Math.round(batteryMaxMah * (batteryPct / 100f));
                }
            }
        } catch (Exception ignored) {}
    }

    private static ByteBuffer sharedRawBuf = null;
    private static final java.util.HashMap<String, byte[]> flipBufCache = new java.util.HashMap<>();

    private static void uploadBitmap(String id, Bitmap bmp) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int bytes = w * h * 4;
        if (sharedRawBuf == null || sharedRawBuf.capacity() < bytes) {
            sharedRawBuf = ByteBuffer.allocate(bytes);
        }
        sharedRawBuf.clear();
        sharedRawBuf.limit(bytes);
        bmp.copyPixelsToBuffer(sharedRawBuf);
        byte[] src = sharedRawBuf.array();
        byte[] flip = flipBufCache.get(id);
        if (flip == null || flip.length != bytes) {
            flip = new byte[bytes];
            flipBufCache.put(id, flip);
        }
        int rowBytes = w * 4;
        for (int y = 0; y < h; y++) {
            System.arraycopy(src, y * rowBytes, flip, (h - 1 - y) * rowBytes, rowBytes);
        }
        NativeWatchBridge.nativeRegisterTexture(id, w, h, flip);
    }

    // =========================================================================
    // 1. CENTER HOLOGRAPHIC DIGITAL CLOCK (1024 x 640, transparent radial field)
    // =========================================================================
    private static final int[] SEG_MASK = {
            0b1110111, // 0: a,b,c,e,f,g
            0b0100100, // 1: c,f
            0b1011101, // 2: a,c,d,e,g
            0b1101101, // 3: a,c,d,f,g
            0b0101110, // 4: b,c,d,f
            0b1101011, // 5: a,b,d,f,g
            0b1111011, // 6: a,b,d,e,f,g
            0b0100101, // 7: a,c,f
            0b1111111, // 8: all
            0b1101111  // 9: a,b,c,d,f,g
    };

    private void renderHoloClock(long nowMs, boolean musicPlaying, HudNotificationListener.MediaSnapshot media,
                                 HudClassSchedule.ClassAlertSnapshot classAlert,
                                 float schedBlend, float powerBlend, float settingsBlend, float lyricsBlend,
                                 float volumeBlend, float brightnessBlend) {
        Canvas c = clockCanvas;
        int w = clockBmp.getWidth();
        int h = clockBmp.getHeight();
        c.drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR);

        // Fade top class alert & lower incoming toast smoothly away while any full-dial view is open
        float fullDialCover = Math.min(1f, powerBlend + settingsBlend + lyricsBlend + volumeBlend + brightnessBlend);
        float nonFullDialWeight = Math.max(0f, 1f - fullDialCover);
        if (nonFullDialWeight > 0.005f) {
            int npAlpha = Math.round(nonFullDialWeight * 255f);
            int topLayer = (npAlpha < 255) ? c.saveLayerAlpha(0f, 0f, w, 210f, npAlpha) : -1;
            // Top-Center Independent Endfield Class Alert Box (y = 32 .. 186, sits cleanly above HOLO-SYNC!)
            drawTopClassAlertBox(c, w, nowMs, classAlert);
            if (topLayer >= 0) c.restoreToCount(topLayer);
        }

        final float dialCx = w * 0.5f;
        final float dialCy = h * 0.502f; // 492px dead-center inside central Watch ring

        // Translate down by +200px so the center clock, 60-bar spectrum, schedule, and bottom incoming toast stay at their EXACT pixels!
        c.save();
        c.translate(0f, 200f);

        // Soft Endfield-matched holographic radial mist inside dial core
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        float clockH = 640f;
        p.setShader(new RadialGradient(w * 0.5f, clockH * 0.50f, w * 0.44f,
                new int[]{Color.argb(34, 92, 162, 184), Color.argb(14, 255, 230, 0), Color.TRANSPARENT},
                new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP));
        c.drawCircle(w * 0.5f, clockH * 0.50f, w * 0.44f, p);
        p.setShader(null);

        float clockWeight = Math.max(0f, 1f - Math.min(1f, schedBlend + powerBlend + settingsBlend + lyricsBlend + volumeBlend + brightnessBlend));
        if (clockWeight > 0.005f) {
            int clockAlpha = Math.round(clockWeight * 255f);
            c.save();
            if (clockWeight < 0.996f) {
                // Smooth depth contraction as Clock yields to an in-dial module
                float s = 0.88f + 0.12f * clockWeight;
                c.scale(s, s, w * 0.5f, 292f);
            }
            int layer = (clockAlpha < 255) ? c.saveLayerAlpha(0f, 0f, w, 610f, clockAlpha) : -1;
            drawCenterClockCore(c, w, nowMs, musicPlaying);
            if (layer >= 0) c.restoreToCount(layer);
            c.restore();
        }

        if (schedBlend > 0.005f) {
            int schedAlpha = Math.round(schedBlend * 255f);
            c.save();
            if (schedBlend < 0.996f) {
                float s = 0.90f + 0.10f * schedBlend;
                c.translate(0f, (1f - schedBlend) * 20f);
                c.scale(s, s, w * 0.5f, 292f);
            }
            int layer = (schedAlpha < 255) ? c.saveLayerAlpha(0f, 0f, w, 610f, schedAlpha) : -1;
            drawInDialSchedule(c, w, nowMs);
            if (layer >= 0) c.restoreToCount(layer);
            c.restore();
        }

        if (nonFullDialWeight > 0.005f) {
            int toastAlpha = Math.round(nonFullDialWeight * 255f);
            int tLayer = (toastAlpha < 255) ? c.saveLayerAlpha(0f, 600f, w, 780f, toastAlpha) : -1;
            // Lower central incoming-message notification toast (directly inside the user's red-circled area!)
            drawCenterIncomingToast(c, w, nowMs);
            if (tLayer >= 0) c.restoreToCount(tLayer);
        }

        c.restore(); // end +200px translation

        // Full-Dial Giant In-Dial "充能报告 / 电能报告" Circular Power Wheel (uses full 1024 x 980 Watch dial!)
        if (powerBlend > 0.005f) {
            int powerAlpha = Math.round(powerBlend * 255f);
            c.save();
            if (powerBlend < 0.996f) {
                float s = 0.86f + 0.14f * powerBlend;
                c.scale(s, s, dialCx, dialCy);
            }
            int layer = (powerAlpha < 255) ? c.saveLayerAlpha(0f, 0f, w, h, powerAlpha) : -1;
            drawInDialPowerWheel(c, w, h, nowMs);
            if (layer >= 0) c.restoreToCount(layer);
            c.restore();
        }

        // Full-Dial In-Dial Interactive Endfield "HUD 终端设置" Panel (toggled by upper-left Gear icon!)
        if (settingsBlend > 0.005f) {
            int cfgAlpha = Math.round(settingsBlend * 255f);
            c.save();
            if (settingsBlend < 0.996f) {
                float s = 0.88f + 0.12f * settingsBlend;
                c.translate(0f, (1f - settingsBlend) * 22f);
                c.scale(s, s, dialCx, dialCy);
            }
            int layer = (cfgAlpha < 255) ? c.saveLayerAlpha(0f, 0f, w, h, cfgAlpha) : -1;
            drawInDialSettings(c, w, h, nowMs);
            if (layer >= 0) c.restoreToCount(layer);
            c.restore();
        }

        // Full-Dial Holographic Synced Lyrics + 360° Circular Audio Wave (double-tap bottom-left Player Card!)
        if (lyricsBlend > 0.005f) {
            int lyrAlpha = Math.round(lyricsBlend * 255f);
            c.save();
            if (lyricsBlend < 0.996f) {
                float s = 0.86f + 0.14f * lyricsBlend;
                c.scale(s, s, dialCx, dialCy);
            }
            int layer = (lyrAlpha < 255) ? c.saveLayerAlpha(0f, 0f, w, h, lyrAlpha) : -1;
            drawInDialLyrics(c, w, h, nowMs, media);
            if (layer >= 0) c.restoreToCount(layer);
            c.restore();
        }

        // Full-Dial Multi-Channel Tactical Audio Mixer Console (Left Slot #2 -> 音量)
        if (volumeBlend > 0.005f) {
            int volAlpha = Math.round(volumeBlend * 255f);
            c.save();
            if (volumeBlend < 0.996f) {
                float s = 0.88f + 0.12f * volumeBlend;
                c.translate(0f, (1f - volumeBlend) * 20f);
                c.scale(s, s, dialCx, dialCy);
            }
            int layer = (volAlpha < 255) ? c.saveLayerAlpha(0f, 0f, w, h, volAlpha) : -1;
            drawInDialVolumeMixer(c, w, h, nowMs);
            if (layer >= 0) c.restoreToCount(layer);
            c.restore();
        }

        // Full-Dial 240° Rotary Optical Luminance Console (Left Slot #3 -> 亮度)
        if (brightnessBlend > 0.005f) {
            int briAlpha = Math.round(brightnessBlend * 255f);
            c.save();
            if (brightnessBlend < 0.996f) {
                float s = 0.88f + 0.12f * brightnessBlend;
                c.scale(s, s, dialCx, dialCy);
            }
            int layer = (briAlpha < 255) ? c.saveLayerAlpha(0f, 0f, w, h, briAlpha) : -1;
            drawInDialBrightness(c, w, h, nowMs);
            if (layer >= 0) c.restoreToCount(layer);
            c.restore();
        }

        // Signature Endfield Holographic Aperture & Protocol Lock-On VFX during ANY central dial mode switch!
        float transProgress = resolveActiveDialTransitionProgress(
                schedBlend, powerBlend, settingsBlend, lyricsBlend, volumeBlend, brightnessBlend);
        if (transProgress > 0.005f && transProgress < 0.995f) {
            drawDialTransitionVfx(c, dialCx, dialCy, transProgress);
        }
    }

    private static float resolveActiveDialTransitionProgress(float... vals) {
        float bestDist = 1f;
        float bestVal = 0f;
        for (float v : vals) {
            if (v > 0.005f && v < 0.995f) {
                float dist = Math.abs(v - 0.5f);
                if (dist < bestDist) {
                    bestDist = dist;
                    bestVal = v;
                }
            }
        }
        return bestVal;
    }

    /**
     * Authentic Endfield Tactical Holographic Projection Transition Overlay (zero idle cost when settled):
     * - Expanding #FFE600 / Steel-Cyan dual iris pulse ring
     * - 4 counter-rotating mechanical quadrant lock-on brackets
     * - Sweeping horizontal holographic projection scanline beam clipped inside the circular dial
     */
    private static void drawDialTransitionVfx(Canvas c, float cx, float cy, float progress) {
        float energy = (float) Math.sin(progress * Math.PI); // Peaks cleanly at 1.0 mid-switch, 0.0 at ends
        if (energy <= 0.01f) return;

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        // 1) Expanding Dual-Tone Holographic Iris Ring (R: 135 -> 435)
        float irisR = 135f + progress * 300f;
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(4.5f * energy + 1.2f);
        p.setColor(Color.argb(Math.round(185f * energy), 255, 230, 0));
        c.drawCircle(cx, cy, irisR, p);

        p.setStrokeWidth(2.2f);
        p.setColor(Color.argb(Math.round(130f * energy), 96, 186, 218));
        c.drawCircle(cx, cy, Math.max(80f, irisR - 22f), p);

        // 2) 4 Precision Rotating Endfield Quadrant Lock-On Brackets (R = 398)
        float brkR = 398f + (1f - energy) * 18f;
        RectF brkOval = new RectF(cx - brkR, cy - brkR, cx + brkR, cy + brkR);
        float rotDeg = progress * 44f;
        p.setStrokeWidth(6.5f);
        p.setStrokeCap(Paint.Cap.BUTT);
        p.setColor(Color.argb(Math.round(195f * energy), 255, 234, 48));
        for (int q = 0; q < 4; q++) {
            float startDeg = q * 90f + 32f + rotDeg;
            c.drawArc(brkOval, startDeg, 26f, false, p);
        }

        // 3) Sweeping Horizontal Holographic Scanline Beam clipped cleanly inside circular dial (R = 426)
        c.save();
        Path dialClip = new Path();
        dialClip.addCircle(cx, cy, 426f, Path.Direction.CW);
        c.clipPath(dialClip);
        float scanY = (cy - 390f) + progress * 780f;
        p.setStyle(Paint.Style.FILL);
        p.setShader(new LinearGradient(0f, scanY - 38f, 0f, scanY + 38f,
                new int[]{
                        Color.TRANSPARENT,
                        Color.argb(Math.round(92f * energy), 255, 232, 36),
                        Color.argb(Math.round(140f * energy), 255, 254, 240),
                        Color.argb(Math.round(72f * energy), 92, 186, 218),
                        Color.TRANSPARENT
                },
                new float[]{0f, 0.36f, 0.50f, 0.64f, 1f},
                Shader.TileMode.CLAMP));
        c.drawRect(cx - 430f, scanY - 38f, cx + 430f, scanY + 38f, p);
        p.setShader(null);
        c.restore();
    }

    /**
     * Full-Dial Arknights: Endfield Holographic Lyrics + 120-Bar 360° Circular Audio Wave ("歌词界面 + 圆环音浪").
     * Entered/exited by double-tapping the bottom-left music player card.
     */
    private void drawInDialLyrics(Canvas c, int w, int h, long nowMs, HudNotificationListener.MediaSnapshot media) {
        final float cx = w * 0.5f;
        final float cy = h * 0.502f; // 492px dead-center inside central Watch ring
        final float ringR = 328f;
        final boolean playing = (media != null && media.playing);

        // Sample live 30-band FFT / musical spectrum
        float specBlend = audioSpectrum.sample(nowMs, playing, specBands, specPeaks);
        double tSec = nowMs / 1000.0;

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);

        // 1) Deep Translucent Obsidian Core Disc + Soft Ambient Glow
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(232, 11, 14, 20));
        c.drawCircle(cx, cy, ringR - 6f, p);

        p.setShader(new RadialGradient(cx, cy, ringR,
                new int[]{Color.argb(46, 255, 230, 0), Color.argb(24, 72, 168, 204), Color.TRANSPARENT},
                new float[]{0f, 0.58f, 1f}, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, ringR - 6f, p);
        p.setShader(null);

        // 2) Full 360° 120-Bar Symmetrical Endfield Circular Audio Wave ("圆环音浪")!
        final int totalBars = 120;
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        for (int i = 0; i < totalBars; i++) {
            // 4-quadrant mirrored mapping of 30 frequency bands for balanced 360° symmetry
            int q = i % 30;
            int bandIdx = ((i / 30) % 2 == 0) ? q : (29 - q);
            float rawE = specBands[bandIdx];
            float rawP = specPeaks[bandIdx];
            // Subtle idle orbital breathing when paused so the ring always feels alive
            float idleWave = (float) (0.08 + 0.05 * Math.sin(tSec * 2.1 + i * 0.21));
            float energy = playing ? Math.max(idleWave * 0.6f, rawE * specBlend + idleWave * (1f - specBlend)) : idleWave;
            float peak = playing ? (rawP * specBlend) : 0f;

            double ang = (i / (double) totalBars) * Math.PI * 2.0 - Math.PI * 0.5;
            float cosA = (float) Math.cos(ang);
            float sinA = (float) Math.sin(ang);

            float outLen = 10f + energy * 108f; // Extends outward up to R = 446px (hugs inner golden Watch ring!)
            float inLen = 4f + energy * 24f;    // Subtle inward glass reflection

            int barColor;
            if (energy > 0.56f || (i % 6 == 0 && energy > 0.34f)) {
                barColor = Color.argb(248, 255, 230, 18);   // Luminous Endfield Yellow peak
            } else if (energy > 0.28f) {
                barColor = Color.argb(235, 238, 245, 255);  // Crisp Titanium White mid
            } else {
                barColor = Color.argb(185, 96, 174, 208);   // BlueRing Steel-Cyan low
            }

            // Outward primary audio wave spoke
            p.setStrokeWidth(5.4f);
            p.setColor(barColor);
            c.drawLine(cx + cosA * (ringR + 3f), cy + sinA * (ringR + 3f),
                    cx + cosA * (ringR + 3f + outLen), cy + sinA * (ringR + 3f + outLen), p);

            // Subtle inward reflection spoke
            p.setStrokeWidth(4.0f);
            p.setColor(Color.argb(Math.min(135, Color.alpha(barColor) / 2),
                    Color.red(barColor), Color.green(barColor), Color.blue(barColor)));
            c.drawLine(cx + cosA * (ringR - 4f), cy + sinA * (ringR - 4f),
                    cx + cosA * (ringR - 4f - inLen), cy + sinA * (ringR - 4f - inLen), p);

            // Floating radial peak-hold dot cap outside high beats
            if (peak > 0.22f) {
                float peakR = ringR + 14f + peak * 108f + 9f;
                p.setStyle(Paint.Style.FILL);
                p.setColor(peak > 0.54f ? Color.argb(240, 255, 230, 0) : Color.argb(200, 232, 242, 252));
                c.drawCircle(cx + cosA * peakR, cy + sinA * peakR, 2.8f, p);
                p.setStyle(Paint.Style.STROKE);
            }
        }

        // Crisp circular baseline ring separating wave & lyrics viewport
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(3.0f);
        p.setColor(Color.argb(150, 214, 226, 240));
        c.drawCircle(cx, cy, ringR, p);

        // 3) Inner Circular Safe Zone: Full-Disc Album Cover Backdrop + Track Header + Synced Lyrics + Progress Bar
        HudLyricsService.LyricsState lyrState = lyricsService.getState();
        long livePosMs = (media != null && media.active) ? media.livePositionMs() : 0L;
        long durMs = (media != null && media.active) ? media.durationMs : 0L;

        // Detect whether real non-placeholder lyrics exist (filters out cached "纯音乐，请欣赏" lines too!)
        boolean hasRealLyrics = false;
        if (media != null && media.active && !lyrState.loading && lyrState.lines != null && !lyrState.lines.isEmpty()) {
            for (int i = 0; i < lyrState.lines.size(); i++) {
                if (!HudLyricsService.isInstrumentalPlaceholder(lyrState.lines.get(i).text)) {
                    hasRealLyrics = true;
                    break;
                }
            }
        }
        boolean isInstrumentalArtMode = (media != null && media.active && !lyrState.loading && !hasRealLyrics);

        c.save();
        Path coreClip = new Path();
        // Flush right up to the inner edge of the 3px baseline ring (ringR - 1.5f) -> ZERO black border ring!
        coreClip.addCircle(cx, cy, ringR - 1.5f, Path.Direction.CW);
        c.clipPath(coreClip);

        // 3.0) Full-Bleed Edge-to-Edge Circular Album Cover Backdrop (zero black margin, zero gradient seam):
        //      - Vocal track with lyrics: HIGH transparency (~72% transparent / alpha 72) so lyrics remain razor-sharp
        //      - Instrumental / no-lyrics track: LOW transparency (~16% transparent / alpha 214) for vivid full-disc cover showcase!
        if (media != null && media.active && media.albumArt != null && !media.albumArt.isRecycled()) {
            Bitmap art = media.albumArt;
            int aw = art.getWidth(), ah = art.getHeight();
            int side = Math.min(aw, ah);
            // Trim 3% outer margin on source artwork so any source letterbox/rounded edge never shows black borders
            int trim = Math.max(0, Math.round(side * 0.03f));
            int cropSide = Math.max(16, side - trim * 2);
            int sx = (aw - cropSide) / 2;
            int sy = (ah - cropSide) / 2;
            Rect srcRect = new Rect(sx, sy, sx + cropSide, sy + cropSide);
            RectF dstRect = new RectF(cx - ringR - 2f, cy - ringR - 2f, cx + ringR + 2f, cy + ringR + 2f);

            p.setStyle(Paint.Style.FILL);
            p.setAlpha(isInstrumentalArtMode ? 214 : 72);
            c.drawBitmap(art, srcRect, dstRect, p);
            p.setAlpha(255);

            if (isInstrumentalArtMode) {
                // Single continuous full-disc vertical gradient (ZERO horizontal seam! Center 28%..72% stays 100% crystal clear)
                p.setShader(new LinearGradient(0f, cy - ringR, 0f, cy + ringR,
                        new int[]{
                                Color.argb(165, 9, 12, 18),
                                Color.argb(72, 9, 12, 18),
                                Color.TRANSPARENT,
                                Color.TRANSPARENT,
                                Color.argb(76, 9, 12, 18),
                                Color.argb(180, 9, 12, 18)
                        },
                        new float[]{0f, 0.20f, 0.34f, 0.68f, 0.82f, 1f},
                        Shader.TileMode.CLAMP));
                c.drawCircle(cx, cy, ringR, p);
                p.setShader(null);
            } else {
                // Soft obsidian radial scrim over high-transparency cover so white/gold lyrics stay ultra-legible
                p.setShader(new RadialGradient(cx, cy, ringR,
                        new int[]{Color.argb(118, 10, 13, 19), Color.argb(176, 10, 13, 19)},
                        new float[]{0.30f, 1f}, Shader.TileMode.CLAMP));
                c.drawCircle(cx, cy, ringR, p);
                p.setShader(null);
            }
        }

        String title = (media != null && media.active && media.title != null && !media.title.isEmpty())
                ? media.title : "网易云音乐";
        String artist = (media != null && media.active && media.artist != null && !media.artist.isEmpty())
                ? media.artist : "轻点播放器封面开始播放";

        // 3a) Compact Song Header (y = 228..308)
        tp.setShadowLayer(6f, 0f, 2f, Color.argb(190, 0, 0, 0));
        tp.setTextAlign(Paint.Align.CENTER);
        tp.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        tp.setTextSize(19f);
        tp.setLetterSpacing(0.14f);
        tp.setColor(Color.rgb(255, 230, 0));
        c.drawText(playing ? (isInstrumentalArtMode ? "AUDIO WAVE // COVER" : "LYRICS SYNC // AUDIO WAVE")
                : "STANDBY // AUDIO WAVE", cx, 234f, tp);
        tp.setLetterSpacing(0f);

        tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tp.setTextSize(34f);
        tp.setColor(Color.rgb(250, 252, 255));
        c.drawText(fitText(tp, title, 430f), cx, 276f, tp);

        tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL));
        tp.setTextSize(22f);
        tp.setColor(Color.argb(215, 206, 218, 232));
        c.drawText(fitText(tp, artist, 390f), cx, 306f, tp);
        tp.clearShadowLayer();

        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(isInstrumentalArtMode ? 65 : 90, 255, 230, 0));
        c.drawRect(cx - 170f, 322f, cx + 170f, 324.5f, p);

        // 3b) Synced Scrolling Lyrics Viewport (y = 336..684, center = 508)
        if (!lyrState.trackKey.equals(lastLyricsTrackKey)) {
            lastLyricsTrackKey = lyrState.trackKey;
            lyricsSmoothIdx = Math.max(0, lyrState.findActiveIndex(livePosMs));
        }

        if (media == null || !media.active) {
            tp.setTextAlign(Paint.Align.CENTER);
            tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
            tp.setTextSize(30f);
            tp.setColor(Color.argb(200, 210, 222, 236));
            c.drawText("暂无正在播放的曲目", cx, 504f, tp);
            tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL));
            tp.setTextSize(22f);
            tp.setColor(Color.argb(150, 174, 188, 206));
            c.drawText("点左下播放器封面开始播放后自动同步歌词", cx, 544f, tp);
        } else if (lyrState.loading) {
            tp.setTextAlign(Paint.Align.CENTER);
            tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
            tp.setTextSize(28f);
            tp.setColor(Color.rgb(255, 230, 0));
            c.drawText("正在同步协议歌词…", cx, 510f, tp);
        } else if (hasRealLyrics) {
            int activeIdx = lyrState.findActiveIndex(livePosMs);
            if (activeIdx < 0) activeIdx = 0;
            // Smooth velvet vertical glide between lyric lines
            lyricsSmoothIdx += (activeIdx - lyricsSmoothIdx) * 0.18f;
            if (Math.abs(activeIdx - lyricsSmoothIdx) < 0.004f) lyricsSmoothIdx = activeIdx;

            c.save();
            c.clipRect(cx - 280f, 336f, cx + 280f, 686f);
            final float centerLyricY = 508f;
            final float lineStep = 76f;
            int minRow = Math.max(0, activeIdx - 3);
            int maxRow = Math.min(lyrState.lines.size() - 1, activeIdx + 3);
            for (int r = minRow; r <= maxRow; r++) {
                HudLyricsService.LyricLine ln = lyrState.lines.get(r);
                if (HudLyricsService.isInstrumentalPlaceholder(ln.text)) continue;
                float rel = r - lyricsSmoothIdx;
                float yPos = centerLyricY + rel * lineStep;
                if (yPos < 316f || yPos > 710f) continue;

                float dist = Math.abs(rel);
                float focus = Math.max(0f, 1f - dist);
                int alpha = Math.max(28, Math.round((1f - Math.min(1f, dist * 0.42f)) * 255f));

                tp.setTextAlign(Paint.Align.CENTER);
                tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, focus > 0.45f ? Typeface.BOLD : Typeface.NORMAL));
                float sz = 23f + focus * 13f; // 36px active -> 23px outer lines
                tp.setTextSize(sz);
                if (focus > 0.45f) {
                    tp.setColor(Color.argb(alpha, 255, 252, 236));
                    tp.setShadowLayer(10f, 0f, 2f, Color.argb(200, 0, 0, 0));
                } else {
                    tp.setColor(Color.argb(alpha, 204, 216, 230));
                    tp.setShadowLayer(4f, 0f, 1f, Color.argb(150, 0, 0, 0));
                }

                String mainTxt = fitText(tp, ln.text, 520f);
                boolean hasTrans = (ln.trans != null && !ln.trans.isEmpty() && focus > 0.35f);
                c.drawText(mainTxt, cx, hasTrans ? (yPos - 6f) : (yPos + 10f), tp);
                tp.clearShadowLayer();

                if (hasTrans) {
                    tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL));
                    tp.setTextSize(21f);
                    tp.setColor(Color.argb(Math.round(alpha * 0.90f), 255, 232, 96));
                    tp.setShadowLayer(5f, 0f, 1f, Color.argb(175, 0, 0, 0));
                    c.drawText(fitText(tp, ln.trans, 490f), cx, yPos + 24f, tp);
                    tp.clearShadowLayer();
                }
            }
            c.restore();
        }
        // Instrumental tracks intentionally show ONLY the vivid low-transparency full-disc album cover (ZERO "纯音乐，请欣赏" text!)

        // 3c) Bottom Live Progress Bar & Timestamps (y = 708..748)
        float barW = 360f;
        float barL = cx - barW * 0.5f;
        float barY = 716f;
        float frac = (durMs > 0L) ? Math.max(0f, Math.min(1f, livePosMs / (float) durMs)) : 0f;
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(56, 255, 255, 255));
        c.drawRoundRect(new RectF(barL, barY, barL + barW, barY + 6f), 3f, 3f, p);
        p.setColor(Color.rgb(255, 230, 0));
        c.drawRoundRect(new RectF(barL, barY, barL + Math.max(8f, barW * frac), barY + 6f), 3f, 3f, p);

        tp.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        tp.setTextSize(20f);
        tp.setColor(Color.argb(195, 206, 218, 232));
        tp.setTextAlign(Paint.Align.LEFT);
        c.drawText(formatMmSs(livePosMs), barL, barY + 30f, tp);
        tp.setTextAlign(Paint.Align.RIGHT);
        c.drawText(durMs > 0L ? formatMmSs(durMs) : "--:--", barL + barW, barY + 30f, tp);

        // 3d) Subtle bottom return hint
        tp.setTextAlign(Paint.Align.CENTER);
        tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tp.setTextSize(20f);
        tp.setColor(Color.argb(145, 190, 204, 220));
        c.drawText("双击播放器或点此返回时钟", cx, 780f, tp);
        tp.setTextAlign(Paint.Align.LEFT);

        c.restore(); // end coreClip
    }

    private static String formatMmSs(long ms) {
        long sec = Math.max(0L, ms / 1000L);
        return String.format(Locale.US, "%02d:%02d", sec / 60L, sec % 60L);
    }

    /**
     * Full-Dial Interactive Arknights: Endfield HUD Settings Panel ("HUD 终端设置"),
     * opened in the central Watch dial by tapping the upper-left Gear icon.
     */
    private void drawInDialSettings(Canvas c, int w, int h, long nowMs) {
        final float cx = w * 0.5f;
        final float cy = h * 0.502f; // 492px dead-center inside central Watch ring
        final float dialR = 424f;

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);

        // 1) Circular Frosted Obsidian Backplate + Precision Titanium Bezel + Endfield Gold Accent Arcs
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(236, 12, 15, 21));
        c.drawCircle(cx, cy, dialR, p);

        p.setShader(new RadialGradient(cx, cy - 120f, dialR,
                new int[]{Color.argb(38, 255, 230, 0), Color.argb(18, 72, 154, 186), Color.TRANSPARENT},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, dialR, p);
        p.setShader(null);

        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(5f);
        p.setColor(Color.argb(150, 154, 166, 182));
        c.drawCircle(cx, cy, dialR, p);

        p.setStrokeWidth(2f);
        p.setColor(Color.argb(65, 210, 224, 240));
        c.drawCircle(cx, cy, dialR - 14f, p);

        RectF arcOval = new RectF(cx - dialR, cy - dialR, cx + dialR, cy + dialR);
        p.setStrokeWidth(8.5f);
        p.setStrokeCap(Paint.Cap.BUTT);
        p.setColor(Color.rgb(255, 230, 0));
        c.drawArc(arcOval, -118f, 56f, false, p);
        c.drawArc(arcOval, 62f, 56f, false, p);

        // 2) Header: SYSTEM CONFIG // ENDFIELD HUD + "HUD 终端设置"
        tp.setTextAlign(Paint.Align.CENTER);
        tp.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        tp.setTextSize(21f);
        tp.setLetterSpacing(0.14f);
        tp.setColor(Color.rgb(255, 230, 0));
        c.drawText("SYSTEM CONFIG // ENDFIELD HUD", cx, 134f, tp);
        tp.setLetterSpacing(0f);

        tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tp.setTextSize(42f);
        tp.setColor(Color.rgb(248, 250, 255));
        c.drawText("HUD 终端设置", cx, 186f, tp);

        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(120, 255, 230, 0));
        c.drawRect(240f, 206f, 784f, 209f, p);

        // 3) 5 Interactive Settings Rows (x: 196..828, y0: 232, rowH: 80, step: 94)
        int alertMode = HudClassSchedule.getSimulationMode();
        String alertBadge;
        int alertBg, alertFg;
        if (alertMode == 0) {
            alertBadge = "实时课表";
            alertBg = Color.rgb(255, 230, 0);
            alertFg = Color.rgb(16, 19, 24);
        } else if (alertMode == 1) {
            alertBadge = "黄警预览";
            alertBg = Color.rgb(255, 186, 40);
            alertFg = Color.rgb(16, 19, 24);
        } else if (alertMode == 2) {
            alertBadge = "红警预览";
            alertBg = Color.rgb(226, 42, 58);
            alertFg = Color.WHITE;
        } else {
            alertBadge = "已关闭";
            alertBg = Color.argb(180, 56, 64, 76);
            alertFg = Color.rgb(198, 208, 222);
        }

        HudWeatherService.WeatherSnapshot ws = weatherService.getSnapshot();
        String weatherSub = (ws != null && ws.condition != null && !ws.condition.isEmpty())
                ? ("当前: " + ws.condition + " " + ws.tempText + " · 点击立即同步")
                : "Open-Meteo 实时气象 · 点击同步";
        boolean flashingWeather = (nowMs < weatherRefreshFlashUntilMs);

        drawSettingsToggleRow(c, 0, "陀螺仪 3D 视差", "200Hz 硬件倾斜视差跟随",
                gyroEnabled ? "ON" : "OFF",
                gyroEnabled ? Color.rgb(255, 230, 0) : Color.argb(180, 56, 64, 76),
                gyroEnabled ? Color.rgb(16, 19, 24) : Color.rgb(198, 208, 222));

        drawSettingsToggleRow(c, 1, "解锁语音播报", "终末地协议核心入场语音",
                unlockVoiceEnabled ? "ON" : "OFF",
                unlockVoiceEnabled ? Color.rgb(255, 230, 0) : Color.argb(180, 56, 64, 76),
                unlockVoiceEnabled ? Color.rgb(16, 19, 24) : Color.rgb(198, 208, 222));

        drawSettingsToggleRow(c, 2, "实时音频频谱", "音乐播放时下方 60 柱律动",
                audioSpectrumEnabled ? "ON" : "OFF",
                audioSpectrumEnabled ? Color.rgb(255, 230, 0) : Color.argb(180, 56, 64, 76),
                audioSpectrumEnabled ? Color.rgb(16, 19, 24) : Color.rgb(198, 208, 222));

        drawSettingsToggleRow(c, 3, "课表提醒横幅", "点击切换实时提醒 / 预览 / 关闭",
                alertBadge, alertBg, alertFg);

        drawSettingsToggleRow(c, 4, "实时天气同步", weatherSub,
                flashingWeather ? "同步中…" : "立即刷新",
                flashingWeather ? Color.rgb(66, 208, 138) : Color.rgb(66, 192, 238),
                Color.rgb(14, 18, 24));

        // 4) Bottom 2-Column Action Buttons: [系统设置] & [通知权限]
        boolean notifGranted = HudNotificationListener.isNotificationAccessEnabled(appCtx);
        drawSettingsActionBtn(c, new RectF(246f, 712f, 498f, 782f), "系统设置", false);
        drawSettingsActionBtn(c, new RectF(526f, 712f, 778f, 782f),
                notifGranted ? "通知权限 · 已开" : "开启通知权限", !notifGranted);

        // 5) Bottom Close Pill: "✕  关闭设置 · 返回时钟"
        RectF closeR = new RectF(340f, 804f, 684f, 864f);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(220, 32, 37, 46));
        c.drawRoundRect(closeR, 30f, 30f, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2.4f);
        p.setColor(Color.argb(175, 255, 230, 0));
        c.drawRoundRect(closeR, 30f, 30f, p);

        tp.setTextAlign(Paint.Align.CENTER);
        tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tp.setTextSize(26f);
        tp.setColor(Color.rgb(244, 248, 254));
        c.drawText("✕  关闭设置 · 返回时钟", closeR.centerX(), closeR.centerY() + 9f, tp);
        tp.setTextAlign(Paint.Align.LEFT);
    }

    private static void drawSettingsToggleRow(Canvas c, int index, String title, String subtitle,
                                              String pillText, int pillBg, int pillFg) {
        float y = 232f + index * 94f;
        RectF r = new RectF(196f, y, 828f, y + 80f);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);

        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(214, 22, 26, 34));
        c.drawRoundRect(r, 12f, 12f, p);

        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.8f);
        p.setColor(Color.argb(92, 180, 194, 212));
        c.drawRoundRect(r, 12f, 12f, p);

        // Left Endfield tactical accent bar
        p.setStyle(Paint.Style.FILL);
        p.setColor(pillBg);
        c.drawRoundRect(new RectF(r.left + 12f, r.top + 16f, r.left + 18f, r.bottom - 16f), 3f, 3f, p);

        // Title + Subtitle
        tp.setTextAlign(Paint.Align.LEFT);
        tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tp.setTextSize(28f);
        tp.setColor(Color.rgb(246, 249, 255));
        c.drawText(title, r.left + 32f, r.top + 36f, tp);

        tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL));
        tp.setTextSize(20f);
        tp.setColor(Color.argb(185, 174, 188, 206));
        c.drawText(subtitle, r.left + 32f, r.top + 64f, tp);

        // Right Status / Toggle Pill
        RectF pill = new RectF(r.right - 164f, r.centerY() - 23f, r.right - 18f, r.centerY() + 23f);
        p.setStyle(Paint.Style.FILL);
        p.setColor(pillBg);
        c.drawRoundRect(pill, 10f, 10f, p);

        tp.setTextAlign(Paint.Align.CENTER);
        tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tp.setTextSize(23f);
        tp.setColor(pillFg);
        c.drawText(pillText, pill.centerX(), pill.centerY() + 8f, tp);
    }

    private static void drawSettingsActionBtn(Canvas c, RectF r, String label, boolean highlightGold) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);

        p.setStyle(Paint.Style.FILL);
        p.setColor(highlightGold ? Color.rgb(255, 230, 0) : Color.argb(218, 30, 35, 45));
        c.drawRoundRect(r, 12f, 12f, p);

        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2f);
        p.setColor(highlightGold ? Color.rgb(255, 242, 128) : Color.argb(120, 195, 208, 224));
        c.drawRoundRect(r, 12f, 12f, p);

        tp.setTextAlign(Paint.Align.CENTER);
        tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tp.setTextSize(25f);
        tp.setColor(highlightGold ? Color.rgb(16, 19, 24) : Color.rgb(236, 242, 250));
        c.drawText(label, r.centerX(), r.centerY() + 9f, tp);
    }

    /**
     * Full-Dial Dual-Page Cut-the-Deck Endfield Tactical Audio Console ("AIC AUDIO DECK"):
     * - Elevated industrial sci-fi chassis: micro-dot blueprint grid, 72-tick encoder bezel, live acoustic side arcs
     * - Top segmented mode tabs + right-edge cut-the-deck page pips + vertical swipe ("上下切牌式翻页")
     * - Page 0 ("01 系统通道"): 4 hardware buses with dedicated speaker mute pods, dual-layer step/scale faders, live dB telemetry
     * - Page 1 ("02 媒体·应用"): Master Media Console (live 28-bar spectrum, route badge, ±1 step buttons, wide fader)
     *   + Active Audio Apps Deck (网易云音乐 / 哔哩哔哩 / etc. with real icons, live status, per-app Prev/Play-Pause/Next & ZUI per-app volume panel)
     */
    private void drawInDialVolumeMixer(Canvas c, int w, int h, long nowMs) {
        final float cx = w * 0.5f;
        final float cy = h * 0.502f; // 492px
        final float dialR = 424f;

        float pagePos = evaluateVolumePagePos(nowMs);
        float pageClamped = Math.max(0f, Math.min(1f, pagePos));
        boolean anyAppPlaying = false;
        List<HudNotificationListener.MediaSnapshot> mediaApps = resolveMixerMediaApps();
        for (HudNotificationListener.MediaSnapshot s : mediaApps) {
            if (s != null && s.playing) { anyAppPlaying = true; break; }
        }
        float specBlend = audioSpectrum.sample(nowMs, anyAppPlaying, specBands, specPeaks);

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);

        // 1) Frosted Obsidian Circular Chassis + Dual-Tone Atmospheric Glow + Tactical Micro-Dot Grid
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(246, 10, 13, 19));
        c.drawCircle(cx, cy, dialR, p);

        // Subtle shift from Acid-Yellow atmospheric glow (Page 0) to Cyan-Gold Media glow (Page 1)
        int topGlowR = Math.round(255f * (1f - pageClamped) + 64f * pageClamped);
        int topGlowG = Math.round(230f * (1f - pageClamped) + 206f * pageClamped);
        int topGlowB = Math.round(12f * (1f - pageClamped) + 255f * pageClamped);
        p.setColor(Color.WHITE);
        p.setShader(new RadialGradient(cx, cy - 130f, dialR * 0.95f,
                new int[]{Color.argb(42, topGlowR, topGlowG, topGlowB),
                        Color.argb(16, 155, 180, 210), Color.TRANSPARENT},
                new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, dialR, p);
        p.setShader(null);

        // Clipped Endfield blueprint micro-dot matrix + subtle concentric engineering circles
        c.save();
        Path chassisClip = new Path();
        chassisClip.addCircle(cx, cy, dialR - 18f, Path.Direction.CW);
        c.clipPath(chassisClip);

        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(22, 184, 202, 224));
        for (float gx = cx - 384f; gx <= cx + 384f; gx += 32f) {
            for (float gy = cy - 384f; gy <= cy + 384f; gy += 32f) {
                c.drawRect(gx - 1f, gy - 1f, gx + 1f, gy + 1f, p);
            }
        }
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.2f);
        p.setColor(Color.argb(22, 200, 216, 236));
        c.drawCircle(cx, cy, 342f, p);
        c.drawCircle(cx, cy, 240f, p);
        c.restore();

        // 72-tick precision encoder bezel ring around inner perimeter
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.BUTT);
        for (int i = 0; i < 72; i++) {
            double ang = Math.toRadians(i * 5.0 - 90.0);
            boolean major = (i % 6 == 0);
            boolean cardinal = (i % 18 == 0);
            float rOuter = dialR - 9f;
            float rInner = dialR - (cardinal ? 22f : (major ? 17f : 13f));
            p.setStrokeWidth(cardinal ? 3.0f : (major ? 1.8f : 1.1f));
            p.setColor(cardinal ? Color.argb(195, 255, 230, 0)
                    : (major ? Color.argb(100, 205, 218, 236) : Color.argb(46, 170, 186, 208)));
            c.drawLine(cx + (float) Math.cos(ang) * rInner, cy + (float) Math.sin(ang) * rInner,
                    cx + (float) Math.cos(ang) * rOuter, cy + (float) Math.sin(ang) * rOuter, p);
        }

        // Outer titanium bezel + Top/Bottom Endfield Acid-Yellow Signature Arcs
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(5f);
        p.setColor(Color.argb(158, 162, 175, 192));
        c.drawCircle(cx, cy, dialR, p);

        RectF arcOval = new RectF(cx - dialR, cy - dialR, cx + dialR, cy + dialR);
        p.setStrokeWidth(8.5f);
        p.setColor(Color.rgb(255, 230, 0));
        c.drawArc(arcOval, -118f, 56f, false, p);
        c.drawArc(arcOval, 62f, 56f, false, p);

        // Live flanking acoustic energy arcs on left & right rim when music is playing!
        if (anyAppPlaying && specBlend > 0.02f) {
            float avgEnergy = 0f;
            for (int k = 0; k < 12; k++) avgEnergy += specBands[k];
            avgEnergy = Math.min(1f, (avgEnergy / 12f) * 1.45f);
            float sweep = 10f + avgEnergy * 46f;
            RectF sideOval = new RectF(cx - (dialR - 5f), cy - (dialR - 5f), cx + (dialR - 5f), cy + (dialR - 5f));
            p.setStrokeWidth(4.5f);
            p.setColor(Color.argb(Math.round(180f * specBlend), 56, 204, 255));
            c.drawArc(sideOval, 180f - sweep * 0.5f, sweep, false, p);
            c.drawArc(sideOval, -sweep * 0.5f, sweep, false, p);
        }

        // 2) Top Dual-Mode Header + Segmented Tactical Page Switcher (y: 124..204)
        tp.setTextAlign(Paint.Align.CENTER);
        tp.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        tp.setTextSize(17f);
        tp.setLetterSpacing(0.14f);
        tp.setColor(Color.rgb(255, 230, 0));
        String deckSerial = (pageClamped < 0.5f)
                ? "AIC AUDIO DECK // 01  ·  ↕ 上下切页"
                : "AIC AUDIO DECK // 02  ·  ↕ 上下切页";
        c.drawText(deckSerial, cx, 140f, tp);
        tp.setLetterSpacing(0f);

        // Two chamfered mode tabs side-by-side (x: 244..507 and 517..780, y: 152..200)
        drawVolumeModeTab(c, new RectF(244f, 152f, 507f, 200f), "01 系统通道", 1f - pageClamped, false);
        drawVolumeModeTab(c, new RectF(517f, 152f, 780f, 200f), "02 媒体·应用", pageClamped, anyAppPlaying);

        // Right-edge stacked-deck vertical page indicator pips (x = 876, mirrors Player Card!)
        float pipX = 876f;
        p.setStyle(Paint.Style.FILL);
        for (int pg = 0; pg < 2; pg++) {
            float act = (pg == 0) ? (1f - pageClamped) : pageClamped;
            float ph = 18f + 16f * act;
            float pw = 4.6f + 2.8f * act;
            float py = (pg == 0) ? (cy - 34f - ph * 0.5f) : (cy + 34f - ph * 0.5f);
            p.setColor(act > 0.5f ? Color.rgb(255, 230, 0) : Color.argb(95, 196, 210, 228));
            c.drawRoundRect(new RectF(pipX - pw * 0.5f, py, pipX + pw * 0.5f, py + ph), 4f, 4f, p);
        }
        tp.setTextAlign(Paint.Align.CENTER);
        tp.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        tp.setTextSize(14f);
        tp.setColor(Color.argb(150, 210, 222, 238));
        c.drawText("▲", pipX, cy - 60f, tp);
        c.drawText("▼", pipX, cy + 72f, tp);

        // 3) Clipped Cut-the-Deck Viewport (y: 212..740) with authentic vertical "上下切牌式翻页"!
        AudioManager am = (AudioManager) appCtx.getSystemService(Context.AUDIO_SERVICE);
        c.save();
        c.clipRect(166f, 210f, 858f, 742f);

        // Subtle stacked-card peek silhouette underneath the deck
        Path peekPlate = buildChamferedRect(216f, 215f, 808f, 226f, 6f);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(120, 32, 38, 50));
        c.drawPath(peekPlate, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.2f);
        p.setColor(Color.argb(95, 255, 230, 0));
        c.drawPath(peekPlate, p);

        if (pageClamped <= 0.002f) {
            drawVolumePageSystemBuses(c, am, nowMs, anyAppPlaying, specBlend, 1f);
        } else if (pageClamped >= 0.998f) {
            drawVolumePageMediaApps(c, am, mediaApps, nowMs, anyAppPlaying, specBlend, 1f);
        } else {
            // True Cut-the-Deck Vertical Flip:
            // Incoming Page 1 rises smoothly from beneath & scales up (0.91 -> 1.00)
            float inScale = 0.91f + 0.09f * pageClamped;
            float inDy = (1f - pageClamped) * 115f;
            float inAlpha = 0.16f + 0.84f * pageClamped;
            c.save();
            c.translate(0f, inDy);
            c.scale(inScale, inScale, cx, 476f);
            drawVolumePageMediaApps(c, am, mediaApps, nowMs, anyAppPlaying, specBlend, inAlpha);
            c.restore();

            // Outgoing Page 0 lifts upward off the stack & fades cleanly (1.00 -> 0.06)
            float outScale = 1.00f - 0.06f * pageClamped;
            float outDy = -pageClamped * 320f;
            float outAlpha = Math.max(0.06f, 1f - pageClamped * 0.94f);
            c.save();
            c.translate(0f, outDy);
            c.scale(outScale, outScale, cx, 476f);
            drawVolumePageSystemBuses(c, am, nowMs, anyAppPlaying, specBlend, outAlpha);
            c.restore();
        }
        c.restore();

        // 4) Bottom Close Pill (y: 752..814, x: 320..704)
        RectF closeR = new RectF(320f, 752f, 704f, 814f);
        Path closePath = buildChamferedRect(closeR.left, closeR.top, closeR.right, closeR.bottom, 16f);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(226, 26, 31, 40));
        c.drawPath(closePath, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2.2f);
        p.setColor(Color.argb(175, 255, 230, 0));
        c.drawPath(closePath, p);

        tp.setTextAlign(Paint.Align.CENTER);
        tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tp.setTextSize(25f);
        tp.setColor(Color.rgb(244, 248, 254));
        c.drawText("✕  关闭混音台 · 返回时钟", closeR.centerX(), closeR.centerY() + 9f, tp);
        tp.setTextAlign(Paint.Align.LEFT);
    }

    private static void drawVolumeModeTab(Canvas c, RectF r, String label, float activeWeight, boolean liveDot) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        Path path = buildChamferedRect(r.left, r.top, r.right, r.bottom, 10f);
        boolean active = (activeWeight >= 0.5f);

        p.setStyle(Paint.Style.FILL);
        int bgR = Math.round(24f + (255f - 24f) * activeWeight);
        int bgG = Math.round(29f + (230f - 29f) * activeWeight);
        int bgB = Math.round(38f + (0f - 38f) * activeWeight);
        p.setColor(Color.argb(232, bgR, bgG, bgB));
        c.drawPath(path, p);

        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(active ? 2.2f : 1.4f);
        p.setColor(active ? Color.rgb(255, 244, 140) : Color.argb(100, 182, 196, 216));
        c.drawPath(path, p);

        tp.setTextAlign(Paint.Align.CENTER);
        tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tp.setTextSize(23f);
        tp.setColor(active ? Color.rgb(14, 17, 23) : Color.rgb(218, 226, 238));
        c.drawText(label, r.centerX() - (liveDot ? 8f : 0f), r.centerY() + 8f, tp);

        if (liveDot) {
            p.setStyle(Paint.Style.FILL);
            p.setColor(active ? Color.rgb(18, 22, 30) : Color.rgb(56, 214, 255));
            c.drawCircle(r.right - 26f, r.centerY(), 5.5f, p);
        }
    }

    /**
     * Page 0 ("01 系统通道"): High-craft 4-Bus Endfield Hardware Mixer with dedicated speaker mute pods,
     * stepped + continuous precision faders, live acoustic VU shimmer, and exact step/dB telemetry.
     */
    private void drawVolumePageSystemBuses(Canvas c, AudioManager am, long nowMs,
                                           boolean musicPlaying, float specBlend, float alphaScale) {
        int layer = (alphaScale < 0.995f)
                ? c.saveLayerAlpha(166f, 210f, 858f, 742f, Math.round(alphaScale * 255f))
                : -1;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);

        final float rowLeft = 186f;
        final float rowRight = 838f;
        final float rowStartY = 224f;
        final float rowH = 94f;
        final float rowStepY = 106f;
        final float trackLeft = 326f;
        final float trackRight = 740f;
        boolean anyNonAlarmOn = false;

        for (int i = 0; i < MIXER_STREAMS.length; i++) {
            int stream = MIXER_STREAMS[i];
            int max = 15, min = 0, cur = 8;
            if (am != null) {
                try {
                    max = Math.max(1, am.getStreamMaxVolume(stream));
                    min = (android.os.Build.VERSION.SDK_INT >= 28) ? am.getStreamMinVolume(stream) : 0;
                    cur = am.getStreamVolume(stream);
                } catch (Throwable ignored) {}
            }
            float frac = (max > min) ? Math.max(0f, Math.min(1f, (cur - min) / (float) (max - min))) : 0f;
            int pct = Math.round(frac * 100f);
            boolean muted = (cur <= min);
            if (i <= 1 && cur > 0) anyNonAlarmOn = true;

            boolean draggingThis = (volumeGestureMode == VOL_GESTURE_SLIDER && activeVolumeDragCol == i);
            boolean primaryHighlight = (i == 0 || draggingThis);
            int accent = muted
                    ? Color.rgb(232, 52, 68)
                    : (primaryHighlight ? Color.rgb(255, 230, 0) : Color.rgb(232, 238, 248));

            float y0 = rowStartY + i * rowStepY;
            float y1 = y0 + rowH;
            float midY = (y0 + y1) * 0.5f;

            // Double-beveled chamfered Endfield channel plate
            Path rowPath = buildChamferedRect(rowLeft, y0, rowRight, y1, 12f);
            p.setStyle(Paint.Style.FILL);
            p.setColor(muted ? Color.argb(220, 36, 16, 22)
                    : (draggingThis ? Color.argb(242, 26, 33, 45) : Color.argb(222, 17, 22, 31)));
            c.drawPath(rowPath, p);

            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(draggingThis ? 2.4f : 1.4f);
            p.setColor(muted ? Color.argb(170, 232, 52, 68)
                    : (draggingThis ? Color.rgb(255, 230, 0) : Color.argb(92, 178, 194, 216)));
            c.drawPath(rowPath, p);

            // Corner tactical accent notch on top-left
            p.setStyle(Paint.Style.FILL);
            p.setColor(accent);
            c.drawRect(rowLeft + 10f, y0 + 14f, rowLeft + 15f, y1 - 14f, p);

            // Dedicated Recessed Speaker Mute Button Pod (x: 196..244)
            RectF spkPod = new RectF(rowLeft + 20f, midY - 22f, rowLeft + 64f, midY + 22f);
            Path spkPath = buildChamferedRect(spkPod.left, spkPod.top, spkPod.right, spkPod.bottom, 7f);
            p.setStyle(Paint.Style.FILL);
            p.setColor(muted ? Color.argb(72, 232, 52, 68) : Color.argb(42, 210, 224, 242));
            c.drawPath(spkPath, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1.2f);
            p.setColor(muted ? Color.argb(165, 232, 52, 68) : Color.argb(82, 196, 212, 232));
            c.drawPath(spkPath, p);
            drawVectorSpeakerIcon(c, spkPod.centerX(), spkPod.centerY(), 24f, muted, accent);

            // Channel Chinese label + Bus serial code (x: 254..312)
            tp.setTextAlign(Paint.Align.LEFT);
            tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
            tp.setTextSize(22f);
            tp.setColor(muted ? Color.rgb(255, 148, 158) : Color.rgb(246, 249, 255));
            String cnLabel = (i == 1) ? "铃声通知" : MIXER_LABELS_CN[i];
            c.drawText(cnLabel, rowLeft + 74f, y0 + 42f, tp);

            tp.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
            tp.setTextSize(11.5f);
            tp.setColor(muted ? Color.rgb(232, 82, 96) : Color.argb(165, 174, 190, 212));
            c.drawText(MIXER_LABELS_EN[i], rowLeft + 74f, y0 + 66f, tp);

            // Subtle divider separating Mute Pod & Precision Fader Bay
            p.setStyle(Paint.Style.FILL);
            p.setColor(Color.argb(54, 196, 212, 232));
            c.drawRect(316f, y0 + 16f, 317.5f, y1 - 16f, p);

            // Precision Tactical Fader Bay (x: 326..740, height: 50px)
            float gTop = y0 + 22f;
            float gBot = y1 - 22f;
            drawEndfieldTacticalGauge(c, trackLeft, gTop, trackRight, gBot, frac, muted,
                    primaryHighlight, draggingThis, max - min,
                    (i == 0 && musicPlaying && !muted) ? specBlend : 0f, nowMs);

            // Right Digital Readout Column (x: 748..830): % + hardware step telemetry
            tp.setTextAlign(Paint.Align.RIGHT);
            tp.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
            tp.setTextSize(muted ? 21f : 26f);
            tp.setColor(muted ? Color.rgb(238, 76, 92)
                    : (primaryHighlight ? Color.rgb(255, 230, 0) : Color.rgb(238, 244, 252)));
            c.drawText(muted ? "MUTE" : (pct + "%"), rowRight - 14f, y0 + 46f, tp);

            tp.setTextSize(12.5f);
            tp.setColor(Color.argb(165, 176, 192, 212));
            String subInfo = muted ? "00/" + String.format(Locale.US, "%02d", max)
                    : String.format(Locale.US, "%02d/%02d", cur, max);
            c.drawText(subInfo, rowRight - 14f, y0 + 70f, tp);
        }

        // Bottom 3 Tactical Preset Buttons (y: 662..726)
        drawTacticalMixerButton(c, new RectF(186f, 662f, 392f, 726f),
                anyNonAlarmOn ? "一键静音" : "恢复声音", !anyNonAlarmOn, !anyNonAlarmOn ? Color.rgb(255, 230, 0) : Color.rgb(232, 52, 68));
        drawTacticalMixerButton(c, new RectF(408f, 662f, 616f, 726f),
                "均衡 50%", false, Color.rgb(218, 228, 242));
        drawTacticalMixerButton(c, new RectF(632f, 662f, 838f, 726f),
                "媒体满格", false, Color.rgb(255, 230, 0));

        if (layer >= 0) c.restoreToCount(layer);
    }

    /**
     * Page 1 ("02 媒体·应用"): Master Media Console + Live Active Audio Apps Deck (网易云音乐 / 哔哩哔哩 / etc.).
     */
    private void drawVolumePageMediaApps(Canvas c, AudioManager am,
                                         List<HudNotificationListener.MediaSnapshot> mediaApps,
                                         long nowMs, boolean musicPlaying, float specBlend, float alphaScale) {
        int layer = (alphaScale < 0.995f)
                ? c.saveLayerAlpha(166f, 210f, 858f, 742f, Math.round(alphaScale * 255f))
                : -1;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);

        int max = 15, min = 0, cur = 8;
        if (am != null) {
            try {
                max = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                min = (android.os.Build.VERSION.SDK_INT >= 28) ? am.getStreamMinVolume(AudioManager.STREAM_MUSIC) : 0;
                cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            } catch (Throwable ignored) {}
        }
        float frac = (max > min) ? Math.max(0f, Math.min(1f, (cur - min) / (float) (max - min))) : 0f;
        int pct = Math.round(frac * 100f);
        boolean muted = (cur <= min);
        boolean draggingMaster = (volumeGestureMode == VOL_GESTURE_SLIDER && activeVolumeDragCol == 10);

        // ---- SECTION A: Master Media Console Hero Module (y: 224..402, x: 186..838) ----
        RectF heroR = new RectF(186f, 224f, 838f, 402f);
        Path heroPath = buildChamferedRect(heroR.left, heroR.top, heroR.right, heroR.bottom, 14f);
        p.setStyle(Paint.Style.FILL);
        p.setColor(muted ? Color.argb(224, 38, 16, 22) : Color.argb(232, 16, 21, 30));
        c.drawPath(heroPath, p);

        // Subtle live 28-bar audio spectrum dancing in upper background of Master Media Console!
        c.save();
        c.clipPath(heroPath);
        if (musicPlaying && !muted && specBlend > 0.02f) {
            int bars = 28;
            float bw = (heroR.width() - 40f) / bars;
            p.setStyle(Paint.Style.FILL);
            for (int b = 0; b < bars; b++) {
                float e = specBands[b % specBands.length] * specBlend;
                float bh = 4f + e * 62f;
                float bx = heroR.left + 20f + b * bw;
                p.setColor(Color.argb(38, 255, 230, 0));
                c.drawRect(bx + 2f, heroR.top + 88f - bh, bx + bw - 4f, heroR.top + 88f, p);
            }
        }
        c.restore();

        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(draggingMaster ? 2.6f : 1.6f);
        p.setColor(muted ? Color.argb(175, 232, 52, 68)
                : (draggingMaster ? Color.rgb(255, 230, 0) : Color.argb(115, 255, 230, 0)));
        c.drawPath(heroPath, p);

        // Top-left gold accent bar + Speaker Mute Pod + Title + Live Audio Output Route Badge
        int masterAccent = muted ? Color.rgb(232, 52, 68) : Color.rgb(255, 230, 0);
        RectF spkPod = new RectF(202f, 240f, 250f, 288f);
        Path spkPath = buildChamferedRect(spkPod.left, spkPod.top, spkPod.right, spkPod.bottom, 8f);
        p.setStyle(Paint.Style.FILL);
        p.setColor(muted ? Color.argb(72, 232, 52, 68) : Color.argb(48, 255, 230, 0));
        c.drawPath(spkPath, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.4f);
        p.setColor(muted ? Color.argb(170, 232, 52, 68) : Color.argb(130, 255, 230, 0));
        c.drawPath(spkPath, p);
        drawVectorSpeakerIcon(c, spkPod.centerX(), spkPod.centerY(), 26f, muted, masterAccent);

        tp.setTextAlign(Paint.Align.LEFT);
        tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tp.setTextSize(28f);
        tp.setColor(muted ? Color.rgb(255, 148, 158) : Color.rgb(248, 251, 255));
        c.drawText("媒体总音量", 264f, 268f, tp);

        String routeLbl = resolveAudioOutputRouteLabel(am);
        tp.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        tp.setTextSize(14f);
        tp.setColor(Color.rgb(72, 214, 255));
        c.drawText("OUT // " + routeLbl, 264f, 290f, tp);

        // Top-right Hero Readout (% + Step)
        tp.setTextAlign(Paint.Align.RIGHT);
        tp.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        tp.setTextSize(muted ? 32f : 40f);
        tp.setColor(masterAccent);
        c.drawText(muted ? "MUTED" : (pct + "%"), 820f, 274f, tp);

        tp.setTextSize(14f);
        tp.setColor(Color.argb(185, 186, 200, 220));
        c.drawText(String.format(Locale.US, "STEP %02d / %02d", cur, max), 820f, 295f, tp);

        // Bottom Row inside Master Hero: [-] button + 484px Wide Endfield Fader + [+] button (y: 314..382)
        drawStepNudgeBtn(c, new RectF(200f, 316f, 256f, 380f), "−", !muted);
        drawEndfieldTacticalGauge(c, 270f, 318f, 754f, 378f, frac, muted,
                true, draggingMaster, max - min,
                (musicPlaying && !muted) ? specBlend : 0f, nowMs);
        drawStepNudgeBtn(c, new RectF(768f, 316f, 824f, 380f), "+", cur < max);

        // ---- SECTION B: Active Audio Apps Deck (y: 414..648, x: 186..838) ----
        tp.setTextAlign(Paint.Align.LEFT);
        tp.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        tp.setTextSize(15f);
        tp.setColor(Color.argb(200, 198, 212, 232));
        c.drawText("ACTIVE AUDIO APPS // 在播媒体软件", 192f, 434f, tp);

        tp.setTextAlign(Paint.Align.RIGHT);
        tp.setColor(Color.rgb(255, 230, 0));
        c.drawText(mediaApps.size() + " SOURCES", 832f, 434f, tp);

        final float appStartY = 446f;
        final float appH = 94f;
        final float appStepY = 104f;
        for (int idx = 0; idx < 2; idx++) {
            float ay0 = appStartY + idx * appStepY;
            float ay1 = ay0 + appH;
            RectF cardR = new RectF(186f, ay0, 838f, ay1);
            if (idx < mediaApps.size()) {
                drawActiveAudioAppCard(c, cardR, mediaApps.get(idx), idx, nowMs);
            } else {
                // Sleek empty standby bay if only 1 app exists
                Path emptyP = buildChamferedRect(cardR.left, cardR.top, cardR.right, cardR.bottom, 12f);
                p.setStyle(Paint.Style.FILL);
                p.setColor(Color.argb(165, 15, 19, 27));
                c.drawPath(emptyP, p);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(1.2f);
                p.setColor(Color.argb(65, 170, 186, 208));
                c.drawPath(emptyP, p);
                tp.setTextAlign(Paint.Align.CENTER);
                tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL));
                tp.setTextSize(20f);
                tp.setColor(Color.argb(135, 176, 190, 210));
                c.drawText("待机音频槽位 · 打开音乐或视频应用后自动接入", cardR.centerX(), cardR.centerY() + 7f, tp);
            }
        }

        // ---- SECTION C: Bottom 2 Tactical Action Buttons (y: 662..726) ----
        drawTacticalMixerButton(c, new RectF(186f, 662f, 504f, 726f),
                "调起 ZUI 分应用音量", false, Color.rgb(72, 214, 255));
        drawTacticalMixerButton(c, new RectF(520f, 662f, 838f, 726f),
                muted ? "恢复媒体声音" : "媒体一键静音", muted, muted ? Color.rgb(255, 230, 0) : Color.rgb(232, 52, 68));

        if (layer >= 0) c.restoreToCount(layer);
    }

    private void drawActiveAudioAppCard(Canvas c, RectF r, HudNotificationListener.MediaSnapshot app,
                                        int idx, long nowMs) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);

        String pkg = (app.packageName != null) ? app.packageName : "";
        boolean isNetEase = HudNotificationListener.PKG_NETEASE.equals(pkg);
        boolean isBili = pkg.contains("bilibili");
        boolean isQQ = pkg.contains("qqmusic");
        int brandColor = isNetEase ? Color.rgb(236, 62, 74)
                : (isBili ? Color.rgb(56, 206, 255)
                : (isQQ ? Color.rgb(46, 214, 126) : Color.rgb(255, 230, 0)));
        String appTitle = isNetEase ? "网易云音乐"
                : (isBili ? "哔哩哔哩"
                : (isQQ ? "QQ音乐" : (app.sourceLabel != null ? app.sourceLabel : "媒体应用")));

        Path cardPath = buildChamferedRect(r.left, r.top, r.right, r.bottom, 12f);
        p.setStyle(Paint.Style.FILL);
        p.setColor(app.playing ? Color.argb(232, 21, 27, 38) : Color.argb(212, 16, 20, 28));
        c.drawPath(cardPath, p);

        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(app.playing ? 2.0f : 1.3f);
        p.setColor(app.playing
                ? Color.argb(185, Color.red(brandColor), Color.green(brandColor), Color.blue(brandColor))
                : Color.argb(85, 178, 194, 216));
        c.drawPath(cardPath, p);

        // Left brand accent spine
        p.setStyle(Paint.Style.FILL);
        p.setColor(app.playing ? brandColor : Color.argb(135, Color.red(brandColor), Color.green(brandColor), Color.blue(brandColor)));
        c.drawRect(r.left + 10f, r.top + 14f, r.left + 15f, r.bottom - 14f, p);

        // App Icon / Album Cover thumbnail (62x62 at x: 204..266)
        RectF iconR = new RectF(r.left + 20f, r.centerY() - 31f, r.left + 82f, r.centerY() + 31f);
        Bitmap thumb = (app.albumArt != null && !app.albumArt.isRecycled()) ? app.albumArt : getVolumeAppIcon(pkg);
        c.save();
        Path iconClip = new Path();
        iconClip.addRoundRect(iconR, 12f, 12f, Path.Direction.CW);
        c.clipPath(iconClip);
        if (thumb != null && !thumb.isRecycled()) {
            int tw = thumb.getWidth(), th = thumb.getHeight();
            int side = Math.min(tw, th);
            c.drawBitmap(thumb, new Rect((tw - side) / 2, (th - side) / 2, (tw + side) / 2, (th + side) / 2), iconR, p);
        } else {
            p.setColor(Color.argb(220, 28, 34, 46));
            c.drawRect(iconR, p);
            tp.setTextAlign(Paint.Align.CENTER);
            tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
            tp.setTextSize(26f);
            tp.setColor(brandColor);
            c.drawText(appTitle.substring(0, 1), iconR.centerX(), iconR.centerY() + 9f, tp);
        }
        c.restore();
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.6f);
        p.setColor(Color.argb(120, 255, 255, 255));
        c.drawRoundRect(iconR, 12f, 12f, p);

        // Middle Info Block (x: 280..576)
        float infoX = r.left + 96f;
        float infoW = 294f;
        tp.setTextAlign(Paint.Align.LEFT);
        tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tp.setTextSize(23f);
        tp.setColor(Color.rgb(248, 251, 255));
        c.drawText(appTitle, infoX, r.top + 33f, tp);

        // Status pill next to app title (LIVE / PAUSED / STANDBY)
        float badgeX = infoX + tp.measureText(appTitle) + 12f;
        String stText = app.playing ? "LIVE" : (app.active ? "PAUSED" : "待机");
        tp.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        tp.setTextSize(13f);
        float bw = tp.measureText(stText) + 16f;
        if (badgeX + bw < infoX + infoW) {
            RectF stR = new RectF(badgeX, r.top + 13f, badgeX + bw, r.top + 35f);
            p.setStyle(Paint.Style.FILL);
            p.setColor(app.playing
                    ? Color.argb(64, Color.red(brandColor), Color.green(brandColor), Color.blue(brandColor))
                    : Color.argb(42, 180, 194, 214));
            c.drawRoundRect(stR, 5f, 5f, p);
            tp.setTextAlign(Paint.Align.CENTER);
            tp.setColor(app.playing ? brandColor : Color.argb(185, 190, 204, 222));
            c.drawText(stText, stR.centerX(), stR.centerY() + 5f, tp);
            tp.setTextAlign(Paint.Align.LEFT);
        }

        // Track / Video Title
        tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL));
        tp.setTextSize(18f);
        tp.setColor(Color.argb(200, 210, 222, 238));
        String trackLine = (app.title != null && !app.title.isEmpty()) ? app.title : "轻点右侧按键直接控制播放";
        c.drawText(fitText(tp, trackLine, infoW), infoX, r.top + 61f, tp);

        // Bottom Micro Bar: Independent Session Volume (if supported by MediaController) OR Live Progress + Mini EQ
        int[] volInfo = HudNotificationListener.getSessionVolumeInfo(pkg);
        float barY = r.bottom - 17f;
        if (volInfo != null && volInfo[3] > 0) {
            float vFrac = Math.max(0f, Math.min(1f, volInfo[2] / (float) volInfo[3]));
            p.setStyle(Paint.Style.FILL);
            p.setColor(Color.argb(55, 200, 215, 236));
            c.drawRoundRect(new RectF(infoX, barY, infoX + infoW, barY + 7f), 3f, 3f, p);
            p.setColor(brandColor);
            c.drawRoundRect(new RectF(infoX, barY, infoX + Math.max(8f, infoW * vFrac), barY + 7f), 3f, 3f, p);
        } else {
            float prog = (app.durationMs > 0L)
                    ? Math.max(0f, Math.min(1f, app.livePositionMs() / (float) app.durationMs))
                    : (app.playing ? 0.42f : 0f);
            p.setStyle(Paint.Style.FILL);
            p.setColor(Color.argb(46, 190, 206, 226));
            c.drawRoundRect(new RectF(infoX, barY, infoX + infoW - 56f, barY + 5f), 2.5f, 2.5f, p);
            if (prog > 0.005f) {
                p.setColor(app.playing ? brandColor : Color.argb(145, 205, 218, 236));
                c.drawRoundRect(new RectF(infoX, barY, infoX + Math.max(8f, (infoW - 56f) * prog), barY + 5f), 2.5f, 2.5f, p);
            }
            // 5-bar mini animated EQ on right of progress line
            for (int eq = 0; eq < 5; eq++) {
                float eh = app.playing
                        ? (4f + (float) (Math.sin(nowMs * 0.014 + eq * 1.4 + idx) * 0.5 + 0.5) * 12f)
                        : 3f;
                float ex = infoX + infoW - 44f + eq * 9f;
                p.setColor(app.playing ? brandColor : Color.argb(80, 180, 196, 216));
                c.drawRect(ex, barY + 5f - eh, ex + 5f, barY + 5f, p);
            }
        }

        // Right Per-App Transport Buttons: [⏮] [▶ / ❚❚] [⏭] (x: 592..826)
        boolean flashActive = (nowMs < volumeAppFlashUntilMs);
        drawAppTransportBtn(c, new RectF(592f, r.centerY() - 28f, 660f, r.centerY() + 28f),
                -1, false, flashActive && (pkg + ":prev").equals(volumeAppFlashTag), brandColor);
        drawAppTransportBtn(c, new RectF(670f, r.centerY() - 30f, 746f, r.centerY() + 30f),
                0, app.playing, flashActive && (pkg + ":play").equals(volumeAppFlashTag), brandColor);
        drawAppTransportBtn(c, new RectF(756f, r.centerY() - 28f, 824f, r.centerY() + 28f),
                1, false, flashActive && (pkg + ":next").equals(volumeAppFlashTag), brandColor);
    }

    private static void drawEndfieldTacticalGauge(Canvas c, float left, float top, float right, float bottom,
                                                  float frac, boolean muted, boolean yellowAccent, boolean dragging,
                                                  int stepCount, float liveSpecBlend, long nowMs) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        float w = right - left;
        Path bayPath = buildChamferedRect(left, top, right, bottom, 8f);

        // Recessed dark obsidian gauge bay
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(232, 8, 11, 17));
        c.drawPath(bayPath, p);

        c.save();
        c.clipPath(bayPath);

        // Quarter grid dividers + bottom hardware step notches
        p.setColor(Color.argb(38, 182, 200, 224));
        for (int q = 1; q <= 3; q++) {
            float qx = left + w * (q / 4f);
            c.drawRect(qx - 0.8f, top, qx + 0.8f, bottom, p);
        }
        int steps = Math.max(4, Math.min(20, stepCount));
        p.setColor(Color.argb(56, 176, 194, 218));
        for (int s = 1; s < steps; s++) {
            float sx = left + w * (s / (float) steps);
            c.drawRect(sx - 0.7f, bottom - 7f, sx + 0.7f, bottom, p);
        }

        // Bold straight-ended Endfield fill + fine 45° micro-hatch + forward glow + vertical end-cap
        float fillW = muted ? 0f : (w * Math.max(0f, Math.min(1f, frac)));
        if (fillW > 2f) {
            float fillRight = left + fillW;
            RectF fillRect = new RectF(left, top, fillRight, bottom);

            p.setStyle(Paint.Style.FILL);
            p.setColor(Color.WHITE);
            p.setShader(new LinearGradient(left, 0f, fillRight, 0f,
                    yellowAccent
                            ? new int[]{Color.argb(224, 206, 172, 0), Color.rgb(255, 232, 18)}
                            : new int[]{Color.argb(200, 168, 184, 206), Color.rgb(240, 246, 254)},
                    null, Shader.TileMode.CLAMP));
            c.drawRect(fillRect, p);
            p.setShader(null);

            // Fine 45° Endfield diagonal micro-hatch
            c.save();
            c.clipRect(fillRect);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(2.0f);
            p.setColor(Color.argb(yellowAccent ? 42 : 34, 10, 14, 22));
            for (float hx = left - 52f; hx < fillRight + 52f; hx += 13f) {
                c.drawLine(hx, bottom + 4f, hx + 28f, top - 4f, p);
            }
            // Machined top specular hairline
            p.setStyle(Paint.Style.FILL);
            p.setColor(Color.argb(yellowAccent ? 155 : 130, 255, 255, 255));
            c.drawRect(left, top, fillRight, top + 2.2f, p);

            // Subtle live VU acoustic shimmer pulse along top rail when audio is active
            if (liveSpecBlend > 0.02f) {
                float pulse = (float) (Math.sin(nowMs * 0.016) * 0.5 + 0.5);
                p.setColor(Color.argb(Math.round((45f + 60f * pulse) * liveSpecBlend), 255, 255, 255));
                c.drawRect(left, bottom - 3.5f, fillRight, bottom, p);
            }
            c.restore();

            // Forward luminous glow spill past straight vertical end-cap
            p.setStyle(Paint.Style.FILL);
            p.setColor(Color.WHITE);
            p.setShader(new LinearGradient(fillRight, 0f, Math.min(right, fillRight + 24f), 0f,
                    yellowAccent ? Color.argb(78, 255, 232, 24) : Color.argb(58, 238, 246, 255),
                    Color.TRANSPARENT, Shader.TileMode.CLAMP));
            c.drawRect(fillRight, top, Math.min(right, fillRight + 24f), bottom, p);
            p.setShader(null);

            // Razor-sharp straight vertical end-cap bar
            float capW = dragging ? 6.0f : 3.8f;
            p.setColor(yellowAccent ? Color.rgb(255, 253, 236) : Color.rgb(255, 230, 0));
            c.drawRect(fillRight - capW, top, fillRight, bottom, p);
        } else if (muted) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(2.4f);
            p.setColor(Color.argb(70, 232, 52, 68));
            for (float hx = left - 52f; hx < right + 52f; hx += 16f) {
                c.drawLine(hx, bottom + 4f, hx + 28f, top - 4f, p);
            }
        }
        c.restore();

        // Recessed chamfer border + precision top/bottom pointer ticks at live cursor
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(dragging ? 2.2f : 1.3f);
        p.setColor(muted ? Color.argb(150, 232, 52, 68)
                : (dragging ? Color.rgb(255, 230, 0) : Color.argb(98, 182, 198, 220)));
        c.drawPath(bayPath, p);

        if (!muted && fillW > 2f) {
            float curX = left + fillW;
            p.setStyle(Paint.Style.FILL);
            p.setColor(yellowAccent ? Color.rgb(255, 230, 0) : Color.rgb(236, 242, 252));
            float tickH = dragging ? 6.5f : 4.5f;
            c.drawRect(curX - 2.4f, top - tickH, curX + 1.2f, top - 0.5f, p);
            c.drawRect(curX - 2.4f, bottom + 0.5f, curX + 1.2f, bottom + tickH, p);
        }
    }

    private static void drawVectorSpeakerIcon(Canvas c, float cx, float cy, float size, boolean muted, int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        float s = size * 0.5f;
        Path cone = new Path();
        cone.moveTo(cx - s * 0.85f, cy - s * 0.34f);
        cone.lineTo(cx - s * 0.38f, cy - s * 0.34f);
        cone.lineTo(cx + s * 0.14f, cy - s * 0.78f);
        cone.lineTo(cx + s * 0.14f, cy + s * 0.78f);
        cone.lineTo(cx - s * 0.38f, cy + s * 0.34f);
        cone.lineTo(cx - s * 0.85f, cy + s * 0.34f);
        cone.close();
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
        c.drawPath(cone, p);

        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(2.2f);
        if (muted) {
            c.drawLine(cx + s * 0.36f, cy - s * 0.34f, cx + s * 0.92f, cy + s * 0.34f, p);
            c.drawLine(cx + s * 0.92f, cy - s * 0.34f, cx + s * 0.36f, cy + s * 0.34f, p);
        } else {
            RectF a1 = new RectF(cx - s * 0.12f, cy - s * 0.44f, cx + s * 0.62f, cy + s * 0.44f);
            RectF a2 = new RectF(cx - s * 0.04f, cy - s * 0.72f, cx + s * 0.92f, cy + s * 0.72f);
            c.drawArc(a1, -46f, 92f, false, p);
            c.drawArc(a2, -48f, 96f, false, p);
        }
    }

    private static void drawStepNudgeBtn(Canvas c, RectF r, String symbol, boolean enabled) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        Path path = buildChamferedRect(r.left, r.top, r.right, r.bottom, 8f);
        p.setStyle(Paint.Style.FILL);
        p.setColor(enabled ? Color.argb(224, 28, 34, 46) : Color.argb(145, 18, 22, 30));
        c.drawPath(path, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.6f);
        p.setColor(enabled ? Color.argb(135, 255, 230, 0) : Color.argb(58, 160, 174, 196));
        c.drawPath(path, p);

        tp.setTextAlign(Paint.Align.CENTER);
        tp.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        tp.setTextSize(34f);
        tp.setColor(enabled ? Color.rgb(255, 236, 92) : Color.argb(95, 170, 184, 206));
        c.drawText(symbol, r.centerX(), r.centerY() + 11f, tp);
    }

    private static void drawAppTransportBtn(Canvas c, RectF r, int type, boolean playing, boolean flash, int brandColor) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Path path = buildChamferedRect(r.left, r.top, r.right, r.bottom, 9f);
        boolean primary = (type == 0);
        p.setStyle(Paint.Style.FILL);
        if (flash) {
            p.setColor(Color.rgb(255, 230, 0));
        } else if (primary && playing) {
            p.setColor(brandColor);
        } else {
            p.setColor(primary ? Color.argb(228, 34, 41, 54) : Color.argb(205, 24, 29, 39));
        }
        c.drawPath(path, p);

        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(primary ? 1.8f : 1.3f);
        p.setColor(flash ? Color.WHITE
                : (primary ? Color.argb(165, 255, 255, 255) : Color.argb(92, 188, 202, 224)));
        c.drawPath(path, p);

        int fg = (flash || (primary && playing)) ? Color.rgb(14, 17, 23) : Color.rgb(242, 246, 254);
        p.setStyle(Paint.Style.FILL);
        p.setColor(fg);
        float cx = r.centerX(), cy = r.centerY();

        if (type == 0) {
            if (playing) {
                c.drawRoundRect(new RectF(cx - 10f, cy - 12f, cx - 3f, cy + 12f), 2f, 2f, p);
                c.drawRoundRect(new RectF(cx + 3f, cy - 12f, cx + 10f, cy + 12f), 2f, 2f, p);
            } else {
                Path tri = new Path();
                tri.moveTo(cx - 8f, cy - 13f);
                tri.lineTo(cx + 13f, cy);
                tri.lineTo(cx - 8f, cy + 13f);
                tri.close();
                c.drawPath(tri, p);
            }
        } else if (type < 0) {
            c.drawRect(cx - 12f, cy - 10f, cx - 8f, cy + 10f, p);
            Path tri = new Path();
            tri.moveTo(cx + 11f, cy - 10f);
            tri.lineTo(cx - 6f, cy);
            tri.lineTo(cx + 11f, cy + 10f);
            tri.close();
            c.drawPath(tri, p);
        } else {
            Path tri = new Path();
            tri.moveTo(cx - 11f, cy - 10f);
            tri.lineTo(cx + 6f, cy);
            tri.lineTo(cx - 11f, cy + 10f);
            tri.close();
            c.drawPath(tri, p);
            c.drawRect(cx + 8f, cy - 10f, cx + 12f, cy + 10f, p);
        }
    }

    private static void drawTacticalMixerButton(Canvas c, RectF r, String label, boolean solidGold, int ledColor) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        Path path = buildChamferedRect(r.left, r.top, r.right, r.bottom, 10f);

        p.setStyle(Paint.Style.FILL);
        p.setColor(solidGold ? Color.rgb(255, 230, 0) : Color.argb(226, 24, 30, 40));
        c.drawPath(path, p);

        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.8f);
        p.setColor(solidGold ? Color.rgb(255, 245, 148) : Color.argb(115, 192, 206, 226));
        c.drawPath(path, p);

        // Tactical status LED strip on left inside button
        p.setStyle(Paint.Style.FILL);
        p.setColor(solidGold ? Color.rgb(18, 22, 30) : ledColor);
        c.drawRect(r.left + 12f, r.top + 16f, r.left + 17f, r.bottom - 16f, p);

        tp.setTextAlign(Paint.Align.CENTER);
        tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tp.setTextSize(23f);
        tp.setColor(solidGold ? Color.rgb(14, 17, 23) : Color.rgb(238, 244, 252));
        c.drawText(label, r.centerX() + 5f, r.centerY() + 8f, tp);
    }

    /**
     * Full-Dial Endfield Linear Optical Luminance Console ("OPTICAL // LUMINANCE CONSOLE"):
     * - ZERO awkward rotary ring dragging!
     * - Giant hero luminance percentage + tappable AUTO/MANUAL mode badge
     * - Massive 672x104px straight-ended Endfield 45° micro-hatch horizontal luminance gauge (buttery 1:1 slide!)
     * - 4 tactical quick presets: 自动 / 夜间 15% / 室内 50% / 高亮 95%
     */
    private void drawInDialBrightness(Canvas c, int w, int h, long nowMs) {
        final float cx = w * 0.5f;
        final float cy = h * 0.502f; // 492px
        final float dialR = 424f;

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);

        // 1) Frosted Obsidian Circular Chassis + Titanium Bezel + Endfield Gold Arcs
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(242, 11, 14, 20));
        c.drawCircle(cx, cy, dialR, p);

        int glowAlpha = Math.round(22 + brightnessFrac * 42);
        p.setColor(Color.WHITE);
        p.setShader(new RadialGradient(cx, 360f, dialR * 0.90f,
                new int[]{Color.argb(glowAlpha, 255, 230, 0), Color.argb(14, 255, 196, 40), Color.TRANSPARENT},
                new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, dialR, p);
        p.setShader(null);

        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(5f);
        p.setColor(Color.argb(150, 154, 166, 182));
        c.drawCircle(cx, cy, dialR, p);

        p.setStrokeWidth(1.8f);
        p.setColor(Color.argb(62, 210, 224, 240));
        c.drawCircle(cx, cy, dialR - 14f, p);

        RectF outerOval = new RectF(cx - dialR, cy - dialR, cx + dialR, cy + dialR);
        p.setStrokeWidth(8.5f);
        p.setStrokeCap(Paint.Cap.BUTT);
        p.setColor(Color.rgb(255, 230, 0));
        c.drawArc(outerOval, -118f, 56f, false, p);
        c.drawArc(outerOval, 62f, 56f, false, p);

        // 2) Header: OPTICAL // LUMINANCE CONSOLE + "屏幕亮度控制"
        tp.setTextAlign(Paint.Align.CENTER);
        tp.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        tp.setTextSize(19f);
        tp.setLetterSpacing(0.14f);
        tp.setColor(Color.rgb(255, 230, 0));
        c.drawText("OPTICAL // LUMINANCE CONSOLE", cx, 148f, tp);
        tp.setLetterSpacing(0f);

        tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tp.setTextSize(38f);
        tp.setColor(Color.rgb(248, 250, 255));
        c.drawText("屏幕亮度控制", cx, 195f, tp);

        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(120, 255, 230, 0));
        c.drawRect(260f, 212f, 764f, 215f, p);

        // 3) Clean Giant Hero Readout + Tappable AUTO/MANUAL Pill (y: 256..400)
        float frac = Math.max(0.03f, Math.min(1f, brightnessFrac));
        int pct = Math.round(frac * 100f);

        tp.setTextAlign(Paint.Align.CENTER);
        tp.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        tp.setTextSize(104f);
        tp.setColor(Color.rgb(252, 253, 255));
        c.drawText(pct + "%", cx, 326f, tp);

        String modeTag = brightnessAutoMode ? "AUTO · 自动亮度已开启" : (pct <= 20 ? "NIGHT · 护眼微光" : "MANUAL · 手动锁定");
        RectF modePill = new RectF(cx - 134f, 350f, cx + 134f, 396f);
        p.setStyle(Paint.Style.FILL);
        p.setColor(brightnessAutoMode ? Color.argb(220, 255, 230, 0) : Color.argb(200, 26, 32, 44));
        c.drawRoundRect(modePill, 22f, 22f, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.8f);
        p.setColor(Color.argb(155, 255, 230, 0));
        c.drawRoundRect(modePill, 22f, 22f, p);

        tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tp.setTextSize(22f);
        tp.setColor(brightnessAutoMode ? Color.rgb(16, 19, 24) : Color.rgb(255, 232, 92));
        c.drawText(modeTag, modePill.centerX(), modePill.centerY() + 8f, tp);

        // 4) MASSIVE Straight-Ended Endfield Horizontal Luminance Gauge (x: 176..848, y: 438..540 -> 672x102px!)
        float bL = 176f, bR = 848f, bT = 438f, bB = 540f;
        Path barFrame = buildChamferedRect(bL, bT, bR, bB, 14f);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(232, 10, 13, 20));
        c.drawPath(barFrame, p);

        c.save();
        c.clipPath(barFrame);
        // Subtle 10-division vertical grid hairlines inside gauge
        p.setColor(Color.argb(40, 185, 200, 222));
        for (int g = 1; g < 10; g++) {
            float gx = bL + (bR - bL) * (g / 10f);
            c.drawRect(gx - 0.8f, bT, gx + 0.8f, bB, p);
        }

        // Straight-Ended Acid-Yellow Luminance Fill + Fine 45° Micro-Hatch + Vertical End-Cap!
        float fillX = bL + (bR - bL) * frac;
        RectF bFillRect = new RectF(bL, bT, fillX, bB);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.WHITE); // Full alpha=255 before LinearGradient!
        p.setShader(new LinearGradient(bL, 0f, fillX, 0f,
                new int[]{Color.argb(225, 212, 180, 0), Color.rgb(255, 234, 18)},
                null, Shader.TileMode.CLAMP));
        c.drawRect(bFillRect, p);
        p.setShader(null);

        c.save();
        c.clipRect(bFillRect);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2.4f);
        p.setColor(Color.argb(38, 10, 14, 22));
        for (float hx = bL - 110f; hx < fillX + 110f; hx += 16f) {
            c.drawLine(hx, bB + 4f, hx + 64f, bT - 4f, p);
        }
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(150, 255, 255, 255));
        c.drawRect(bL, bT, fillX, bT + 2.5f, p);
        c.restore();

        // Forward soft luminance glow spill + razor-sharp straight vertical end-cap bar
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.WHITE);
        p.setShader(new LinearGradient(fillX, 0f, Math.min(bR, fillX + 32f), 0f,
                Color.argb(78, 255, 232, 24), Color.TRANSPARENT, Shader.TileMode.CLAMP));
        c.drawRect(fillX, bT, Math.min(bR, fillX + 32f), bB, p);
        p.setShader(null);

        float bCapW = (activeBrightnessDragTarget == 2) ? 6.5f : 4.5f;
        p.setColor(Color.rgb(255, 253, 234));
        c.drawRect(fillX - bCapW, bT, fillX, bB, p);
        c.restore();

        // Crisp chamfered outer rim + top/bottom vertical pointer notches
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(activeBrightnessDragTarget == 2 ? 2.6f : 1.8f);
        p.setColor(activeBrightnessDragTarget == 2 ? Color.rgb(255, 230, 0) : Color.argb(125, 190, 204, 224));
        c.drawPath(barFrame, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.rgb(255, 230, 0));
        c.drawRect(fillX - 3.0f, bT - 6.0f, fillX + 1.5f, bT - 0.5f, p);
        c.drawRect(fillX - 3.0f, bB + 0.5f, fillX + 1.5f, bB + 6.0f, p);

        // Subtle left/right scale hint labels under the wide slider
        tp.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        tp.setTextSize(17f);
        tp.setColor(Color.argb(150, 186, 198, 216));
        tp.setTextAlign(Paint.Align.LEFT);
        c.drawText("MIN · 滑动调节亮度", bL + 4f, bB + 26f, tp);
        tp.setTextAlign(Paint.Align.RIGHT);
        c.drawText("MAX 100%", bR - 4f, bB + 26f, tp);

        // 5) 4 Big Tactical Quick-Preset Pills (y: 594..668, x: 192..832)
        String[] presetLabels = {"自动", "夜间 15%", "室内 50%", "高亮 95%"};
        boolean[] presetActive = {
                brightnessAutoMode,
                !brightnessAutoMode && Math.abs(pct - 15) <= 6,
                !brightnessAutoMode && Math.abs(pct - 50) <= 6,
                !brightnessAutoMode && Math.abs(pct - 95) <= 6
        };
        float pStart = 192f, pStep = 160f, pW = 148f;
        for (int i = 0; i < 4; i++) {
            float px0 = pStart + i * pStep;
            drawSettingsActionBtn(c, new RectF(px0, 594f, px0 + pW, 668f), presetLabels[i], presetActive[i]);
        }

        // 6) Bottom Close Pill (y: 718..782)
        RectF closeR = new RectF(336f, 718f, 688f, 782f);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(220, 32, 37, 46));
        c.drawRoundRect(closeR, 30f, 30f, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2.4f);
        p.setColor(Color.argb(175, 255, 230, 0));
        c.drawRoundRect(closeR, 30f, 30f, p);

        tp.setTextAlign(Paint.Align.CENTER);
        tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tp.setTextSize(26f);
        tp.setColor(Color.rgb(244, 248, 254));
        c.drawText("✕  关闭亮度台 · 返回时钟", closeR.centerX(), closeR.centerY() + 9f, tp);
        tp.setTextAlign(Paint.Align.LEFT);
    }

    private static Path buildChamferedRect(float l, float t, float r, float b, float cut) {
        Path path = new Path();
        path.moveTo(l, t);
        path.lineTo(r - cut, t);
        path.lineTo(r, t + cut);
        path.lineTo(r, b);
        path.lineTo(l + cut, b);
        path.lineTo(l, b - cut);
        path.close();
        return path;
    }

    /**
     * Full-Dial Giant Arknights: Endfield "电能报告 / 充能报告" Circular Power Wheel
     * Spans almost the entire 1024 x 980 central Watch dial when tapping the upper-left battery widget;
     * tapping again returns cleanly to the digital clock.
     */
    private void drawInDialPowerWheel(Canvas c, int w, int h, long nowMs) {
        final float cx = w * 0.5f;
        final float cy = h * 0.502f; // 492px -> dead-center inside central golden Watch ring!
        final int clampedPct = Math.max(0, Math.min(100, batteryPct));
        final boolean lowBat = (clampedPct <= 20);
        final boolean chgAnim = batteryCharging && (clampedPct < 100);
        final int ringColor = lowBat ? Color.rgb(238, 46, 62) : Color.rgb(255, 230, 0);
        final double secNow = nowMs / 1000.0;
        final double phase = secNow * (chgAnim ? 1.65 : 1.05);
        final float conduitWave = chgAnim ? (float) ((secNow * 0.95) % 1.0) : -1f;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);

        // 1) Outer Segmented Quadrant Power Arcs (exact Endfield 电能报告 design, nearly filling the entire dial!)
        float outerR = 422f;
        float arcThick = 42f;
        RectF outerOval = new RectF(cx - outerR, cy - outerR, cx + outerR, cy + outerR);

        // Upper-left warm amber (or crimson-amber when <=20%) segmented arc with live conduit wave while charging
        float loadFrac = batteryCharging
                ? Math.max(0.32f, Math.min(1f, batteryWatts / 25f))
                : Math.max(0.24f, Math.min(1f, batteryWatts / 15f));
        drawPowerQuadrantArc(c, outerOval, 183f, 84f, arcThick, 16, loadFrac,
                lowBat ? Color.rgb(232, 52, 68) : Color.rgb(255, 160, 44),
                lowBat ? Color.rgb(255, 134, 102) : Color.rgb(255, 214, 96),
                lowBat ? Color.argb(42, 238, 56, 74) : Color.argb(42, 255, 178, 68),
                conduitWave);
        // Subtle crisp outer/inner frame hairlines around upper-left arc
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.BUTT);
        p.setStrokeWidth(2.2f);
        p.setColor(Color.argb(120, 216, 224, 236));
        float arcOutR = outerR + arcThick * 0.5f + 4f;
        float arcInR = outerR - arcThick * 0.5f - 4f;
        c.drawArc(new RectF(cx - arcOutR, cy - arcOutR, cx + arcOutR, cy + arcOutR), 182f, 86f, false, p);
        c.drawArc(new RectF(cx - arcInR, cy - arcInR, cx + arcInR, cy + arcInR), 182f, 86f, false, p);

        // Bold outer mechanical trim bracket on upper-left arc
        float trimR = outerR + arcThick * 0.5f + 13f;
        RectF trimOval = new RectF(cx - trimR, cy - trimR, cx + trimR, cy + trimR);
        p.setStrokeWidth(9f);
        p.setColor(Color.argb(228, 226, 234, 244));
        c.drawArc(trimOval, 196f, 58f, false, p);

        // Lower-right ice-cyan segmented arc (stored capacity / reserve) with synchronized conduit wave while charging
        float genFrac = batteryCharging
                ? Math.max(0.40f, Math.min(1f, (clampedPct / 100f) * 0.65f + 0.35f))
                : (clampedPct / 100f);
        drawPowerQuadrantArc(c, outerOval, 3f, 84f, arcThick, 16, genFrac,
                Color.rgb(66, 200, 248), Color.rgb(168, 234, 255), Color.argb(40, 92, 206, 248),
                chgAnim ? (float) ((secNow * 0.95 + 0.5) % 1.0) : -1f);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2.2f);
        p.setColor(Color.argb(120, 216, 224, 236));
        c.drawArc(new RectF(cx - arcOutR, cy - arcOutR, cx + arcOutR, cy + arcOutR), 2f, 86f, false, p);
        c.drawArc(new RectF(cx - arcInR, cy - arcInR, cx + arcInR, cy + arcInR), 2f, 86f, false, p);

        p.setStrokeWidth(9f);
        p.setColor(Color.argb(228, 226, 234, 244));
        c.drawArc(trimOval, 16f, 58f, false, p);

        // 2) Flanking Endfield Telemetry Readout Bars (mirroring "8290 | 用电功率" & "发电功率 | 9800"!)
        //    Top-Right: Live Charging / Discharge Power (W)
        String pwrVal = (batteryWatts >= 0.1f)
                ? String.format(Locale.US, "%s%.1fW", batteryCharging ? "+" : "-", batteryWatts)
                : (batteryCharging ? "USB" : "IDLE");
        drawPowerFlankBar(c, cx + 16f, cy - 442f, 336f, 52f, 134f, pwrVal, batteryCharging ? "充能功率" : "实时功耗", true);

        //    Bottom-Left: Live Cell Voltage & Temp
        String cellVal = String.format(Locale.US, "%.2fV · %.1f°C", batteryVoltageMv / 1000f, batteryTempDeciC / 10f);
        drawPowerFlankBar(c, cx - 16f - 348f, cy + 388f, 348f, 52f, 118f, cellVal, "电芯状态", false);

        // 3) Giant Main Structural Titanium Bezel Ring + Dark Translucent Core
        float coreR = 368f;
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(226, 13, 16, 22));
        c.drawCircle(cx, cy, coreR, p);

        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(24f);
        p.setColor(Color.argb(188, 138, 146, 158));
        c.drawCircle(cx, cy, coreR, p);

        // 4) Signature Giant Luminous Progress Ring (Red when <=20%, Endfield Yellow otherwise!)
        float yellowR = 334f;
        RectF yellowOval = new RectF(cx - yellowR, cy - yellowR, cx + yellowR, cy + yellowR);
        float sweepDeg = Math.max(8f, 360f * (clampedPct / 100f));
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(34f);
        p.setColor(Color.argb(46, 220, 228, 238));
        c.drawCircle(cx, cy, yellowR, p);

        p.setColor(ringColor);
        c.drawArc(yellowOval, -90f, sweepDeg, false, p);

        // Crisp inner titanium hairline separating ring & dotted-wave core
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(3f);
        p.setColor(Color.argb(82, 230, 238, 248));
        c.drawCircle(cx, cy, 310f, p);

        // 4b) Clean Endfield In-Ring Converging Protocol Energy Pulses while charging (zero outer/ring glare!)
        if (chgAnim) {
            p.setStyle(Paint.Style.STROKE);
            for (int pr = 0; pr < 2; pr++) {
                float u = (float) ((secNow * 0.46 + pr * 0.5) % 1.0);
                float pulseR = 306f - u * 160f; // Converges smoothly inward from inner rim toward core
                float fade = (float) Math.sin(u * Math.PI);
                p.setStrokeWidth(2.6f + (1f - u) * 3.0f);
                p.setColor(Color.argb(Math.round(108f * fade),
                        Color.red(ringColor), Color.green(ringColor), Color.blue(ringColor)));
                c.drawCircle(cx, cy, pulseR, p);
            }
        }

        // 5) Animated Organic Undulating Dotted-Wave Holographic Core Mesh (12 lush concentric rings!)
        p.setStyle(Paint.Style.FILL);
        for (int ring = 0; ring < 12; ring++) {
            float baseR = 148f + ring * 12.2f;
            int dotCount = 68 + ring * 8;
            int alpha = Math.max(18, (chgAnim ? 90 : 78) - ring * 5);
            if (chgAnim && ring < 4) {
                p.setColor(lowBat
                        ? Color.argb(alpha, 255, 168, 174)
                        : Color.argb(alpha, 255, 242, 166));
            } else {
                p.setColor(Color.argb(alpha, 224, 234, 246));
            }
            for (int k = 0; k < dotCount; k++) {
                double th = (k / (double) dotCount) * Math.PI * 2.0;
                double wave = Math.sin(th * 3.0 + phase + ring * 0.22) * (20.0 + ring * 1.8)
                        + Math.cos(th * 5.0 - phase * 0.7 - ring * 0.16) * 10.5;
                float rDot = baseR + (float) wave;
                if (rDot > 302f) continue;
                c.drawCircle(cx + (float) Math.cos(th) * rDot, cy + (float) Math.sin(th) * rDot, 2.3f, p);
            }
        }
        p.setShader(new RadialGradient(cx, cy, 236f,
                new int[]{Color.argb(206, 12, 15, 20), Color.argb(122, 12, 15, 20), Color.TRANSPARENT},
                new float[]{0f, 0.64f, 1f}, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, 236f, p);
        p.setShader(null);

        // 6) Center Top Capsule Badge: "充能报告 ···" / "电能报告 ···" (sequential 3-dot animation while charging!)
        RectF tagR = new RectF(cx - 122f, cy - 178f, cx + 122f, cy - 120f);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.rgb(10, 12, 16));
        c.drawRoundRect(tagR, 29f, 29f, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2.8f);
        p.setColor(lowBat
                ? Color.argb(225, 242, 54, 70)
                : (batteryCharging ? Color.argb(215, 255, 230, 0) : Color.argb(135, 210, 222, 236)));
        c.drawRoundRect(tagR, 29f, 29f, p);

        tp.setTextAlign(Paint.Align.CENTER);
        tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tp.setTextSize(35f);
        tp.setColor(lowBat
                ? Color.rgb(255, 92, 106)
                : (batteryCharging ? Color.rgb(255, 230, 0) : Color.rgb(244, 248, 255)));
        c.drawText(batteryCharging ? "充能报告" : "电能报告", cx - 22f, tagR.centerY() + 12f, tp);

        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.rgb(242, 246, 252));
        c.drawRoundRect(new RectF(cx + 58f, tagR.centerY() - 14f, cx + 102f, tagR.centerY() + 14f), 14f, 14f, p);
        int activeDot = chgAnim ? ((int) (nowMs / 320L) % 3) : -1;
        for (int d = 0; d < 3; d++) {
            boolean lit = (d == activeDot);
            p.setColor(lit ? (lowBat ? Color.rgb(232, 38, 56) : Color.rgb(238, 178, 0)) : Color.rgb(14, 17, 22));
            c.drawCircle(cx + 70f + d * 10f, tagR.centerY(), lit ? 4.3f : 3.2f, p);
        }

        // 7) Giant Hero Center Readout: Live mAh + "/6900 mAh · 15%"
        tp.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        tp.setTextSize(144f);
        tp.setColor(lowBat ? Color.rgb(255, 86, 98) : Color.rgb(252, 253, 255));
        tp.setShadowLayer(12f, 0f, 4f, Color.argb(210, 0, 0, 0));
        c.drawText(String.valueOf(batteryCurMah), cx, cy + 26f, tp);
        tp.clearShadowLayer();

        tp.setTextSize(38f);
        tp.setColor(Color.argb(205, 200, 212, 226));
        c.drawText("/" + batteryMaxMah + " mAh  ·  " + clampedPct + "%", cx, cy + 82f, tp);

        // 8) Bottom Live Charge Time Remaining / Status (exact mirror of "00:00:00 / 后充满")
        String bot1, bot2;
        if (batteryCharging) {
            if (clampedPct >= 100) {
                bot1 = "00:00:00";
                bot2 = "已充满";
            } else if (batteryChargeRemainMs > 0L) {
                long sec = batteryChargeRemainMs / 1000L;
                bot1 = String.format(Locale.US, "%02d:%02d:%02d", sec / 3600L, (sec % 3600L) / 60L, sec % 60L);
                bot2 = "后充满";
            } else {
                bot1 = pwrVal;
                bot2 = (batteryWatts >= 15.0f) ? "极速快充中" : "充能中";
            }
        } else {
            bot1 = String.format(Locale.US, "%.2fV", batteryVoltageMv / 1000f);
            bot2 = lowBat ? "低电告警" : "正常供电";
        }
        tp.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        tp.setTextSize(50f);
        tp.setColor(batteryCharging ? Color.rgb(255, 232, 36) : Color.rgb(228, 236, 248));
        c.drawText(bot1, cx, cy + 158f, tp);

        tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tp.setTextSize(30f);
        tp.setColor(Color.argb(195, 200, 212, 226));
        c.drawText(bot2, cx, cy + 200f, tp);

        // 9) Subtle return hint tucked cleanly inside lower core
        tp.setTextAlign(Paint.Align.CENTER);
        tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tp.setTextSize(22f);
        tp.setColor(Color.argb(150, 190, 204, 220));
        c.drawText("再次点击左上电量栏返回时钟", cx, cy + 258f, tp);
        tp.setTextAlign(Paint.Align.LEFT);
    }

    private static void drawPowerFlankBar(Canvas c, float x, float y, float totalW, float h, float labelW,
                                          String valueText, String labelText, boolean valueFirst) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        float valW = totalW - labelW;

        RectF valR = valueFirst ? new RectF(x, y, x + valW, y + h) : new RectF(x + labelW, y, x + totalW, y + h);
        RectF lblR = valueFirst ? new RectF(x + valW, y, x + totalW, y + h) : new RectF(x, y, x + labelW, y + h);

        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(230, 24, 28, 36));
        c.drawRect(valR, p);
        p.setColor(Color.argb(222, 206, 214, 224));
        c.drawRect(lblR, p);

        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.8f);
        p.setColor(Color.argb(135, 222, 230, 242));
        c.drawRect(x, y, x + totalW, y + h, p);

        tp.setTextAlign(Paint.Align.CENTER);
        tp.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        tp.setTextSize(26f);
        tp.setColor(Color.rgb(248, 251, 255));
        c.drawText(valueText, valR.centerX(), valR.centerY() + 10f, tp);

        tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tp.setTextSize(23f);
        tp.setColor(Color.rgb(18, 21, 27));
        c.drawText(labelText, lblR.centerX(), lblR.centerY() + 8f, tp);
    }

    private static void drawPowerQuadrantArc(Canvas c, RectF oval, float startDeg, float totalSweepDeg,
                                             float strokeW, int segments, float fillFraction,
                                             int fillStartColor, int fillEndColor, int emptyColor,
                                             float chargeWavePhase) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(strokeW);
        p.setStrokeCap(Paint.Cap.BUTT);

        float gapDeg = 1.5f;
        float segSweep = (totalSweepDeg - gapDeg * (segments - 1)) / segments;
        float filledExact = Math.max(0f, Math.min(1f, fillFraction)) * segments;
        int filledCount = Math.max(1, Math.min(segments, (int) Math.ceil(filledExact)));
        float wavePos = (chargeWavePhase >= 0f) ? (chargeWavePhase * (filledCount + 2f) - 1f) : -99f;

        for (int i = 0; i < segments; i++) {
            float a0 = startDeg + i * (segSweep + gapDeg);
            if (i < filledExact) {
                float t = i / (float) Math.max(1, segments - 1);
                int r = Math.round(Color.red(fillStartColor) + (Color.red(fillEndColor) - Color.red(fillStartColor)) * t);
                int g = Math.round(Color.green(fillStartColor) + (Color.green(fillEndColor) - Color.green(fillStartColor)) * t);
                int b = Math.round(Color.blue(fillStartColor) + (Color.blue(fillEndColor) - Color.blue(fillStartColor)) * t);
                if (chargeWavePhase >= 0f) {
                    float dist = Math.abs(i - wavePos);
                    if (dist < 2.2f) {
                        float boost = (1f - dist / 2.2f);
                        boost *= boost;
                        r = Math.min(255, Math.round(r + (255 - r) * boost * 0.62f));
                        g = Math.min(255, Math.round(g + (255 - g) * boost * 0.62f));
                        b = Math.min(255, Math.round(b + (255 - b) * boost * 0.55f));
                    }
                }
                p.setColor(Color.argb(236, r, g, b));
            } else {
                p.setColor(emptyColor);
            }
            c.drawArc(oval, a0, segSweep, false, p);
        }

        p.setStrokeWidth(1.6f);
        p.setColor(Color.argb(115, 210, 222, 236));
        RectF inner = new RectF(oval.left + strokeW * 0.5f, oval.top + strokeW * 0.5f,
                oval.right - strokeW * 0.5f, oval.bottom - strokeW * 0.5f);
        RectF outer = new RectF(oval.left - strokeW * 0.5f, oval.top - strokeW * 0.5f,
                oval.right + strokeW * 0.5f, oval.bottom + strokeW * 0.5f);
        c.drawArc(inner, startDeg, totalSweepDeg, false, p);
        c.drawArc(outer, startDeg, totalSweepDeg, false, p);
    }

    private void drawCenterClockCore(Canvas c, int w, long nowMs, boolean musicPlaying) {
        Calendar cal = Calendar.getInstance();
        int hour = cal.get(Calendar.HOUR_OF_DAY);
        int min = cal.get(Calendar.MINUTE);
        int sec = cal.get(Calendar.SECOND);
        int ms = cal.get(Calendar.MILLISECOND);
        float secFrac = (sec + ms / 1000f) / 60f;
        boolean colonBright = (ms < 620);

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        // Crisp Endfield hairline top & bottom framing brackets (steel-white + signature yellow)
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2.6f);
        p.setColor(Color.argb(115, 220, 228, 238));
        c.drawLine(96, 110, 928, 110, p);
        c.drawLine(96, 110, 96, 134, p);
        c.drawLine(928, 110, 928, 134, p);
        p.setColor(Color.argb(155, 255, 230, 0));
        c.drawLine(136, 514, 888, 514, p);
        c.drawLine(136, 492, 136, 514, p);
        c.drawLine(888, 492, 888, 514, p);

        // Top holographic date + protocol header (Endfield steel-white + industrial yellow)
        p.setStyle(Paint.Style.FILL);
        p.setTypeface(Typeface.MONOSPACE);
        p.setTextSize(28f);
        p.setLetterSpacing(0.14f);
        String dateStr = clockDateFmt.format(cal.getTime()).toUpperCase(Locale.US);
        p.setColor(Color.argb(215, 206, 218, 230));
        p.setTextAlign(Paint.Align.LEFT);
        c.drawText("HOLO-SYNC // TALOS-II", 112f, 94f, p);
        p.setColor(Color.argb(245, 255, 230, 0));
        p.setTextAlign(Paint.Align.RIGHT);
        c.drawText(dateStr, 912f, 94f, p);
        p.setTextAlign(Paint.Align.LEFT);
        p.setLetterSpacing(0f);

        // Draw LARGER BOLD beveled 7-segment holographic HH : MM digits in Endfield Titanium White
        float digitW = 152f;
        float digitH = 282f;
        float segT = 32f;
        float baseY = 148f;
        float[] xs = {62f, 236f, 456f, 630f};
        int[] digs = {hour / 10, hour % 10, min / 10, min % 10};

        // Pass 1: Subtle ghost matrix segments
        for (int i = 0; i < 4; i++) {
            drawSevenSegDigit(c, xs[i], baseY, digitW, digitH, segT, 8, Color.argb(18, 180, 200, 216), 0f);
        }
        // Pass 2: Restrained Endfield holographic chromatic offset (BlueRing steel-cyan left + Endfield yellow right)
        for (int i = 0; i < 4; i++) {
            drawSevenSegDigit(c, xs[i] - 5f, baseY - 1.5f, digitW, digitH, segT + 2f, digs[i], Color.argb(84, 86, 168, 192), 0f);
            drawSevenSegDigit(c, xs[i] + 4.5f, baseY + 1.5f, digitW, digitH, segT + 1.5f, digs[i], Color.argb(72, 255, 230, 0), 0f);
        }
        // Pass 3: Bold luminous Endfield Titanium White core
        for (int i = 0; i < 4; i++) {
            drawSevenSegDigit(c, xs[i], baseY, digitW, digitH, segT, digs[i], Color.argb(255, 252, 253, 255), 0f);
        }

        // Bold pulsing Endfield yellow-white holographic diamond colon between HH and MM
        float colX = 418f;
        int colAlpha = colonBright ? 252 : 65;
        drawHoloDiamond(c, colX - 3.5f, baseY + 82f, 16f, Color.argb(colAlpha / 2, 86, 168, 192));
        drawHoloDiamond(c, colX + 3.5f, baseY + 82f, 16f, Color.argb(colAlpha / 2, 255, 230, 0));
        drawHoloDiamond(c, colX, baseY + 82f, 14.5f, Color.argb(colAlpha, 255, 236, 64));
        drawHoloDiamond(c, colX - 3.5f, baseY + 200f, 16f, Color.argb(colAlpha / 2, 86, 168, 192));
        drawHoloDiamond(c, colX + 3.5f, baseY + 200f, 16f, Color.argb(colAlpha / 2, 255, 230, 0));
        drawHoloDiamond(c, colX, baseY + 200f, 14.5f, Color.argb(colAlpha, 255, 236, 64));

        // Larger bolder beveled 7-segment seconds (:SS) in signature Endfield Yellow
        float secW = 70f, secH = 128f, secT = 15.5f, secY = baseY + 150f;
        drawSevenSegDigit(c, 804f, secY, secW, secH, secT, 8, Color.argb(20, 255, 230, 0), 0f);
        drawSevenSegDigit(c, 886f, secY, secW, secH, secT, 8, Color.argb(20, 255, 230, 0), 0f);
        drawSevenSegDigit(c, 801.5f, secY, secW, secH, secT + 1.5f, sec / 10, Color.argb(88, 255, 200, 0), 0f);
        drawSevenSegDigit(c, 883.5f, secY, secW, secH, secT + 1.5f, sec % 10, Color.argb(88, 255, 200, 0), 0f);
        drawSevenSegDigit(c, 804f, secY, secW, secH, secT, sec / 10, Color.argb(254, 255, 234, 42), 0f);
        drawSevenSegDigit(c, 886f, secY, secW, secH, secT, sec % 10, Color.argb(254, 255, 234, 42), 0f);

        // Micro "SEC" tag above :SS
        p.setColor(Color.argb(225, 255, 230, 0));
        p.setTextSize(24f);
        p.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        c.drawText("SEC", 812f, secY - 18f, p);

        // Subtle holographic scanline cut & restrained warm-white/gold sweep beam across digits
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(30, 8, 10, 14));
        for (int sy = 142; sy < 448; sy += 6) {
            c.drawRect(56f, sy, 964f, sy + 2f, p);
        }
        float sweepPhase = ((nowMs % 3000L) / 3000f);
        float sweepY = 136f + sweepPhase * 320f;
        p.setShader(new LinearGradient(0, sweepY - 18f, 0, sweepY + 18f,
                new int[]{Color.TRANSPARENT, Color.argb(56, 255, 236, 120), Color.TRANSPARENT},
                null, Shader.TileMode.CLAMP));
        c.drawRect(60f, sweepY - 18f, 960f, sweepY + 18f, p);
        p.setShader(null);

        // 60-tick horizontal Vernier bar -> smoothly morphs into an Endfield 60-bar symmetric Audio Spectrum when music plays!
        float barX = 140f, barW = 744f, barY = 474f;
        float specBlend = audioSpectrum.sample(nowMs, musicPlaying, specBands, specPeaks);
        int litTicks = Math.round(secFrac * 60f);

        if (specBlend > 0.01f) {
            // Subtle horizontal oscilloscope axis hairline while audio spectrum is active
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1.5f);
            p.setColor(Color.argb(Math.round(58f * specBlend), 186, 208, 224));
            c.drawLine(barX - 4f, barY, barX + barW + 4f, barY, p);
        }

        p.setStyle(Paint.Style.FILL);
        for (int i = 0; i < 60; i++) {
            float tx = barX + (i / 59f) * barW;
            boolean major = (i % 5 == 0);

            // Base 60-second Vernier ruler geometry
            float rulerHalf = major ? 10.0f : 5.5f;
            float barThick = 3.2f + specBlend * 2.4f; // Crisp 3.2px ruler -> 5.6px industrial spectrum bar
            float halfW = barThick * 0.5f;

            if (specBlend <= 0.008f) {
                if (i <= litTicks) {
                    p.setColor(major ? Color.rgb(255, 230, 0) : Color.argb(205, 195, 212, 224));
                } else {
                    p.setColor(Color.argb(46, 120, 146, 162));
                }
                c.drawRect(tx - halfW, barY - rulerHalf, tx + halfW, barY + rulerHalf, p);
            } else {
                // Symmetrical center-weighted bass->treble mapping (band 0 = center bass, band 29 = outer highs)
                int bandIdx = (i < 30) ? (29 - i) : (i - 30);
                float energy = specBands[bandIdx];
                float peak = specPeaks[bandIdx];

                // Blend smoothly between ruler tick height and asymmetric upward/reflected audio wave
                float upSpec = 4.5f + energy * 42.0f;
                float dnSpec = 2.5f + energy * 18.0f;
                float upH = rulerHalf + (upSpec - rulerHalf) * specBlend;
                float dnH = rulerHalf + (dnSpec - rulerHalf) * specBlend;

                // Endfield-adapted color grading: steel-cyan low -> Titanium White mid -> Endfield Gold #FFE600 peaks
                int upColor;
                if (energy > 0.60f || (major && energy > 0.38f)) {
                    upColor = Color.argb(250, 255, 226, 28); // Luminous Endfield Gold peak
                } else if (energy > 0.32f) {
                    upColor = Color.argb(235, 236, 244, 252); // Crisp Titanium White mid
                } else {
                    upColor = Color.argb(180, 104, 174, 206); // Muted BlueRing steel-cyan base
                }

                // Upper main spectrum bar
                p.setColor(upColor);
                c.drawRoundRect(new RectF(tx - halfW, barY - upH, tx + halfW, barY + 0.6f), 1.6f, 1.6f, p);

                // Subtle translucent lower reflection
                int dnAlpha = Math.round((78f + energy * 80f) * specBlend + (1f - specBlend) * 180f);
                p.setColor(Color.argb(Math.min(220, dnAlpha), Color.red(upColor), Color.green(upColor), Color.blue(upColor)));
                c.drawRoundRect(new RectF(tx - halfW, barY + 1.2f, tx + halfW, barY + dnH), 1.4f, 1.4f, p);

                // Floating Endfield peak-hold cap above active bars
                if (peak > 0.14f) {
                    float peakY = barY - (4.5f + peak * 42.0f) - 4.5f;
                    int capAlpha = Math.round(235f * specBlend);
                    p.setColor(peak > 0.56f
                            ? Color.argb(capAlpha, 255, 230, 0)
                            : Color.argb(capAlpha, 235, 244, 252));
                    c.drawRect(tx - halfW, peakY - 2.2f, tx + halfW, peakY + 0.5f, p);
                }
            }
        }

        // Bottom live telemetry strip (Endfield titanium gray-white; red alert on PWR when <= 20%)
        p.setTypeface(Typeface.MONOSPACE);
        p.setTextSize(26f);
        p.setLetterSpacing(0.10f);
        String batStr = "PWR " + batteryPct + "%" + (batteryCharging ? " CHG" : "");
        String midTelemetry = (specBlend > 0.35f)
                ? (audioSpectrum.isUsingRealFft(nowMs) ? "AUDIO FFT" : "AUDIO SYNC")
                : "VULKAN 1.3";
        String restStr = "  ·  " + midTelemetry + "  ·  PROTOCOL LOCK";
        if (batteryPct <= 20) {
            float wBat = p.measureText(batStr);
            float wRest = p.measureText(restStr);
            float startX = (w - (wBat + wRest)) * 0.5f;
            p.setTextAlign(Paint.Align.LEFT);
            p.setColor(Color.rgb(255, 86, 98));
            c.drawText(batStr, startX, 558f, p);
            p.setColor(Color.argb(215, 212, 220, 230));
            c.drawText(restStr, startX + wBat, 558f, p);
        } else {
            p.setTextAlign(Paint.Align.CENTER);
            p.setColor(Color.argb(215, 212, 220, 230));
            c.drawText(batStr + restStr, w * 0.5f, 558f, p);
        }
    }

    /**
     * Circular-Dial-Adapted Native Endfield Holographic Timetable (local y = 36 .. 576).
     * Directly replaces the center clock inside the golden Watch ring when 课表 is tapped;
     * tapping 课表 again smoothly dissolves back to the digital clock.
     */
    private void drawInDialSchedule(Canvas c, int w, long nowMs) {
        final String[] dayLabels = {"", "周一", "周二", "周三", "周四", "周五"};
        int weekNum = classSchedule.getCurrentWeekNumber();
        Calendar cal = Calendar.getInstance();
        int dowCal = cal.get(Calendar.DAY_OF_WEEK);
        int todayDow = (dowCal == Calendar.SUNDAY) ? 7 : (dowCal - 1);
        int nowMin = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE);
        int viewDay = (selectedScheduleDay >= 1 && selectedScheduleDay <= 5)
                ? selectedScheduleDay : resolveDefaultScheduleDay();

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        int goldColor = Color.rgb(255, 228, 36);
        int crimsonColor = Color.rgb(232, 46, 62);
        float pulse = 0.5f + 0.5f * (float) Math.sin((nowMs / 1000.0) * 4.2);

        // 1) Top Telemetry Header (matches HOLO-SYNC // TALOS-II geometry & typography)
        tp.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        tp.setTextSize(26f);
        tp.setLetterSpacing(0.10f);
        tp.setTextAlign(Paint.Align.LEFT);
        tp.setColor(Color.argb(235, 224, 232, 240));
        c.drawText("SCHEDULE // 第 " + weekNum + " 周", 122f, 66f, tp);

        String miniTime = String.format(Locale.US, "%02d:%02d:%02d",
                cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), cal.get(Calendar.SECOND));
        tp.setTextAlign(Paint.Align.RIGHT);
        tp.setColor(goldColor);
        c.drawText(miniTime, w - 122f, 66f, tp);
        tp.setLetterSpacing(0f);

        // Top Endfield architectural bracket hairline (exact match with clock view)
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2.2f);
        p.setColor(Color.argb(120, 210, 220, 232));
        c.drawLine(122f, 84f, w - 122f, 84f, p);
        c.drawLine(122f, 84f, 122f, 96f, p);
        c.drawLine(w - 122f, 84f, w - 122f, 96f, p);

        // 2) Interactive 5-Day Selector Strip (周一 .. 周五, y = 100 .. 154)
        float stripLeft = 112f;
        float stripRight = w - 112f;
        float gap = 12f;
        float tabW = (stripRight - stripLeft - gap * 4f) / 5f;
        float tabTop = 100f;
        float tabBot = 154f;

        for (int d = 1; d <= 5; d++) {
            float tx0 = stripLeft + (d - 1) * (tabW + gap);
            float tx1 = tx0 + tabW;
            boolean selected = (d == viewDay);
            boolean isToday = (d == todayDow);

            Path tabPath = new Path();
            float cut = 10f;
            tabPath.moveTo(tx0, tabTop);
            tabPath.lineTo(tx1 - cut, tabTop);
            tabPath.lineTo(tx1, tabTop + cut);
            tabPath.lineTo(tx1, tabBot);
            tabPath.lineTo(tx0 + cut, tabBot);
            tabPath.lineTo(tx0, tabBot - cut);
            tabPath.close();

            p.setStyle(Paint.Style.FILL);
            p.setColor(selected ? goldColor : Color.argb(192, 18, 22, 30));
            c.drawPath(tabPath, p);

            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(selected ? 2.2f : 1.5f);
            p.setColor(selected ? Color.rgb(255, 244, 150)
                    : (isToday ? Color.argb(185, 255, 224, 24) : Color.argb(80, 190, 206, 224)));
            c.drawPath(tabPath, p);

            // Tiny live indicator dot on Today's tab
            if (isToday) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(selected ? crimsonColor : goldColor);
                c.drawCircle(tx0 + 20f, (tabTop + tabBot) * 0.5f, 4.5f, p);
            }

            tp.setTextAlign(Paint.Align.CENTER);
            tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
            tp.setTextSize(25f);
            tp.setColor(selected ? Color.rgb(16, 19, 25)
                    : (isToday ? goldColor : Color.rgb(212, 222, 234)));
            String tabText = isToday ? (dayLabels[d] + "·今") : dayLabels[d];
            c.drawText(tabText, (tx0 + tx1) * 0.5f + (isToday ? 6f : 0f), tabBot - 17f, tp);
        }

        // 3) Filtered & Sorted Courses for Selected Day (y = 174 .. 518 across widest dial equator!)
        java.util.ArrayList<HudClassSchedule.CourseEntry> dayCourses = new java.util.ArrayList<>();
        for (HudClassSchedule.CourseEntry entry : classSchedule.getAllCourses()) {
            if (entry.dayOfWeek == viewDay && weekNum >= entry.startWeek && weekNum <= entry.endWeek) {
                if ("odd".equalsIgnoreCase(entry.weekType) && (weekNum % 2 == 0)) continue;
                if ("even".equalsIgnoreCase(entry.weekType) && (weekNum % 2 != 0)) continue;
                dayCourses.add(entry);
            }
        }
        java.util.Collections.sort(dayCourses, (a, b) -> Integer.compare(a.startMinutes, b.startMinutes));

        HudClassSchedule.CourseEntry nextGlobal = classSchedule.getNextRealCourse();
        float zoneTop = 174f;
        float zoneBot = 522f;
        float cardLeft = 92f;
        float cardRight = w - 92f;

        if (dayCourses.isEmpty()) {
            tp.setTextAlign(Paint.Align.CENTER);
            tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
            tp.setTextSize(34f);
            tp.setColor(Color.argb(175, 195, 208, 224));
            c.drawText(dayLabels[viewDay] + " · 今日无课", w * 0.5f, (zoneTop + zoneBot) * 0.5f, tp);
        } else {
            int count = Math.min(4, dayCourses.size());
            float cardGap = (count <= 2) ? 22f : 14f;
            float cardH = (count <= 2) ? 124f : (count == 3 ? 106f : 78f);
            float totalH = count * cardH + (count - 1) * cardGap;
            float curY = zoneTop + Math.max(0f, (zoneBot - zoneTop - totalH) * 0.5f);

            for (int i = 0; i < count; i++) {
                HudClassSchedule.CourseEntry item = dayCourses.get(i);
                boolean isToday = (viewDay == todayDow);
                boolean isFinished = isToday && (nowMin > item.endMinutes);
                boolean isInProgress = isToday && (nowMin >= item.startMinutes && nowMin <= item.endMinutes);
                boolean isNext = isToday && !isFinished && (nextGlobal != null
                        && nextGlobal.dayOfWeek == item.dayOfWeek
                        && nextGlobal.startMinutes == item.startMinutes
                        && nextGlobal.name.equals(item.name));

                float cy0 = curY;
                float cy1 = curY + cardH;
                curY = cy1 + cardGap;

                Path cardPath = new Path();
                float cut = 16f;
                cardPath.moveTo(cardLeft, cy0);
                cardPath.lineTo(cardRight - cut, cy0);
                cardPath.lineTo(cardRight, cy0 + cut);
                cardPath.lineTo(cardRight, cy1);
                cardPath.lineTo(cardLeft + cut, cy1);
                cardPath.lineTo(cardLeft, cy1 - cut);
                cardPath.close();

                c.save();
                c.clipPath(cardPath);

                // Smoked translucent holographic glass fill
                p.setStyle(Paint.Style.FILL);
                if (isNext || isInProgress) {
                    p.setColor(Color.argb(220, 34, 18, 24));
                } else if (isFinished) {
                    p.setColor(Color.argb(128, 16, 19, 25));
                } else {
                    p.setColor(Color.argb(206, 17, 22, 30));
                }
                c.drawRect(cardLeft, cy0, cardRight, cy1, p);

                // Subtle scanlines inside card
                p.setColor(Color.argb(isFinished ? 10 : 18, 255, 255, 255));
                for (float sy = cy0 + 4f; sy < cy1; sy += 6f) {
                    c.drawRect(cardLeft, sy, cardRight, sy + 1.1f, p);
                }

                // Luminous left tactical accent bar
                p.setColor((isNext || isInProgress)
                        ? Color.argb(Math.round(205 + pulse * 50), 236, 48, 64)
                        : (isFinished ? Color.argb(85, 130, 142, 158) : goldColor));
                c.drawRect(cardLeft, cy0, cardLeft + 9f, cy1, p);

                c.restore();

                // Crisp rim outline
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth((isNext || isInProgress) ? 2.2f : 1.4f);
                p.setColor((isNext || isInProgress)
                        ? Color.argb(Math.round(185 + pulse * 65), 240, 64, 78)
                        : (isFinished ? Color.argb(45, 160, 172, 188) : Color.argb(95, 200, 214, 232)));
                c.drawPath(cardPath, p);

                // Left Column: Start & End Time (Monospace)
                float midY = (cy0 + cy1) * 0.5f;
                tp.setTextAlign(Paint.Align.LEFT);
                tp.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
                tp.setTextSize(34f);
                tp.setColor(isFinished ? Color.argb(115, 180, 190, 204)
                        : ((isNext || isInProgress) ? goldColor : Color.rgb(246, 250, 255)));
                c.drawText(item.startStr, cardLeft + 30f, midY - 2f, tp);

                tp.setTextSize(21f);
                tp.setColor(isFinished ? Color.argb(95, 160, 170, 184) : Color.argb(180, 196, 208, 224));
                c.drawText("— " + item.endStr, cardLeft + 30f, midY + 29f, tp);

                // Vertical hairline divider
                p.setStyle(Paint.Style.FILL);
                p.setColor(Color.argb(isFinished ? 34 : 64, 200, 216, 236));
                c.drawRect(cardLeft + 188f, cy0 + 18f, cardLeft + 190f, cy1 - 18f, p);

                // Center Column: Course Name (auto-fit) + Location
                float textLeft = cardLeft + 214f;
                float badgeLeft = cardRight - 178f;
                float maxTitleW = badgeLeft - textLeft - 18f;

                tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
                float titleSize = 35f;
                tp.setTextSize(titleSize);
                while (titleSize > 26f && tp.measureText(item.name) > maxTitleW) {
                    titleSize -= 1.5f;
                    tp.setTextSize(titleSize);
                }
                tp.setColor(isFinished ? Color.argb(125, 204, 212, 224) : Color.rgb(248, 251, 255));
                c.drawText(fitText(tp, item.name, maxTitleW), textLeft, midY - 3f, tp);

                tp.setTextSize(23f);
                tp.setColor(isFinished ? Color.argb(100, 186, 176, 130) : goldColor);
                c.drawText(fitText(tp, "@ " + item.location, maxTitleW), textLeft, midY + 31f, tp);

                // Right Column: Status / Period Tag Pill
                String tagText;
                int tagBg, tagFg;
                if (isInProgress) {
                    tagText = "● 上课中";
                    tagBg = Color.rgb(200, 28, 44);
                    tagFg = Color.WHITE;
                } else if (isNext) {
                    int remMin = Math.max(1, item.startMinutes - nowMin);
                    tagText = (remMin >= 60)
                            ? String.format(Locale.US, "▶ %dh%02dm", remMin / 60, remMin % 60)
                            : ("▶ " + remMin + "分钟后");
                    tagBg = Color.rgb(186, 26, 42);
                    tagFg = Color.rgb(255, 236, 110);
                } else if (isFinished) {
                    tagText = "已结束";
                    tagBg = Color.argb(95, 52, 60, 72);
                    tagFg = Color.argb(145, 195, 205, 218);
                } else {
                    tagText = formatPeriodTag(item.startStr, item.endStr);
                    tagBg = Color.argb(150, 34, 42, 54);
                    tagFg = Color.rgb(218, 228, 240);
                }

                RectF pillR = new RectF(badgeLeft, midY - 21f, cardRight - 22f, midY + 21f);
                p.setStyle(Paint.Style.FILL);
                p.setColor(tagBg);
                c.drawRoundRect(pillR, 8f, 8f, p);

                tp.setTextAlign(Paint.Align.CENTER);
                tp.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
                tp.setTextSize(20f);
                tp.setColor(tagFg);
                c.drawText(tagText, pillR.centerX(), pillR.centerY() + 7f, tp);
                tp.setTextAlign(Paint.Align.LEFT);
            }
        }

        // 4) Bottom Telemetry Footer (matches clock view's PWR · VULKAN 1.3 baseline!)
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.8f);
        p.setColor(Color.argb(90, 200, 214, 230));
        c.drawLine(142f, 534f, w - 142f, 534f, p);

        tp.setTextAlign(Paint.Align.CENTER);
        tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tp.setTextSize(23f);
        tp.setLetterSpacing(0.06f);
        tp.setColor(Color.argb(205, 206, 216, 228));
        c.drawText("点击上方星期切换日程  ·  再次点击「课表」返回时钟", w * 0.5f, 566f, tp);
        tp.setLetterSpacing(0f);
        tp.setTextAlign(Paint.Align.LEFT);
    }

    private static String formatPeriodTag(String startStr, String endStr) {
        if ("08:30".equals(startStr)) return "第 1-2 节";
        if ("10:15".equals(startStr)) return "第 3-4 节";
        if ("14:30".equals(startStr) && "16:00".equals(endStr)) return "第 5-6 节";
        if ("14:30".equals(startStr) && "17:45".equals(endStr)) return "第 5-8 节";
        if ("16:15".equals(startStr)) return "第 7-8 节";
        if ("19:00".equals(startStr)) return "第 9-11 节";
        return "课程";
    }

    /**
     * Native Endfield Chamfered Holographic Arch Class Alert Module:
     * - Trapezoidal 45-deg chamfered silhouette hugs the inner curvature of the central golden Watch ring
     *   (narrower top edge, generous clearance, mirroring the Watch's bottom trapezoid geometry!)
     * - Translucent dark holographic glass + subtle scanlines + restrained Endfield crimson/gold rim light
     * - Zero bulky construction-tape box or highway triangle — 100% cohesive with the Watch HUD!
     */
    private void drawTopClassAlertBox(Canvas c, int w, long nowMs, HudClassSchedule.ClassAlertSnapshot alert) {
        if (alert == null || alert.level == HudClassSchedule.AlertLevel.NONE) return;

        boolean urgent = (alert.level == HudClassSchedule.AlertLevel.URGENT);
        float pulse = (float) (Math.sin(nowMs * (urgent ? 0.0046 : 0.0022)) * 0.5 + 0.5);

        // Sleek arch-hugging chamfered trapezoid centered at w/2 (512), cleanly inside top ring curve!
        float cx = w * 0.5f;
        float topY = 74f;
        float botY = 186f; // 112px tall, sits ~84px above HOLO-SYNC with crisp breathing room
        float topHalfW = 264f; // 528px top width — wide clearance from curved yellow ring!
        float botHalfW = 338f; // 676px bottom width — echoes the Watch's circular inner chord
        float cutB = 14f;      // Subtle bottom corner chamfer

        Path hudShape = new Path();
        hudShape.moveTo(cx - topHalfW, topY);
        hudShape.lineTo(cx + topHalfW, topY);
        hudShape.lineTo(cx + botHalfW, botY - cutB);
        hudShape.lineTo(cx + botHalfW - cutB, botY);
        hudShape.lineTo(cx - botHalfW + cutB, botY);
        hudShape.lineTo(cx - botHalfW, botY - cutB);
        hudShape.close();

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        int accentColor = urgent ? Color.rgb(232, 46, 62) : Color.rgb(255, 224, 24);
        int goldColor = Color.rgb(255, 228, 36);

        // Layer 0: Subtle soft holographic outer projection bloom (restrained, never garish)
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(urgent ? (7f + pulse * 5f) : 5f);
        p.setColor(urgent
                ? Color.argb(Math.round(32 + pulse * 44), 232, 46, 62)
                : Color.argb(Math.round(24 + pulse * 26), 255, 224, 24));
        c.drawPath(hudShape, p);

        // Layer 1: Clipped translucent smoked holographic glass fill
        c.save();
        c.clipPath(hudShape);

        p.setStyle(Paint.Style.FILL);
        p.setColor(urgent ? Color.argb(206, 20, 14, 18) : Color.argb(198, 15, 18, 23));
        c.drawRect(cx - botHalfW, topY, cx + botHalfW, botY, p);

        // Soft holographic radial mist inside trapezoid (matches center clock's luminous depth)
        p.setShader(new RadialGradient(cx, topY + 24f, botHalfW * 0.95f,
                new int[]{
                        urgent ? Color.argb(Math.round(48 + pulse * 30), 232, 46, 62)
                               : Color.argb(Math.round(36 + pulse * 18), 255, 224, 24),
                        Color.argb(14, 77, 168, 218),
                        Color.TRANSPARENT
                },
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(cx - botHalfW, topY, cx + botHalfW, botY, p);
        p.setShader(null);

        // Subtle horizontal holographic projection scanlines (unifies with center clock & top-right projection banner!)
        p.setColor(Color.argb(22, 255, 255, 255));
        for (float sy = topY + 4f; sy < botY; sy += 6f) {
            c.drawRect(cx - botHalfW, sy, cx + botHalfW, sy + 1.2f, p);
        }

        // Delicate diagonal telemetry hatch lines ONLY in the far left & right angled wing tips
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2.2f);
        p.setColor(urgent
                ? Color.argb(Math.round(90 + pulse * 55), 232, 46, 62)
                : Color.argb(85, 255, 224, 24));
        for (int i = 0; i < 4; i++) {
            float lx = (cx - botHalfW) + 14f + i * 11f;
            c.drawLine(lx, botY - 8f, lx + 26f, topY + 18f, p);
            float rx = (cx + botHalfW) - 14f - i * 11f;
            c.drawLine(rx, botY - 8f, rx - 26f, topY + 18f, p);
        }

        // Subtle horizontal glass sheen along upper bevel
        p.setStyle(Paint.Style.FILL);
        p.setShader(new LinearGradient(0f, topY, 0f, topY + 44f,
                Color.argb(26, 255, 255, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP));
        c.drawRect(cx - botHalfW, topY, cx + botHalfW, topY + 44f, p);
        p.setShader(null);

        // Bottom hairline progress/urgency energy bar inside the lower edge
        float barLeft = cx - botHalfW + 52f;
        float barRight = cx + botHalfW - 52f;
        float barFrac = urgent
                ? Math.max(0.05f, Math.min(1f, alert.secondsUntilStart / 900f))
                : Math.max(0.05f, Math.min(1f, alert.secondsUntilStart / 1800f));
        p.setColor(Color.argb(38, 255, 255, 255));
        c.drawRect(barLeft, botY - 4.5f, barRight, botY - 1.5f, p);
        p.setColor(urgent ? Color.argb(225, 255, 64, 78) : Color.argb(215, 255, 224, 24));
        c.drawRect(barLeft, botY - 4.5f, barLeft + (barRight - barLeft) * barFrac, botY - 1.5f, p);

        c.restore(); // end trapezoid clip

        // Layer 2: Razor-sharp Chamfered Holographic Rim (fades gracefully, glowing accent at top & chamfers!)
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2.4f);
        p.setShader(new LinearGradient(0f, topY, 0f, botY,
                new int[]{
                        Color.argb(Math.round(215 + pulse * 40), Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)),
                        Color.argb(125, 220, 230, 242),
                        Color.argb(58, 220, 230, 242)
                },
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        c.drawPath(hudShape, p);
        p.setShader(null);

        // Layer 3: Integrated Top-Center Endfield Micro Status Tab (echoes the crimson BREAKING NEWS tag!)
        String statusLabel = urgent
                ? (alert.secondsUntilStart <= 0 ? "IN CLASS · 已开课" : "CLASS ALERT · 即将上课")
                : "NEXT CLASS · 课前提醒";
        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        tp.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        tp.setTextSize(19f);
        tp.setLetterSpacing(0.06f);
        float tabW = tp.measureText(statusLabel) + 60f;
        float tabH = 30f;
        float tabTop = topY - tabH * 0.56f;
        float tabBot = tabTop + tabH;
        Path tabPath = new Path();
        tabPath.moveTo(cx - tabW * 0.5f + 10f, tabTop);
        tabPath.lineTo(cx + tabW * 0.5f - 10f, tabTop);
        tabPath.lineTo(cx + tabW * 0.5f, tabBot);
        tabPath.lineTo(cx - tabW * 0.5f, tabBot);
        tabPath.close();

        p.setStyle(Paint.Style.FILL);
        p.setColor(urgent ? Color.rgb(168, 22, 34) : Color.rgb(34, 38, 46));
        c.drawPath(tabPath, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.6f);
        p.setColor(urgent ? Color.argb(190, 255, 110, 120) : Color.argb(200, 255, 224, 24));
        c.drawPath(tabPath, p);

        // Live pulsing micro dot inside tab
        p.setStyle(Paint.Style.FILL);
        p.setColor(urgent
                ? Color.argb(Math.round(145 + pulse * 110), 255, 232, 64)
                : Color.rgb(255, 224, 24));
        c.drawCircle(cx - tabW * 0.5f + 22f, (tabTop + tabBot) * 0.5f, 4.5f, p);

        tp.setTextAlign(Paint.Align.CENTER);
        tp.setColor(urgent ? Color.WHITE : goldColor);
        c.drawText(statusLabel, cx + 9f, tabBot - 8f, tp);

        // Layer 4: Clean Endfield Holographic Content Layout (Left: Course + Room, Right: Crisp Countdown)
        float leftX = cx - botHalfW + 72f;
        float rightX = cx + botHalfW - 72f;
        float dividerX = cx + 88f;
        float maxCourseW = dividerX - leftX - 20f;

        tp.setTextAlign(Paint.Align.LEFT);
        tp.setShadowLayer(4f, 0f, 1.5f, Color.argb(180, 0, 0, 0));

        // Course Name (auto-fit font size 36 -> 27 so long real titles like 思想道德与法治（一） never clip)
        tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tp.setLetterSpacing(0f);
        float courseSize = 36f;
        tp.setTextSize(courseSize);
        while (courseSize > 27f && tp.measureText(alert.courseName) > maxCourseW) {
            courseSize -= 1.5f;
            tp.setTextSize(courseSize);
        }
        tp.setColor(Color.rgb(248, 251, 255));
        c.drawText(fitText(tp, alert.courseName, maxCourseW), leftX, topY + 61f, tp);

        // Classroom + Time Range directly beneath (Endfield Gold + Steel-White)
        tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tp.setTextSize(21f);
        tp.setColor(goldColor);
        String roomStr = alert.location.isEmpty() ? "" : alert.location;
        String timeStr = alert.timeRange.replace(" - ", "-");
        float roomW = 0f;
        if (!roomStr.isEmpty()) {
            String fittedRoom = fitText(tp, roomStr, maxCourseW * 0.52f);
            c.drawText(fittedRoom, leftX, topY + 95f, tp);
            roomW = tp.measureText(fittedRoom);
        }
        tp.setTypeface(Typeface.MONOSPACE);
        tp.setTextSize(19.5f);
        tp.setColor(Color.argb(200, 204, 214, 226));
        String rightTime = (roomW > 0f ? " · " : "") + timeStr;
        c.drawText(fitText(tp, rightTime, Math.max(40f, maxCourseW - roomW)), leftX + roomW, topY + 95f, tp);

        // Subtle vertical telemetry divider
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(56, 210, 224, 238));
        c.drawRect(dividerX, topY + 26f, dividerX + 1.5f, botY - 18f, p);

        // Right: Holographic Tabular Live Countdown
        int absSec = Math.abs(alert.secondsUntilStart);
        String cdStr = String.format(Locale.US, "%02d:%02d", absSec / 60, absSec % 60);
        float cdCx = (dividerX + rightX) * 0.5f + 4f;

        tp.setTextAlign(Paint.Align.CENTER);
        tp.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        tp.setTextSize(17f);
        tp.setLetterSpacing(0.10f);
        tp.setColor(urgent ? Color.rgb(255, 118, 130) : Color.argb(185, 200, 214, 228));
        c.drawText(alert.secondsUntilStart <= 0 ? "ELAPSED" : "T-MINUS", cdCx, topY + 42f, tp);

        tp.setTextSize(46f);
        tp.setLetterSpacing(0.04f);
        tp.setColor(urgent ? goldColor : Color.rgb(246, 250, 255));
        c.drawText(cdStr, cdCx, topY + 93f, tp);
        tp.setTextAlign(Paint.Align.LEFT);
        tp.setLetterSpacing(0f);

        // Layer 5: Subtle architectural hairline ticks linking module visually to HOLO-SYNC header below
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.6f);
        p.setColor(Color.argb(65, 200, 214, 228));
        c.drawLine(cx - 180f, botY + 6f, cx - 180f, botY + 18f, p);
        c.drawLine(cx + 180f, botY + 6f, cx + 180f, botY + 18f, p);
    }

    private void drawCenterIncomingToast(Canvas c, int w, long nowMs) {
        HudNotificationListener.NoticeItem item;
        long age;
        synchronized (bannerLock) {
            item = centerToastNotice;
            age = nowMs - centerToastStartMs;
        }
        if (item == null || age < 0L || age >= CENTER_TOAST_DUR_MS) return;

        // Smooth pop-from-center entrance (0..320ms) & clean fade-collapse exit (5100..5600ms)
        float alpha = 1f;
        float scaleX = 1f;
        float scaleY = 1f;
        float flash = 0f;
        if (age < 320L) {
            float t = age / 320f;
            // Damped elastic pop-out from center
            float ease = 1f - (1f - t) * (1f - t) * (1f - t);
            float overshoot = (float) (Math.sin(t * Math.PI) * 0.035);
            scaleX = 0.62f + 0.38f * ease + overshoot;
            scaleY = 0.72f + 0.28f * ease + overshoot * 0.7f;
            alpha = Math.min(1f, t * 2.4f);
            flash = (1f - t) * (1f - t);
        } else if (age > CENTER_TOAST_DUR_MS - 500L) {
            float t = (age - (CENTER_TOAST_DUR_MS - 500L)) / 500f;
            float ease = t * t;
            alpha = Math.max(0f, 1f - ease);
            scaleX = 1f - 0.10f * ease;
            scaleY = 1f - 0.14f * ease;
        }
        if (alpha <= 0.01f) return;

        RectF rect = new RectF(44f, 624f, w - 44f, 756f); // 936 x 132 crisp Endfield tactical capsule
        float radius = 26f;

        c.save();
        c.scale(scaleX, scaleY, rect.centerX(), rect.centerY());

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        Path clip = new Path();
        clip.addRoundRect(rect, radius, radius, Path.Direction.CW);

        c.save();
        c.clipPath(clip);

        // Smoked obsidian matte glass matching top-right banner & bottom-left player
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(Math.round(234 * alpha), 18, 20, 25));
        c.drawRect(rect, p);

        // Soft app-accent ambient glow on left
        int rA = Color.red(item.accentColor), gA = Color.green(item.accentColor), bA = Color.blue(item.accentColor);
        p.setShader(new RadialGradient(rect.left + 90f, rect.centerY(), rect.width() * 0.45f,
                new int[]{Color.argb(Math.round(62 * alpha), rA, gA, bA), Color.TRANSPARENT},
                null, Shader.TileMode.CLAMP));
        c.drawRect(rect, p);

        // Subtle Endfield gold arrival flash sweep
        if (flash > 0.02f) {
            p.setShader(new LinearGradient(rect.left, 0, rect.right, 0,
                    new int[]{Color.argb(Math.round(130 * flash), 255, 212, 41),
                            Color.argb(Math.round(60 * flash), 255, 255, 255),
                            Color.TRANSPARENT},
                    null, Shader.TileMode.CLAMP));
            c.drawRect(rect, p);
        }
        p.setShader(null);

        // Real App Icon (78 x 78 rounded square)
        float icoSz = 78f;
        float icoL = rect.left + 26f;
        float icoT = rect.centerY() - icoSz * 0.5f;
        RectF icoRect = new RectF(icoL, icoT, icoL + icoSz, icoT + icoSz);
        c.save();
        Path icoClip = new Path();
        icoClip.addRoundRect(icoRect, 18f, 18f, Path.Direction.CW);
        c.clipPath(icoClip);
        if (item.icon != null && !item.icon.isRecycled()) {
            p.setAlpha(Math.round(255 * alpha));
            c.drawBitmap(item.icon, new Rect(0, 0, item.icon.getWidth(), item.icon.getHeight()), icoRect, p);
            p.setAlpha(255);
        } else {
            p.setColor(Color.argb(Math.round(230 * alpha), 32, 36, 44));
            c.drawRect(icoRect, p);
            p.setColor(Color.argb(Math.round(255 * alpha), 255, 212, 41));
            c.drawCircle(icoRect.centerX(), icoRect.centerY(), 14f, p);
        }
        c.restore();
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.8f);
        p.setColor(Color.argb(Math.round(90 * alpha), 255, 255, 255));
        c.drawRoundRect(icoRect, 18f, 18f, p);

        // Text column
        float tx = icoRect.right + 24f;
        float rx = rect.right - 28f;
        float maxW = rx - tx;

        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        tp.setShadowLayer(4f, 0f, 1.5f, Color.argb(Math.round(180 * alpha), 0, 0, 0));

        // Top line: INCOMING gold tag + AppName + bold Title + right-aligned Time
        tp.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        tp.setTextSize(21f);
        tp.setColor(Color.argb(Math.round(245 * alpha), 255, 212, 41));
        String tag = "NEW // " + item.appName;
        float tagW = Math.min(250f, tp.measureText(tag));
        c.drawText(fitText(tp, tag, 250f), tx, rect.top + 46f, tp);

        tp.setTextAlign(Paint.Align.RIGHT);
        tp.setColor(Color.argb(Math.round(190 * alpha), 210, 218, 230));
        c.drawText(item.timeStr, rx, rect.top + 46f, tp);
        tp.setTextAlign(Paint.Align.LEFT);

        // Bold Title next to tag
        float titleX = tx + tagW + 18f;
        float titleMaxW = rx - titleX - 88f;
        if (titleMaxW > 80f) {
            tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
            tp.setTextSize(28f);
            tp.setColor(Color.argb(Math.round(255 * alpha), 255, 255, 255));
            c.drawText(fitText(tp, item.title, titleMaxW), titleX, rect.top + 48f, tp);
        }

        // Bottom line: Clean Message Preview
        String preview = item.text != null ? item.text.replace('\n', ' ').replaceAll("\\s+", " ").trim() : "";
        if (preview.isEmpty() || preview.equals(item.title)) preview = item.title;
        tp.setTypeface(Typeface.SANS_SERIF);
        tp.setTextSize(27f);
        tp.setColor(Color.argb(Math.round(224 * alpha), 226, 232, 242));
        c.drawText(fitText(tp, preview, maxW), tx, rect.top + 96f, tp);

        // Shrinking Endfield Gold countdown hairline along bottom edge
        float remFrac = Math.max(0f, 1f - age / (float) CENTER_TOAST_DUR_MS);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(Math.round(215 * alpha), 255, 212, 41));
        c.drawRect(rect.left + 26f, rect.bottom - 5f, rect.left + 26f + (rect.width() - 52f) * remFrac, rect.bottom - 1f, p);

        c.restore(); // end clip

        // Harmonized smoked-glass rim + Endfield gold left vertical bar
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2.4f);
        p.setShader(new LinearGradient(rect.left, 0, rect.right, 0,
                new int[]{Color.argb(Math.round((190 + 60 * flash) * alpha), 255, 212, 41),
                        Color.argb(Math.round(110 * alpha), 255, 255, 255),
                        Color.argb(Math.round(45 * alpha), 255, 255, 255)},
                new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
        c.drawRoundRect(rect, radius, radius, p);
        p.setShader(null);

        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(Math.round(240 * alpha), 255, 212, 41));
        c.drawRoundRect(new RectF(rect.left - 1f, rect.top + 26f, rect.left + 7f, rect.bottom - 26f), 4f, 4f, p);

        c.restore();
    }

    private static void drawHoloDiamond(Canvas c, float cx, float cy, float r, int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        Path path = new Path();
        path.moveTo(cx, cy - r);
        path.lineTo(cx + r, cy);
        path.lineTo(cx, cy + r);
        path.lineTo(cx - r, cy);
        path.close();
        c.drawPath(path, p);
    }

    private static void drawSevenSegDigit(Canvas c, float x, float y, float w, float h, float t, int digit, int color, float unused) {
        int mask = SEG_MASK[Math.max(0, Math.min(9, digit))];
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);

        c.save();
        // Subtle futuristic italic skew
        c.translate(x + w * 0.5f, y + h * 0.5f);
        c.skew(-0.09f, 0f);
        c.translate(-w * 0.5f, -h * 0.5f);

        float g = t * 0.28f;
        float halfH = h * 0.5f;
        // Bit 0: a (top)
        if ((mask & (1 << 0)) != 0) drawHSeg(c, p, t * 0.55f + g, 0, w - t * 1.1f - 2 * g, t);
        // Bit 1: b (top-left)
        if ((mask & (1 << 1)) != 0) drawVSeg(c, p, 0, t * 0.55f + g, t, halfH - t * 0.85f - 2 * g);
        // Bit 2: c (top-right)
        if ((mask & (1 << 2)) != 0) drawVSeg(c, p, w - t, t * 0.55f + g, t, halfH - t * 0.85f - 2 * g);
        // Bit 3: d (middle)
        if ((mask & (1 << 3)) != 0) drawHSeg(c, p, t * 0.55f + g, halfH - t * 0.5f, w - t * 1.1f - 2 * g, t);
        // Bit 4: e (bottom-left)
        if ((mask & (1 << 4)) != 0) drawVSeg(c, p, 0, halfH + t * 0.30f + g, t, halfH - t * 0.85f - 2 * g);
        // Bit 5: f (bottom-right)
        if ((mask & (1 << 5)) != 0) drawVSeg(c, p, w - t, halfH + t * 0.30f + g, t, halfH - t * 0.85f - 2 * g);
        // Bit 6: g (bottom)
        if ((mask & (1 << 6)) != 0) drawHSeg(c, p, t * 0.55f + g, h - t, w - t * 1.1f - 2 * g, t);

        c.restore();
    }

    private static void drawHSeg(Canvas c, Paint p, float x, float y, float w, float t) {
        float bevel = t * 0.48f;
        Path path = new Path();
        path.moveTo(x + bevel, y);
        path.lineTo(x + w - bevel, y);
        path.lineTo(x + w, y + t * 0.5f);
        path.lineTo(x + w - bevel, y + t);
        path.lineTo(x + bevel, y + t);
        path.lineTo(x, y + t * 0.5f);
        path.close();
        c.drawPath(path, p);
    }

    private static void drawVSeg(Canvas c, Paint p, float x, float y, float t, float h) {
        float bevel = t * 0.48f;
        Path path = new Path();
        path.moveTo(x + t * 0.5f, y);
        path.lineTo(x + t, y + bevel);
        path.lineTo(x + t, y + h - bevel);
        path.lineTo(x + t * 0.5f, y + h);
        path.lineTo(x, y + h - bevel);
        path.lineTo(x, y + bevel);
        path.close();
        c.drawPath(path, p);
    }

    // =========================================================================
    // 2. TOP-RIGHT NOTIFICATION CAROUSEL BANNER (HiDPI Smoked-Glass + Drag + Center-Pop Eviction)
    // =========================================================================
    private boolean renderNotificationBanner(List<HudNotificationListener.NoticeItem> notices,
                                             float scrollPos, boolean draggingNow,
                                             boolean popActive, float popProgress,
                                             HudNotificationListener.NoticeItem evictedNotice,
                                             HudNotificationListener.NoticeItem popNewNotice) {
        boolean hasPerm = HudNotificationListener.isNotificationAccessEnabled(appCtx);

        int count = !notices.isEmpty() ? notices.size() : 3;
        int nearestIdx = (count <= 1) ? 0 : Math.floorMod(Math.round(scrollPos), count);
        if (!notices.isEmpty() && !popActive) {
            synchronized (bannerLock) {
                lastDisplayedBannerNotice = notices.get(nearestIdx);
            }
        }
        String newsLabel = !notices.isEmpty()
                ? String.format(Locale.US, "LIVE NOTICE  ·  %02d/%02d", nearestIdx + 1, count)
                : String.format(Locale.US, "TERMINAL FEED  ·  %02d/03", nearestIdx + 1);

        // Compute blended ambient accent tint from the active/incoming notification's real app icon
        int activeAccent = Color.rgb(255, 230, 0);
        if (!notices.isEmpty()) {
            if (count == 1) {
                activeAccent = notices.get(0).accentColor;
            } else {
                int baseSlot = (int) Math.floor(scrollPos);
                float frac = scrollPos - baseSlot;
                int c0 = notices.get(Math.floorMod(baseSlot, count)).accentColor;
                int c1 = notices.get(Math.floorMod(baseSlot + 1, count)).accentColor;
                activeAccent = blendColor(c0, c1, frac);
            }
        }

        // 2a) Redraw top-left crimson tag ONLY when label or drag state actually changed (zero wasted GPU uploads!)
        String newsKey = newsLabel + "|" + draggingNow;
        boolean newsDirty = !newsKey.equals(lastBannerNewsKey);
        if (newsDirty) {
            lastBannerNewsKey = newsKey;
            Canvas c = bannerNewsCanvas;
            int w = bannerNewsBmp.getWidth(), h = bannerNewsBmp.getHeight();
            c.drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

            // Deep signature crimson tag matching official Endfield BREAKING NEWS header
            RectF tagRect = new RectF(0f, 6f, w - 18f, h - 4f);
            p.setShader(new LinearGradient(0f, 0f, w, 0f,
                    Color.rgb(176, 22, 32), Color.rgb(138, 16, 26), Shader.TileMode.CLAMP));
            c.drawRoundRect(tagRect, 6f, 6f, p);
            p.setShader(null);

            // Subtle crisp top highlight hairline on crimson tag
            p.setColor(Color.argb(72, 255, 160, 160));
            c.drawRect(4f, 6f, w - 22f, 8.5f, p);

            // Bold crisp pure-white typography
            p.setColor(Color.rgb(252, 252, 254));
            p.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
            p.setTextSize(36f);
            p.setLetterSpacing(0.05f);
            c.drawText(newsLabel, 24f, h * 0.69f, p);

            // Signature small crisp white downward double-chevron icon on right of crimson tag
            float cx = w - 58f;
            float cy = h * 0.52f;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(4.5f);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setColor(draggingNow ? Color.rgb(255, 232, 42) : Color.argb(235, 255, 255, 255));
            Path chev = new Path();
            chev.moveTo(cx - 11f, cy - 8f); chev.lineTo(cx, cy + 2f); chev.lineTo(cx + 11f, cy - 8f);
            chev.moveTo(cx - 9f, cy + 2f);  chev.lineTo(cx, cy + 11f); chev.lineTo(cx + 9f, cy + 2f);
            c.drawPath(chev, p);
        }

        // 2b) Draw Official Endfield Holographic Projection Banner (1140 x 462, level / zero tilt):
        //     - Soft golden volumetric projection haze behind left side
        //     - Thick matte obsidian bezel (r=40) with luminous #FFE600 left-to-right fading rim light
        //     - Recessed holographic display screen (with subtle scanlines + real app icon + sliding/pop cards)
        //     - Crisp external segmented yellow/white pagination dashes cleanly beneath the bottom bezel
        {
            Canvas c = bannerBgCanvas;
            int w = bannerBgBmp.getWidth(), h = bannerBgBmp.getHeight();
            c.drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);

            RectF bezel = new RectF(26f, 14f, w - 18f, h - 50f);
            float bezelR = 40f;
            RectF outer = new RectF(bezel.left + 22f, bezel.top + 24f, bezel.right - 22f, bezel.bottom - 24f);
            float radius = 22f;
            float pageW = outer.width();

            // Layer 0: Soft warm golden holographic projection glow radiating behind left bezel edge
            p.setStyle(Paint.Style.FILL);
            p.setShader(new RadialGradient(
                    bezel.left + 30f, bezel.centerY(), bezel.height() * 0.82f,
                    new int[]{Color.argb(66, 255, 224, 30), Color.argb(20, 255, 212, 41), Color.TRANSPARENT},
                    new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            c.drawRect(0f, 0f, w * 0.55f, h - 24f, p);
            p.setShader(null);

            // Layer 1: Thick matte obsidian hardware projection bezel (#16181C, fully opaque so RightTechlineYellow tucks cleanly behind it)
            p.setStyle(Paint.Style.FILL);
            p.setColor(Color.argb(255, 22, 24, 28));
            c.drawRoundRect(bezel, bezelR, bezelR, p);

            // Subtle vertical metallic bezel shading (slightly brighter top edge, deep matte bottom)
            p.setShader(new LinearGradient(0f, bezel.top, 0f, bezel.bottom,
                    Color.argb(22, 255, 255, 255), Color.argb(38, 0, 0, 0), Shader.TileMode.CLAMP));
            c.drawRoundRect(bezel, bezelR, bezelR, p);
            p.setShader(null);

            // Layer 2: Signature Luminous Golden-Yellow Left Projection Rim Light (bright #FFE600 on left -> fades smoothly to right!)
            p.setStyle(Paint.Style.STROKE);
            // Outer warm yellow bloom along left edge & left corners
            p.setStrokeWidth(14f);
            p.setShader(new LinearGradient(bezel.left, 0f, bezel.left + bezel.width() * 0.55f, 0f,
                    new int[]{Color.argb(72, 255, 230, 0), Color.argb(20, 255, 212, 41), Color.TRANSPARENT},
                    new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
            c.drawRoundRect(bezel, bezelR, bezelR, p);

            // Primary crisp projection rim stroke (Endfield Yellow #FFE600 on left -> soft muted gold mid -> subtle dark glass right)
            p.setStrokeWidth(7.5f);
            p.setShader(new LinearGradient(bezel.left, 0f, bezel.right, 0f,
                    new int[]{
                            Color.argb(255, 255, 232, 18),
                            Color.argb(225, 255, 218, 32),
                            Color.argb(78, 175, 160, 72),
                            Color.argb(32, 120, 126, 138)
                    },
                    new float[]{0f, 0.22f, 0.58f, 1f},
                    Shader.TileMode.CLAMP));
            c.drawRoundRect(bezel, bezelR, bezelR, p);
            p.setShader(null);

            // Layer 3: Inner Recessed Holographic Projection Screen (clipped strictly inside the thick bezel!)
            Path clip = new Path();
            clip.addRoundRect(outer, radius, radius, Path.Direction.CW);

            c.save();
            c.clipPath(clip);

            // Recessed dark projection screen glass
            p.setStyle(Paint.Style.FILL);
            p.setColor(Color.argb(236, 14, 16, 21));
            c.drawRect(outer, p);

            // Soft dynamic atmospheric radial glow from active notification's real app icon
            float parallax = (scrollPos - Math.round(scrollPos)) * -64f;
            int glowR = Color.red(activeAccent), glowG = Color.green(activeAccent), glowB = Color.blue(activeAccent);
            p.setShader(new RadialGradient(
                    outer.left + 160f + parallax, outer.centerY() - 20f, outer.width() * 0.56f,
                    new int[]{Color.argb(56, glowR, glowG, glowB), Color.argb(18, glowR, glowG, glowB), Color.TRANSPARENT},
                    new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP));
            c.drawRect(outer, p);

            // Warm golden holographic projection rim bounce spilling subtly onto left side of inner screen
            p.setShader(new LinearGradient(outer.left, 0f, outer.left + 260f, 0f,
                    Color.argb(36, 255, 224, 30), Color.TRANSPARENT, Shader.TileMode.CLAMP));
            c.drawRect(outer, p);

            // Subtle diagonal holographic glass reflection sheen across screen
            p.setShader(new LinearGradient(outer.left, outer.top, outer.right * 0.72f, outer.bottom,
                    new int[]{Color.argb(24, 255, 255, 255), Color.argb(6, 255, 255, 255), Color.TRANSPARENT},
                    new float[]{0f, 0.42f, 1f}, Shader.TileMode.CLAMP));
            c.drawRect(outer, p);
            p.setShader(null);

            // Fine horizontal holographic projection scanlines across recessed screen (authentic projection质感!)
            p.setColor(Color.argb(18, 255, 255, 255));
            for (float sy = outer.top + 4f; sy < outer.bottom; sy += 8f) {
                c.drawRect(outer.left, sy, outer.right, sy + 1.5f, p);
            }

            // Layer 4: Either Synchronized Center-Pop Eviction (new msg pops from center, bumping out old card!)
            //          OR Continuous Horizontal Sliding Notification Pages (normal auto-rotate / finger-drag)
            if (popActive && popNewNotice != null) {
                float ease = 1f - (1f - popProgress) * (1f - popProgress) * (1f - popProgress);

                if (evictedNotice != null) {
                    float evAlpha = Math.max(0f, 1f - popProgress * 1.65f);
                    if (evAlpha > 0.01f) {
                        float evScale = 1f - 0.14f * ease;
                        float evShiftX = -320f * ease;
                        c.save();
                        c.translate(evShiftX, 0f);
                        c.scale(evScale, evScale, outer.centerX(), outer.centerY());
                        drawSingleNoticeItem(c, outer, evictedNotice, 0f, evAlpha);
                        c.restore();
                    }
                }

                float overshoot = (float) (Math.sin(popProgress * Math.PI) * 0.045);
                float popScale = 0.44f + 0.56f * ease + overshoot;
                float newAlpha = Math.min(1f, popProgress * 2.3f);
                c.save();
                c.scale(popScale, popScale, outer.centerX(), outer.centerY());
                drawSingleNoticeItem(c, outer, popNewNotice, 0f, newAlpha);
                c.restore();

                float burst = (1f - popProgress) * (1f - popProgress);
                if (burst > 0.02f) {
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(5f * burst + 1.5f);
                    p.setColor(Color.argb(Math.round(180 * burst), 255, 224, 30));
                    float inset = (1f - ease) * 140f;
                    c.drawRoundRect(new RectF(outer.left + inset, outer.top + inset * 0.4f,
                            outer.right - inset, outer.bottom - inset * 0.4f), radius, radius, p);
                }
            } else if (count == 1) {
                // Continuous smooth rubber-band relative to drag origin only (NEVER sawtooth scrollPos - round(scrollPos)!)
                float singleDelta = Math.max(-0.32f, Math.min(0.32f, scrollPos - bannerDragStartPos));
                float rubber = (draggingNow || bannerAnimating) ? (singleDelta * -0.24f * pageW) : 0f;
                drawBannerSlidePage(c, outer, notices, hasPerm, 0, rubber, 1f);
            } else {
                int baseSlot = (int) Math.floor(scrollPos);
                float frac = scrollPos - baseSlot;
                int leftIdx = Math.floorMod(baseSlot, count);
                int rightIdx = Math.floorMod(baseSlot + 1, count);

                float leftAlpha = 1f - frac * 0.45f;
                drawBannerSlidePage(c, outer, notices, hasPerm, leftIdx, -frac * pageW, leftAlpha);

                if (frac > 0.002f) {
                    float rightAlpha = 0.55f + frac * 0.45f;
                    drawBannerSlidePage(c, outer, notices, hasPerm, rightIdx, (1f - frac) * pageW, rightAlpha);

                    float seamX = outer.left + (1f - frac) * pageW;
                    p.setStyle(Paint.Style.FILL);
                    p.setShader(new LinearGradient(seamX - 24f, 0, seamX + 24f, 0,
                            new int[]{Color.TRANSPARENT, Color.argb(105, 255, 232, 42), Color.TRANSPARENT},
                            null, Shader.TileMode.CLAMP));
                    c.drawRect(seamX - 24f, outer.top + 24f, seamX + 24f, outer.bottom - 24f, p);
                    p.setShader(null);
                }
            }

            // Subtle drag/tap cue tucked cleanly at bottom-right inside recessed screen
            if (draggingNow) {
                Paint fp = new Paint(Paint.ANTI_ALIAS_FLAG);
                fp.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
                fp.setTextAlign(Paint.Align.RIGHT);
                fp.setTextSize(21f);
                fp.setColor(Color.argb(235, 255, 230, 30));
                c.drawText("◀  DRAG TO SWITCH  ▶", outer.right - 26f, outer.bottom - 16f, fp);
            }

            c.restore(); // end recessed screen clip

            // Crisp recessed inner bezel hairline framing the screen
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(2.2f);
            p.setColor(Color.argb(46, 255, 255, 255));
            c.drawRoundRect(outer, radius, radius, p);

            // Layer 5: Authentic Official External Segmented Pagination Dashes cleanly beneath the bottom bezel!
            int nDots = Math.max(1, Math.min(6, count));
            float barLeft = bezel.left + 30f;
            float barRight = bezel.right - 30f;
            float dashGap = 18f;
            float dashW = (barRight - barLeft - dashGap * (nDots - 1)) / nDots;
            float dashY = bezel.bottom + 18f;
            float dashH = 10f;

            p.setStyle(Paint.Style.FILL);
            p.setColor(Color.argb(105, 215, 222, 232));
            for (int i = 0; i < nDots; i++) {
                float sx = barLeft + i * (dashW + dashGap);
                c.drawRoundRect(new RectF(sx, dashY, sx + dashW, dashY + dashH), 4f, 4f, p);
            }

            // Smoothly gliding Endfield Yellow active dash with seamless slide-wrap from last card back to first!
            c.save();
            c.clipRect(barLeft, dashY - 2f, barRight, dashY + dashH + 2f);
            p.setColor(Color.rgb(255, 232, 18));
            if (count <= 1) {
                c.drawRoundRect(new RectF(barLeft, dashY, barLeft + dashW, dashY + dashH), 4f, 4f, p);
            } else {
                float posInCycle = ((scrollPos % count) + count) % count;
                float dotPos = (count == nDots)
                        ? posInCycle
                        : ((posInCycle / (float) count) * nDots);
                float stepW = dashW + dashGap;
                float spanW = nDots * stepW;
                float ax = barLeft + dotPos * stepW;
                c.drawRoundRect(new RectF(ax, dashY, ax + dashW, dashY + dashH), 4f, 4f, p);
                // When wrapping smoothly from last slot -> first slot, draw the incoming wrapped segment sliding in from left!
                if (ax + dashW > barRight) {
                    float axWrap = ax - spanW;
                    c.drawRoundRect(new RectF(axWrap, dashY, axWrap + dashW, dashY + dashH), 4f, 4f, p);
                } else if (ax < barLeft) {
                    float axWrap = ax + spanW;
                    c.drawRoundRect(new RectF(axWrap, dashY, axWrap + dashW, dashY + dashH), 4f, 4f, p);
                }
            }
            c.restore();
        }

        return newsDirty;
    }

    private static int blendColor(int c0, int c1, float t) {
        float k = Math.max(0f, Math.min(1f, t));
        int r = Math.round(Color.red(c0) + (Color.red(c1) - Color.red(c0)) * k);
        int g = Math.round(Color.green(c0) + (Color.green(c1) - Color.green(c0)) * k);
        int b = Math.round(Color.blue(c0) + (Color.blue(c1) - Color.blue(c0)) * k);
        return Color.rgb(r, g, b);
    }

    private void drawSingleNoticeItem(Canvas c, RectF outer, HudNotificationListener.NoticeItem item,
                                      float offsetX, float alphaScale) {
        if (item == null) return;
        String bodyRaw = item.text != null ? item.text.replace('\n', ' ').replaceAll("\\s+", " ").trim() : "";
        if (bodyRaw.equals(item.title)) bodyRaw = "";
        drawBannerPageContent(c, outer, item.appName, item.timeStr, item.title, bodyRaw, item.icon, item.accentColor, offsetX, alphaScale);
    }

    private void drawBannerSlidePage(Canvas c, RectF outer, List<HudNotificationListener.NoticeItem> notices,
                                     boolean hasPerm, int idx, float offsetX, float alphaScale) {
        String appName;
        String timeStr;
        String headline;
        String bodyRaw;
        Bitmap icon = null;
        int accent = Color.rgb(255, 212, 41);

        if (!notices.isEmpty()) {
            HudNotificationListener.NoticeItem item = notices.get(Math.floorMod(idx, notices.size()));
            drawSingleNoticeItem(c, outer, item, offsetX, alphaScale);
            return;
        } else {
            int slot = Math.floorMod(idx, 3);
            reusableDate.setTime(System.currentTimeMillis());
            timeStr = bannerTimeFmt.format(reusableDate);
            if (slot == 0) {
                appName = "ENDFIELD LINK";
                headline = hasPerm ? "消息栏已联动 · 暂无新通知" : "待开启通知使用权";
                bodyRaw = hasPerm
                        ? "收到微信、QQ、B站或游戏消息后将自动在此以卡片形式轮播"
                        : "请在控制台开启通知使用权，自动联动消息栏与网易云播放器";
            } else if (slot == 1) {
                appName = "Y700 TELEMETRY";
                headline = "终端供电 " + batteryPct + "%" + (batteryCharging ? " · 充能中" : " · 协议待机");
                bodyRaw = "Adreno 830 Vulkan 1.3 硬件渲染 · 200Hz 陀螺仪 3D 视差已就绪";
            } else {
                appName = "PROTOCOL GUIDE";
                headline = "快捷手势与交互说明";
                bodyRaw = "左右拖动本公告栏切换通知 · 点左首格解锁 · 点左下红键息屏";
            }
        }
        drawBannerPageContent(c, outer, appName, timeStr, headline, bodyRaw, icon, accent, offsetX, alphaScale);
    }

    private void drawBannerPageContent(Canvas c, RectF outer, String appName, String timeStr,
                                       String headline, String bodyRaw, Bitmap icon, int accent,
                                       float offsetX, float alphaScale) {

        int aFull = Math.max(0, Math.min(255, Math.round(255f * alphaScale)));
        int aMeta = Math.max(0, Math.min(255, Math.round(215f * alphaScale)));
        int aBody = Math.max(0, Math.min(255, Math.round(212f * alphaScale)));

        c.save();
        c.translate(offsetX, 0f);

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);

        // Left: Large, Crisp Rounded-Square Real App Icon / Notification Avatar (208 x 208, vertically centered!)
        float iconSize = 208f;
        float iconL = outer.left + 38f;
        float iconT = outer.centerY() - iconSize * 0.5f;
        RectF iconRect = new RectF(iconL, iconT, iconL + iconSize, iconT + iconSize);
        float iconR = 36f;

        c.save();
        Path iconClip = new Path();
        iconClip.addRoundRect(iconRect, iconR, iconR, Path.Direction.CW);
        c.clipPath(iconClip);
        if (icon != null && !icon.isRecycled()) {
            p.setAlpha(aFull);
            c.drawBitmap(icon, new Rect(0, 0, icon.getWidth(), icon.getHeight()), iconRect, p);
            p.setAlpha(255);
        } else {
            // Sleek dark Endfield emblem badge when idle/system card
            p.setStyle(Paint.Style.FILL);
            p.setColor(Color.argb(Math.round(224f * alphaScale), 26, 30, 38));
            c.drawRect(iconRect, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(6f);
            p.setColor(Color.argb(aFull, 255, 230, 18));
            c.drawCircle(iconRect.centerX(), iconRect.centerY(), 54f, p);
            p.setStyle(Paint.Style.FILL);
            c.drawCircle(iconRect.centerX(), iconRect.centerY(), 17f, p);
        }
        c.restore();

        // Subtle frosted hairline rim on app icon
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2.6f);
        p.setColor(Color.argb(Math.round(105f * alphaScale), 255, 255, 255));
        c.drawRoundRect(iconRect, iconR, iconR, p);

        // Right Content Column (generous spacing, enlarged readable typography!)
        float tx = iconRect.right + 36f;
        float rightEdge = outer.right - 36f;
        float maxW = rightEdge - tx;

        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        tp.setShadowLayer(6f, 0f, 2f, Color.argb(Math.round(190f * alphaScale), 0, 0, 0));

        // Row 1: Enlarged App Name badge pill (34px) + Right-aligned Timestamp (34px)
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(Math.round(52f * alphaScale), Color.red(accent), Color.green(accent), Color.blue(accent)));
        tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tp.setTextSize(34f);
        String appDisp = fitText(tp, appName, maxW - 155f);
        float pillPadX = 20f;
        float appPillW = tp.measureText(appDisp) + pillPadX * 2f;
        c.drawRoundRect(new RectF(tx, outer.top + 34f, tx + appPillW, outer.top + 88f), 12f, 12f, p);

        tp.setColor(Color.argb(aFull, 255, 232, 72));
        c.drawText(appDisp, tx + pillPadX, outer.top + 73f, tp);

        tp.setTextAlign(Paint.Align.RIGHT);
        tp.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        tp.setTextSize(34f);
        tp.setColor(Color.argb(aMeta, 218, 226, 238));
        c.drawText(timeStr, rightEdge, outer.top + 73f, tp);
        tp.setTextAlign(Paint.Align.LEFT);

        // Row 2: Large Bold Crisp White Headline (62px!)
        tp.setColor(Color.argb(aFull, 255, 255, 255));
        tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tp.setTextSize(62f);
        c.drawText(fitText(tp, headline, maxW), tx, outer.top + 168f, tp);

        // Row 3 & 4: Large Clean 2-Line Pixel-Wrapped Body Text (42px!)
        if (!bodyRaw.isEmpty()) {
            tp.setColor(Color.argb(aBody, 228, 234, 244));
            tp.setTypeface(Typeface.SANS_SERIF);
            tp.setTextSize(42f);
            int split = tp.breakText(bodyRaw, true, maxW, null);
            String line1 = bodyRaw.substring(0, split).trim();
            c.drawText(line1, tx, outer.top + 238f, tp);
            if (split < bodyRaw.length()) {
                String rest = bodyRaw.substring(split).trim();
                c.drawText(fitText(tp, rest, maxW), tx, outer.top + 296f, tp);
            }
        } else {
            tp.setColor(Color.argb(Math.round(160f * alphaScale), 200, 210, 224));
            tp.setTypeface(Typeface.MONOSPACE);
            tp.setTextSize(34f);
            c.drawText("NOTIFICATION  //  " + timeStr, tx, outer.top + 242f, tp);
        }

        c.restore();
    }

    // =========================================================================
    // 3. BOTTOM-LEFT CHARACTER ID CARD LINKED TO NETEASE CLOUD MUSIC
    // =========================================================================
    private void renderMusicAvatar(HudNotificationListener.MediaSnapshot media) {
        Canvas c = avatarCanvas;
        int w = avatarBmp.getWidth(), h = avatarBmp.getHeight();
        c.drawColor(Color.rgb(18, 20, 24));
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        if (media.albumArt != null && !media.albumArt.isRecycled()) {
            // Center-crop real album art into 272x272
            int aw = media.albumArt.getWidth(), ah = media.albumArt.getHeight();
            int side = Math.min(aw, ah);
            int sx = (aw - side) / 2, sy = (ah - side) / 2;
            c.drawBitmap(media.albumArt, new Rect(sx, sy, sx + side, sy + side), new Rect(0, 0, w, h), p);
            // Subtle bottom vignette for badge readability
            p.setShader(new LinearGradient(0, h * 0.55f, 0, h,
                    Color.TRANSPARENT, Color.argb(185, 10, 12, 16), Shader.TileMode.CLAMP));
            c.drawRect(0, h * 0.55f, w, h, p);
            p.setShader(null);
        } else {
            // Sleek NetEase crimson-gold vinyl disc emblem when idle
            p.setShader(new RadialGradient(w * 0.5f, h * 0.5f, w * 0.52f,
                    new int[]{Color.rgb(52, 20, 24), Color.rgb(20, 20, 24), Color.rgb(12, 14, 18)},
                    new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, p);
            p.setShader(null);

            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(4f);
            p.setColor(Color.argb(110, 255, 255, 255));
            c.drawCircle(w * 0.5f, h * 0.5f, 96f, p);
            p.setStrokeWidth(2f);
            p.setColor(Color.argb(75, 255, 230, 0));
            c.drawCircle(w * 0.5f, h * 0.5f, 74f, p);

            p.setStyle(Paint.Style.FILL);
            p.setColor(Color.rgb(218, 42, 42));
            c.drawCircle(w * 0.5f, h * 0.5f, 44f, p);
            p.setColor(Color.rgb(255, 230, 0));
            c.drawCircle(w * 0.5f, h * 0.5f, 12f, p);
        }

        // Crisp pure-white Play/Pause corner badge (matches pure white player frame)
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(225, 255, 255, 255));
        c.drawRoundRect(new RectF(w - 68, h - 52, w - 12, h - 12), 8, 8, p);
        p.setColor(Color.rgb(18, 20, 24));
        p.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        p.setTextSize(24f);
        p.setTextAlign(Paint.Align.CENTER);
        c.drawText(media.playing ? "❚❚" : "▶", w - 40f, h - 22f, p);
    }

    private Bitmap getOrCreateBlurredArt(HudNotificationListener.MediaSnapshot media) {
        if (media == null || media.albumArt == null || media.albumArt.isRecycled()) return null;
        Bitmap cached = blurredArtMap.get(media.artVersion);
        if (cached != null && !cached.isRecycled()) return cached;
        if (blurredArtMap.size() >= 5) blurredArtMap.clear();
        Bitmap b = Bitmap.createScaledBitmap(media.albumArt, 24, 24, true);
        blurredArtMap.put(media.artVersion, b);
        return b;
    }

    /**
     * Renders the Bottom-Left Multi-Source Player Card with vertical cut-the-deck ("上下切牌式翻页")
     * transitions when multiple media sources (e.g. Bilibili + NetEase Cloud Music) are active.
     */
    private void renderMusicProfileCardDeck(List<HudNotificationListener.MediaSnapshot> deck,
                                            float scrollPos, boolean draggingNow, long nowMs) {
        Canvas c = profileBgCanvas;
        int w = profileBgBmp.getWidth(), h = profileBgBmp.getHeight(); // 1060 x 408 (2x HiDPI)
        c.drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR);
        if (deck == null || deck.isEmpty()) return;

        RectF cardRect = new RectF(64f, 40f, w - 64f, h - 40f);
        float radius = 34f;
        int count = deck.size();

        if (count == 1) {
            drawSinglePlayerCard(c, cardRect, radius, deck.get(0), 0, 1, nowMs, 1f);
            return;
        }

        // Subtle stacked-deck back-edge silhouette peeking cleanly at top when multiple sources exist!
        Paint sp = new Paint(Paint.ANTI_ALIAS_FLAG);
        RectF peekBack = new RectF(cardRect.left + 28f, cardRect.top - 12f, cardRect.right - 28f, cardRect.top + 36f);
        sp.setStyle(Paint.Style.FILL);
        sp.setColor(Color.argb(145, 34, 38, 48));
        c.drawRoundRect(peekBack, 22f, 22f, sp);
        sp.setStyle(Paint.Style.STROKE);
        sp.setStrokeWidth(1.6f);
        sp.setColor(Color.argb(115, 255, 230, 0));
        c.drawRoundRect(peekBack, 22f, 22f, sp);

        int baseSlot = (int) Math.floor(scrollPos);
        float frac = scrollPos - baseSlot;
        int curIdx = Math.floorMod(baseSlot, count);
        int nextIdx = Math.floorMod(baseSlot + 1, count);

        if (frac <= 0.002f) {
            drawSinglePlayerCard(c, cardRect, radius, deck.get(curIdx), curIdx, count, nowMs, 1f);
            return;
        }

        // True "切牌式翻页" (Cut-the-deck vertical flip):
        // 1) Incoming card rises from beneath & scales up smoothly (0.90 -> 1.00)
        float inScale = 0.90f + 0.10f * frac;
        float inDy = (1f - frac) * 92f;
        float inAlpha = 0.25f + 0.75f * frac;
        c.save();
        c.translate(0f, inDy);
        c.scale(inScale, inScale, cardRect.centerX(), cardRect.centerY());
        drawSinglePlayerCard(c, cardRect, radius, deck.get(nextIdx), nextIdx, count, nowMs, inAlpha);
        c.restore();

        // 2) Outgoing front card lifts upward off the stack & fades cleanly (1.00 -> 0.12)
        float outScale = 1.00f - 0.06f * frac;
        float outDy = -frac * 290f;
        float outAlpha = Math.max(0.08f, 1f - frac * 0.92f);
        c.save();
        c.translate(0f, outDy);
        c.scale(outScale, outScale, cardRect.centerX(), cardRect.centerY());
        drawSinglePlayerCard(c, cardRect, radius, deck.get(curIdx), curIdx, count, nowMs, outAlpha);
        c.restore();
    }

    private void drawSinglePlayerCard(Canvas c, RectF cardRect, float radius,
                                      HudNotificationListener.MediaSnapshot media,
                                      int cardIdx, int totalCards, long nowMs, float alphaScale) {
        int layerId = (alphaScale < 0.995f)
                ? c.saveLayerAlpha(0f, 0f, profileBgBmp.getWidth(), profileBgBmp.getHeight(), Math.round(alphaScale * 255f))
                : -1;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        Path cardPath = new Path();
        cardPath.addRoundRect(cardRect, radius, radius, Path.Direction.CW);

        c.save();
        c.clipPath(cardPath);

        // 1) Base translucent obsidian frosted glass (dedicated music player surface, ZERO reused game card textures!)
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(232, 16, 18, 22));
        c.drawRect(cardRect, p);

        // 2) Softly blurred atmospheric album-art frosted glow when playing (or clean subtle dark acoustic waves when idle)
        Bitmap blurArt = getOrCreateBlurredArt(media);
        if (blurArt != null) {
            p.setAlpha(118);
            c.drawBitmap(blurArt, new Rect(0, 0, blurArt.getWidth(), blurArt.getHeight()), cardRect, p);
            p.setAlpha(255);
            // Smooth matte charcoal frost overlay for razor-sharp white typography & controls
            p.setShader(new LinearGradient(cardRect.left, cardRect.top, cardRect.right, cardRect.bottom,
                    new int[]{Color.argb(196, 14, 16, 20), Color.argb(164, 16, 18, 23), Color.argb(190, 12, 14, 18)},
                    new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            c.drawRect(cardRect, p);
            p.setShader(null);
        } else {
            // Subtle geometric concentric acoustic arcs on pure dark matte glass
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(2f);
            p.setColor(Color.argb(22, 255, 255, 255));
            for (int r = 140; r <= 420; r += 70) {
                c.drawCircle(cardRect.right - 90f, cardRect.centerY(), r, p);
            }
            p.setStyle(Paint.Style.FILL);
        }

        // Subtle pure-white top glass sheen
        p.setShader(new LinearGradient(0, cardRect.top, 0, cardRect.top + 115f,
                Color.argb(24, 255, 255, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP));
        c.drawRect(cardRect, p);
        p.setShader(null);

        // 3) LEFT: Dedicated Rounded-Square Album Cover Art (244 x 244, crisp pure-white border)
        float artSize = 244f;
        float artL = cardRect.left + 32f;
        float artT = cardRect.centerY() - artSize * 0.5f;
        RectF artRect = new RectF(artL, artT, artL + artSize, artT + artSize);
        float artR = 22f;

        c.save();
        Path artClip = new Path();
        artClip.addRoundRect(artRect, artR, artR, Path.Direction.CW);
        c.clipPath(artClip);
        if (media.albumArt != null && !media.albumArt.isRecycled()) {
            int aw = media.albumArt.getWidth(), ah = media.albumArt.getHeight();
            int side = Math.min(aw, ah);
            int sx = (aw - side) / 2, sy = (ah - side) / 2;
            c.drawBitmap(media.albumArt, new Rect(sx, sy, sx + side, sy + side), artRect, p);
        } else {
            // Minimal monochrome vinyl disc icon when standby
            p.setColor(Color.rgb(24, 26, 32));
            c.drawRect(artRect, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(3f);
            p.setColor(Color.argb(120, 255, 255, 255));
            c.drawCircle(artRect.centerX(), artRect.centerY(), 86f, p);
            p.setStrokeWidth(2f);
            p.setColor(Color.argb(60, 255, 255, 255));
            c.drawCircle(artRect.centerX(), artRect.centerY(), 64f, p);
            c.drawCircle(artRect.centerX(), artRect.centerY(), 46f, p);
            p.setStyle(Paint.Style.FILL);
            p.setColor(Color.WHITE);
            c.drawCircle(artRect.centerX(), artRect.centerY(), 22f, p);
            p.setColor(Color.rgb(20, 22, 26));
            c.drawCircle(artRect.centerX(), artRect.centerY(), 7f, p);
        }
        c.restore();

        // Delicate frosted hairline rim around album cover (subtle, never harsh)
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.8f);
        p.setColor(Color.argb(78, 255, 255, 255));
        c.drawRoundRect(artRect, artR, artR, p);

        // 4) RIGHT COLUMN: True Music Player Layout (x = 374..960, width = 586)
        float rx = artRect.right + 34f;
        float rw = cardRect.right - (totalCards > 1 ? 46f : 34f) - rx;
        float rightEdge = rx + rw;

        // Row A: Real Source Tag (NETEASE CLOUD / BILIBILI / etc.) + Multi-Source Deck Pill + 5-bar Visualizer
        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        tp.setShadowLayer(6f, 0f, 2f, Color.argb(210, 0, 0, 0));
        tp.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        tp.setTextSize(20f);
        boolean isBili = media.sourceLabel != null && media.sourceLabel.contains("BILIBILI");
        tp.setColor(isBili ? Color.rgb(72, 210, 255) : Color.argb(210, 236, 240, 246));
        String statusSuffix = media.active ? (media.playing ? "  ·  LIVE" : "  ·  PAUSED") : "  ·  STANDBY";
        String deckTag = (totalCards > 1) ? ("  ↕ " + (cardIdx + 1) + "/" + totalCards) : "";
        String sourceTag = (media.sourceLabel != null ? media.sourceLabel : "NETEASE CLOUD") + statusSuffix + deckTag;
        c.drawText(sourceTag, rx, cardRect.top + 48f, tp);

        // Vertical stacked-deck indicator pips on far-right edge when multiple sources exist!
        if (totalCards > 1) {
            float pipX = cardRect.right - 20f;
            float pipTotalH = totalCards * 20f + (totalCards - 1) * 8f;
            float pipY0 = cardRect.centerY() - pipTotalH * 0.5f;
            p.setStyle(Paint.Style.FILL);
            for (int k = 0; k < totalCards; k++) {
                boolean activePip = (k == cardIdx);
                p.setColor(activePip ? Color.rgb(255, 230, 0) : Color.argb(95, 210, 220, 235));
                float py = pipY0 + k * 28f;
                c.drawRoundRect(new RectF(pipX - (activePip ? 4f : 2.5f), py,
                        pipX + (activePip ? 4f : 2.5f), py + 20f), 4f, 4f, p);
            }
        }

        // Live 5-bar pure-white audio visualizer at top-right
        p.setStyle(Paint.Style.FILL);
        for (int i = 0; i < 5; i++) {
            float bh;
            if (media.playing) {
                float phase = (float) Math.sin((nowMs * 0.013) + i * 1.35);
                bh = 7f + (phase * 0.5f + 0.5f) * 20f;
                p.setColor(Color.WHITE);
            } else {
                bh = 6f + (i % 2) * 4f;
                p.setColor(Color.argb(110, 255, 255, 255));
            }
            float bx = rightEdge - 66f + i * 14f;
            c.drawRoundRect(new RectF(bx, cardRect.top + 52f - bh, bx + 7f, cardRect.top + 52f), 3.5f, 3.5f, p);
        }

        // Row B: Hero Song Title + Artist Name
        String title = media.active ? media.title : "网易云音乐";
        String artist = media.active ? media.artist : "轻触下方控制键播停 / 切歌";
        tp.setColor(Color.WHITE);
        tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tp.setTextSize(46f);
        c.drawText(fitText(tp, title, rw), rx, cardRect.top + 114f, tp);

        tp.setColor(Color.argb(195, 224, 230, 240));
        tp.setTypeface(Typeface.SANS_SERIF);
        tp.setTextSize(26f);
        c.drawText(fitText(tp, artist, rw), rx, cardRect.top + 154f, tp);

        // Row C: Full-Width Pure-White Playback Scrubber Bar + Tabular Timestamps
        long posMs = media.livePositionMs();
        long durMs = media.durationMs;
        float progress = (durMs > 0) ? Math.max(0f, Math.min(1f, posMs / (float) durMs)) : (media.playing ? 0.35f : 0f);

        float barY = cardRect.top + 184f;
        float barH = 10f;
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(68, 255, 255, 255));
        c.drawRoundRect(new RectF(rx, barY, rightEdge, barY + barH), 5f, 5f, p);

        float fillW = media.active ? Math.max(12f, rw * progress) : (rw * 0.22f);
        p.setColor(Color.WHITE);
        c.drawRoundRect(new RectF(rx, barY, rx + fillW, barY + barH), 5f, 5f, p);
        // Pure white playhead thumb with crisp outer halo
        p.setColor(Color.argb(72, 255, 255, 255));
        c.drawCircle(rx + fillW, barY + barH * 0.5f, 15f, p);
        p.setColor(Color.WHITE);
        c.drawCircle(rx + fillW, barY + barH * 0.5f, 9f, p);

        tp.setTypeface(Typeface.MONOSPACE);
        tp.setTextSize(21f);
        tp.setColor(Color.argb(205, 234, 238, 246));
        c.drawText(media.active ? formatMs(posMs) : "00:00", rx, barY + 34f, tp);
        tp.setTextAlign(Paint.Align.RIGHT);
        c.drawText(media.active && durMs > 0 ? formatMs(durMs) : "--:--", rightEdge, barY + 34f, tp);
        tp.setTextAlign(Paint.Align.LEFT);

        // Row D: Dedicated Pure-White Media Transport Controls (Prev | Play/Pause | Next)
        float ctrlCy = cardRect.bottom - 52f;
        float ctrlCx = rx + rw * 0.5f;
        float btnStep = 148f;
        boolean flashOn = (pressedMediaBtn != 0 && nowMs <= pressedMediaBtnUntilMs);

        // 1) Previous Track (⏮)
        float prevX = ctrlCx - btnStep;
        p.setStyle(Paint.Style.FILL);
        p.setColor(flashOn && pressedMediaBtn == 1 ? Color.argb(120, 255, 255, 255) : Color.argb(28, 255, 255, 255));
        c.drawCircle(prevX, ctrlCy, 34f, p);
        drawPrevIcon(c, prevX, ctrlCy, 22f, Color.WHITE);

        // 2) Play / Pause Hero Button (Pure White Circle + Dark Icon)
        float playR = (flashOn && pressedMediaBtn == 2) ? 35f : 38f;
        p.setColor(Color.WHITE);
        c.drawCircle(ctrlCx, ctrlCy, playR, p);
        if (media.playing) {
            drawPauseIcon(c, ctrlCx, ctrlCy, 24f, Color.rgb(16, 18, 22));
        } else {
            drawPlayIcon(c, ctrlCx + 3f, ctrlCy, 24f, Color.rgb(16, 18, 22));
        }

        // 3) Next Track (⏭)
        float nextX = ctrlCx + btnStep;
        p.setColor(flashOn && pressedMediaBtn == 3 ? Color.argb(120, 255, 255, 255) : Color.argb(28, 255, 255, 255));
        c.drawCircle(nextX, ctrlCy, 34f, p);
        drawNextIcon(c, nextX, ctrlCy, 22f, Color.WHITE);

        c.restore();

        // 5) Official Endfield Smoked-Glass Edge质感 (pure white, monochrome — NO harsh bright full-box outline!):
        //    - Left side melts seamlessly into dark smoked glass (alpha 14 -> 42)
        //    - Right edge & right corners catch delicate pure-white specular rim light (alpha 145 -> 205)
        //    - Subtle pure-white vertical right-edge accent notch matching the official BP13 card silhouette
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2.4f);
        p.setShader(new LinearGradient(cardRect.left, 0f, cardRect.right, 0f,
                new int[]{
                        Color.argb(14, 255, 255, 255),
                        Color.argb(38, 255, 255, 255),
                        Color.argb(112, 255, 255, 255),
                        Color.argb(198, 255, 255, 255)
                },
                new float[]{0f, 0.38f, 0.76f, 1f},
                Shader.TileMode.CLAMP));
        c.drawRoundRect(cardRect, radius, radius, p);

        // Soft secondary outer specular bloom on the right rim only
        p.setStrokeWidth(5.0f);
        p.setShader(new LinearGradient(cardRect.left + cardRect.width() * 0.55f, 0f, cardRect.right, 0f,
                new int[]{Color.TRANSPARENT, Color.argb(36, 255, 255, 255)},
                null, Shader.TileMode.CLAMP));
        c.drawRoundRect(cardRect, radius, radius, p);
        p.setShader(null);

        // Sleek pure-white vertical edge accent bar on right border (echoes the official Endfield edge质感)
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(230, 255, 255, 255));
        c.drawRoundRect(new RectF(
                cardRect.right - 7f,
                cardRect.top + cardRect.height() * 0.42f,
                cardRect.right + 1f,
                cardRect.top + cardRect.height() * 0.78f), 4f, 4f, p);
        if (layerId >= 0) c.restoreToCount(layerId);
    }

    private static void drawPlayIcon(Canvas c, float cx, float cy, float size, int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
        float h = size * 0.56f;
        float w = size * 0.52f;
        Path path = new Path();
        path.moveTo(cx - w * 0.72f, cy - h);
        path.lineTo(cx + w * 0.95f, cy);
        path.lineTo(cx - w * 0.72f, cy + h);
        path.close();
        c.drawPath(path, p);
    }

    private static void drawPauseIcon(Canvas c, float cx, float cy, float size, int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
        float barW = size * 0.26f;
        float barH = size * 0.96f;
        float gap = size * 0.18f;
        c.drawRoundRect(new RectF(cx - gap * 0.5f - barW, cy - barH * 0.5f, cx - gap * 0.5f, cy + barH * 0.5f), 3f, 3f, p);
        c.drawRoundRect(new RectF(cx + gap * 0.5f, cy - barH * 0.5f, cx + gap * 0.5f + barW, cy + barH * 0.5f), 3f, 3f, p);
    }

    private static void drawPrevIcon(Canvas c, float cx, float cy, float size, int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
        float h = size * 0.52f;
        float barW = size * 0.18f;
        c.drawRoundRect(new RectF(cx - size * 0.56f, cy - h, cx - size * 0.56f + barW, cy + h), 2f, 2f, p);
        Path tri = new Path();
        tri.moveTo(cx - size * 0.28f, cy);
        tri.lineTo(cx + size * 0.54f, cy - h);
        tri.lineTo(cx + size * 0.54f, cy + h);
        tri.close();
        c.drawPath(tri, p);
    }

    private static void drawNextIcon(Canvas c, float cx, float cy, float size, int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
        float h = size * 0.52f;
        float barW = size * 0.18f;
        c.drawRoundRect(new RectF(cx + size * 0.56f - barW, cy - h, cx + size * 0.56f, cy + h), 2f, 2f, p);
        Path tri = new Path();
        tri.moveTo(cx + size * 0.28f, cy);
        tri.lineTo(cx - size * 0.54f, cy - h);
        tri.lineTo(cx - size * 0.54f, cy + h);
        tri.close();
        c.drawPath(tri, p);
    }

    private static String fitText(Paint p, String text, float maxWidth) {
        if (text == null) return "";
        if (p.measureText(text) <= maxWidth) return text;
        int end = text.length();
        while (end > 1 && p.measureText(text.substring(0, end) + "…") > maxWidth) end--;
        return text.substring(0, end) + "…";
    }

    private static String ellipsize(String s, int maxChars) {
        if (s == null) return "";
        return s.length() <= maxChars ? s : s.substring(0, Math.max(1, maxChars - 1)) + "…";
    }

    private static String formatMs(long ms) {
        long sec = Math.max(0L, ms / 1000L);
        return String.format(Locale.US, "%02d:%02d", sec / 60L, sec % 60L);
    }
}
