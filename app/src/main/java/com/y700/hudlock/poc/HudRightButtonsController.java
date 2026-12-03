package com.y700.hudlock.poc;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.Log;

import java.nio.ByteBuffer;

/**
 * Manages the 10 right-side Endfield Watch industrial keycaps:
 *   0: WLAN       | 1: 蓝牙
 *   2: 自动旋转    | 3: 静音
 *   4: 网易云     | 5: 课表
 *   6: 相机       | 7: BILIBILI
 *   8: 设置       | 9: VPN
 *
 * Uses crisp online-sourced VectorDrawables (RemixIcon / Material Symbols / Simple Icons)
 * rendered onto 256x256 2x HiDPI Vulkan textures with live system-state indicators.
 */
public final class HudRightButtonsController {
    private static final String TAG = "Y700_HUD_RBTN";
    public static final int COUNT = 14;

    public static final int BTN_WLAN = 0;
    public static final int BTN_BLUETOOTH = 1;
    public static final int BTN_AUTOROTATE = 2;
    public static final int BTN_MUTE = 3;
    public static final int BTN_NETEASE = 4;
    public static final int BTN_SCHEDULE = 5;
    public static final int BTN_CAMERA = 6;
    public static final int BTN_BILIBILI = 7;
    public static final int BTN_SETTINGS = 8;
    public static final int BTN_VPN = 9;
    public static final int BTN_WECHAT = 10;
    public static final int BTN_QQ = 11;
    public static final int BTN_GALLERY = 12;
    public static final int BTN_CALCULATOR = 13;

    private static final String[] LABELS = {
            "WLAN", "蓝牙",
            "自动旋转", "静音",
            "网易云", "课表",
            "相机", "BILIBILI",
            "设置", "VPN",
            "微信", "QQ",
            "相册", "计算器"
    };

    private static final String[] HIT_TOKENS = {
            "AdventureBookBtnShadow", // 0: WLAN
            "BattlePassShadow",       // 1: 蓝牙
            "DomainBtnShadow",        // 2: 自动旋转
            "FriendBtn1Shadow",       // 3: 静音
            "EquipBtnShadow",         // 4: 网易云
            "CharfomationBtnNode",    // 5: 课表
            "WikiBtnShadow",          // 6: 相机
            "ValuablesBtnShadow",     // 7: BILIBILI
            "StarShopBtnShadow",      // 8: 设置
            "NarrateBtnShadow",       // 9: VPN
            "BackPackBtnShadow",      // 10: 微信
            "AchievementBtn2Shadow",  // 11: QQ
            "GemEnhanceBtnShadow",    // 12: 相册
            "MissionBtnShadow"        // 13: 计算器
    };

