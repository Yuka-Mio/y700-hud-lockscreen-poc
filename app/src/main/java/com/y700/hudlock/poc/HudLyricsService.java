package com.y700.hudlock.poc;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lightweight asynchronous LRC synced-lyrics resolver for the In-Dial Lyrics + 360° Audio Wave mode.
 * Primary source: NetEase Cloud Music public search + lyric API (matches NetEase playback directly).
 * Fallback source: lrclib.net public synced LRC API.
 * Caches parsed lyrics in memory and SharedPreferences for instant zero-latency repeat playback.
 */
public final class HudLyricsService {
    private static final String TAG = "Y700_HUD_LYRICS";
    private static final Pattern LRC_TIME_PAT = Pattern.compile("\\[(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?]");

    public static final class LyricLine implements Comparable<LyricLine> {
        public final long timeMs;
        public final String text;
        public final String trans; // Optional Chinese translation line

        public LyricLine(long timeMs, String text, String trans) {
            this.timeMs = timeMs;
            this.text = text;
            this.trans = trans;
        }

        @Override
        public int compareTo(LyricLine o) {
            return Long.compare(this.timeMs, o.timeMs);
        }
    }

    public static final class LyricsState {
        public final String trackKey;
        public final boolean loading;
        public final boolean instrumental;
        public final List<LyricLine> lines;
        public final long version;

        public LyricsState(String trackKey, boolean loading, boolean instrumental,
                           List<LyricLine> lines, long version) {
            this.trackKey = trackKey;
            this.loading = loading;
            this.instrumental = instrumental;
            this.lines = lines;
            this.version = version;
        }

