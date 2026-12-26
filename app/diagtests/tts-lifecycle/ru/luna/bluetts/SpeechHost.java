package ru.luna.bluetts;import android.content.Context;import android.speech.tts.TextToSpeechService;import java.util.function.*;
public class SpeechHost {
 public static final String AUTO_WARM="auto_warm";public static final String[] VOICES={"shira","maya","lily","emma","sara","noa","tamar","yael","adam","ariel","daniel","david","ethan","jonathan","michael"};
 public static int reservations;public Runnable reserveSpeech(){reservations++;return ()->reservations--;}
 public static boolean blocked;public boolean paused(){return blocked;}
 public static int warmCount,speakCount;public static SpeechHost get(Context c){if(EngineCrashGuard.recovering)throw new AssertionError("Host access in recovery");return new SpeechHost();}
 public static boolean validVoice(String n){for(String v:VOICES)if(v.equals(n))return true;return false;}
 public static class RunReport{}
 public void prewarm(int t,int mode,Consumer<RunReport> r){if(TextToSpeechService.insideFrameworkCreate)throw new AssertionError("Prewarm ran during framework create");warmCount++;}
 interface Pcm{boolean accept(short[] pcm);}
 public boolean speak(String text,String voice,int q,float speed,int threads,int mode,BooleanSupplier cancelled,Consumer<RunReport> report,Pcm pcm){speakCount++;return pcm.accept(new short[]{0,0});}
}
