package com.y700.hudlock.poc;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.FrameLayout;

import java.lang.ref.WeakReference;

public class HudLockActivity extends Activity {
    private static final String TAG = "Y700_HUD_POC";
    private static WeakReference<HudLockActivity> currentRef = new WeakReference<>(null);
    public static volatile boolean useNativeVulkan = true;

    private FrameLayout rootContainer;
    private NativeWatchSurfaceView vulkanView;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private boolean unlocking = false;
    private long lastTapMs = 0L;
    private boolean bannerTouchActive = false;
    private boolean bannerDragMoved = false;
    private float bannerDownX = 0f;
    private float bannerDownY = 0f;
    private float bannerLastX = 0f;
    private long bannerLastEvTimeMs = 0L;
    private float bannerVelCardsPerSec = 0f;
    private boolean rightTouchActive = false;
    private boolean rightDragMoved = false;
    private float rightDownX = 0f;
    private float rightDownY = 0f;
    private float rightLastY = 0f;
    private long rightLastEvTimeMs = 0L;
    private float rightVelPxPerSec = 0f;
    private long lastPlayerTapMs = 0L;
    private Runnable pendingPlayerSingleTap = null;
    private boolean playerTouchActive = false;
    private boolean playerDragMoved = false;
    private float playerDownX = 0f;
    private float playerDownY = 0f;
    private float playerLastY = 0f;
    private long playerLastEvTimeMs = 0L;
    private float playerVelCardsPerSec = 0f;
    private boolean tiltTouchActive = false;
    private boolean tiltDragMoved = false;
    private float tiltDownX = 0f;
    private float tiltDownY = 0f;
    private boolean dialControlTouchActive = false;
    private android.widget.ImageView vpnCurtainView = null;
    private android.graphics.Bitmap vpnCurtainBmp = null;
    private boolean vpnToggleInProgress = false;

    public static void finishIfRunning() {
        HudLockActivity act = currentRef.get();
        if (act != null && !act.isFinishing()) {
            act.runOnUiThread(act::finishImmediately);
        }
    }

    public static boolean isLockscreenActive() {
        HudLockActivity act = currentRef.get();
        return act != null && !act.isFinishing() && !act.isDestroyed() && !act.unlocking;
    }

    public static void notifyScreenInteractive(boolean interactive) {
        HudLockActivity act = currentRef.get();
        if (act != null && act.vulkanView != null) {
            act.runOnUiThread(() -> {
                if (interactive) {
                    act.vulkanView.resetGyroBaseline();
                }
                act.vulkanView.setRenderingActive(interactive);
            });
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        long tCreate = SystemClock.elapsedRealtime();
        super.onCreate(savedInstanceState);
        currentRef = new WeakReference<>(this);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        setShowWhenLocked(true);

        overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0);
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0);

        Window w = getWindow();
        w.setDecorFitsSystemWindows(false);
        w.getDecorView().setBackgroundColor(Color.BLACK);

        int bestHz = applyMaxRefreshRate(w);
        hideSystemBars();

        rootContainer = new FrameLayout(this);
        rootContainer.setBackgroundColor(Color.BLACK);
        setContentView(rootContainer);

        HudAudioEngine.init(this);
        if (!HudNotificationListener.isConnected() && HudNotificationListener.isNotificationAccessEnabled(this)) {
            try {
                android.service.notification.NotificationListenerService.requestRebind(
                        new android.content.ComponentName(this, HudNotificationListener.class));
            } catch (Throwable ignored) {}
        }

