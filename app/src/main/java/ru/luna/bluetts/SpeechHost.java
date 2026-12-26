package ru.luna.bluetts;
import android.content.Context;
import android.content.SharedPreferences;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** One model per process, for both system clients and studio. Offline synthesis path only. */
public final class SpeechHost {
    public static final int CPU=0, NNAPI=1, VULKAN=2, DEFAULT_MODE=VULKAN;
    // All admission, timer invalidation and release reservations share work.
    // The timer never increments generation (which would cancel active speech).
    private static final long IDLE_MS = 180_000L;
    private static final String IDLE_KEY = "model_idle_unloaded";
    private final IdleScheduler scheduler;
    private final SharedPreferences settings;
    private volatile ModelMemoryPolicy policy;
    private volatile boolean idleUnloaded;
    private long idleVersion, idleDeadline;
    private Runnable cancelTask;
    private int reservations;

    private static volatile SpeechHost instance;
    public static SpeechHost get(Context c){SpeechHost h=instance;if(h==null)synchronized(SpeechHost.class){if(instance==null)instance=new SpeechHost(c.getApplicationContext());h=instance;}return h;}
    private final EngineCrashGuard recovery;
    private final ModelStore store;private final VulkanGuard guard;private Engine engine;
    private volatile int lastThreads,lastRequested=-1,lastEffective=-1; private String fallbackOverride="";
    // The short state lock is never held while JNI, filesystem IO, a PCM sink or
    // a user callback is running. It serializes admission, not computation.
    private final Object work=new Object();
    private volatile boolean speaking,warming,unloading,loaded,retryNeeded,manualUnloaded;
    private int waitingSpeech;
    private volatile int failedWarmThreads,failedWarmMode=-1;
    private final List<Runnable> unloadCallbacks=new ArrayList<>();
    private final AtomicLong generation=new AtomicLong();
    private static final long WARM_WAIT_MS=60_000L;
    private SpeechHost(Context c){this(c, new IdleScheduler.Worker());}
    SpeechHost(Context c, IdleScheduler scheduler){
        this.scheduler=scheduler;
        settings=c.getSharedPreferences("blue_settings",Context.MODE_PRIVATE);
        policy=ModelMemoryPolicy.read(settings);
        idleUnloaded=settings.getBoolean(IDLE_KEY,false);
        store=new ModelStore(c);
        recovery=new EngineCrashGuard(c.getSharedPreferences(EngineCrashGuard.PREFS,Context.MODE_PRIVATE));
        SharedPreferences p=c.getSharedPreferences("blue_vulkan_guard",Context.MODE_PRIVATE);
        guard=new VulkanGuard(new VulkanGuard.Store(){
            public boolean pending(){return p.getBoolean("pending",false);}
            public boolean blocked(){return p.getBoolean("blocked",false);}
            public boolean write(boolean pending,boolean blocked){return p.edit().putBoolean("pending",pending).putBoolean("blocked",blocked).commit();}
        });
    }

    ModelMemoryPolicy policy() { return policy; }
    boolean isIdleUnloaded() { return idleUnloaded; }

    void setPolicy(ModelMemoryPolicy next) {
        synchronized(work) {
            if (next == policy) return;
            policy = next;
            scheduleIdleLocked();
        }
        settings.edit().putString(ModelMemoryPolicy.KEY, next.name()).apply();
    }

    // Reserve before queuing local work or preparing Android's callback.
    // The reservation also covers draining AudioTrack after the last PCM.
    Runnable reserveSpeech() {
        synchronized(work) {
            reservations++;
            cancelIdleLocked();
        }
        AtomicBoolean closed = new AtomicBoolean();
        return () -> {
            if (closed.getAndSet(true)) return;
            synchronized(work) {
                reservations--;
                scheduleIdleLocked();
            }
        };
    }

    private boolean mayUnloadLocked() {
        return loaded && policy != ModelMemoryPolicy.KEEP && !speaking && !warming
                && !unloading && waitingSpeech == 0 && reservations == 0;
    }

    private void cancelIdleLocked() {
        idleVersion++;
        if (cancelTask != null) cancelTask.run();
        cancelTask = null;
    }

    private void scheduleIdleLocked() {
        cancelIdleLocked();
        if (!mayUnloadLocked()) return;
        long version = idleVersion;
        long delay = Math.max(0, idleDeadline - scheduler.now());
        cancelTask = scheduler.schedule(delay, () -> expire(version));
    }

