package com.dailywallpaper.app;

import android.app.Activity;
import android.app.TimePickerDialog;
import android.app.WallpaperManager;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private Spinner spService, spFit;
    private Button btnTime, btnPrev, btnNext, btnSchedule, btnApply, btnExit;
    private Switch swDaily;
    private CheckBox cbWifi;
    private ImageView ivPreview;
    private ProgressBar progress;
    private TextView tvTitle, tvApplied, tvStatus;

    private SharedPreferences sp;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private int hour = 5, minute = 55, curProvider = 0, curFit = 0;
    private boolean quiet = false;   // true while we change controls from code

    private Providers.Item curItem;  // image currently in the preview
    private Bitmap curBmp;           // processed (screen-sized) preview bitmap
    private File curSrc;             // downloaded source file of the preview

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_main);
        sp = Prefs.get(this);

        spService = findViewById(R.id.spService);
        spFit = findViewById(R.id.spFit);
        btnTime = findViewById(R.id.btnTime);
        btnPrev = findViewById(R.id.btnPrev);
        btnNext = findViewById(R.id.btnNext);
        btnSchedule = findViewById(R.id.btnSchedule);
        btnApply = findViewById(R.id.btnApply);
        btnExit = findViewById(R.id.btnExit);
        swDaily = findViewById(R.id.swDaily);
        cbWifi = findViewById(R.id.cbWifi);
        ivPreview = findViewById(R.id.ivPreview);
        progress = findViewById(R.id.progress);
        tvTitle = findViewById(R.id.tvTitle);
        tvApplied = findViewById(R.id.tvApplied);
        tvStatus = findViewById(R.id.tvStatus);

        spService.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, Providers.NAMES));
        String[] fits = {"Auto (recommended)", "Fill (center crop)", "Fit (blurred sides)"};
        spFit.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, fits));

        // Show the SAVED schedule on open.
        hour = sp.getInt("s_hour", 5);
        minute = sp.getInt("s_min", 55);
        curProvider = sp.getInt("s_provider", 0);
        curFit = sp.getInt("s_fit", 0);
        quiet = true;
        spService.setSelection(curProvider, false);
        spFit.setSelection(curFit, false);
        swDaily.setChecked(sp.getBoolean("enabled", false));
        cbWifi.setChecked(sp.getBoolean("s_wifi", false));
        quiet = false;
        updateTimeButton();

        spService.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int i, long id) {
                if (i == curProvider) return;
                curProvider = i;
                load(0, 1, true);
            }
            @Override public void onNothingSelected(AdapterView<?> p) { }
        });
        spFit.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int i, long id) {
                if (i == curFit) return;
                curFit = i;
                rerender();
            }
            @Override public void onNothingSelected(AdapterView<?> p) { }
        });

        btnTime.setOnClickListener(v -> new TimePickerDialog(this, (tp, h, m) -> {
            hour = h;
            minute = m;
            updateTimeButton();
        }, hour, minute, true).show());

        btnPrev.setOnClickListener(v -> step(+1));   // older
        btnNext.setOnClickListener(v -> step(-1));   // newer

        swDaily.setOnCheckedChangeListener((btn, on) -> {
            if (quiet) return;
            if (on) {
                saveSchedule();
                Scheduler.schedule(this);
                toast("Daily change ON at " + fmt(hour, minute));
            } else {
                Scheduler.cancel(this);
                sp.edit().putBoolean("enabled", false).apply();
                toast("Daily change OFF (settings kept)");
            }
            refreshInfo();
        });

        btnSchedule.setOnClickListener(v -> {
            saveSchedule();
            quiet = true;
            swDaily.setChecked(true);
            quiet = false;
            Scheduler.schedule(this);
            toast("Schedule saved: " + Providers.SHORT[curProvider] + " at " + fmt(hour, minute));
            applyNow();
        });
        btnApply.setOnClickListener(v -> applyNow());
        btnExit.setOnClickListener(v -> finishAffinity());   // the daily job lives in WorkManager, not in this screen

        refreshInfo();
        load(0, 1, true);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (sp != null) refreshInfo();
    }

    // ---------- settings ----------
    private void saveSchedule() {
        sp.edit()
                .putInt("s_provider", curProvider)
                .putInt("s_hour", hour)
                .putInt("s_min", minute)
                .putInt("s_fit", curFit)
                .putBoolean("s_wifi", cbWifi.isChecked())
                .putBoolean("enabled", true)
                .apply();
    }

    private void updateTimeButton() { btnTime.setText(fmt(hour, minute)); }

    private static String fmt(int h, int m) { return String.format(Locale.US, "%02d:%02d", h, m); }

    private void refreshInfo() {
        tvApplied.setText("Currently applied: " + sp.getString("applied_title", "\u2014"));
        boolean on = sp.getBoolean("enabled", false);
        String sched = on
                ? "ON \u00B7 " + Providers.SHORT[sp.getInt("s_provider", 0)] + " at " + fmt(sp.getInt("s_hour", 5), sp.getInt("s_min", 55))
                : "OFF";
        tvStatus.setText("Daily change: " + sched + "\nLast auto-change: " + sp.getString("status", "\u2014"));
    }

    // ---------- preview loading ----------
    private void step(int delta) {
        if (curItem == null) { load(0, 1, true); return; }
        load(curItem.pos + delta, delta, false);
    }

    private void load(final int startPos, final int dir, final boolean first) {
        setBusy(true);
        final int prov = curProvider;
        final int fit = curFit;
        io.execute(() -> {
            try {
                Providers.Item it = Providers.find(prov, startPos, dir);
                if (it == null) {
                    ui.post(() -> {
                        setBusy(false);
                        toast(first ? "No image available" : (dir < 0 ? "No newer image available" : "No older image available"));
                        showCachedIfNone();
                    });
                    return;
                }
                File f = new File(getCacheDir(), "preview_src.img");
                Providers.fetchImage(it, f);
                Bitmap bmp = ImageUtil.render(f, fit);
                saveCachedPreview(bmp, it.title());
                ui.post(() -> {
                    curItem = it;
                    curBmp = bmp;
                    curSrc = f;
                    ivPreview.setImageBitmap(bmp);
                    tvTitle.setText(it.title());
                    setBusy(false);
                });
            } catch (Throwable e) {
                ui.post(() -> {
                    setBusy(false);
                    toast(friendly(e));
                    showCachedIfNone();
                });
            }
        });
    }

    /** Re-process the already downloaded image with a different fit mode (no new download). */
    private void rerender() {
        final File src = curSrc;
        if (src == null || curItem == null || !src.exists()) { toast("Load an image first"); return; }
        setBusy(true);
        final int fit = curFit;
        io.execute(() -> {
            try {
                Bitmap bmp = ImageUtil.render(src, fit);
                ui.post(() -> {
                    curBmp = bmp;
                    ivPreview.setImageBitmap(bmp);
                    setBusy(false);
                });
            } catch (Throwable e) {
                ui.post(() -> { setBusy(false); toast(friendly(e)); });
            }
        });
    }

    private void showCachedIfNone() {
        if (curBmp != null) return;
        File f = new File(getCacheDir(), "last_preview.jpg");
        if (!f.exists()) return;
        Bitmap b = BitmapFactory.decodeFile(f.getPath());
        if (b != null) {
            ivPreview.setImageBitmap(b);
            tvTitle.setText("(offline) " + sp.getString("last_title", ""));
        }
    }

    private void saveCachedPreview(Bitmap b, String title) {
        try (FileOutputStream o = new FileOutputStream(new File(getCacheDir(), "last_preview.jpg"))) {
            Bitmap s = Bitmap.createScaledBitmap(b, Math.max(1, b.getWidth() / 2), Math.max(1, b.getHeight() / 2), true);
            s.compress(Bitmap.CompressFormat.JPEG, 85, o);
            sp.edit().putString("last_title", title).apply();
        } catch (Exception ignored) { }
    }

    // ---------- apply ----------
    private void applyNow() {
        final Bitmap b = curBmp;
        final Providers.Item it = curItem;
        if (b == null || it == null) { toast("No image loaded yet"); return; }
        setBusy(true);
        io.execute(() -> {
            try {
                WallpaperManager.getInstance(getApplicationContext())
                        .setBitmap(b, null, true, WallpaperManager.FLAG_SYSTEM);   // home screen only; lock screen untouched
                sp.edit().putString("applied_key", it.key()).putString("applied_title", it.title()).apply();
                ui.post(() -> { setBusy(false); toast("Home wallpaper set"); refreshInfo(); });
            } catch (Throwable e) {
                ui.post(() -> { setBusy(false); toast("Failed: " + friendly(e)); });
            }
        });
    }

    // ---------- helpers ----------
    private void setBusy(boolean busy) {
        progress.setVisibility(busy ? View.VISIBLE : View.GONE);
        boolean en = !busy;
        btnPrev.setEnabled(en);
        btnNext.setEnabled(en);
        btnApply.setEnabled(en);
        btnSchedule.setEnabled(en);
        spService.setEnabled(en);
        spFit.setEnabled(en);
    }

    private String friendly(Throwable e) {
        if (e instanceof java.net.UnknownHostException || e instanceof java.net.SocketTimeoutException
                || e instanceof java.net.ConnectException) return "No internet connection";
        if (e instanceof Net.HttpException) return "Server error (" + ((Net.HttpException) e).code + ")";
        if (e instanceof OutOfMemoryError) return "Image too large for this phone";
        String m = e.getMessage();
        return m == null ? e.getClass().getSimpleName() : m;
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }
}
