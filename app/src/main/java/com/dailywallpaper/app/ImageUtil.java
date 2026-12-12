package com.dailywallpaper.app;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.Build;
import android.util.DisplayMetrics;
import android.view.WindowManager;

import java.io.File;
import java.io.IOException;
import java.util.Locale;

final class ImageUtil {
    static final String[] FIT_NAMES = {"Auto", "Fill (center crop)", "Fit (blurred sides)"};

    /** Plain-English description of what the last render() did, for the log. */
    static volatile String lastInfo = "";

    /** Portrait screen size {width, height} in pixels. */
    static int[] screen() {
        int w, h;
        try {
            // Full physical screen (includes the status and navigation bar areas).
            WindowManager wm = (WindowManager) AppLog.ctx().getSystemService(Context.WINDOW_SERVICE);
            if (Build.VERSION.SDK_INT >= 30) {
                Rect b = wm.getMaximumWindowMetrics().getBounds();
                w = b.width();
                h = b.height();
            } else {
                DisplayMetrics dm = new DisplayMetrics();
                wm.getDefaultDisplay().getRealMetrics(dm);
                w = dm.widthPixels;
                h = dm.heightPixels;
            }
        } catch (Throwable e) {
            DisplayMetrics dm = Resources.getSystem().getDisplayMetrics();
            w = dm.widthPixels;
            h = dm.heightPixels;
        }
        return new int[]{Math.min(w, h), Math.max(w, h)};
    }

    /** fitMode: 0 = Auto, 1 = Fill (center crop), 2 = Fit (blurred sides). Returns a bitmap exactly screen-sized. */
    static Bitmap render(File f, int fitMode) throws IOException {
        int[] s = screen();
        int W = s[0], H = s[1];

        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), o);
        int iw = o.outWidth, ih = o.outHeight;
        if (iw <= 0 || ih <= 0) {
            f.delete();   // damaged cache file: it will be downloaded again next time
            throw new IOException("Bad image file");
        }

        double t = (double) W / H;       // screen aspect
        double a = (double) iw / ih;     // image aspect
        double lost = a > t ? 1 - t / a : 1 - a / t;   // share of the image a crop would discard
        boolean crop;
        if (fitMode == 1) crop = true;
        else if (fitMode == 2) crop = false;
        else crop = lost <= 0.40;

        // Decode at reduced size to save memory (never much below the size we need).
        double need = crop ? Math.max((double) W / iw, (double) H / ih)
                           : Math.min((double) W / iw, (double) H / ih);
        int sample = 1;
        while (1.0 / (sample * 2) >= 0.8 * need) sample *= 2;

        lastInfo = "image " + iw + "x" + ih + ", screen " + W + "x" + H + ", fit setting '"
                + FIT_NAMES[Math.max(0, Math.min(2, fitMode))] + "' (cropping would cut "
                + Math.round(lost * 100) + "% of the image) -> used "
                + (crop ? "center-crop (fills the screen)" : "fit with blurred sides (whole picture visible)")
                + ", decoded at 1/" + sample + " size";

        o = new BitmapFactory.Options();
        o.inSampleSize = sample;
        Bitmap src = BitmapFactory.decodeFile(f.getPath(), o);
        if (src == null) {
            f.delete();
            throw new IOException("Cannot decode image");
        }

        Bitmap out = crop ? cropFill(src, W, H) : fitBlur(src, W, H);
        if (out != src) src.recycle();
        return out;
    }

    private static Bitmap cropFill(Bitmap src, int W, int H) {
        double t = (double) W / H;
        int sw = src.getWidth(), sh = src.getHeight();
        int cw = sw, ch = sh;
        if ((double) sw / sh > t) cw = (int) Math.round(sh * t);
        else ch = (int) Math.round(sw / t);
        cw = Math.max(1, Math.min(cw, sw));
        ch = Math.max(1, Math.min(ch, sh));
        Bitmap c = Bitmap.createBitmap(src, (sw - cw) / 2, (sh - ch) / 2, cw, ch);
        Bitmap r = Bitmap.createScaledBitmap(c, W, H, true);
        if (c != src && c != r) c.recycle();
        return r;
    }

    private static Bitmap fitBlur(Bitmap src, int W, int H) {
        Bitmap bg = cropFill(src, Math.max(1, W / 20), Math.max(1, H / 20));   // tiny copy, upscaled = blur
        Bitmap out = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(out);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        cv.drawBitmap(bg, null, new Rect(0, 0, W, H), p);
        cv.drawColor(0x55000000);                                              // dim the background
        float sc = Math.min((float) W / src.getWidth(), (float) H / src.getHeight());
        int dw = Math.round(src.getWidth() * sc), dh = Math.round(src.getHeight() * sc);
        int l = (W - dw) / 2, tp = (H - dh) / 2;
        cv.drawBitmap(src, null, new Rect(l, tp, l + dw, tp + dh), p);
        bg.recycle();
        return out;
    }
}
