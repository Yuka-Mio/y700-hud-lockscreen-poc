package com.y700.hudlock.poc;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;

import java.io.InputStream;
import java.nio.ByteBuffer;

/**
 * Authentic Arknights: Endfield Top-Arc HUD Renderer using REAL original game PNG sprites
 * sourced directly from DDDuoDuo/EndfieldHUD (Resources/WatchSource/Scene/sprites/source-textures):
 *  - Top-Left Utility Icons: ui_main_menu_option_btn, ui_main_menu_mail_btn, ui_main_menu_notice_btn + ui_main_menu_prgs_nml
 *  - Upper-Left Battery Capsule: exact 9-slice bg_walletbar_1 + bg_walletbar_2 + item_ap + add_icon -> [⚡] XX/100 (+)
 *  - Top-Center Weather & Temp Dual Capsules: exact 9-slice bg_walletbar_1 + bg_walletbar_2 + add_icon -> [🌤 多云 (+)] [🌡 27°C (+)]
 */
public final class HudTopArcRenderer {
    private final Context appCtx;
    private final Bitmap weatherBmp = Bitmap.createBitmap(1120, 160, Bitmap.Config.ARGB_8888);
    private final Canvas weatherCanvas = new Canvas(weatherBmp);
    private final Bitmap batteryBmp = Bitmap.createBitmap(680, 188, Bitmap.Config.ARGB_8888);
    private final Canvas batteryCanvas = new Canvas(batteryBmp);
    private final Bitmap iconBmp = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888);
    private final Canvas iconCanvas = new Canvas(iconBmp);

    private final ByteBuffer rawBuf = ByteBuffer.allocate(1120 * 160 * 4);
    private final byte[] weatherFlip = new byte[1120 * 160 * 4];
    private final byte[] batteryFlip = new byte[680 * 188 * 4];
    private final byte[] iconFlip = new byte[192 * 192 * 4];

    // Official original-game sprites loaded once from assets/endfield_top/
    private final Bitmap sprWalletBack;
    private final Bitmap sprWalletDeco;
    private final Bitmap sprItemAp;
    private final Bitmap sprAddIcon;
    private final Bitmap sprOptBtn;
    private final Bitmap sprMailBtn;
    private final Bitmap sprNoticeBtn;
    private final Bitmap sprPrgsLine;

    private long lastWeatherVer = -1L;
    private int lastBatterySig = Integer.MIN_VALUE;
    private int lastTopLeftSig = Integer.MIN_VALUE;

    public HudTopArcRenderer(Context ctx) {
        this.appCtx = ctx.getApplicationContext();
        this.sprWalletBack = loadPng("endfield_top/bg_walletbar_1--cfe92272--8572312840272182184.png");
        this.sprWalletDeco = loadPng("endfield_top/bg_walletbar_2--cfe92272--7683125525266349835.png");
        this.sprItemAp = loadPng("endfield_top/item_ap--2524b69d--8210737671276829403.png");
        this.sprAddIcon = loadPng("endfield_top/add_icon--9ccf3f31---1112814828751202507.png");
        this.sprOptBtn = loadPng("endfield_top/ui_main_menu_option_btn--f73adebf--3893300319565043017.png");
        this.sprMailBtn = loadPng("endfield_top/ui_main_menu_mail_btn--3f046e4a--7938689179690466762.png");
        this.sprNoticeBtn = loadPng("endfield_top/ui_main_menu_notice_btn--d24f0b75---3349926942465696470.png");
        this.sprPrgsLine = loadPng("endfield_top/ui_main_menu_prgs_nml--74e2e627---5308766686816927031.png");
    }

    private Bitmap loadPng(String assetPath) {
        try (InputStream is = appCtx.getAssets().open(assetPath)) {
            return BitmapFactory.decodeStream(is);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public void resetDirty() {
        lastWeatherVer = -1L;
        lastBatterySig = Integer.MIN_VALUE;
        lastTopLeftSig = Integer.MIN_VALUE;
    }

    // ---- 1) Official Top-Left 3 Utility Buttons (⚙ ✉ ⚠) ----

    public void updateTopLeftIconsIfNeeded(boolean settingsActive) {
        int sig = settingsActive ? 1 : 0;
        if (sig == lastTopLeftSig) return;
        lastTopLeftSig = sig;
        renderOfficialTopIcon("desktop.top.gear", sprOptBtn, settingsActive, false);
        renderOfficialTopIcon("desktop.top.mail", sprMailBtn, false, true);
        renderOfficialTopIcon("desktop.top.alert", sprNoticeBtn, false, false);
    }

    private void renderOfficialTopIcon(String texId, Bitmap sprite, boolean activeGold, boolean showTopReticle) {
        Canvas c = iconCanvas;
        c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);

        // Authentic subtle Endfield '+' tactical reticle above middle Mail icon (exact in-game detail!)
        if (showTopReticle) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(3.2f);
            p.setColor(Color.argb(190, 224, 232, 242));
            c.drawLine(96f - 10f, 14f, 96f + 10f, 14f, p);
            c.drawLine(96f, 14f - 10f, 96f, 14f + 10f, p);
            p.setStyle(Paint.Style.FILL);
        }

        if (sprite != null) {
            // Preserve authentic game sprite aspect ratio cleanly centered with soft dark drop shadow
            float dstW = 140f;
            float dstH = dstW * (sprite.getHeight() / (float) Math.max(1, sprite.getWidth()));
            float l = (192f - dstW) * 0.5f;
            float t = 34f + (124f - dstH) * 0.5f;

            // Subtle dark shadow matching game's Shadow child
            p.setColorFilter(new PorterDuffColorFilter(Color.argb(155, 0, 0, 0), PorterDuff.Mode.SRC_IN));
            c.drawBitmap(sprite, null, new RectF(l + 4f, t + 6f, l + dstW + 4f, t + dstH + 6f), p);

            // Original crisp official Endfield icon sprite (tinted Endfield Gold when HUD Settings dial is active)
            p.setColorFilter(activeGold
                    ? new PorterDuffColorFilter(Color.rgb(255, 230, 0), PorterDuff.Mode.SRC_IN)
                    : null);
            c.drawBitmap(sprite, null, new RectF(l, t, l + dstW, t + dstH), p);
            p.setColorFilter(null);
        }

        // Authentic delicate underline hairline (ui_main_menu_prgs_nml) matching original game subtlety
        if (sprPrgsLine != null) {
            p.setColorFilter(new PorterDuffColorFilter(
                    activeGold ? Color.argb(235, 255, 230, 0) : Color.argb(105, 220, 228, 238),
                    PorterDuff.Mode.SRC_IN));
            c.drawBitmap(sprPrgsLine, null, new RectF(56f, 168f, 136f, 177f), p);
            p.setColorFilter(null);
        }

        uploadFlipped(texId, iconBmp, iconFlip);
    }

    // ---- 2) Official 9-Slice Endfield Wallet Capsule Helper (HUDAccountGauge.swift exact recipe!) ----

    /**
     * Draws exact original Endfield 9-slice wallet bar (bg_walletbar_1 tinted white=0.267, alpha=0.70
     * + bg_walletbar_2 deco tinted white=0.212, alpha=0.102) into dest RectF.
     */
    private void drawOfficialWalletCapsule(Canvas c, RectF dst, int extraTintColor) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        if (sprWalletBack != null) {
            // Exact HUDAccountGauge.swift crop (1, 1, 60, 50) & horizontal 3-part slice (border=29)
            p.setColorFilter(new PorterDuffColorFilter(
                    extraTintColor != 0 ? extraTintColor : Color.argb(198, 52, 56, 62), PorterDuff.Mode.SRC_IN));
            drawHorizontal3Slice(c, sprWalletBack, 1, 1, 60, 50, 29, dst, p);
        }
        if (sprWalletDeco != null) {
            p.setColorFilter(new PorterDuffColorFilter(Color.argb(65, 220, 228, 238), PorterDuff.Mode.SRC_IN));
            drawHorizontal3Slice(c, sprWalletDeco, 1, 1, 60, 50, 28, dst, p);
        }
        p.setColorFilter(null);
    }

    private static void drawHorizontal3Slice(Canvas c, Bitmap src, int sx, int sy, int sw, int sh,
                                             int borderPx, RectF dst, Paint p) {
        float scale = dst.height() / (float) sh;
        float capW = Math.min(dst.width() * 0.45f, borderPx * scale);

        // Left cap
        c.drawBitmap(src,
                new Rect(sx, sy, sx + borderPx, sy + sh),
                new RectF(dst.left, dst.top, dst.left + capW, dst.bottom), p);
        // Stretchable center band
        c.drawBitmap(src,
                new Rect(sx + borderPx, sy, sx + sw - borderPx, sy + sh),
                new RectF(dst.left + capW, dst.top, dst.right - capW, dst.bottom), p);
        // Right cap
        c.drawBitmap(src,
                new Rect(sx + sw - borderPx, sy, sx + sw, sy + sh),
                new RectF(dst.right - capW, dst.top, dst.right, dst.bottom), p);
    }

    // ---- 3) Top-Center Weather & Temperature Dual Capsules (Official Wallet Style) ----

    public void updateWeatherIfNeeded(HudWeatherService.WeatherSnapshot snap) {
        if (snap == null || snap.version == lastWeatherVer) return;
        lastWeatherVer = snap.version;
        renderWeatherBar(snap);
        uploadFlipped("desktop.top.weather", weatherBmp, weatherFlip);
    }

    private void renderWeatherBar(HudWeatherService.WeatherSnapshot snap) {
        Canvas c = weatherCanvas;
        c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);

        // Enlarged minimalist Arknights: Endfield Top Resource Pill Pair (1120 x 160):
        // Larger icons, bolder single-line readout, bright pure-white '+' refresh badge!
        float pillY0 = 20f;
        float pillY1 = 140f;
        float gap = 36f;
        float pillW = (1120f - 32f - gap) * 0.5f; // ~526px each

        RectF leftR = new RectF(16f, pillY0, 16f + pillW, pillY1);
        RectF rightR = new RectF(16f + pillW + gap, pillY0, 1104f, pillY1);

        int weatherIconRes = resolveWeatherIcon(snap.icon);
        int weatherIconTint = resolveWeatherTint(snap.icon);
        String condLabel = (snap.humidityPct >= 0 && snap.condition.length() <= 2)
                ? (snap.condition + "  " + snap.humidityPct + "%")
                : snap.condition;

        drawMinimalEndfieldTopPill(c, leftR, weatherIconRes, weatherIconTint, condLabel, snap.fetching, false);
        drawMinimalEndfieldTopPill(c, rightR, R.drawable.ic_hud_weather_temp, Color.rgb(255, 226, 36), snap.tempText, snap.fetching, true);
    }

    private void drawMinimalEndfieldTopPill(Canvas c, RectF r, int iconRes, int iconTint,
                                            String valueText, boolean loading, boolean isTemp) {
        // Real official Endfield 9-slice dark smoky wallet bar
        drawOfficialWalletCapsule(c, r, Color.argb(188, 26, 29, 35));

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);

        // Left: Larger bare crisp Endfield weather/temp silhouette with soft shadow
        float iconCx = r.left + 64f;
        float iconCy = r.centerY();
        int half = 36;
        Drawable sh = appCtx.getResources().getDrawable(iconRes, null);
        if (sh != null) {
            sh = sh.mutate();
            sh.setTint(Color.argb(140, 0, 0, 0));
            sh.setBounds(Math.round(iconCx - half + 2), Math.round(iconCy - half + 3),
                    Math.round(iconCx + half + 2), Math.round(iconCy + half + 3));
            sh.draw(c);
        }
        Drawable d = appCtx.getResources().getDrawable(iconRes, null);
        if (d != null) {
            d = d.mutate();
            d.setTint(iconTint);
            d.setBounds(Math.round(iconCx - half), Math.round(iconCy - half),
                    Math.round(iconCx + half), Math.round(iconCy + half));
            d.draw(c);
        }

        // Right: Bright Pure-White Circular '+' Badge
        float plusR = 29f;
        float plusCx = r.right - 52f;
        float plusCy = r.centerY();
        p.setStyle(Paint.Style.FILL);
        p.setColor(loading ? Color.rgb(255, 230, 0) : Color.rgb(245, 248, 252));
        c.drawCircle(plusCx, plusCy, plusR, p);

        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(6.5f);
        p.setStrokeCap(Paint.Cap.BUTT);
        p.setColor(Color.rgb(20, 22, 28));
        float arm = 14f;
        c.drawLine(plusCx - arm, plusCy, plusCx + arm, plusCy, p);
        c.drawLine(plusCx, plusCy - arm, plusCx, plusCy + arm, p);

        // Center: Larger single-line crisp Endfield bold white readout
        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        tp.setTextAlign(Paint.Align.CENTER);
        tp.setTypeface(Typeface.create(isTemp ? Typeface.MONOSPACE : Typeface.SANS_SERIF, Typeface.BOLD));
        tp.setTextSize(isTemp ? 60f : 50f);
        tp.setColor(Color.rgb(248, 250, 255));
        tp.setShadowLayer(6f, 0f, 2f, Color.argb(190, 0, 0, 0));
        float textCx = (r.left + 108f + (plusCx - plusR - 14f)) * 0.5f;
        c.drawText(valueText, textCx, r.centerY() + 20f, tp);
    }

    // ---- 4) Enlarged Upper-Left Mini Battery Widget: ◯━━━━━ with Live Charging Rate & Status ----

    public void updateBatteryIfNeeded(int batteryPct, boolean charging, float watts, boolean detailOpen) {
        int wTenth = Math.round(watts * 10f);
        int sig = (batteryPct * 100003) ^ (charging ? 7919 : 0) ^ (wTenth * 131) ^ (detailOpen ? 4099 : 0);
        if (sig == lastBatterySig) return;
        lastBatterySig = sig;
        renderCompactLollipopBattery(batteryPct, charging, watts, detailOpen);
        uploadFlipped("desktop.top.battery", batteryBmp, batteryFlip);
    }

    /**
     * Enlarged ◯━━━━━ Endfield Mini Battery Widget (680 x 188 -> 252 x 70):
     * - Left circular head (◯): bold Endfield Yellow progress ring + yellow power-cell glyph
     * - Right dark obsidian bar (━━━━━):
     *   - Hero bold "16 %"
     *   - Live charging status badge ("快充中" / "充能中" / "已充满" / "供电中" / "低电量")
     *   - Live charging / discharge power rate ("+4.3W" / "-3.2W")
     *   - Precision lower battery progress hairline
     */
    private void renderCompactLollipopBattery(int pct, boolean charging, float watts, boolean detailOpen) {
        Canvas c = batteryCanvas;
        c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);

        final int clampedPct = Math.max(0, Math.min(100, pct));
        final boolean lowBat = (clampedPct <= 20);
        final int yellow = lowBat ? Color.rgb(238, 46, 62) : Color.rgb(255, 232, 20);
        final float cy = 94f;
        final float ringCx = 92f;
        final float ringR = 72f;

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        // 1) Right dark obsidian horizontal bar extending cleanly out of circular head (◯━━━━━)
        float barTop = cy - 48f;
        float barBot = cy + 48f;
        float barLeft = ringCx;
        float barRight = 662f;
        RectF barR = new RectF(barLeft, barTop, barRight, barBot);
        float barRad = 48f;

        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(232, 22, 24, 29));
        c.drawRoundRect(barR, barRad, barRad, p);

        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(detailOpen ? 4.0f : (lowBat ? 3.0f : 2.4f));
        p.setColor(detailOpen
                ? (lowBat ? Color.argb(245, 242, 54, 70) : Color.argb(240, 255, 230, 0))
                : (lowBat ? Color.argb(185, 238, 46, 62) : Color.argb(92, 215, 224, 236)));
        c.drawRoundRect(barR, barRad, barRad, p);

        // Lower precision battery progress bar inside right bar
        float innerL = ringCx + ringR + 24f;
        float innerR = barRight - 36f;
        float progY = barBot - 15f;
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(46, 255, 255, 255));
        c.drawRoundRect(new RectF(innerL, progY, innerR, progY + 5.5f), 3f, 3f, p);
        p.setColor(yellow);
        float fillW = Math.max(12f, (innerR - innerL) * (clampedPct / 100f));
        c.drawRoundRect(new RectF(innerL, progY, innerL + fillW, progY + 5.5f), 3f, 3f, p);

        // 2) Left side of bar: Bold Percentage ("16 %")
        Paint tpNum = new Paint(Paint.ANTI_ALIAS_FLAG);
        tpNum.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        tpNum.setTextSize(66f);
        tpNum.setColor(lowBat ? Color.rgb(255, 86, 98) : Color.rgb(248, 250, 255));
        tpNum.setShadowLayer(5f, 0f, 2f, Color.argb(180, 0, 0, 0));

        Paint tpSym = new Paint(Paint.ANTI_ALIAS_FLAG);
        tpSym.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        tpSym.setTextSize(38f);
        tpSym.setColor(Color.argb(190, 188, 198, 214));

        String pctStr = String.valueOf(clampedPct);
        float wPct = tpNum.measureText(pctStr);
        float pctBase = cy + 16f;
        c.drawText(pctStr, innerL, pctBase, tpNum);
        c.drawText("%", innerL + wPct + 5f, pctBase - 2f, tpSym);

        // Subtle vertical divider between percentage and charging rate/status block
        float divX = innerL + Math.max(146f, wPct + 54f);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(72, 205, 216, 230));
        c.drawRect(divX, barTop + 18f, divX + 2.4f, barBot - 24f, p);

        // 3) Right side of bar: Centered Charging Status Badge (top) + Live Charging Rate (bottom)!
        float statLeft = divX + 16f;
        float statCx = (statLeft + innerR) * 0.5f;
        String statusText;
        int statusBg;
        int statusFg;
        if (charging) {
            if (clampedPct >= 100) {
                statusText = "已充满";
                statusBg = Color.rgb(66, 208, 138);
                statusFg = Color.rgb(14, 18, 22);
            } else if (lowBat) {
                statusText = "低电充能";
                statusBg = Color.rgb(224, 38, 56);
                statusFg = Color.WHITE;
            } else if (watts >= 15.0f) {
                statusText = "快充中";
                statusBg = Color.rgb(255, 226, 24);
                statusFg = Color.rgb(18, 20, 25);
            } else {
                statusText = "充能中";
                statusBg = Color.rgb(255, 226, 24);
                statusFg = Color.rgb(18, 20, 25);
            }
        } else if (lowBat) {
            statusText = "低电量";
            statusBg = Color.rgb(224, 38, 56);
            statusFg = Color.WHITE;
        } else {
            statusText = "供电中";
            statusBg = Color.argb(135, 68, 78, 92);
            statusFg = Color.rgb(232, 240, 250);
        }

        Paint sp = new Paint(Paint.ANTI_ALIAS_FLAG);
        sp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        sp.setTextSize(26f);
        sp.setTextAlign(Paint.Align.CENTER);
        float maxBadgeW = Math.max(96f, innerR - statLeft - 8f);
        float badgeW = Math.min(maxBadgeW, Math.max(122f, sp.measureText(statusText) + 38f));
        RectF badgeR = new RectF(statCx - badgeW * 0.5f, barTop + 12f, statCx + badgeW * 0.5f, barTop + 46f);
        p.setStyle(Paint.Style.FILL);
        p.setColor(statusBg);
        c.drawRoundRect(badgeR, 8f, 8f, p);
        sp.setColor(statusFg);
        c.drawText(statusText, badgeR.centerX(), badgeR.centerY() + 9f, sp);

        // Live Wattage / Charging Speed centered directly under status badge ("+4.3W" / "-2.8W")
        String rateText;
        if (watts >= 0.1f) {
            rateText = String.format(java.util.Locale.US, "%s%.1fW", charging ? "+" : "-", watts);
        } else {
            rateText = charging ? "USB 充能" : "待机供电";
        }
        Paint rp = new Paint(Paint.ANTI_ALIAS_FLAG);
        rp.setTextAlign(Paint.Align.CENTER);
        rp.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        rp.setTextSize(32f);
        rp.setColor(lowBat ? Color.rgb(255, 96, 108) : (charging ? Color.rgb(255, 232, 64) : Color.rgb(206, 218, 234)));
        c.drawText(rateText, statCx, barBot - 22f, rp);

        // 4) Left Oversized Circular Head (◯): Dark Obsidian Core + Bold Yellow Ring + Yellow Power-Cell Glyph!
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.rgb(20, 22, 27));
        c.drawCircle(ringCx, cy, ringR + 6f, p);

        RectF ringOval = new RectF(ringCx - ringR, cy - ringR, ringCx + ringR, cy + ringR);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(12.5f);
        p.setColor(Color.argb(62, 200, 210, 224));
        c.drawCircle(ringCx, cy, ringR, p);

        p.setColor(yellow);
        float sweep = Math.max(12f, 360f * (clampedPct / 100f));
        c.drawArc(ringOval, -90f, sweep, false, p);

        // Iconic Yellow Power-Cell Module inside circular head
        p.setStyle(Paint.Style.FILL);
        p.setColor(yellow);
        float bx0 = ringCx - 30f, by0 = cy - 29f, bx1 = ringCx + 19f, by1 = cy + 31f;
        c.drawRoundRect(new RectF(bx0, by0, bx1, by1), 8f, 8f, p);
        c.drawRoundRect(new RectF(bx1 + 5f, cy - 2f, bx1 + 19f, by1), 4f, 4f, p);
        p.setColor(Color.rgb(20, 22, 27));
        c.drawCircle(bx0 + 12f, by0 + 11f, 3.6f, p);
        c.drawCircle(bx1 - 12f, by0 + 11f, 3.6f, p);
        Path boltCut = new Path();
        float bcx = (bx0 + bx1) * 0.5f;
        float bcy = cy + 6f;
        boltCut.moveTo(bcx + 4f, bcy - 17f);
        boltCut.lineTo(bcx - 10f, bcy + 1f);
        boltCut.lineTo(bcx - 1f, bcy + 1f);
        boltCut.lineTo(bcx - 5f, bcy + 18f);
        boltCut.lineTo(bcx + 10f, bcy - 2f);
        boltCut.lineTo(bcx + 1f, bcy - 2f);
        boltCut.close();
        c.drawPath(boltCut, p);
    }

    private static int resolveWeatherIcon(HudWeatherService.IconKind kind) {
        switch (kind) {
            case SUN: return R.drawable.ic_hud_weather_sun;
            case PARTLY: return R.drawable.ic_hud_weather_partly;
            case CLOUD: return R.drawable.ic_hud_weather_cloud;
            case RAIN: return R.drawable.ic_hud_weather_rain;
            case THUNDER: return R.drawable.ic_hud_weather_thunder;
            case SNOW: return R.drawable.ic_hud_weather_snow;
            case FOG: return R.drawable.ic_hud_weather_fog;
            default: return R.drawable.ic_hud_weather_partly;
        }
    }

    private static int resolveWeatherTint(HudWeatherService.IconKind kind) {
        switch (kind) {
            case SUN:
            case PARTLY:
                return Color.rgb(255, 224, 42);
            case RAIN:
            case THUNDER:
                return Color.rgb(112, 198, 255);
            case SNOW:
                return Color.rgb(220, 240, 255);
            default:
                return Color.rgb(235, 240, 248);
        }
    }

    private void uploadFlipped(String texId, Bitmap bmp, byte[] flipBuf) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int bytes = w * h * 4;
        rawBuf.clear();
        rawBuf.limit(bytes);
        bmp.copyPixelsToBuffer(rawBuf);
        byte[] src = rawBuf.array();
        int stride = w * 4;
        for (int y = 0; y < h; y++) {
            System.arraycopy(src, y * stride, flipBuf, (h - 1 - y) * stride, stride);
        }
        NativeWatchBridge.nativeRegisterTexture(texId, w, h, flipBuf);
    }
}
