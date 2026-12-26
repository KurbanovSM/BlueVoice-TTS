package ru.luna.bluetts;
import android.content.Context;
import android.content.SharedPreferences;

public final class SafeLaunchTest {
    private static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    private static long now = 100;
    private static void launch(SharedPreferences p, String reason, boolean safe) {
        now += 100;
        EngineCrashGuard.Exit exit = reason == null ? null :
                new EngineCrashGuard.Exit(now - 1, reason.isEmpty() ? null : reason, 0);
        EngineCrashGuard.onStart(p, now, "0.2.3", "device", exit);
        check(EngineCrashGuard.safeMode(p) == safe);
        if (safe) check(new EngineCrashGuard(p).paused() && !EngineCrashGuard.report(p).isEmpty());
    }
    public static void main(String[] args) {
        Context c = new Context();
        SharedPreferences p = c.getSharedPreferences(EngineCrashGuard.PREFS, 0);
        launch(p, null, false);
        new EngineCrashGuard(p).finish(true);
        launch(p, "Java", false);
        launch(p, "", false); // Known non-crash exit breaks the streak.
        launch(p, "Java", false);
        launch(p, "Native", true);
        String report = EngineCrashGuard.report(p);
        launch(p, null, true);
        check(report.equals(EngineCrashGuard.report(p)));
        check(EngineCrashGuard.retry(p) && !EngineCrashGuard.safeMode(p));
        check(new EngineCrashGuard(p).paused());
        launch(p, "Java", true);
        check(EngineCrashGuard.retry(p));
        new EngineCrashGuard(p).finish(true);
        launch(p, "Java", false);
        new EngineCrashGuard(p).mark("синтез", 0);
        launch(p, "", false);
        for (int i = 0; i < 2; i++) {
            new EngineCrashGuard(p).mark("загрузка", 0);
            launch(p, null, i == 1);
        }
        check(EngineCrashGuard.report(p).contains("причина неизвестна"));
        System.out.println("PASS: consecutive failures, recovery persistence, retry, reset and missing OS history");
    }
}