    // ScheduledThreadPoolExecutor may sleep through the deadline in deep sleep.
    // Recheck elapsed time on resume and before accepting speculative warmups.
    boolean checkIdleDeadline() {
        synchronized(work) {
            if (!mayUnloadLocked() || scheduler.now() < idleDeadline) return false;
            scheduleIdleLocked();
            return true;
        }
    }

    private void expire(long version) {
        synchronized(work) {
            if (version != idleVersion || !mayUnloadLocked()) return;
            if (scheduler.now() < idleDeadline) {
                scheduleIdleLocked();
                return;
            }
            cancelTask = null;
            idleVersion++;
            unloading = true;
            idleUnloaded = true;
        }
        try {
            // Persist separately from the native crash marker, even across service restarts.
            try { settings.edit().putBoolean(IDLE_KEY, true).commit(); }
            catch (RuntimeException ignored) { /* still suppress warmup in this process */ }
            releaseLocked();
        } finally {
            finishUnload();
        }
    }

    private void finishUnload() {
        final List<Runnable> callbacks;
        synchronized(work) {
            unloading = false;
            callbacks = new ArrayList<>(unloadCallbacks);
            unloadCallbacks.clear();
            work.notifyAll();
        }
        for (Runnable r : callbacks) try { r.run(); } catch (RuntimeException ignored) {}
    }

    String memoryStatus() {
        synchronized(work) {
            String state = unloading ? "Выгрузка" : speaking ? "Синтез" : warming ? "Прогрев"
                    : loaded ? "В памяти" : manualUnloaded ? "Выгружена вручную"
                    : idleUnloaded ? "Выгружена после простоя" : "Не загружена";
            long seconds = Math.max(0, idleDeadline - scheduler.now() + 999) / 1000;
            return policy.title + " · " + state + (cancelTask == null ? "" : " · до выгрузки " + seconds + " с");
        }
    }

