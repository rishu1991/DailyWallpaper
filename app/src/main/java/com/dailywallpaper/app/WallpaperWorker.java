package com.dailywallpaper.app;

import android.app.WallpaperManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;

import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class WallpaperWorker extends Worker {
    private static final int MAX_ATTEMPTS = 6;   // first try + 5 retries (15, 30, 60, 120, 240 min), about 8 hours

    public WallpaperWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    @NonNull
    @Override
    public Result doWork() {
        Context c = getApplicationContext();
        AppLog.init(c);
        Providers.clearMemo();   // the daily job always asks the servers for the newest image
        SharedPreferences sp = Prefs.get(c);
        long nowMs = System.currentTimeMillis();
        long planned = sp.getLong("planned_at", 0);
        int attempt = getRunAttemptCount() + 1;
        String now = new SimpleDateFormat("dd-MM HH:mm", Locale.US).format(new Date(nowMs));

        AppLog.log("[JOB] Daily job woke up. Planned time " + (planned > 0 ? AppLog.time(planned) : "unknown")
                + ", actual start " + AppLog.time(nowMs)
                + (planned > 0 ? " (" + AppLog.dur(nowMs - planned) + " after the planned time)" : "")
                + ". Attempt " + attempt + " of " + MAX_ATTEMPTS + ".");
        AppLog.log("[PHONE] " + AppLog.phoneState(c));

        if (!sp.getBoolean("enabled", false)) {
            AppLog.log("[JOB] The daily switch is OFF in the saved settings, so there is nothing to do. Stopping.");
            return Result.success();
        }

        final int primary = sp.getInt("s_provider", 0);
        final int fit = sp.getInt("s_fit", 0);
        final boolean fb = sp.getBoolean("s_fallback", true);
        final int[] order = Providers.order(primary, fb);
        AppLog.log("[JOB] Saved settings: service=" + Providers.SHORT[primary]
                + ", fit=" + ImageUtil.FIT_NAMES[Math.max(0, Math.min(2, fit))]
                + ", wifi-only=" + (sp.getBoolean("s_wifi", false) ? "yes" : "no")
                + ", fallback=" + (fb ? "on" : "off")
                + ". Services will be tried in this order: " + Providers.orderText(order) + ".");

        String firstProblem = null;
        boolean noNet = false;
        for (int i = 0; i < order.length; i++) {
            int p = order[i];
            String name = Providers.SHORT[p];
            try {
                AppLog.log("[TRY] " + name + ": looking for the newest image"
                        + (i > 0 ? " (FALLBACK, because the earlier service failed)" : "") + " ...");
                Providers.Item it = Providers.find(p, 0, 1);
                if (it == null) throw new Providers.ProviderException("no usable image found");

                if (it.key().equals(sp.getString("applied_key", ""))) {
                    AppLog.log("[OK] " + it.title() + " is already the current wallpaper, so nothing needs to change.");
                    finish(c, now + " \u2714 already set (" + it.title() + ")");
                    return Result.success();
                }
                File f = Providers.cachedFile(it);
                Bitmap bmp = ImageUtil.render(f, fit);
                AppLog.log("[TRY] Image processed: " + ImageUtil.lastInfo);
                WallpaperManager.getInstance(c).setBitmap(bmp, null, true, WallpaperManager.FLAG_SYSTEM);
                sp.edit().putString("applied_key", it.key()).putString("applied_title", it.title()).apply();
                AppLog.log("[OK] Home-screen wallpaper changed to " + it.title()
                        + (i > 0 ? " using FALLBACK service " + name + " (earlier problem: " + firstProblem + ")" : "")
                        + ". Lock screen untouched.");
                finish(c, now + " \u2714 " + it.title() + (i > 0 ? " (fallback)" : ""));
                return Result.success();
            } catch (Throwable e) {
                String why = Providers.describe(e);
                if (firstProblem == null) firstProblem = name + ": " + why;
                if (Providers.isNetworkError(e)) {
                    AppLog.log("[FAIL] " + name + ": connection problem - " + why
                            + ". Not trying other services, they need the same connection.");
                    noNet = true;
                    break;
                }
                AppLog.log("[FAIL] " + name + ": service problem - " + why
                        + (i + 1 < order.length ? ". Moving on to " + Providers.SHORT[order[i + 1]] + "."
                        : ". No more services to try."));
            }
        }

        // Nothing worked.
        String reason = noNet ? "no internet connection" : "all services failed";
        if (attempt < MAX_ATTEMPTS) {
            long waitMin = 15L << (attempt - 1);
            AppLog.log("[RETRY] Wallpaper NOT changed (" + reason + "; first problem " + firstProblem
                    + "). Attempt " + attempt + " of " + MAX_ATTEMPTS + " failed. Will retry in about " + waitMin
                    + " min (Android may adjust the exact time).");
            Prefs.setStatus(c, now + " \u2718 " + reason + " - will retry");
            return Result.retry();
        }
        AppLog.log("[GIVE UP] Wallpaper NOT changed (" + reason + "; first problem " + firstProblem
                + "). All " + MAX_ATTEMPTS + " attempts failed over about 8 hours. The old wallpaper stays; tomorrow's run is booked as normal.");
        finish(c, now + " \u2718 gave up today: " + reason);
        return Result.success();
    }

    private void finish(Context c, String status) {
        Prefs.setStatus(c, status);
        if (isStopped()) {
            AppLog.log("[JOB] The job was stopped (cancelled) while finishing, so it does not book tomorrow's run.");
            return;
        }
        if (Prefs.get(c).getBoolean("enabled", false)) Scheduler.scheduleNext(c);
        else AppLog.log("[JOB] The daily switch is OFF now, so tomorrow's run is not booked.");
    }
}
