package com.y700.hudlock.poc;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Lightweight HTTPS real-time weather & temperature provider for the Top-Center Endfield Watch pill.
 * Primary: geojs.io (HTTPS IP geolocation) + Open-Meteo (HTTPS WMO live weather & temp).
 * Fallback: wttr.in (HTTPS zh-cn compact format).
 * Caches last known reading in SharedPreferences for instant zero-latency HUD rendering.
 */
public final class HudWeatherService {
    private static final String TAG = "Y700_HUD_WEATHER";
    private static final long REFRESH_INTERVAL_MS = 25L * 60L * 1000L; // 25 min

    public enum IconKind {
        SUN, PARTLY, CLOUD, RAIN, THUNDER, SNOW, FOG
    }

    public static final class WeatherSnapshot {
        public final String condition; // e.g. "晴", "多云", "阴"
        public final String tempText;  // e.g. "27°C"
        public final String feelsLike; // e.g. "28°"
        public final int humidityPct;  // e.g. 68 (-1 if unknown)
        public final int windKmh;      // e.g. 11 (-1 if unknown)
        public final int tempC;        // numeric temp for thermal bar
        public final IconKind icon;
        public final long version;
        public final boolean fetching;

        public WeatherSnapshot(String condition, String tempText, String feelsLike,
                               int humidityPct, int windKmh, int tempC,
                               IconKind icon, long version, boolean fetching) {
            this.condition = condition;
            this.tempText = tempText;
            this.feelsLike = feelsLike;
            this.humidityPct = humidityPct;
            this.windKmh = windKmh;
            this.tempC = tempC;
            this.icon = icon;
            this.version = version;
            this.fetching = fetching;
        }
    }

    private static volatile HudWeatherService activeInstance = null;
    private final Context appCtx;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private volatile WeatherSnapshot snapshot;
    private volatile long lastFetchElapsedMs = 0L;
    private volatile boolean inFlight = false;
    private long verCounter = 1L;

    public HudWeatherService(Context ctx) {
        this.appCtx = ctx.getApplicationContext();
        activeInstance = this;
        SharedPreferences sp = appCtx.getSharedPreferences("hud_weather_cache", Context.MODE_PRIVATE);
        String cond = sp.getString("cond", "多云");
        String temp = sp.getString("temp", "--°C");
        String feels = sp.getString("feels", "--°");
        int hum = sp.getInt("hum", -1);
        int wind = sp.getInt("wind", -1);
        int tempC = sp.getInt("tempC", 22);
        String iconName = sp.getString("icon", IconKind.PARTLY.name());
        IconKind kind = IconKind.PARTLY;
        try { kind = IconKind.valueOf(iconName); } catch (Exception ignored) {}
        this.snapshot = new WeatherSnapshot(cond, temp, feels, hum, wind, tempC, kind, verCounter, false);
    }

