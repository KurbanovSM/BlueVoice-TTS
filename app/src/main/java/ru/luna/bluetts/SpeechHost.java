package ru.luna.bluetts;
import android.content.Context;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** One model per process, for both system clients and studio. Offline synthesis path only. */
public final class SpeechHost {
    private static volatile SpeechHost instance;
    public static SpeechHost get(Context c){SpeechHost h=instance;if(h==null)synchronized(SpeechHost.class){if(instance==null)instance=new SpeechHost(c.getApplicationContext());h=instance;}return h;}
    private final ModelStore store;private Engine engine;private int lastThreads;
    private boolean lastAccelerator; private String fallbackOverride="";
    private final AtomicBoolean busy=new AtomicBoolean();private final AtomicLong generation=new AtomicLong();
    private SpeechHost(Context c){store=new ModelStore(c);}
    public static final String[] VOICES={"shira","maya","lily","emma","sara","noa","tamar","yael","adam","ariel","daniel","david","ethan","jonathan","michael"};
    public static boolean validVoice(String name){for(String v:VOICES)if(v.equals(name))return true;return false;}
    public static final class RunReport {
        public final boolean requested;
        public final String provider, reason, details;
        RunReport(boolean requested,String provider,String reason,String details) {
            this.requested=requested;
            this.provider=("CPU".equals(provider)||"NNAPI_PENDING".equals(provider)||"NNAPI_MIXED".equals(provider)||"NNAPI".equals(provider))?provider:"UNKNOWN";
            this.reason=(reason!=null&&reason.matches("(?:none|pending|not_requested|unsupported_device|registration_failed|no_nnapi_nodes|runtime_failed|profile_failed|load_failed|runtime_failed_before_pcm|not_run|unknown|partial_[a-z_]{1,48})"))?reason:"unknown";
            String graph="(?:CPU\\((?:pending|none|not_requested|unsupported_device|registration_failed|no_nnapi_nodes|runtime_failed|profile_failed)\\)|NNAPI_PENDING\\(pending\\)|NNAPI=[0-9]{1,9},CPU=[0-9]{1,9})";
            this.details=(details!=null&&details.matches("duration:"+graph+"; text_encoder:"+graph+"; vector_estimator:"+graph+"; vocoder:"+graph))?details:"";
        }
        public String summary() {
            String actual;
            switch(provider) {
                case "CPU": actual="CPU";break;
                case "NNAPI_PENDING": actual="NNAPI зарегистрирован, выполнение пока не подтверждено";break;
                case "NNAPI_MIXED": actual="NNAPI + CPU (профиль графов текущей сессии; точный GPU/NPU не определяется)";break;
                case "NNAPI": actual="NNAPI по профилю графов текущей сессии (точный GPU/NPU не определяется)";break;
                default: actual="не подтверждён";
            }
            String explanation="";
            switch(reason) {
                case "unsupported_device": explanation="устройство или драйвер не поддерживается";break;
                case "registration_failed": explanation="не удалось зарегистрировать NNAPI";break;
                case "no_nnapi_nodes": explanation="NNAPI не выполнил операции";break;
                case "runtime_failed": explanation="сбой NNAPI, переход на CPU";break;
                case "profile_failed": explanation="нет подтверждения выполнения NNAPI";break;
                case "load_failed": explanation="сбой загрузки NNAPI, повтор CPU";break;
                case "runtime_failed_before_pcm": explanation="сбой NNAPI до выдачи PCM, повтор CPU";break;
                case "not_run": explanation="синтез не запускался";break;
                case "unknown": explanation="причина не подтверждена";break;
                default: if(reason.startsWith("partial_")) explanation="часть операций выполняется CPU";
            }
            return "Запрошено: "+(requested?"NNAPI (эксперимент)":"CPU")+" | Выполнение: "+actual
                    +(explanation.isEmpty()?"":" | "+explanation)+(reason.equals("none")||reason.equals("not_requested")?"":" ["+reason+"]");
        }
    }
    public boolean speak(String text,String voice,int steps,float speed,int threads,Engine.Callback callback) throws Exception {
        return speak(text,voice,steps,speed,threads,false,()->false,r->{},callback);
    }
    public boolean speak(String text,String voice,int steps,float speed,int threads,BooleanSupplier cancelled,Engine.Callback callback) throws Exception {
        return speak(text,voice,steps,speed,threads,false,cancelled,r->{},callback);
    }
    public boolean speak(String text,String voice,int steps,float speed,int threads,boolean accelerator,BooleanSupplier cancelled,Consumer<RunReport> report,Engine.Callback callback) throws Exception {
        if(text==null||text.trim().isEmpty()||text.length()>12000)throw new IllegalArgumentException("Для теста введите от 1 до 12 000 символов");
        if(!validVoice(voice)||steps<5||steps>16||!(speed>=.8f&&speed<=1.2f)||threads<1)throw new IllegalArgumentException("Неверные параметры озвучки");
        final long epoch=generation.get();if(!busy.compareAndSet(false,true)){report.accept(new RunReport(accelerator,"UNKNOWN","not_run",""));return false;}
        final BooleanSupplier stopped=()->epoch!=generation.get()||cancelled.getAsBoolean();
        final AtomicBoolean outputStarted=new AtomicBoolean();
        try{synchronized(this){
            if(!store.isReady())throw new IllegalStateException("Сначала скачайте модель в BlueVoice");
            if(stopped.getAsBoolean()){report.accept(new RunReport(accelerator,"UNKNOWN","not_run",""));return false;}
            if(engine==null||lastThreads!=threads||lastAccelerator!=accelerator){
                releaseLocked();lastThreads=threads;lastAccelerator=accelerator;
                try { engine=Engine.load(store.root().getPath(),threads,accelerator); }
                catch(Exception|LinkageError failure) {
                    if(!accelerator||stopped.getAsBoolean())throw failure;
                    fallbackOverride="load_failed";
                    report.accept(new RunReport(true,"UNKNOWN",fallbackOverride,""));
                    engine=Engine.load(store.root().getPath(),threads,false);
                }
            }
            report.accept(readReport(accelerator));
            if(stopped.getAsBoolean())return false;
            try {
                return run(text,voice,steps,speed,stopped,outputStarted,callback);
            } catch(Exception|LinkageError failure) {
                // Replaying is forbidden if the sink has received even one fragment. Native graph-level
                // CPU recovery, when possible, retries the very same graph inputs and does not replay PCM.
                RunReport previous=readReport(accelerator); report.accept(previous);
                if(!accelerator||!fallbackOverride.isEmpty()||"CPU".equals(previous.provider)||outputStarted.get()
                        ||stopped.getAsBoolean()||failure instanceof InterruptedException||Thread.currentThread().isInterrupted())throw failure;
                releaseLocked();fallbackOverride="runtime_failed_before_pcm";
                report.accept(new RunReport(true,"UNKNOWN",fallbackOverride,""));
                if(stopped.getAsBoolean())return false;
                engine=Engine.load(store.root().getPath(),threads,false);
                report.accept(readReport(true));
                return run(text,voice,steps,speed,stopped,outputStarted,callback);
            } finally { report.accept(readReport(accelerator)); }
        }}finally{busy.set(false);}
    }
    private boolean run(String text,String voice,int steps,float speed,BooleanSupplier stopped,AtomicBoolean outputStarted,Engine.Callback callback)throws Exception {
        return PcmPipeline.run(sink->engine.synth(text,voice,steps,speed,sink::accept),stopped,pcm->{
            if(pcm!=null&&pcm.length>0)outputStarted.set(true);
            return callback.onChunk(pcm);
        });
    }
    private RunReport readReport(boolean requested) {
        String provider="UNKNOWN",reason="unknown",details="";
        if(engine!=null)try{provider=engine.actualProvider();reason=engine.fallbackReason();details=engine.providerDetails();}
        catch(RuntimeException|LinkageError ignored){}
        if(!fallbackOverride.isEmpty())reason=fallbackOverride;
        return new RunReport(requested,provider,reason,details);
    }
    public void cancel(){generation.incrementAndGet();}
    private void releaseLocked(){if(engine!=null){engine.release();engine=null;}fallbackOverride="";}
    public void unload(){cancel();synchronized(this){releaseLocked();}}
}
