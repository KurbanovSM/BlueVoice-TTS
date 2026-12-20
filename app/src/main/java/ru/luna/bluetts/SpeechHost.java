package ru.luna.bluetts;
import android.content.Context;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
/** One model per process, for both system clients and studio. Offline synthesis path only. */
public final class SpeechHost {
    private static volatile SpeechHost instance;
    public static SpeechHost get(Context c){SpeechHost h=instance;if(h==null)synchronized(SpeechHost.class){if(instance==null)instance=new SpeechHost(c.getApplicationContext());h=instance;}return h;}
    private final Context context;private final ModelStore store;private Engine engine;private int lastThreads;
    private final AtomicBoolean busy=new AtomicBoolean();private final AtomicLong generation=new AtomicLong();
    private SpeechHost(Context c){context=c;store=new ModelStore(c);}
    public static final String[] VOICES={"shira","maya","lily","emma","sara","noa","tamar","yael","adam","ariel","daniel","david","ethan","jonathan","michael"};
    public static boolean validVoice(String name){for(String v:VOICES)if(v.equals(name))return true;return false;}
    public boolean speak(String text,String voice,int steps,float speed,int threads,Engine.Callback callback) throws Exception {
        return speak(text,voice,steps,speed,threads,()->false,callback);
    }
    public boolean speak(String text,String voice,int steps,float speed,int threads,BooleanSupplier cancelled,Engine.Callback callback) throws Exception {
        if(text==null||text.trim().isEmpty()||text.length()>12000)throw new IllegalArgumentException("Для теста введите от 1 до 12 000 символов");
        if(!validVoice(voice)||steps<5||steps>16||!(speed>=.8f&&speed<=1.2f)||threads<1)throw new IllegalArgumentException("Неверные параметры озвучки");
        final long epoch=generation.get();if(!busy.compareAndSet(false,true))return false;
        try{synchronized(this){
            if(!store.isReady())throw new IllegalStateException("Сначала скачайте модель в BlueVoice");
            if(epoch!=generation.get()||cancelled.getAsBoolean())return false;
            if(engine==null||lastThreads!=threads){releaseLocked();engine=Engine.load(store.root().getPath(),threads);lastThreads=threads;}
            if(epoch!=generation.get()||cancelled.getAsBoolean())return false;
            return PcmPipeline.run(sink->engine.synth(text,voice,steps,speed,sink::accept),
                    ()->epoch!=generation.get()||cancelled.getAsBoolean(),callback::onChunk);
        }}finally{busy.set(false);}
    }
    public void cancel(){generation.incrementAndGet();}
    private void releaseLocked(){if(engine!=null){engine.release();engine=null;}}
    public void unload(){cancel();synchronized(this){releaseLocked();}}
}