        public int findActiveIndex(long positionMs) {
            if (lines == null || lines.isEmpty()) return -1;
            int lo = 0, hi = lines.size() - 1, ans = 0;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                if (lines.get(mid).timeMs <= positionMs + 180L) {
                    ans = mid;
                    lo = mid + 1;
                } else {
                    hi = mid - 1;
                }
            }
            return ans;
        }
    }

    private final Context appCtx;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Map<String, List<LyricLine>> memCache = new HashMap<>();
    private final Map<String, Boolean> instrumentalCache = new HashMap<>();
    private volatile LyricsState currentState = new LyricsState("", false, false, Collections.emptyList(), 0L);
    private volatile String activeTrackKey = "";
    private long verCounter = 1L;

    public HudLyricsService(Context ctx) {
        this.appCtx = ctx.getApplicationContext();
    }

    public LyricsState getState() {
        return currentState;
    }

    public void syncForTrack(String title, String artist) {
        String cleanTitle = title != null ? title.trim() : "";
        String cleanArtist = artist != null ? artist.trim() : "";
        if (cleanTitle.isEmpty() || "网易云音乐".equals(cleanTitle)) {
            if (!activeTrackKey.isEmpty()) {
                activeTrackKey = "";
                currentState = new LyricsState("", false, false, Collections.emptyList(), ++verCounter);
            }
            return;
        }
        String key = cleanTitle + "||" + cleanArtist;
        if (key.equals(activeTrackKey)) return;
        activeTrackKey = key;

        // 1) Instant in-memory cache hit
        synchronized (memCache) {
            if (memCache.containsKey(key)) {
                List<LyricLine> cached = memCache.get(key);
                boolean inst = Boolean.TRUE.equals(instrumentalCache.get(key));
                currentState = new LyricsState(key, false, inst, cached != null ? cached : Collections.emptyList(), ++verCounter);
                return;
            }
        }

        // 2) Instant SharedPreferences cache hit
        SharedPreferences sp = appCtx.getSharedPreferences("hud_lyrics_cache", Context.MODE_PRIVATE);
        String cachedLrc = sp.getString("lrc_" + key.hashCode(), null);
        if (cachedLrc != null) {
            String cachedTrans = sp.getString("tr_" + key.hashCode(), null);
            List<LyricLine> parsed = parseLrc(cachedLrc, cachedTrans);
            boolean inst = parsed.isEmpty();
            synchronized (memCache) {
                memCache.put(key, parsed);
                instrumentalCache.put(key, inst);
            }
            currentState = new LyricsState(key, false, inst, parsed, ++verCounter);
            return;
        }

        // 3) Async online LRC fetch (NetEase primary -> lrclib fallback)
        currentState = new LyricsState(key, true, false, Collections.emptyList(), ++verCounter);
        executor.execute(() -> {
            try {
                String[] rawPair = fetchFromNetEase(cleanTitle, cleanArtist);
                if (rawPair == null || rawPair[0] == null || rawPair[0].trim().isEmpty()) {
                    String lrcFallback = fetchFromLrcLib(cleanTitle, cleanArtist);
                    if (lrcFallback != null && !lrcFallback.trim().isEmpty()) {
                        rawPair = new String[]{lrcFallback, null};
                    }
                }
                List<LyricLine> parsed = (rawPair != null && rawPair[0] != null)
                        ? parseLrc(rawPair[0], rawPair[1])
                        : Collections.emptyList();
                boolean inst = parsed.isEmpty();
                synchronized (memCache) {
                    memCache.put(key, parsed);
                    instrumentalCache.put(key, inst);
                }
                if (!parsed.isEmpty()) {
                    SharedPreferences.Editor ed = sp.edit();
                    ed.putString("lrc_" + key.hashCode(), rawPair[0]);
                    if (rawPair[1] != null && !rawPair[1].isEmpty()) {
                        ed.putString("tr_" + key.hashCode(), rawPair[1]);
                    }
                    ed.apply();
                }
                if (key.equals(activeTrackKey)) {
                    currentState = new LyricsState(key, false, inst, parsed, ++verCounter);
                }
                Log.i(TAG, "LYRICS_LOADED track=" + cleanTitle + " lines=" + parsed.size());
            } catch (Throwable t) {
                Log.w(TAG, "LYRICS_FETCH_ERR: " + t.getMessage());
                if (key.equals(activeTrackKey)) {
                    currentState = new LyricsState(key, false, true, Collections.emptyList(), ++verCounter);
                }
            }
        });
    }

    private String[] fetchFromNetEase(String title, String artist) {
        try {
            String query = artist.isEmpty() ? title : (title + " " + artist);
            String enc = URLEncoder.encode(query, "UTF-8");
            String searchUrl = "https://music.163.com/api/search/get/web?s=" + enc + "&type=1&limit=3";
            String raw = httpGet(searchUrl, "https://music.163.com/");
            if (raw == null || raw.isEmpty()) return null;
            JSONObject root = new JSONObject(raw);
            JSONObject res = root.optJSONObject("result");
            if (res == null) return null;
            JSONArray songs = res.optJSONArray("songs");
            if (songs == null || songs.length() == 0) return null;

            long bestId = songs.getJSONObject(0).optLong("id", -1L);
            // Prefer exact title match if multiple results returned
            String lowerTitle = title.toLowerCase(Locale.ROOT);
            for (int i = 0; i < songs.length(); i++) {
                JSONObject s = songs.getJSONObject(i);
                String name = s.optString("name", "").toLowerCase(Locale.ROOT);
                if (name.equals(lowerTitle) || name.contains(lowerTitle)) {
                    bestId = s.optLong("id", bestId);
                    break;
                }
            }
            if (bestId <= 0L) return null;

            String lrcUrl = "https://music.163.com/api/song/lyric?id=" + bestId + "&lv=1&tv=1";
            String lrcJsonRaw = httpGet(lrcUrl, "https://music.163.com/");
            if (lrcJsonRaw == null || lrcJsonRaw.isEmpty()) return null;
            JSONObject lrcObj = new JSONObject(lrcJsonRaw);
            JSONObject lrcNode = lrcObj.optJSONObject("lrc");
            JSONObject tNode = lrcObj.optJSONObject("tlyric");
            String lrcText = lrcNode != null ? lrcNode.optString("lyric", "") : "";
            String transText = tNode != null ? tNode.optString("lyric", "") : "";
            if (lrcText.isEmpty()) return null;
            return new String[]{lrcText, transText};
        } catch (Throwable ignored) {
            return null;
        }
    }

    private String fetchFromLrcLib(String title, String artist) {
        try {
            String url = "https://lrclib.net/api/get?track_name=" + URLEncoder.encode(title, "UTF-8")
                    + "&artist_name=" + URLEncoder.encode(artist, "UTF-8");
            String raw = httpGet(url, null);
            if (raw == null || raw.isEmpty()) return null;
            JSONObject obj = new JSONObject(raw);
            String synced = obj.optString("syncedLyrics", "");
            return synced.isEmpty() ? null : synced;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String httpGet(String urlStr, String referer) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(4500);
            conn.setReadTimeout(5000);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 16) EndfieldHUD/1.0");
            if (referer != null) conn.setRequestProperty("Referer", referer);
            if (conn.getResponseCode() != 200) return null;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line).append('\n');
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public static List<LyricLine> parseLrc(String lrcRaw, String transRaw) {
        if (lrcRaw == null || lrcRaw.trim().isEmpty()) return Collections.emptyList();
        Map<Long, String> transMap = new HashMap<>();
        if (transRaw != null && !transRaw.trim().isEmpty()) {
            for (LyricLine tl : parseSingleLrc(transRaw)) {
                transMap.put(tl.timeMs / 200L, tl.text);
            }
        }
        List<LyricLine> base = parseSingleLrc(lrcRaw);
        if (transMap.isEmpty()) return base;
        List<LyricLine> merged = new ArrayList<>(base.size());
        for (LyricLine bl : base) {
            long bucket = bl.timeMs / 200L;
            String tr = transMap.get(bucket);
            if (tr == null) tr = transMap.get(bucket - 1L);
            if (tr == null) tr = transMap.get(bucket + 1L);
            merged.add(new LyricLine(bl.timeMs, bl.text, tr));
        }
        return merged;
    }

    private static List<LyricLine> parseSingleLrc(String raw) {
        List<LyricLine> out = new ArrayList<>();
        String[] rows = raw.split("\\r?\\n");
        for (String row : rows) {
            Matcher m = LRC_TIME_PAT.matcher(row);
            List<Long> stamps = new ArrayList<>(2);
            int lastEnd = 0;
            while (m.find()) {
                long min = Long.parseLong(m.group(1));
                long sec = Long.parseLong(m.group(2));
                String fracStr = m.group(3);
                long ms = 0L;
                if (fracStr != null) {
                    if (fracStr.length() == 1) ms = Long.parseLong(fracStr) * 100L;
                    else if (fracStr.length() == 2) ms = Long.parseLong(fracStr) * 10L;
                    else ms = Long.parseLong(fracStr.substring(0, 3));
                }
                stamps.add(min * 60_000L + sec * 1000L + ms);
                lastEnd = m.end();
            }
            if (stamps.isEmpty()) continue;
            String lyricText = row.substring(lastEnd).trim();
            if (lyricText.isEmpty()) continue;
            if (isInstrumentalPlaceholder(lyricText)) continue;
            // Skip pure metadata header lines if empty/placeholder
            for (long ts : stamps) {
                out.add(new LyricLine(ts, lyricText, null));
            }
        }
        Collections.sort(out);
        return out;
    }

    public static boolean isInstrumentalPlaceholder(String text) {
        if (text == null) return true;
        String t = text.trim();
        if (t.isEmpty()) return true;
        String low = t.toLowerCase(Locale.ROOT);
        return t.contains("纯音乐")
                || t.contains("请欣赏")
                || t.contains("暂无歌词")
                || t.contains("没有填词")
                || t.contains("无歌词")
                || low.equals("instrumental")
                || low.contains("pure music");
    }
}
