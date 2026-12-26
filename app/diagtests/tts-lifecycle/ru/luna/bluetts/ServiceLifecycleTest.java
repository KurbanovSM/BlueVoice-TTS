package ru.luna.bluetts;
import android.speech.tts.*;
public final class ServiceLifecycleTest {
 static void check(boolean c,String message){if(!c)throw new AssertionError(message);}
 static final class Sink implements SynthesisCallback {
  int starts,outputs,errors,dones;
  public int start(int r,int f,int c){check(r==44100&&c==1,"PCM format");starts++;return 0;}
  public int getMaxBufferSize(){return 4096;}
  public int audioAvailable(byte[] b,int o,int z){outputs++;return 0;}
  public void error(int c){errors++;}
  public int done(){dones++;return 0;}
 }
 public static void main(String[] args) {
  ModelStore.ready=true;TextToSpeechService.defaultLanguage="rus";SpeechHost.warmCount=0;
  BlueService s=new BlueService();s.onCreate();
  check(TextToSpeechService.bootResult>=0,"Russian service startup");
  check(SpeechHost.warmCount==1,"Warm after framework returns");
  check(s.onGetVoices().size()==15,"all 15 voices");check("shira".equals(s.onGetDefaultVoiceNameFor("rus","RUS","")),"default voice");
  check(s.onLoadVoice("maya")==TextToSpeech.SUCCESS,"Maya selectable");
  Sink out=new Sink();s.onSynthesizeText(new SynthesisRequest("maya","rus","Test"),out);
  check(out.starts==1&&out.outputs==1&&out.errors==0&&out.dones==1,"standard callback");
  SpeechHost.blocked=true;int count=SpeechHost.warmCount;
  s.onLoadVoice("maya");Sink paused=new Sink();s.onSynthesizeText(new SynthesisRequest("maya","rus","Test"),paused);
  check(SpeechHost.warmCount==count&&paused.starts==0&&paused.errors==1&&paused.dones==1&&SpeechHost.speakCount==1,"safe mode");
  SpeechHost.blocked=false;
  s.onDestroy();
  ModelStore.ready=false;SpeechHost.warmCount=0;BlueService missing=new BlueService();missing.onCreate();
  check(TextToSpeechService.bootResult==TextToSpeech.LANG_MISSING_DATA&&missing.onGetVoices().isEmpty()&&SpeechHost.warmCount==0,"missing model startup safely reports");
  Sink no=new Sink();missing.onSynthesizeText(new SynthesisRequest("maya","rus","Test"),no);check(no.starts==0&&no.errors==1&&no.dones==1,"missing model terminal callback");
  missing.onDestroy();
  ModelStore.ready=true;TextToSpeechService.defaultLanguage="eng";new BlueService().onCreate();check(TextToSpeechService.bootResult==TextToSpeech.LANG_NOT_SUPPORTED,"unsupported device locale does not crash");
  TextToSpeechService.defaultLanguage="rus";
  int beforeRecovery=SpeechHost.warmCount;
  EngineCrashGuard.recovering=true;
  BlueService recovery=new BlueService();recovery.onCreate();
  check(recovery.onGetVoices().isEmpty()&&recovery.onLoadVoice("maya")==TextToSpeech.ERROR,"no voices during recovery");
  Sink blocked=new Sink();recovery.onSynthesizeText(new SynthesisRequest("maya","rus","Test"),blocked);
  check(blocked.starts==0&&blocked.errors==1&&blocked.dones==1,"recovery terminal callback");
  SpeechHost.blocked=true;EngineCrashGuard.recovering=false;
  check(recovery.onGetVoices().size()==15&&SpeechHost.warmCount==beforeRecovery,"bound service after recovery");
  SpeechHost.blocked=false;recovery.onLoadVoice("maya");
  check(SpeechHost.warmCount==beforeRecovery+1,"bound service after verification");
  recovery.onDestroy();
  check(SpeechHost.reservations==0,"all requests released");
  System.out.println("PASS: AOSP synchronous onLoadLanguage during super.onCreate, ready/missing model, unsupported locale, 15 voices, selected voice and terminal callback. No real device audio.");
 }
}
