// SPDX-License-Identifier: GPL-3.0-only
package com.garry.health;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.content.res.TypedArray;
import android.os.Build;
import android.view.View;
import android.view.Window;

/** Shared preference keys and light/dark/system theme helpers. */
public final class ThemeHelper {
    public static final String PREFS = "settings";
    public static final String KEY_THEME = "theme";
    public static final String KEY_AGE = "age";
    public static final String KEY_DURATION_SEC = "duration_sec";
    public static final String KEY_DETAILED_WAVEFORM = "detailed_waveform";
    public static final String KEY_LOGGING_ENABLED = "logging_enabled";

    public static final String THEME_SYSTEM = "system";
    public static final String THEME_DARK = "dark";
    public static final String THEME_LIGHT = "light";

    /** Sentinel returned by {@link #getAge(Context)} when no age is configured. */
    public static final int NO_AGE = -1;
    public static final int MIN_AGE = 0;
    public static final int MAX_AGE = 120;
    public static final int DEFAULT_DURATION_SEC = 30;
    public static final int MIN_DURATION_SEC = 10;
    public static final int MAX_DURATION_SEC = 120;

    private ThemeHelper() {
    }

    public static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static String getTheme(Context context) {
        String t = prefs(context).getString(KEY_THEME, THEME_SYSTEM);
        if (THEME_DARK.equals(t) || THEME_LIGHT.equals(t)) return t;
        return THEME_SYSTEM;
    }

    /** Returns the configured age in years, or {@link #NO_AGE} when unset. */
    public static int getAge(Context context) {
        SharedPreferences p = prefs(context);
        if (!p.contains(KEY_AGE)) return NO_AGE;
        int a = p.getInt(KEY_AGE, NO_AGE);
        if (a == NO_AGE) return NO_AGE;
        return Math.max(MIN_AGE, Math.min(MAX_AGE, a));
    }

    public static boolean hasAge(Context context) {
        return getAge(context) != NO_AGE;
    }

    public static void setAge(Context context, int age) {
        int clamped = Math.max(MIN_AGE, Math.min(MAX_AGE, age));
        prefs(context).edit().putInt(KEY_AGE, clamped).apply();
    }

    public static void clearAge(Context context) {
        prefs(context).edit().remove(KEY_AGE).apply();
    }

    public static int getDurationSec(Context context) {
        int d = prefs(context).getInt(KEY_DURATION_SEC, DEFAULT_DURATION_SEC);
        return Math.max(MIN_DURATION_SEC, Math.min(MAX_DURATION_SEC, d));
    }

    public static boolean getDetailedWaveform(Context context) {
        return prefs(context).getBoolean(KEY_DETAILED_WAVEFORM, false);
    }

    public static int themeResId(Context context) {
        return R.style.AppTheme;
    }

    /**
     * Wraps the base context so an explicit in-app Dark/Light choice resolves
     * the matching night-qualified system theme Must be used from
     * Activity.attachBaseContext before any resources are created.
     */
    public static Context wrapBaseContext(Context base) {
        String t = getTheme(base);
        if (!THEME_DARK.equals(t) && !THEME_LIGHT.equals(t)) return base;
        Configuration config = new Configuration(base.getResources().getConfiguration());
        int mode = THEME_DARK.equals(t)
                ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO;
        config.uiMode = (config.uiMode & ~Configuration.UI_MODE_NIGHT_MASK) | mode;
        return base.createConfigurationContext(config);
    }

    /**
     * Applies the system-derived DeviceDefault.Settings theme. Call before
     * Activity.onCreate/setContentView. Follow-system keeps the system night
     * mode; explicit Dark/Light already wrapped the base context.
     */
    public static void applyTheme(Activity activity) {
        activity.setTheme(themeResId(activity));
    }

    public static int resolveColor(Context context, int attr, int fallback) {
        TypedArray ta = context.obtainStyledAttributes(new int[]{attr});
        int color = ta.getColor(0, fallback);
        ta.recycle();
        return color;
    }

    public static int themeBackground(Context context) {
        return resolveColor(context, android.R.attr.colorBackground, 0xFF000000) | 0xFF000000;
    }

    public static boolean isDarkColor(int color) {
        double r = ((color >> 16) & 0xFF) / 255.0;
        double g = ((color >> 8) & 0xFF) / 255.0;
        double b = (color & 0xFF) / 255.0;
        return 0.2126 * r + 0.7152 * g + 0.0722 * b < 0.5;
    }

    public static int blend(int base, int over, float fraction) {
        int br = (base >> 16) & 0xFF, bg = (base >> 8) & 0xFF, bb = base & 0xFF;
        int or = (over >> 16) & 0xFF, og = (over >> 8) & 0xFF, ob = over & 0xFF;
        int r = Math.round(br + (or - br) * fraction);
        int g = Math.round(bg + (og - bg) * fraction);
        int b = Math.round(bb + (ob - bb) * fraction);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    /** Colors the status/navigation bars to match the current app theme. */
    public static void applySystemBars(Activity activity, int bgColor, boolean dark) {
        Window window = activity.getWindow();
        window.setStatusBarColor(bgColor);
        window.setNavigationBarColor(bgColor);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.setNavigationBarContrastEnforced(false);
        }
        View decor = window.getDecorView();
        int flags = decor.getSystemUiVisibility();
        int lightFlags = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            lightFlags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        if (dark) {
            flags &= ~lightFlags;
        } else {
            flags |= lightFlags;
        }
        decor.setSystemUiVisibility(flags);
    }
}
