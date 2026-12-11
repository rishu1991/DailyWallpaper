package com.dailywallpaper.app;

import android.content.Context;
import android.content.SharedPreferences;

final class Prefs {
    static SharedPreferences get(Context c) {
        return c.getSharedPreferences("dw", Context.MODE_PRIVATE);
    }
    static void setStatus(Context c, String s) {
        get(c).edit().putString("status", s).apply();
    }
}
