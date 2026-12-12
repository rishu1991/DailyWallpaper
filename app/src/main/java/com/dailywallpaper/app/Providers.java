package com.dailywallpaper.app;

import org.json.JSONArray;
import org.json.JSONObject;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;

import java.io.File;
import java.io.IOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import javax.net.ssl.SSLException;

/** Image sources. pos 0 = newest image, larger pos = older. No API keys needed. */
final class Providers {
    static final String[] NAMES = {"Bing Daily", "Wikimedia Picture of the Day", "Picsum (random, date-seeded)"};
    static final String[] SHORT = {"Bing", "Wikimedia", "Picsum"};
    static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("dd-MM-yyyy");

    /** Fallback preference: Bing, then Picsum, then Wikimedia (the chosen service is always tried first). */
    private static final int[] FALLBACK_ORDER = {0, 2, 1};
    private static final int MAX_SKIPS = 8;
    private static final long MEMO_MS = 20 * 60 * 1000L;          // reuse image details for 20 minutes
    private static final int MAX_CACHE_FILES = 8;
    private static final long MAX_CACHE_BYTES = 120L * 1024 * 1024;
    private static final int WIKI_WIDTH = 2560;                    // smaller Wikimedia version (standard thumbnail size)

    /** No active internet connection (checked before any request, so it fails at once). */
    static class NoInternetException extends IOException {
        NoInternetException() { super("no active internet connection"); }
    }

    /** The service answered, but has no usable image. */
    static class ProviderException extends IOException {
        ProviderException(String m) { super(m); }
    }

    static class Item {
        int provider;
        int pos;
        String label;       // dd-MM-yyyy
        String url;
        String altUrl;      // fallback download url
        boolean skip;       // not a usable image (filtered out / missing)
        String key() { return SHORT[provider] + ":" + label; }
        String title() { return SHORT[provider] + " \u00B7 " + label; }
    }

    static int maxPos(int p) { return p == 0 ? 7 : 3650; }

    // ---------- order of services ----------
    static int[] order(int primary, boolean fallback) {
        if (!fallback) return new int[]{primary};
        int[] r = new int[3];
        r[0] = primary;
        int n = 1;
        for (int p : FALLBACK_ORDER) if (p != primary) r[n++] = p;
        return r;
    }