    private final Context appCtx;
    private final Bitmap bmp = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888);
    private final Canvas canvas = new Canvas(bmp);
    private final ByteBuffer pixelBuf = ByteBuffer.allocate(256 * 256 * 4);
    private final byte[] flipBuf = new byte[256 * 256 * 4];

    private final int[] lastStateSig = new int[COUNT];
    private long lastPollMs = 0L;
    private volatile boolean scheduleViewActive = false;
    private volatile boolean volumeViewActive = false;
    private volatile boolean brightnessViewActive = false;
    private int lastUploadedVolState = -1;
    private int lastUploadedBriState = -1;

    // Left Column Slot #4 (PurchaseBtn, bottom curved tile): Hardware Flashlight / Torch state
    private CameraManager cameraManager;
    private String torchCameraId = null;
    private CameraManager.TorchCallback torchCallback;
    private volatile boolean torchOn = false;
    private int lastUploadedTorchState = -1;

    public HudRightButtonsController(Context ctx) {
        this.appCtx = ctx.getApplicationContext();
        for (int i = 0; i < COUNT; i++) lastStateSig[i] = Integer.MIN_VALUE;
        initTorchManager();
    }

    private void initTorchManager() {
        try {
            cameraManager = (CameraManager) appCtx.getSystemService(Context.CAMERA_SERVICE);
            if (cameraManager == null) return;
            String fallbackId = null;
            for (String cid : cameraManager.getCameraIdList()) {
                CameraCharacteristics cc = cameraManager.getCameraCharacteristics(cid);
                Boolean hasFlash = cc.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                if (hasFlash != null && hasFlash) {
                    Integer facing = cc.get(CameraCharacteristics.LENS_FACING);
                    if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) {
                        torchCameraId = cid;
                        break;
                    }
                    if (fallbackId == null) fallbackId = cid;
                }
            }
            if (torchCameraId == null) torchCameraId = fallbackId;
            if (torchCameraId != null) {
                final String targetId = torchCameraId;
                torchCallback = new CameraManager.TorchCallback() {
                    @Override
                    public void onTorchModeChanged(String cameraId, boolean enabled) {
                        if (targetId.equals(cameraId)) {
                            torchOn = enabled;
                        }
                    }

                    @Override
                    public void onTorchModeUnavailable(String cameraId) {
                        if (targetId.equals(cameraId)) {
                            torchOn = false;
                        }
                    }
                };
                cameraManager.registerTorchCallback(torchCallback, null);
                Log.i(TAG, "TORCH_INIT cameraId=" + torchCameraId);
            }
        } catch (Throwable t) {
            Log.w(TAG, "TORCH_INIT_ERR: " + t.getMessage());
        }
    }

    public boolean isTorchEnabled() {
        return torchOn;
    }

    public boolean toggleTorch() {
        if (cameraManager == null || torchCameraId == null) {
            initTorchManager();
        }
        if (cameraManager == null || torchCameraId == null) {
            Log.w(TAG, "TOGGLE_TORCH_NO_FLASH_CAMERA");
            return false;
        }
        boolean next = !torchOn;
        try {
            cameraManager.setTorchMode(torchCameraId, next);
            torchOn = next;
            uploadLeftTorchButton(torchOn);
            lastUploadedTorchState = torchOn ? 1 : 0;
            Log.i(TAG, "TOGGLE_TORCH cameraId=" + torchCameraId + " enabled=" + next);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "TOGGLE_TORCH_ERR: " + t.getMessage());
            return false;
        }
    }

    public void release() {
        try {
            if (cameraManager != null && torchCallback != null) {
                cameraManager.unregisterTorchCallback(torchCallback);
            }
        } catch (Throwable ignored) {}
        torchCallback = null;
    }

    public void setScheduleViewActive(boolean active) {
        if (this.scheduleViewActive != active) {
            this.scheduleViewActive = active;
            forceRefresh();
        }
    }

    public void setVolumeViewActive(boolean active) {
        if (this.volumeViewActive != active) {
            this.volumeViewActive = active;
            lastUploadedVolState = -1;
            uploadLeftVolumeButton(active);
        }
    }

    public void setBrightnessViewActive(boolean active) {
        if (this.brightnessViewActive != active) {
            this.brightnessViewActive = active;
            lastUploadedBriState = -1;
            uploadLeftBrightnessButton(active);
        }
    }

    public boolean isScheduleViewActive() {
        return scheduleViewActive;
    }

    public static int resolveButtonIndex(String hitPath) {
        if (hitPath == null || hitPath.isEmpty()) return -1;
        if (!hitPath.contains("RightBotton")) return -1;
        for (int i = 0; i < COUNT; i++) {
            if (hitPath.contains(HIT_TOKENS[i])) return i;
        }
        return -1;
    }

    public static String getLabel(int index) {
        if (index < 0 || index >= COUNT) return "";
        return LABELS[index];
    }

    public void uploadAllInitial() {
        for (int i = 0; i < COUNT; i++) lastStateSig[i] = Integer.MIN_VALUE;
        lastUploadedVolState = -1;
        lastUploadedBriState = -1;
        lastUploadedTorchState = -1;
        lastPollMs = 0L;
        pollAndUpload(System.currentTimeMillis(), true);
        uploadLeftUnlockButton();
        uploadLeftVolumeButton(volumeViewActive);
        uploadLeftBrightnessButton(brightnessViewActive);
        uploadLeftTorchButton(torchOn);
        lastUploadedVolState = computeLeftVolumeStateSig();
        lastUploadedBriState = brightnessViewActive ? 1 : 0;
        lastUploadedTorchState = torchOn ? 1 : 0;
    }

    public void forceRefresh() {
        lastPollMs = 0L;
        pollAndUpload(System.currentTimeMillis(), false);
    }

    public void tick(long nowMs) {
        int curTorch = torchOn ? 1 : 0;
        if (curTorch != lastUploadedTorchState) {
            uploadLeftTorchButton(torchOn);
            lastUploadedTorchState = curTorch;
        }
        int curBri = brightnessViewActive ? 1 : 0;
        if (curBri != lastUploadedBriState) {
            uploadLeftBrightnessButton(brightnessViewActive);
            lastUploadedBriState = curBri;
        }
        if (nowMs - lastPollMs < 850L) return;
        int curVol = computeLeftVolumeStateSig();
        if (curVol != lastUploadedVolState) {
            uploadLeftVolumeButton(volumeViewActive);
            lastUploadedVolState = curVol;
        }
        pollAndUpload(nowMs, false);
    }

    private int computeLeftVolumeStateSig() {
        int mutedBit = isMuted() ? 1 : 0;
        int activeBit = volumeViewActive ? 2 : 0;
        int musicPct = 50;
        try {
            AudioManager am = (AudioManager) appCtx.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                int max = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                musicPct = Math.round(am.getStreamVolume(AudioManager.STREAM_MUSIC) * 100f / max);
            }
        } catch (Throwable ignored) {}
        return activeBit | mutedBit | (musicPct << 4);
    }

    private void pollAndUpload(long nowMs, boolean forceAll) {
        lastPollMs = nowMs;
        boolean wifiOn = isWifiEnabled();
        boolean btOn = isBluetoothEnabled();
        boolean rotOn = isAutoRotateEnabled();
        boolean muted = isMuted();
        boolean vpnOn = isVpnActive();

        int[] sigs = new int[COUNT];
        sigs[BTN_WLAN] = wifiOn ? 1 : 0;
        sigs[BTN_BLUETOOTH] = btOn ? 1 : 0;
        sigs[BTN_AUTOROTATE] = rotOn ? 1 : 0;
        sigs[BTN_MUTE] = muted ? 2 : 0; // 2 = crimson active mute alert
        sigs[BTN_NETEASE] = 10;
        sigs[BTN_SCHEDULE] = scheduleViewActive ? 1 : 0;
        sigs[BTN_CAMERA] = 12;
        sigs[BTN_BILIBILI] = 13;
        sigs[BTN_SETTINGS] = 14;
        sigs[BTN_VPN] = vpnOn ? 1 : 0;
        sigs[BTN_WECHAT] = 16;
        sigs[BTN_QQ] = 17;
        sigs[BTN_GALLERY] = 18;
        sigs[BTN_CALCULATOR] = 19;

        for (int i = 0; i < COUNT; i++) {
            if (forceAll || sigs[i] != lastStateSig[i]) {
                lastStateSig[i] = sigs[i];
                renderButtonTexture(i, sigs[i]);
            }
        }
    }

    private void renderButtonTexture(int idx, int stateSig) {
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);

        boolean isStateful = (idx == BTN_WLAN || idx == BTN_BLUETOOTH || idx == BTN_AUTOROTATE
                || idx == BTN_MUTE || idx == BTN_VPN || idx == BTN_SCHEDULE);
        boolean isActive = (stateSig == 1);
        boolean isAlert = (stateSig == 2); // Muted
        boolean isScheduleClosed = (idx == BTN_SCHEDULE && !isActive);

        int iconRes = resolveDrawableRes(idx, stateSig);
        int iconColor;
        int labelColor;
        if (isAlert) {
            iconColor = Color.rgb(214, 34, 52);    // Endfield Alert Crimson
            labelColor = Color.rgb(196, 26, 44);
        } else if (isStateful && !isActive && !isScheduleClosed) {
            iconColor = Color.rgb(106, 116, 128);  // Muted cool slate (OFF)
            labelColor = Color.rgb(100, 110, 122);
        } else {
            iconColor = Color.rgb(22, 26, 33);     // Deep Endfield Obsidian Graphite
            labelColor = Color.rgb(28, 33, 41);
        }

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        // 1) Top-right industrial telemetry badge / corner tick (comfortably INSIDE keycap safe area)
        if (isStateful) {
            Path led = new Path();
            float lx = 184f, ly = 22f, lw = 44f, lh = 12f;
            led.moveTo(lx + 4f, ly);
            led.lineTo(lx + lw, ly);
            led.lineTo(lx + lw - 4f, ly + lh);
            led.lineTo(lx, ly + lh);
            led.close();

            if (isAlert) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(Color.rgb(226, 36, 54));
                canvas.drawPath(led, p);
            } else if (isActive) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(Color.rgb(245, 196, 0));
                canvas.drawPath(led, p);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(2.0f);
                p.setColor(Color.rgb(24, 28, 35));
                canvas.drawPath(led, p);
            } else {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(2.2f);
                p.setColor(Color.argb(120, 110, 120, 132));
                canvas.drawPath(led, p);
            }
        } else {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(3.0f);
            p.setColor(Color.argb(120, 42, 48, 58));
            canvas.drawLine(210f, 24f, 230f, 24f, p);
            canvas.drawLine(230f, 24f, 230f, 44f, p);
        }

        // 2) Subtle top-left index tag (01..10) echoing Endfield industrial instrumentation
        Paint mp = new Paint(Paint.ANTI_ALIAS_FLAG);
        mp.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        mp.setTextSize(17f);
        mp.setColor(Color.argb(105, 38, 44, 54));
        canvas.drawText(String.format(java.util.Locale.US, "%02d", idx + 1), 24f, 38f, mp);

        // 3) Crisp Online-Fetched Vector Icon centered cleanly in optical middle-upper keycap
        Drawable d = appCtx.getResources().getDrawable(iconRes, null);
        if (d != null) {
            d = d.mutate();
            d.setTint(iconColor);
            int size = (idx == BTN_BILIBILI || idx == BTN_NETEASE) ? 94 : 98;
            int left = (256 - size) / 2;
            int top = 62;
            d.setBounds(left, top, left + size, top + size);
            d.draw(canvas);
        }

        // 4) Razor-sharp Endfield Label below icon
        String label = LABELS[idx];
        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tp.setTextAlign(Paint.Align.CENTER);
        float textSize = (label.length() >= 4) ? 31f : 34f;
        if ("BILIBILI".equals(label)) {
            tp.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
            textSize = 26f;
            tp.setLetterSpacing(0.04f);
        } else if ("WLAN".equals(label) || "VPN".equals(label) || "QQ".equals(label)) {
            tp.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
            textSize = 30f;
            tp.setLetterSpacing(0.06f);
        }
        tp.setTextSize(textSize);
        tp.setColor(labelColor);
        canvas.drawText(label, 128f, 206f, tp);

        // 5) Micro bottom accent bar (centered symmetrically inside bottom safe area)
        int accentBarColor = 0;
        if (isAlert) {
            accentBarColor = Color.rgb(220, 34, 52);
        } else if (isStateful && isActive) {
            accentBarColor = Color.rgb(236, 184, 0);
        } else if (idx == BTN_NETEASE) {
            accentBarColor = Color.rgb(214, 40, 48);
        } else if (idx == BTN_BILIBILI) {
            accentBarColor = Color.rgb(0, 152, 212);
        } else if (idx == BTN_WECHAT) {
            accentBarColor = Color.rgb(7, 193, 96);
        } else if (idx == BTN_QQ) {
            accentBarColor = Color.rgb(18, 183, 245);
        } else if (idx == BTN_SCHEDULE) {
            accentBarColor = Color.argb(120, 52, 60, 72);
        } else if (idx == BTN_CAMERA || idx == BTN_SETTINGS || idx == BTN_GALLERY || idx == BTN_CALCULATOR) {
            accentBarColor = Color.argb(120, 52, 60, 72);
        }
        if (accentBarColor != 0) {
            p.setStyle(Paint.Style.FILL);
            p.setColor(accentBarColor);
            canvas.drawRoundRect(new RectF(98f, 224f, 158f, 231f), 4f, 4f, p);
        }

        uploadTexture("desktop.rbtn." + idx);
    }

    private int resolveDrawableRes(int idx, int stateSig) {
        switch (idx) {
            case BTN_WLAN: return R.drawable.ic_hud_wlan;
            case BTN_BLUETOOTH: return R.drawable.ic_hud_bluetooth;
            case BTN_AUTOROTATE: return (stateSig == 1) ? R.drawable.ic_hud_autorotate : R.drawable.ic_hud_autorotate_off;
            case BTN_MUTE: return (stateSig == 2) ? R.drawable.ic_hud_mute : R.drawable.ic_hud_sound_on;
            case BTN_NETEASE: return R.drawable.ic_hud_netease;
            case BTN_SCHEDULE: return R.drawable.ic_hud_schedule;
            case BTN_CAMERA: return R.drawable.ic_hud_camera;
            case BTN_BILIBILI: return R.drawable.ic_hud_bilibili;
            case BTN_SETTINGS: return R.drawable.ic_hud_settings;
            case BTN_VPN: return R.drawable.ic_hud_vpn;
            case BTN_WECHAT: return R.drawable.ic_hud_wechat;
            case BTN_QQ: return R.drawable.ic_hud_qq;
            case BTN_GALLERY: return R.drawable.ic_hud_gallery;
            case BTN_CALCULATOR: return R.drawable.ic_hud_calculator;
            default: return R.drawable.ic_hud_settings;
        }
    }

    private void uploadTexture(String texId) {
        pixelBuf.clear();
        bmp.copyPixelsToBuffer(pixelBuf);
        byte[] src = pixelBuf.array();
        final int stride = 256 * 4;
        for (int y = 0; y < 256; y++) {
            System.arraycopy(src, y * stride, flipBuf, (255 - y) * stride, stride);
        }
        NativeWatchBridge.nativeRegisterTexture(texId, 256, 256, flipBuf);
    }

    /**
     * Renders and uploads Left 4-Tile Column Slot #1 ("desktop.lbtn.0") following the exact
     * upstream GitHub EndfieldHUD specification (source_native_labels.cpp & source_desktop_content.cpp):
     *   - Mesh plane: 240 x 173.3 canvas units (360 x 260 px = exact 1.50 px/canvas-unit)
     *   - Icon: leftIconSide = 80 canvas units (120 x 120 px) centered vertically over caption (Δx = 0)
     *   - Caption: fontSize = 26 canvas units (39 px), Medium weight, #1F1F1F (rgb 0.12), y = -46.2 canvas units
     */
    private void uploadLeftUnlockButton() {
        final int w = 360, h = 260;
        final float pxPerUnit = 1.50f;
        final float cx = w * 0.5f; // 180f -> exact shared centerline for BOTH icon and caption (Δx = 0)
        Bitmap lbmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(lbmp);
        c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);

        // 1) Official HD Arknights: Endfield asset (watch_game/gacha_icon.png) at exact upstream leftIconSide = 80u
        //    Authored y_canvas = +22.5u -> y_tex = h/2 - 22.5 * 1.5 = 130 - 33.75 = 96.25f
        final float iconSize = 80f * pxPerUnit; // 120px
        final float iconHalf = iconSize * 0.5f; // 60px
        final float iconCy = 96f;
        boolean drewOfficial = false;
        try (java.io.InputStream is = appCtx.getAssets().open("watch_game/gacha_icon.png")) {
            Bitmap gachaBmp = android.graphics.BitmapFactory.decodeStream(is);
            if (gachaBmp != null) {
                Paint bp = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
                c.drawBitmap(gachaBmp, null,
                        new RectF(cx - iconHalf, iconCy - iconHalf, cx + iconHalf, iconCy + iconHalf), bp);
                gachaBmp.recycle();
                drewOfficial = true;
            }
        } catch (Throwable ignored) {}
        if (!drewOfficial) {
            Drawable d = appCtx.getResources().getDrawable(R.drawable.ic_hud_unlock, null);
            if (d != null) {
                d = d.mutate();
                d.setTint(Color.rgb(31, 31, 31));
                int half = Math.round(iconHalf * 0.82f);
                d.setBounds(Math.round(cx - half), Math.round(iconCy - half),
                        Math.round(cx + half), Math.round(iconCy + half));
                d.draw(c);
            }
        }

        // 2) Upstream EndfieldHUD caption: fontSize = 26u (39px), Medium weight, #1F1F1F (rgb 0.12), y_canvas = -46.2u
        //    Center y_tex = 130 + 46.2 * 1.5 = 199.3f -> baseline ≈ center + 0.36 * fontSize = 213f
        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tp.setTextAlign(Paint.Align.CENTER);
        tp.setTextSize(26f * pxPerUnit); // exact 39px = 26 canvas units
        tp.setLetterSpacing(0.03f);
        tp.setColor(Color.rgb(31, 31, 31)); // exact upstream {0.12, 0.12, 0.12, 1}
        Paint.FontMetrics fm = tp.getFontMetrics();
        float labelCenterY = 199.3f;
        float baselineY = labelCenterY - (fm.ascent + fm.descent) * 0.5f;
        // Slightly shift "解锁" left (-18px) to follow the slanted parallelogram's optical centerline
        c.drawText("解锁", cx - 18f, baselineY, tp);

        // Vertical flip to match Vulkan/EndfieldHUD UV orientation
        ByteBuffer raw = ByteBuffer.allocate(w * h * 4);
        lbmp.copyPixelsToBuffer(raw);
        byte[] src = raw.array();
        byte[] flipped = new byte[src.length];
        final int stride = w * 4;
        for (int y = 0; y < h; y++) {
            System.arraycopy(src, y * stride, flipped, (h - 1 - y) * stride, stride);
        }
        NativeWatchBridge.nativeRegisterTexture("desktop.lbtn.0", w, h, flipped);
        lbmp.recycle();
    }

    /**
     * Shared Endfield Official Icon DNA helper (matching watch_game/gacha_icon.png):
     * Draws the signature bold double-concentric #FFEA00 broken rings behind the emblem.
     */
    private static void drawEndfieldDoubleYellowArcs(Canvas c, float cx, float cy, float outerR,
                                                     boolean active, boolean alertRed) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.BUTT);
        int ringColor = alertRed
                ? Color.rgb(220, 38, 54)
                : (active ? Color.rgb(255, 238, 0) : Color.rgb(255, 234, 0));

        // Outer thick solid arc pair (exact gacha_icon.png bold graphic weight!)
        p.setStrokeWidth(outerR * 0.20f);
        p.setColor(ringColor);
        RectF rOut = new RectF(cx - outerR, cy - outerR, cx + outerR, cy + outerR);
        c.drawArc(rOut, 150f, 128f, false, p);
        c.drawArc(rOut, -25f, 132f, false, p);

        // Inner concentric thick arc pair
        float innerR = outerR * 0.65f;
        p.setStrokeWidth(outerR * 0.16f);
        RectF rIn = new RectF(cx - innerR, cy - innerR, cx + innerR, cy + innerR);
        c.drawArc(rIn, 165f, 92f, false, p);
        c.drawArc(rIn, -5f, 102f, false, p);

        // When active (console open or torch ON), complete the remaining subtle yellow notch accents
        if (active && !alertRed) {
            p.setStrokeWidth(outerR * 0.14f);
            c.drawArc(rOut, 114f, 26f, false, p);
            c.drawArc(rOut, -62f, 26f, false, p);
        }
    }

    /**
     * Left 4-Tile Column Slot #2 ("desktop.lbtn.1" -> ActivityBtn, Multi-Channel Volume Mixer / 音量):
     *   - 348 x 260 px -> 232 x 173.3 canvas units (1.50 px/u), matching Slot #1 ("解锁") gacha_icon.png stencil DNA:
     *     bold double concentric #FFEA00 arcs + crisp CLEAR stencil gap + chunky #2B2D30 industrial speaker emblem!
     */
    private void uploadLeftVolumeButton(boolean active) {
        final int w = 348, h = 260;
        final float pxPerUnit = 1.50f;
        final float cx = w * 0.5f;
        final float iconCx = cx + 2f;
        final float iconCy = 96f;
        final float labelCx = cx - 6f;
        final float labelCenterY = 199.3f;

        boolean allMuted = false;
        try {
            AudioManager am = (AudioManager) appCtx.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                allMuted = (am.getStreamVolume(AudioManager.STREAM_MUSIC) == 0
                        && am.getStreamVolume(AudioManager.STREAM_RING) == 0);
            }
        } catch (Throwable ignored) {}

        Bitmap lbmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(lbmp);
        c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);

        // 1) Official gacha_icon.png-matched bold double concentric yellow arcs
        drawEndfieldDoubleYellowArcs(c, iconCx, iconCy, 48f, active, allMuted);

        // 2) Heavy Chunky Industrial Acoustic Transceiver / Speaker Silhouette with Stencil Knockout Border
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Paint clearP = new Paint(Paint.ANTI_ALIAS_FLAG);
        clearP.setXfermode(new android.graphics.PorterDuffXfermode(PorterDuff.Mode.CLEAR));
        clearP.setStyle(Paint.Style.STROKE);
        clearP.setStrokeWidth(15f);
        clearP.setStrokeJoin(Paint.Join.MITER);

        Path spk = new Path();
        // Chamfered heavy industrial speaker horn
        spk.moveTo(iconCx - 34f, iconCy - 16f);
        spk.lineTo(iconCx - 16f, iconCy - 16f);
        spk.lineTo(iconCx + 10f, iconCy - 38f);
        spk.lineTo(iconCx + 18f, iconCy - 38f);
        spk.lineTo(iconCx + 18f, iconCy + 38f);
        spk.lineTo(iconCx + 10f, iconCy + 38f);
        spk.lineTo(iconCx - 16f, iconCy + 16f);
        spk.lineTo(iconCx - 34f, iconCy + 16f);
        spk.lineTo(iconCx - 39f, iconCy + 11f);
        spk.lineTo(iconCx - 39f, iconCy - 11f);
        spk.close();

        // Knockout stencil border separating charcoal emblem from yellow arcs (exact gacha_icon.png look!)
        c.drawPath(spk, clearP);

        // Solid dark industrial charcoal body (#2B2D30)
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.rgb(43, 45, 48));
        c.drawPath(spk, p);

        // Subtle machined bevel facet (#4E5156) + crisp inner stencil notch
        Path facet = new Path();
        facet.moveTo(iconCx - 15f, iconCy - 12f);
        facet.lineTo(iconCx + 9f, iconCy - 32f);
        facet.lineTo(iconCx + 9f, iconCy - 16f);
        facet.lineTo(iconCx - 15f, iconCy + 2f);
        facet.close();
        p.setColor(Color.rgb(78, 81, 86));
        c.drawPath(facet, p);

        clearP.setStyle(Paint.Style.FILL);
        c.drawRect(iconCx - 29f, iconCy - 7f, iconCx - 20f, iconCy + 7f, clearP);

        // Right-side bold angular acoustic bars (or crimson mute slash)
        if (allMuted) {
            clearP.setStyle(Paint.Style.STROKE);
            clearP.setStrokeWidth(14f);
            clearP.setStrokeCap(Paint.Cap.SQUARE);
            c.drawLine(iconCx + 24f, iconCy - 16f, iconCx + 48f, iconCy + 16f, clearP);
            c.drawLine(iconCx + 48f, iconCy - 16f, iconCx + 24f, iconCy + 16f, clearP);

            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(8.5f);
            p.setStrokeCap(Paint.Cap.SQUARE);
            p.setColor(Color.rgb(218, 38, 54));
            c.drawLine(iconCx + 24f, iconCy - 16f, iconCx + 48f, iconCy + 16f, p);
            c.drawLine(iconCx + 48f, iconCy - 16f, iconCx + 24f, iconCy + 16f, p);
        } else {
            clearP.setStyle(Paint.Style.STROKE);
            clearP.setStrokeWidth(16f);
            clearP.setStrokeCap(Paint.Cap.BUTT);
            RectF w1 = new RectF(iconCx + 4f, iconCy - 24f, iconCx + 44f, iconCy + 24f);
            RectF w2 = new RectF(iconCx + 12f, iconCy - 38f, iconCx + 62f, iconCy + 38f);
            c.drawArc(w1, -48f, 96f, false, clearP);
            c.drawArc(w2, -46f, 92f, false, clearP);

            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(9f);
            p.setStrokeCap(Paint.Cap.BUTT);
            p.setColor(Color.rgb(43, 45, 48));
            c.drawArc(w1, -48f, 96f, false, p);
            c.drawArc(w2, -46f, 92f, false, p);
        }

        // 3) Exact Slot #1 ("解锁") Typography (39px Medium #1F1F1F, clean zero extra underline bar!)
        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tp.setTextAlign(Paint.Align.CENTER);
        tp.setTextSize(26f * pxPerUnit);
        tp.setLetterSpacing(0.03f);
        tp.setColor(Color.rgb(31, 31, 31));
        Paint.FontMetrics fm = tp.getFontMetrics();
        c.drawText("音量", labelCx, labelCenterY - (fm.ascent + fm.descent) * 0.5f, tp);

        ByteBuffer raw = ByteBuffer.allocate(w * h * 4);
        lbmp.copyPixelsToBuffer(raw);
        byte[] src = raw.array();
        byte[] flipped = new byte[src.length];
        final int stride = w * 4;
        for (int y = 0; y < h; y++) {
            System.arraycopy(src, y * stride, flipped, (h - 1 - y) * stride, stride);
        }
        NativeWatchBridge.nativeRegisterTexture("desktop.lbtn.1", w, h, flipped);
        lbmp.recycle();
    }

    /**
     * Left 4-Tile Column Slot #3 ("desktop.lbtn.2" -> GachaBtn/Icon01, Display Brightness Console / 亮度):
     *   - 348 x 260 px -> 232 x 173.3 canvas units (1.50 px/u), matching Slot #1 ("解锁") gacha_icon.png stencil DNA:
     *     bold concentric #FFEA00 arcs + crisp CLEAR stencil gap + chunky #2B2D30 octagonal optical collimator emblem!
     */
    private void uploadLeftBrightnessButton(boolean active) {
        final int w = 348, h = 260;
        final float pxPerUnit = 1.50f;
        final float cx = w * 0.5f;
        final float iconCx = cx - 5f;
        final float iconCy = 96f;
        final float labelCx = cx + 6f;
        final float labelCenterY = 199.3f;

        Bitmap lbmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(lbmp);
        c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);

        // 1) Official gacha_icon.png-matched bold double concentric yellow arcs
        drawEndfieldDoubleYellowArcs(c, iconCx, iconCy, 48f, active, false);

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Paint clearP = new Paint(Paint.ANTI_ALIAS_FLAG);
        clearP.setXfermode(new android.graphics.PorterDuffXfermode(PorterDuff.Mode.CLEAR));

        // 2) Chunky Endfield Optical Luminance Reticle (octagon core + 8 heavy truncated-blade rays + stencil gap)
        clearP.setStyle(Paint.Style.FILL);
        c.drawCircle(iconCx, iconCy, 32f, clearP);

        clearP.setStyle(Paint.Style.STROKE);
        clearP.setStrokeWidth(17f);
        clearP.setStrokeCap(Paint.Cap.BUTT);
        for (int i = 0; i < 8; i++) {
            double ang = i * (Math.PI / 4.0);
            float cos = (float) Math.cos(ang), sin = (float) Math.sin(ang);
            c.drawLine(iconCx + cos * 26f, iconCy + sin * 26f, iconCx + cos * 50f, iconCy + sin * 50f, clearP);
        }

        // Bold 8 angular charcoal rays
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(10.5f);
        p.setStrokeCap(Paint.Cap.BUTT);
        p.setColor(Color.rgb(43, 45, 48));
        for (int i = 0; i < 8; i++) {
            double ang = i * (Math.PI / 4.0);
            float cos = (float) Math.cos(ang), sin = (float) Math.sin(ang);
            float r1 = (i % 2 == 0) ? 49f : 44f;
            c.drawLine(iconCx + cos * 29f, iconCy + sin * 29f, iconCx + cos * r1, iconCy + sin * r1, p);
        }

        // Solid chamfered charcoal core octagon
        Path oct = new Path();
        float coreR = 23f;
        for (int i = 0; i < 8; i++) {
            double ang = i * (Math.PI / 4.0) + (Math.PI / 8.0);
            float ox = iconCx + (float) Math.cos(ang) * coreR;
            float oy = iconCy + (float) Math.sin(ang) * coreR;
            if (i == 0) oct.moveTo(ox, oy); else oct.lineTo(ox, oy);
        }
        oct.close();
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.rgb(43, 45, 48));
        c.drawPath(oct, p);

        // Crisp stencil inner ring + bright yellow optical core dot when active
        clearP.setStyle(Paint.Style.FILL);
        c.drawCircle(iconCx, iconCy, 11.5f, clearP);
        p.setColor(active ? Color.rgb(255, 234, 0) : Color.rgb(43, 45, 48));
        c.drawCircle(iconCx, iconCy, 6.5f, p);

        // 3) Exact Slot #1 ("解锁") Typography
        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tp.setTextAlign(Paint.Align.CENTER);
        tp.setTextSize(26f * pxPerUnit);
        tp.setLetterSpacing(0.03f);
        tp.setColor(Color.rgb(31, 31, 31));
        Paint.FontMetrics fm = tp.getFontMetrics();
        c.drawText("亮度", labelCx, labelCenterY - (fm.ascent + fm.descent) * 0.5f, tp);

        ByteBuffer raw = ByteBuffer.allocate(w * h * 4);
        lbmp.copyPixelsToBuffer(raw);
        byte[] src = raw.array();
        byte[] flipped = new byte[src.length];
        final int stride = w * 4;
        for (int y = 0; y < h; y++) {
            System.arraycopy(src, y * stride, flipped, (h - 1 - y) * stride, stride);
        }
        NativeWatchBridge.nativeRegisterTexture("desktop.lbtn.2", w, h, flipped);
        lbmp.recycle();
    }

    /**
     * Left 4-Tile Column Slot #4 ("desktop.lbtn.3" -> PurchaseBtn, Flashlight / 手电筒):
     *   - 360 x 216 px -> 240 x 144 canvas units (1.50 px/u), matching Slot #1 ("解锁") gacha_icon.png stencil DNA:
     *     bold double concentric #FFEA00 arcs + crisp CLEAR stencil gap + chunky 45° diagonal #2B2D30 tactical torch!
     */
    private void uploadLeftTorchButton(boolean enabled) {
        final int w = 360, h = 216;
        final float pxPerUnit = 1.50f;
        final float cx = w * 0.5f;
        final float iconCx = cx - 6f;   // 174f
        final float iconCy = 80f;
        final float labelCx = cx + 10f; // 190f (follows PurchaseBtn's down-right slant)
        final float labelCenterY = 166f;

        Bitmap lbmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(lbmp);
        c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);

        // 1) Official gacha_icon.png-matched bold double concentric yellow arcs
        drawEndfieldDoubleYellowArcs(c, iconCx, iconCy, 44f, enabled, false);

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Paint clearP = new Paint(Paint.ANTI_ALIAS_FLAG);
        clearP.setXfermode(new android.graphics.PorterDuffXfermode(PorterDuff.Mode.CLEAR));

        // 2) Heavy 45° Diagonal Endfield Tactical Flashlight Silhouette (exact gacha_icon.png diagonal angle!)
        c.save();
        c.translate(iconCx, iconCy + 2f);
        c.rotate(42f);

        // When ON: bold angular Endfield yellow light cone + crisp beams projecting out of the lens!
        if (enabled) {
            Path beamCone = new Path();
            beamCone.moveTo(-16f, -34f);
            beamCone.lineTo(16f, -34f);
            beamCone.lineTo(30f, -60f);
            beamCone.lineTo(-30f, -60f);
            beamCone.close();
            p.setStyle(Paint.Style.FILL);
            p.setColor(Color.argb(235, 255, 234, 0));
            c.drawPath(beamCone, p);
        }

        // Unified heavy industrial torch silhouette
        Path torchBody = new Path();
        torchBody.moveTo(-22f, -30f);
        torchBody.lineTo(22f, -30f);
        torchBody.lineTo(22f, -18f);
        torchBody.lineTo(13f, -4f);
        torchBody.lineTo(13f, 38f);
        torchBody.lineTo(-13f, 38f);
        torchBody.lineTo(-13f, -4f);
        torchBody.lineTo(-22f, -18f);
        torchBody.close();

        // Crisp stencil knockout border around torch body (exact gacha_icon.png aesthetic!)
        clearP.setStyle(Paint.Style.STROKE);
        clearP.setStrokeWidth(14f);
        clearP.setStrokeJoin(Paint.Join.MITER);
        c.drawPath(torchBody, clearP);

        // Solid dark industrial charcoal body (#2B2D30)
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.rgb(43, 45, 48));
        c.drawPath(torchBody, p);

        // Machined side bevel facet (#4E5156) matching gacha_icon.png's handle highlight
        Path bevel = new Path();
        bevel.moveTo(-9f, 4f);
        bevel.lineTo(2f, -2f);
        bevel.lineTo(2f, 34f);
        bevel.lineTo(-9f, 34f);
        bevel.close();
        p.setColor(Color.rgb(78, 81, 86));
        c.drawPath(bevel, p);

        // Crisp stencil cutout collar + switch slot (matching gacha_icon.png's rectangular white cutouts!)
        clearP.setStyle(Paint.Style.FILL);
        c.drawRect(-15f, -22f, 15f, -16f, clearP);
        if (enabled) {
            p.setColor(Color.rgb(255, 234, 0));
            c.drawRect(-5f, 4f, 5f, 18f, p);
        } else {
            c.drawRect(-4.5f, 4f, 4.5f, 17f, clearP);
        }
        c.restore();

        // 3) Exact Slot #1 ("解锁") Typography (clean zero extra underline bar!)
        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tp.setTextAlign(Paint.Align.CENTER);
        tp.setTextSize(25f * pxPerUnit); // 37.5px crisp Medium weight
        tp.setLetterSpacing(0.03f);
        tp.setColor(Color.rgb(31, 31, 31));
        Paint.FontMetrics fm = tp.getFontMetrics();
        c.drawText("手电筒", labelCx, labelCenterY - (fm.ascent + fm.descent) * 0.5f, tp);

        ByteBuffer raw = ByteBuffer.allocate(w * h * 4);
        lbmp.copyPixelsToBuffer(raw);
        byte[] src = raw.array();
        byte[] flipped = new byte[src.length];
        final int stride = w * 4;
        for (int y = 0; y < h; y++) {
            System.arraycopy(src, y * stride, flipped, (h - 1 - y) * stride, stride);
        }
        NativeWatchBridge.nativeRegisterTexture("desktop.lbtn.3", w, h, flipped);
        lbmp.recycle();
    }

    // ---- Live System State Queries ----

    public boolean isWifiEnabled() {
        try {
            WifiManager wm = (WifiManager) appCtx.getSystemService(Context.WIFI_SERVICE);
            if (wm != null) return wm.isWifiEnabled();
        } catch (Throwable ignored) {}
        return false;
    }

    public boolean isBluetoothEnabled() {
        try {
            BluetoothManager bm = (BluetoothManager) appCtx.getSystemService(Context.BLUETOOTH_SERVICE);
            BluetoothAdapter adapter = (bm != null) ? bm.getAdapter() : BluetoothAdapter.getDefaultAdapter();
            if (adapter != null) return adapter.isEnabled();
        } catch (Throwable ignored) {}
        return false;
    }

    public boolean isAutoRotateEnabled() {
        try {
            return Settings.System.getInt(appCtx.getContentResolver(),
                    Settings.System.ACCELEROMETER_ROTATION, 0) == 1;
        } catch (Throwable ignored) {}
        return false;
    }

    public boolean isMuted() {
        try {
            AudioManager am = (AudioManager) appCtx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return false;
            int mediaVol = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            int ringerMode = am.getRingerMode();
            return mediaVol == 0 && ringerMode != AudioManager.RINGER_MODE_NORMAL;
        } catch (Throwable ignored) {}
        return false;
    }

    public boolean isVpnActive() {
        try {
            ConnectivityManager cm = (ConnectivityManager) appCtx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            for (Network net : cm.getAllNetworks()) {
                NetworkCapabilities nc = cm.getNetworkCapabilities(net);
                if (nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    // ---- Direct Instant Lockscreen Toggles ----

    /** Toggles Auto-Rotate directly on the lockscreen. Returns new state (or null if WRITE_SETTINGS missing). */
    public Boolean toggleAutoRotate() {
        try {
            if (!Settings.System.canWrite(appCtx)) {
                Log.w(TAG, "WRITE_SETTINGS not granted");
                return null;
            }
            boolean next = !isAutoRotateEnabled();
            Settings.System.putInt(appCtx.getContentResolver(),
                    Settings.System.ACCELEROMETER_ROTATION, next ? 1 : 0);
            forceRefresh();
            Log.i(TAG, "TOGGLE_AUTOROTATE -> " + next);
            return next;
        } catch (Throwable t) {
            Log.w(TAG, "TOGGLE_AUTOROTATE_ERR", t);
            return null;
        }
    }

    /** Toggles full Media + Ringer mute directly on the lockscreen, remembering previous volumes. */
    public boolean toggleMute() {
        try {
            AudioManager am = (AudioManager) appCtx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return false;
            SharedPreferences sp = appCtx.getSharedPreferences("hud_rbtn_prefs", Context.MODE_PRIVATE);
            boolean currentlyMuted = isMuted();
            if (!currentlyMuted) {
                int curMedia = am.getStreamVolume(AudioManager.STREAM_MUSIC);
                int curRing = am.getStreamVolume(AudioManager.STREAM_RING);
                if (curMedia > 0) sp.edit().putInt("saved_media_vol", curMedia).apply();
                if (curRing > 0) sp.edit().putInt("saved_ring_vol", curRing).apply();
                am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0);
                try {
                    am.setRingerMode(AudioManager.RINGER_MODE_SILENT);
                } catch (Throwable ignored) {
                    try { am.setRingerMode(AudioManager.RINGER_MODE_VIBRATE); } catch (Throwable ignored2) {}
                }
                forceRefresh();
                Log.i(TAG, "TOGGLE_MUTE -> MUTED");
                return true;
            } else {
                int maxMedia = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                int maxRing = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_RING));
                int restoreMedia = Math.min(maxMedia, Math.max(1, sp.getInt("saved_media_vol", maxMedia / 2)));
                int restoreRing = Math.min(maxRing, Math.max(1, sp.getInt("saved_ring_vol", maxRing / 2)));
                try {
                    am.setRingerMode(AudioManager.RINGER_MODE_NORMAL);
                } catch (Throwable ignored) {}
                am.setStreamVolume(AudioManager.STREAM_MUSIC, restoreMedia, 0);
                try {
                    am.setStreamVolume(AudioManager.STREAM_RING, restoreRing, 0);
                } catch (Throwable ignored) {}
                forceRefresh();
                Log.i(TAG, "TOGGLE_MUTE -> SOUND_ON (media=" + restoreMedia + ")");
                return false;
            }
        } catch (Throwable t) {
            Log.w(TAG, "TOGGLE_MUTE_ERR", t);
            return false;
        }
    }

    /**
     * Attempts to toggle/start the installed VPN client (org.ikuuu.vpn or Clash/v2ray client) directly
     * in the background WITHOUT opening its foreground UI or unlocking the lockscreen.
     */
    public boolean toggleVpnDirect() {
        boolean currentlyOn = isVpnActive();
        String targetPkg = "org.ikuuu.vpn";
        PackageManager pm = appCtx.getPackageManager();
        boolean dispatched = false;

        // 0) Verified on Y700: org.ikuuu.vpn exposes a headless translucent TempActivity
        //    specifically for zero-UI direct START / STOP / TOGGLE (finishes immediately without opening VPN UI!)
        try {
            Intent directAct = new Intent(currentlyOn ? "org.ikuuu.vpn.action.STOP" : "org.ikuuu.vpn.action.START");
            directAct.setClassName(targetPkg, "org.ikuuu.vpn.TempActivity");
            directAct.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_NO_ANIMATION
                    | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
            appCtx.startActivity(directAct);
            dispatched = true;
            Log.i(TAG, "TOGGLE_VPN_DIRECT TempActivity action=" + directAct.getAction());
            forceRefresh();
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "VPN_TEMP_ACTIVITY_ERR: " + t.getMessage());
        }

        // 1) Fallback: standard Clash / iKuuu / v2ray direct control broadcasts (background, zero UI!)
        String[] actions = currentlyOn
                ? new String[]{
                        "org.ikuuu.vpn.action.STOP",
                        "org.ikuuu.vpn.action.TOGGLE",
                        "org.ikuuu.vpn.STOP",
                        "org.ikuuu.vpn.TOGGLE",
                        "com.github.kr328.clash.action.STOP",
                        "com.github.kr328.clash.action.TOGGLE",
                        "com.v2ray.ang.action.STOP",
                        "com.v2ray.ang.action.TOGGLE"
                }
                : new String[]{
                        "org.ikuuu.vpn.action.START",
                        "org.ikuuu.vpn.action.TOGGLE",
                        "org.ikuuu.vpn.START",
                        "org.ikuuu.vpn.TOGGLE",
                        "com.github.kr328.clash.action.START",
                        "com.github.kr328.clash.action.TOGGLE",
                        "com.v2ray.ang.action.START",
                        "com.v2ray.ang.action.TOGGLE"
                };
        for (String act : actions) {
            try {
                Intent b = new Intent(act);
                b.setPackage(targetPkg);
                appCtx.sendBroadcast(b);
                dispatched = true;
            } catch (Throwable ignored) {}
        }

        // 2) Dynamically inspect org.ikuuu.vpn's exported receivers & services (no foreground Activity launch!)
        try {
            android.content.pm.PackageInfo pi = pm.getPackageInfo(targetPkg,
                    PackageManager.GET_RECEIVERS | PackageManager.GET_SERVICES);
            if (pi.receivers != null) {
                for (android.content.pm.ActivityInfo ri : pi.receivers) {
                    if (ri == null || !ri.exported || ri.name == null) continue;
                    String lname = ri.name.toLowerCase(java.util.Locale.ROOT);
                    Log.i(TAG, "VPN_EXPORTED_RECEIVER=" + ri.name);
                    if (lname.contains("control") || lname.contains("toggle") || lname.contains("vpn")
                            || lname.contains("clash") || lname.contains("tile") || lname.contains("action")) {
                        try {
                            Intent riIntent = new Intent(currentlyOn ? "org.ikuuu.vpn.action.STOP" : "org.ikuuu.vpn.action.START");
                            riIntent.setClassName(targetPkg, ri.name);
                            appCtx.sendBroadcast(riIntent);
                            dispatched = true;
                        } catch (Throwable ignored) {}
                    }
                }
            }
            if (pi.services != null) {
                for (android.content.pm.ServiceInfo si : pi.services) {
                    if (si == null || !si.exported || si.name == null) continue;
                    String lname = si.name.toLowerCase(java.util.Locale.ROOT);
                    Log.i(TAG, "VPN_EXPORTED_SERVICE=" + si.name);
                    if (lname.contains("tile")) continue; // TileService requires system bind
                    if (lname.contains("vpn") || lname.contains("clash") || lname.contains("core")
                            || lname.contains("toggle") || lname.contains("proxy") || lname.contains("service")) {
                        try {
                            Intent siIntent = new Intent(currentlyOn ? "STOP" : "START");
                            siIntent.setClassName(targetPkg, si.name);
                            if (currentlyOn) {
                                appCtx.stopService(siIntent);
                            } else {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                    appCtx.startForegroundService(siIntent);
                                } else {
                                    appCtx.startService(siIntent);
                                }
                            }
                            dispatched = true;
                            break;
                        } catch (Throwable t) {
                            Log.w(TAG, "VPN_SVC_ERR " + si.name + ": " + t.getMessage());
                        }
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "VPN_INSPECT_ERR: " + t.getMessage());
        }

        forceRefresh();
        Log.i(TAG, "TOGGLE_VPN_DIRECT wasOn=" + currentlyOn + " dispatched=" + dispatched);
        return dispatched;
    }

    // ---- Launch Intents for App / System Panel Buttons ----

    public static Intent buildActionIntent(Context ctx, int btnIdx) {
        PackageManager pm = ctx.getPackageManager();
        Intent intent = null;
        switch (btnIdx) {
            case BTN_WLAN:
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    Intent panel = new Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY);
                    if (panel.resolveActivity(pm) != null) {
                        intent = panel;
                    }
                }
                if (intent == null) intent = new Intent(Settings.ACTION_WIFI_SETTINGS);
                break;
            case BTN_BLUETOOTH:
                intent = new Intent(Settings.ACTION_BLUETOOTH_SETTINGS);
                break;
            case BTN_NETEASE:
                intent = pm.getLaunchIntentForPackage("com.netease.cloudmusic");
                break;
            case BTN_CAMERA:
                intent = pm.getLaunchIntentForPackage("com.zui.camera");
                if (intent == null) intent = new Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA);
                break;
            case BTN_BILIBILI:
                intent = pm.getLaunchIntentForPackage("tv.danmaku.bilibilihd");
                if (intent == null) intent = pm.getLaunchIntentForPackage("tv.danmaku.bili");
                break;
            case BTN_SETTINGS:
                intent = new Intent(Settings.ACTION_SETTINGS);
                break;
            case BTN_VPN:
                intent = pm.getLaunchIntentForPackage("org.ikuuu.vpn");
                if (intent == null) intent = new Intent(Settings.ACTION_VPN_SETTINGS);
                break;
            case BTN_WECHAT:
                intent = pm.getLaunchIntentForPackage("com.tencent.mm");
                break;
            case BTN_QQ:
                intent = pm.getLaunchIntentForPackage("com.tencent.mobileqq");
                break;
            case BTN_GALLERY:
                intent = pm.getLaunchIntentForPackage("com.zui.gallery");
                if (intent == null) {
                    intent = new Intent(Intent.ACTION_VIEW);
                    intent.setType("image/*");
                }
                break;
            case BTN_CALCULATOR:
                intent = pm.getLaunchIntentForPackage("com.zui.calculator");
                if (intent == null) {
                    intent = Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALCULATOR);
                }
                break;
            default:
                return null;
        }
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        }
        return intent;
    }
}
