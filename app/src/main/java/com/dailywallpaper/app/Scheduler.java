package com.dailywallpaper.app;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.work.BackoffPolicy;
import androidx.work.Constraints;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.concurrent.TimeUnit;

/** Self-rescheduling daily job: each run books the next day's run at the chosen time. */
final class Scheduler {
    private static final String[] NAMES = {"daily_wp_a", "daily_wp_b"};   // alternate so a running job is never cancelled by its own reschedule

    /** Called from the UI: cancel everything and start fresh. */
    static void schedule(Context c) {
        cancelQuiet(c);
        Prefs.get(c).edit().putInt("slot", 0).apply();
        enqueue(c, NAMES[0], "from the app screen");
    }

    /** Called by the worker when it finishes. */
    static void scheduleNext(Context c) {
        SharedPreferences sp = Prefs.get(c);
        int next = 1 - sp.getInt("slot", 0);
        sp.edit().putInt("slot", next).apply();
        enqueue(c, NAMES[next], "by the daily job for the next day");
    }

    static void cancel(Context c) {
        cancelQuiet(c);
        Prefs.get(c).edit().putLong("planned_at", 0).apply();
        AppLog.log("[SCHEDULE] Daily run cancelled. No further automatic changes until it is switched on again (saved settings are kept).");
    }

    private static void cancelQuiet(Context c) {
        WorkManager wm = WorkManager.getInstance(c);
        wm.cancelUniqueWork(NAMES[0]);
        wm.cancelUniqueWork(NAMES[1]);
    }

    private static void enqueue(Context c, String name, String why) {
        SharedPreferences sp = Prefs.get(c);
        int h = sp.getInt("s_hour", 5), m = sp.getInt("s_min", 55);
        ZonedDateTime now = ZonedDateTime.now();
        ZonedDateTime t = now.withHour(h).withMinute(m).withSecond(0).withNano(0);
        if (!t.isAfter(now)) t = t.plusDays(1);
        long delay = Duration.between(now, t).toMillis();
        boolean wifi = sp.getBoolean("s_wifi", false);

        Constraints cons = new Constraints.Builder()
                .setRequiredNetworkType(wifi ? NetworkType.UNMETERED : NetworkType.CONNECTED)
                .build();
        OneTimeWorkRequest req = new OneTimeWorkRequest.Builder(WallpaperWorker.class)
                .setInitialDelay(delay, TimeUnit.MILLISECONDS)
                .setConstraints(cons)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
                .build();
        WorkManager.getInstance(c).enqueueUniqueWork(name, ExistingWorkPolicy.REPLACE, req);

        long plannedMs = t.toInstant().toEpochMilli();
        sp.edit().putLong("planned_at", plannedMs).apply();
        AppLog.log("[SCHEDULE] Next daily run booked (" + why + "): planned for " + AppLog.time(plannedMs)
                + ", which is in " + AppLog.dur(delay) + ". Network rule: "
                + (wifi ? "unmetered (Wi-Fi) only" : "any connected network")
                + ". Saved service=" + Providers.SHORT[sp.getInt("s_provider", 0)]
                + ", fallback=" + (sp.getBoolean("s_fallback", true) ? "on" : "off")
                + ". Work slot=" + name + ".");
    }
}
