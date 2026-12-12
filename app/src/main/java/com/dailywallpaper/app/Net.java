package com.dailywallpaper.app;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

final class Net {
    static class HttpException extends IOException {
        final int code;
        HttpException(int code) { super("HTTP " + code); this.code = code; }
    }

    private static String shortUrl(String u) {
        return u.length() > 140 ? u.substring(0, 140) + "..." : u;
    }

    private static HttpURLConnection open(String u) throws IOException {
        long t0 = System.currentTimeMillis();
        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(60000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", "DailyWallpaper/1.1 (Android personal app)");
        int code;
        try {
            code = c.getResponseCode();
        } catch (IOException e) {
            AppLog.log("[NET] GET " + shortUrl(u) + " -> no response after " + (System.currentTimeMillis() - t0)
                    + " ms: " + e.getClass().getSimpleName() + (e.getMessage() == null ? "" : " (" + e.getMessage() + ")"));
            c.disconnect();
            throw e;
        }
        AppLog.log("[NET] GET " + shortUrl(u) + " -> HTTP " + code + " after " + (System.currentTimeMillis() - t0) + " ms");
        if (code != 200) {
            c.disconnect();
            throw new HttpException(code);
        }
        return c;
    }

    static String getString(String u) throws IOException {
        HttpURLConnection c = open(u);
        try (InputStream in = c.getInputStream(); ByteArrayOutputStream bo = new ByteArrayOutputStream()) {
            copy(in, bo);
            return bo.toString("UTF-8");
        } finally {
            c.disconnect();
        }
    }

    static void download(String u, File f) throws IOException {
        long t0 = System.currentTimeMillis();
        HttpURLConnection c = open(u);
        long total;
        try (InputStream in = c.getInputStream(); FileOutputStream o = new FileOutputStream(f)) {
            total = copy(in, o);
        } finally {
            c.disconnect();
        }
        AppLog.log("[NET] Downloaded " + (total / 1024) + " KB in " + (System.currentTimeMillis() - t0) + " ms");
    }

    private static long copy(InputStream in, OutputStream o) throws IOException {
        byte[] b = new byte[16384];
        int n;
        long total = 0;
        while ((n = in.read(b)) != -1) {
            o.write(b, 0, n);
            total += n;
        }
        return total;
    }
}
