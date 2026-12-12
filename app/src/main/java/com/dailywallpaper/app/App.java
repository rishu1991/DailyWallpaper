package com.dailywallpaper.app;

import android.app.Application;

public class App extends Application {
    static final String VERSION = "1.1";

    @Override
    public void onCreate() {
        super.onCreate();
        AppLog.init(this);
        AppLog.log("[APP] App process started. This happens when you open the app, when Android wakes the app "
                + "to run the daily job after it was closed or killed, and after the phone boots. Version " + VERSION + ".");
        AppLog.log("[PHONE] " + AppLog.phoneState(this));
    }
}
