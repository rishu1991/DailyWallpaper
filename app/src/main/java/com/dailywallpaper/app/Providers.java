package com.dailywallpaper.app;

import org.json.JSONArray;
import org.json.JSONObject;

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
import java.util.Locale;

import javax.net.ssl.SSLException;

/** Image sources. pos 0 = newest image, larger pos = older. No API keys needed. */
final class Providers {
    static final String[] NAMES = {"Bing Daily", "Wikimedia Picture of the Day", "Picsum (random, date-seeded)"};
    static final String[] SHORT = {"Bing", "Wikimedia", "Picsum"};
    static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("dd-MM-yyyy");

    /** Fallback preference: Bing, then Picsum, then Wikimedia (the chosen service is always tried first). */
    private static final int[] FALLBACK_ORDER = {0, 2, 1};
    private static final int MAX_SKIPS = 8;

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
        return e instanceof UnknownHostException || e instanceof SocketTimeoutException
                || e instanceof ConnectException || e instanceof NoRouteToHostException
                || e instanceof SocketException || e instanceof SSLException;
    }

    static String describe(Throwable e) {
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
        switch (p) {
            case 0: return bing(pos);
            case 1: return wiki(pos);
            default: return picsum(pos);
        }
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
        AppLog.log("[TRY] Wikimedia: picture of the day for " + d + " (UTC date) is " + what);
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
