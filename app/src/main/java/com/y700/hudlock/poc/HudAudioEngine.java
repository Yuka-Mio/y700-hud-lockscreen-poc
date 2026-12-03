package com.y700.hudlock.poc;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.AssetFileDescriptor;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.audiofx.LoudnessEnhancer;
import android.os.BatteryManager;
import android.os.SystemClock;
import android.util.Log;

/**
 * Multi-track preloaded Arknights: Endfield A.I.C. voice broadcast engine:
 * 1) Normal battery (> 20%) unlock:  "Entering CORE A.I.C. area"       (entering_core_aic_area.mp3)
 * 2) Low battery   (<= 20%) unlock:  "Alert. Insufficient power output" (alert_insufficient_power.m4a)
 * 3) Incoming HUD notification:      "Supplies have arrived"            (supplies_have_arrived.m4a)
 *
 * Each track is pre-prepared on the application context with Android LoudnessEnhancer DSP boost
 * (+12 dB clean speech boost with built-in soft limiter) for near-zero unlock/alert latency.
 */
public final class HudAudioEngine {
    private static final String TAG = "Y700_HUD_POC";
    private static final String HUD_PREFS_NAME = "y700_hud_prefs";
    private static final String PREF_VOICE_ENABLED = "unlock_voice";
    private static final int TARGET_GAIN_MB = 1200; // +12 dB clean speech boost with built-in soft limiter
    public static final int LOW_BATTERY_THRESHOLD_PCT = 20;
    private static final long NOTIFICATION_VOICE_COOLDOWN_MS = 3500L;

    private static Context appContext;
    private static final VoiceSlot slotNormalUnlock = new VoiceSlot(
            R.raw.entering_core_aic_area, "entering_core_aic_area");
    private static final VoiceSlot slotLowBatUnlock = new VoiceSlot(
            R.raw.alert_insufficient_power, "alert_insufficient_power");
    private static final VoiceSlot slotSuppliesNotice = new VoiceSlot(
            R.raw.supplies_have_arrived, "supplies_have_arrived");

    private static long lastPlayedNoticeSeq = -1L;
    private static long lastNoticePlayElapsedMs = 0L;

    private static final class VoiceSlot {
        final int resId;
        final String name;
        MediaPlayer player;
        LoudnessEnhancer loudnessEnhancer;
        volatile boolean loaded = false;

        VoiceSlot(int resId, String name) {
            this.resId = resId;
            this.name = name;
        }

        void prepareLocked(Context ctx) {
            if (ctx == null) return;
            long t0 = SystemClock.elapsedRealtime();
            releaseLocked();
            try {
                MediaPlayer mp = new MediaPlayer();
                mp.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build());
                try (AssetFileDescriptor afd = ctx.getResources().openRawResourceFd(resId)) {
                    if (afd == null) {
                        throw new IllegalStateException("openRawResourceFd returned null for " + name);
                    }
                    mp.setDataSource(afd.getFileDescriptor(), afd.getStartOffset(), afd.getLength());
                }
                mp.setVolume(1.0f, 1.0f);
                mp.setOnCompletionListener(m -> {
                    try {
                        m.seekTo(0);
                    } catch (Exception ignored) {}
                });
                mp.setOnErrorListener((m, what, extra) -> {
                    Log.e(TAG, "AUDIO_PLAYER_ERR voice=" + name + " what=" + what + " extra=" + extra);
                    loaded = false;
                    return true;
                });
                mp.prepare();
                try {
                    LoudnessEnhancer le = new LoudnessEnhancer(mp.getAudioSessionId());
                    le.setTargetGain(TARGET_GAIN_MB);
                    le.setEnabled(true);
                    loudnessEnhancer = le;
                    Log.i(TAG, "AUDIO_LOUDNESS_BOOST voice=" + name + " gainMb=" + TARGET_GAIN_MB
                            + " session=" + mp.getAudioSessionId());
                } catch (Exception leErr) {
                    Log.w(TAG, "AUDIO_LOUDNESS_UNAVAILABLE voice=" + name, leErr);
                }
                player = mp;
                loaded = true;
                long dt = SystemClock.elapsedRealtime() - t0;
                Log.i(TAG, "AUDIO_PRELOAD_READY voice=" + name + " durMs=" + mp.getDuration() + " loadMs=" + dt);
            } catch (Exception e) {
                loaded = false;
                Log.e(TAG, "AUDIO_PRELOAD_FAIL voice=" + name, e);
            }
        }

