package ru.luna.bluetts;
import android.content.*;import android.media.AudioFormat;import android.speech.tts.*;
import java.util.*;import java.util.concurrent.atomic.AtomicLong;
public final class BlueService extends TextToSpeechService{
 private ModelStore store;private SpeechHost host;private Diagnostics diagnostics;private final AtomicLong stopEpoch=new AtomicLong();
 private static final Locale RU=new Locale("ru","RU");
 @Override public void onCreate(){super.onCreate();store=new ModelStore(this);host=SpeechHost.get(this);diagnostics=Diagnostics.get(this);}
 private SharedPreferences prefs(){return getSharedPreferences(MainActivity.SETTINGS,MODE_PRIVATE);}
 private String defaultVoice(){String v=prefs().getString("voice","shira");return SpeechHost.validVoice(v)?v:"shira";}
 @Override protected String[] onGetLanguage(){return new String[]{"rus","RUS",""};}
 @Override protected int onIsLanguageAvailable(String lang,String country,String variant){
    if(!("rus".equalsIgnoreCase(lang)||"ru".equalsIgnoreCase(lang)))return TextToSpeech.LANG_NOT_SUPPORTED;
    if(!store.isReady())return TextToSpeech.LANG_MISSING_DATA;
    return country!=null&&(country.equalsIgnoreCase("rus")||country.equalsIgnoreCase("ru"))?TextToSpeech.LANG_COUNTRY_AVAILABLE:TextToSpeech.LANG_AVAILABLE;
 }
 @Override protected int onLoadLanguage(String l,String c,String v){return onIsLanguageAvailable(l,c,v);}
 @Override public String onGetDefaultVoiceNameFor(String l,String c,String v){return onIsLanguageAvailable(l,c,v)>=0?defaultVoice():null;}
 @Override public List<Voice> onGetVoices(){List<Voice> voices=new ArrayList<>();if(store.isReady()) for(String id:SpeechHost.VOICES)
     voices.add(new Voice(id,RU,Voice.QUALITY_NORMAL,Voice.LATENCY_NORMAL,false,Collections.<String>emptySet()));return voices;}
 @Override public int onIsValidVoiceName(String voice){return SpeechHost.validVoice(voice)&&store.isReady()?TextToSpeech.SUCCESS:TextToSpeech.ERROR;}
 @Override public int onLoadVoice(String voice){return onIsValidVoiceName(voice);}
 @Override protected void onStop(){stopEpoch.incrementAndGet();}
 @Override protected void onSynthesizeText(SynthesisRequest req,SynthesisCallback cb){
   final long epoch=stopEpoch.get();long test=-1;boolean monitoring=false;
   try {
   if(!store.isReady()){cb.error(TextToSpeech.ERROR_NOT_INSTALLED_YET);return;}
   String lang=req.getLanguage();
   if(lang!=null&&!lang.isEmpty()&&onIsLanguageAvailable(lang,req.getCountry(),req.getVariant())<0){cb.error(TextToSpeech.ERROR_INVALID_REQUEST);return;}
   String voice=req.getVoiceName();if(voice==null||voice.isEmpty())voice=defaultVoice();
   if(!SpeechHost.validVoice(voice)){cb.error(TextToSpeech.ERROR_INVALID_REQUEST);return;}
   CharSequence seq=req.getCharSequenceText();if(seq==null||seq.length()>12000){cb.error(TextToSpeech.ERROR_INVALID_REQUEST);return;}
   if(cb.start(44100,AudioFormat.ENCODING_PCM_16BIT,1)!=TextToSpeech.SUCCESS)return;
    int pct=Math.max(10,Math.min(100,prefs().getInt("cpu_percent",50)));
    int threads=MainActivity.threadsForPercent(pct);
    float speed=Math.max(.8f,Math.min(1.2f,prefs().getFloat("speed",1f)*req.getSpeechRate()/100f));
    int q=Math.max(5,Math.min(16,prefs().getInt("steps",8)));int max=cb.getMaxBufferSize()&~1;
    if(max<2){cb.error(TextToSpeech.ERROR_OUTPUT);return;}
    boolean accelerator=android.os.Build.VERSION.SDK_INT>=29&&prefs().getBoolean(MainActivity.ACCELERATOR,false);
    diagnostics.start();monitoring=true;
    final long id=diagnostics.beginTest(false,true,voice,q,speed,threads,accelerator);test=id;
    final long[] frames={0};
    boolean ok=host.speak(seq.toString(),voice,q,speed,threads,accelerator,()->stopEpoch.get()!=epoch,r->diagnostics.provider(id,r),pcm->{
      if(stopEpoch.get()!=epoch)return false;
      if(pcm==null||pcm.length==0)return true;
      if(frames[0]==0)diagnostics.firstPcm(id);
      byte[] bytes=new byte[Math.min(max,Math.max(2,Math.min(pcm.length,16384)*2))];
      for(int i=0;i<pcm.length;){if(stopEpoch.get()!=epoch)return false;int n=Math.min(pcm.length-i,bytes.length/2);
       for(int j=0;j<n;j++){int val=pcm[i+j];bytes[2*j]=(byte)val;bytes[2*j+1]=(byte)(val>>8);}
       if(cb.audioAvailable(bytes,0,n*2)!=TextToSpeech.SUCCESS)return false;i+=n;frames[0]+=n;}return true;});
    if(ok&&frames[0]>0&&epoch==stopEpoch.get())diagnostics.finishTest(id,frames[0],44100);
    else {diagnostics.failTest(id,epoch!=stopEpoch.get()?"cancelled":frames[0]>0?"audio":"busy");if(epoch==stopEpoch.get())cb.error(TextToSpeech.ERROR_SYNTHESIS);}
    test=-1;
   }catch(Exception|LinkageError ex){if(test>=0)diagnostics.failTest(test,epoch==stopEpoch.get()?"model":"cancelled");if(epoch==stopEpoch.get())cb.error(TextToSpeech.ERROR_SYNTHESIS);}
   finally{if(monitoring)diagnostics.stop();cb.done();}
 }
}
