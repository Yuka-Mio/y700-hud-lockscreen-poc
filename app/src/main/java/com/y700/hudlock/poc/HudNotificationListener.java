package com.y700.hudlock.poc;

import android.app.ActivityOptions;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Non-root Android NotificationListenerService that powers two HUD linkages:
 * 1) Real-time system notification carousel for the top-right BannerNode
 * 2) Real-time NetEase Cloud Music (com.netease.cloudmusic) MediaSession linkage
 *    for the bottom-left Admin/Character ID Card (album art, track info, progress, controls)
 */
public class HudNotificationListener extends NotificationListenerService {
    private static final String TAG = "Y700_HUD_NOTIFY";
    public static final String PKG_NETEASE = "com.netease.cloudmusic";

    public static final class NoticeItem {
        public final String key;
        public final String packageName;
        public final String appName;
        public final String title;
        public final String text;
        public final String timeStr;
        public final long postTime;
        public final Bitmap icon;
        public final int accentColor;
        public final PendingIntent contentIntent;

        public NoticeItem(String key, String pkg, String appName, String title, String text,
                          long postTime, Bitmap icon, int accentColor, PendingIntent contentIntent) {
            this.key = key;
            this.packageName = pkg;
            this.appName = appName;
            this.title = title;
            this.text = text;
            this.postTime = postTime;
            this.timeStr = new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(postTime));
            this.icon = icon;
            this.accentColor = accentColor;
            this.contentIntent = contentIntent;
        }
    }

    public static final class MediaSnapshot {
        public final boolean active;
        public final boolean isNetEase;
        public final boolean playing;
        public final String packageName;
        public final String sourceLabel;
        public final String title;
        public final String artist;
        public final String album;
        public final long durationMs;
        public final long positionMs;
        public final long positionTimestampMs;
        public final Bitmap albumArt;
        public final long artVersion;

        public MediaSnapshot(boolean active, boolean isNetEase, boolean playing, String pkg,
                             String sourceLabel, String title, String artist, String album,
                             long durationMs, long positionMs, long positionTimestampMs,
                             Bitmap albumArt, long artVersion) {
            this.active = active;
            this.isNetEase = isNetEase;
            this.playing = playing;
            this.packageName = pkg;
            this.sourceLabel = sourceLabel != null ? sourceLabel : (isNetEase ? "NETEASE CLOUD" : "MEDIA");
            this.title = title;
            this.artist = artist;
            this.album = album;
            this.durationMs = durationMs;
            this.positionMs = positionMs;
            this.positionTimestampMs = positionTimestampMs;
            this.albumArt = albumArt;
            this.artVersion = artVersion;
        }

        public long livePositionMs() {
            if (!active) return 0L;
            if (!playing) return Math.max(0L, positionMs);
            long elapsed = Math.max(0L, SystemClock.elapsedRealtime() - positionTimestampMs);
            long pos = positionMs + elapsed;
            return durationMs > 0 ? Math.min(durationMs, pos) : pos;
        }
    }

    private static final class SessionSlot {
        final String pkg;
        MediaController controller;
        MediaController.Callback callback;
        MediaSnapshot snapshot;
        Bitmap cachedArt;
        String lastFetchedArtUri = "";
        long lastPlayMs = 0L;
        long pausedSinceMs = 0L;

        SessionSlot(String pkg) {
            this.pkg = pkg;
        }
    }

    // Non-NetEase media sources (e.g. Bilibili video) auto-expire after being paused for 90s -> revert to NetEase only!
    public static final long NON_NETEASE_PAUSE_EXPIRE_MS = 90_000L;

    private static volatile HudNotificationListener instance;
    private static volatile boolean connected = false;
    private static final Object LOCK = new Object();
    private static List<NoticeItem> cachedNotices = Collections.emptyList();
    private static long noticesVersion = 0L;
    private static final Set<String> seenNoticeTokens = new HashSet<>();
    private static boolean initialNoticesSeeded = false;
    private static NoticeItem latestIncomingNotice = null;
    private static long latestIncomingSeq = 0L;

    private static final MediaSnapshot NETEASE_STANDBY = new MediaSnapshot(
            false, true, false, PKG_NETEASE, "NETEASE CLOUD",
            "网易云音乐", "轻点封面或播放键控制", "", 0L, 0L, 0L, null, 0L);
    private static final Map<String, SessionSlot> sessionSlots = new LinkedHashMap<>();
    private static final Map<String, Bitmap> cachedNotifArtByPkg = new LinkedHashMap<>();
    private static MediaSnapshot cachedMedia = NETEASE_STANDBY;
    private static List<MediaSnapshot> cachedMediaDeck = Collections.singletonList(NETEASE_STANDBY);
    private static long mediaVersion = 0L;
    private static long artVersionCounter = 0L;
    private static String lastPlayingTopPkg = "";
    private static long playingTopSeq = 0L;

    // Reversible lockscreen-only heads-up popup suppression state
    private static final Object SUPPRESS_LOCK = new Object();
    private static boolean popupSuppressedByHud = false;
    private static int savedInterruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALL;
    private static NotificationManager.Policy savedNotificationPolicy = null;

    /**
     * Suppresses Android floating heads-up notification popups (PEEK) strictly while HudLockActivity is visible,
     * while keeping Media (NetEase), Alarms, Calls, and our top-right Endfield HUD notification banner 100% active.
     * Immediately restores the user's original policy & interruption filter on unlock / pause / destroy.
     */
    public static void setLockscreenPopupSuppression(Context ctx, boolean suppress) {
        if (ctx == null) return;
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        if (nm == null) return;
        synchronized (SUPPRESS_LOCK) {
            if (suppress) {
                if (popupSuppressedByHud) return;
                if (!nm.isNotificationPolicyAccessGranted()) {
                    Log.w(TAG, "POPUP_SUPPRESS_SKIP no_policy_access");
                    return;
                }
                try {
                    int curFilter = nm.getCurrentInterruptionFilter();
                    // Respect user if they already manually enabled DND
                    if (curFilter != NotificationManager.INTERRUPTION_FILTER_ALL
                            && curFilter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN) {
                        Log.i(TAG, "POPUP_SUPPRESS_RESPECT_USER_DND curFilter=" + curFilter);
                        return;
                    }
                    savedInterruptionFilter = curFilter;
                    savedNotificationPolicy = nm.getNotificationPolicy();
                    int allowCategories = NotificationManager.Policy.PRIORITY_CATEGORY_ALARMS
                            | NotificationManager.Policy.PRIORITY_CATEGORY_MEDIA
                            | NotificationManager.Policy.PRIORITY_CATEGORY_SYSTEM
                            | NotificationManager.Policy.PRIORITY_CATEGORY_CALLS;
                    int suppressVisuals = NotificationManager.Policy.SUPPRESSED_EFFECT_PEEK
                            | NotificationManager.Policy.SUPPRESSED_EFFECT_FULL_SCREEN_INTENT;
                    NotificationManager.Policy hudPolicy = new NotificationManager.Policy(
                            allowCategories,
                            NotificationManager.Policy.PRIORITY_SENDERS_ANY,
                            NotificationManager.Policy.PRIORITY_SENDERS_ANY,
                            suppressVisuals);
                    nm.setNotificationPolicy(hudPolicy);
                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY);
                    popupSuppressedByHud = true;
                    Log.i(TAG, "POPUP_SUPPRESS_ON prevFilter=" + curFilter);
                } catch (Exception e) {
                    Log.w(TAG, "POPUP_SUPPRESS_ON_ERR", e);
                }
            } else {
                if (!popupSuppressedByHud) return;
                popupSuppressedByHud = false;
                try {
                    if (nm.isNotificationPolicyAccessGranted()) {
                        if (savedNotificationPolicy != null) {
                            nm.setNotificationPolicy(savedNotificationPolicy);
                        }
                        int restoreFilter = (savedInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_UNKNOWN)
                                ? NotificationManager.INTERRUPTION_FILTER_ALL
                                : savedInterruptionFilter;
                        nm.setInterruptionFilter(restoreFilter);
                        Log.i(TAG, "POPUP_SUPPRESS_RESTORED filter=" + restoreFilter);
                    }
                } catch (Exception e) {
                    Log.w(TAG, "POPUP_SUPPRESS_RESTORE_ERR", e);
                } finally {
                    savedNotificationPolicy = null;
                }
            }
        }
    }

    private MediaSessionManager mediaSessionManager;
    private ComponentName listenerComponent;

    private final MediaSessionManager.OnActiveSessionsChangedListener sessionsListener =
            this::syncAllMediaControllers;

    public static boolean isConnected() {
        return connected;
    }

    public static boolean isNotificationAccessEnabled(Context ctx) {
        try {
            String flat = Settings.Secure.getString(ctx.getContentResolver(), "enabled_notification_listeners");
            return flat != null && flat.contains(ctx.getPackageName());
        } catch (Exception e) {
            return false;
        }
    }

    public static long getNoticesVersion() {
        return noticesVersion;
    }

    public static List<NoticeItem> getNoticesSnapshot() {
        synchronized (LOCK) {
            return new ArrayList<>(cachedNotices);
        }
    }

    public static long getLatestIncomingSeq() {
        synchronized (LOCK) {
            return latestIncomingSeq;
        }
    }

    public static NoticeItem getLatestIncomingNotice() {
        synchronized (LOCK) {
            return latestIncomingNotice;
        }
    }

    /**
     * Jumps directly to the notification's target page via its PendingIntent (or falls back to launching the app).
     */
    public static boolean openNotice(Context ctx, NoticeItem item) {
        if (ctx == null || item == null) return false;
        if (item.contentIntent != null) {
            try {
                ActivityOptions opts = ActivityOptions.makeBasic();
                opts.setPendingIntentBackgroundActivityStartMode(
                        ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
                item.contentIntent.send(ctx, 0, null, null, null, null, opts.toBundle());
                Log.i(TAG, "NOTICE_OPEN_PENDING_INTENT pkg=" + item.packageName + " title=" + item.title);
                return true;
            } catch (Exception e) {
                Log.w(TAG, "NOTICE_PENDING_INTENT_ERR pkg=" + item.packageName, e);
            }
        }
        if (item.packageName != null && !item.packageName.isEmpty()) {
            try {
                Intent launch = ctx.getPackageManager().getLaunchIntentForPackage(item.packageName);
                if (launch != null) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                    ctx.startActivity(launch);
                    Log.i(TAG, "NOTICE_OPEN_APP_FALLBACK pkg=" + item.packageName);
                    return true;
                }
            } catch (Exception e) {
                Log.w(TAG, "NOTICE_APP_FALLBACK_ERR pkg=" + item.packageName, e);
            }
        }
        return false;
    }

    public static long getMediaVersion() {
        return mediaVersion;
    }

    public static long getPlayingTopSeq() {
        synchronized (LOCK) {
            return playingTopSeq;
        }
    }

    public static MediaSnapshot getMediaSnapshot() {
        synchronized (LOCK) {
            pruneExpiredPausedLocked(SystemClock.elapsedRealtime());
            return cachedMedia;
        }
    }

    /**
     * Returns the priority-ordered media deck:
     * 1) Actively playing sources first (most recently started on top, e.g., Bilibili while playing)
     * 2) NetEase Cloud Music as the default Tier-1 player (always present!)
     * 3) Recently paused non-NetEase sources (< 90s paused; auto-pruned afterwards so only NetEase remains)
     */
    public static List<MediaSnapshot> getMediaDeckSnapshot() {
        synchronized (LOCK) {
            pruneExpiredPausedLocked(SystemClock.elapsedRealtime());
            return new ArrayList<>(cachedMediaDeck);
        }
    }

    private static boolean pruneExpiredPausedLocked(long nowMs) {
        boolean removedAny = false;
        java.util.Iterator<Map.Entry<String, SessionSlot>> it = sessionSlots.entrySet().iterator();
        while (it.hasNext()) {
            SessionSlot slot = it.next().getValue();
            if (PKG_NETEASE.equals(slot.pkg)) continue;
            if (slot.snapshot != null && !slot.snapshot.playing
                    && slot.pausedSinceMs > 0L
                    && (nowMs - slot.pausedSinceMs) >= NON_NETEASE_PAUSE_EXPIRE_MS) {
                if (slot.controller != null && slot.callback != null) {
                    try { slot.controller.unregisterCallback(slot.callback); } catch (Exception ignored) {}
                }
                it.remove();
                removedAny = true;
                Log.i(TAG, "MEDIA_PAUSED_EXPIRED pkg=" + slot.pkg);
            }
        }
        if (removedAny) {
            rebuildMediaDeckLocked();
        }
        return removedAny;
    }

    private static void rebuildMediaDeckLocked() {
        List<SessionSlot> playingList = new ArrayList<>();
        SessionSlot netEasePaused = null;
        List<SessionSlot> otherPaused = new ArrayList<>();

        for (SessionSlot slot : sessionSlots.values()) {
            if (slot.snapshot == null) continue;
            if (slot.snapshot.playing) {
                playingList.add(slot);
            } else if (PKG_NETEASE.equals(slot.pkg)) {
                netEasePaused = slot;
            } else {
                otherPaused.add(slot);
            }
        }
        // Most recently playing source sits at index 0 (top of deck!)
        Collections.sort(playingList, (a, b) -> Long.compare(b.lastPlayMs, a.lastPlayMs));
        Collections.sort(otherPaused, (a, b) -> Long.compare(b.lastPlayMs, a.lastPlayMs));

        List<MediaSnapshot> deck = new ArrayList<>();
        boolean hasNetEaseInDeck = false;
        for (SessionSlot s : playingList) {
            deck.add(s.snapshot);
            if (PKG_NETEASE.equals(s.pkg)) hasNetEaseInDeck = true;
        }
        if (netEasePaused != null) {
            deck.add(netEasePaused.snapshot);
            hasNetEaseInDeck = true;
        }
        for (SessionSlot s : otherPaused) {
            deck.add(s.snapshot);
        }
        if (!hasNetEaseInDeck) {
            // Always keep NetEase Cloud Music as the Tier-1 base card so user can swipe back to it anytime!
            deck.add(NETEASE_STANDBY);
        }

        cachedMediaDeck = deck;
        cachedMedia = deck.get(0);
        mediaVersion++;

        // Notify UI to smoothly flip to index 0 whenever a new source starts actively playing!
        String newTopPlayingPkg = (!playingList.isEmpty()) ? playingList.get(0).pkg : "";
        if (!newTopPlayingPkg.isEmpty() && !newTopPlayingPkg.equals(lastPlayingTopPkg)) {
            playingTopSeq++;
        }
        lastPlayingTopPkg = newTopPlayingPkg;
    }

    private static MediaController resolveControllerLocked(String targetPkg) {
        if (targetPkg != null && !targetPkg.isEmpty()) {
            SessionSlot s = sessionSlots.get(targetPkg);
            if (s != null && s.controller != null) return s.controller;
        }
        if (!cachedMediaDeck.isEmpty()) {
            SessionSlot s = sessionSlots.get(cachedMediaDeck.get(0).packageName);
            if (s != null && s.controller != null) return s.controller;
        }
        SessionSlot ne = sessionSlots.get(PKG_NETEASE);
        return ne != null ? ne.controller : null;
    }

    public static void togglePlayPause(Context ctx) {
        togglePlayPause(ctx, null);
    }

    public static void togglePlayPause(Context ctx, String targetPkg) {
        MediaController mc;
        synchronized (LOCK) {
            mc = resolveControllerLocked(targetPkg);
        }
        if (mc != null) {
            try {
                PlaybackState ps = mc.getPlaybackState();
                boolean playing = ps != null && ps.getState() == PlaybackState.STATE_PLAYING;
                if (playing) {
                    mc.getTransportControls().pause();
                } else {
                    mc.getTransportControls().play();
                }
                Log.i(TAG, "MEDIA_TOGGLE playing=" + !playing + " pkg=" + mc.getPackageName());
                return;
            } catch (Exception e) {
                Log.w(TAG, "MEDIA_TOGGLE_ERR", e);
            }
        }
        // Fallback: open target app (default NetEase Cloud Music) if no active session
        try {
            String fallbackPkg = (targetPkg != null && !targetPkg.isEmpty()) ? targetPkg : PKG_NETEASE;
            Intent launch = ctx.getPackageManager().getLaunchIntentForPackage(fallbackPkg);
            if (launch == null) launch = ctx.getPackageManager().getLaunchIntentForPackage(PKG_NETEASE);
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(launch);
            }
        } catch (Exception ignored) {}
    }

    public static void skipNext() {
        skipNext(null);
    }

    public static void skipNext(String targetPkg) {
        MediaController mc;
        synchronized (LOCK) {
            mc = resolveControllerLocked(targetPkg);
        }
        if (mc != null) {
            try {
                mc.getTransportControls().skipToNext();
                Log.i(TAG, "MEDIA_NEXT pkg=" + mc.getPackageName());
            } catch (Exception e) {
                Log.w(TAG, "MEDIA_NEXT_ERR", e);
            }
        }
    }

    public static void skipPrevious() {
        skipPrevious(null);
    }

    public static void skipPrevious(String targetPkg) {
        MediaController mc;
        synchronized (LOCK) {
            mc = resolveControllerLocked(targetPkg);
        }
        if (mc != null) {
            try {
                mc.getTransportControls().skipToPrevious();
            } catch (Exception ignored) {}
        }
    }

    /**
     * Returns [volumeType, volumeControlType, currentVol, maxVol] for a specific media app session if available.
     * For remote/cast/independent-volume sessions, maxVol > 0 and setSessionVolume() adjusts that app directly.
     */
    public static int[] getSessionVolumeInfo(String targetPkg) {
        MediaController mc;
        synchronized (LOCK) {
            SessionSlot s = (targetPkg != null) ? sessionSlots.get(targetPkg) : null;
            mc = (s != null) ? s.controller : null;
        }
        if (mc != null) {
            try {
                MediaController.PlaybackInfo pi = mc.getPlaybackInfo();
                if (pi != null) {
                    return new int[]{
                            pi.getPlaybackType(),
                            pi.getVolumeControl(),
                            pi.getCurrentVolume(),
                            pi.getMaxVolume()
                    };
                }
            } catch (Throwable ignored) {}
        }
        return null;
    }

    public static boolean setSessionVolume(String targetPkg, int targetVol) {
        MediaController mc;
        synchronized (LOCK) {
            SessionSlot s = (targetPkg != null) ? sessionSlots.get(targetPkg) : null;
            mc = (s != null) ? s.controller : null;
        }
        if (mc != null) {
            try {
                MediaController.PlaybackInfo pi = mc.getPlaybackInfo();
                if (pi != null && pi.getMaxVolume() > 0) {
                    int clamped = Math.max(0, Math.min(pi.getMaxVolume(), targetVol));
                    mc.setVolumeTo(clamped, 0);
                    return true;
                }
            } catch (Throwable ignored) {}
        }
        return false;
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        instance = this;
        connected = true;
        listenerComponent = new ComponentName(this, HudNotificationListener.class);
        Log.i(TAG, "NOTIFICATION_LISTENER_CONNECTED");
        refreshAllNotifications(null);
        setupMediaSessionListener();
    }

    @Override
    public void onListenerDisconnected() {
        connected = false;
        teardownMediaSessionListener();
        if (instance == this) instance = null;
        Log.i(TAG, "NOTIFICATION_LISTENER_DISCONNECTED");
        super.onListenerDisconnected();
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        String postedKey = (sbn != null && sbn.getKey() != null) ? sbn.getKey() : null;
        refreshAllNotifications(postedKey);
        // Also poke media sessions when any media player notification posts
        if (sbn != null && mediaSessionManager != null) {
            String p = sbn.getPackageName();
            if (PKG_NETEASE.equals(p) || (p != null && (p.contains("bilibili") || p.contains("music") || p.contains("video")))) {
                try {
                    syncAllMediaControllers(mediaSessionManager.getActiveSessions(listenerComponent));
                } catch (Exception ignored) {}
            }
        }
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        refreshAllNotifications(null);
    }

    private void setupMediaSessionListener() {
        try {
            mediaSessionManager = (MediaSessionManager) getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (mediaSessionManager != null) {
                mediaSessionManager.addOnActiveSessionsChangedListener(sessionsListener, listenerComponent);
                syncAllMediaControllers(mediaSessionManager.getActiveSessions(listenerComponent));
            }
        } catch (Exception e) {
            Log.w(TAG, "MEDIA_SESSION_SETUP_ERR", e);
        }
    }

    private void teardownMediaSessionListener() {
        try {
            if (mediaSessionManager != null) {
                mediaSessionManager.removeOnActiveSessionsChangedListener(sessionsListener);
            }
        } catch (Exception ignored) {}
        synchronized (LOCK) {
            for (SessionSlot slot : sessionSlots.values()) {
                if (slot.controller != null && slot.callback != null) {
                    try { slot.controller.unregisterCallback(slot.callback); } catch (Exception ignored) {}
                }
            }
            sessionSlots.clear();
            rebuildMediaDeckLocked();
        }
    }

    private void syncAllMediaControllers(List<MediaController> controllers) {
        Set<String> alivePkgs = new HashSet<>();
        List<MediaController> toRefresh = new ArrayList<>();
        synchronized (LOCK) {
            if (controllers != null) {
                for (MediaController mc : controllers) {
                    if (mc == null || mc.getPackageName() == null || mc.getPackageName().isEmpty()) continue;
                    String pkg = mc.getPackageName();
                    if (!alivePkgs.add(pkg)) continue; // Keep first (highest priority) session per package
                    SessionSlot slot = sessionSlots.get(pkg);
                    if (slot == null) {
                        slot = new SessionSlot(pkg);
                        sessionSlots.put(pkg, slot);
                    }
                    if (slot.controller != mc) {
                        if (slot.controller != null && slot.callback != null) {
                            try { slot.controller.unregisterCallback(slot.callback); } catch (Exception ignored) {}
                        }
                        slot.controller = mc;
                        final String boundPkg = pkg;
                        final MediaController boundMc = mc;
                        slot.callback = new MediaController.Callback() {
                            @Override
                            public void onPlaybackStateChanged(PlaybackState state) {
                                refreshControllerSlot(boundPkg, boundMc, false);
                            }
                            @Override
                            public void onMetadataChanged(MediaMetadata metadata) {
                                refreshControllerSlot(boundPkg, boundMc, true);
                            }
                            @Override
                            public void onSessionDestroyed() {
                                if (mediaSessionManager != null && listenerComponent != null) {
                                    try {
                                        syncAllMediaControllers(mediaSessionManager.getActiveSessions(listenerComponent));
                                    } catch (Exception ignored) {}
                                }
                            }
                        };
                        try { mc.registerCallback(slot.callback); } catch (Exception ignored) {}
                        Log.i(TAG, "MEDIA_SLOT_BOUND pkg=" + pkg);
                    }
                    toRefresh.add(mc);
                }
            }
            // Remove destroyed sessions
            java.util.Iterator<Map.Entry<String, SessionSlot>> it = sessionSlots.entrySet().iterator();
            while (it.hasNext()) {
                SessionSlot s = it.next().getValue();
                if (!alivePkgs.contains(s.pkg)) {
                    if (s.controller != null && s.callback != null) {
                        try { s.controller.unregisterCallback(s.callback); } catch (Exception ignored) {}
                    }
                    it.remove();
                }
            }
            if (toRefresh.isEmpty()) {
                rebuildMediaDeckLocked();
            }
        }
        for (MediaController mc : toRefresh) {
            refreshControllerSlot(mc.getPackageName(), mc, true);
        }
    }

    private String resolveMediaSourceLabel(String pkg) {
        if (PKG_NETEASE.equals(pkg)) return "NETEASE CLOUD";
        if (pkg != null && pkg.contains("bilibili")) return "BILIBILI";
        if (pkg != null && pkg.contains("qqmusic")) return "QQ MUSIC";
        if (pkg != null && pkg.contains("kugou")) return "KUGOU MUSIC";
        if (pkg != null && pkg.contains("youtube")) return "YOUTUBE";
        try {
            String appName = resolveAppName(getPackageManager(), pkg);
            if (appName != null && !appName.isEmpty()) return appName.toUpperCase(Locale.ROOT);
        } catch (Exception ignored) {}
        return "MEDIA";
    }

    private void refreshControllerSlot(String pkg, MediaController controller, boolean artChanged) {
        if (controller == null || pkg == null || pkg.isEmpty()) return;
        try {
            boolean isNetEase = PKG_NETEASE.equals(pkg);
            MediaMetadata meta = controller.getMetadata();
            PlaybackState state = controller.getPlaybackState();
            boolean playing = state != null && state.getState() == PlaybackState.STATE_PLAYING;
            long pos = state != null ? Math.max(0L, state.getPosition()) : 0L;
            long ts = SystemClock.elapsedRealtime();

            String title = "";
            String artist = "";
            String album = "";
            long dur = 0L;
            Bitmap art = null;
            String artUri = "";
            if (meta != null) {
                title = safeStr(meta.getString(MediaMetadata.METADATA_KEY_TITLE));
                artist = safeStr(meta.getString(MediaMetadata.METADATA_KEY_ARTIST));
                if (artist.isEmpty()) artist = safeStr(meta.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST));
                album = safeStr(meta.getString(MediaMetadata.METADATA_KEY_ALBUM));
                dur = Math.max(0L, meta.getLong(MediaMetadata.METADATA_KEY_DURATION));
                art = meta.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
                if (art == null) art = meta.getBitmap(MediaMetadata.METADATA_KEY_ART);
                if (art == null) art = meta.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
                artUri = safeStr(meta.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI));
                if (artUri.isEmpty()) artUri = safeStr(meta.getString(MediaMetadata.METADATA_KEY_ART_URI));
                if (artUri.isEmpty()) artUri = safeStr(meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI));
            }
            if (art == null && !artUri.isEmpty()) {
                art = loadArtFromUriSyncIfLocal(artUri);
            }
            synchronized (LOCK) {
                if (art == null) {
                    Bitmap notifArt = cachedNotifArtByPkg.get(pkg);
                    if (notifArt != null && !notifArt.isRecycled()) {
                        art = notifArt;
                    }
                }
            }
            if (art != null && !art.isRecycled()) {
                art = art.copy(Bitmap.Config.ARGB_8888, false);
            }

            String srcLabel = resolveMediaSourceLabel(pkg);
            String fetchUrlToStart = null;
            synchronized (LOCK) {
                SessionSlot slot = sessionSlots.get(pkg);
                if (slot == null) return;
                if (art != null) {
                    slot.cachedArt = art;
                    artVersionCounter++;
                } else if (artChanged) {
                    artVersionCounter++;
                }
                if (art == null && (artUri.startsWith("http://") || artUri.startsWith("https://"))
                        && !artUri.equals(slot.lastFetchedArtUri)) {
                    slot.lastFetchedArtUri = artUri;
                    fetchUrlToStart = artUri;
                }
                if (playing) {
                    slot.lastPlayMs = ts;
                    slot.pausedSinceMs = 0L;
                } else if (!isNetEase) {
                    if (slot.pausedSinceMs == 0L) {
                        slot.pausedSinceMs = ts;
                    }
                }
                Bitmap finalArt = slot.cachedArt;
                slot.snapshot = new MediaSnapshot(
                        !title.isEmpty() || playing || isNetEase,
                        isNetEase,
                        playing,
                        pkg,
                        srcLabel,
                        title.isEmpty() ? (isNetEase ? "网易云音乐 · 待机" : srcLabel + " 播放中") : title,
                        artist.isEmpty() ? srcLabel : artist,
                        album,
                        dur,
                        pos,
                        ts,
                        finalArt,
                        artVersionCounter
                );
                pruneExpiredPausedLocked(ts);
                rebuildMediaDeckLocked();
            }

            if (fetchUrlToStart != null) {
                final String targetPkg = pkg;
                final String targetUri = fetchUrlToStart;
                new Thread(() -> fetchHttpAlbumArt(targetPkg, targetUri), "MediaArtFetch").start();
            }
        } catch (Exception e) {
            Log.w(TAG, "MEDIA_SNAPSHOT_ERR", e);
        }
    }

    private Bitmap loadArtFromUriSyncIfLocal(String uriStr) {
        try {
            if (uriStr.startsWith("content://") || uriStr.startsWith("file://")) {
                try (InputStream is = getContentResolver().openInputStream(Uri.parse(uriStr))) {
                    if (is != null) return BitmapFactory.decodeStream(is);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "ART_URI_LOCAL_ERR", e);
        }
        return null;
    }

    private void fetchHttpAlbumArt(String pkg, String urlStr) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(4000);
            try (InputStream is = conn.getInputStream()) {
                Bitmap bmp = BitmapFactory.decodeStream(is);
                if (bmp != null) {
                    Bitmap copy = bmp.copy(Bitmap.Config.ARGB_8888, false);
                    synchronized (LOCK) {
                        SessionSlot slot = sessionSlots.get(pkg);
                        if (slot != null && slot.snapshot != null) {
                            artVersionCounter++;
                            slot.cachedArt = copy;
                            MediaSnapshot s = slot.snapshot;
                            slot.snapshot = new MediaSnapshot(
                                    s.active, s.isNetEase, s.playing,
                                    s.packageName, s.sourceLabel, s.title, s.artist,
                                    s.album, s.durationMs, s.positionMs,
                                    s.positionTimestampMs, copy, artVersionCounter);
                            rebuildMediaDeckLocked();
                        }
                    }
                    Log.i(TAG, "MEDIA_ART_HTTP_LOADED pkg=" + pkg + " " + copy.getWidth() + "x" + copy.getHeight());
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "ART_HTTP_ERR", e);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private Bitmap iconToBitmap(Icon icon) {
        if (icon == null) return null;
        try {
            Drawable d = icon.loadDrawable(this);
            if (d == null) return null;
            if (d instanceof BitmapDrawable && ((BitmapDrawable) d).getBitmap() != null) {
                return ((BitmapDrawable) d).getBitmap();
            }
            int w = Math.max(1, d.getIntrinsicWidth());
            int h = Math.max(1, d.getIntrinsicHeight());
            Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas cv = new Canvas(b);
            d.setBounds(0, 0, w, h);
            d.draw(cv);
            return b;
        } catch (Exception e) {
            return null;
        }
    }

    private final Map<String, Bitmap> appIconCache = new LinkedHashMap<>();

    private Bitmap resolveAppIcon(PackageManager pm, String pkg) {
        if (pkg == null) return null;
        synchronized (appIconCache) {
            if (appIconCache.containsKey(pkg)) return appIconCache.get(pkg);
        }
        try {
            Drawable d = pm.getApplicationIcon(pkg);
            if (d != null) {
                int sz = 128;
                Bitmap b = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888);
                Canvas cv = new Canvas(b);
                d.setBounds(0, 0, sz, sz);
                d.draw(cv);
                synchronized (appIconCache) {
                    appIconCache.put(pkg, b);
                }
                return b;
            }
        } catch (Exception ignored) {}
        return null;
    }

    private static int sampleAccentColor(Bitmap bmp, int fallbackColor) {
        if (bmp == null || bmp.isRecycled()) return fallbackColor;
        try {
            int w = bmp.getWidth(), h = bmp.getHeight();
            long rSum = 0, gSum = 0, bSum = 0, wSum = 0;
            int stepX = Math.max(1, w / 8);
            int stepY = Math.max(1, h / 8);
            for (int y = stepY / 2; y < h; y += stepY) {
                for (int x = stepX / 2; x < w; x += stepX) {
                    int px = bmp.getPixel(x, y);
                    int a = (px >>> 24) & 0xFF;
                    if (a < 140) continue;
                    int r = (px >>> 16) & 0xFF;
                    int g = (px >>> 8) & 0xFF;
                    int b = px & 0xFF;
                    int max = Math.max(r, Math.max(g, b));
                    int min = Math.min(r, Math.min(g, b));
                    int sat = max - min;
                    // Favor vibrant icon pixels over flat white/black edges
                    int weight = (sat > 24 && max > 40) ? (sat + 30) : 4;
                    rSum += (long) r * weight;
                    gSum += (long) g * weight;
                    bSum += (long) b * weight;
                    wSum += weight;
                }
            }
            if (wSum > 0) {
                int r = (int) Math.min(255, Math.max(80, rSum / wSum));
                int g = (int) Math.min(255, Math.max(80, gSum / wSum));
                int b = (int) Math.min(255, Math.max(80, bSum / wSum));
                return (0xFF << 24) | (r << 16) | (g << 8) | b;
            }
        } catch (Exception ignored) {}
        return fallbackColor;
    }

    private void refreshAllNotifications(String newlyPostedKey) {
        try {
            StatusBarNotification[] active = getActiveNotifications();
            if (active == null) return;
            PackageManager pm = getPackageManager();
            Map<String, NoticeItem> dedup = new LinkedHashMap<>();
            List<StatusBarNotification> sorted = new ArrayList<>();
            Collections.addAll(sorted, active);
            sorted.sort((a, b) -> Long.compare(b.getPostTime(), a.getPostTime()));

            NoticeItem freshMatch = null;
            for (StatusBarNotification sbn : sorted) {
                if (sbn == null) continue;
                String pkg = sbn.getPackageName();
                if (pkg == null || pkg.equals(getPackageName())) continue;
                Notification n = sbn.getNotification();
                if (n == null) continue;
                Bundle extras = n.extras;

                // Capture NetEase media notification LargeIcon as fallback album cover art,
                // and exclude media playback transport cards from the top-right message banner!
                boolean isMediaTransport = (extras != null && extras.containsKey(Notification.EXTRA_MEDIA_SESSION))
                        || Notification.CATEGORY_TRANSPORT.equals(n.category);
                if (isMediaTransport || (PKG_NETEASE.equals(pkg) && sbn.isOngoing())) {
                    if (n.getLargeIcon() != null && pkg != null) {
                        Bitmap b = iconToBitmap(n.getLargeIcon());
                        if (b != null) {
                            MediaController mc = null;
                            synchronized (LOCK) {
                                cachedNotifArtByPkg.put(pkg, b);
                                SessionSlot s = sessionSlots.get(pkg);
                                if (s != null) mc = s.controller;
                            }
                            if (mc != null) refreshControllerSlot(pkg, mc, true);
                        }
                    }
                    continue;
                }
                if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) continue;
                if (sbn.isOngoing() && Notification.CATEGORY_SERVICE.equals(n.category)) continue;
                // Filter noisy system/USB debugging/IME ongoing status notifications from the HUD carousel
                if ("android".equals(pkg) || "com.android.systemui".equals(pkg) || "com.android.settings".equals(pkg)) {
                    if (sbn.isOngoing() || (n.flags & Notification.FLAG_NO_CLEAR) != 0) continue;
                }

                if (extras == null) continue;
                CharSequence csTitle = extras.getCharSequence(Notification.EXTRA_TITLE);
                CharSequence csText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT);
                if (csText == null || csText.length() == 0) csText = extras.getCharSequence(Notification.EXTRA_TEXT);
                String title = csTitle != null ? csTitle.toString().trim() : "";
                String text = csText != null ? csText.toString().trim() : "";

                // Direct linkage with built-in system Weather app notifications (ZUI / Lenovo Weather)
                if (pkg != null && pkg.toLowerCase(Locale.ROOT).contains("weather")) {
                    HudWeatherService.ingestSystemWeatherText(title + " " + text);
                    if (sbn.isOngoing()) continue; // Don't clutter notice carousel with ongoing weather bar
                }

                // Unfold WeChat (com.tencent.mm) InboxStyle / MessagingStyle lines to catch We校园 & Mini Program service notices!
                if ("com.tencent.mm".equals(pkg)) {
                    CharSequence[] lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
                    if (lines != null && lines.length > 0) {
                        String preferredLine = null;
                        for (int li = lines.length - 1; li >= 0; li--) {
                            String ln = lines[li] != null ? lines[li].toString().trim() : "";
                            if (ln.isEmpty()) continue;
                            if (ln.contains("We校园") || ln.contains("服务通知") || ln.contains("上课提醒") || ln.contains("课表") || ln.contains("考试")) {
                                preferredLine = ln;
                                break;
                            }
                            if (preferredLine == null) preferredLine = ln;
                        }
                        if (preferredLine != null) {
                            int sep = preferredLine.indexOf(':');
                            if (sep < 0) sep = preferredLine.indexOf('：');
                            if (sep > 0 && sep < preferredLine.length() - 1) {
                                title = preferredLine.substring(0, sep).trim();
                                text = preferredLine.substring(sep + 1).trim();
                            } else {
                                text = preferredLine;
                            }
                        }
                    }
                }

                if (title.isEmpty() && text.isEmpty()) continue;
                if (title.contains("USB 调试") || title.contains("USB debugging") || title.contains("正在通过 USB") || title.contains("选择输入法")) continue;

                String appName = resolveAppName(pm, pkg);
                boolean isWeCampus = "com.tencent.mm".equals(pkg)
                        && (title.contains("We校园") || text.contains("We校园") || title.contains("服务通知")
                        || text.contains("上课提醒") || text.contains("课表提醒"));
                if (isWeCampus) {
                    appName = (title.contains("We校园") || text.contains("We校园")) ? "WE校园" : "微信小程序";
                }
                String dedupKey = pkg + "|" + title + "|" + text;
                if (!dedup.containsKey(dedupKey)) {
                    Bitmap noticeIcon = null;
                    if (n.getLargeIcon() != null) {
                        noticeIcon = iconToBitmap(n.getLargeIcon());
                    }
                    if (noticeIcon == null) {
                        noticeIcon = resolveAppIcon(pm, pkg);
                    }
                    int fallbackAccent = n.color != 0 ? (0xFF000000 | n.color) : 0xFFFFD429;
                    int accent = sampleAccentColor(noticeIcon, fallbackAccent);
                    NoticeItem item = new NoticeItem(
                            sbn.getKey(), pkg, appName,
                            title.isEmpty() ? appName : title,
                            text.isEmpty() ? title : text,
                            sbn.getPostTime(),
                            noticeIcon,
                            accent,
                            n.contentIntent);
                    dedup.put(dedupKey, item);
                    if (newlyPostedKey != null && newlyPostedKey.equals(sbn.getKey())) {
                        freshMatch = item;
                    }
                }
                if (dedup.size() >= 6) break;
            }
            List<NoticeItem> list = new ArrayList<>(dedup.values());
            long incomingSeqToAnnounce = -1L;
            synchronized (LOCK) {
                cachedNotices = list;
                noticesVersion++;
                if (!initialNoticesSeeded) {
                    for (NoticeItem it : list) {
                        seenNoticeTokens.add(it.key + "|" + it.postTime);
                    }
                    initialNoticesSeeded = true;
                } else if (freshMatch != null) {
                    String tok = freshMatch.key + "|" + freshMatch.postTime;
                    if (seenNoticeTokens.add(tok)) {
                        latestIncomingNotice = freshMatch;
                        latestIncomingSeq++;
                        incomingSeqToAnnounce = latestIncomingSeq;
                        Log.i(TAG, "INCOMING_NOTICE_POP seq=" + latestIncomingSeq
                                + " app=" + freshMatch.appName + " title=" + freshMatch.title);
                    }
                }
            }
            if (incomingSeqToAnnounce > 0L && HudLockActivity.isLockscreenActive()) {
                HudAudioEngine.playNotificationArrived(getApplicationContext(), incomingSeqToAnnounce);
            }
        } catch (Exception e) {
            Log.w(TAG, "REFRESH_NOTICES_ERR", e);
        }
    }

    private static String resolveAppName(PackageManager pm, String pkg) {
        try {
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            CharSequence label = pm.getApplicationLabel(ai);
            if (label != null && label.length() > 0) return label.toString();
        } catch (Exception ignored) {}
        return pkg;
    }

    private static String safeStr(String s) {
        return s != null ? s.trim() : "";
    }
}
