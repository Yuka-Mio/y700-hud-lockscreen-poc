package com.y700.hudlock.poc;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;

import java.nio.ByteBuffer;

/**
 * Renders crisp HiDPI RGBA8 (bottom-origin) textures for the original game's
 * top-right BannerNode (BREAKING NEWS announcement panel) and uploads them
 * directly into EndfieldHUD's native Vulkan SourceScene.
 */
public final class NativeWatchBannerArt {
    private NativeWatchBannerArt() {}

    public static void registerAll() {
        register("desktop.banner.bg", renderBannerFrame(760, 308));
        register("desktop.banner.news", renderNewsBar(468, 60));
        register("desktop.banner.prgs", renderProgressPill(380, 12));
    }

    private static void register(String id, Bitmap bmp) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        ByteBuffer raw = ByteBuffer.allocate(w * h * 4);
        bmp.copyPixelsToBuffer(raw);
        byte[] src = raw.array();
        // SourceScene::registerTexture expects bottom-origin straight RGBA8 rows
        byte[] flipped = new byte[src.length];
        int rowBytes = w * 4;
        for (int y = 0; y < h; y++) {
            int srcOff = y * rowBytes;
            int dstOff = (h - 1 - y) * rowBytes;
            System.arraycopy(src, srcOff, flipped, dstOff, rowBytes);
        }
        bmp.recycle();
        NativeWatchBridge.nativeRegisterTexture(id, w, h, flipped);
    }

    private static Bitmap renderBannerFrame(int w, int h) {
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        RectF outer = new RectF(10, 10, w - 10, h - 10);
        // Rich Endfield obsidian-to-amber industrial gradient inside the announcement card
        p.setStyle(Paint.Style.FILL);
        p.setShader(new LinearGradient(10, 10, w - 10, h - 10,
                new int[]{Color.argb(238, 22, 24, 30), Color.argb(238, 44, 38, 22), Color.argb(238, 16, 18, 22)},
                new float[]{0f, 0.62f, 1f}, Shader.TileMode.CLAMP));
        c.drawRoundRect(outer, 14, 14, p);
        p.setShader(null);

        c.save();
        Path clip = new Path();
        clip.addRoundRect(outer, 14, 14, Path.Direction.CW);
        c.clipPath(clip);

        // Subtle diagonal tactical grid lines
        p.setColor(Color.argb(26, 255, 232, 0));
        p.setStrokeWidth(2f);
        for (int x = -h; x < w + h; x += 38) {
            c.drawLine(x, h, x + h * 0.52f, 0, p);
        }

        // Glowing amber diagonal light slash on right half
        Path beam = new Path();
        beam.moveTo(w * 0.56f, 0);
        beam.lineTo(w * 0.86f, 0);
        beam.lineTo(w * 0.70f, h);
        beam.lineTo(w * 0.40f, h);
        beam.close();
        p.setShader(new LinearGradient(w * 0.42f, 0, w * 0.84f, h,
                Color.argb(110, 255, 214, 0), Color.argb(18, 255, 168, 0), Shader.TileMode.CLAMP));
        c.drawPath(beam, p);
        p.setShader(null);

        // Bold yellow diagonal accent stripe on left edge
        Path stripe = new Path();
        stripe.moveTo(10, 10);
        stripe.lineTo(36, 10);
        stripe.lineTo(18, h - 10);
        stripe.lineTo(10, h - 10);
        stripe.close();
        p.setColor(Color.rgb(255, 230, 0));
        c.drawPath(stripe, p);

        // Crisp tactical announcement typography
        p.setColor(Color.rgb(255, 230, 0));
        p.setTypeface(Typeface.MONOSPACE);
        p.setTextSize(22f);
        c.drawText("ENDFIELD INDUSTRIES // BULLETIN", 56f, 76f, p);

        p.setColor(Color.WHITE);
        p.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        p.setTextSize(52f);
        c.drawText("O.M.V. 帝江号 · 协议待机", 54f, 166f, p);

        p.setColor(Color.argb(215, 224, 228, 236));
        p.setTypeface(Typeface.MONOSPACE);
        p.setTextSize(24f);
        c.drawText("TALOS-II LINK ONLINE  ·  165Hz VULKAN", 56f, 234f, p);

        // Right-side tactical diamond mark
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(4f);
        p.setColor(Color.argb(210, 255, 230, 0));
        Path diamond = new Path();
        float dx = w - 82f, dy = h * 0.52f, dr = 38f;
        diamond.moveTo(dx, dy - dr);
        diamond.lineTo(dx + dr, dy);
        diamond.lineTo(dx, dy + dr);
        diamond.lineTo(dx - dr, dy);
        diamond.close();
        c.drawPath(diamond, p);

        c.restore();

        // Outer subtle golden border
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(3f);
        p.setColor(Color.argb(200, 255, 224, 26));
        c.drawRoundRect(outer, 14, 14, p);

        // Bright golden-yellow corner brackets
        p.setStrokeWidth(6f);
        p.setColor(Color.rgb(255, 232, 0));
        float bl = 42f;
        c.drawLine(10, 10 + bl, 10, 10, p);
        c.drawLine(10, 10, 10 + bl, 10, p);
        c.drawLine(w - 10 - bl, 10, w - 10, 10, p);
        c.drawLine(w - 10, 10, w - 10, 10 + bl, p);
        c.drawLine(10, h - 10 - bl, 10, h - 10, p);
        c.drawLine(10, h - 10, 10 + bl, h - 10, p);
        c.drawLine(w - 10 - bl, h - 10, w - 10, h - 10, p);
        c.drawLine(w - 10, h - 10, w - 10, h - 10 - bl, p);

        return bmp;
    }

    private static Bitmap renderNewsBar(int w, int h) {
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        // Dark angled pill tag matching Endfield's "BREAKING NEWS ■" header
        Path bg = new Path();
        bg.moveTo(0, 0);
        bg.lineTo(w - 18, 0);
        bg.lineTo(w, h);
        bg.lineTo(0, h);
        bg.close();
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(242, 18, 20, 24));
        c.drawPath(bg, p);

        // Left yellow vertical accent bar
        p.setColor(Color.rgb(255, 230, 0));
        c.drawRect(0, 0, 10, h, p);

        // Crisp "BREAKING NEWS" label
        p.setColor(Color.rgb(245, 247, 250));
        p.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        p.setTextSize(34f);
        p.setLetterSpacing(0.08f);
        c.drawText("BREAKING NEWS", 24f, h * 0.72f, p);

        // Red-orange status square indicator
        p.setColor(Color.rgb(255, 78, 42));
        c.drawRect(w - 58f, h * 0.30f, w - 34f, h * 0.70f, p);

        return bmp;
    }

    private static Bitmap renderBannerArtwork(int w, int h) {
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        // Rich Endfield obsidian-to-amber industrial gradient backdrop
        p.setShader(new LinearGradient(0, 0, w, h,
                new int[]{Color.rgb(26, 28, 34), Color.rgb(42, 38, 26), Color.rgb(18, 20, 24)},
                new float[]{0f, 0.58f, 1f}, Shader.TileMode.CLAMP));
        c.drawRoundRect(new RectF(0, 0, w, h), 10, 10, p);
        p.setShader(null);

        // Subtle technical diagonal grid lines
        p.setColor(Color.argb(28, 255, 232, 0));
        p.setStrokeWidth(2f);
        for (int x = -h; x < w + h; x += 36) {
            c.drawLine(x, h, x + h * 0.55f, 0, p);
        }

        // Right-side glowing amber geometric emblem / angled light beam
        Path beam = new Path();
        beam.moveTo(w * 0.54f, 0);
        beam.lineTo(w * 0.84f, 0);
        beam.lineTo(w * 0.68f, h);
        beam.lineTo(w * 0.38f, h);
        beam.close();
        p.setShader(new LinearGradient(w * 0.4f, 0, w * 0.82f, h,
                Color.argb(120, 255, 214, 0), Color.argb(24, 255, 168, 0), Shader.TileMode.CLAMP));
        c.drawPath(beam, p);
        p.setShader(null);

        // Bold yellow diagonal stripe on left edge
        Path stripe = new Path();
        stripe.moveTo(0, 0);
        stripe.lineTo(28, 0);
        stripe.lineTo(10, h);
        stripe.lineTo(0, h);
        stripe.close();
        p.setColor(Color.rgb(255, 230, 0));
        c.drawPath(stripe, p);

        // Top micro-tag
        p.setColor(Color.rgb(255, 230, 0));
        p.setTypeface(Typeface.MONOSPACE);
        p.setTextSize(20f);
        c.drawText("ENDFIELD INDUSTRIES // BULLETIN", 44f, 48f, p);

        // Main headline (crisp bold white)
        p.setColor(Color.WHITE);
        p.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        p.setTextSize(46f);
        c.drawText("O.M.V. 帝江号 · 协议待机", 42f, 128f, p);

        // Subtitle telemetry line
        p.setColor(Color.argb(210, 224, 228, 236));
        p.setTypeface(Typeface.MONOSPACE);
        p.setTextSize(22f);
        c.drawText("TALOS-II LINK ONLINE  ·  165Hz VULKAN", 44f, 184f, p);

        // Right corner geometric diamond badge
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(4f);
        p.setColor(Color.rgb(255, 230, 0));
        Path diamond = new Path();
        float dx = w - 74f, dy = h * 0.52f, dr = 36f;
        diamond.moveTo(dx, dy - dr);
        diamond.lineTo(dx + dr, dy);
        diamond.lineTo(dx, dy + dr);
        diamond.lineTo(dx - dr, dy);
        diamond.close();
        c.drawPath(diamond, p);

        // Crisp inner hairline border
        p.setStrokeWidth(2f);
        p.setColor(Color.argb(140, 255, 232, 0));
        c.drawRoundRect(new RectF(2, 2, w - 2, h - 2), 10, 10, p);

        return bmp;
    }

    private static Bitmap renderProgressPill(int w, int h) {
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        // 4 clean tactical page-indicator dashes (active yellow + 3 dim white)
        float segW = 74f, gap = 14f, x = 8f;
        for (int i = 0; i < 4; i++) {
            p.setColor(i == 0 ? Color.rgb(255, 230, 0) : Color.argb(95, 220, 226, 235));
            c.drawRoundRect(new RectF(x, 2f, x + segW, h - 2f), h / 2f, h / 2f, p);
            x += segW + gap;
        }
        return bmp;
    }
}
