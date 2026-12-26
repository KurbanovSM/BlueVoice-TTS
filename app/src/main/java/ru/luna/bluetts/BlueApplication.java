package ru.luna.bluetts;

import android.app.ActivityManager;
import android.app.Application;
import android.app.ApplicationExitInfo;
import android.os.Build;
import java.util.List;

/** Runs once before either the activity or the system TTS service can warm up. */
public final class BlueApplication extends Application {
    @Override public void onCreate() {
        super.onCreate();
        long started = System.currentTimeMillis();
        EngineCrashGuard.Exit exit = null;
        if (Build.VERSION.SDK_INT >= 30) {
            try { exit = Api30.latest(this); }
            catch (RuntimeException ignored) {} // Some ROMs restrict exit history.
        }
        try {
            String version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            EngineCrashGuard.onStart(getSharedPreferences(EngineCrashGuard.PREFS, MODE_PRIVATE),
                    started, version, Build.MANUFACTURER + " " + Build.MODEL +
                    ", Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")", exit);
        } catch (android.content.pm.PackageManager.NameNotFoundException | RuntimeException ignored) {
            // Diagnostics must never prevent access to settings.
        }
    }

    private static final class Api30 {
        static EngineCrashGuard.Exit latest(Application app) {
            List<ApplicationExitInfo> list = app.getSystemService(ActivityManager.class)
                    .getHistoricalProcessExitReasons(app.getPackageName(), 0, 1);
            if (list.isEmpty()) return null;
            ApplicationExitInfo info = list.get(0);
            String reason;
            switch (info.getReason()) {
                case ApplicationExitInfo.REASON_CRASH: reason = "Java"; break;
                case ApplicationExitInfo.REASON_CRASH_NATIVE: reason = "Native"; break;
                case ApplicationExitInfo.REASON_ANR: reason = "ANR"; break;
                case ApplicationExitInfo.REASON_INITIALIZATION_FAILURE: reason = "Сбой запуска"; break;
                default: reason = null; // Known exit without a confirmed crash.
            }
            return new EngineCrashGuard.Exit(info.getTimestamp(), reason, info.getStatus());
        }
    }
}
