package ru.luna.bluetts;

import android.content.SharedPreferences;

/** SpeechHost serializes operations. Only the worker writes to disk.
 * An interrupted operation could also mean force-stop or low memory. */
final class EngineCrashGuard {
    private static final String KEY = "native_state_1_24_3";
    private static final String READY = "ready";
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
            if (prefs.edit().putString(KEY, state).commit()) return true;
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
