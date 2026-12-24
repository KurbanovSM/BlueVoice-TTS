package ru.luna.bluetts;import android.content.Context;
public class Diagnostics{
 public static Diagnostics get(Context c){return new Diagnostics();}
 public void recordTtsRejection(TtsValidation.Failure f){}public void start(){}public void stop(){}
 public long beginTest(boolean silent,boolean tts,String voice,int q,float speed,int threads,int mode){return 1;}
 public void provider(long id,SpeechHost.RunReport r){}public void firstPcm(long id){}public void callbackAccepted(long id){}
 public void finishTest(long id,long frames,int rate){}public void failTest(long id,String error){}
}
