package ru.luna.bluetts;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.BatteryManager;
import android.os.Debug;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONException;

import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Foreground-only local diagnostics. No user text, generated audio, or device identifiers retained. */
public final class Diagnostics implements AutoCloseable {
    private static final int LIMIT = 24;
    private static volatile Diagnostics singleton;
    public static Diagnostics get(Context context) {
        Diagnostics d=singleton;if(d==null)synchronized(Diagnostics.class){if(singleton==null)singleton=new Diagnostics(context.getApplicationContext());d=singleton;}return d;
    }
    private final Context context;
    private final ActivityManager activityManager;
    private final BatteryManager batteryManager;
    private final PowerManager powerManager;
    private final SharedPreferences preferences;
    private final int logicalCpus = Math.max(1, Runtime.getRuntime().availableProcessors());
    private final ArrayDeque<String> recent = new ArrayDeque<>();
    private ScheduledExecutorService executor;
    private volatile Sample latest;
    private long samplerEpoch;
    private long sequence;
    private final LinkedHashMap<Long,Test> active = new LinkedHashMap<>();
    private int samplerUsers;

    public Diagnostics(Context context) {
        this.context = context.getApplicationContext();
        activityManager = (ActivityManager) this.context.getSystemService(Context.ACTIVITY_SERVICE);
        batteryManager = (BatteryManager) this.context.getSystemService(Context.BATTERY_SERVICE);
        powerManager = (PowerManager) this.context.getSystemService(Context.POWER_SERVICE);
        preferences = this.context.getSharedPreferences("blue_diagnostics", Context.MODE_PRIVATE);
        restore();
    }

    private void restore() {
        try {
            sequence = Math.max(0, preferences.getLong("sequence", 0));
            String raw = preferences.getString("recent", "[]");
            // Defensive cap before parsing a bounded app-private store.
            if (raw != null && raw.length() <= LIMIT * 4096) {
                JSONArray entries = new JSONArray(raw);
                for (int n = Math.max(0, entries.length() - LIMIT); n < entries.length(); n++) {
                    String e = entries.optString(n, "");
                    if (e.startsWith("Тест #") && e.length() <= 4096) recent.addLast(e);
                }
            }
        } catch (JSONException | RuntimeException ignored) { }
    }

    /** Writes only our own formatter output to private storage, never input text. */
    private void persist() {
        try {
            JSONArray entries = new JSONArray();
            for (String e : recent) entries.put(e);
            preferences.edit().putLong("sequence", sequence).putString("recent", entries.toString()).apply();
        } catch (RuntimeException ignored) { }
    }

