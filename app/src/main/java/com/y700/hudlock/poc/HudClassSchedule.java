package com.y700.hudlock.poc;

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Semester class schedule engine supporting week numbers, odd/even weeks,
 * two-tier Endfield tactical alert levels (CAUTION <= 30m, URGENT <= 15m),
 * and live simulation preview modes for visual tuning.
 */
public final class HudClassSchedule {
    private static final String TAG = "Y700_HUD_CLASS";

    public enum AlertLevel {
        NONE,
        CAUTION, // 15..30 min before class (Black-Yellow Endfield Caution Hazard)
        URGENT   // <= 15 min before class or within first 5 min of class (Crimson-Gold Pulse Alert)
    }

    public static final class CourseEntry {
        public final int dayOfWeek; // 1=Mon .. 7=Sun
        public final int startMinutes;
        public final int endMinutes;
        public final String startStr;
        public final String endStr;
        public final String name;
        public final String location;
        public final int startWeek;
        public final int endWeek;
        public final String weekType; // "all", "odd", "even"

        public CourseEntry(int dayOfWeek, int startMinutes, int endMinutes,
                           String startStr, String endStr, String name, String location,
                           int startWeek, int endWeek, String weekType) {
            this.dayOfWeek = dayOfWeek;
            this.startMinutes = startMinutes;
            this.endMinutes = endMinutes;
            this.startStr = startStr;
            this.endStr = endStr;
            this.name = name;
            this.location = location;
            this.startWeek = startWeek;
            this.endWeek = endWeek;
            this.weekType = weekType;
        }
    }

    public static final class ClassAlertSnapshot {
        public final AlertLevel level;
        public final String courseName;
        public final String location;
        public final String timeRange;
        public final int secondsUntilStart; // Negative if class started within last 5 min
        public final boolean isSimulation;

        public ClassAlertSnapshot(AlertLevel level, String courseName, String location,
                                  String timeRange, int secondsUntilStart, boolean isSimulation) {
            this.level = level;
            this.courseName = courseName;
            this.location = location;
            this.timeRange = timeRange;
            this.secondsUntilStart = secondsUntilStart;
            this.isSimulation = isSimulation;
        }
    }

    // Simulation mode for live visual tuning on Y700:
    // 0 = OFF (use real semester timetable), 1 = CAUTION preview (22m), 2 = URGENT preview (08m 45s)
    private static volatile int simulationMode = 0; // Live real semester timetable enabled
    private static volatile long simulationStartMs = SystemClock.elapsedRealtime();

    private final List<CourseEntry> courses = new ArrayList<>();
    private long semesterStartEpochMs = 0L;
    private int cautionMinutes = 30;
    private int urgentMinutes = 15;

    public HudClassSchedule(Context ctx) {
        loadFromAssets(ctx.getApplicationContext());
    }

    public static void setSimulationMode(int mode) {
        simulationMode = Math.max(-1, Math.min(2, mode));
        simulationStartMs = SystemClock.elapsedRealtime();
        Log.i(TAG, "CLASS_SIM_MODE=" + simulationMode);
    }

    public static int getSimulationMode() {
        return simulationMode;
    }

    public List<CourseEntry> getAllCourses() {
        return new ArrayList<>(courses);
    }

    public int getCurrentWeekNumber() {
        return getCurrentWeek(Calendar.getInstance());
    }

    public CourseEntry getNextRealCourse() {
        return findNextRealCourse();
    }

