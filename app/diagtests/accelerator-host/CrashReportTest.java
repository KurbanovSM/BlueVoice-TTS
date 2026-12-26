package ru.luna.bluetts;

import android.content.Context;
import android.content.SharedPreferences;

public final class CrashReportTest {
    private static void check(boolean ok) { if (!ok) throw new AssertionError(); }

    public static void main(String[] args) {
        SharedPreferences p = new Context().getSharedPreferences(EngineCrashGuard.PREFS, 0);
        EngineCrashGuard guard = new EngineCrashGuard(p);
        guard.finish(true);
        EngineCrashGuard.onStart(p, 100, "0.2.3", "device", new EngineCrashGuard.Exit(10, "Java", 0));
        check(EngineCrashGuard.report(p).isEmpty() && !new EngineCrashGuard(p).paused());

        guard.mark("синтез", SpeechHost.VULKAN);
        EngineCrashGuard.Exit crash = new EngineCrashGuard.Exit(125, "Native", 11);
        EngineCrashGuard.onStart(p, 150, "next", "device", crash);
        String report = EngineCrashGuard.report(p);
        check(report.contains("0.2.3") && report.contains("синтез, Vulkan") && report.contains("Native (status 11)"));
        guard = new EngineCrashGuard(p);
        check(guard.paused());
        guard.mark("загрузка", SpeechHost.CPU);
        guard.finish(false);
        EngineCrashGuard.onStart(p, 200, "next", "device", null);
        guard = new EngineCrashGuard(p);
        check(guard.paused() && report.equals(EngineCrashGuard.report(p)));
        guard.mark("синтез", SpeechHost.CPU);
        guard.finish(true);
        EngineCrashGuard.onStart(p, 250, "next", "device", crash);
        check(!new EngineCrashGuard(p).paused() && report.equals(EngineCrashGuard.report(p)));

        // No active operation when the process crashed.
        EngineCrashGuard.onStart(p, 300, "next", "device", new EngineCrashGuard.Exit(275, "Java", 0));
        guard = new EngineCrashGuard(p);
        check(guard.paused() && EngineCrashGuard.report(p).contains("Java"));
        check(!EngineCrashGuard.report(p).contains("Vulkan"));
        // Android 10 or missing system history.
        guard.mark("загрузка", SpeechHost.NNAPI);
        EngineCrashGuard.onStart(p, 350, "next", "device", null);
        check(EngineCrashGuard.report(p).contains("причина неизвестна"));
        check(EngineCrashGuard.report(p).contains("загрузка, NNAPI"));
        check(!EngineCrashGuard.report(p).contains("Java"));
        System.out.println("PASS: last report, interrupted operation, stale history and recovery");
    }
}
