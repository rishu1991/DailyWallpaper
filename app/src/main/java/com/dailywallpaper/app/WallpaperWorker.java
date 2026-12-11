package com.dailywallpaper.app;

import android.app.WallpaperManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;

import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import java.io.File;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class WallpaperWorker extends Worker {

    public WallpaperWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    @NonNull
    @Override
    public Result doWork() {
        Context c = getApplicationContext();
        SharedPreferences sp = Prefs.get(c);
        if (!sp.getBoolean("enabled", false)) return Result.success();
        String now = new SimpleDateFormat("dd-MM HH:mm", Locale.US).format(new Date());
        try {
            int prov = sp.getInt("s_provider", 0);
            int fit = sp.getInt("s_fit", 0);
            Providers.Item it = Providers.find(prov, 0, 1);          // latest usable image
            if (it == null) throw new IOException("No image available");

            if (it.key().equals(sp.getString("applied_key", ""))) {   // never set the same image twice
                finish(c, now + " \u2714 already set (" + it.title() + ")");
                return Result.success();
            }
            File f = new File(c.getCacheDir(), "worker_src.img");
            Providers.fetchImage(it, f);
            Bitmap bmp = ImageUtil.render(f, fit);
            WallpaperManager.getInstance(c).setBitmap(bmp, null, true, WallpaperManager.FLAG_SYSTEM);  // home screen only
            sp.edit().putString("applied_key", it.key()).putString("applied_title", it.title()).apply();
            f.delete();
            finish(c, now + " \u2714 " + it.title());
            return Result.success();
        } catch (Throwable e) {
            if (getRunAttemptCount() < 6) {                            // retries with backoff for several hours
                Prefs.setStatus(c, now + " \u2718 " + msg(e) + " (will retry)");
                return Result.retry();
            }
            finish(c, now + " \u2718 gave up: " + msg(e));
            return Result.success();
        }
    }

    private void finish(Context c, String status) {
        Prefs.setStatus(c, status);
        if (!isStopped() && Prefs.get(c).getBoolean("enabled", false)) Scheduler.scheduleNext(c);
    }

    private static String msg(Throwable e) {
        if (e instanceof java.net.UnknownHostException || e instanceof java.net.SocketTimeoutException
                || e instanceof java.net.ConnectException) return "no internet";
        if (e instanceof OutOfMemoryError) return "image too large";
        String m = e.getMessage();
        return m == null ? e.getClass().getSimpleName() : m;
    }
}