    private void loadFromAssets(Context ctx) {
        try (InputStream is = ctx.getAssets().open("class_schedule.json");
             BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
            JSONObject root = new JSONObject(sb.toString());
            cautionMinutes = root.optInt("cautionMinutes", 30);
            urgentMinutes = root.optInt("urgentMinutes", 15);
            String startDate = root.optString("semesterStartDate", "2026-09-07");
            try {
                Date d = new SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(startDate);
                if (d != null) semesterStartEpochMs = d.getTime();
            } catch (Exception ignored) {}

            JSONArray arr = root.optJSONArray("courses");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject c = arr.getJSONObject(i);
                    String st = c.optString("startTime", "08:00");
                    String et = c.optString("endTime", "09:40");
                    courses.add(new CourseEntry(
                            c.optInt("dayOfWeek", 1),
                            parseHM(st),
                            parseHM(et),
                            st,
                            et,
                            c.optString("name", "课程"),
                            c.optString("location", ""),
                            c.optInt("startWeek", 1),
                            c.optInt("endWeek", 20),
                            c.optString("weekType", "all")
                    ));
                }
            }
            Log.i(TAG, "Loaded class_schedule.json courses=" + courses.size());
        } catch (Exception e) {
            Log.w(TAG, "CLASS_SCHEDULE_LOAD_ERR", e);
        }
    }

    private static int parseHM(String hm) {
        try {
            String[] p = hm.split(":");
            return Integer.parseInt(p[0].trim()) * 60 + Integer.parseInt(p[1].trim());
        } catch (Exception e) {
            return 0;
        }
    }

    private CourseEntry findNextRealCourse() {
        Calendar cal = Calendar.getInstance();
        int dowCal = cal.get(Calendar.DAY_OF_WEEK);
        int todayDow = (dowCal == Calendar.SUNDAY) ? 7 : (dowCal - 1);
        int nowMin = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE);
        int weekNum = getCurrentWeek(cal);

        CourseEntry best = null;
        int bestOffsetMin = Integer.MAX_VALUE;
        for (CourseEntry c : courses) {
            if (weekNum < c.startWeek || weekNum > c.endWeek) continue;
            if ("odd".equalsIgnoreCase(c.weekType) && (weekNum % 2 == 0)) continue;
            if ("even".equalsIgnoreCase(c.weekType) && (weekNum % 2 != 0)) continue;
            int dayDiff = (c.dayOfWeek - todayDow + 7) % 7;
            int offsetMin = dayDiff * 1440 + (c.startMinutes - nowMin);
            if (offsetMin < -5) offsetMin += 7 * 1440;
            if (offsetMin < bestOffsetMin) {
                bestOffsetMin = offsetMin;
                best = c;
            }
        }
        return best != null ? best : (courses.isEmpty() ? null : courses.get(0));
    }

    private int getCurrentWeek(Calendar cal) {
        if (semesterStartEpochMs <= 0L) return 1;
        long diffDays = (cal.getTimeInMillis() - semesterStartEpochMs) / (24L * 3600L * 1000L);
        return (int) (diffDays / 7L) + 1;
    }

    public ClassAlertSnapshot evaluate(long nowElapsedMs) {
        int sim = simulationMode;
        if (sim < 0) {
            return new ClassAlertSnapshot(AlertLevel.NONE, "", "", "", 0, false);
        }
        if (sim == 2 || sim == 1) {
            CourseEntry sample = findNextRealCourse();
            String name = sample != null ? sample.name : "大学英语（一）";
            String loc = sample != null ? sample.location : "南校区4-203";
            String tr = sample != null ? (sample.startStr + "-" + sample.endStr) : "16:15-17:45";
            if (sim == 2) {
                int elapsedSec = (int) ((Math.max(0L, nowElapsedMs - simulationStartMs) / 1000L) % 525L);
                int rem = 525 - elapsedSec;
                return new ClassAlertSnapshot(AlertLevel.URGENT, name, loc, tr, rem, true);
            } else {
                int elapsedSec = (int) ((Math.max(0L, nowElapsedMs - simulationStartMs) / 1000L) % 480L);
                int rem = 1470 - elapsedSec;
                return new ClassAlertSnapshot(AlertLevel.CAUTION, name, loc, tr, rem, true);
            }
        }

        // Real semester schedule evaluation
        Calendar cal = Calendar.getInstance();
        int dowCal = cal.get(Calendar.DAY_OF_WEEK); // Sun=1, Mon=2..Sat=7
        int dow = (dowCal == Calendar.SUNDAY) ? 7 : (dowCal - 1); // Mon=1..Sun=7
        int nowSec = cal.get(Calendar.HOUR_OF_DAY) * 3600 + cal.get(Calendar.MINUTE) * 60 + cal.get(Calendar.SECOND);
        int weekNum = getCurrentWeek(cal);

        CourseEntry best = null;
        int bestDeltaSec = Integer.MAX_VALUE;
        for (CourseEntry c : courses) {
            if (c.dayOfWeek != dow) continue;
            if (weekNum < c.startWeek || weekNum > c.endWeek) continue;
            if ("odd".equalsIgnoreCase(c.weekType) && (weekNum % 2 == 0)) continue;
            if ("even".equalsIgnoreCase(c.weekType) && (weekNum % 2 != 0)) continue;

            int deltaSec = c.startMinutes * 60 - nowSec;
            // Match upcoming classes up to cautionMinutes before, or within first 5 min after start
            if (deltaSec >= -300 && deltaSec <= cautionMinutes * 60 && deltaSec < bestDeltaSec) {
                best = c;
                bestDeltaSec = deltaSec;
            }
        }
        if (best == null) {
            return new ClassAlertSnapshot(AlertLevel.NONE, "", "", "", 0, false);
        }
        AlertLevel lv = (bestDeltaSec <= urgentMinutes * 60) ? AlertLevel.URGENT : AlertLevel.CAUTION;
        return new ClassAlertSnapshot(lv, best.name, best.location,
                best.startStr + " - " + best.endStr, bestDeltaSec, false);
    }
}