    /**
     * Resolves an Intent to open the device's built-in Weather app (ZUI / Lenovo Weather or system weather).
     */
    public static android.content.Intent buildNativeWeatherAppIntent(Context ctx) {
        android.content.pm.PackageManager pm = ctx.getPackageManager();
        String[] knownPkgs = {
                "com.zui.weather",
                "com.lenovo.weather",
                "com.lenovo.weather.zui",
                "com.zui.deskclock.weather",
                "com.moji.mjweather"
        };
        for (String pkg : knownPkgs) {
            android.content.Intent i = pm.getLaunchIntentForPackage(pkg);
            if (i != null) {
                i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK | android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP);
                return i;
            }
        }
        // Dynamic fallback: find any installed app whose package contains "weather"
        try {
            android.content.Intent main = new android.content.Intent(android.content.Intent.ACTION_MAIN);
            main.addCategory(android.content.Intent.CATEGORY_LAUNCHER);
            java.util.List<android.content.pm.ResolveInfo> apps = pm.queryIntentActivities(main, 0);
            for (android.content.pm.ResolveInfo ri : apps) {
                if (ri.activityInfo != null && ri.activityInfo.packageName != null) {
                    String p = ri.activityInfo.packageName.toLowerCase(Locale.ROOT);
                    if (p.contains("weather")) {
                        android.content.Intent i = pm.getLaunchIntentForPackage(ri.activityInfo.packageName);
                        if (i != null) {
                            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK | android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP);
                            return i;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    /**
     * Called by HudNotificationListener whenever the built-in system Weather app updates a persistent/live
     * weather notification (e.g. "晴间云 13°C" or "多云 22℃ 湿度58%"), syncing HUD temperature & condition directly!
     */
    public static void ingestSystemWeatherText(String combinedText) {
        HudWeatherService inst = activeInstance;
        if (inst == null || combinedText == null || combinedText.trim().isEmpty()) return;
        try {
            java.util.regex.Matcher tm = java.util.regex.Pattern.compile("(-?\\d{1,2})\\s*[°℃]").matcher(combinedText);
            if (!tm.find()) return;
            int tempC = Integer.parseInt(tm.group(1));
            if (tempC < -50 || tempC > 60) return;
            String cond = parseConditionFromChinese(combinedText);
            int hum = -1;
            java.util.regex.Matcher hm = java.util.regex.Pattern.compile("(\\d{1,3})\\s*%").matcher(combinedText);
            if (hm.find()) {
                int hVal = Integer.parseInt(hm.group(1));
                if (hVal >= 0 && hVal <= 100) hum = hVal;
            }
            IconKind kind = mapChineseCondToIcon(cond);
            inst.commitSnapshot(cond, tempC + "°C", tempC + "°", hum, -1, tempC, kind);
            Log.i(TAG, "WEATHER_OK (LocalSystemNotif) cond=" + cond + " temp=" + tempC + "°C hum=" + hum);
        } catch (Throwable ignored) {}
    }

    public WeatherSnapshot getSnapshot() {
        return snapshot;
    }

    public void maybeRefresh(boolean force) {
        long now = SystemClock.elapsedRealtime();
        if (inFlight) return;
        if (!force && lastFetchElapsedMs > 0L && (now - lastFetchElapsedMs) < REFRESH_INTERVAL_MS) {
            return;
        }
        inFlight = true;
        lastFetchElapsedMs = now;
        WeatherSnapshot cur = snapshot;
        snapshot = new WeatherSnapshot(cur.condition, cur.tempText, cur.feelsLike,
                cur.humidityPct, cur.windKmh, cur.tempC, cur.icon, ++verCounter, true);

        executor.execute(() -> {
            try {
                // Priority 1: Direct query of device's built-in Weather app ContentProvider (ZUI / Lenovo Weather)
                if (!fetchFromLocalWeatherProvider()) {
                    // Priority 2: Live HTTPS fallback if system sandbox restricts direct DB read
                    if (!fetchViaOpenMeteo()) {
                        fetchViaWttr();
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "WEATHER_FETCH_ERR", t);
            } finally {
                inFlight = false;
                WeatherSnapshot s = snapshot;
                if (s.fetching) {
                    snapshot = new WeatherSnapshot(s.condition, s.tempText, s.feelsLike,
                            s.humidityPct, s.windKmh, s.tempC, s.icon, ++verCounter, false);
                }
            }
        });
    }

    /**
     * Attempts to read live temperature & weather directly from the device's built-in Weather app ContentProvider.
     */
    private boolean fetchFromLocalWeatherProvider() {
        java.util.List<String> uris = new java.util.ArrayList<>();
        uris.add("content://com.zui.weather.provider/weather");
        uris.add("content://com.zui.weather.provider/current");
        uris.add("content://com.zui.weather/weather");
        uris.add("content://com.lenovo.weather.provider/weather");
        uris.add("content://com.lenovo.weathercenter.provider/weather");
        uris.add("content://com.lenovo.weathercenter.provider/current");
        uris.add("content://com.lenovo.weathercenter.provider");
        uris.add("content://com.lenovo.weather/weather");
        // Discover any exported weather ContentProvider authorities dynamically
        try {
            java.util.List<android.content.pm.ProviderInfo> providers =
                    appCtx.getPackageManager().queryContentProviders(null, 0, 0);
            if (providers != null) {
                for (android.content.pm.ProviderInfo pi : providers) {
                    if (pi != null && pi.exported && pi.authority != null
                            && pi.authority.toLowerCase(Locale.ROOT).contains("weather")) {
                        uris.add("content://" + pi.authority + "/weather");
                        uris.add("content://" + pi.authority + "/current");
                        uris.add("content://" + pi.authority);
                    }
                }
            }
        } catch (Throwable ignored) {}

        for (String uriStr : uris) {
            android.database.Cursor cur = null;
            try {
                cur = appCtx.getContentResolver().query(android.net.Uri.parse(uriStr), null, null, null, null);
                if (cur != null && cur.moveToFirst()) {
                    Integer tempC = null;
                    String cond = null;
                    int hum = -1;
                    int cols = cur.getColumnCount();
                    for (int i = 0; i < cols; i++) {
                        String col = cur.getColumnName(i);
                        if (col == null) continue;
                        String lc = col.toLowerCase(Locale.ROOT);
                        String val = cur.getString(i);
                        if (val == null || val.trim().isEmpty()) continue;
                        if (tempC == null && (lc.contains("temp") || lc.equals("tmp")) && !lc.contains("high") && !lc.contains("low") && !lc.contains("min") && !lc.contains("max")) {
                            try {
                                int t = (int) Math.round(Double.parseDouble(val.replaceAll("[^0-9.\\-]", "")));
                                if (t >= -50 && t <= 60) tempC = t;
                            } catch (Exception ignored) {}
                        } else if (cond == null && (lc.contains("cond") || lc.contains("weather_text") || lc.contains("desc") || lc.equals("weather"))) {
                            String trimmed = val.trim();
                            if (!trimmed.matches("-?\\d+")) cond = trimmed;
                        } else if (hum < 0 && lc.contains("hum")) {
                            try {
                                int h = Integer.parseInt(val.replaceAll("[^0-9]", ""));
                                if (h >= 0 && h <= 100) hum = h;
                            } catch (Exception ignored) {}
                        }
                    }
                    if (tempC != null) {
                        String finalCond = (cond != null && !cond.isEmpty()) ? cond : "多云";
                        IconKind kind = mapChineseCondToIcon(finalCond);
                        commitSnapshot(finalCond, tempC + "°C", tempC + "°", hum, -1, tempC, kind);
                        Log.i(TAG, "WEATHER_OK (LocalProvider=" + uriStr + ") cond=" + finalCond + " temp=" + tempC + "°C");
                        return true;
                    }
                }
            } catch (Throwable ignored) {
                // Sandbox SecurityException or unknown URI -> try next candidate silently
            } finally {
                if (cur != null) {
                    try { cur.close(); } catch (Throwable ignored) {}
                }
            }
        }
        return false;
    }

    private static String parseConditionFromChinese(String s) {
        if (s.contains("雷")) return "雷阵雨";
        if (s.contains("暴雨")) return "暴雨";
        if (s.contains("大雨")) return "大雨";
        if (s.contains("中雨")) return "中雨";
        if (s.contains("小雨")) return "小雨";
        if (s.contains("阵雨")) return "阵雨";
        if (s.contains("雨")) return "有雨";
        if (s.contains("雪")) return "降雪";
        if (s.contains("雾") || s.contains("霾")) return "雾霾";
        if (s.contains("晴间多云") || s.contains("晴间云")) return "晴间云";
        if (s.contains("多云")) return "多云";
        if (s.contains("阴")) return "阴";
        if (s.contains("晴")) return "晴";
        return "多云";
    }

    private static IconKind mapChineseCondToIcon(String cond) {
        if (cond == null) return IconKind.PARTLY;
        if (cond.contains("雷")) return IconKind.THUNDER;
        if (cond.contains("雨")) return IconKind.RAIN;
        if (cond.contains("雪")) return IconKind.SNOW;
        if (cond.contains("雾") || cond.contains("霾")) return IconKind.FOG;
        if (cond.contains("阴")) return IconKind.CLOUD;
        if (cond.contains("多云") || cond.contains("间")) return IconKind.PARTLY;
        if (cond.contains("晴")) return IconKind.SUN;
        return IconKind.PARTLY;
    }

    private boolean fetchViaOpenMeteo() {
        try {
            String geoRaw = httpGet("https://get.geojs.io/v1/ip/geo.json", 5000);
            if (geoRaw == null || geoRaw.isEmpty()) return false;
            JSONObject geo = new JSONObject(geoRaw);
            String latStr = geo.optString("latitude", "");
            String lonStr = geo.optString("longitude", "");
            if (latStr.isEmpty() || lonStr.isEmpty()) return false;

            String wUrl = String.format(Locale.US,
                    "https://api.open-meteo.com/v1/forecast?latitude=%s&longitude=%s&current=temperature_2m,relative_humidity_2m,apparent_temperature,weather_code,wind_speed_10m&timezone=auto",
                    latStr, lonStr);
            String wRaw = httpGet(wUrl, 6000);
            if (wRaw == null || wRaw.isEmpty()) return false;
            JSONObject wObj = new JSONObject(wRaw);
            JSONObject cur = wObj.optJSONObject("current");
            if (cur == null) return false;

            double tempVal = cur.optDouble("temperature_2m", Double.NaN);
            int wmo = cur.optInt("weather_code", 2);
            if (Double.isNaN(tempVal)) return false;

            int tempC = (int) Math.round(tempVal);
            String tempText = tempC + "°C";
            double feelsVal = cur.optDouble("apparent_temperature", tempVal);
            String feelsText = Math.round(feelsVal) + "°";
            int hum = cur.has("relative_humidity_2m") ? (int) Math.round(cur.optDouble("relative_humidity_2m", -1)) : -1;
            int wind = cur.has("wind_speed_10m") ? (int) Math.round(cur.optDouble("wind_speed_10m", -1)) : -1;
            String cond = mapWmoToChinese(wmo);
            IconKind kind = mapWmoToIcon(wmo);
            commitSnapshot(cond, tempText, feelsText, hum, wind, tempC, kind);
            Log.i(TAG, "WEATHER_OK (OpenMeteo) cond=" + cond + " temp=" + tempText + " hum=" + hum + "% wind=" + wind + "km/h");
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "OpenMeteo fallback needed: " + t.getMessage());
            return false;
        }
    }

    private boolean fetchViaWttr() {
        try {
            String raw = httpGet("https://wttr.in/?format=%25C%7C%25t%7C%25h&lang=zh-cn", 6000);
            if (raw == null || !raw.contains("|")) return false;
            String[] parts = raw.trim().split("\\|");
            if (parts.length < 2) return false;
            String rawCond = parts[0].trim();
            String rawTemp = parts[1].trim().replace("+", "");
            if (rawTemp.isEmpty()) return false;
            int hum = -1;
            if (parts.length >= 3) {
                try { hum = Integer.parseInt(parts[2].replaceAll("[^0-9]", "")); } catch (Exception ignored) {}
            }
            int tempC = 22;
            try { tempC = Integer.parseInt(rawTemp.replaceAll("[^0-9-]", "")); } catch (Exception ignored) {}

            String cond = normalizeChineseCondition(rawCond);
            IconKind kind = guessIconFromChinese(rawCond);
            commitSnapshot(cond, rawTemp, tempC + "°", hum, -1, tempC, kind);
            Log.i(TAG, "WEATHER_OK (wttr.in) cond=" + cond + " temp=" + rawTemp);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "wttr.in failed: " + t.getMessage());
            return false;
        }
    }

    private void commitSnapshot(String cond, String tempText, String feelsLike,
                                int hum, int wind, int tempC, IconKind kind) {
        snapshot = new WeatherSnapshot(cond, tempText, feelsLike, hum, wind, tempC, kind, ++verCounter, false);
        try {
            appCtx.getSharedPreferences("hud_weather_cache", Context.MODE_PRIVATE)
                    .edit()
                    .putString("cond", cond)
                    .putString("temp", tempText)
                    .putString("feels", feelsLike)
                    .putInt("hum", hum)
                    .putInt("wind", wind)
                    .putInt("tempC", tempC)
                    .putString("icon", kind.name())
                    .apply();
        } catch (Throwable ignored) {}
    }

    private static String httpGet(String urlStr, int timeoutMs) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(timeoutMs);
        conn.setReadTimeout(timeoutMs);
        conn.setRequestMethod("GET");
        conn.setRequestProperty("User-Agent", "Y700EndfieldHUD/1.0");
        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) return null;
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
                return sb.toString();
            }
        } finally {
            conn.disconnect();
        }
    }

    private static String mapWmoToChinese(int code) {
        if (code == 0) return "晴";
        if (code == 1) return "晴间云";
        if (code == 2) return "多云";
        if (code == 3) return "阴";
        if (code == 45 || code == 48) return "雾";
        if (code >= 51 && code <= 57) return "细雨";
        if (code == 61) return "小雨";
        if (code == 63) return "中雨";
        if (code == 65 || code == 67) return "大雨";
        if (code >= 71 && code <= 77) return "雪";
        if (code >= 80 && code <= 82) return "阵雨";
        if (code == 85 || code == 86) return "阵雪";
        if (code >= 95) return "雷雨";
        return "多云";
    }

    private static IconKind mapWmoToIcon(int code) {
        if (code == 0) return IconKind.SUN;
        if (code == 1 || code == 2) return IconKind.PARTLY;
        if (code == 3) return IconKind.CLOUD;
        if (code == 45 || code == 48) return IconKind.FOG;
        if (code >= 51 && code <= 67) return IconKind.RAIN;
        if (code >= 71 && code <= 77 || code == 85 || code == 86) return IconKind.SNOW;
        if (code >= 80 && code <= 82) return IconKind.RAIN;
        if (code >= 95) return IconKind.THUNDER;
        return IconKind.PARTLY;
    }

    private static String normalizeChineseCondition(String raw) {
        if (raw == null || raw.isEmpty()) return "多云";
        if (raw.contains("雷")) return "雷雨";
        if (raw.contains("雪")) return "雪";
        if (raw.contains("暴雨") || raw.contains("大雨")) return "大雨";
        if (raw.contains("中雨")) return "中雨";
        if (raw.contains("阵雨")) return "阵雨";
        if (raw.contains("雨")) return "小雨";
        if (raw.contains("雾") || raw.contains("霾")) return "雾";
        if (raw.contains("阴")) return "阴";
        if (raw.contains("多云") || raw.contains("云")) return "多云";
        if (raw.contains("晴")) return "晴";
        return raw.length() > 3 ? raw.substring(0, 3) : raw;
    }

    private static IconKind guessIconFromChinese(String raw) {
        if (raw == null) return IconKind.PARTLY;
        if (raw.contains("雷")) return IconKind.THUNDER;
        if (raw.contains("雪")) return IconKind.SNOW;
        if (raw.contains("雨")) return IconKind.RAIN;
        if (raw.contains("雾") || raw.contains("霾")) return IconKind.FOG;
        if (raw.contains("阴")) return IconKind.CLOUD;
        if (raw.contains("云")) return IconKind.PARTLY;
        if (raw.contains("晴")) return IconKind.SUN;
        return IconKind.PARTLY;
    }
}
