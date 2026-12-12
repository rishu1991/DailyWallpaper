package com.dailywallpaper.app;

import android.app.usage.UsageStatsManager;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.Cursor;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.PowerManager;
import android.provider.BaseColumns;
import android.provider.MediaStore;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * One text file, Documents/DailyWallpaper/wallpaper-log.txt, keeping the last 3 days.
 * Written through MediaStore, so it needs no permission and shows up in any file manager.
 */
final class AppLog {
    static final String FILE = "wallpaper-log.txt";
    static final String DIR = "Documents/DailyWallpaper";
    static final String PATH = DIR + "/" + FILE;
    private static final long KEEP_MS = 3L * 24 * 60 * 60 * 1000;
    private static final String TS = "yyyy-MM-dd HH:mm:ss";

    private static Context app;
    /** Result of the last write attempt, shown in the About dialog. */
    static volatile String status = "no log write attempted yet in this session";

    static Context ctx() { return app; }

    static void init(Context c) {
        if (app == null) app = c.getApplicationContext();
    }

    static boolean enabled() {
        return app != null && Prefs.get(app).getBoolean("log_on", true);
    }

    /** Normal log line: skipped when logging is switched off. */
    static void log(String msg) {
        if (enabled()) write(msg);
    }

    /** Always written (used for the logging on/off switch itself). Returns false if the write failed. */
    static boolean force(String msg) {
        return app != null && write(msg);
    }

    private static synchronized boolean write(String msg) {
        try {
            ContentResolver cr = app.getContentResolver();
            long now = System.currentTimeMillis();
            String line = time(now) + "  " + msg + "\n";
            Uri uri = find(cr);
            if (uri == null) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, FILE);
                v.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, DIR);
                uri = cr.insert(MediaStore.Files.getContentUri("external"), v);
                if (uri == null) throw new IllegalStateException("MediaStore insert returned null");
                String head = time(now) + "  [LOG] Log file created. It keeps the last 3 days. App version "
                        + App.VERSION + ", device " + Build.MANUFACTURER + " " + Build.MODEL
                        + ", Android " + Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + ")\n";
                put(cr, uri, head + line);
            } else {
                String old;
                try {
                    old = read(cr, uri);
                } catch (Exception e) {
                    old = "";
                }
                put(cr, uri, trim(old, now) + line);
            }
            status = "OK (last write " + time(now) + ")";
            return true;
        } catch (Throwable e) {
            status = "FAILED: " + e.getClass().getSimpleName() + ": " + e.getMessage();
            return false;
        }
    }

    private static Uri find(ContentResolver cr) {
        Uri base = MediaStore.Files.getContentUri("external");
        try (Cursor cur = cr.query(base, new String[]{BaseColumns._ID},
                MediaStore.MediaColumns.DISPLAY_NAME + "=? AND " + MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?",
                new String[]{FILE, DIR + "%"}, null)) {
            if (cur != null && cur.moveToFirst()) return ContentUris.withAppendedId(base, cur.getLong(0));
        }
        return null;
    }

    private static void put(ContentResolver cr, Uri uri, String s) throws Exception {
        try (OutputStream o = cr.openOutputStream(uri, "wt")) {
            if (o == null) throw new IllegalStateException("openOutputStream returned null");
            o.write(s.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static String read(ContentResolver cr, Uri uri) throws Exception {
        try (InputStream in = cr.openInputStream(uri); ByteArrayOutputStream bo = new ByteArrayOutputStream()) {
            if (in == null) return "";
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) != -1) bo.write(b, 0, n);
            return bo.toString("UTF-8");
        }
    }

    /** Drops lines whose timestamp is older than 3 days. */
    private static String trim(String old, long now) {
        long cutoff = now - KEEP_MS;
        SimpleDateFormat f = new SimpleDateFormat(TS, Locale.US);
        StringBuilder sb = new StringBuilder();
        for (String ln : old.split("\n")) {
            if (ln.isEmpty()) continue;
            boolean keep = true;
            if (ln.length() >= 19) {
                try {
                    Date d = f.parse(ln.substring(0, 19));
                    if (d != null && d.getTime() < cutoff) keep = false;
                } catch (Exception ignored) {
                }
            }
            if (keep) sb.append(ln).append('\n');
        }
        return sb.toString();
    }

    // ---------- helpers used by other classes ----------
    static String time(long ms) {
        return new SimpleDateFormat(TS, Locale.US).format(new Date(ms));
    }

    static String dur(long ms) {
        if (ms < 0) ms = 0;
        long s = ms / 1000;
        if (s < 60) return s + " s";
        long m = s / 60;
        s %= 60;
        if (m < 60) return m + " min " + s + " s";
        long h = m / 60;
        m %= 60;
        return h + " h " + m + " min";
    }

    /** One-line snapshot of the phone state that matters for background jobs. */
    static String phoneState(Context c) {
        StringBuilder sb = new StringBuilder();
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            Network n = cm.getActiveNetwork();
            String net = "none (no active connection)";
            if (n != null) {
                NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                if (nc != null) {
                    net = nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ? "Wi-Fi"
                            : nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ? "mobile data" : "other";
                    net += cm.isActiveNetworkMetered() ? " (metered)" : " (unmetered)";
                    if (!nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
                        net += " (internet NOT validated)";
                }
            }
            sb.append("network=").append(net);
        } catch (Throwable e) {
            sb.append("network=unknown");
        }
        try {
            Intent b = c.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (b != null) {
                int level = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = b.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                int st = b.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                boolean ch = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL;
                sb.append(", battery=").append(scale > 0 ? level * 100 / scale : level).append("%")
                        .append(ch ? " (charging)" : " (not charging)");
            }
        } catch (Throwable e) {
            sb.append(", battery=unknown");
        }
        try {
            PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
            sb.append(", screen=").append(pm.isInteractive() ? "on" : "off");
            sb.append(", doze-idle-mode=").append(pm.isDeviceIdleMode() ? "YES" : "no");
            sb.append(", battery-saver=").append(pm.isPowerSaveMode() ? "YES" : "no");
            sb.append(", ignoring-battery-optimisation=")
                    .append(pm.isIgnoringBatteryOptimizations(c.getPackageName()) ? "yes" : "no");
        } catch (Throwable e) {
            sb.append(", power-state=unknown");
        }
        try {
            UsageStatsManager um = (UsageStatsManager) c.getSystemService(Context.USAGE_STATS_SERVICE);
            sb.append(", app-standby-group=").append(bucketName(um.getAppStandbyBucket()));
        } catch (Throwable e) {
            sb.append(", app-standby-group=unknown");
        }
        return sb.toString();
    }

    private static String bucketName(int b) {
        if (b <= 10) return "ACTIVE";
        if (b <= 20) return "WORKING_SET";
        if (b <= 30) return "FREQUENT";
        if (b <= 40) return "RARE";
        if (b <= 45) return "RESTRICTED";
        return "NEVER";
    }
}