        if (useNativeVulkan && NativeWatchBridge.isLoaded()) {
            mountNativeVulkanWatch();
        } else {
            HudWebViewHost host = HudWebViewHost.get(this);
            WebView webView = host.attachTo(this, this::handleUnlock);
            rootContainer.addView(webView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));
        }

        String trigger = getIntent() != null ? getIntent().getStringExtra("trigger") : "unknown";
        long triggerMs = getIntent() != null ? getIntent().getLongExtra("triggerMs", 0L) : 0L;
        Log.i(TAG, "LOCK_ACTIVITY_ON_CREATE renderer=" + (vulkanView != null ? "VULKAN_EXE" : "WEBVIEW")
                + " trigger=" + trigger
                + " launchToCreateMs=" + (triggerMs > 0 ? (tCreate - triggerMs) : -1)
                + " orientation=" + getResources().getConfiguration().orientation
                + " targetHz=" + bestHz);

        rootContainer.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                rootContainer.getViewTreeObserver().removeOnPreDrawListener(this);
                HudWebViewHost.get(HudLockActivity.this).markFirstFrame(SystemClock.elapsedRealtime(), bestHz);
                return true;
            }
        });
    }

    private void mountNativeVulkanWatch() {
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        boolean interactive = pm != null && pm.isInteractive();

        vulkanView = new NativeWatchSurfaceView(this);
        vulkanView.setRenderingActive(interactive);
        vulkanView.setOnTouchListener((v, ev) -> {
            int action = ev.getActionMasked();
            if (action != MotionEvent.ACTION_DOWN
                    && action != MotionEvent.ACTION_MOVE
                    && action != MotionEvent.ACTION_UP
                    && action != MotionEvent.ACTION_CANCEL) {
                return false;
            }

            float vw = v.getWidth() > 0 ? (float) v.getWidth() : 1f;
            float vh = v.getHeight() > 0 ? (float) v.getHeight() : 1f;
            float nx = ev.getX() / vw;
            float ny = ev.getY() / vh;
            float bannerWidthPx = Math.max(200f, vw * 0.245f);

            // Handle interactive horizontal finger-drag vs click-to-open on Top-Right BannerNode:
            // - Dragging NEVER fires native button click/press effect!
            // - Pure tapping fires crisp Endfield click effect AND jumps straight to the notification's page!
            if (action == MotionEvent.ACTION_DOWN) {
                boolean dialConsoleOpen = vulkanView.isCenterVolumeMode() || vulkanView.isCenterBrightnessMode();
                // Pixel-measured live Y700 dial bounds: nx in [0.265, 0.740], ny in [0.080, 0.735]
                boolean inDialConsole = (dialConsoleOpen && nx >= 0.265f && nx <= 0.740f && ny >= 0.080f && ny <= 0.735f);
                boolean inBanner = (!inDialConsole && nx >= 0.720f && nx <= 0.975f && ny >= 0.080f && ny <= 0.255f);
                boolean inRightList = (!inDialConsole && !inBanner && nx >= 0.710f && nx <= 0.985f && ny >= 0.255f && ny <= 0.925f);
                // Pixel-measured live Y700 player card bounds: nx in [0.100, 0.354], ny in [0.732, 0.886]
                boolean inPlayerCard = (!inDialConsole && !inBanner && !inRightList && nx >= 0.100f && nx <= 0.354f && ny >= 0.732f && ny <= 0.886f);
                if (inDialConsole) {
                    dialControlTouchActive = true;
                    bannerTouchActive = false;
                    rightTouchActive = false;
                    playerTouchActive = false;
                    tiltTouchActive = false;
                    tiltDragMoved = false;
                    float texX = mapScreenXToDialTex(nx);
                    float texY = mapScreenYToDialTex(ny);
                    if (vulkanView.isCenterVolumeMode()) {
                        vulkanView.handleVolumeDialTouch(action, texX, texY);
                    } else if (vulkanView.isCenterBrightnessMode()) {
                        vulkanView.handleBrightnessDialTouch(action, texX, texY);
                        applyWindowBrightness(vulkanView.getWindowBrightnessOverride());
                    }
                    return true;
                }
                dialControlTouchActive = false;
                if (inBanner) {
                    bannerTouchActive = true;
                    bannerDragMoved = false;
                    rightTouchActive = false;
                    playerTouchActive = false;
                    tiltTouchActive = false;
                    tiltDragMoved = false;
                    bannerDownX = ev.getX();
                    bannerDownY = ev.getY();
                    bannerLastX = ev.getX();
                    bannerLastEvTimeMs = ev.getEventTime();
                    bannerVelCardsPerSec = 0f;
                    vulkanView.onBannerDragStart();
                } else if (inRightList) {
                    rightTouchActive = true;
                    rightDragMoved = false;
                    bannerTouchActive = false;
                    playerTouchActive = false;
                    tiltTouchActive = false;
                    tiltDragMoved = false;
                    rightDownX = ev.getX();
                    rightDownY = ev.getY();
                    rightLastY = ev.getY();
                    rightLastEvTimeMs = ev.getEventTime();
                    rightVelPxPerSec = 0f;
                    // Still give instant tactile depress on tap; cancelled cleanly if user drags vertically!
                    vulkanView.dispatchTouchToNative(action, ev.getX(), ev.getY());
                } else if (inPlayerCard) {
                    playerTouchActive = true;
                    playerDragMoved = false;
                    bannerTouchActive = false;
                    rightTouchActive = false;
                    tiltTouchActive = false;
                    tiltDragMoved = false;
                    playerDownX = ev.getX();
                    playerDownY = ev.getY();
                    playerLastY = ev.getY();
                    playerLastEvTimeMs = ev.getEventTime();
                    playerVelCardsPerSec = 0f;
                    vulkanView.dispatchTouchToNative(action, ev.getX(), ev.getY());
                } else {
                    bannerTouchActive = false;
                    rightTouchActive = false;
                    playerTouchActive = false;
                    tiltTouchActive = true;
                    tiltDragMoved = false;
                    tiltDownX = ev.getX();
                    tiltDownY = ev.getY();
                    vulkanView.dispatchTouchToNative(action, ev.getX(), ev.getY());
                }
                return true;
            }

            if (dialControlTouchActive) {
                float texX = mapScreenXToDialTex(nx);
                float texY = mapScreenYToDialTex(ny);
                if (vulkanView.isCenterVolumeMode()) {
                    vulkanView.handleVolumeDialTouch(action, texX, texY);
                } else if (vulkanView.isCenterBrightnessMode()) {
                    vulkanView.handleBrightnessDialTouch(action, texX, texY);
                    applyWindowBrightness(vulkanView.getWindowBrightnessOverride());
                }
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    dialControlTouchActive = false;
                }
                return true;
            }

            if (tiltTouchActive) {
                if (action == MotionEvent.ACTION_MOVE) {
                    float dx = ev.getX() - tiltDownX;
                    float dy = ev.getY() - tiltDownY;
                    if (!tiltDragMoved && Math.hypot(dx, dy) > 12f) {
                        tiltDragMoved = true;
                        // Re-anchor origin at threshold crossing -> ZERO 12px initial snap/hitch!
                        tiltDownX = ev.getX();
                        tiltDownY = ev.getY();
                        vulkanView.dispatchTouchToNative(MotionEvent.ACTION_CANCEL, ev.getX(), ev.getY());
                        vulkanView.onTouchTiltStart();
                        return true;
                    }
                    if (tiltDragMoved) {
                        vulkanView.onTouchTiltMove((ev.getX() - tiltDownX) / vw, (ev.getY() - tiltDownY) / vh);
                        return true;
                    }
                } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    boolean wasTiltDrag = tiltDragMoved;
                    tiltTouchActive = false;
                    tiltDragMoved = false;
                    if (wasTiltDrag) {
                        vulkanView.onTouchTiltEnd();
                        return true;
                    }
                    if (action == MotionEvent.ACTION_CANCEL) {
                        vulkanView.dispatchTouchToNative(MotionEvent.ACTION_CANCEL, ev.getX(), ev.getY());
                        return true;
                    }
                }
            }

            if (playerTouchActive) {
                float playerHeightPx = Math.max(120f, vh * 0.18f);
                if (action == MotionEvent.ACTION_MOVE) {
                    float totalDy = ev.getY() - playerDownY;
                    long dtMs = Math.max(1L, ev.getEventTime() - playerLastEvTimeMs);
                    float instVel = ((ev.getY() - playerLastY) / playerHeightPx) / (dtMs / 1000f);
                    playerVelCardsPerSec = playerVelCardsPerSec * 0.45f + instVel * 0.55f;
                    playerLastY = ev.getY();
                    playerLastEvTimeMs = ev.getEventTime();

                    if (!playerDragMoved && Math.abs(totalDy) > 16f && vulkanView.getMediaDeckCount() > 1) {
                        playerDragMoved = true;
                        lastPlayerTapMs = 0L;
                        if (pendingPlayerSingleTap != null) {
                            mainHandler.removeCallbacks(pendingPlayerSingleTap);
                            pendingPlayerSingleTap = null;
                        }
                        vulkanView.dispatchTouchToNative(MotionEvent.ACTION_CANCEL, ev.getX(), ev.getY());
                        vulkanView.onPlayerDragStart();
                    }
                    if (playerDragMoved) {
                        vulkanView.onPlayerDragMove(totalDy / playerHeightPx);
                    }
                    return true;
                }
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    boolean wasMoved = playerDragMoved;
                    float vel = playerVelCardsPerSec;
                    playerTouchActive = false;
                    playerDragMoved = false;
                    if (wasMoved) {
                        vulkanView.onPlayerDragEnd(vel, action == MotionEvent.ACTION_CANCEL);
                        return true;
                    }
                    if (action == MotionEvent.ACTION_CANCEL) {
                        vulkanView.dispatchTouchToNative(MotionEvent.ACTION_CANCEL, ev.getX(), ev.getY());
                        return true;
                    }
                    // Clean tap on Player Card -> fall through to double-tap / cover / play-pause handler below!
                }
            }

            if (rightTouchActive) {
                float rightViewportPx = Math.max(240f, vh * 0.60f);
                if (action == MotionEvent.ACTION_MOVE) {
                    float totalDy = ev.getY() - rightDownY;
                    float stepDy = ev.getY() - rightLastY;
                    long dtMs = Math.max(1L, ev.getEventTime() - rightLastEvTimeMs);
                    float instVel = stepDy / (dtMs / 1000f);
                    rightVelPxPerSec = rightVelPxPerSec * 0.45f + instVel * 0.55f;
                    rightLastY = ev.getY();
                    rightLastEvTimeMs = ev.getEventTime();

                    if (!rightDragMoved && Math.abs(totalDy) > 14f) {
                        rightDragMoved = true;
                        // Cancel button press spring cleanly as finger switches to curved-arc scrolling!
                        vulkanView.dispatchTouchToNative(MotionEvent.ACTION_CANCEL, ev.getX(), ev.getY());
                        vulkanView.dispatchRightListScroll(0, totalDy / rightViewportPx, 0f);
                    } else if (rightDragMoved) {
                        vulkanView.dispatchRightListScroll(1, stepDy / rightViewportPx, 0f);
                    }
                    return true;
                }
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    boolean wasMoved = rightDragMoved;
                    float vel = rightVelPxPerSec;
                    float tapX = ev.getX();
                    float tapY = ev.getY();
                    rightTouchActive = false;
                    rightDragMoved = false;
                    if (wasMoved) {
                        float flingVelVpPerSec = (action == MotionEvent.ACTION_UP && Math.abs(vel) > 120f)
                                ? Math.max(-4.5f, Math.min(4.5f, vel / rightViewportPx))
                                : 0f;
                        vulkanView.dispatchRightListScroll(action == MotionEvent.ACTION_CANCEL ? 3 : 2, 0f, flingVelVpPerSec);
                    } else if (action == MotionEvent.ACTION_UP) {
                        String rHit = vulkanView.dispatchTouchToNative(MotionEvent.ACTION_UP, tapX, tapY);
                        int rbtnIdx = HudRightButtonsController.resolveButtonIndex(rHit);
                        if (rbtnIdx >= 0) {
                            handleRightButtonTap(rbtnIdx);
                        }
                    } else {
                        vulkanView.dispatchTouchToNative(MotionEvent.ACTION_CANCEL, tapX, tapY);
                    }
                    return true;
                }
            }

            if (bannerTouchActive) {
                if (action == MotionEvent.ACTION_MOVE) {
                    float dx = ev.getX() - bannerDownX;
                    if (!bannerDragMoved && Math.abs(dx) > 12f) {
                        bannerDragMoved = true;
                    }
                    long dtMs = Math.max(1L, ev.getEventTime() - bannerLastEvTimeMs);
                    float instVel = ((ev.getX() - bannerLastX) / bannerWidthPx) / (dtMs / 1000f);
                    bannerVelCardsPerSec = bannerVelCardsPerSec * 0.45f + instVel * 0.55f;
                    bannerLastX = ev.getX();
                    bannerLastEvTimeMs = ev.getEventTime();
                    if (bannerDragMoved) {
                        vulkanView.onBannerDragMove(dx / bannerWidthPx);
                    }
                    return true;
                }
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    boolean wasMoved = bannerDragMoved;
                    float vel = bannerVelCardsPerSec;
                    float tapX = bannerDownX;
                    float tapY = bannerDownY;
                    bannerTouchActive = false;
                    bannerDragMoved = false;
                    if (!wasMoved && action == MotionEvent.ACTION_UP) {
                        // Cancel silent drag session without shifting card
                        vulkanView.onBannerDragEnd(0f, true);
                        // Keep crisp Endfield click press/glow effect on tap!
                        vulkanView.dispatchTouchToNative(MotionEvent.ACTION_DOWN, tapX, tapY);
                        mainHandler.postDelayed(() -> {
                            if (vulkanView != null) {
                                vulkanView.dispatchTouchToNative(MotionEvent.ACTION_UP, tapX, tapY);
                            }
                        }, 55L);
                        // Jump directly to the notification's target page!
                        HudNotificationListener.NoticeItem current = vulkanView.getCurrentBannerNotice();
                        if (current != null) {
                            openNotificationAndUnlock(current);
                        } else if (!HudNotificationListener.isNotificationAccessEnabled(this)) {
                            openNotificationSettingsAndUnlock();
                        } else {
                            vulkanView.slideBannerBy(1);
                        }
                    } else {
                        // Pure horizontal slide/drag: ZERO click effect, smooth snap or spring-back!
                        vulkanView.onBannerDragEnd(vel, action == MotionEvent.ACTION_CANCEL);
                    }
                    return true;
                }
            }

            // Forward non-banner touch events into native EndfieldHUD 3D raycast + Animator/ColorTint/Spring engine!
            String hitPath = vulkanView.dispatchTouchToNative(action, ev.getX(), ev.getY());
            if (action == MotionEvent.ACTION_UP) {
                // 1) Bottom-Left Red Power Button (QuitBtn) -> Instant Screen Off (息屏, never unlocks!)
                //    Pixel-measured bounds: nx in [0.040, 0.096], ny in [0.745, 0.845] (zero overlap with Player Card!)
                if ((hitPath != null && hitPath.contains("QuitBtn"))
                        || (nx >= 0.040f && nx <= 0.096f && ny >= 0.745f && ny <= 0.845f)) {
                    triggerScreenOff();
                    return true;
                }
                // 1.5) Left 4-Tile Column Slot #1 (CharInfoBtn) -> Primary HUD Unlock (解锁)
                if ((hitPath != null && hitPath.contains("CharInfoBtn"))
                        || (nx >= 0.080f && nx <= 0.255f && ny >= 0.180f && ny <= 0.314f)) {
                    triggerNativeUnlock();
                    return true;
                }
                // 1.55) Left 4-Tile Column Slot #2 (ActivityBtn) -> In-Dial 5-Bus Multi-Channel Volume Mixer (音量)
                if ((hitPath != null && hitPath.contains("ActivityBtn"))
                        || (nx >= 0.045f && nx <= 0.205f && ny >= 0.315f && ny <= 0.460f)) {
                    vulkanView.toggleCenterVolumeMode();
                    return true;
                }
                // 1.58) Left 4-Tile Column Slot #3 (GachaBtn) -> In-Dial 240° Rotary Brightness Console (亮度)
                if ((hitPath != null && hitPath.contains("GachaBtn"))
                        || (nx >= 0.040f && nx <= 0.195f && ny >= 0.462f && ny <= 0.593f)) {
                    vulkanView.toggleCenterBrightnessMode();
                    return true;
                }
                // 1.6) Left 4-Tile Column Slot #4 (PurchaseBtn, bottom curved tile) -> Instant Lockscreen Flashlight Toggle (手电筒)
                if ((hitPath != null && hitPath.contains("PurchaseBtn"))
                        || (nx >= 0.055f && nx <= 0.215f && ny >= 0.595f && ny <= 0.715f)) {
                    HudRightButtonsController ctrl = vulkanView.getRightButtonsController();
                    if (ctrl != null) {
                        ctrl.toggleTorch();
                        vulkanView.boostFrameRate(500L);
                    }
                    return true;
                }
                // 2) Bottom-Left Multi-Source Music Player (pixel-measured exact Y700 bounds: nx 0.100..0.354, ny 0.732..0.886):
                //    - Transport buttons ⏮ / ▶❚❚ / ⏭ fire INSTANTLY (0ms delay, never hijacked by double-tap lyrics!)
                //    - Double-tap on Album Cover or Title/Artist body -> toggle In-Dial Lyrics + 360° Audio Wave
                //    - Single-tap on Album Cover -> Play / Pause
                if ((hitPath != null && hitPath.contains("PlayInfo"))
                        || (nx >= 0.100f && nx <= 0.354f && ny >= 0.732f && ny <= 0.886f)) {
                    final String activeMediaPkg = vulkanView.getDisplayedMediaPackage();
                    final boolean inTransportRow = (ny >= 0.816f && ny <= 0.886f);
                    final boolean hitPrevBtn = inTransportRow && (nx >= 0.188f && nx < 0.238f);
                    final boolean hitPlayBtn = inTransportRow && (nx >= 0.238f && nx <= 0.276f);
                    final boolean hitNextBtn = inTransportRow && (nx > 0.276f && nx <= 0.328f);

                    // Instant zero-latency transport actions (supports rapid multi-tap song skipping!)
                    if (hitPrevBtn) {
                        lastPlayerTapMs = 0L;
                        if (pendingPlayerSingleTap != null) {
                            mainHandler.removeCallbacks(pendingPlayerSingleTap);
                            pendingPlayerSingleTap = null;
                        }
                        vulkanView.flashMediaControl(1);
                        HudNotificationListener.skipPrevious(activeMediaPkg);
                        return true;
                    }
                    if (hitPlayBtn) {
                        lastPlayerTapMs = 0L;
                        if (pendingPlayerSingleTap != null) {
                            mainHandler.removeCallbacks(pendingPlayerSingleTap);
                            pendingPlayerSingleTap = null;
                        }
                        vulkanView.flashMediaControl(2);
                        HudNotificationListener.togglePlayPause(this, activeMediaPkg);
                        return true;
                    }
                    if (hitNextBtn) {
                        lastPlayerTapMs = 0L;
                        if (pendingPlayerSingleTap != null) {
                            mainHandler.removeCallbacks(pendingPlayerSingleTap);
                            pendingPlayerSingleTap = null;
                        }
                        vulkanView.flashMediaControl(3);
                        HudNotificationListener.skipNext(activeMediaPkg);
                        return true;
                    }

                    // Album Cover & Song Title/Artist body: double-tap toggles Lyrics, single-tap on Cover plays/pauses
                    long nowTap = SystemClock.elapsedRealtime();
                    if (nowTap - lastPlayerTapMs <= 320L) {
                        lastPlayerTapMs = 0L;
                        if (pendingPlayerSingleTap != null) {
                            mainHandler.removeCallbacks(pendingPlayerSingleTap);
                            pendingPlayerSingleTap = null;
                        }
                        vulkanView.toggleCenterLyricsMode();
                        return true;
                    }
                    lastPlayerTapMs = nowTap;
                    if (pendingPlayerSingleTap != null) {
                        mainHandler.removeCallbacks(pendingPlayerSingleTap);
                        pendingPlayerSingleTap = null;
                    }

                    final boolean hitCover = (nx >= 0.104f && nx <= 0.182f && ny >= 0.742f && ny <= 0.872f);
                    if (hitCover) {
                        pendingPlayerSingleTap = () -> {
                            pendingPlayerSingleTap = null;
                            if (vulkanView != null) {
                                vulkanView.flashMediaControl(2);
                                HudNotificationListener.togglePlayPause(this, activeMediaPkg);
                            }
                        };
                        mainHandler.postDelayed(pendingPlayerSingleTap, 210L);
                    }
                    return true;
                }
                // 3) Tap active Center Lower Incoming-Message Toast -> Jump straight to that incoming notification!
                if (nx >= 0.30f && nx <= 0.70f && ny >= 0.675f && ny <= 0.805f) {
                    HudNotificationListener.NoticeItem incoming = vulkanView.getActiveCenterToastNotice();
                    if (incoming != null) {
                        openNotificationAndUnlock(incoming);
                        return true;
                    }
                }
                // 3.5) 10 Right-Side Endfield Industrial Keycaps (WLAN / 蓝牙 / 自动旋转 / 静音 / 网易云 / 课表 / 相机 / BILIBILI / 设置 / VPN)
                int rbtnIdx = HudRightButtonsController.resolveButtonIndex(hitPath);
                if (rbtnIdx >= 0) {
                    handleRightButtonTap(rbtnIdx);
                    return true;
                }
                // 3.55) Restored Top-Arc Native Endfield Modules:
                //       - TopLeftBtn4 (gear) -> Toggle In-Dial HUD Settings Panel!
                //       - TopLeftBtn1 (mail) -> Next notice / open latest notice
                //       - TopLeftBtn3 (alert) -> Toggle In-Dial Schedule
                //       - TopLeftBtn2 (Weather & Temp) -> Refresh live weather immediately
                //       - MoneyCellRoot (Battery capsule) -> Toggle Full-Dial Power Wheel
                if ((hitPath != null && hitPath.contains("TopLeftBtn4"))
                        || (nx >= 0.175f && nx <= 0.222f && ny >= 0.060f && ny <= 0.112f)) {
                    vulkanView.toggleCenterSettingsMode();
                    return true;
                }
                if ((hitPath != null && hitPath.contains("TopLeftBtn1"))
                        || (nx >= 0.223f && nx <= 0.268f && ny >= 0.060f && ny <= 0.112f)) {
                    HudNotificationListener.NoticeItem current = vulkanView.getCurrentBannerNotice();
                    if (current != null) {
                        openNotificationAndUnlock(current);
                    } else {
                        vulkanView.slideBannerBy(1);
                    }
                    return true;
                }
                if ((hitPath != null && hitPath.contains("TopLeftBtn3"))
                        || (nx >= 0.269f && nx <= 0.320f && ny >= 0.060f && ny <= 0.112f)) {
                    vulkanView.toggleCenterScheduleMode();
                    return true;
                }
                if ((hitPath != null && (hitPath.contains("Top_RightNode") || hitPath.contains("TopLeftBtn2")))
                        || (nx >= 0.36f && nx <= 0.64f && ny >= 0.020f && ny <= 0.105f)) {
                    vulkanView.refreshWeatherNow();
                    android.content.Intent weatherIntent = HudWeatherService.buildNativeWeatherAppIntent(this);
                    if (weatherIntent != null) {
                        launchIntentAndUnlock(weatherIntent);
                    }
                    return true;
                }
                if ((hitPath != null && hitPath.contains("MoneyCellRoot"))
                        || (nx >= 0.175f && nx <= 0.335f && ny >= 0.112f && ny <= 0.178f)) {
                    vulkanView.toggleCenterPowerMode();
                    return true;
                }
                // 3.58) Interactive In-Dial HUD Settings panel (pixel-measured live Y700 dial bounds!)
                if (vulkanView.isCenterSettingsMode()
                        && nx >= 0.275f && nx <= 0.730f && ny >= 0.085f && ny <= 0.725f) {
                    float texX = mapScreenXToDialTex(nx);
                    float texY = mapScreenYToDialTex(ny);
                    int actionRes = vulkanView.handleSettingsDialTap(texX, texY);
                    if (actionRes == 1) {
                        return true;
                    } else if (actionRes == 2) {
                        launchIntentAndUnlock(HudRightButtonsController.buildActionIntent(this, HudRightButtonsController.BTN_SETTINGS));
                        return true;
                    } else if (actionRes == 3) {
                        openNotificationSettingsAndUnlock();
                        return true;
                    }
                }
                // 3.59) Tap bottom return hint inside In-Dial Lyrics mode -> return to clock
                if (vulkanView.isCenterLyricsMode()
                        && nx >= 0.39f && nx <= 0.61f && ny >= 0.56f && ny <= 0.68f) {
                    vulkanView.toggleCenterLyricsMode();
                    return true;
                }
                // 3.6) Interactive Mon-Fri day tabs inside Watch dial when In-Dial Schedule view is active
                if (vulkanView.isCenterScheduleMode()
                        && nx >= 0.315f && nx <= 0.685f && ny >= 0.350f && ny <= 0.440f) {
                    float rel = (nx - 0.326f) / (0.674f - 0.326f);
                    int dayIdx = Math.max(1, Math.min(5, (int) Math.floor(rel * 5f) + 1));
                    vulkanView.setScheduleViewDay(dayIdx);
                    return true;
                }
                // 4) Double-tap anywhere outside interactive Watch buttons -> Instant unlock
                if (hitPath == null || hitPath.isEmpty()) {
                    long now = SystemClock.elapsedRealtime();
                    if (now - lastTapMs < 350L) {
                        triggerNativeUnlock();
                        return true;
                    }
                    lastTapMs = now;
                }
            }
            return true;
        });
        rootContainer.addView(vulkanView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));
    }

    // Pixel-measured exact screen (nx, ny) -> central dial texture (0..1024 x 0..980) projection on Y700
    // Includes 3D perspective keystone compensation (+0.062*t*(1-t) -> <2px error across all mixer rows!)
    private static float mapScreenXToDialTex(float nx) {
        return ((nx - 0.2578f) / 0.4906f) * 1024f;
    }

    private static float mapScreenYToDialTex(float ny) {
        float t = (ny - 0.0592f) / 0.6913f;
        float tClamped = Math.max(0f, Math.min(1f, t));
        float tPersp = t + 0.062f * tClamped * (1f - tClamped);
        return tPersp * 980f;
    }

    private void applyWindowBrightness(float brightnessOverride) {
        try {
            android.view.Window w = getWindow();
            if (w == null) return;
            WindowManager.LayoutParams lp = w.getAttributes();
            float target = (brightnessOverride < 0f)
                    ? WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                    : Math.max(0.03f, Math.min(1.0f, brightnessOverride));
            if (Math.abs(lp.screenBrightness - target) > 0.002f) {
                lp.screenBrightness = target;
                w.setAttributes(lp);
            }
        } catch (Throwable ignored) {}
    }

    private void triggerNativeUnlock() {
        if (unlocking) return;
        if (vulkanView == null || vulkanView.isUnlockVoiceEnabled()) {
            boolean lowBat = HudAudioEngine.isLowBattery(this);
            HudAudioEngine.playUnlock(0, lowBat);
        }
        handleUnlock(60);
    }

    private void triggerVpnToggleSeamless(HudRightButtonsController ctrl) {
        if (vpnToggleInProgress || vulkanView == null) return;
        vpnToggleInProgress = true;

        final KeyguardManager km = getSystemService(KeyguardManager.class);
        final boolean kgLocked = km != null && km.isKeyguardLocked();
        final boolean kgSecure = km != null && km.isKeyguardSecure();

        // Dispatch org.ikuuu.vpn/.TempActivity with zero transition animation and immediately re-focus HUD
        final Runnable fireTempAndReturn = () -> {
            try {
                boolean wasOn = ctrl.isVpnActive();
                android.content.Intent vpnIntent = new android.content.Intent(
                        wasOn ? "org.ikuuu.vpn.action.STOP" : "org.ikuuu.vpn.action.START");
                vpnIntent.setClassName("org.ikuuu.vpn", "org.ikuuu.vpn.TempActivity");
                vpnIntent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                        | android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION
                        | android.content.Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
                android.os.Bundle opts = android.app.ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle();
                startActivity(vpnIntent, opts);
                Log.i(TAG, "VPN_SEAMLESS_DISPATCH action=" + vpnIntent.getAction());
            } catch (Throwable t) {
                Log.w(TAG, "VPN_SEAMLESS_FALLBACK: " + t.getMessage());
                ctrl.toggleVpnDirect();
            }

            // Immediately bring HudLockActivity back to front (no animation) so TempActivity never disrupts HUD
            mainHandler.postDelayed(() -> {
                if (!isFinishing()) {
                    try {
                        android.content.Intent back = new android.content.Intent(this, HudLockActivity.class);
                        back.addFlags(android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                                | android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
                                | android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION);
                        startActivity(back, android.app.ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle());
                    } catch (Throwable ignored) {}
                }
            }, 120L);

            // Lift the freeze-frame curtain after HUD has cleanly resumed underneath
            mainHandler.postDelayed(this::removeVpnCurtainOverlay, 360L);

            // Rapidly poll VPN state so tile LED reflects live tunnel state immediately
            long[] delays = {250L, 550L, 950L, 1500L};
            for (long d : delays) {
                mainHandler.postDelayed(() -> {
                    if (vulkanView != null) vulkanView.getRightButtonsController().forceRefresh();
                }, d);
            }
        };

        // If device has a secure PIN/biometric lockscreen, let user authenticate cleanly without covering PIN UI
        if (kgLocked && kgSecure) {
            km.requestDismissKeyguard(this, new KeyguardManager.KeyguardDismissCallback() {
                @Override
                public void onDismissSucceeded() {
                    fireTempAndReturn.run();
                }
                @Override
                public void onDismissCancelled() {
                    vpnToggleInProgress = false;
                }
                @Override
                public void onDismissError() {
                    vpnToggleInProgress = false;
                }
            });
            return;
        }

        // Non-secure swipe lockscreen or already unlocked:
        // Capture a 4ms PixelCopy freeze-frame curtain so dismissing swipe-keyguard & running TempActivity has ZERO flash!
        Runnable proceedWithKeyguardAndVpn = () -> {
            // Hard safety timeout so overlay can never linger
            mainHandler.postDelayed(this::removeVpnCurtainOverlay, 800L);
            if (kgLocked && km != null) {
                km.requestDismissKeyguard(this, new KeyguardManager.KeyguardDismissCallback() {
                    @Override
                    public void onDismissSucceeded() {
                        fireTempAndReturn.run();
                    }
                    @Override
                    public void onDismissCancelled() {
                        removeVpnCurtainOverlay();
                    }
                    @Override
                    public void onDismissError() {
                        fireTempAndReturn.run();
                    }
                });
            } else {
                fireTempAndReturn.run();
            }
        };

        if (android.provider.Settings.canDrawOverlays(this)
                && vulkanView != null
                && vulkanView.getWidth() > 0
                && vulkanView.getHeight() > 0) {
            try {
                final int sw = vulkanView.getWidth();
                final int sh = vulkanView.getHeight();
                final android.graphics.Bitmap snap = android.graphics.Bitmap.createBitmap(
                        sw, sh, android.graphics.Bitmap.Config.ARGB_8888);
                android.view.PixelCopy.request(vulkanView, snap, copyResult -> {
                    if (copyResult == android.view.PixelCopy.SUCCESS && !isFinishing()) {
                        showVpnCurtainOverlay(snap);
                    } else {
                        snap.recycle();
                    }
                    proceedWithKeyguardAndVpn.run();
                }, mainHandler);
                return;
            } catch (Throwable t) {
                Log.w(TAG, "VPN_PIXELCOPY_SKIP: " + t.getMessage());
            }
        }
        proceedWithKeyguardAndVpn.run();
    }

    private void showVpnCurtainOverlay(android.graphics.Bitmap snap) {
        removeVpnCurtainOverlay();
        try {
            WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
            if (wm == null) {
                snap.recycle();
                return;
            }
            android.widget.ImageView iv = new android.widget.ImageView(getApplicationContext());
            iv.setScaleType(android.widget.ImageView.ScaleType.FIT_XY);
            iv.setImageBitmap(snap);
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    android.graphics.PixelFormat.OPAQUE);
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            lp.screenOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE;
            lp.windowAnimations = 0;
            wm.addView(iv, lp);
            vpnCurtainView = iv;
            vpnCurtainBmp = snap;
        } catch (Throwable t) {
            snap.recycle();
            Log.w(TAG, "VPN_CURTAIN_ADD_ERR: " + t.getMessage());
        }
    }

    private void removeVpnCurtainOverlay() {
        vpnToggleInProgress = false;
        if (vpnCurtainView != null) {
            try {
                WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
                if (wm != null) wm.removeViewImmediate(vpnCurtainView);
            } catch (Throwable ignored) {}
            vpnCurtainView = null;
        }
        if (vpnCurtainBmp != null) {
            try { vpnCurtainBmp.recycle(); } catch (Throwable ignored) {}
            vpnCurtainBmp = null;
        }
    }

    private void triggerScreenOff() {
        // Brief 65ms delay so the red power keycap tactile press spring is visibly felt before sleep
        mainHandler.postDelayed(() -> {
            if (!HudScreenOffHelper.lockScreenNow(this)) {
                android.widget.Toast.makeText(
                        this,
                        "请先在「Y700 HUD PoC 控制台」或系统无障碍中开启「Y700 HUD 息屏服务」",
                        android.widget.Toast.LENGTH_SHORT
                ).show();
            }
        }, 65L);
    }

    private void handleRightButtonTap(int idx) {
        if (vulkanView == null) return;
        HudRightButtonsController ctrl = vulkanView.getRightButtonsController();
        Log.i(TAG, "RIGHT_BTN_TAP idx=" + idx + " label=" + HudRightButtonsController.getLabel(idx));

        if (idx == HudRightButtonsController.BTN_AUTOROTATE) {
            Boolean next = ctrl.toggleAutoRotate();
            if (next == null) {
                android.content.Intent i = new android.content.Intent(
                        android.provider.Settings.ACTION_MANAGE_WRITE_SETTINGS,
                        android.net.Uri.parse("package:" + getPackageName()));
                i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                launchIntentAndUnlock(i);
            }
            return;
        }
        if (idx == HudRightButtonsController.BTN_MUTE) {
            ctrl.toggleMute();
            return;
        }
        if (idx == HudRightButtonsController.BTN_SCHEDULE) {
            vulkanView.toggleCenterScheduleMode();
            return;
        }
        if (idx == HudRightButtonsController.BTN_VPN) {
            triggerVpnToggleSeamless(ctrl);
            return;
        }

        android.content.Intent intent = HudRightButtonsController.buildActionIntent(this, idx);
        if (intent != null) {
            launchIntentAndUnlock(intent);
        }
    }

    private void launchIntentAndUnlock(android.content.Intent intent) {
        if (unlocking || intent == null) return;
        unlocking = true;
        if (vulkanView == null || vulkanView.isUnlockVoiceEnabled()) {
            HudAudioEngine.playUnlock(0);
        }
        mainHandler.postDelayed(() -> {
            KeyguardManager km = getSystemService(KeyguardManager.class);
            if (km != null && km.isKeyguardLocked()) {
                km.requestDismissKeyguard(this, new KeyguardManager.KeyguardDismissCallback() {
                    @Override
                    public void onDismissSucceeded() {
                        try { startActivity(intent); } catch (Exception e) { Log.w(TAG, "LAUNCH_ERR", e); }
                        finishImmediately();
                    }
                    @Override
                    public void onDismissCancelled() {
                        unlocking = false;
                    }
                    @Override
                    public void onDismissError() {
                        try { startActivity(intent); } catch (Exception e) { Log.w(TAG, "LAUNCH_ERR", e); }
                        finishImmediately();
                    }
                });
            } else {
                try { startActivity(intent); } catch (Exception e) { Log.w(TAG, "LAUNCH_ERR", e); }
                finishImmediately();
            }
        }, 120L);
    }

    private void openNotificationAndUnlock(HudNotificationListener.NoticeItem item) {
        if (unlocking) return;
        unlocking = true;
        HudAudioEngine.playUnlock(0);
        // Brief 120ms window so the user clearly sees the Endfield banner click press/glow effect before jumping!
        mainHandler.postDelayed(() -> {
            KeyguardManager km = getSystemService(KeyguardManager.class);
            if (km != null && km.isKeyguardLocked()) {
                km.requestDismissKeyguard(this, new KeyguardManager.KeyguardDismissCallback() {
                    @Override
                    public void onDismissSucceeded() {
                        HudNotificationListener.openNotice(HudLockActivity.this, item);
                        finishImmediately();
                    }
                    @Override
                    public void onDismissCancelled() {
                        unlocking = false;
                    }
                    @Override
                    public void onDismissError() {
                        HudNotificationListener.openNotice(HudLockActivity.this, item);
                        finishImmediately();
                    }
                });
            } else {
                HudNotificationListener.openNotice(this, item);
                finishImmediately();
            }
        }, 120L);
    }

    private void openNotificationSettingsAndUnlock() {
        if (unlocking) return;
        unlocking = true;
        HudAudioEngine.playUnlock(0);
        mainHandler.postDelayed(() -> {
            try {
                android.content.Intent i = new android.content.Intent(
                        android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS);
                i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
            } catch (Exception ignored) {}
            finishImmediately();
        }, 120L);
    }

    private int applyMaxRefreshRate(Window window) {
        try {
            Display display = getDisplay();
            if (display == null) return 0;
            Display.Mode best = null;
            for (Display.Mode m : display.getSupportedModes()) {
                if (best == null || m.getRefreshRate() > best.getRefreshRate()) {
                    best = m;
                }
            }
            if (best != null) {
                WindowManager.LayoutParams lp = window.getAttributes();
                lp.preferredDisplayModeId = best.getModeId();
                lp.preferredRefreshRate = best.getRefreshRate();
                lp.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                window.setAttributes(lp);
                return Math.round(best.getRefreshRate());
            }
        } catch (Exception e) {
            Log.w(TAG, "REFRESH_RATE_HINT_ERR", e);
        }
        return 0;
    }

    private void hideSystemBars() {
        WindowInsetsController controller = getWindow().getInsetsController();
        if (controller != null) {
            controller.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
            controller.setSystemBarsBehavior(
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (getRequestedOrientation() != ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        }
        hideSystemBars();
        // Suppress system floating heads-up popups while HUD lockscreen is active; messages appear inside our HUD banner!
        HudNotificationListener.setLockscreenPopupSuppression(this, true);
        if (vulkanView != null) {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            boolean interactive = pm != null && pm.isInteractive();
            if (interactive) {
                vulkanView.resetGyroBaseline();
            }
            vulkanView.setRenderingActive(interactive);
        } else {
            HudWebViewHost.get(this).pushTelemetrySnapshot();
        }
    }

    @Override
    protected void onPause() {
        // Immediately restore normal system notification popups the moment lockscreen leaves foreground!
        HudNotificationListener.setLockscreenPopupSuppression(this, false);
        if (vulkanView != null) {
            vulkanView.setRenderingActive(false);
        }
        super.onPause();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemBars();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (getRequestedOrientation() != ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        }
        hideSystemBars();
        if (vulkanView != null) {
            vulkanView.resetGyroBaseline();
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (vulkanView != null) {
                if (vulkanView.isCenterLyricsMode()) {
                    vulkanView.toggleCenterLyricsMode();
                } else if (vulkanView.isCenterSettingsMode()) {
                    vulkanView.toggleCenterSettingsMode();
                } else if (vulkanView.isCenterScheduleMode()) {
                    vulkanView.toggleCenterScheduleMode();
                } else if (vulkanView.isCenterPowerMode()) {
                    vulkanView.toggleCenterPowerMode();
                }
            }
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    private void handleUnlock(int exitDelayMs) {
        if (unlocking) return;
        unlocking = true;
        if (exitDelayMs > 0) {
            mainHandler.postDelayed(this::finishImmediately, exitDelayMs);
        } else {
            finishImmediately();
        }
    }

    private void finishImmediately() {
        long t0 = SystemClock.elapsedRealtime();
        HudNotificationListener.setLockscreenPopupSuppression(this, false);
        KeyguardManager km = getSystemService(KeyguardManager.class);
        if (km != null && km.isKeyguardLocked() && !km.isKeyguardSecure()) {
            km.requestDismissKeyguard(this, null);
        }
        finish();
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0);
        Log.i(TAG, "LOCK_ACTIVITY_FINISHED ts=" + t0);
    }

    @Override
    protected void onDestroy() {
        removeVpnCurtainOverlay();
        if (vulkanView != null) {
            vulkanView.setRenderingActive(false);
            vulkanView = null;
        }
        if (rootContainer != null) {
            HudWebViewHost.get(this).detachFrom(rootContainer);
        }
        if (currentRef.get() == this) {
            currentRef.clear();
        }
        super.onDestroy();
    }
}
