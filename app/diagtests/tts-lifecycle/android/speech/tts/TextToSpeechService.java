package android.speech.tts;
import android.content.Context;import java.util.List;
/** Reproduce the framework lifecycle contract: synchronous language callback from super.onCreate(). */
public abstract class TextToSpeechService extends Context {
 public static String defaultLanguage="rus";public static boolean insideFrameworkCreate=false;public static int bootResult;
 public void onCreate(){insideFrameworkCreate=true;try{bootResult=onLoadLanguage(defaultLanguage,"RUS","");}finally{insideFrameworkCreate=false;}}
 public void onDestroy(){}
 protected abstract String[] onGetLanguage();protected abstract int onIsLanguageAvailable(String l,String c,String v);
 protected abstract int onLoadLanguage(String l,String c,String v);
 public abstract String onGetDefaultVoiceNameFor(String l,String c,String v);public abstract List<Voice> onGetVoices();
 public abstract int onIsValidVoiceName(String voice);public abstract int onLoadVoice(String voice);
 protected abstract void onStop();protected abstract void onSynthesizeText(SynthesisRequest r,SynthesisCallback c);
}
