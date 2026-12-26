package ru.luna.bluetts;

import android.content.SharedPreferences;

/** SpeechHost serializes operations. Startup runs before the worker.
 * An interrupted operation could also mean force-stop or low memory. */
final class EngineCrashGuard {
    private static final String KEY = "native_state_1_24_3";
    private static final String READY = "ready";
    static final String PREFS = "blue_engine_guard";
    private static final String REPORT = "last_report";
    private static final String START = "process_start";
    private static final String VERSION = "process_version";

    private static final String STRIKES = "consecutive_failures";

    static boolean safeMode(SharedPreferences prefs) {
        try { return "2".equals(prefs.getString(STRIKES, "0")); }
        catch (RuntimeException ignored) { return false; }
    }

    static boolean retry(SharedPreferences prefs) {
        // Keep one strike until success so a failed retry returns to recovery.
        try { return prefs.edit().putString(STRIKES, "1").commit(); }
        catch (RuntimeException ignored) { return false; }
    }

    static final class Exit {
        final long time;
        final String reason;
        final int status;
        Exit(long time, String reason, int status) {
            this.time = time;
            this.reason = reason;
            this.status = status;
        }
    }

    static String report(SharedPreferences prefs) {
        try { return prefs.getString(REPORT, ""); }
        catch (RuntimeException ignored) { return ""; }
    }

    // Only fixed stage names and OS metadata. Never read traces or error messages.
    static void onStart(SharedPreferences prefs, long now, String version, String device, Exit exit) {
        String state = prefs.getString(KEY, "first");
        boolean pending = state.matches("(загрузка|синтез), (CPU|NNAPI|Vulkan)");
        long since = Long.parseLong(prefs.getString(START, "0"));
        boolean recent = exit != null && exit.time >= since && exit.time < now
                && (since > 0 || pending); // Ignore stale OS history on a clean upgrade.
        boolean crashed = recent && exit.reason != null;
        // An explicit non-crash exit (e.g. force stop) breaks the streak.
        boolean failed = crashed || (pending && !recent);
        String strikes = prefs.getString(STRIKES, "0");
        if (!"2".equals(strikes)) {
            strikes = failed ? ("1".equals(strikes) ? "2" : "1") : "0";
        }
        SharedPreferences.Editor edit = prefs.edit().putString(STRIKES, strikes).putString(START, Long.toString(now))
                .putString(VERSION, version);
        if (pending || crashed) {
            String phase = pending ? state : "этап не зафиксирован";
            String cause = crashed ? exit.reason + " (status " + exit.status + "), " + java.time.Instant.ofEpochMilli(exit.time) :
                    "операция прервана, причина неизвестна";
            String last = prefs.getString(VERSION, "неизвестна");
            edit.putString(REPORT, "BlueVoice TTS · версия при остановке: " + last +
                    "\n" + device + "\n" + cause + "\nДвижок: " + phase);
            // Consume the marker, retaining the pause until manual verification.
            edit.putString(KEY, pending ? "этап: " + phase : exit.reason);
        }
        // Persist recovery before launching any component that might fail again.
        if (since == 0 || failed || !"0".equals(strikes)) edit.commit();
        else edit.apply();
    }

    private final SharedPreferences prefs;
    private volatile String previous;

    EngineCrashGuard(SharedPreferences prefs) {
        this.prefs = prefs;
        // Includes upgrades from 0.2.0, which had no CPU crash marker.
        try { previous = prefs.getString(KEY, "first"); }
        catch (RuntimeException e) { previous = "storage"; }
    }

    boolean paused() { return !READY.equals(previous); }

    String notice() {
        if (!paused()) return "";
        String reason;
        if ("first".equals(previous)) reason = "Модель сохранена. Для первого запуска";
        else if ("storage".equals(previous)) return "Не удалось записать состояние движка. Проверьте свободное место и повторите озвучивание.";
        else reason = "Работа движка прервалась (" + previous + "). Модель сохранена. Для повтора";
        return reason + " нажмите «Озвучить и воспроизвести». До успешной проверки автопрогрев и системный синтез приостановлены.";
    }

    private boolean save(String state) {
        try {
            SharedPreferences.Editor edit = prefs.edit().putString(KEY, state);
            if (READY.equals(state)) edit.putString(STRIKES, "0");
            if (edit.commit()) return true;
        } catch (RuntimeException ignored) {}
        previous = "storage";
        return false;
    }

    void mark(String stage, int mode) {
        String backend = mode == SpeechHost.CPU ? "CPU" : mode == SpeechHost.NNAPI ? "NNAPI" : "Vulkan";
        if (!save(stage + ", " + backend))
            throw new IllegalStateException(notice());
    }

    void finish(boolean verified) {
        String next = verified ? READY : previous;
        if (save(next)) previous = next;
    }
}
