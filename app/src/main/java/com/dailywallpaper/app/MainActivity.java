package com.dailywallpaper.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.TimePickerDialog;
import android.app.WallpaperManager;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Bitmap;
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
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private Spinner spService, spFit;
    private Button btnTime, btnPrev, btnNext, btnSchedule, btnApply, btnExit, btnAbout;
    private Switch swDaily, swLog;
    private CheckBox cbWifi, cbFallback;
    private ImageView ivPreview;
    private ProgressBar progress;
    private TextView tvTitle, tvMsg, tvApplied, tvStatus;

    private SharedPreferences sp;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private int hour = 5, minute = 55, curProvider = 0, curFit = 0;
    private boolean quiet = false;   // true while we change controls from code
    private boolean busy = false;
    private int lastNight;           // last known dark-mode flag

    private Providers.Item curItem;  // image currently in the preview
    private Bitmap curBmp;           // processed (screen-sized) preview bitmap
    private File curSrc;             // downloaded source file of the preview

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        AppLog.init(getApplicationContext());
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
        btnAbout = findViewById(R.id.btnAbout);
        swDaily = findViewById(R.id.swDaily);
        swLog = findViewById(R.id.swLog);
        cbWifi = findViewById(R.id.cbWifi);
        cbFallback = findViewById(R.id.cbFallback);
        ivPreview = findViewById(R.id.ivPreview);
        progress = findViewById(R.id.progress);
        tvTitle = findViewById(R.id.tvTitle);
        tvMsg = findViewById(R.id.tvMsg);
        tvApplied = findViewById(R.id.tvApplied);
        tvStatus = findViewById(R.id.tvStatus);

        spService.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, Providers.NAMES));
        spFit.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, ImageUtil.FIT_NAMES));

        // Show the SAVED schedule on open.
        hour = sp.getInt("s_hour", 5);
        minute = sp.getInt("s_min", 55);
        curProvider = sp.getInt("s_provider", 0);
        curFit = sp.getInt("s_fit", 0);
        boolean wifiOn = sp.getBoolean("s_wifi", false);
        boolean fbOn = sp.getBoolean("s_fallback", true);
        if (b != null && b.containsKey("prov")) {   // screen was rebuilt: keep what the user had selected
            curProvider = b.getInt("prov");
            curFit = b.getInt("fit");
            hour = b.getInt("hour");
            minute = b.getInt("min");
            wifiOn = b.getBoolean("wifi");
            fbOn = b.getBoolean("fb");
            AppLog.log("[UI] Screen rebuilt by Android; the selection you had on screen is restored.");
        }
        lastNight = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        quiet = true;
        spService.setSelection(curProvider, false);
        spFit.setSelection(curFit, false);
        swDaily.setChecked(sp.getBoolean("enabled", false));
        swLog.setChecked(sp.getBoolean("log_on", true));
        cbWifi.setChecked(wifiOn);
        cbFallback.setChecked(fbOn);
        quiet = false;
        updateTimeButton();

        spService.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int i, long id) {
                if (i == curProvider) return;
                curProvider = i;
                AppLog.log("[UI] Service changed to " + Providers.SHORT[i] + " (preview only, not saved until Apply schedule).");
                load(0, 1, true);
            }
            @Override public void onNothingSelected(AdapterView<?> p) { }
        });
        spFit.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int i, long id) {
                if (i == curFit) return;
                curFit = i;
                AppLog.log("[UI] Image fit changed to '" + ImageUtil.FIT_NAMES[i] + "' (not saved until Apply schedule).");
                rerender();
            }
            @Override public void onNothingSelected(AdapterView<?> p) { }
        });

        btnTime.setOnClickListener(v -> new TimePickerDialog(this, (tp, h, m) -> {
            hour = h;
            minute = m;
            updateTimeButton();
            AppLog.log("[UI] Time changed to " + fmtBoth(h, m) + " (not saved until Apply schedule).");
        }, hour, minute, false).show());

        btnPrev.setOnClickListener(v -> step(+1));   // older
        btnNext.setOnClickListener(v -> step(-1));   // newer

        cbWifi.setOnCheckedChangeListener((btn, on) -> {
            if (!quiet) AppLog.log("[UI] 'Wi-Fi only' set to " + (on ? "ON" : "OFF") + " (not saved until Apply schedule).");
        });
        cbFallback.setOnCheckedChangeListener((btn, on) -> {
            if (!quiet) AppLog.log("[UI] 'Use fallback' set to " + (on ? "ON" : "OFF") + " (not saved until Apply schedule).");
        });

        swDaily.setOnCheckedChangeListener((btn, on) -> {
            if (quiet) return;
            if (on) {
                if (!previewOk()) {
                    quiet = true;
                    swDaily.setChecked(false);
                    quiet = false;
                    toast("No image from this provider. Please pick a different provider.");
                    AppLog.log("[UI] Daily switch ON was refused: the preview does not show an image from the selected service.");
                    return;
                }
                saveSchedule();
                AppLog.log("[UI] Daily switch turned ON. Settings saved from the screen (see line above).");
                Scheduler.schedule(this);
                toast("Daily change ON. Next change: " + nextRunText());
            } else {
                AppLog.log("[UI] Daily switch turned OFF. Saved settings are kept, only the schedule is cancelled.");
                Scheduler.cancel(this);
                sp.edit().putBoolean("enabled", false).apply();
                toast("Daily change OFF (settings kept)");
            }
            refreshInfo();
        });

        swLog.setOnCheckedChangeListener((btn, on) -> {
            if (quiet) return;
            if (on) {
                sp.edit().putBoolean("log_on", true).apply();
                boolean ok = AppLog.force("[LOG] Logging turned ON by the user. Entries older than 3 days are removed automatically.");
                toast(ok ? "Log file ON: " + AppLog.PATH : "Log file could not be written: " + AppLog.status);
            } else {
                AppLog.force("[LOG] Logging turned OFF by the user. Nothing more is recorded until it is turned ON again; this file stays as it is.");
                sp.edit().putBoolean("log_on", false).apply();
                toast("Log file OFF (old file kept)");
            }
        });

        btnSchedule.setOnClickListener(v -> {
            if (!previewOk()) {
                toast("No image from this provider. Please pick a different provider.");
                AppLog.log("[UI] 'Apply schedule & image' refused: the preview does not show an image from the selected service. Nothing saved.");
                return;
            }
            saveSchedule();
            quiet = true;
            swDaily.setChecked(true);
            quiet = false;
            AppLog.log("[UI] Button 'Apply schedule & image' pressed.");
            Scheduler.schedule(this);
            toast("Schedule saved. Next change: " + nextRunText());
            applyNow("Apply schedule & image");
        });
        btnApply.setOnClickListener(v -> {
            AppLog.log("[UI] Button 'Apply image only' pressed (the saved schedule is not touched).");
            applyNow("Apply image only");
        });
        btnAbout.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle("Daily Wallpaper Changer")
                .setMessage("Version " + App.VERSION
                        + "\n\nCoded by Claude (Anthropic) for Rishu."
                        + "\n\nImages come from Bing Daily, Wikimedia Commons (Picture of the Day) and Picsum."
                        + "\n\nLog file: " + AppLog.PATH + "\n(keeps the last 3 days while 'Write log file' is on)"
                        + "\nLog status: " + AppLog.status)
                .setPositiveButton("OK", null)
                .show());
        btnExit.setOnClickListener(v -> {
            AppLog.log("[UI] Exit pressed. The screen closes; the daily job stays scheduled in Android.");
            finishAffinity();
        });

        refreshInfo();
        AppLog.log("[UI] Screen opened. Saved schedule: " + describeSaved());
        load(0, 1, true);
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("prov", curProvider);
        out.putInt("fit", curFit);
        out.putInt("hour", hour);
        out.putInt("min", minute);
        out.putBoolean("wifi", cbWifi.isChecked());
        out.putBoolean("fb", cbFallback.isChecked());
    }

    @Override
    public void onConfigurationChanged(Configuration nc) {
        super.onConfigurationChanged(nc);
        int night = nc.uiMode & Configuration.UI_MODE_NIGHT_MASK;
        AppLog.log("[UI] Phone configuration changed (dark mode " + (night == Configuration.UI_MODE_NIGHT_YES ? "ON" : "OFF")
                + ", orientation=" + nc.orientation + ", density=" + nc.densityDpi + ", fontScale=" + nc.fontScale
                + "). The screen is kept as it is.");
        if (night != lastNight) {
            lastNight = night;
            AppLog.log("[UI] Dark/light mode changed, rebuilding the screen to apply the new colours (your selection is restored).");
            recreate();
        }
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
                .putBoolean("s_fallback", cbFallback.isChecked())
                .putBoolean("enabled", true)
                .apply();
        AppLog.log("[UI] Settings saved: " + describeSaved());
    }

    private String describeSaved() {
        return "service=" + Providers.SHORT[sp.getInt("s_provider", 0)]
                + ", time=" + fmtBoth(sp.getInt("s_hour", 5), sp.getInt("s_min", 55))
                + ", fit=" + ImageUtil.FIT_NAMES[Math.max(0, Math.min(2, sp.getInt("s_fit", 0)))]
                + ", wifi-only=" + (sp.getBoolean("s_wifi", false) ? "yes" : "no")
                + ", fallback=" + (sp.getBoolean("s_fallback", true) ? "on" : "off")
                + ", daily switch=" + (sp.getBoolean("enabled", false) ? "ON" : "OFF");
    }

    private void updateTimeButton() { btnTime.setText("Time " + fmt12(hour, minute)); }

    private static String fmt(int h, int m) { return String.format(Locale.US, "%02d:%02d", h, m); }

    private static String fmt12(int h, int m) {
        return String.format(Locale.US, "%02d:%02d %s", h % 12 == 0 ? 12 : h % 12, m, h < 12 ? "AM" : "PM");
    }

    private static String fmtBoth(int h, int m) { return fmt(h, m) + " (" + fmt12(h, m) + ")"; }

    private String nextRunText() {
        long p = sp.getLong("planned_at", 0);
        if (!sp.getBoolean("enabled", false) || p <= 0) return "none";
        long now = System.currentTimeMillis();
        String when = new SimpleDateFormat("dd-MM hh:mm a", Locale.US).format(new Date(p));
        return when + (p > now ? " (in " + AppLog.dur(p - now) + ")" : " (due now)");
    }

    private void refreshInfo() {
        tvApplied.setText("Applied: " + sp.getString("applied_title", "\u2014"));
        boolean on = sp.getBoolean("enabled", false);
        String sched = on
                ? "ON \u00B7 " + Providers.SHORT[sp.getInt("s_provider", 0)] + " at "
                + fmt12(sp.getInt("s_hour", 5), sp.getInt("s_min", 55))
                + (sp.getBoolean("s_fallback", true) ? " \u00B7 fallback" : "")
                : "OFF";
        tvStatus.setText("Daily: " + sched + "\nNext run: " + nextRunText()
                + "\nLast auto-change: " + sp.getString("status", "\u2014"));
    }

    /** True when the preview shows a loaded image that belongs to the service selected in the dropdown. */
    private boolean previewOk() {
        return curItem != null && curBmp != null && curItem.provider == curProvider;
    }

    // ---------- preview loading ----------
    private void step(int delta) {
        if (curItem == null) { load(0, 1, true); return; }   // after a failure the arrows act as Retry
        load(curItem.pos + delta, delta, false);
    }

    private void load(final int startPos, final int dir, final boolean first) {
        setBusy(true);
        final int prov = curProvider;
        final int fit = curFit;
        AppLog.log("[UI] Preview: loading from " + Providers.SHORT[prov] + " (start position " + startPos
                + ", 0 = newest; direction " + (first ? "newest first" : dir < 0 ? "newer" : "older") + ").");
        io.execute(() -> {
            long t0 = System.currentTimeMillis();
            try {
                Providers.Item it = Providers.find(prov, startPos, dir);
                if (it == null) {
                    AppLog.log("[UI] Preview: " + Providers.SHORT[prov] + " has no "
                            + (first ? "usable image" : dir < 0 ? "newer image" : "older image") + ".");
                    ui.post(() -> {
                        setBusy(false);
                        if (first) showFailure(prov, "No usable image found");
                        else toast(dir < 0 ? "No newer image available" : "No older image available");
                    });
                    return;
                }
                File f = Providers.cachedFile(it);
                Bitmap bmp = ImageUtil.render(f, fit);
                AppLog.log("[UI] Preview ready: " + it.title() + " in " + (System.currentTimeMillis() - t0)
                        + " ms. " + ImageUtil.lastInfo);
                ui.post(() -> {
                    curItem = it;
                    curBmp = bmp;
                    curSrc = f;
                    ivPreview.setImageBitmap(bmp);
                    tvMsg.setVisibility(View.GONE);
                    tvTitle.setText(it.title());
                    setBusy(false);
                });
            } catch (Throwable e) {
                AppLog.log("[UI] Preview FAILED for " + Providers.SHORT[prov] + ": " + Providers.describe(e)
                        + " (" + e.getClass().getSimpleName() + ") after " + (System.currentTimeMillis() - t0) + " ms.");
                ui.post(() -> {
                    setBusy(false);
                    showFailure(prov, Providers.describe(e));
                });
            }
        });
    }

    private void showFailure(int prov, String reason) {
        curItem = null;
        curBmp = null;
        curSrc = null;
        ivPreview.setImageDrawable(null);
        tvMsg.setText("Provider unavailable\n" + reason);
        tvMsg.setVisibility(View.VISIBLE);
        tvTitle.setText(Providers.SHORT[prov] + " \u00B7 \u2014");
        updateButtons();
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
                AppLog.log("[UI] Preview re-processed with the new fit. " + ImageUtil.lastInfo);
                ui.post(() -> {
                    curBmp = bmp;
                    ivPreview.setImageBitmap(bmp);
                    setBusy(false);
                });
            } catch (Throwable e) {
                AppLog.log("[UI] Re-processing FAILED: " + Providers.describe(e));
                ui.post(() -> { setBusy(false); toast(Providers.describe(e)); });
            }
        });
    }

    // ---------- apply ----------
    private void applyNow(final String why) {
        final Bitmap b = curBmp;
        final Providers.Item it = curItem;
        if (b == null || it == null) { toast("No image loaded yet"); return; }
        setBusy(true);
        AppLog.log("[UI] " + why + ": setting " + it.title() + " as the HOME-screen wallpaper (lock screen is not touched).");
        io.execute(() -> {
            try {
                WallpaperManager.getInstance(getApplicationContext())
                        .setBitmap(b, null, true, WallpaperManager.FLAG_SYSTEM);
                sp.edit().putString("applied_key", it.key()).putString("applied_title", it.title()).apply();
                AppLog.log("[UI] Wallpaper set OK: " + it.title());
                ui.post(() -> { setBusy(false); toast("Home wallpaper set"); refreshInfo(); });
            } catch (Throwable e) {
                AppLog.log("[UI] Wallpaper set FAILED: " + Providers.describe(e));
                ui.post(() -> { setBusy(false); toast("Failed: " + Providers.describe(e)); });
            }
        });
    }

    // ---------- helpers ----------
    private void setBusy(boolean b) {
        busy = b;
        progress.setVisibility(b ? View.VISIBLE : View.GONE);
        btnPrev.setEnabled(!b);
        btnNext.setEnabled(!b);
        spService.setEnabled(!b);
        spFit.setEnabled(!b);
        updateButtons();
    }

    private void updateButtons() {
        boolean ok = !busy && curBmp != null && curItem != null;
        btnApply.setEnabled(ok);
        btnSchedule.setEnabled(ok);
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }
}
