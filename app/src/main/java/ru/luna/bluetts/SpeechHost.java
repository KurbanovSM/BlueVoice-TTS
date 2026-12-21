package ru.luna.bluetts;
import android.content.Context;
import android.content.SharedPreferences;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** One model per process, for both system clients and studio. Offline synthesis path only. */
public final class SpeechHost {
    public static final int CPU=0, NNAPI=1, VULKAN=2;
    private static volatile SpeechHost instance;
    public static SpeechHost get(Context c){SpeechHost h=instance;if(h==null)synchronized(SpeechHost.class){if(instance==null)instance=new SpeechHost(c.getApplicationContext());h=instance;}return h;}
    private final ModelStore store;private final VulkanGuard guard;private Engine engine;private int lastThreads;
    private int lastRequested=-1,lastEffective=-1; private String fallbackOverride="";
    private final AtomicBoolean busy=new AtomicBoolean();private final AtomicLong generation=new AtomicLong();
    private SpeechHost(Context c){
        store=new ModelStore(c);
        SharedPreferences p=c.getSharedPreferences("blue_vulkan_guard",Context.MODE_PRIVATE);
        guard=new VulkanGuard(new VulkanGuard.Store(){
            public boolean pending(){return p.getBoolean("pending",false);}
            public boolean blocked(){return p.getBoolean("blocked",false);}
            public boolean write(boolean pending,boolean blocked){return p.edit().putBoolean("pending",pending).putBoolean("blocked",blocked).commit();}
        });
    }
    public boolean vulkanBlocked(){return guard.blocked();}
    public boolean retryVulkan(){return guard.retry();}
    public static final String[] VOICES={"shira","maya","lily","emma","sara","noa","tamar","yael","adam","ariel","daniel","david","ethan","jonathan","michael"};
    public static boolean validVoice(String name){for(String v:VOICES)if(v.equals(name))return true;return false;}
    public static int safeMode(int value){return value>=CPU&&value<=VULKAN?value:CPU;}
    public static String modeName(int mode){return mode==VULKAN?"Vulkan GPU (эксперимент)":mode==NNAPI?"NNAPI (эксперимент)":"CPU";}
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
        return speak(text,voice,steps,speed,threads,CPU,()->false,r->{},callback);
    }
    public boolean speak(String text,String voice,int steps,float speed,int threads,BooleanSupplier cancelled,Engine.Callback callback) throws Exception {
        return speak(text,voice,steps,speed,threads,CPU,cancelled,r->{},callback);
    }
    public boolean speak(String text,String voice,int steps,float speed,int threads,boolean accelerator,BooleanSupplier cancelled,Consumer<RunReport> report,Engine.Callback callback) throws Exception {
        return speak(text,voice,steps,speed,threads,accelerator?NNAPI:CPU,cancelled,report,callback);
    }
    public boolean speak(String text,String voice,int steps,float speed,int threads,int mode,BooleanSupplier cancelled,Consumer<RunReport> report,Engine.Callback callback) throws Exception {
        if(text==null||text.trim().isEmpty()||text.length()>12000)throw new IllegalArgumentException("Для теста введите от 1 до 12 000 символов");
        if(!validVoice(voice)||steps<5||steps>16||!(speed>=.8f&&speed<=1.2f)||threads<1)throw new IllegalArgumentException("Неверные параметры озвучки");
        final int requested=safeMode(mode);final long epoch=generation.get();if(!busy.compareAndSet(false,true)){report.accept(notRun(requested));return false;}
        final BooleanSupplier stopped=()->epoch!=generation.get()||cancelled.getAsBoolean();
        final AtomicBoolean outputStarted=new AtomicBoolean();
        boolean marked=false;
        Timing timing=new Timing();
        boolean initialPublished=false;
        try{synchronized(this){
            if(!store.isReady())throw new IllegalStateException("Сначала скачайте модель в BlueVoice");
            if(stopped.getAsBoolean()){report.accept(notRun(requested));return false;}
            int effective=requested; String guardReason="";
            if(requested==VULKAN) {
                VulkanGuard.Start g=guard.begin();
                if(g==VulkanGuard.Start.OK)marked=true;
                else {effective=CPU;guardReason=g==VulkanGuard.Start.BLOCKED?"gpu_guard_blocked":"gpu_guard_storage_error";}
            }
            if(engine==null||lastThreads!=threads||lastRequested!=requested||lastEffective!=effective){
                timing.cache="cold"; releaseLocked();lastThreads=threads;lastRequested=requested;lastEffective=effective;fallbackOverride=guardReason;
                try { engine=timedLoad(threads,effective,timing); }
                catch(Exception|LinkageError failure) {
                    if(effective==CPU||stopped.getAsBoolean())throw failure;
                    fallbackOverride=requested==VULKAN?"gpu_load_failed":"load_failed";
                    report.accept(new RunReport(requested,"UNKNOWN",fallbackOverride,"","",-1));
                    engine=timedLoad(threads,CPU,timing);
                }
            }
            if(timing.loadAttempts==0)timing.cache="warm";
            if(!guardReason.isEmpty())fallbackOverride=guardReason;
            RunReport initial=readReport(requested,-1,null);long beforeFlows=initial.totalFlows;
            report.accept(withTiming(readReport(requested,beforeFlows,null),timing,false));initialPublished=true;
            if(stopped.getAsBoolean())return false;
            RunReport priorFallback=null;
            try {
                return run(text,voice,steps,speed,stopped,outputStarted,callback,timing);
            } catch(Exception|LinkageError failure) {
                // Replaying is forbidden if the sink has received even one fragment.
                RunReport previous=readReport(requested,beforeFlows,null); report.accept(previous);
                if(effective==CPU||!fallbackOverride.isEmpty()||"CPU".equals(previous.provider)||outputStarted.get()
                        ||stopped.getAsBoolean()||failure instanceof InterruptedException||Thread.currentThread().isInterrupted())throw failure;
                priorFallback=previous;
                releaseLocked();timing.nativeStarted.set(false);fallbackOverride=requested==VULKAN?"gpu_runtime_failed_before_pcm":"runtime_failed_before_pcm";
                report.accept(new RunReport(requested,"UNKNOWN",fallbackOverride,"",previous.vulkanDetails,beforeFlows));
                if(stopped.getAsBoolean())return false;
                engine=timedLoad(threads,CPU,timing);
                report.accept(withTiming(readReport(requested,beforeFlows,priorFallback),timing,false));
                return run(text,voice,steps,speed,stopped,outputStarted,callback,timing);
            } finally { report.accept(withTiming(readReport(requested,beforeFlows,priorFallback),timing,true)); }
        }}catch(Exception|LinkageError failure){if(!initialPublished&&timing.loadAttempts>0)report.accept(withTiming(readReport(requested,-1,null),timing,false));throw failure;}finally{if(marked)guard.finish();busy.set(false);}
    }
    private static final class Timing {final AtomicBoolean nativeStarted=new AtomicBoolean();long loadNs;int loadAttempts;String cache="н/д";}
    private Engine timedLoad(int threads,int mode,Timing timing) {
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
        return PcmPipeline.run(sink->{timing.nativeStarted.set(true);return engine.synth(text,voice,steps,speed,sink::accept);},stopped,pcm->{
            if(pcm!=null&&pcm.length>0)outputStarted.set(true);
            return callback.onChunk(pcm);
        });
    }
    private RunReport readReport(int requested,long beforeFlows,RunReport priorFallback) {
        String provider="UNKNOWN",reason="unknown",details="",vulkan="";
        if(engine!=null)try{provider=engine.actualProvider();reason=engine.fallbackReason();details=engine.providerDetails();vulkan=engine.vulkanDetails();}
        catch(RuntimeException|LinkageError ignored){}
        if((vulkan==null||vulkan.isEmpty())&&priorFallback!=null)vulkan=priorFallback.vulkanDetails;
        if(!fallbackOverride.isEmpty())reason=fallbackOverride;
        return new RunReport(requested,provider,reason,details,vulkan,beforeFlows);
    }
    public void cancel(){generation.incrementAndGet();}
    private void releaseLocked(){if(engine!=null){engine.release();engine=null;}fallbackOverride="";}
    public void unload(){cancel();synchronized(this){releaseLocked();}}
}