    public synchronized void start() {
        samplerUsers++;
        if (executor != null) return;
        latest = null;
        final long epoch = ++samplerEpoch;
        executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "BlueDiagnostics");
            t.setDaemon(true);
            return t;
        });
        executor.scheduleWithFixedDelay(() -> sample(epoch), 0, 1000, TimeUnit.MILLISECONDS);
    }

    public synchronized void stop() {
        if(samplerUsers>0)samplerUsers--;
        if(samplerUsers>0)return;
        ++samplerEpoch;
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
        // Cannot establish uninterrupted battery measurements while not foreground.
        for(Test t:active.values())t.batteryInvalid=true;
    }

    public void close() { stop(); }

    private static final class Battery {
        boolean knownUnplugged;
        int temperature = Integer.MIN_VALUE;
        long energyNwh = -1;
        long chargeUah = -1;
        int capacity = -1;
    }

    private Battery readBattery(boolean counters) {
        Battery b = new Battery();
        try {
            Intent i = context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (i != null) {
                int plug = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1);
                int status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                b.knownUnplugged = plug == 0 && (status == BatteryManager.BATTERY_STATUS_DISCHARGING
                        || status == BatteryManager.BATTERY_STATUS_NOT_CHARGING);
                b.temperature = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
                if (b.temperature < -500 || b.temperature > 1500) b.temperature = Integer.MIN_VALUE;
            }
        } catch (RuntimeException ignored) { }
        if (counters && batteryManager != null) {
            try {
                long e = batteryManager.getLongProperty(BatteryManager.BATTERY_PROPERTY_ENERGY_COUNTER);
                if (e > 0) b.energyNwh = e;
            } catch (RuntimeException ignored) { }
            try {
                int q = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER);
                if (q > 0) b.chargeUah = q;
            } catch (RuntimeException ignored) { }
            try {
                int p = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                if (p >= 0 && p <= 100) b.capacity = p;
            } catch (RuntimeException ignored) { }
        }
        return b;
    }

    private static final class Sample {
        long time = SystemClock.elapsedRealtime();
        long cpuMs = Process.getElapsedCpuTime();
        double cpu = Double.NaN;
        long pssKiB = -1;
        long availableBytes = -1;
        long totalBytes = -1;
        int thermal = -1;
        int batteryTemp = Integer.MIN_VALUE;
        boolean unplugged;
    }

    private void sample(long epoch) {
        Sample s = new Sample();
        try {
            Debug.MemoryInfo mem = new Debug.MemoryInfo();
            Debug.getMemoryInfo(mem);
            int pss = mem.getTotalPss();
            if (pss > 0) s.pssKiB = pss;
        } catch (RuntimeException ignored) { }
        if (activityManager != null) {
            try {
                ActivityManager.MemoryInfo sys = new ActivityManager.MemoryInfo();
                activityManager.getMemoryInfo(sys);
                s.availableBytes = sys.availMem;
                s.totalBytes = sys.totalMem;
            } catch (RuntimeException ignored) { }
        }
        Battery b = readBattery(false);
        s.batteryTemp = b.temperature;
        s.unplugged = b.knownUnplugged;
        if (powerManager != null) {
            try { s.thermal = powerManager.getCurrentThermalStatus(); }
            catch (RuntimeException ignored) { }
        }
        synchronized (this) {
            if (samplerEpoch != epoch || executor == null) return;
            Sample prev = latest;
            if (prev != null) s.cpu = processCpu(prev.cpuMs, s.cpuMs, prev.time, s.time);
            latest = s;
            for(Test t:active.values()) if (s.time >= t.started) {
                if (!s.unplugged) t.batteryInvalid = true;
                t.peakPssKiB = Math.max(t.peakPssKiB, s.pssKiB);
                t.peakCpu = Double.isNaN(t.peakCpu) ? s.cpu :
                        Double.isNaN(s.cpu) ? t.peakCpu : Math.max(t.peakCpu, s.cpu);
                t.peakBatteryTemp = Math.max(t.peakBatteryTemp, s.batteryTemp);
                t.peakThermal = Math.max(t.peakThermal, s.thermal);
            }
        }
    }

    private static double processCpu(long startCpu, long endCpu, long startTime, long endTime) {
        if (endCpu < startCpu || endTime <= startTime) return Double.NaN;
        return 100.0 * (endCpu - startCpu) / (endTime - startTime);
    }

    private static final class Test {
        long id;
        String settings = "Параметры: н/д";
        SpeechHost.RunReport provider = new SpeechHost.RunReport(SpeechHost.CPU,"UNKNOWN","not_run","","",-1);
        long started;
        long cpuStart;
        long first = -1, firstWrite=-1, playReturned=-1, callbackAccepted=-1, synthesisEnd=-1,synthesisCpu=-1;
        int underruns=-1;
        boolean batteryInvalid;
        Battery batteryStart;
        long peakPssKiB = -1;
        double peakCpu = Double.NaN;
        int peakBatteryTemp = Integer.MIN_VALUE;
        int peakThermal = -1;
    }

    /** Start immediately before synthesis, assigning an independent run ID. */
    public long beginTest(String label) {
        // Do not store even caller-provided labels: caller might accidentally pass user text.
        return beginTestInternal("Параметры: н/д",SpeechHost.CPU);
    }

    /** Diagnostics configuration from a restricted vocabulary; never store user text. */
    public long beginTest(boolean silentBenchmark, String voiceId, int steps, float speed, int threads) {
        return beginTest(silentBenchmark,false,voiceId,steps,speed,threads,false);
    }
    public long beginTest(boolean silentBenchmark,boolean system, String voiceId,int steps,float speed,int threads,boolean accelerator) {
        return beginTest(silentBenchmark,system,voiceId,steps,speed,threads,accelerator?SpeechHost.NNAPI:SpeechHost.CPU);
    }
    public long beginTest(boolean silentBenchmark,boolean system, String voiceId,int steps,float speed,int threads,int mode) {
        String voice = "н/д";
        String[] stock = {"shira", "maya", "lily", "emma", "sara", "noa", "tamar", "yael", "adam", "ariel", "daniel", "david", "ethan", "jonathan", "michael"};
        for (String v : stock) if (v.equalsIgnoreCase(voiceId)) { voice = v; break; }
        String settings = "Режим: " + (system?"системный TTS":silentBenchmark ? "тихий тест" : "прослушивание")
                + " | Голос: " + voice
                + " | Шаги: " + (steps >= 5 && steps <= 16 ? String.valueOf(steps) : "н/д")
                + " | Скорость: " + (speed >= 0.8f && speed <= 1.2f ? fmt("%.2f×", speed) : "н/д")
                + " | Потоки: " + (threads >= 1 && threads <= 8 ? String.valueOf(threads) : "н/д");
        return beginTestInternal(settings,mode);
    }

    private long beginTestInternal(String settings,int mode) {
        Battery b = readBattery(true);
        synchronized (this) {
            if(active.size()>=8) { Test oldest=active.values().iterator().next(); active.remove(oldest.id);record(oldest,SystemClock.elapsedRealtime(),Process.getElapsedCpuTime(),b,0,0,"прерван"); }
            Test t = new Test();
            t.provider=new SpeechHost.RunReport(mode,"UNKNOWN","not_run","","",-1);
            t.id = ++sequence;
            t.settings = settings;
            t.batteryStart = b;
            t.batteryInvalid = !b.knownUnplugged || executor == null;
            t.started = SystemClock.elapsedRealtime();
            t.cpuStart = Process.getElapsedCpuTime();
            active.put(t.id,t);
            return t.id;
        }
    }

    /** Call on first non-empty synthesized PCM chunk (before playback). */
    public synchronized void firstPcm(long testId) {
        Test t=active.get(testId);
        if (t!=null && t.first<0) t.first=SystemClock.elapsedRealtime();
    }

    public synchronized void firstWrite(long id){Test t=active.get(id);if(t!=null&&t.firstWrite<0)t.firstWrite=SystemClock.elapsedRealtime();}
    public synchronized void playReturned(long id){Test t=active.get(id);if(t!=null&&t.playReturned<0)t.playReturned=SystemClock.elapsedRealtime();}
    public synchronized void callbackAccepted(long id){Test t=active.get(id);if(t!=null&&t.callbackAccepted<0)t.callbackAccepted=SystemClock.elapsedRealtime();}
    public synchronized void underruns(long id,int count){Test t=active.get(id);if(t!=null&&count>=0)t.underruns=count;}
    public synchronized void synthesisEnded(long id){Test t=active.get(id);if(t!=null&&t.synthesisEnd<0){t.synthesisEnd=SystemClock.elapsedRealtime();t.synthesisCpu=Process.getElapsedCpuTime();}}
    private static String since(Test t,long time){return time>=t.started?fmt("%.3f с",(time-t.started)/1000.0):"н/д";}

    /** Only validated provider metadata, associated with exactly this run. */
    public synchronized void provider(long testId,SpeechHost.RunReport report) {
        Test t=active.get(testId);if(t!=null&&report!=null)t.provider=report;
    }

    /** Call immediately when synthesis ends. PCM frames are samples per channel, not bytes. */
    public void finishTest(long testId, long pcmFrames, int sampleRate) {
        finish(testId, pcmFrames, sampleRate, "завершён");
    }

    /** A fixed error code only. Unknown input becomes a generic error; no raw exception message. */
    public void failTest(long testId, String safeReason) {
        String result = "ошибка";
        if ("cancelled".equalsIgnoreCase(safeReason) || "canceled".equalsIgnoreCase(safeReason)) result = "прерван";
        else if ("timeout".equalsIgnoreCase(safeReason)) result = "тайм-аут";
        else if ("busy".equalsIgnoreCase(safeReason)) result = "движок занят";
        else if ("model".equalsIgnoreCase(safeReason)) result = "ошибка модели";
        else if ("audio".equalsIgnoreCase(safeReason)) result = "ошибка аудио";
        finish(testId, 0, 0, result);
    }

    /** Failed negotiation is visible even when synthesis never starts. Only enum labels persist. */
    void recordTtsRejection(TtsValidation.Failure failure) {
        long id = beginTestInternal("Режим: системный TTS | проверка запроса", SpeechHost.CPU);
        finish(id, 0, 0, failure.label);
    }

    private void finish(long id, long frames, int rate, String result) {
        long end = SystemClock.elapsedRealtime(), cpu = Process.getElapsedCpuTime();
        Battery b = readBattery(true);
        synchronized (this) {
            Test t=active.remove(id);if(t==null)return;
            record(t, end, cpu, b, frames, rate, result);
        }
    }

    private void record(Test t, long end, long cpu, Battery b, long frames, int rate, String status) {
        long genEnd=t.synthesisEnd>=0?t.synthesisEnd:end;
        long elapsed = Math.max(0, genEnd - t.started);
        double duration = rate > 0 && frames > 0 ? (double) frames / rate : Double.NaN;
        double rtf = Double.isNaN(duration) ? Double.NaN : elapsed / 1000.0 / duration;
        double avgCpu = processCpu(t.cpuStart,t.synthesisCpu>=0?t.synthesisCpu:cpu,t.started,genEnd);
        String first = t.first >= t.started ? fmt("%.3f с", (t.first - t.started) / 1000.0) : "н/д";
        String summary = "Тест #" + t.id + " — " + status
                + "\n" + t.settings + "\n" + t.provider.summary()
                + (t.provider.details.isEmpty()?"":"\nГрафы: "+t.provider.details)
                + "\nСессия модели: "+t.provider.cache+" | загрузка: "+(t.provider.loadMs<0?"н/д":t.provider.loadMs+" мс")+" | попытки: "+t.provider.loadAttempts
                + "\nНативные этапы (последняя попытка): "+(t.provider.stages==null?"н/д":"\n"+t.provider.stages.summary())
                + "\nПервый AudioTrack.write: "+since(t,t.firstWrite)+" | play вернулся: "+since(t,t.playReturned)+" | underruns: "+(t.underruns<0?"н/д":t.underruns)
                + "\nПервый успешный audioAvailable (клиент TTS): "+since(t,t.callbackAccepted)
                + "\nДо первого PCM: " + first
                + " | Генерация: " + fmt("%.3f с", elapsed / 1000.0)
                + "\nPCM: " + (Double.isNaN(duration) ? "н/д" : fmt("%.3f с, %d Гц", duration, rate))
                + " | RTF: " + (Double.isNaN(rtf) ? "н/д" : fmt("%.3f", rtf))
                + "\nCPU процесса (сред.): " + cpuText(avgCpu)
                + " | Пик выборок: " + cpuText(t.peakCpu)
                + "\nПик PSS: " + memTextKiB(t.peakPssKiB)
                + " | Пик t° батареи: " + temperatureText(t.peakBatteryTemp)
                + " | Тепловой статус (макс.): " + thermalText(t.peakThermal)
                + "\nБатарея всего телефона за тест (прибл.): " + batteryDelta(t, b);
        while (recent.size() >= LIMIT) recent.removeFirst();
        recent.addLast(summary);
        persist();
    }

    private static String batteryDelta(Test t, Battery end) {
        Battery start = t.batteryStart;
        if (t.batteryInvalid || !start.knownUnplugged || !end.knownUnplugged) return "н/д (питание неизвестно или подключено)";
        StringBuilder s = new StringBuilder();
        if (start.energyNwh > 0 && end.energyNwh > 0 && start.energyNwh >= end.energyNwh)
            s.append(fmt("%.3f мВт·ч", (start.energyNwh - end.energyNwh) / 1e6));
        if (start.chargeUah > 0 && end.chargeUah > 0 && start.chargeUah >= end.chargeUah) {
            if (s.length() > 0) s.append("; ");
            s.append(fmt("%.3f мА·ч", (start.chargeUah - end.chargeUah) / 1000.0));
        }
        if (start.capacity >= 0 && end.capacity >= 0 && start.capacity >= end.capacity) {
            if (s.length() > 0) s.append("; ");
            s.append(start.capacity - end.capacity).append(" п.п.");
        }
        if (s.length() == 0) return "н/д (счётчики недоступны/нестабильны)";
        return s + " (0 может означать шаг округления)";
    }

    private static String fmt(String format, Object... args) { return String.format(Locale.ROOT, format, args); }
    private String cpuText(double percent) {
        return Double.isNaN(percent) ? "н/д" : fmt("%.1f%% ядра / %.1f%% от %d лог. CPU", percent, percent / logicalCpus, logicalCpus);
    }
    private static String memTextKiB(long k) { return k < 0 ? "н/д" : fmt("%.1f МиБ", k / 1024.0); }
    private static String tempStatusText(int t) { return t < 0 ? "н/д" : String.valueOf(t); }
    private static String temperatureText(int t) { return t == Integer.MIN_VALUE ? "н/д" : fmt("%.1f °C", t / 10.0); }
    private static String thermalText(int t) {
        switch (t) {
            case PowerManager.THERMAL_STATUS_NONE: return "0 (норма)";
            case PowerManager.THERMAL_STATUS_LIGHT: return "1 (лёгкий)";
            case PowerManager.THERMAL_STATUS_MODERATE: return "2 (умеренный)";
            case PowerManager.THERMAL_STATUS_SEVERE: return "3 (сильный)";
            case PowerManager.THERMAL_STATUS_CRITICAL: return "4 (критический)";
            case PowerManager.THERMAL_STATUS_EMERGENCY: return "5 (аварийный)";
            case PowerManager.THERMAL_STATUS_SHUTDOWN: return "6 (выключение)";
            default: return tempStatusText(t);
        }
    }

    /** A local, human-readable snapshot. CPU is only this process, not all phone activity. */
    public synchronized String currentStats() { return currentStats(true); }

    private String currentStats(boolean includeLast) {
        Sample s = latest;
        StringBuilder out = new StringBuilder("Текущая диагностика\n");
        if (s == null) out.append("Ожидание первой выборки…\n");
        else {
            if (executor == null) out.append("Последняя выборка (мониторинг остановлен)\n");
            out.append("CPU процесса: ").append(cpuText(s.cpu)).append('\n');
            out.append("RAM процесса (PSS): ").append(memTextKiB(s.pssKiB)).append('\n');
            out.append("RAM системы (доступно / всего): ")
                    .append(memTextKiB(s.availableBytes < 0 ? -1 : s.availableBytes / 1024)).append(" / ")
                    .append(memTextKiB(s.totalBytes < 0 ? -1 : s.totalBytes / 1024)).append('\n');
            out.append("Температура батареи: ").append(temperatureText(s.batteryTemp)).append('\n');
            out.append("Тепловой статус Android: ").append(thermalText(s.thermal)).append('\n');
            out.append("GPU: н/д (нет надёжного счётчика для приложения)\n");
        }
        for(Test t:active.values()) {
            out.append("\nТест #").append(t.id).append(" выполняется: ")
                    .append(fmt("%.3f с", (SystemClock.elapsedRealtime() - t.started) / 1000.0)).append('\n');
            out.append(t.settings).append('\n').append(t.provider.summary()).append('\n');
            out.append("До первого PCM: ").append(t.first < 0 ? "ожидание…" : fmt("%.3f с", (t.first - t.started) / 1000.0)).append('\n');
        }
        if (includeLast && !recent.isEmpty()) out.append('\n').append(recent.peekLast());
        return out.toString();
    }

    /** Export only text-free measurements, in chronological order, bounded to LIMIT tests. */
    public synchronized String exportText() {
        StringBuilder s = new StringBuilder("BlueTTS — локальная диагностика\n");
        s.append("CPU: доля одного ядра, может превышать 100%; также относительно доступных логических процессоров.\n");
        s.append("RTF = время генерации / длительность PCM; RTF < 1 быстрее реального времени. total_us включает ожидание PCM; norm_us — нормализация, g2p_us — фонемизация. Cold/warm — загрузка или переиспользование нативной сессии. Этапы native отражают последнюю попытку. AudioTrack.write/play и audioAvailable — возвраты API, не момент слышимого звука; underruns — счётчик AudioTrack, не число пауз.\n");
        s.append("Vulkan — только векторный граф BlueV3. Самопроверка не равна генерации; счётчик flow показывает реально завершённые вызовы этого графа, отдельно за запрос и за текущую сессию.\n");
        s.append("NNAPI — экспериментальный драйвер Android; отметка не определяет конкретный GPU/NPU. Профиль относится к загруженным графам; при повторном синтезе может использоваться профиль первого запуска.\n");
        s.append("Батарея: приблизительный расход всего телефона, не только приложения.\n");
        s.append("Хранятся последние ").append(LIMIT).append(" локальных тестов, без исходного текста.\n\n");
        for (String line : recent) s.append(line).append("\n\n");
        return s.append(currentStats(false)).toString();
    }
}
