package ru.luna.bluetts;
import android.content.SharedPreferences;

final class EngineCrashGuard {
    static final String PREFS = "blue_engine_guard";
    static boolean recovering;
    static boolean safeMode(SharedPreferences prefs) { return recovering; }
}