    public boolean paused(){return recovery.paused();}
    public String recoveryNotice(){return recovery.notice();}
    public boolean vulkanBlocked(){return guard.blocked();}
    public boolean retryVulkan(){
        boolean ok=guard.retry();
        if(ok){retryNeeded=true;failedWarmMode=-1;}
        return ok;
    }
    public boolean isLoaded(){return loaded;}
    public boolean isWarming(){return warming;}
    public boolean isSpeaking(){return speaking;}
    public boolean isUnloading(){return unloading;}
    public boolean isBusy(){return speaking||warming||unloading;}
    /** A manual unload stays unloaded until an explicit speech request. */
    public boolean isManualUnloaded(){return manualUnloaded;}
    private boolean matches(int threads,int mode){
        return loaded&&lastThreads==threads&&lastRequested==mode&&!(mode==VULKAN&&retryNeeded);
    }
    /** Returns true only if a background load was admitted. No audio is produced.
     * Report callback is delivered on the worker, after warming becomes false.
     * Repeated requests for an already resident model are no-ops.
     */
    public boolean prewarm(int threads,int mode,Consumer<RunReport> report){
        if(threads<1||threads>8)throw new IllegalArgumentException("Число потоков: 1–8");
        final int requested=safeMode(mode);final long epoch;
        synchronized(work){
            if(checkIdleDeadline()||policy==ModelMemoryPolicy.DEMAND||idleUnloaded||reservations>0||paused()||warming||speaking||unloading||waitingSpeech>0||manualUnloaded||matches(threads,requested)
                    ||(failedWarmThreads==threads&&failedWarmMode==requested))return false;
            cancelIdleLocked();warming=true;epoch=generation.get();
        }
        try {
            new Thread(()->{
                RunReport result=notRun(requested);
                Timing timing=new Timing(); ModeChoice choice=null;
                BooleanSupplier stopped=()->epoch!=generation.get();
                try{
                    if(store.isReady()&&!stopped.getAsBoolean()){
                        choice=chooseMode(requested);
                        ensureEngine(threads,requested,choice,timing,stopped,r->{});
                        if(stopped.getAsBoolean()){releaseLocked();}
                        else result=withTiming(readReport(requested,-1,null),timing,false);
                    }
                }catch(Exception|LinkageError failure){
                    // A failed warm-up must leave the app usable for a later explicit request.
                    try{releaseLocked();}catch(RuntimeException|LinkageError ignored){}
                    failedWarmThreads=threads;failedWarmMode=requested;
                    result=withTiming(new RunReport(requested,"UNKNOWN","load_failed","","",-1),timing,false);
                }finally{
                    if(timing.marked)recovery.finish(timing.verified);
                    if(choice!=null&&choice.marked)guard.finish();
                    synchronized(work){warming=false;idleDeadline=scheduler.now()+IDLE_MS;scheduleIdleLocked();work.notifyAll();}
                }
                if(report!=null)try{report.accept(result);}catch(RuntimeException ignored){}
            },"BlueVoice-prewarm").start();
        }catch(RuntimeException|Error failure){
            synchronized(work){warming=false;idleDeadline=scheduler.now()+IDLE_MS;scheduleIdleLocked();work.notifyAll();}
            throw failure;
        }
        return true;
    }
    private boolean admitSpeech(BooleanSupplier stopped)throws InterruptedException{
        final long deadline=System.nanoTime()+WARM_WAIT_MS*1_000_000L;
        synchronized(work){
            cancelIdleLocked();waitingSpeech++;
            try{
                while((warming||unloading)&&!stopped.getAsBoolean()){
                    long remaining=(deadline-System.nanoTime())/1_000_000L;
                    if(remaining<=0)return false;
                    work.wait(Math.min(remaining,100L));
                }
                if(speaking||stopped.getAsBoolean())return false;
                speaking=true;manualUnloaded=false;failedWarmMode=-1;return true;
            }finally{waitingSpeech--;if(!speaking)scheduleIdleLocked();}
        }
    }
    private void finishSpeech(){
        if(loaded && idleUnloaded) {
            try { settings.edit().putBoolean(IDLE_KEY,false).commit(); }
            catch(RuntimeException ignored) {}
            idleUnloaded=false;
        }
        synchronized(work){
            speaking=false;
            idleDeadline=scheduler.now()+IDLE_MS;
            scheduleIdleLocked();
            work.notifyAll();
        }
    }
    public static final String[] VOICES={"shira","maya","lily","emma","sara","noa","tamar","yael","adam","ariel","daniel","david","ethan","jonathan","michael"};
    public static boolean validVoice(String name){for(String v:VOICES)if(v.equals(name))return true;return false;}
    public static int safeMode(int value){return value>=CPU&&value<=VULKAN?value:DEFAULT_MODE;}
    public static String modeName(int mode){return mode==VULKAN?"Vulkan GPU":mode==NNAPI?"NNAPI (эксперимент)":"CPU";}
    public static final class RunReport {
        public final boolean requested;
        public final int mode;
        public final String provider, reason, details, vulkanDetails;
        public final long currentFlows,totalFlows;
        public long loadMs=-1; public int loadAttempts; public String cache="н/д"; public StageTimings stages;
        RunReport(boolean requested,String provider,String reason,String details){this(requested?NNAPI:CPU,provider,reason,details,"",-1);}
        RunReport(int mode,String provider,String reason,String details,String vulkanDetails,long beforeFlows) {
            this.mode=safeMode(mode);this.requested=this.mode!=CPU;
            this.provider=("CPU".equals(provider)||"NNAPI_PENDING".equals(provider)||"NNAPI_MIXED".equals(provider)||"NNAPI".equals(provider)||"VULKAN_PENDING".equals(provider)||"VULKAN_MIXED".equals(provider))?provider:"UNKNOWN";
            String base="none|pending|not_requested|unsupported_device|registration_failed|no_nnapi_nodes|runtime_failed|profile_failed|load_failed|runtime_failed_before_pcm|not_run|unknown|partial_(?:no_nnapi_nodes|runtime_failed|profile_failed|registration_failed|unsupported_device)|gpu_(?:unsupported_device|no_adapter|open_failed|selfcheck_failed|runtime_failed|model_missing|load_failed|runtime_failed_before_pcm|guard_blocked|guard_storage_error)";
            this.reason=(reason!=null&&reason.matches("(?:"+base+")"))?reason:"unknown";
            String graph="(?:CPU\\((?:pending|none|not_requested|unsupported_device|registration_failed|no_nnapi_nodes|runtime_failed|profile_failed|gpu_unsupported_device|gpu_no_adapter|gpu_open_failed|gpu_selfcheck_failed|gpu_runtime_failed|gpu_model_missing)\\)|NNAPI_PENDING\\(pending\\)|NNAPI=[0-9]{1,9},CPU=[0-9]{1,9}|VULKAN_PENDING\\(pending\\)|VULKAN\\(flow=[0-9]{1,12}\\))";
            this.details=(details!=null&&details.matches("duration:"+graph+"; text_encoder:"+graph+"; vector_estimator:"+graph+"; vocoder:"+graph))?details:"";
            String valid=(vulkanDetails!=null&&vulkanDetails.matches("Vulkan\\|[A-Za-z0-9 ._()\\-]{1,96}\\|golden=pass\\|flows=[0-9]{1,12}"))?vulkanDetails:"";
            this.vulkanDetails=valid;
            this.totalFlows=valid.isEmpty()?-1:Long.parseLong(valid.substring(valid.lastIndexOf('=')+1));
            this.currentFlows=beforeFlows>=0&&totalFlows>=beforeFlows?totalFlows-beforeFlows:-1;
        }
        public String summary() {
            String actual;
            switch(provider) {
                case "CPU": actual="CPU";break;
                case "NNAPI_PENDING": actual="NNAPI зарегистрирован, выполнение пока не подтверждено";break;
                case "NNAPI_MIXED": actual="NNAPI + CPU (профиль графов текущей сессии; точный GPU/NPU не определяется)";break;
                case "NNAPI": actual="NNAPI по профилю графов текущей сессии (точный GPU/NPU не определяется)";break;
                case "VULKAN_PENDING": actual="Vulkan: самопроверка векторного графа пройдена; реальная генерация пока не подтверждена";break;
                case "VULKAN_MIXED": actual="Vulkan — векторный граф; остальные графы CPU";break;
                default: actual="не подтверждён";
            }
            String explanation="";
            switch(reason) {
                case "unsupported_device": case "gpu_unsupported_device": explanation="устройство или драйвер не поддерживается";break;
                case "registration_failed": explanation="не удалось зарегистрировать NNAPI";break;
                case "no_nnapi_nodes": explanation="NNAPI не выполнил операции";break;
                case "runtime_failed": explanation="сбой NNAPI, переход на CPU";break;
                case "profile_failed": explanation="нет подтверждения выполнения NNAPI";break;
                case "load_failed": explanation="сбой загрузки NNAPI, повтор CPU";break;
                case "runtime_failed_before_pcm": explanation="сбой NNAPI до выдачи PCM, повтор CPU";break;
                case "gpu_no_adapter": explanation="Vulkan GPU не найден";break;
                case "gpu_open_failed": explanation="не удалось открыть Vulkan GPU";break;
                case "gpu_selfcheck_failed": explanation="самопроверка Vulkan не пройдена";break;
                case "gpu_model_missing": explanation="данные векторного графа Vulkan отсутствуют";break;
                case "gpu_runtime_failed": explanation="сбой Vulkan, переход на CPU";break;
                case "gpu_load_failed": explanation="сбой загрузки Vulkan, повтор CPU";break;
                case "gpu_runtime_failed_before_pcm": explanation="сбой Vulkan до выдачи PCM, повтор CPU";break;
                case "gpu_guard_blocked": explanation="предыдущий запуск Vulkan не завершился; выбран CPU для безопасности (причина остановки неизвестна)";break;
                case "gpu_guard_storage_error": explanation="не удалось сохранить защитный маркер Vulkan; выбран CPU";break;
                case "not_run": explanation="синтез не запускался";break;
                case "unknown": explanation="причина не подтверждена";break;
                default: if(reason.startsWith("partial_")) explanation="часть операций выполняется CPU";
            }
            return "Запрошено: "+modeName(mode)+" | Выполнение: "+actual
                    +(explanation.isEmpty()?"":" | "+explanation)+(reason.equals("none")||reason.equals("not_requested")?"":" ["+reason+"]")
                    +(vulkanDetails.isEmpty()?"":"\nVulkan: "+vulkanDetails.split("\\|",-1)[1]+"; самопроверка: пройдена; реальных flow за запуск: "+(currentFlows>=0?String.valueOf(currentFlows):"н/д")+"; всего в этой сессии: "+totalFlows);
        }
    }
    public boolean speak(String text,String voice,int steps,float speed,int threads,Engine.Callback callback) throws Exception {
        return speak(text,voice,steps,speed,threads,DEFAULT_MODE,()->false,r->{},callback);
    }
    public boolean speak(String text,String voice,int steps,float speed,int threads,BooleanSupplier cancelled,Engine.Callback callback) throws Exception {
        return speak(text,voice,steps,speed,threads,DEFAULT_MODE,cancelled,r->{},callback);
    }
    public boolean speak(String text,String voice,int steps,float speed,int threads,boolean accelerator,BooleanSupplier cancelled,Consumer<RunReport> report,Engine.Callback callback) throws Exception {
        return speak(text,voice,steps,speed,threads,accelerator?NNAPI:CPU,cancelled,report,callback);
    }
    public boolean speak(String text,String voice,int steps,float speed,int threads,int mode,BooleanSupplier cancelled,Consumer<RunReport> report,Engine.Callback callback) throws Exception {
        if(text==null||text.trim().isEmpty()||text.length()>12000)throw new IllegalArgumentException("Для теста введите от 1 до 12 000 символов");
        if(!validVoice(voice)||steps<5||steps>16||!(speed>=.8f&&speed<=1.2f)||threads<1||threads>8)throw new IllegalArgumentException("Неверные параметры озвучки");
        final int requested=safeMode(mode);final long epoch=generation.get();
        final BooleanSupplier stopped=()->epoch!=generation.get()||cancelled.getAsBoolean();
        if(!admitSpeech(stopped)){report.accept(notRun(requested));return false;}
        final AtomicBoolean outputStarted=new AtomicBoolean();
        ModeChoice choice=null;
        Timing timing=new Timing();
        boolean initialPublished=false;
        try{
            if(!store.isReady())throw new IllegalStateException("Сначала скачайте модель в BlueVoice");
            if(stopped.getAsBoolean()){report.accept(notRun(requested));return false;}
            choice=chooseMode(requested);
            ensureEngine(threads,requested,choice,timing,stopped,report);
            RunReport initial=readReport(requested,-1,null);long beforeFlows=initial.totalFlows;
            report.accept(withTiming(readReport(requested,beforeFlows,null),timing,false));initialPublished=true;
            if(stopped.getAsBoolean())return false;
            RunReport priorFallback=null;
            try {
                return run(text,voice,steps,speed,stopped,outputStarted,callback,timing);
            } catch(Exception|LinkageError failure) {
                // Replaying is forbidden if the sink has received even one fragment.
                RunReport previous=readReport(requested,beforeFlows,null); report.accept(previous);
                if(choice.effective==CPU||!fallbackOverride.isEmpty()||"CPU".equals(previous.provider)||outputStarted.get()
                        ||stopped.getAsBoolean()||failure instanceof InterruptedException||Thread.currentThread().isInterrupted())throw failure;
                priorFallback=previous;
                releaseLocked();timing.nativeStarted.set(false);fallbackOverride=requested==VULKAN?"gpu_runtime_failed_before_pcm":"runtime_failed_before_pcm";
                report.accept(new RunReport(requested,"UNKNOWN",fallbackOverride,"","",-1));
                if(stopped.getAsBoolean())return false;
                loadInto(threads,CPU,timing);
                report.accept(withTiming(readReport(requested,beforeFlows,priorFallback),timing,false));
                return run(text,voice,steps,speed,stopped,outputStarted,callback,timing);
            } finally { report.accept(withTiming(readReport(requested,beforeFlows,priorFallback),timing,true)); }
        }catch(Exception|LinkageError failure){if(!initialPublished&&timing.loadAttempts>0)report.accept(withTiming(readReport(requested,-1,null),timing,false));throw failure;}
        finally{
            if(timing.marked)recovery.finish(timing.verified);
            if(choice!=null&&choice.marked)guard.finish();
            finishSpeech();
        }
    }
    private static final class ModeChoice {
        final int effective;final String reason;final boolean marked;
        ModeChoice(int effective,String reason,boolean marked){this.effective=effective;this.reason=reason;this.marked=marked;}
    }
    private ModeChoice chooseMode(int requested){
        if(requested!=VULKAN)return new ModeChoice(requested,"",false);
        VulkanGuard.Start g=guard.begin();
        if(g==VulkanGuard.Start.OK)return new ModeChoice(requested,"",true);
        return new ModeChoice(CPU,g==VulkanGuard.Start.BLOCKED?"gpu_guard_blocked":"gpu_guard_storage_error",false);
    }
    private void ensureEngine(int threads,int requested,ModeChoice choice,Timing timing,BooleanSupplier stopped,Consumer<RunReport> report){
        if(engine==null||lastThreads!=threads||lastRequested!=requested||lastEffective!=choice.effective||(requested==VULKAN&&retryNeeded)){
            timing.cache="cold";releaseLocked();lastThreads=threads;lastRequested=requested;lastEffective=choice.effective;fallbackOverride=choice.reason;
            if(requested==VULKAN)retryNeeded=false;
            try { loadInto(threads,choice.effective,timing); }
            catch(RuntimeException|LinkageError failure) {
                if(choice.effective==CPU||stopped.getAsBoolean())throw failure;
                fallbackOverride=requested==VULKAN?"gpu_load_failed":"load_failed";
                report.accept(new RunReport(requested,"UNKNOWN",fallbackOverride,"","",-1));
                loadInto(threads,CPU,timing);
            }
        }
        if(timing.loadAttempts==0)timing.cache="warm";
        if(!choice.reason.isEmpty())fallbackOverride=choice.reason;
    }
    private void loadInto(int threads,int mode,Timing timing){
        engine=timedLoad(threads,mode,timing);loaded=true;
    }
    private static final class Timing {boolean marked,verified;final AtomicBoolean nativeStarted=new AtomicBoolean();long loadNs;int loadAttempts;String cache="н/д";}
    private Engine timedLoad(int threads,int mode,Timing timing) {
        recovery.mark("загрузка",mode);timing.marked=true;
        long start=System.nanoTime();timing.loadAttempts++;if("warm".equals(timing.cache))timing.cache="warm+reload";
        try{return Engine.load(store.root().getPath(),threads,mode);}finally{timing.loadNs+=Math.max(0,System.nanoTime()-start);}
    }
    private RunReport withTiming(RunReport r,Timing t,boolean completed) {
        r.loadAttempts=t.loadAttempts;r.cache=t.cache;r.loadMs="н/д".equals(t.cache)?-1:t.loadNs/1000000L;
        if(completed&&engine!=null&&t.nativeStarted.get())try{r.stages=StageTimings.parse(engine.stageTimings());}catch(RuntimeException|LinkageError ignored){}
        return r;
    }
    private static RunReport notRun(int mode){return new RunReport(mode,"UNKNOWN","not_run","","",-1);}
    private boolean run(String text,String voice,int steps,float speed,BooleanSupplier stopped,AtomicBoolean outputStarted,Engine.Callback callback,Timing timing)throws Exception {
        recovery.mark("синтез",fallbackOverride.isEmpty()?lastEffective:CPU);
        timing.marked=true;
        boolean complete=PcmPipeline.run(sink->{timing.nativeStarted.set(true);return engine.synth(text,voice,steps,speed,sink::accept);},stopped,pcm->{
            if(pcm!=null&&pcm.length>0)outputStarted.set(true);
            return callback.onChunk(pcm);
        });
        timing.verified=complete&&outputStarted.get();
        return complete;
    }
    private RunReport readReport(int requested,long beforeFlows,RunReport priorFallback) {
        String provider="UNKNOWN",reason="unknown",details="",vulkan="";
        if(engine!=null)try{provider=engine.actualProvider();reason=engine.fallbackReason();details=engine.providerDetails();vulkan=engine.vulkanDetails();}
        catch(RuntimeException|LinkageError ignored){}
        if((vulkan==null||vulkan.isEmpty())&&priorFallback!=null)vulkan=priorFallback.vulkanDetails;
        if(!fallbackOverride.isEmpty())reason=fallbackOverride;
        return new RunReport(requested,provider,reason,details,vulkan,beforeFlows);
    }
    public void cancel(){generation.incrementAndGet();synchronized(work){work.notifyAll();}}
    private void releaseLocked(){
        loaded=false;
        try{if(engine!=null)engine.release();}
        finally{engine=null;fallbackOverride="";}
    }
    /** Cancel and release after JNI returns; never block Activity or TTS main thread. */
    public void unload(){unload(null);}
    public void unload(Runnable completion){
        synchronized(work){
            cancelIdleLocked();manualUnloaded=true;
            if(completion!=null)unloadCallbacks.add(completion);
            if(unloading)return;
            unloading=true;generation.incrementAndGet();work.notifyAll();
        }
        try{
            new Thread(()->{
                boolean interrupted=false;
                try{
                    synchronized(work){
                        while(warming||speaking)try{work.wait();}catch(InterruptedException e){interrupted=true;}
                    }
                    releaseLocked();
                }finally{
                    finishUnload();
                    if(interrupted)Thread.currentThread().interrupt();
                }
            },"BlueVoice-unload").start();
        }catch(RuntimeException|Error failure){
            synchronized(work){unloading=false;unloadCallbacks.clear();work.notifyAll();}
            throw failure;
        }
    }
}