    static String orderText(int[] o) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < o.length; i++) {
            if (i > 0) sb.append(" > ");
            sb.append(SHORT[o[i]]);
        }
        return sb.toString();
    }

    // ---------- error helpers ----------
    static boolean isNetworkError(Throwable e) {
        return e instanceof NoInternetException || e instanceof UnknownHostException || e instanceof SocketTimeoutException
                || e instanceof ConnectException || e instanceof NoRouteToHostException
                || e instanceof SocketException || e instanceof SSLException;
    }

    static String describe(Throwable e) {
        if (e instanceof NoInternetException) return "no internet connection";
        if (e instanceof Net.HttpException) return "server answered HTTP " + ((Net.HttpException) e).code;
        if (e instanceof UnknownHostException) return "cannot find the server (no internet or DNS problem)";
        if (e instanceof SocketTimeoutException) return "connection timed out";
        if (e instanceof ConnectException || e instanceof NoRouteToHostException) return "cannot connect to the server";
        if (e instanceof OutOfMemoryError) return "image too large for the phone's memory";
        String m = e.getMessage();
        return e instanceof ProviderException && m != null ? m
                : e.getClass().getSimpleName() + (m == null ? "" : ": " + m);
    }

    // ---------- lookup ----------
    /** Returns null when pos is outside the available range. */
    static Item get(int p, int pos) throws Exception {
        if (pos < 0 || pos > maxPos(p)) return null;
        String k = p + ":" + pos;
        Item hit = memoGet(k);
        if (hit != null) {
            AppLog.log("[CACHE] " + SHORT[p] + " image #" + pos + " details reused from memory (no server call).");
            return hit;
        }
        Item it;
        switch (p) {
            case 0: it = bing(pos); break;
            case 1: it = wiki(pos); break;
            default: it = picsum(pos); break;
        }
        if (it != null) memoPut(k, it);
        return it;
    }

    // ---------- small in-memory cache of image details ----------
    private static final Map<String, Object[]> MEMO = new HashMap<>();

    private static synchronized Item memoGet(String k) {
        Object[] e = MEMO.get(k);
        if (e != null && System.currentTimeMillis() - (Long) e[1] < MEMO_MS) return (Item) e[0];
        return null;
    }

    private static synchronized void memoPut(String k, Item it) {
        MEMO.put(k, new Object[]{it, System.currentTimeMillis()});
    }

    static synchronized void clearMemo() { MEMO.clear(); }

    // ---------- image file cache ----------
    /** Returns the image file for this item, downloading it only if it is not already saved. */
    static File cachedFile(Item it) throws IOException {
        Context c = AppLog.ctx();
        File dir = new File(c.getCacheDir(), "img");
        if (!dir.exists()) dir.mkdirs();
        File f = new File(dir, SHORT[it.provider] + "_" + it.label + ".img");
        if (f.exists() && f.length() > 0) {
            f.setLastModified(System.currentTimeMillis());
            AppLog.log("[CACHE] Using the saved copy of " + it.title() + " (" + (f.length() / 1024) + " KB). No download needed.");
            return f;
        }
        requireNetwork();
        File tmp = new File(dir, f.getName() + ".part");
        fetchImage(it, tmp);
        if (f.exists()) f.delete();
        if (!tmp.renameTo(f)) throw new IOException("could not save the downloaded image");
        f.setLastModified(System.currentTimeMillis());
        trimCache(dir);
        return f;
    }

    private static void trimCache(File dir) {
        File[] fs = dir.listFiles();
        if (fs == null) return;
        Arrays.sort(fs, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));   // newest first
        long total = 0;
        int n = 0;
        long now = System.currentTimeMillis();
        for (File f : fs) {
            if (f.getName().endsWith(".part")) {
                if (now - f.lastModified() > 10 * 60 * 1000L) f.delete();
                continue;
            }
            n++;
            total += f.length();
            if (n > 1 && (n > MAX_CACHE_FILES || total > MAX_CACHE_BYTES)) {
                AppLog.log("[CACHE] Removing old saved image " + f.getName() + " (keeps the newest " + MAX_CACHE_FILES + ", max 120 MB).");
                f.delete();
            }
        }
    }

    /** Fails at once when the phone has no internet connection at all. */
    private static void requireNetwork() throws IOException {
        boolean ok = true;
        try {
            ConnectivityManager cm = (ConnectivityManager) AppLog.ctx().getSystemService(Context.CONNECTIVITY_SERVICE);
            Network n = cm.getActiveNetwork();
            NetworkCapabilities nc = n == null ? null : cm.getNetworkCapabilities(n);
            ok = nc != null && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (Throwable ignored) {
        }
        if (!ok) {
            AppLog.log("[NET] No active internet connection on the phone, not trying the server.");
            throw new NoInternetException();
        }
    }

    private static String thumbUrl(String orig, int width) {
        String marker = "/wikipedia/commons/";
        int i = orig.indexOf(marker);
        if (i < 0 || orig.contains("/thumb/")) return null;
        String head = orig.substring(0, i + marker.length());
        String rest = orig.substring(i + marker.length());          // 5/58/Name.jpg
        String name = rest.substring(rest.lastIndexOf('/') + 1);
        return head + "thumb/" + rest + "/" + width + "px-" + name;
    }

    /** Starting at pos, move by step until a usable image is found (gives up after a few skipped days). */
    static Item find(int p, int pos, int step) throws Exception {
        for (int i = 0; i < MAX_SKIPS; i++) {
            Item it = get(p, pos);
            if (it == null) return null;
            if (!it.skip) return it;
            pos += step;
        }
        AppLog.log("[TRY] " + SHORT[p] + ": no usable image found after skipping " + MAX_SKIPS + " days");
        return null;
    }

    static void fetchImage(Item it, File f) throws IOException {
        try {
            Net.download(it.url, f);
        } catch (IOException e) {
            if (it.altUrl == null || isNetworkError(e)) throw e;
            AppLog.log("[TRY] " + SHORT[it.provider] + ": first picture address failed (" + describe(e)
                    + "), trying the standard-size picture instead");
            Net.download(it.altUrl, f);
        }
    }

    // ---------- Bing ----------
    private static Item bing(int pos) throws Exception {
        requireNetwork();
        String json = Net.getString("https://www.bing.com/HPImageArchive.aspx?format=js&idx=" + pos + "&n=1&mkt=en-IN");
        JSONArray arr = new JSONObject(json).optJSONArray("images");
        if (arr == null || arr.length() == 0) {
            AppLog.log("[TRY] Bing: no image #" + pos + " in the answer (0 = newest, Bing keeps about 8 days)");
            return null;
        }
        JSONObject o = arr.getJSONObject(0);
        Item it = new Item();
        it.provider = 0;
        it.pos = pos;
        it.url = "https://www.bing.com" + o.optString("urlbase") + "_1080x1920.jpg";   // portrait
        String std = o.optString("url");
        if (!std.isEmpty()) it.altUrl = "https://www.bing.com" + std;                    // landscape fallback
        it.label = bingDate(o);
        AppLog.log("[TRY] Bing: image #" + pos + " is dated " + it.label + " (title: " + o.optString("title") + ")");
        return it;
    }

    private static String bingDate(JSONObject o) {
        try {
            String f = o.optString("fullstartdate");
            if (f.length() >= 12) {
                LocalDateTime t = LocalDateTime.parse(f.substring(0, 12), DateTimeFormatter.ofPattern("yyyyMMddHHmm"));
                return t.atOffset(ZoneOffset.UTC).atZoneSameInstant(ZoneId.of("Asia/Kolkata")).toLocalDate().format(FMT);
            }
        } catch (Exception ignored) {
        }
        try {
            return LocalDate.parse(o.optString("startdate"), DateTimeFormatter.BASIC_ISO_DATE).format(FMT);
        } catch (Exception e) {
            return "?";
        }
    }

    // ---------- Wikimedia Picture of the Day (UTC dates) ----------
    private static Item wiki(int pos) throws Exception {
        requireNetwork();
        LocalDate d = LocalDate.now(ZoneOffset.UTC).minusDays(pos);
        Item it = new Item();
        it.provider = 1;
        it.pos = pos;
        it.label = d.format(FMT);
        it.skip = true;
        String url = String.format(Locale.US, "https://en.wikipedia.org/api/rest_v1/feed/featured/%04d/%02d/%02d",
                d.getYear(), d.getMonthValue(), d.getDayOfMonth());
        String json;
        try {
            json = Net.getString(url);
        } catch (Net.HttpException e) {
            if (e.code == 404) {
                AppLog.log("[TRY] Wikimedia: feed for " + d + " (UTC date) not published (HTTP 404), skipping this day");
                return it;
            }
            throw e;
        }
        JSONObject img = new JSONObject(json).optJSONObject("image");
        if (img == null) {
            AppLog.log("[TRY] Wikimedia: feed for " + d + " has no picture-of-the-day entry, skipping this day");
            return it;
        }
        JSONObject im = img.optJSONObject("image");           // original file
        if (im == null) im = img.optJSONObject("thumbnail");
        if (im == null) {
            AppLog.log("[TRY] Wikimedia: picture entry for " + d + " has no file address, skipping this day");
            return it;
        }
        String src = im.optString("source");
        int q = src.indexOf('?');
        String clean = q >= 0 ? src.substring(0, q) : src;    // the ?utm_... part is not part of the file name
        String low = clean.toLowerCase(Locale.US);
        int w = im.optInt("width");
        int h = im.optInt("height");
        String what = img.optString("title") + " (" + w + "x" + h + ")";
        if (!(low.endsWith(".jpg") || low.endsWith(".jpeg"))) {
            AppLog.log("[TRY] Wikimedia: " + d + " picture " + what + " is not a JPEG photo, skipping this day");
            return it;
        }
        if (w < 1500) {
            AppLog.log("[TRY] Wikimedia: " + d + " picture " + what + " is too small (under 1500 px wide), skipping this day");
            return it;
        }
        it.url = clean;
        it.skip = false;
        String thumb = w > WIKI_WIDTH ? thumbUrl(clean, WIKI_WIDTH) : null;
        if (thumb != null) {
            it.url = thumb;          // about 1-3 MB instead of 20-70 MB
            it.altUrl = clean;       // full original if the smaller one is not available
        }
        AppLog.log("[TRY] Wikimedia: picture of the day for " + d + " (UTC date) is " + what
                + (thumb != null ? ". Will download the " + WIKI_WIDTH + " px wide version, full original only if that fails." : ""));
        return it;
    }

    // ---------- Picsum (seeded by date, so same date = same image) ----------
    private static Item picsum(int pos) {
        LocalDate d = LocalDate.now().minusDays(pos);
        Item it = new Item();
        it.provider = 2;
        it.pos = pos;
        it.label = d.format(FMT);
        it.url = "https://picsum.photos/seed/" + d + "/1080/2400.jpg";
        AppLog.log("[TRY] Picsum: image for date " + d + " (seed = the date, so the same date always gives the same picture)");
        return it;
    }
}