        void stopIfPlayingLocked() {
            if (player != null && loaded) {
                try {
                    if (player.isPlaying()) {
                        player.pause();
                        player.seekTo(0);
                    }
                } catch (Exception ignored) {}
            }
        }

        boolean isPlayingLocked() {
            if (player == null || !loaded) return false;
            try {
                return player.isPlaying();
            } catch (Exception ignored) {
                return false;
            }
        }

        void releaseLocked() {
            if (loudnessEnhancer != null) {
                try { loudnessEnhancer.release(); } catch (Exception ignored) {}
                loudnessEnhancer = null;
            }
            if (player != null) {
                try { player.release(); } catch (Exception ignored) {}
                player = null;
            }
            loaded = false;
        }
    }

    private HudAudioEngine() {}

    public static synchronized void init(Context context) {
        if (context != null && appContext == null) {
            appContext = context.getApplicationContext();
        }
        if (appContext == null) return;
        if (slotNormalUnlock.player == null || !slotNormalUnlock.loaded) {
            slotNormalUnlock.prepareLocked(appContext);
        }
        if (slotLowBatUnlock.player == null || !slotLowBatUnlock.loaded) {
            slotLowBatUnlock.prepareLocked(appContext);
        }
        if (slotSuppliesNotice.player == null || !slotSuppliesNotice.loaded) {
            slotSuppliesNotice.prepareLocked(appContext);
        }
    }

    public static int queryBatteryPct(Context ctx) {
        Context c = (ctx != null) ? ctx.getApplicationContext() : appContext;
        if (c == null) return -1;
        try {
            Intent bat = c.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (bat != null) {
                int level = bat.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = bat.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                if (level >= 0 && scale > 0) {
                    return Math.max(0, Math.min(100, (level * 100) / scale));
                }
            }
        } catch (Throwable ignored) {}
        return -1;
    }

    public static boolean isLowBattery(Context ctx) {
        int pct = queryBatteryPct(ctx);
        return pct >= 0 && pct <= LOW_BATTERY_THRESHOLD_PCT;
    }

    public static boolean isVoiceBroadcastEnabled(Context ctx) {
        Context c = (ctx != null) ? ctx.getApplicationContext() : appContext;
        if (c == null) return true;
        try {
            SharedPreferences sp = c.getSharedPreferences(HUD_PREFS_NAME, Context.MODE_PRIVATE);
            return sp.getBoolean(PREF_VOICE_ENABLED, true);
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static synchronized long playUnlock(long jsGestureElapsedHint) {
        return playUnlock(jsGestureElapsedHint, isLowBattery(appContext));
    }

    public static synchronized long playUnlock(long jsGestureElapsedHint, boolean lowBattery) {
        long tCallStart = SystemClock.elapsedRealtimeNanos();
        // Ensure unlock voice takes immediate priority without overlapping notification broadcast
        slotSuppliesNotice.stopIfPlayingLocked();
        VoiceSlot target = lowBattery ? slotLowBatUnlock : slotNormalUnlock;
        VoiceSlot other = lowBattery ? slotNormalUnlock : slotLowBatUnlock;
        other.stopIfPlayingLocked();

        long callUs = playSlotLocked(target, tCallStart,
                "lowBattery=" + lowBattery + " batteryPct=" + queryBatteryPct(appContext));
        if (callUs < 0L && lowBattery) {
            // Graceful fallback to normal unlock voice if low-battery slot ever failed to load
            callUs = playSlotLocked(slotNormalUnlock, tCallStart, "fallbackFromLowBat=true");
        }
        return callUs;
    }

    /**
     * Plays the official Arknights: Endfield A.I.C. "Supplies have arrived" broadcast
     * when a new notification arrives on the HUD lockscreen.
     * Deduplicated by noticeSeq and rate-limited by NOTIFICATION_VOICE_COOLDOWN_MS.
     */
    public static synchronized long playNotificationArrived(Context ctx, long noticeSeq) {
        if (ctx != null && appContext == null) {
            appContext = ctx.getApplicationContext();
        }
        if (!isVoiceBroadcastEnabled(appContext)) {
            return -1L;
        }
        if (noticeSeq > 0L && noticeSeq == lastPlayedNoticeSeq) {
            return -1L;
        }
        // Never interrupt an active unlock broadcast
        if (slotNormalUnlock.isPlayingLocked() || slotLowBatUnlock.isPlayingLocked()) {
            return -1L;
        }
        long now = SystemClock.elapsedRealtime();
        if (lastNoticePlayElapsedMs > 0L && (now - lastNoticePlayElapsedMs) < NOTIFICATION_VOICE_COOLDOWN_MS) {
            if (noticeSeq > 0L) lastPlayedNoticeSeq = noticeSeq;
            Log.i(TAG, "AUDIO_NOTICE_COOLDOWN_SKIP seq=" + noticeSeq
                    + " sinceMs=" + (now - lastNoticePlayElapsedMs));
            return -1L;
        }
        long tCallStart = SystemClock.elapsedRealtimeNanos();
        long callUs = playSlotLocked(slotSuppliesNotice, tCallStart, "seq=" + noticeSeq);
        if (callUs >= 0L) {
            if (noticeSeq > 0L) lastPlayedNoticeSeq = noticeSeq;
            lastNoticePlayElapsedMs = now;
        }
        return callUs;
    }

    private static long playSlotLocked(VoiceSlot slot, long tCallStart, String extraLog) {
        if (slot.player == null || !slot.loaded) {
            slot.prepareLocked(appContext);
        }
        if (slot.player != null && slot.loaded) {
            try {
                if (slot.player.isPlaying()) {
                    slot.player.pause();
                }
                slot.player.seekTo(0);
                slot.player.start();
                long callUs = (SystemClock.elapsedRealtimeNanos() - tCallStart) / 1000L;
                Log.i(TAG, "AUDIO_PLAY_TRIGGERED engine=MediaPlayer voice=" + slot.name
                        + " " + extraLog
                        + " durMs=" + slot.player.getDuration()
                        + " nativeCallUs=" + callUs);
                return callUs;
            } catch (Exception e) {
                Log.w(TAG, "AUDIO_PLAY_RETRY voice=" + slot.name, e);
                slot.prepareLocked(appContext);
                if (slot.player != null && slot.loaded) {
                    try {
                        slot.player.start();
                        long callUs = (SystemClock.elapsedRealtimeNanos() - tCallStart) / 1000L;
                        Log.i(TAG, "AUDIO_PLAY_TRIGGERED_RETRY engine=MediaPlayer voice=" + slot.name
                                + " " + extraLog
                                + " durMs=" + slot.player.getDuration()
                                + " nativeCallUs=" + callUs);
                        return callUs;
                    } catch (Exception ignored) {}
                }
            }
        }
        Log.w(TAG, "AUDIO_PLAY_SKIPPED voice=" + slot.name + " loaded=" + slot.loaded);
        return -1L;
    }

    public static boolean isLoaded() {
        return slotNormalUnlock.loaded && slotLowBatUnlock.loaded && slotSuppliesNotice.loaded;
    }
}
