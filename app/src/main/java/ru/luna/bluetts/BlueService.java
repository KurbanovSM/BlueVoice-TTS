package ru.luna.bluetts;
import android.content.*;import android.media.AudioFormat;import android.speech.tts.*;
import java.util.*;import java.util.concurrent.atomic.AtomicLong;

/** Android TTS service: asynchronous preload but synchronous callback delivery. */
public final class BlueService extends TextToSpeechService{
 private ModelStore store;private SpeechHost host;private Diagnostics diagnostics;private final AtomicLong stopEpoch=new AtomicLong();
 private volatile boolean frameworkReady=false;
 private static final Locale RU=new Locale("ru","RU");
 @Override public void onCreate(){
    // TextToSpeechService.onCreate calls our onLoadLanguage synchronously.
    // The service Context is already attached; initialize every dependency it
    // can use BEFORE invoking that framework method. Defer GPU work until after.
    ensureHost();
    super.onCreate();frameworkReady=true;maybeWarm();
 }
 // A client may remain bound while the user leaves recovery. Retry lazily.
 private synchronized boolean ensureHost(){
    if(host!=null)return true;
    if(EngineCrashGuard.safeMode(getSharedPreferences(EngineCrashGuard.PREFS,MODE_PRIVATE)))return false;
    store=new ModelStore(this);
    diagnostics=Diagnostics.get(this);
    host=SpeechHost.get(this);
    return true;
 }
 private SharedPreferences prefs(){return getSharedPreferences(MainActivity.SETTINGS,MODE_PRIVATE);}
 private int threads(){return MainActivity.threadsForPercent(Math.max(10,Math.min(100,prefs().getInt("cpu_percent",50))));}
 private void maybeWarm(){
    // No model/download or GPU work on the service's main/binder thread; an
    // incomplete install is a no-op, allowing the next language/voice load to retry.
    if(frameworkReady&&ensureHost()&&!host.paused()&&store.isReady())
        host.prewarm(threads(),MainActivity.readMode(prefs()),r->{});
 }
 private String defaultVoice(){String v=prefs().getString("voice","shira");return SpeechHost.validVoice(v)?v:"shira";}
 private String resolveVoice(String voice){return voice==null||voice.isEmpty()||TtsValidation.russian(voice)?defaultVoice():voice;}
 @Override protected String[] onGetLanguage(){return new String[]{"rus","RUS",""};}
 @Override protected int onIsLanguageAvailable(String lang,String country,String variant){
    if(!TtsValidation.russian(lang))return TextToSpeech.LANG_NOT_SUPPORTED;
    if(!ensureHost()||!store.isReady())return TextToSpeech.LANG_MISSING_DATA;
    return country!=null&&(country.equalsIgnoreCase("rus")||country.equalsIgnoreCase("ru"))?TextToSpeech.LANG_COUNTRY_AVAILABLE:TextToSpeech.LANG_AVAILABLE;
 }
 @Override protected int onLoadLanguage(String l,String c,String v){
    int status=onIsLanguageAvailable(l,c,v);
    if(status<0)recordRejection(status==TextToSpeech.LANG_MISSING_DATA?TtsValidation.Failure.MODEL_NOT_READY:TtsValidation.Failure.LANGUAGE_UNAVAILABLE);
    else maybeWarm();
    return status;
 }
 @Override public String onGetDefaultVoiceNameFor(String l,String c,String v){return onIsLanguageAvailable(l,c,v)>=0?defaultVoice():null;}
 @Override public List<Voice> onGetVoices(){List<Voice> voices=new ArrayList<>();if(ensureHost()&&store.isReady()) for(String id:SpeechHost.VOICES)
     voices.add(new Voice(id,RU,Voice.QUALITY_NORMAL,Voice.LATENCY_NORMAL,false,Collections.<String>emptySet()));return voices;}
 @Override public int onIsValidVoiceName(String voice){
    // Accept the Android Russian language alias as the configured default,
    // but do not substitute unrelated/custom unknown named voices.
    return ensureHost()&&voice!=null&&!voice.isEmpty()&&SpeechHost.validVoice(resolveVoice(voice))&&store.isReady()?TextToSpeech.SUCCESS:TextToSpeech.ERROR;
 }
 @Override public int onLoadVoice(String voice){
    if(!ensureHost())return TextToSpeech.ERROR;
    int status=onIsValidVoiceName(voice);
    if(status!=TextToSpeech.SUCCESS)recordRejection(store.isReady()?TtsValidation.Failure.VOICE_UNAVAILABLE:TtsValidation.Failure.MODEL_NOT_READY);
    else maybeWarm();
    return status;
 }
 private void recordRejection(TtsValidation.Failure failure){
    if(diagnostics==null)return;
    try{diagnostics.recordTtsRejection(failure);}catch(RuntimeException ignored){}
 }
 /** Android requires done once, including after a reported error.
  * All methods are invoked only by onSynthesizeText's caller thread. */
 private static final class Terminal {
    final SynthesisCallback cb;boolean failed,done;
    Terminal(SynthesisCallback cb){this.cb=cb;}
    void error(int code){if(!failed&&!done){failed=true;cb.error(code);}}
    void done(){if(!done){done=true;cb.done();}}
 }
 private void reject(Terminal terminal,int code,TtsValidation.Failure failure){
    recordRejection(failure);terminal.error(code);
 }
 @Override protected void onStop(){stopEpoch.incrementAndGet();}
 @Override public void onDestroy(){frameworkReady=false;stopEpoch.incrementAndGet();super.onDestroy();}
 @Override protected void onSynthesizeText(SynthesisRequest req,SynthesisCallback cb){
   final long epoch=stopEpoch.get();long test=-1;boolean monitoring=false;
   final Terminal terminal=new Terminal(cb);
   if(!ensureHost()){
       try{terminal.error(TextToSpeech.ERROR_SYNTHESIS);}finally{terminal.done();}
       return;
   }
   final Runnable release=host.reserveSpeech();
   final long[] frames={0};final boolean[] outputRejected={false};
   try {
    String voice=resolveVoice(req.getVoiceName());
    CharSequence seq=req.getCharSequenceText();
    TtsValidation.Failure failure=TtsValidation.request(store.isReady(),req.getLanguage(),SpeechHost.validVoice(voice),seq);
    if(failure!=null){reject(terminal,failure==TtsValidation.Failure.MODEL_NOT_READY?TextToSpeech.ERROR_NOT_INSTALLED_YET:TextToSpeech.ERROR_INVALID_REQUEST,failure);return;}
    if(epoch!=stopEpoch.get())return;
    if(host.paused()){terminal.error(TextToSpeech.ERROR_SYNTHESIS);return;}
    if(cb.start(44100,AudioFormat.ENCODING_PCM_16BIT,1)!=TextToSpeech.SUCCESS){
        if(epoch==stopEpoch.get())reject(terminal,TextToSpeech.ERROR_OUTPUT,TtsValidation.Failure.CALLBACK_START);
        return;
    }
    int threads=threads();
    float speed=Math.max(.8f,Math.min(1.2f,prefs().getFloat("speed",1f)*req.getSpeechRate()/100f));
    int q=Math.max(5,Math.min(16,prefs().getInt("steps",8)));int max=cb.getMaxBufferSize()&~1;
    if(max<2){reject(terminal,TextToSpeech.ERROR_OUTPUT,TtsValidation.Failure.CALLBACK_BUFFER);return;}
    int mode=MainActivity.readMode(prefs());
    diagnostics.start();monitoring=true;
    final long id=diagnostics.beginTest(false,true,voice,q,speed,threads,mode);test=id;
    boolean ok=host.speak(seq.toString(),voice,q,speed,threads,mode,()->stopEpoch.get()!=epoch,r->diagnostics.provider(id,r),pcm->{
      if(stopEpoch.get()!=epoch)return false;
      if(pcm==null||pcm.length==0)return true;
      if(frames[0]==0)diagnostics.firstPcm(id);
      byte[] bytes=new byte[Math.min(max,Math.max(2,Math.min(pcm.length,16384)*2))];
      for(int i=0;i<pcm.length;){
       if(stopEpoch.get()!=epoch)return false;int n=Math.min(pcm.length-i,bytes.length/2);
       for(int j=0;j<n;j++){int val=pcm[i+j];bytes[2*j]=(byte)val;bytes[2*j+1]=(byte)(val>>8);}
       if(cb.audioAvailable(bytes,0,n*2)!=TextToSpeech.SUCCESS){outputRejected[0]=true;return false;}
       diagnostics.callbackAccepted(id);i+=n;frames[0]+=n;
      }
      return true;
    });
    if(ok&&frames[0]>0&&epoch==stopEpoch.get())diagnostics.finishTest(id,frames[0],44100);
    else {
        diagnostics.failTest(id,epoch!=stopEpoch.get()?"cancelled":outputRejected[0]||frames[0]>0?"audio":"busy");
        if(epoch==stopEpoch.get())terminal.error(outputRejected[0]?TextToSpeech.ERROR_OUTPUT:TextToSpeech.ERROR_SYNTHESIS);
    }
    test=-1;
   }catch(Exception|LinkageError ex){
      if(test>=0)diagnostics.failTest(test,epoch==stopEpoch.get()?"model":"cancelled");
      else if(epoch==stopEpoch.get()&&!terminal.failed)recordRejection(TtsValidation.Failure.BEFORE_SYNTHESIS);
      if(epoch==stopEpoch.get())terminal.error(TextToSpeech.ERROR_SYNTHESIS);
   }finally{
      try{if(monitoring)diagnostics.stop();}
      finally{try{terminal.done();}finally{release.run();}}
   }
 }
}
